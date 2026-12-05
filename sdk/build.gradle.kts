plugins {
    id("amphora.android.library")
    id("amphora.android.publishing")
    id("amphora.android.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "build.amphora.sdk"
}

tasks.withType<Test>().configureEach {
    System.getProperty("amphora.pbt.seed")?.let { systemProperty("amphora.pbt.seed", it) }
}

dependencies {
    // The public API is StateFlow and suspend functions: hosts compile against coroutines.
    api(libs.kotlinx.coroutines.android)
    implementation(project(":ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.tukaani.xz)
}
