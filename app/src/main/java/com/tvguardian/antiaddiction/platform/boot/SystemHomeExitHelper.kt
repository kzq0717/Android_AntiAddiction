package com.tvguardian.antiaddiction.platform.boot

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.tvguardian.antiaddiction.platform.kiosk.KioskPolicyController

data class OemHomeLauncher(
    val packageName: String,
    val activityName: String,
    val label: String
)

/**
 * Safely exits TV Guardian back to the TV's original OEM system desktop (Haier/Xiaomi/Hisense/TCL/Android TV)
 * and opens Android Home/Default Launcher settings for one-step auto-boot setup or removal.
 */
object SystemHomeExitHelper {

    fun findOriginalTvLaunchers(context: Context): List<OemHomeLauncher> {
        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }

        val allResolved = if (resolved.isEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(homeIntent, 0)
            }
        } else {
            resolved
        }

        return allResolved
            .mapNotNull { info ->
                val ai = info.activityInfo ?: return@mapNotNull null
                val pkg = ai.packageName ?: return@mapNotNull null
                if (pkg == context.packageName || pkg == "android") return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                OemHomeLauncher(
                    packageName = pkg,
                    activityName = ai.name,
                    label = label
                )
            }
            .distinctBy { "${it.packageName}/${it.activityName}" }
    }

    /**
     * Releases any active Lock Task and transitions cleanly to the TV's original OEM desktop.
     */
    fun exitToOriginalTvHome(activity: Activity, kioskController: KioskPolicyController): Boolean {
        try {
            activity.stopLockTask()
        } catch (_: Throwable) {
            // Not currently in Lock Task mode; safe to ignore.
        }
        if (kioskController.isDeviceOwner()) {
            kioskController.releaseLockTaskForParentExit()
        }

        val oemLauncher = findOriginalTvLaunchers(activity).firstOrNull()
        if (oemLauncher != null) {
            val launchIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                component = ComponentName(oemLauncher.packageName, oemLauncher.activityName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            try {
                activity.startActivity(launchIntent)
                activity.finishAffinity()
                return true
            } catch (_: Throwable) {
                // Fall through to generic moveTaskToBack + finishAffinity.
            }
        }

        activity.moveTaskToBack(true)
        activity.finishAffinity()
        return false
    }

    /**
     * Opens system Default Home Launcher settings (with safe fallback to general TV Settings).
     */
    fun openDefaultHomeSettings(context: Context): Boolean {
        val candidates = buildList {
            add(Intent(Settings.ACTION_HOME_SETTINGS))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
            add(Intent(Settings.ACTION_SETTINGS))
        }
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    return true
                }
            } catch (_: Throwable) {
                // Try next fallback settings screen.
            }
        }
        return false
    }
}
