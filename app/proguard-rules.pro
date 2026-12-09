# UniFFI bindings call through JNA by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.foxy.** { *; }
-dontwarn java.awt.**
