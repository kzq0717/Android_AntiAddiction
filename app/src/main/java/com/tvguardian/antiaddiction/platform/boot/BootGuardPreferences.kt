package com.tvguardian.antiaddiction.platform.boot

import android.content.Context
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

    fun shouldAutoLaunchOnAction(action: String?, autoStartEnabled: Boolean): Boolean {
        if (!autoStartEnabled || action.isNullOrBlank()) return false
        return action in BOOT_LAUNCH_ACTIONS
    }
}

/**
 * Persists TV Guardian auto-boot switch and PBKDF2-salted Parent Exit PIN state.
 * Compatible with Android 5.0+ (API 21). Never stores plaintext PIN.
 */
class BootGuardPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoStartEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_START_ENABLED, true)

    fun setAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START_ENABLED, enabled).apply()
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
        private const val KEY_PIN_SALT = "parent_pin_salt"
        private const val KEY_PIN_HASH = "parent_pin_hash"
        private const val KEY_PIN_ITERATIONS = "parent_pin_iterations"
        private const val KEY_PIN_FAILED_ATTEMPTS = "parent_pin_failed_attempts"
        private const val KEY_PIN_LOCKOUT_UNTIL_MS = "parent_pin_lockout_until_ms"
    }
}
