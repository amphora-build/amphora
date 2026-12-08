package build.amphora.system

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.shell.Screen
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.Panel
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.Tag
import build.amphora.ui.theme.Amphora

private data class LicenseNotice(val name: String, val license: String, val detail: String, val source: String)

private val RUNTIME_LICENSES =
    listOf(
        LicenseNotice(
            name = "Amphora SDK, UI & App",
            license = "Apache-2.0",
            detail = "Embeddable Android engine host, design system, and companion plugin contract.",
            source = "github.com/amphora-build/amphora",
        ),
        LicenseNotice(
            name = "Wine / Valve Proton",
            license = "LGPL-2.1-or-later",
            detail = "Windows compatibility layer (ARM64EC / WoW64) with Android Bionic and wineandroid.drv patches.",
            source = "github.com/amphora-build/proton-wine",
        ),
        LicenseNotice(
            name = "FEX-Emu",
            license = "MIT",
            detail = "x86 / x86-64 to ARM64 binary translator (libarm64ecfex, libwow64fex).",
            source = "github.com/FEX-Emu/FEX",
        ),
        LicenseNotice(
            name = "DXVK",
            license = "zlib",
            detail = "Vulkan-based Direct3D 8 / 9 / 10 / 11 translation layer.",
            source = "github.com/doitsujin/dxvk",
        ),
        LicenseNotice(
            name = "vkd3d-proton",
            license = "LGPL-2.1-or-later",
            detail = "Direct3D 12 to Vulkan translation layer.",
            source = "github.com/HansKristian-Work/vkd3d-proton",
        ),
        LicenseNotice(
            name = "Mesa (Turnip & WGL / Zink)",
            license = "MIT",
            detail = "Open-source Adreno Vulkan driver (Turnip) and OpenGL-over-Vulkan (Zink).",
            source = "gitlab.freedesktop.org/mesa/mesa",
        ),
        LicenseNotice(
            name = "Valve Fossilize",
            license = "MIT",
            detail = "Vulkan pipeline recording layer and offline replay pre-warmer.",
            source = "github.com/ValveSoftware/Fossilize",
        ),
        LicenseNotice(
            name = "GnuTLS · Nettle · GMP",
            license = "LGPL-2.1+ / LGPL-3.0+",
            detail = "TLS and cryptography stack used by Wine bcrypt and secur32.",
            source = "gnutls.org · lysator.liu.se/~nisse/nettle · gmplib.org",
        ),
        LicenseNotice(
            name = "FFmpeg · GStreamer · GLib · dav1d",
            license = "LGPL-2.1+ / BSD-2-Clause",
            detail = "Audio and video decoding stack backing winegstreamer and winedmo (LGPL configuration).",
            source = "ffmpeg.org · gstreamer.freedesktop.org · code.videolan.org/videolan/dav1d",
        ),
        LicenseNotice(
            name = "Wine Mono (optional add-on)",
            license = "MIT / LGPL / MS-PL",
            detail = "Optional .NET Framework and XNA runtime downloaded on demand from WineHQ.",
            source = "github.com/wine-mono/wine-mono",
        ),
        LicenseNotice(
            name = "Noto Sans CJK · JetBrains Mono",
            license = "SIL OFL-1.1",
            detail = "Bundled CJK and monospace fallback fonts.",
            source = "github.com/notofonts/noto-cjk · github.com/JetBrains/JetBrainsMono",
        ),
    )

private val APP_LICENSES =
    listOf(
        LicenseNotice(
            name = "Kotlin · Coroutines · Serialization",
            license = "Apache-2.0",
            detail = "Kotlin standard library, structured concurrency, and JSON serialization.",
            source = "github.com/JetBrains/kotlin",
        ),
        LicenseNotice(
            name = "AndroidX & Jetpack Compose",
            license = "Apache-2.0",
            detail = "Jetpack UI toolkit, Navigation, Lifecycle, and Material 3 components.",
            source = "android.googlesource.com/platform/frameworks/support",
        ),
        LicenseNotice(
            name = "XZ for Java (org.tukaani:xz)",
            license = "0BSD / Public Domain",
            detail = "Pure-Java .tar.xz runtime archive decompression.",
            source = "tukaani.org/xz/java.html",
        ),
    )

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val colors = Amphora.colors
    Screen(
        title = stringResource(R.string.licenses_title),
        overline = "Licenses",
        subtitle = stringResource(R.string.licenses_subtitle),
        onBack = onBack,
    ) {
        item(key = "lgpl-note") {
            Panel(Modifier.fillMaxWidth()) {
                SectionHeader(stringResource(R.string.licenses_section_source), tag = "Source")
                Text(
                    stringResource(R.string.licenses_source_offer),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
        }
        item(key = "runtime") {
            LicenseGroupPanel(
                title = stringResource(R.string.licenses_section_runtime),
                tag = "Runtime",
                items = RUNTIME_LICENSES,
            )
        }
        item(key = "app") {
            LicenseGroupPanel(
                title = stringResource(R.string.licenses_section_app),
                tag = "Android",
                items = APP_LICENSES,
            )
        }
    }
}

@Composable
private fun LicenseGroupPanel(title: String, tag: String, items: List<LicenseNotice>) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(title, tag = tag)
        items.forEachIndexed { index, item ->
            if (index > 0) Hairline(Modifier.padding(vertical = 10.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                        modifier = Modifier.weight(1f),
                    )
                    Tag(item.license)
                }
                Text(
                    item.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    item.source,
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                )
            }
        }
    }
}
