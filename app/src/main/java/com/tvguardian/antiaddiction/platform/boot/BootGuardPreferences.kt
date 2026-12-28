package com.tvguardian.antiaddiction.platform.boot

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.tvguardian.antiaddiction.platform.guard.RebootStateChecker
import com.tvguardian.antiaddiction.security.pin.PinHashRecord

/**
 * Pure decision helper (JVM unit-testable) governing which system broadcast actions
 * should trigger automatic launch of TV Guardian after a TV reboot.
 */
object BootLaunchPolicy {
    const val ACTION_BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED"
    const val ACTION_LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
    const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"
    const val ACTION_MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    val BOOT_LAUNCH_ACTIONS: Set<String> = setOf(
        ACTION_BOOT_COMPLETED,
        ACTION_LOCKED_BOOT_COMPLETED,
        ACTION_QUICKBOOT_POWERON,
        ACTION_HTC_QUICKBOOT_POWERON,
        ACTION_MY_PACKAGE_REPLACED
    )

    val REBOOT_ONLY_ACTIONS: Set<String> = setOf(
        ACTION_BOOT_COMPLETED,
        ACTION_LOCKED_BOOT_COMPLETED,
        ACTION_QUICKBOOT_POWERON,
        ACTION_HTC_QUICKBOOT_POWERON
    )

    fun shouldAutoLaunchOnAction(action: String?, autoStartEnabled: Boolean): Boolean {
        if (!autoStartEnabled || action.isNullOrBlank()) return false
        return action in BOOT_LAUNCH_ACTIONS
    }
}

/**
 * Persists TV Guardian auto-boot switch, home-TV guard settings, transient per-boot exit flag,
 * and PBKDF2-salted Parent Exit PIN state. Compatible with Android 5.0+ (API 21).
 */
class BootGuardPreferences(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoStartEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_START_ENABLED, true)

    fun setAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START_ENABLED, enabled).apply()
    }

    fun isGuardEnabled(): Boolean = prefs.getBoolean(KEY_GUARD_ENABLED, true)

    fun setGuardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GUARD_ENABLED, enabled).apply()
    }

    fun isInterceptOemHomeEnabled(): Boolean = prefs.getBoolean(KEY_INTERCEPT_OEM_HOME, true)

    fun setInterceptOemHomeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INTERCEPT_OEM_HOME, enabled).apply()
    }

    fun isProtectSettingsEnabled(): Boolean = prefs.getBoolean(KEY_PROTECT_SETTINGS, true)

    fun setProtectSettingsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PROTECT_SETTINGS, enabled).apply()
    }

    /**
     * Marks a temporary parent exit that lasts ONLY for the current power/boot cycle.
     * Automatically clears after any TV reboot.
     */
    fun markTransientExitForCurrentBoot() {
        prefs.edit()
            .putBoolean(KEY_TRANSIENT_EXIT_ACTIVE, true)
            .putInt(KEY_TRANSIENT_EXIT_BOOT_COUNT, readSystemBootCount())
            .putLong(KEY_TRANSIENT_EXIT_ELAPSED_MS, SystemClock.elapsedRealtime())
            .apply()
    }

    fun clearTransientExit() {
        if (!prefs.contains(KEY_TRANSIENT_EXIT_ACTIVE)) return
        prefs.edit()
            .remove(KEY_TRANSIENT_EXIT_ACTIVE)
            .remove(KEY_TRANSIENT_EXIT_BOOT_COUNT)
            .remove(KEY_TRANSIENT_EXIT_ELAPSED_MS)
            .apply()
    }

    fun isTransientExitActive(): Boolean {
        val active = prefs.getBoolean(KEY_TRANSIENT_EXIT_ACTIVE, false)
        if (!active) return false
        val savedBootCount = prefs.getInt(KEY_TRANSIENT_EXIT_BOOT_COUNT, -1)
        val savedElapsedMs = prefs.getLong(KEY_TRANSIENT_EXIT_ELAPSED_MS, 0L)
        val sameBoot = RebootStateChecker.isSameBootSession(
            savedExitActive = true,
            savedBootCount = savedBootCount,
            currentBootCount = readSystemBootCount(),
            savedExitElapsedMs = savedElapsedMs,
            currentElapsedMs = SystemClock.elapsedRealtime()
        )
        if (!sameBoot) {
            clearTransientExit()
            return false
        }
        return true
    }

    private fun readSystemBootCount(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return -1
        return try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Throwable) {
            -1
        }
    }

    fun hasParentPin(): Boolean {
        val salt = prefs.getString(KEY_PIN_SALT, null)
        val hash = prefs.getString(KEY_PIN_HASH, null)
        return !salt.isNullOrBlank() && !hash.isNullOrBlank()
    }

    fun saveParentPin(record: PinHashRecord) {
        prefs.edit()
            .putString(KEY_PIN_SALT, record.saltBase64)
            .putString(KEY_PIN_HASH, record.derivedHashBase64)
            .putInt(KEY_PIN_ITERATIONS, record.iterations)
            .putInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_MS, 0L)
            .apply()
    }

    fun loadParentPin(): PinHashRecord? {
        val salt = prefs.getString(KEY_PIN_SALT, null) ?: return null
        val hash = prefs.getString(KEY_PIN_HASH, null) ?: return null
        if (salt.isBlank() || hash.isBlank()) return null
        val iterations = prefs.getInt(KEY_PIN_ITERATIONS, 65_536)
        return PinHashRecord(saltBase64 = salt, derivedHashBase64 = hash, iterations = iterations)
    }

    fun getPinFailedAttempts(): Int = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0)

    fun getPinLockoutUntilMs(): Long = prefs.getLong(KEY_PIN_LOCKOUT_UNTIL_MS, 0L)

    fun recordPinFailure(failedAttempts: Int, lockoutUntilMs: Long) {
        prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, failedAttempts)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_MS, lockoutUntilMs)
            .apply()
    }

    fun clearPinFailures() {
        prefs.edit()
            .putInt(KEY_PIN_FAILED_ATTEMPTS, 0)
            .putLong(KEY_PIN_LOCKOUT_UNTIL_MS, 0L)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "tvguardian_boot_and_parent_v13"
        private const val KEY_AUTO_START_ENABLED = "auto_start_on_boot"
        private const val KEY_GUARD_ENABLED = "home_tv_guard_enabled"
        private const val KEY_INTERCEPT_OEM_HOME = "intercept_oem_home"
        private const val KEY_PROTECT_SETTINGS = "protect_settings_app"
        private const val KEY_TRANSIENT_EXIT_ACTIVE = "transient_exit_active"
        private const val KEY_TRANSIENT_EXIT_BOOT_COUNT = "transient_exit_boot_count"
        private const val KEY_TRANSIENT_EXIT_ELAPSED_MS = "transient_exit_elapsed_ms"
        private const val KEY_PIN_SALT = "parent_pin_salt"
        private const val KEY_PIN_HASH = "parent_pin_hash"
        private const val KEY_PIN_ITERATIONS = "parent_pin_iterations"
        private const val KEY_PIN_FAILED_ATTEMPTS = "parent_pin_failed_attempts"
        private const val KEY_PIN_LOCKOUT_UNTIL_MS = "parent_pin_lockout_until_ms"
    }
}
