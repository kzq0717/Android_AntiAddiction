package com.tvguardian.antiaddiction.platform.capability

import android.app.AlarmManager
import android.app.UiModeManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings

enum class ControlMode {
    UNSUPPORTED,
    BASIC,
    SOFT_HOME,
    MANAGED_KIOSK
}

data class DeviceCapabilitySnapshot(
    val apiLevel: Int,
    val releaseVersion: String,
    val manufacturer: String,
    val model: String,
    val isTv: Boolean,
    val hasLeanbackFeature: Boolean,
    val isDefaultHome: Boolean,
    val canScheduleExactAlarms: Boolean,
    val canWriteSystemSettings: Boolean,
    val isDeviceOwner: Boolean,
    val lockTaskPermitted: Boolean,
    val visibleLeanbackAppsCount: Int,
    val controlMode: ControlMode,
    val warnings: List<String>
)

object ControlModeResolver {
    fun resolve(
        apiLevel: Int,
        isTv: Boolean,
        isDefaultHome: Boolean,
        canScheduleExactAlarms: Boolean,
        isDeviceOwner: Boolean,
        lockTaskPermitted: Boolean,
        kioskVerifiedOnDevice: Boolean
    ): Pair<ControlMode, List<String>> {
        val warnings = mutableListOf<String>()
        if (apiLevel < 21) {
            warnings += "Android API $apiLevel below V1.2.1 minimum baseline (API 21)."
            return ControlMode.UNSUPPORTED to warnings
        }
        if (!isTv) {
            warnings += "Non-TV environment detected; Leanback remote layout may require TV hardware verification."
        }
        if (!canScheduleExactAlarms) {
            warnings += "SCHEDULE_EXACT_ALARM not granted; watch timer degrades to foreground/HOME reconciliation."
        }
        if (isDeviceOwner && lockTaskPermitted && kioskVerifiedOnDevice) {
            return ControlMode.MANAGED_KIOSK to warnings
        }
        if (isDeviceOwner && (!lockTaskPermitted || !kioskVerifiedOnDevice)) {
            warnings += "Device Owner present, but Lock Task allowlist not yet verified on this firmware; staying in SOFT_HOME."
        }
        if (isDefaultHome) {
            warnings += "SOFT_HOME active: HOME returns to TvGuardian, but background interruption of third-party video apps is not guaranteed on Android 10+."
            return ControlMode.SOFT_HOME to warnings
        }
        warnings += "App is not set as default HOME; running in BASIC learning mode."
        return ControlMode.BASIC to warnings
    }
}

interface DeviceCapabilityService {
    fun inspect(kioskVerifiedOnDevice: Boolean = false): DeviceCapabilitySnapshot
}

class AndroidDeviceCapabilityService(
    private val context: Context
) : DeviceCapabilityService {

    override fun inspect(kioskVerifiedOnDevice: Boolean): DeviceCapabilitySnapshot {
        val pm = context.packageManager
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTvMode = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val hasLeanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val isTv = isTvMode || hasLeanback

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolvedHome = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val isDefaultHome = resolvedHome?.activityInfo?.packageName == context.packageName

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val canExactAlarm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager?.canScheduleExactAlarms() == true
        } else {
            true
        }

        val canWriteSettings = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(context)
        } else {
            true
        }

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val isDeviceOwner = dpm?.isDeviceOwnerApp(context.packageName) == true
        val lockTaskPermitted = dpm?.isLockTaskPermitted(context.packageName) == true

        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val visibleLeanbackApps = pm.queryIntentActivities(leanbackIntent, 0)
            .count { it.activityInfo.packageName != context.packageName }

        val (mode, warnings) = ControlModeResolver.resolve(
            apiLevel = Build.VERSION.SDK_INT,
            isTv = isTv,
            isDefaultHome = isDefaultHome,
            canScheduleExactAlarms = canExactAlarm,
            isDeviceOwner = isDeviceOwner,
            lockTaskPermitted = lockTaskPermitted,
            kioskVerifiedOnDevice = kioskVerifiedOnDevice
        )

        return DeviceCapabilitySnapshot(
            apiLevel = Build.VERSION.SDK_INT,
            releaseVersion = Build.VERSION.RELEASE ?: "unknown",
            manufacturer = Build.MANUFACTURER ?: "unknown",
            model = Build.MODEL ?: "unknown",
            isTv = isTv,
            hasLeanbackFeature = hasLeanback,
            isDefaultHome = isDefaultHome,
            canScheduleExactAlarms = canExactAlarm,
            canWriteSystemSettings = canWriteSettings,
            isDeviceOwner = isDeviceOwner,
            lockTaskPermitted = lockTaskPermitted,
            visibleLeanbackAppsCount = visibleLeanbackApps,
            controlMode = mode,
            warnings = warnings
        )
    }
}
