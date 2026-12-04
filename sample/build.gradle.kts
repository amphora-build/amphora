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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    // CI publishes :ui and :sdk to Maven Local, then rebuilds :sample with
    // -Pamphora.sample.useMavenLocal=true to prove the AAR embeds standalone.
    // The version mirrors PUBLISH_VERSION in build-logic's ConventionHelpers.
    if (providers.gradleProperty("amphora.sample.useMavenLocal").orNull == "true") {
        implementation("app.amphora:amphora-sdk:0.1.3-SNAPSHOT")
    } else {
        implementation(project(":sdk"))
    }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
