package com.tvguardian.antiaddiction.platform.guard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import com.tvguardian.antiaddiction.platform.boot.BootGuardPreferences
import com.tvguardian.antiaddiction.platform.boot.SystemHomeExitHelper
import com.tvguardian.antiaddiction.platform.packagecatalog.TvAppCatalog

/**
 * Optional low-overhead AccessibilityService tailored for Skyworth / Haier smart TVs:
 * 1. Automatically bound by Android system_server after reboot (even when OEM ROMs throttle BOOT_COMPLETED),
 *    so it wakes TvGuardService reliably on startup.
 * 2. Detects foreground app transitions immediately on TYPE_WINDOW_STATE_CHANGED without reading window content.
 */
class GuardianAccessibilityService : AccessibilityService() {

    private var cachedKnownPackages: Set<String> = emptySet()
    private var lastCatalogRefreshMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnected = true
        val prefs = BootGuardPreferences(this)
        if (prefs.isGuardEnabled() && prefs.hasParentPin() && !prefs.isTransientExitActive()) {
            TvGuardService.ensureStarted(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || pkg in GuardPolicyEvaluator.SYSTEM_ESSENTIAL_PACKAGES) return
        if (isInputMethodPackage(pkg)) return

        if (pkg != packageName && pkg !in GuardPolicyEvaluator.SETTINGS_AND_INSTALLER_PACKAGES) {
            refreshPackageCacheIfNeeded()
            if (pkg !in cachedKnownPackages && !TvPermissionHelper.hasUsageStatsPermission(this)) {
                // Ignore transient vendor OSD/volume popups that are neither launchable apps nor OEM launchers.
                return
            }
        }

        GuardRuntimeState.updateForegroundPackage(pkg)
        if (pkg == packageName) {
            TvGuardService.dismissOverlay(this)
        } else {
            val prefs = BootGuardPreferences(this)
            if (prefs.isGuardEnabled() && prefs.hasParentPin() && !prefs.isTransientExitActive()) {
                TvGuardService.notifyForegroundChanged(this)
            }
        }
    }

    override fun onInterrupt() {
        // No continuous state held
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        return super.onUnbind(intent)
    }

    private fun isInputMethodPackage(pkg: String): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
        return try {
            imm.enabledInputMethodList.any { it.packageName == pkg }
        } catch (_: Throwable) {
            false
        }
    }

    private fun refreshPackageCacheIfNeeded() {
        val now = System.currentTimeMillis()
        if (now - lastCatalogRefreshMs < CATALOG_REFRESH_INTERVAL_MS && cachedKnownPackages.isNotEmpty()) {
            return
        }
        lastCatalogRefreshMs = now
        val launchable = TvAppCatalog(this).queryLaunchableApps().map { it.packageName }
        val oemHomes = SystemHomeExitHelper.findOriginalTvLaunchers(this).map { it.packageName }
        cachedKnownPackages = (launchable + oemHomes).toSet()
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        private const val CATALOG_REFRESH_INTERVAL_MS = 60_000L
    }
}
