# Keep JNI native bridge methods intact
-keep class com.tvguardian.antiaddiction.nativebridge.NativeQuizBridge {
    native <methods>;
}
