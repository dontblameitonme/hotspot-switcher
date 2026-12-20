# Keep Shizuku, HiddenApiBypass, and hotspot reflection helpers intact
-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class com.local.hotspotswitcher.hotspot.** { *; }
-keep class com.local.hotspotswitcher.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn org.lsposed.hiddenapibypass.**
