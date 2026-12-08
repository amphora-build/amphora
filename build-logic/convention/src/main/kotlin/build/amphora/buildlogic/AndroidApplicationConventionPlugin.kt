package build.amphora.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            extensions.configure<ApplicationExtension> {
                configureCommonAndroid()
                defaultConfig {
                    minSdk = SDK_MIN
                    targetSdk = SDK_TARGET
                    // The runtime is arm64-v8a only.
                    ndk { abiFilters += "arm64-v8a" }
                }
                androidResources {
                    localeFilters += setOf("en", "zh-rCN")
                }
                // One committed debug keystore (Android's public default credentials):
                // the generated ~/.android/debug.keystore differs per machine, and an
                // APK signed elsewhere cannot be installed over another one.
                val releaseKsPath = System.getenv("AMPHORA_KEYSTORE_PATH")
                val releaseKsPass = System.getenv("AMPHORA_KEYSTORE_PASSWORD")
                val releaseKeyAlias = System.getenv("AMPHORA_KEY_ALIAS")
                val releaseKeyPass = System.getenv("AMPHORA_KEY_PASSWORD")
                val hasReleaseSigning =
                    !releaseKsPath.isNullOrBlank() &&
                        file(releaseKsPath).isFile &&
                        !releaseKsPass.isNullOrBlank() &&
                        !releaseKeyAlias.isNullOrBlank() &&
                        !releaseKeyPass.isNullOrBlank()
                val requireReleaseSigning =
                    providers.gradleProperty("amphora.requireReleaseSigning").orNull == "true"
                if (requireReleaseSigning && !hasReleaseSigning) {
                    error(
                        "amphora.requireReleaseSigning=true requires AMPHORA_KEYSTORE_PATH (existing file), " +
                            "AMPHORA_KEYSTORE_PASSWORD, AMPHORA_KEY_ALIAS, and AMPHORA_KEY_PASSWORD.",
                    )
                }
                signingConfigs {
                    getByName("debug") {
                        storeFile = rootProject.layout.projectDirectory.file("app/debug.keystore").asFile
                        storePassword = "android"
                        keyAlias = "androiddebugkey"
                        keyPassword = "android"
                    }
                    if (hasReleaseSigning) {
                        create("release") {
                            storeFile = file(releaseKsPath!!)
                            storePassword = releaseKsPass
                            keyAlias = releaseKeyAlias
                            keyPassword = releaseKeyPass
                        }
                    }
                }
                buildTypes {
                    getByName("debug") {
                        signingConfig = signingConfigs.getByName("debug")
                    }
                    getByName("release") {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                        signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
                    }
                }
            }
            addCommonDependencies()
            registerEnglishStringsGeneration()
        }
    }
}
