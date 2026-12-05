# R8 rules for testing the minified release (-Pamphora.sample.testRelease=true).
# build.gradle.kts applies this file to the test APK and, for that build only, to
# the app APK too. A normal release never sees it. It keeps nothing from
# build.amphora.sdk: SampleHostTest goes through SampleActivity's Views alone.

# The runner and JUnit use these from the app APK, so R8 must not strip them.
-keep class androidx.tracing.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }

# R8 inlines the R.id and R.string constants into SampleActivity and then deletes
# R$*, but the test still references them.
-keep class build.amphora.sample.R$* { *; }

# androidx.test refers to ErrorProne annotations that are only needed at compile time.
-dontwarn com.google.errorprone.annotations.**
