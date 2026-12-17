# JNA binds the UniFFI bindings by reflection: Structure fields, Library
# interface methods and callbacks are looked up by name from native code.
# java.awt is only referenced by JNA's desktop code paths.
-dontwarn java.awt.**
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class build.amphora.core.** { *; }
