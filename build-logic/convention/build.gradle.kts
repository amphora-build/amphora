plugins {
    `kotlin-dsl`
}

group = "build.amphora.buildlogic"

dependencies {
    implementation(libs.android.gradlePlugin)
    implementation(libs.kotlin.gradlePlugin)
    implementation(libs.compose.gradlePlugin)
    implementation(libs.serialization.gradlePlugin)
    implementation(libs.vanniktech.mavenPublish.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "amphora.android.application"
            implementationClass = "build.amphora.buildlogic.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "amphora.android.library"
            implementationClass = "build.amphora.buildlogic.AndroidLibraryConventionPlugin"
        }
        register("androidPublishing") {
            id = "amphora.android.publishing"
            implementationClass = "build.amphora.buildlogic.AndroidPublishingConventionPlugin"
        }
        register("androidRustLibrary") {
            id = "amphora.android.rust-library"
            implementationClass = "build.amphora.buildlogic.AndroidRustLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = "amphora.android.compose"
            implementationClass = "build.amphora.buildlogic.AndroidComposeConventionPlugin"
        }
    }
}
