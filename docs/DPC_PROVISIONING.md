# Device Owner / Lock Task 预置指南（MANAGED_KIOSK 试点）

仅当目标设备完成以下受控预置并实机验证通过后，才可将设备标记为 `MANAGED_KIOSK` 模式：

1. 在全新或恢复出厂设置、未登录系统账号的 Android TV / AOSP 盒子上开启开发者选项与 ADB 调试。
2. 安装本应用 APK：
   ```bash
   adb install -r app-debug.apk
   ```
3. 将 `GuardianDeviceAdminReceiver` 设为 Device Owner：
   ```bash
   adb shell dpm set-device-owner com.tvguardian.antiaddiction/.platform.kiosk.GuardianDeviceAdminReceiver
   ```
4. 验证 `DevicePolicyManager.isDeviceOwnerApp()` 返回 `true`，并测试：
   - 观看开始时调用 `enterWatchAllowlist(allowedPackages)`；
   - 观看结束时调用 `returnToStudyOnly()` 收回第三方应用任务；
   - 异常恢复流程（家长退出路径与移除 Device Owner 测试）。
