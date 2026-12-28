# Keep JNI native bridge methods and DTOs intact
-keep class com.tvguardian.antiaddiction.nativebridge.NativeQuizBridge {
    *;
}
-keep class com.tvguardian.antiaddiction.nativebridge.** { *; }

# Keep Android components declared in AndroidManifest.xml
-keep class com.tvguardian.antiaddiction.TvGuardianApp { *; }
-keep class com.tvguardian.antiaddiction.ui.MainActivity { *; }
-keep class com.tvguardian.antiaddiction.platform.alarm.WatchEndReceiver { *; }
-keep class com.tvguardian.antiaddiction.platform.boot.BootReceiver { *; }
-keep class com.tvguardian.antiaddiction.platform.kiosk.GuardianDeviceAdminReceiver { *; }
-keep class com.tvguardian.antiaddiction.platform.guard.TvGuardService { *; }
-keep class com.tvguardian.antiaddiction.platform.guard.GuardianAccessibilityService { *; }

# Keep Room generated implementations and entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**
