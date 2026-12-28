package com.tvguardian.antiaddiction.platform.guard

/**
 * Pure JVM-testable reboot-boundary detector so a parent's "temporary exit for this power cycle"
 * automatically re-arms after any TV reboot (cold power loss, STR, or soft restart).
 */
object RebootStateChecker {
    fun isSameBootSession(
        savedExitActive: Boolean,
        savedBootCount: Int,
        currentBootCount: Int,
        savedExitElapsedMs: Long,
        currentElapsedMs: Long
    ): Boolean {
        if (!savedExitActive) return false
        if (savedBootCount > 0 && currentBootCount > 0) {
            return savedBootCount == currentBootCount
        }
        if (savedExitElapsedMs <= 0L) return false
        return currentElapsedMs >= savedExitElapsedMs
    }
}

data class GuardEvaluationInput(
    val foregroundPackage: String?,
    val ownPackage: String,
    val guardEnabled: Boolean,
    val hasParentPin: Boolean,
    val transientExitActive: Boolean,
    val superModeActive: Boolean,
    val settingsBypassActive: Boolean,
    val protectSettings: Boolean,
    val interceptOemHome: Boolean,
    val allowedWatchPackage: String?,
    val remainingWatchSeconds: Int,
    val saturdayReviewRequired: Boolean,
    val oemHomePackages: Set<String>
)

sealed interface GuardDecision {
    data object Allow : GuardDecision
    data class Intercept(val reason: String) : GuardDecision
}

/**
 * Pure decision engine for ordinary home TVs (Skyworth / Haier sideload mode).
 * Decides whether the current foreground package is allowed or must be pulled back to MainActivity.
 */
object GuardPolicyEvaluator {

    val SYSTEM_ESSENTIAL_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.bluetooth",
        "com.android.providers.settings",
        "com.android.providers.media",
        "com.android.inputmethod.latin"
    )

    val SETTINGS_AND_INSTALLER_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.android.tv.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.miui.securitycenter",
        "com.coocaa.os.settings",
        "com.tianci.setting",
        "com.haier.tv.settings"
    )

    fun evaluate(input: GuardEvaluationInput): GuardDecision {
        // Never trap the user before a Parent PIN is configured, or while parent intentionally paused/exited.
        if (!input.guardEnabled || !input.hasParentPin || input.transientExitActive || input.superModeActive) {
            return GuardDecision.Allow
        }

        val pkg = input.foregroundPackage?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == input.ownPackage) {
            return GuardDecision.Allow
        }

        if (pkg in SYSTEM_ESSENTIAL_PACKAGES) {
            return GuardDecision.Allow
        }

        if (pkg in SETTINGS_AND_INSTALLER_PACKAGES) {
            return if (input.settingsBypassActive || !input.protectSettings) {
                GuardDecision.Allow
            } else {
                GuardDecision.Intercept("SETTINGS_PROTECTED")
            }
        }

        if (input.saturdayReviewRequired) {
            if (pkg in input.oemHomePackages && !input.interceptOemHome) {
                return GuardDecision.Allow
            }
            return GuardDecision.Intercept("SATURDAY_REVIEW_GATE")
        }

        val activeAllowed = input.allowedWatchPackage
        if (!activeAllowed.isNullOrBlank() && input.remainingWatchSeconds > 0) {
            if (pkg == activeAllowed) {
                return GuardDecision.Allow
            }
            if (pkg in input.oemHomePackages) {
                return if (input.interceptOemHome) {
                    GuardDecision.Intercept("RETURN_FROM_WATCH")
                } else {
                    GuardDecision.Allow
                }
            }
            return GuardDecision.Intercept("UNAUTHORIZED_APP")
        }

        if (pkg in input.oemHomePackages) {
            return if (input.interceptOemHome) {
                GuardDecision.Intercept("OEM_HOME_GUARD")
            } else {
                GuardDecision.Allow
            }
        }

        return GuardDecision.Intercept("NO_WATCH_TIME")
    }
}
