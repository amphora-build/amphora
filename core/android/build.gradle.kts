plugins {
    id("amphora.android.rust-library")
    id("amphora.android.publishing")
}

// amphora-core for Android: the UniFFI bindings and libamphora_core.so (D20).
android {
    namespace = "build.amphora.core"
}

dependencies {
    // The bindings expose JNA types (Structure, Pointer) to their callers; the AAR
    // carries the Android libjnidispatch.so.
    api(variantOf(libs.jna) { artifactType("aar") })
}
