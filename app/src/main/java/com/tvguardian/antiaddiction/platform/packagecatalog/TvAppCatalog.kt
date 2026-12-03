package com.tvguardian.antiaddiction.platform.packagecatalog

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

data class TvAppInfo(
    val packageName: String,
    val activityName: String,
    val label: String,
    val isLeanbackNative: Boolean
)

sealed interface LaunchResult {
    data object Launched : LaunchResult
    data class Failed(val reason: String) : LaunchResult
}

class TvAppCatalog(private val context: Context) {

    private val blockedSystemPackages = setOf(
        "com.android.tv.settings",
        "com.android.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    fun queryLaunchableApps(whitelist: Set<String>? = null): List<TvAppInfo> {
        val pm = context.packageManager
        val discovered = LinkedHashMap<String, TvAppInfo>()

        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (ri in pm.queryIntentActivities(leanbackIntent, PackageManager.MATCH_ALL)) {
            val pkg = ri.activityInfo.packageName
            if (pkg == context.packageName || pkg in blockedSystemPackages) continue
            if (whitelist != null && pkg !in whitelist) continue
            discovered[pkg] = TvAppInfo(
                packageName = pkg,
                activityName = ri.activityInfo.name,
                label = ri.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg },
                isLeanbackNative = true
            )
        }
        return discovered.values.sortedBy { it.label.lowercase() }
    }

    fun launch(app: TvAppInfo): LaunchResult {
        return try {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                component = ComponentName(app.packageName, app.activityName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = context.packageManager.resolveActivity(intent, 0)
                ?: return LaunchResult.Failed("Target app activity no longer available: ${app.packageName}")
            if (!resolved.activityInfo.enabled) {
                return LaunchResult.Failed("Target app is disabled: ${app.packageName}")
            }
            context.startActivity(intent)
            LaunchResult.Launched
        } catch (ex: Exception) {
            LaunchResult.Failed(ex.message ?: "Unable to launch ${app.label}")
        }
    }
}
