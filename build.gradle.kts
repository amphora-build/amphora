// Plugin versions are pinned here (apply false); the convention plugins in
// build-logic apply them to modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless)
}

// Passed explicitly rather than through .editorconfig discovery, which Spotless
// resolves per file; .editorconfig carries the same values for the IDE.
val ktlintRules =
    mapOf(
        "ktlint_code_style" to "intellij_idea",
        "max_line_length" to "120",
        "ij_kotlin_allow_trailing_comma" to "true",
        "ij_kotlin_allow_trailing_comma_on_call_site" to "true",
        // Composables are PascalCase by convention; tests name what they exercise.
        "ktlint_function_naming_ignore_when_annotated_with" to "Composable,Preview,Test",
    )

spotless {
    kotlin {
        target(
            "app/src/*/kotlin/**/*.kt",
            "sdk/src/*/kotlin/**/*.kt",
            "ui/src/*/kotlin/**/*.kt",
            "sample/src/*/kotlin/**/*.kt",
            "plugin-api/src/*/kotlin/**/*.kt",
            "plugin-host/src/*/kotlin/**/*.kt",
            "plugin-fixture/src/*/kotlin/**/*.kt",
            "plugin-tck/src/*/kotlin/**/*.kt",
            "build-logic/convention/src/*/kotlin/**/*.kt",
        )
        ktlint(libs.versions.ktlint.get()).editorConfigOverride(ktlintRules)
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target(
            "*.gradle.kts",
            "app/*.gradle.kts",
            "sdk/*.gradle.kts",
            "core/android/*.gradle.kts",
            "ui/*.gradle.kts",
            "sample/*.gradle.kts",
            "plugin-api/*.gradle.kts",
            "plugin-host/*.gradle.kts",
            "plugin-fixture/*.gradle.kts",
            "plugin-tck/*.gradle.kts",
            "build-logic/*.gradle.kts",
            "build-logic/convention/*.gradle.kts",
        )
        ktlint(libs.versions.ktlint.get()).editorConfigOverride(ktlintRules)
        trimTrailingWhitespace()
        endWithNewline()
    }
}
