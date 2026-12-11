package build.amphora.nav

import androidx.annotation.Keep
import kotlinx.serialization.Serializable

// Tabs are nested graphs, so the rail can tell which tab a screen belongs to.

@Serializable object LibraryGraph

@Serializable object StoreGraph

@Serializable object SettingsGraph

@Serializable object LibraryRoute

@Serializable data class GameRoute(val id: String)

@Serializable data class GameSettingsRoute(val id: String, val recommendedOnly: Boolean = false)

@Serializable object AddGameRoute

@Serializable data class BrowseRoute(val initialDir: String? = null, val pickFolder: Boolean = false)

/** The hidden center's two lists. Scan-scope exclusions live in the import screen's scan sheet. */
@Keep
enum class HiddenTab { Library, Discoveries }

/** [auto] lets the screen pick the first non-empty tab when the caller did not ask for one. */
@Serializable data class HiddenRoute(val tab: HiddenTab = HiddenTab.Library, val auto: Boolean = true)

@Serializable object SettingsRoute

@Serializable object SystemRoute

@Serializable object LicensesRoute

@Serializable object PluginsRoute

@Serializable data class PluginCatalogRoute(val pluginId: String)

@Serializable object LogsRoute

@Serializable data class LogRoute(val id: String)
