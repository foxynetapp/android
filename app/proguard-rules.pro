# UniFFI bindings call through JNA by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.foxy.** { *; }
-dontwarn java.awt.**
# JNA holds callbacks weakly; R8 drops the write-only Engines.host, so Go's open_tun/protect get 0 after a GC.
# A rule here rather than @Keep: no androidx.annotation dependency, and it sits with the other JNA rules.
-keepclassmembers class net.foxynet.foxy.engine.Engines { *** host; }
