pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// -Pamphora.sample.useMavenLocal=true makes :sample resolve the published AARs
// from ~/.m2 instead of project(":sdk"); CI proves the AAR embeds standalone.
val sampleUseMavenLocal = providers.gradleProperty("amphora.sample.useMavenLocal").orNull == "true"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        if (sampleUseMavenLocal) mavenLocal()
    }
}

rootProject.name = "amphora"

// :sdk is the engine (runtime, prefixes, settings, sessions, the game window);
// :app is a thin shell on its public API; :ui is the design system both use.
// :sample is a second host on :sdk alone (no :ui), proving the SDK embeds.
include(":ui")
// :core packages the Rust workspace in core/ (amphora-core, D20) for Android:
// UniFFI bindings plus libamphora_core.so. :sdk uses it as an implementation detail.
include(":core")
project(":core").projectDir = file("core/android")
include(":sdk")
include(":app")
include(":sample")
// :plugin-api is the game-source plugin contract (17-PLUGIN-ARCHITECTURE): AIDL,
// DTOs and the plugin-side base classes, published standalone with zero
// :sdk / :ui / Compose / coroutines dependencies so Companion APKs stay lean.
include(":plugin-api")
// :plugin-host runs plugins on top of :sdk's public API: discovery, certificate
// pinning, the host-side file broker and install orchestration. :app depends on
// it; :sample must not (it guards the zero-plugin embeddability gate).
include(":plugin-host")
// :plugin-fixture is the in-tree Companion Plugin APK (built-in + optional HTTP
// catalog) that doubles as the TCK target; :plugin-tck is the conformance suite
// any plugin APK runs against. Both use :plugin-api alone.
include(":plugin-fixture")
include(":plugin-tck")
