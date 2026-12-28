package com.tvguardian.antiaddiction.platform.guard

import android.os.SystemClock

/**
 * In-memory runtime signals shared across MainActivity, TvGuardService, and GuardianAccessibilityService.
 */
object GuardRuntimeState {
    @Volatile
    var isMainActivityForeground: Boolean = false

    @Volatile
    private var settingsBypassUntilElapsedMs: Long = 0L

    @Volatile
    private var lastObservedForegroundPackage: String? = null

    @Volatile
    private var lastObservedAtElapsedMs: Long = 0L

    @Volatile
    private var lastInterceptElapsedMs: Long = 0L

    fun grantSettingsBypass(durationMs: Long = DEFAULT_SETTINGS_BYPASS_MS) {
        val until = SystemClock.elapsedRealtime() + durationMs
        if (until > settingsBypassUntilElapsedMs) {
            settingsBypassUntilElapsedMs = until
        }
    }

    fun clearSettingsBypass() {
        settingsBypassUntilElapsedMs = 0L
    }

    fun isSettingsBypassActive(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        return nowElapsedMs < settingsBypassUntilElapsedMs
    }

    fun updateForegroundPackage(packageName: String?) {
        if (!packageName.isNullOrBlank()) {
            lastObservedForegroundPackage = packageName
            lastObservedAtElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    fun getRecentAccessibilityPackage(maxAgeMs: Long = 10_000L): String? {
        val pkg = lastObservedForegroundPackage ?: return null
        val age = SystemClock.elapsedRealtime() - lastObservedAtElapsedMs
        return if (age in 0..maxAgeMs) pkg else null
    }

    fun tryAcquireInterceptSlot(cooldownMs: Long = 1_200L): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastInterceptElapsedMs < cooldownMs) return false
        lastInterceptElapsedMs = now
        return true
    }

    private const val DEFAULT_SETTINGS_BYPASS_MS = 300_000L
}
