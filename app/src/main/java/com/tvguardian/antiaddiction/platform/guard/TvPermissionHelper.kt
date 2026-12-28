package com.tvguardian.antiaddiction.platform.guard

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat

data class GuardReadinessSnapshot(
    val hasParentPin: Boolean,
    val guardEnabled: Boolean,
    val canDrawOverlays: Boolean,
    val hasUsageStats: Boolean,
    val accessibilityEnabled: Boolean,
    val canScheduleExactAlarms: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val notificationsEnabled: Boolean,
    val isDefaultHome: Boolean
) {
    val hasForegroundDetector: Boolean
        get() = hasUsageStats || accessibilityEnabled

    val coreReady: Boolean
        get() = hasParentPin && (isDefaultHome || (canDrawOverlays && hasForegroundDetector))

    val score: Int
        get() = listOf(
            hasParentPin,
            canDrawOverlays,
            hasForegroundDetector,
            accessibilityEnabled,
            canScheduleExactAlarms,
            ignoringBatteryOptimizations || isDefaultHome
        ).count { it }

    val maxScore: Int
        get() = 6
}

/**
 * Inspects and opens Android TV / Skyworth / Haier permission settings safely across API 21-35.
 */
object TvPermissionHelper {

    fun inspect(
        context: Context,
        hasParentPin: Boolean,
        guardEnabled: Boolean,
        isDefaultHome: Boolean
    ): GuardReadinessSnapshot {
        return GuardReadinessSnapshot(
            hasParentPin = hasParentPin,
            guardEnabled = guardEnabled,
            canDrawOverlays = canDrawOverlays(context),
            hasUsageStats = hasUsageStatsPermission(context),
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            canScheduleExactAlarms = canScheduleExactAlarms(context),
            ignoringBatteryOptimizations = isIgnoringBatteryOptimizations(context),
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            isDefaultHome = isDefaultHome
        )
    }

    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        if (mode == AppOpsManager.MODE_ALLOWED) return true
        if (mode == AppOpsManager.MODE_DEFAULT) {
            return context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (GuardianAccessibilityService.isConnected) return true
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabledList = try {
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        val expectedComponent = ComponentName(context, GuardianAccessibilityService::class.java)
        val matchedViaManager = enabledList.any { info ->
            val si = info.resolveInfo?.serviceInfo ?: return@any false
            si.packageName == context.packageName && si.name == expectedComponent.className
        }
        if (matchedViaManager) return true

        val enabledVal = try {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        } catch (_: Throwable) {
            0
        }
        if (enabledVal != 1) return false
        val settingStr = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val fullName = expectedComponent.flattenToString()
        val shortName = expectedComponent.flattenToShortString()
        return settingStr.split(':').any { it.equals(fullName, ignoreCase = true) || it.equals(shortName, ignoreCase = true) }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun openOverlaySettings(context: Context): Boolean {
        GuardRuntimeState.grantSettingsBypass()
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
            add(appDetailsIntent(context))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return launchFirstResolvable(context, candidates)
    }

    fun openUsageStatsSettings(context: Context): Boolean {
        GuardRuntimeState.grantSettingsBypass()
        val candidates = buildList {
            add(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}")))
            add(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            add(appDetailsIntent(context))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return launchFirstResolvable(context, candidates)
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        GuardRuntimeState.grantSettingsBypass()
        val candidates = listOf(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchFirstResolvable(context, candidates)
    }

    fun openExactAlarmOrNotificationSettings(context: Context): Boolean {
        GuardRuntimeState.grantSettingsBypass()
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !canScheduleExactAlarms(context)) {
                add(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                )
            }
            add(appDetailsIntent(context))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return launchFirstResolvable(context, candidates)
    }

    fun openAutostartAndBatterySettings(context: Context): Boolean {
        GuardRuntimeState.grantSettingsBypass()
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isIgnoringBatteryOptimizations(context)) {
                add(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }
            // Skyworth / Coocaa / Haier common security & autostart screens (safe resolve + fallback)
            add(Intent().setComponent(ComponentName("com.coocaa.os.powermanager", "com.coocaa.os.powermanager.AutoStartActivity")))
            add(Intent().setComponent(ComponentName("com.tianci.security", "com.tianci.security.AutoStartActivity")))
            add(Intent().setComponent(ComponentName("com.haier.tv.helper", "com.haier.tv.helper.AutoStartActivity")))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            add(appDetailsIntent(context))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return launchFirstResolvable(context, candidates)
    }

    private fun appDetailsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    private fun launchFirstResolvable(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
                // Activity missing, unexported, or restricted by OEM; try next fallback.
            }
        }
        return false
    }
}
