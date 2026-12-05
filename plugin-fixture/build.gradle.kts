plugins {
    id("amphora.android.application")
}

// The in-tree Companion Plugin APK (17-PLUGIN-ARCHITECTURE §6.1): a built-in
// deterministic catalog plus an optional local HTTP index, on :plugin-api alone.
// It is also the default target of :plugin-tck.
android {
    namespace = "build.amphora.plugin.fixture"

    defaultConfig {
        applicationId = "build.amphora.plugin.fixture"
        versionCode = 1
        versionName = "0.1.0"
    }
}

// amphora.android.application adds kotlinx-coroutines to every module; a plugin
// needs nothing beyond the contract and the plain Android SDK.
configurations.named("implementation") {
    dependencies.removeIf { it.group == "org.jetbrains.kotlinx" }
}

dependencies {
    implementation(project(":plugin-api"))
}
