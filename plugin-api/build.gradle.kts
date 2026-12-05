plugins {
    id("amphora.android.library")
    id("amphora.android.publishing")
}

// The game-source plugin contract (docs/research/17-PLUGIN-ARCHITECTURE.md):
// structured AIDL plus thin Kotlin wrappers on the plain Android SDK.
android {
    namespace = "build.amphora.plugin"

    buildFeatures {
        aidl = true
    }

    // Ship the .aidl sources in the AAR so other AIDL backends (NDK/Rust) and
    // later contract modules can import the same types.
    aidlPackagedList +=
        fileTree("src/main/aidl").matching { include("**/*.aidl") }.map {
            it.relativeTo(file("src/main/aidl")).invariantSeparatorsPath
        }
}

// amphora.android.library adds kotlinx-coroutines to every library; the plugin
// contract is plain Binder + ParcelFileDescriptor, so drop it to keep the
// published POM free of anything but the Kotlin stdlib.
configurations.named("implementation") {
    dependencies.removeIf { it.group == "org.jetbrains.kotlinx" }
}
