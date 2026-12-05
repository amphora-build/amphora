# androidx.test references compile-only ErrorProne annotations when R8 runs on release androidTest.
-dontwarn com.google.errorprone.annotations.**

# Applied to the release *app* build only for `-Pamphora.sample.testRelease=true`
# (see build.gradle.kts): these classes ship inside the minified app APK, where
# the test runner and JUnit reach them — R8 must not strip them for the runner
# to boot on a minified host.
-keep class androidx.tracing.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
# R8 inlines R.id / R.string constants into SampleActivity and deletes the empty R$* classes.
-keep class app.amphora.sample.R$* { *; }
