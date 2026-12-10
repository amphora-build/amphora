package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.engine.RuntimeArtifact
import build.amphora.sdk.internal.AmphoraJson
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeChannelSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val testKeyId = "test-runtime-2026"
    private val testSeed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val testPublicKey = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val trustedKeys = mapOf(testKeyId to testPublicKey)

    private fun sign(payload: ByteArray): String {
        val priv =
            KeyFactory.getInstance("Ed25519")
                .generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, testSeed))
        val sig =
            Signature.getInstance("Ed25519").run {
                initSign(priv)
                update(payload)
                sign()
            }
        return sig.joinToString("") { "%02x".format(it) }
    }

    private fun sampleManifest(
        protocol: Int = 1,
        id: String = "2026.12-m3.25",
    ): RuntimeChannelSync.RemoteRuntimeManifest = RuntimeChannelSync.RemoteRuntimeManifest(
        format = 1,
        protocol = protocol,
        id = id,
        updatedAt = "2026-12-10T07:00:00Z",
        runtime =
        RuntimeArtifact(
            name = "amphora-wine-test",
            url = "https://github.com/amphora-build/amphora-engine/releases/download/" +
                "amphora-wine-test/amphora-wine-test.tar.xz",
            sha256 = "ab".repeat(32),
            size = 1024L,
            files = 10,
            bytes = 4096L,
        ),
        components = setOf(Component.Wine, Component.Fex, Component.Mesa),
        notes = "Turnip update",
    )

    private fun signedMeta(
        manifest: RuntimeChannelSync.RemoteRuntimeManifest,
        bytes: ByteArray,
        protocol: Int = manifest.protocol,
        keyId: String? = testKeyId,
        tamperSig: Boolean = false,
    ): RuntimeChannelSync.RemoteRuntimeMeta {
        val sha = sha256(bytes)
        val payload = RuntimeChannelSync.signedPayload(
            protocol,
            manifest.format,
            sha,
            bytes.size.toLong(),
            manifest.updatedAt,
        )
        val rawSig = sign(payload)
        val sig = if (tamperSig) (if (rawSig.startsWith("0")) "1" else "0") + rawSig.substring(1) else rawSig
        return RuntimeChannelSync.RemoteRuntimeMeta(
            format = manifest.format,
            protocol = protocol,
            id = manifest.id,
            sha256 = sha,
            size = bytes.size.toLong(),
            updatedAt = manifest.updatedAt,
            signature = sig,
            keyId = keyId,
        )
    }

    @Test
    fun `downloads verifies persists reloads skips unchanged and overlays onto base recipe`() {
        val manifest = sampleManifest()
        val manifestBytes =
            AmphoraJson.encodeToString(RuntimeChannelSync.RemoteRuntimeManifest.serializer(), manifest).toByteArray()
        val meta = signedMeta(manifest, manifestBytes)
        val metaBytes = AmphoraJson.encodeToString(
            RuntimeChannelSync.RemoteRuntimeMeta.serializer(),
            meta,
        ).toByteArray()

        val metaHits = AtomicInteger(0)
        val bodyHits = AtomicInteger(0)
        withServer(
            metaHandler = {
                metaHits.incrementAndGet()
                200 to metaBytes
            },
            bodyHandler = {
                bodyHits.incrementAndGet()
                200 to manifestBytes
            },
        ) { baseUrl ->
            val dir = File(tmp.root, "runtime-channel")
            val t0 = 1_700_000_000_000L

            val first = RuntimeChannelSync.sync(baseUrl, dir, nowMs = t0, trustedPublicKeys = trustedKeys)
            assertEquals("updated", first.status)
            assertEquals(manifest, first.manifest)
            assertEquals(manifest, RuntimeChannelSync.loadCached(dir, trustedPublicKeys = trustedKeys))

            val ttl = RuntimeChannelSync.sync(baseUrl, dir, nowMs = t0 + 1_000L, trustedPublicKeys = trustedKeys)
            assertEquals("ttl_skip", ttl.status)
            assertEquals(1, metaHits.get())

            val upToDate =
                RuntimeChannelSync.sync(
                    baseUrl,
                    dir,
                    nowMs = t0 + RuntimeChannelSync.SUCCESS_TTL_MS + 1L,
                    trustedPublicKeys = trustedKeys,
                )
            assertEquals("up_to_date", upToDate.status)
            assertEquals(2, metaHits.get())
            assertEquals(1, bodyHits.get())

            // Overlaying preserves bundled shaderCacheUrl and fixes while updating runtime/id/components.
            val base =
                Recipe(
                    format = 1,
                    id = "2026.12-m3.24",
                    runtime = RuntimeArtifact("old", "https://example.invalid/old.tar.xz", "00".repeat(32), 1, 1, 1),
                    components = setOf(Component.Wine),
                    shaderCacheUrl = "https://cache.amphora.build",
                )
            val overlaid = manifest.toRecipe(base)
            assertEquals("2026.12-m3.25", overlaid.id)
            assertEquals("amphora-wine-test", overlaid.runtime.name)
            assertEquals("https://cache.amphora.build", overlaid.shaderCacheUrl)
            assertEquals(setOf(Component.Wine, Component.Fex, Component.Mesa), overlaid.components)
        }
    }

    @Test
    fun `rejects protocol mismatch bad signature and tampered cached file`() {
        val manifest = sampleManifest(protocol = 1)
        val bytes =
            AmphoraJson.encodeToString(RuntimeChannelSync.RemoteRuntimeManifest.serializer(), manifest).toByteArray()

        assertEquals(
            "bad_signature",
            RuntimeChannelSync.verifyMeta(signedMeta(manifest, bytes, tamperSig = true), 1, trustedKeys),
        )
        assertEquals(
            "protocol_mismatch",
            RuntimeChannelSync.verifyMeta(signedMeta(manifest, bytes, protocol = 2), 1, trustedKeys),
        )
        assertEquals(
            "untrusted_key",
            RuntimeChannelSync.verifyMeta(signedMeta(manifest, bytes, keyId = "other"), 1, trustedKeys),
        )

        val metaBytes =
            AmphoraJson.encodeToString(RuntimeChannelSync.RemoteRuntimeMeta.serializer(), signedMeta(manifest, bytes))
                .toByteArray()
        withServer(metaHandler = { 200 to metaBytes }, bodyHandler = { 200 to bytes }) { baseUrl ->
            val dir = File(tmp.root, "tampered")
            assertEquals(
                "updated",
                RuntimeChannelSync.sync(baseUrl, dir, nowMs = 1_000L, trustedPublicKeys = trustedKeys).status,
            )
            File(dir, "p1.json").appendText(" ")
            assertNull(RuntimeChannelSync.loadCached(dir, trustedPublicKeys = trustedKeys))
        }
    }

    private fun withServer(
        metaHandler: () -> Pair<Int, ByteArray>,
        bodyHandler: () -> Pair<Int, ByteArray>,
        block: (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/runtime/p1.meta.json") { ex ->
            val (code, body) = metaHandler()
            ex.sendResponseHeaders(code, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/runtime/p1.json") { ex ->
            val (code, body) = bodyHandler()
            ex.sendResponseHeaders(code, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i ->
        s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
