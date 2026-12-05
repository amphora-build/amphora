plugins {
    id("amphora.android.library")
    id("amphora.android.publishing")
    id("amphora.android.compose")
}

android {
    namespace = "build.amphora.ui"
}

dependencies {
    // Components take Modifier, Color and Material 3 types: consumers compile against Compose.
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.material3)
}
