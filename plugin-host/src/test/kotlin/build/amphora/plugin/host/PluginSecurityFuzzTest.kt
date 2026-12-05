package build.amphora.plugin.host

import android.os.ParcelFileDescriptor
import build.amphora.plugin.PluginContract
import build.amphora.plugin.host.internal.HostFileBroker
import build.amphora.plugin.host.internal.ParcelSize
import build.amphora.plugin.host.internal.PluginTrust
import build.amphora.plugin.host.internal.RegistryEntry
import build.amphora.plugin.host.internal.safeDirName
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deterministic P2 security fuzz suite for `:plugin-host` (17-PLUGIN-ARCHITECTURE §7 P2):
 * exercises path traversal, symlink escapes, sibling-prefix roots, case-insensitive merge
 * collisions, safe directory names, and certificate/trust tampering.
 */
class PluginSecurityFuzzTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var siblingPrefix: File
    private lateinit var outside: File
    private val opener = RecordingOpener()
    private lateinit var broker: HostFileBroker

    @Before
    fun setUp() {
        root = tmp.newFolder("game")
        // Sibling directory sharing root's string prefix ("/tmp/.../game-evil" vs "/tmp/.../game").
        siblingPrefix = File(root.parentFile, "${root.name}-evil").apply { mkdirs() }
        outside = tmp.newFolder("outside")
        File(siblingPrefix, "secret.txt").writeText("sibling-secret")
        File(outside, "secret.txt").writeText("outside-secret")
        broker = HostFileBroker(root, PLUGIN_UID, callingUid = { PLUGIN_UID }, opener = opener, allocatable = { 1024L })
    }

    @Test
    fun `path traversal and malformed input fuzz never escapes game root`() {
        val rng = Random(0x5EED_1001L)
        val badTokens = listOf(
            "..",
            ".",
            "",
            "\\",
            "a\\b",
            "/",
            "//",
            "\u0000",
            "../${siblingPrefix.name}/secret.txt",
            "../outside/secret.txt",
            "/etc/passwd",
            root.absolutePath,
            "${siblingPrefix.absolutePath}/secret.txt",
            "dir/../../outside/secret.txt",
            "dir/./file.bin",
            "dir//file.bin",
            "dir/",
            "file\u0000.exe",
        )
        val okTokens = listOf("Data", "bin", "sub", "game.exe", "README.TXT")

        // Generate 600 adversarial malformed paths guaranteed to contain at least one forbidden token.
        val generated = buildList {
            addAll(badTokens)
            repeat(600) {
                val len = rng.nextInt(1, 6)
                val badPos = rng.nextInt(len)
                val parts = List(len) { pos ->
                    if (pos == badPos) badTokens.random(rng) else okTokens.random(rng)
                }
                val sep = if (rng.nextInt(5) == 0) "\\" else "/"
                val raw = parts.joinToString(sep)
                if (raw.isNotEmpty()) add(raw)
            }
        }

        for (candidate in generated) {
            expectRejected { broker.open(candidate, WRITE_CREATE) }
            expectRejected { broker.open(candidate, ParcelFileDescriptor.MODE_READ_ONLY) }
            expectRejected { broker.rename(candidate, "safe.bin") }
            expectRejected { broker.rename("safe.bin", candidate) }
            expectRejected { broker.delete(candidate, true) }
            if (candidate.isNotEmpty()) {
                expectRejected { broker.stat(candidate) }
                expectRejected { broker.list(candidate, null, 10) }
            }
        }

        assertTrue(opener.opened.isEmpty())
        assertEquals("sibling-secret", File(siblingPrefix, "secret.txt").readText())
        assertEquals("outside-secret", File(outside, "secret.txt").readText())
        assertEquals(emptyList<String>(), root.list()?.toList().orEmpty())
    }

    @Test
    fun `escaping, chained, sibling-prefix and dangling symlinks are always blocked`() {
        Files.createSymbolicLink(File(root, "to-sibling").toPath(), siblingPrefix.toPath())
        Files.createSymbolicLink(File(root, "to-outside-file").toPath(), File(outside, "secret.txt").toPath())
        Files.createSymbolicLink(File(root, "dangling-out").toPath(), File(outside, "nonexistent.bin").toPath())
        File(root, "nested").mkdirs()
        Files.createSymbolicLink(File(root, "nested/hop").toPath(), Path.of("../../outside"))
        Files.createSymbolicLink(File(root, "chain").toPath(), File(root, "nested/hop").toPath())
        Files.createSymbolicLink(File(root, "dangling-chain").toPath(), Path.of("nested/hop/sub/nonexistent.bin"))
        Files.createSymbolicLink(File(root, "loop-a").toPath(), Path.of("loop-b"))
        Files.createSymbolicLink(File(root, "loop-b").toPath(), Path.of("loop-a"))

        val attacks = listOf(
            "to-sibling/secret.txt",
            "TO-SIBLING/secret.txt",
            "to-sibling/new.bin",
            "to-outside-file",
            "TO-OUTSIDE-FILE",
            "dangling-out",
            "dangling-chain",
            "loop-a",
            "nested/hop/secret.txt",
            "NESTED/HOP/pwn.bin",
            "chain/secret.txt",
            "CHAIN/pwn.bin",
        )
        for (attack in attacks) {
            expectSecurity { broker.open(attack, ParcelFileDescriptor.MODE_READ_ONLY) }
            expectSecurity { broker.open(attack, WRITE_CREATE) }
            expectSecurity { broker.stat(attack) }
            expectSecurity { broker.delete(attack, false) }
            expectSecurity { broker.rename(attack, "loot.bin") }
        }
        for (dirAttack in listOf("to-sibling", "nested/hop", "chain")) {
            expectSecurity { broker.list(dirAttack, null, 10) }
        }

        assertFalse(File(siblingPrefix, "new.bin").exists())
        assertFalse(File(outside, "nonexistent.bin").exists())
        assertFalse(File(outside, "pwn.bin").exists())
        assertEquals("sibling-secret", File(siblingPrefix, "secret.txt").readText())
        assertEquals("outside-secret", File(outside, "secret.txt").readText())
    }

    @Test
    fun `case-collision fuzz keeps single canonical spelling per directory and preserves content`() {
        val rng = Random(0x5EED_2002L)
        val dirs = listOf("Data", "Assets", "Bin", "Saves")
        val subDirs = listOf("Textures", "Audio", "Config")
        val names = listOf("hero.dds", "level.pak", "game.ini", "main.exe", "patch.dat")

        fun mixCase(s: String): String = buildString(s.length) {
            for (ch in s) {
                append(if (rng.nextBoolean()) ch.uppercaseChar() else ch.lowercaseChar())
            }
        }

        // Model tracks live files by lowercase canonical path -> expected content.
        val model = LinkedHashMap<String, String>()
        val rootPath = root.canonicalFile.toPath()

        repeat(400) { step ->
            val d1 = dirs.random(rng)
            val d2 = if (rng.nextBoolean()) subDirs.random(rng) else null
            val name = names.random(rng)
            val rel = listOfNotNull(d1, d2, name).joinToString("/") { mixCase(it) }
            val key = rel.lowercase()

            when (rng.nextInt(10)) {
                in 0..4 -> {
                    val payload = "step-$step-$key"
                    broker.open(rel, WRITE_CREATE)
                    val target = opener.opened.last()
                    assertTrue(target.canonicalFile.toPath().startsWith(rootPath))
                    target.writeText(payload)
                    model[key] = payload
                }
                in 5..6 -> {
                    val stat = broker.stat(rel)
                    if (key in model) {
                        assertNotNull("Expected stat for $rel", stat)
                        assertFalse(stat!!.isDir)
                        assertEquals(model.getValue(key).length.toLong(), stat.sizeBytes)
                    }
                }
                7 -> {
                    val existingKey = model.keys.randomOrNull(rng) ?: return@repeat
                    val fromPath = existingKey.split('/').joinToString("/") { mixCase(it) }
                    val toPath = if (rng.nextBoolean()) {
                        // Case-only rename in place.
                        existingKey.split('/').joinToString("/") { mixCase(it) }
                    } else {
                        listOfNotNull(dirs.random(rng), subDirs.random(rng), names.random(rng))
                            .joinToString("/") { mixCase(it) }
                    }
                    val toKey = toPath.lowercase()
                    assertTrue("Rename $fromPath -> $toPath failed", broker.rename(fromPath, toPath))
                    val content = model.remove(existingKey)!!
                    model[toKey] = content
                }
                8 -> {
                    val existingKey = model.keys.randomOrNull(rng) ?: return@repeat
                    val delPath = existingKey.split('/').joinToString("/") { mixCase(it) }
                    assertTrue(broker.delete(delPath, false))
                    model.remove(existingKey)
                }
                9 -> {
                    // List root and check 64 KB budget.
                    var token: String? = null
                    do {
                        val page = broker.list("", token, 50)
                        assertTrue(
                            page.entries.sumOf(ParcelSize::fileStat) <=
                                PluginContract.MAX_PAGE_BYTES - ParcelSize.PAGE_OVERHEAD,
                        )
                        token = page.nextPageToken
                    } while (token != null)
                }
            }
        }

        // Verify no directory contains case-colliding siblings and every expected file matches content.
        root.walk().filter { it.isDirectory }.forEach { dir ->
            val children = dir.list().orEmpty()
            val folded = children.map { it.lowercase() }
            assertEquals(
                "Case collision in ${dir.relativeTo(root)}: ${children.toList()}",
                folded.size,
                folded.toSet().size,
            )
        }
        for ((key, expected) in model) {
            val mixed = key.split('/').joinToString("/") { mixCase(it) }
            broker.open(mixed, ParcelFileDescriptor.MODE_READ_ONLY)
            assertEquals(expected, opener.opened.last().readText())
        }
    }

    @Test
    fun `safeDirName fuzz guarantees single-segment safe names without collisions`() {
        val rng = Random(0x5EED_3003L)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-/\\:\u0000 !@#\$%^&*()中文"
        val inputs = LinkedHashSet<String>().apply {
            add("")
            add(".")
            add("..")
            add("...")
            add("../etc/passwd")
            add("a/b")
            add("a_b")
            add("a\\b")
            add(".hidden")
            add("x".repeat(64))
            add("x".repeat(65))
            add("x".repeat(200))
            repeat(500) {
                val len = rng.nextInt(1, 90)
                add(buildString(len) { repeat(len) { append(alphabet[rng.nextInt(alphabet.length)]) } })
            }
        }

        val outputs = HashMap<String, String>(inputs.size)
        for (input in inputs) {
            val safe = safeDirName(input)
            assertTrue("Empty safeDirName for '$input'", safe.isNotEmpty())
            assertTrue("safeDirName too long (${safe.length}) for '$input'", safe.length <= 64)
            assertFalse("Leading dot in '$safe' for '$input'", safe.startsWith('.'))
            assertFalse("Slash in '$safe' for '$input'", '/' in safe || '\\' in safe)
            assertFalse("NUL in '$safe' for '$input'", '\u0000' in safe)
            val prev = outputs.put(safe, input)
            assertTrue("Collision '$safe' between '$prev' and '$input'", prev == null)
        }
    }

    @Test
    fun `trust evaluation resists impostor pluginId hijacking and cert tampering across permutations`() {
        val rng = Random(0x5EED_4004L)
        val legit = pluginPackage(pkg = "com.legit.store", pluginId = "com.store", certs = listOf(CERT))
        val impostors = (1..8).map { i ->
            pluginPackage(pkg = "a$i.impostor.store", pluginId = "com.store", certs = listOf(OTHER_CERT))
        }
        val registry = listOf(RegistryEntry(legit.packageName, legit.pluginId!!, CERT, enabledAt = 1L))

        // Regardless of discovery order, the enabled legitimate package keeps ownership and every impostor conflicts.
        repeat(20) {
            val shuffled = (listOf(legit) + impostors).shuffled(rng)
            val eval = PluginTrust.evaluate(shuffled, registry) { pkg, sha ->
                val hex = sha.joinToString("") { "%02x".format(it) }
                (pkg == legit.packageName && hex == CERT) || (pkg != legit.packageName && hex == OTHER_CERT)
            }
            val byPkg = eval.plugins.associate { it.packageName to it.trust }
            assertEquals(TrustStatus.Enabled, byPkg[legit.packageName])
            for (imp in impostors) {
                assertEquals(TrustStatus.Conflict(legit.packageName), byPkg[imp.packageName])
            }
        }

        // Once the legitimate package's signing cert changes, it is auto-disabled AND no impostor takes over.
        val tampered = PluginTrust.evaluate(listOf(legit) + impostors, registry) { _, _ -> false }
        val byPkg = tampered.plugins.associate { it.packageName to it.trust }
        assertEquals(TrustStatus.SignatureChanged, byPkg[legit.packageName])
        assertTrue(tampered.registry.single().signatureChanged)
        for (imp in impostors) {
            assertTrue(
                "Impostor ${imp.packageName} must not become Available/Enabled",
                byPkg[imp.packageName] is TrustStatus.Conflict,
            )
        }
    }

    private fun expectRejected(block: () -> Unit) {
        val thrown = runCatching(block).exceptionOrNull()
        assertTrue(
            "Expected IllegalArgumentException or SecurityException, got $thrown",
            thrown is IllegalArgumentException || thrown is SecurityException,
        )
    }

    private fun expectSecurity(block: () -> Unit) {
        val thrown = runCatching(block).exceptionOrNull()
        assertTrue(
            "Expected SecurityException, got $thrown",
            thrown is SecurityException,
        )
    }
}
