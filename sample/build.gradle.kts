plugins {
    id("amphora.android.application")
}

// A second host on :sdk's public API alone: plain Views, no :ui, no Compose.
android {
    namespace = "build.amphora.sample"

    defaultConfig {
        applicationId = "build.amphora.sample"
        versionCode = 1
        versionName = "0.1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8-minified embeddability gate: the release APK must shrink cleanly
            // against the published AAR. Signed like debug so CI can install it.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            testProguardFile("proguard-androidTest.pro")
            if (providers.gradleProperty("amphora.sample.testRelease").orNull == "true") {
                // The instrumentation runner and the kotlin-stdlib pieces it
                // calls live in the app APK: keep them only for the
                // release-under-test build; a normal release stays fully
                // shrunk (note: still zero -keep rules for build.amphora.sdk).
                proguardFile("proguard-androidTest.pro")
            }
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    if (providers.gradleProperty("amphora.sample.testRelease").orNull == "true") {
        testBuildType = "release"
    }
}

dependencies {
    // CI publishes :ui and :sdk to Maven Local, then rebuilds :sample with
    // -Pamphora.sample.useMavenLocal=true to prove the AAR embeds standalone.
    // The version mirrors PUBLISH_VERSION in build-logic's ConventionHelpers.
    if (providers.gradleProperty("amphora.sample.useMavenLocal").orNull == "true") {
        implementation("build.amphora:amphora-sdk:0.2.0")
    } else {
        implementation(project(":sdk"))
    }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
