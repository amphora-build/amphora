plugins {
    id("amphora.android.application")
}

// A second host on :sdk's public API alone: plain Views, no :ui, no Compose.
android {
    namespace = "app.amphora.sample"

    defaultConfig {
        applicationId = "app.amphora.sample"
        versionCode = 1
        versionName = "0.1.3"
    }
}

dependencies {
    implementation(project(":sdk"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)
}
