package build.amphora.sdk.engine

import build.amphora.sdk.library.PeArch
import java.io.File

/** How an official redistributable installer is executed silently inside a Wine prefix. */
public sealed interface RedistInstallMode {
    /** Run the cached installer executable directly with [args]. */
    public data class DirectExe(val args: List<String>) : RedistInstallMode

    /**
     * Extract a Microsoft DirectX self-extracting archive (`directx_Jun2010_redist.exe`) into a
     * temporary prefix directory and invoke `DXSETUP.exe /silent` via a generated `.bat` wrapper.
     */
    public data object DirectXSelfExtractor : RedistInstallMode

    /**
     * Extract a single signed DLL from an official Microsoft Windows SDK `.cab` package via
     * Wine's `expand.exe`, copy it into `C:\windows\<targetSubdir>\<dllName>`, and register a
     * `native` override in `HKCU\Software\Wine\DllOverrides`.
     */
    public data class CabDll(val cabEntry: String, val targetSubdir: String, val dllName: String) : RedistInstallMode
}

/** One official, checksum-verified Windows redistributable fetched directly from Microsoft CDN. */
public data class RedistPackage(
    val id: String,
    val title: String,
    val shortTitle: String,
    val url: String,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val mode: RedistInstallMode,
)

/** Where a proactive redistributable recommendation for a game originated. */
public sealed interface RedistSource {
    /** Detected from `Run Process` inside the game's `installscript.vdf`. */
    public data object InstallScript : RedistSource

    /** Declared in a maintained per-game fix (`addons`). */
    public data class MaintainedFix(val reason: String) : RedistSource
}

/** A redistributable proactively recommended for a game before it crashes with a missing DLL. */
public data class RedistRecommendation(val pack: RedistPackage, val sources: List<RedistSource>)

/**
 * Curated catalog of official Microsoft Windows redistributables (never redistributed by Amphora;
 * downloaded directly from Microsoft's immutable HTTPS CDN and SHA-256 verified on-device).
 */
public object RedistCatalog {
    public val VC2022_X64: RedistPackage = RedistPackage(
        id = "vcrun2022_x64",
        title = "Visual C++ 2015–2022 (64-bit)",
        shortTitle = "VC++ 2015–2022 (64-bit)",
        url =
        "https://download.visualstudio.microsoft.com/download/pr/" +
            "3d45ef10-4d79-4d96-ba6f-3b0615ee9602/" +
            "CC0FF0EB1DC3F5188AE6300FAEF32BF5BEEBA4BDD6E8E445A9184072096B713B/" +
            "VC_redist.x64.exe",
        fileName = "vc_redist_2022_x64.exe",
        size = 25_635_768L,
        sha256 = "cc0ff0eb1dc3f5188ae6300faef32bf5beeba4bdd6e8e445a9184072096b713b",
        mode = RedistInstallMode.DirectExe(listOf("/install", "/quiet", "/norestart")),
    )

    public val VC2022_X86: RedistPackage = RedistPackage(
        id = "vcrun2022_x86",
        title = "Visual C++ 2015–2022 (32-bit)",
        shortTitle = "VC++ 2015–2022 (32-bit)",
        url =
        "https://download.visualstudio.microsoft.com/download/pr/" +
            "3d45ef10-4d79-4d96-ba6f-3b0615ee9602/" +
            "0C09F2611660441084CE0DF425C51C11E147E6447963C3690F97E0B25C55ED64/" +
            "VC_redist.x86.exe",
        fileName = "vc_redist_2022_x86.exe",
        size = 13_953_392L,
        sha256 = "0c09f2611660441084ce0df425c51c11e147e6447963c3690f97e0b25c55ed64",
        mode = RedistInstallMode.DirectExe(listOf("/install", "/quiet", "/norestart")),
    )

    public val VC2013_X64: RedistPackage = RedistPackage(
        id = "vcrun2013_x64",
        title = "Visual C++ 2013 (64-bit)",
        shortTitle = "VC++ 2013 (64-bit)",
        url =
        "https://download.visualstudio.microsoft.com/download/pr/" +
            "10912041/cee5d6bca2ddbcd039da727bf4acb48a/vcredist_x64.exe",
        fileName = "vcredist_2013_x64.exe",
        size = 7_200_744L,
        sha256 = "a4bba7701e355ae29c403431f871a537897c363e215cafe706615e270984f17c",
        mode = RedistInstallMode.DirectExe(listOf("/install", "/quiet", "/norestart")),
    )

    public val VC2013_X86: RedistPackage = RedistPackage(
        id = "vcrun2013_x86",
        title = "Visual C++ 2013 (32-bit)",
        shortTitle = "VC++ 2013 (32-bit)",
        url =
        "https://download.visualstudio.microsoft.com/download/pr/" +
            "10912113/5da66ddebb0ad32ebd4b922fd82e8e25/vcredist_x86.exe",
        fileName = "vcredist_2013_x86.exe",
        size = 6_510_136L,
        sha256 = "53b605d1100ab0a88b867447bbf9274b5938125024ba01f5105a9e178a3dcdbd",
        mode = RedistInstallMode.DirectExe(listOf("/install", "/quiet", "/norestart")),
    )

    public val VC2010_X64: RedistPackage = RedistPackage(
        id = "vcrun2010_x64",
        title = "Visual C++ 2010 SP1 (64-bit)",
        shortTitle = "VC++ 2010 (64-bit)",
        url =
        "https://download.microsoft.com/download/1/6/5/" +
            "165255E7-1014-4D0A-B094-B6A430A6BFFC/vcredist_x64.exe",
        fileName = "vcredist_2010_x64.exe",
        size = 10_277_328L,
        sha256 = "f3b7a76d84d23f91957aa18456a14b4e90609e4ce8194c5653384ed38dada6f3",
        mode = RedistInstallMode.DirectExe(listOf("/q", "/norestart")),
    )

    public val VC2010_X86: RedistPackage = RedistPackage(
        id = "vcrun2010_x86",
        title = "Visual C++ 2010 SP1 (32-bit)",
        shortTitle = "VC++ 2010 (32-bit)",
        url =
        "https://download.microsoft.com/download/1/6/5/" +
            "165255E7-1014-4D0A-B094-B6A430A6BFFC/vcredist_x86.exe",
        fileName = "vcredist_2010_x86.exe",
        size = 8_993_744L,
        sha256 = "99dce3c841cc6028560830f7866c9ce2928c98cf3256892ef8e6cf755147b0d8",
        mode = RedistInstallMode.DirectExe(listOf("/q", "/norestart")),
    )

    public val DIRECTX_JUN2010: RedistPackage = RedistPackage(
        id = "directx_jun2010",
        title = "DirectX End-User Runtimes (June 2010)",
        shortTitle = "DirectX 9/10/11",
        url =
        "https://download.microsoft.com/download/8/4/A/" +
            "84A35BF1-DAFE-4AE8-82AF-AD2AE20B6B14/directx_Jun2010_redist.exe",
        fileName = "directx_Jun2010_redist.exe",
        size = 100_275_120L,
        sha256 = "053f76dcbb28802e23341b6a787e3b0791c0fa5c8d4d011b1044172dbf89c73b",
        mode = RedistInstallMode.DirectXSelfExtractor,
    )

    public val D3DCOMPILER_47_X64: RedistPackage = RedistPackage(
        id = "d3dcompiler_47_x64",
        title = "Direct3D HLSL Compiler 47 (64-bit)",
        shortTitle = "d3dcompiler_47 (64-bit)",
        url =
        "https://download.microsoft.com/download/B/0/C/" +
            "B0C80BA3-8AD6-4958-810B-6882485230B5/standalonesdk/Installers/" +
            "61d57a7a82309cd161a854a6f4619e52.cab",
        fileName = "d3dcompiler_47_x64.cab",
        size = 1_776_364L,
        sha256 = "f736e161547095bb8d98c636b85fdfeb4070fefeee3c3745db3ce88f6eb1d9de",
        mode = RedistInstallMode.CabDll(
            cabEntry = "fil3585cb2ea5db13cc0838f8d06b5c9679",
            targetSubdir = "system32",
            dllName = "d3dcompiler_47.dll",
        ),
    )

    public val D3DCOMPILER_47_X86: RedistPackage = RedistPackage(
        id = "d3dcompiler_47_x86",
        title = "Direct3D HLSL Compiler 47 (32-bit)",
        shortTitle = "d3dcompiler_47 (32-bit)",
        url =
        "https://download.microsoft.com/download/B/0/C/" +
            "B0C80BA3-8AD6-4958-810B-6882485230B5/standalonesdk/Installers/" +
            "2630bae9681db6a9f6722366f47d055c.cab",
        fileName = "d3dcompiler_47_x86.cab",
        size = 1_488_323L,
        sha256 = "d0440eb81c532dc23639c0c63f2fcde9deddb23bb4cce01c19ac6b96cc3e269d",
        mode = RedistInstallMode.CabDll(
            cabEntry = "fila319f706acfa16d6707473ebf29bdc7f",
            targetSubdir = "syswow64",
            dllName = "d3dcompiler_47.dll",
        ),
    )

    public val all: List<RedistPackage> =
        listOf(
            VC2022_X64,
            VC2022_X86,
            VC2013_X64,
            VC2013_X86,
            VC2010_X64,
            VC2010_X86,
            DIRECTX_JUN2010,
            D3DCOMPILER_47_X64,
            D3DCOMPILER_47_X86,
        )

    private val byId = all.associateBy { it.id }

    public operator fun get(id: String): RedistPackage? = byId[id]

    /** Common redistributables offered on a game's Prefix panel, tailored to its binary arch. */
    public fun primaryForArch(arch: PeArch): List<RedistPackage> = if (arch == PeArch.X86) {
        listOf(VC2022_X86, DIRECTX_JUN2010, D3DCOMPILER_47_X86, VC2013_X86, VC2010_X86)
    } else {
        listOf(VC2022_X64, DIRECTX_JUN2010, D3DCOMPILER_47_X64, VC2013_X64, VC2010_X64)
    }

    /** Maps a missing DLL name from Wine's loader log to the official redistributable that provides it. */
    public fun matchDll(dllName: String, arch: PeArch? = null): RedistPackage? {
        val base = dllName.trim().lowercase().removeSuffix(".dll")
        if (base.isEmpty()) return null
        val x86 = arch == PeArch.X86
        return when {
            base.startsWith("vcruntime140") ||
                base.startsWith("msvcp140") ||
                base == "concrt140" ||
                base == "vcomp140" ||
                base.startsWith("mfc140") ||
                base == "vccorlib140" ||
                base == "ucrtbase" -> if (x86) VC2022_X86 else VC2022_X64

            base == "msvcp120" ||
                base == "msvcr120" ||
                base == "vcomp120" ||
                base.startsWith("mfc120") ||
                base == "atl120" -> if (x86) VC2013_X86 else VC2013_X64

            base == "msvcp100" ||
                base == "msvcr100" ||
                base == "vcomp100" ||
                base.startsWith("mfc100") ||
                base == "atl100" -> if (x86) VC2010_X86 else VC2010_X64

            base == "d3dcompiler_47" -> if (x86) D3DCOMPILER_47_X86 else D3DCOMPILER_47_X64

            base.startsWith("d3dx9_") ||
                base.startsWith("d3dx10_") ||
                base.startsWith("d3dx11_") ||
                base.startsWith("d3dcompiler_") ||
                base in setOf("xinput1_1", "xinput1_2", "xinput1_3") ||
                base.startsWith("xaudio2_") ||
                base.startsWith("xactengine") ||
                base.startsWith("xapofx") ||
                base.startsWith("x3daudio") -> DIRECTX_JUN2010

            else -> null
        }
    }

    /** Maps a per-game fix `addons` slug (e.g. `vcrun2022`, `d3dx9_43`) to a [RedistPackage]. */
    public fun forAddonSlug(slug: String, arch: PeArch? = null): RedistPackage? {
        val x86 = arch == PeArch.X86
        return when (slug.trim().lowercase()) {
            "vcrun2022", "vcrun2019", "vcrun2017", "vcrun2015", "ucrtbase2019", "mfc140" ->
                if (x86) VC2022_X86 else VC2022_X64
            "vcrun2013" -> if (x86) VC2013_X86 else VC2013_X64
            "vcrun2010" -> if (x86) VC2010_X86 else VC2010_X64
            "d3dcompiler_47" -> if (x86) D3DCOMPILER_47_X86 else D3DCOMPILER_47_X64
            "directx_jun2010", "d3dx9", "d3dx9_43", "d3dx10", "d3dx11_43", "d3dcompiler_43", "d3dcompiler_42", "xact" ->
                DIRECTX_JUN2010
            else -> byId[slug.trim().lowercase()]
        }
    }

    /** Formats a host [File] as a Wine `Z:` path for generated `.bat` scripts. */
    public fun toDosPath(file: File): String = "Z:" + file.absolutePath.replace('/', '\\')
}
