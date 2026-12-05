package build.amphora.plugin.fixture

import build.amphora.plugin.CatalogPage
import build.amphora.plugin.GameVariant
import build.amphora.plugin.SourceGame
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * One fixture game. Built-in games carry their [files]; HTTP index games stream the zip at
 * [zipUrl]. [unsupportedReason] games have no variant; the others have the single [VARIANT_ID].
 */
internal class FixtureGame(
    val id: String,
    val title: String,
    val buildToken: String,
    val exe: String = "",
    val unsupportedReason: String? = null,
    val steamAppId: Long = 0,
    val files: List<Pair<String, ByteArray>> = emptyList(),
    val zipUrl: String? = null,
    val sizeBytes: Long = files.sumOf { it.second.size.toLong() },
    val chunkBytes: Int = 16 * 1024,
    val chunkDelayMs: Long = 0,
) {
    fun summary(): SourceGame = SourceGame().apply {
        sourceGameId = id
        title = this@FixtureGame.title
        developer = "Amphora"
        steamAppId = this@FixtureGame.steamAppId
        sizeBytes = this@FixtureGame.sizeBytes
        version = buildToken
        unsupportedReason = this@FixtureGame.unsupportedReason
        variants = emptyList()
    }

    fun detail(): SourceGame = summary().apply {
        if (unsupportedReason == null) {
            variants = listOf(
                GameVariant().apply {
                    id = VARIANT_ID
                    label = "Windows x64"
                    sizeBytes = this@FixtureGame.sizeBytes
                    buildToken = this@FixtureGame.buildToken
                    isDefault = true
                },
            )
        }
    }

    companion object {
        const val VARIANT_ID = "windows-x64"
    }
}

internal object FixtureCatalog {
    /** Spacewar, Valve's public test app: a real id that no per-game fix targets. */
    private const val TEST_STEAM_APP_ID = 480L

    /**
     * Deterministic and offline: `case-demo` writes `Data/` and `data/` (one directory on a
     * case-insensitive broker), `slow-demo` streams 256 KB in 2 KB chunks every 25 ms so a host
     * can pause, resume and cancel it, and `anticheat-demo` is listed but not installable.
     */
    val builtIn: List<FixtureGame> = listOf(
        FixtureGame(
            "case-demo",
            "Case Demo",
            "case-demo:1",
            exe = "bin/demo.exe",
            steamAppId = TEST_STEAM_APP_ID,
            files = listOf(
                "Data/alpha.txt" to "alpha\r\n".toByteArray(),
                "data/beta.txt" to "beta\r\n".toByteArray(),
                "bin/demo.exe" to peStub(),
            ),
        ),
        FixtureGame(
            "slow-demo",
            "Slow Demo",
            "slow-demo:1",
            exe = "slow.exe",
            steamAppId = TEST_STEAM_APP_ID,
            files = listOf("slow.exe" to peStub(), "data/slow.bin" to ByteArray(256 * 1024) { (it * 31 + 7).toByte() }),
            chunkBytes = 2 * 1024,
            chunkDelayMs = 25,
        ),
        FixtureGame("anticheat-demo", "Anti-Cheat Demo", "anticheat-demo:1", unsupportedReason = "Kernel anti-cheat"),
    )

    /** The page of [games] starting at the decimal offset [token]. */
    fun page(games: List<FixtureGame>, token: String?, pageSize: Int): CatalogPage {
        val start = token?.toIntOrNull() ?: if (token == null) 0 else -1
        require(start in 0..games.size) { "Invalid page token $token" }
        val end = minOf(games.size, start + pageSize)
        return CatalogPage().apply {
            this.games = games.subList(start, end).map(FixtureGame::summary)
            nextPageToken = end.takeIf { it < games.size }?.toString()
        }
    }

    /**
     * Parses `<base>/index.tsv`: one game per line, `id<TAB>title<TAB>zip<TAB>exe<TAB>buildToken[<TAB>sizeBytes]`,
     * where `zip` is relative to [base]; blank lines and `#` comments are skipped.
     */
    fun parseIndex(text: String, base: String): List<FixtureGame> = text.lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val f = line.split('\t').map(String::trim)
            require(f.size >= 5 && f.take(5).all(String::isNotEmpty)) { "Bad index line: $line" }
            FixtureGame(
                f[0],
                f[1],
                f[4],
                exe = f[3],
                zipUrl = URI(base).resolve(f[2]).toString(),
                sizeBytes = f.getOrNull(5)?.toLongOrNull() ?: 0,
            )
        }.toList()
}

/**
 * A 1 KB x64 console PE (`xor eax, eax; ret` at the entry point, no imports): enough for the
 * host's PE checks and a clean exit under Wine.
 */
internal fun peStub(): ByteArray {
    val b = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN)
    b.putShort(0, 0x5A4D).putInt(0x3C, 0x40).putInt(0x40, 0x00004550)
    // COFF header: AMD64, one section, PE32+ optional header, EXECUTABLE | LARGE_ADDRESS_AWARE | RELOCS_STRIPPED.
    b.position(0x44)
    b.putShort(0x8664.toShort()).putShort(1).putInt(0).putInt(0).putInt(0).putShort(0xF0).putShort(0x23)
    // Optional header.
    b.putShort(0x20B).putShort(0).putInt(0x200).putInt(0).putInt(0).putInt(0x1000).putInt(0x1000)
    b.putLong(0x140000000L).putInt(0x1000).putInt(0x200)
    b.putShort(6).putShort(0).putShort(0).putShort(0).putShort(6).putShort(0).putInt(0)
    b.putInt(0x2000).putInt(0x200).putInt(0).putShort(3).putShort(0x100)
    b.putLong(0x100000).putLong(0x1000).putLong(0x100000).putLong(0x1000).putInt(0).putInt(16)
    b.position(b.position() + 16 * 8)
    // .text section header: CODE | EXECUTE | READ.
    b.put(".text".toByteArray()).position(b.position() + 3)
    b.putInt(3).putInt(0x1000).putInt(0x200).putInt(0x200).putInt(0).putInt(0).putInt(0).putInt(0x60000020)
    b.put(0x200, 0x31).put(0x201, 0xC0.toByte()).put(0x202, 0xC3.toByte())
    return b.array()
}

/** A valid 1x1 RGBA PNG, optionally padded with a private ancillary `amPh` chunk that decoders skip. */
internal fun png(rgba: Int, paddingBytes: Int = 0): ByteArray {
    val out = ByteArrayOutputStream()
    fun chunk(type: String, data: ByteArray) {
        val crc = CRC32().apply {
            update(type.toByteArray())
            update(data)
        }
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(type.toByteArray())
        out.write(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }
    out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
    chunk("IHDR", ByteBuffer.allocate(13).putInt(1).putInt(1).put(8).put(6).array())
    if (paddingBytes > 0) chunk("amPh", ByteArray(paddingBytes))
    val pixel = byteArrayOf(0) + ByteBuffer.allocate(4).putInt(rgba).array()
    val deflated = ByteArray(64)
    val size = Deflater().run {
        setInput(pixel)
        finish()
        deflate(deflated).also { end() }
    }
    chunk("IDAT", deflated.copyOf(size))
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}
