plugins {
    id("amphora.android.library")
    id("amphora.android.publishing")
}

// Protocol conformance suite for game-source plugins (17-PLUGIN-ARCHITECTURE).
// main: the reusable TCK host harness (reference file broker, recording callback,
// discovery and size checks), published as build.amphora:amphora-plugin-tck.
// androidTest: PluginTckSuite, run against any installed plugin with
//   am instrument -w -e pluginPackage <package> build.amphora.plugin.tck.test/androidx.test.runner.AndroidJUnitRunner
android {
    namespace = "build.amphora.plugin.tck"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        // Run the suite under the host's package-visibility rules (API 30+ <queries>).
        targetSdk = 36
    }
}

// Like :plugin-api, the harness is plain Binder and threads: keep the POM free of coroutines.
configurations.named("implementation") {
    dependencies.removeIf { it.group == "org.jetbrains.kotlinx" }
}

dependencies {
    api(project(":plugin-api"))

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
