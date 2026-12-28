package com.tvguardian.antiaddiction

import com.tvguardian.antiaddiction.domain.policy.AppPolicy
import com.tvguardian.antiaddiction.domain.policy.HomeDestination
import com.tvguardian.antiaddiction.domain.policy.HomeRouter
import com.tvguardian.antiaddiction.domain.policy.LedgerEntryRecord
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.QuestionType
import com.tvguardian.antiaddiction.domain.policy.SubjectCode
import com.tvguardian.antiaddiction.domain.policy.TimeAccountCalculator
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.platform.boot.BootLaunchPolicy
import com.tvguardian.antiaddiction.platform.capability.ControlMode
import com.tvguardian.antiaddiction.platform.capability.ControlModeResolver
import com.tvguardian.antiaddiction.platform.guard.GuardDecision
import com.tvguardian.antiaddiction.platform.guard.GuardEvaluationInput
import com.tvguardian.antiaddiction.platform.guard.GuardPolicyEvaluator
import com.tvguardian.antiaddiction.platform.guard.RebootStateChecker
import com.tvguardian.antiaddiction.platform.input.RemoteKeyDebouncer
import com.tvguardian.antiaddiction.security.license.HardwareDeviceIdProvider
import com.tvguardian.antiaddiction.security.license.LicenseStatus
import com.tvguardian.antiaddiction.security.license.LicenseValidityEvaluator
import com.tvguardian.antiaddiction.security.pin.PinManager
import com.tvguardian.antiaddiction.security.pin.PinVerifyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorePoliciesTest {

    @Test
    fun gradeQuotasAlwaysSumTo30() {
        for (subject in SubjectCode.entries) {
            for (grade in 1..9) {
                val quotas = AppPolicy.typeQuotasFor(subject, grade)
                assertEquals(7, quotas.size)
                assertEquals(30, quotas.sum())
                if (subject == SubjectCode.ENGLISH && grade <= 2) {
                    assertEquals(0, quotas[5]) // WORD_CLASS disabled for Grades 1-2
                }
                if (subject == SubjectCode.MATH && grade <= 2) {
                    assertEquals(0, quotas[1]) // FRACTION_RATIO disabled for Grades 1-2
                }
            }
        }
        assertEquals(SubjectCode.CHINESE, SubjectCode.ENGLISH.next())
        assertEquals(SubjectCode.MATH, SubjectCode.CHINESE.next())
        assertEquals(SubjectCode.ENGLISH, SubjectCode.MATH.next())
        assertEquals(QuestionType.CN_POETRY, QuestionType.fromCode("CN_POETRY"))
        assertEquals(QuestionType.MATH_GEOMETRY, QuestionType.fromCode("MATH_GEOMETRY"))
    }

    @Test
    fun timeAccountEnforcesDailyCapAndNonNegativeBalance() {
        val day = "2026-12-05"
        val entries = listOf(
            LedgerEntryRecord(LedgerEventType.ANSWER_REWARD, 60, day),
            LedgerEntryRecord(LedgerEventType.ANSWER_REWARD, 60, day),
            LedgerEntryRecord(LedgerEventType.SATURDAY_REVIEW_PENALTY, -300, day)
        )
        assertEquals(0, TimeAccountCalculator.remainingSecondsForDay(entries, day))
        assertEquals(120, TimeAccountCalculator.rewardedSecondsForDay(entries, day))

        assertEquals(60, TimeAccountCalculator.computeRewardGrant(0))
        assertEquals(30, TimeAccountCalculator.computeRewardGrant(3570))
        assertEquals(0, TimeAccountCalculator.computeRewardGrant(3600))

        assertEquals(300, TimeAccountCalculator.computeSaturdayPenalty(false, 500))
        assertEquals(120, TimeAccountCalculator.computeSaturdayPenalty(false, 120))
        assertEquals(0, TimeAccountCalculator.computeSaturdayPenalty(true, 500))
    }

    @Test
    fun saturdayReviewGateTriggersOnSaturdayAndMissedSunday() {
        val week = WeekKeyCalculator.weekKey(2026, 12, 5)

        assertTrue(WeekKeyCalculator.isSaturdayReviewRequired(2026, 12, 5, 3, null))
        assertTrue(WeekKeyCalculator.isSaturdayReviewRequired(2026, 12, 6, 3, null))
        assertFalse(WeekKeyCalculator.isSaturdayReviewRequired(2026, 12, 5, 3, week))
        assertFalse(WeekKeyCalculator.isSaturdayReviewRequired(2026, 12, 5, 0, null))
        assertFalse(WeekKeyCalculator.isSaturdayReviewRequired(2026, 12, 7, 3, null))
    }

    @Test
    fun homeRouterPrioritizesSuperModeAndSaturdayGate() {
        assertEquals(
            HomeDestination.WATCH_HOME,
            HomeRouter.resolve(
                superModeActive = true,
                saturdayReviewRequired = true,
                mistakeCount = 5,
                remainingWatchSeconds = 0,
                fromHomeIntent = true
            )
        )
        assertEquals(
            HomeDestination.SATURDAY_REVIEW_GATE,
            HomeRouter.resolve(
                superModeActive = false,
                saturdayReviewRequired = true,
                mistakeCount = 2,
                remainingWatchSeconds = 600,
                fromHomeIntent = true
            )
        )
        assertEquals(
            HomeDestination.NO_WATCH_TIME,
            HomeRouter.resolve(
                superModeActive = false,
                saturdayReviewRequired = false,
                mistakeCount = 0,
                remainingWatchSeconds = 0,
                fromHomeIntent = true
            )
        )
    }

    @Test
    fun controlModeResolverNeverFakesManagedKiosk() {
        val (unverifiedKiosk, _) = ControlModeResolver.resolve(
            apiLevel = 34,
            isTv = true,
            isDefaultHome = true,
            canScheduleExactAlarms = true,
            isDeviceOwner = true,
            lockTaskPermitted = true,
            kioskVerifiedOnDevice = false
        )
        assertEquals(ControlMode.SOFT_HOME, unverifiedKiosk)

        val (verifiedKiosk, _) = ControlModeResolver.resolve(
            apiLevel = 34,
            isTv = true,
            isDefaultHome = true,
            canScheduleExactAlarms = true,
            isDeviceOwner = true,
            lockTaskPermitted = true,
            kioskVerifiedOnDevice = true
        )
        assertEquals(ControlMode.MANAGED_KIOSK, verifiedKiosk)

        val (api21Supported, _) = ControlModeResolver.resolve(
            apiLevel = 21,
            isTv = true,
            isDefaultHome = true,
            canScheduleExactAlarms = true,
            isDeviceOwner = false,
            lockTaskPermitted = false,
            kioskVerifiedOnDevice = false
        )
        assertEquals(ControlMode.SOFT_HOME, api21Supported)

        val (unsupported, _) = ControlModeResolver.resolve(
            apiLevel = 19,
            isTv = true,
            isDefaultHome = true,
            canScheduleExactAlarms = true,
            isDeviceOwner = false,
            lockTaskPermitted = false,
            kioskVerifiedOnDevice = false
        )
        assertEquals(ControlMode.UNSUPPORTED, unsupported)
    }

    @Test
    fun remoteDebouncerIsolatesKeysAndBlocksConfirmRepeats() {
        val debouncer = RemoteKeyDebouncer()
        assertTrue(debouncer.shouldAccept(23, 0, isDirectional = false, nowElapsedMs = 1000))
        // Reject confirm repeat and within 260ms
        assertFalse(debouncer.shouldAccept(23, 1, isDirectional = false, nowElapsedMs = 1500))
        assertFalse(debouncer.shouldAccept(23, 0, isDirectional = false, nowElapsedMs = 1200))
        // Different key (DPAD_RIGHT=22) is NOT blocked by confirm key timestamp
        assertTrue(debouncer.shouldAccept(22, 0, isDirectional = true, nowElapsedMs = 1050))
        assertTrue(debouncer.shouldAccept(23, 0, isDirectional = false, nowElapsedMs = 1260))
    }

    @Test
    fun pinManagerHashesWithSaltAndEscalatesLockout() {
        val pm = PinManager()
        val hash = pm.createPinHash("123456")
        assertTrue(
            pm.verifyPin("123456", hash, 0, 0L, 1000L) is PinVerifyResult.Success
        )
        val fail1 = pm.verifyPin("000000", hash, 0, 0L, 1000L) as PinVerifyResult.Failed
        assertEquals(1, fail1.failedAttempts)
        assertEquals(1_000L, fail1.nextLockoutMs)

        val locked = pm.verifyPin("123456", hash, 1, 2000L, 1500L)
        assertTrue(locked is PinVerifyResult.LockedOut)

        assertEquals(30_000L, pm.computeLockoutMs(10))
        pm.activateSuperMode(1000L)
        assertTrue(pm.isSuperModeActive())
        pm.clearSuperMode()
        assertFalse(pm.isSuperModeActive())
    }

    @Test
    fun hardwareDeviceCodeFormatsDeterministically() {
        val digest = ByteArray(32) { idx -> (idx * 7 + 3).toByte() }
        val code1 = HardwareDeviceIdProvider.formatFromDigest(digest)
        val code2 = HardwareDeviceIdProvider.formatFromDigest(digest)
        assertEquals(code1, code2)
        assertTrue(Regex("^TVG-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$").matches(code1))
    }

    @Test
    fun licenseValidityEvaluatorEnforcesExpiryAndClockRollback() {
        val serverNow = 1_765_000_000_000L
        val active = LicenseValidityEvaluator.evaluateCached(
            status = "ACTIVE",
            expiresAtEpochMs = serverNow + 86_400_000L,
            serverTimeAtCheckMs = serverNow,
            lastCheckedElapsedMs = 10_000L,
            nowEpochMs = serverNow + 60_000L,
            nowElapsedMs = 70_000L
        )
        assertTrue(active.authorized)
        assertEquals(LicenseStatus.ACTIVE, active.status)

        val expired = LicenseValidityEvaluator.evaluateCached(
            status = "ACTIVE",
            expiresAtEpochMs = serverNow + 30_000L,
            serverTimeAtCheckMs = serverNow,
            lastCheckedElapsedMs = 10_000L,
            nowEpochMs = serverNow + 60_000L,
            nowElapsedMs = 70_000L
        )
        assertFalse(expired.authorized)
        assertEquals(LicenseStatus.EXPIRED, expired.status)

        val rolledBack = LicenseValidityEvaluator.evaluateCached(
            status = "ACTIVE",
            expiresAtEpochMs = serverNow + 86_400_000L,
            serverTimeAtCheckMs = serverNow,
            lastCheckedElapsedMs = 10_000L,
            nowEpochMs = serverNow - 3_600_000L,
            nowElapsedMs = 20_000L
        )
        assertFalse(rolledBack.authorized)
        assertEquals(LicenseStatus.OFFLINE_REQUIRED, rolledBack.status)
    }

    @Test
    fun bootLaunchPolicyHandlesRebootAndQuickBootActions() {
        assertTrue(BootLaunchPolicy.shouldAutoLaunchOnAction("android.intent.action.BOOT_COMPLETED", true))
        assertTrue(BootLaunchPolicy.shouldAutoLaunchOnAction("android.intent.action.QUICKBOOT_POWERON", true))
        assertTrue(BootLaunchPolicy.shouldAutoLaunchOnAction("android.intent.action.MY_PACKAGE_REPLACED", true))
        assertFalse(BootLaunchPolicy.shouldAutoLaunchOnAction("android.intent.action.BOOT_COMPLETED", false))
        assertFalse(BootLaunchPolicy.shouldAutoLaunchOnAction("android.intent.action.TIME_SET", true))
        assertFalse(BootLaunchPolicy.shouldAutoLaunchOnAction(null, true))
    }

    @Test
    fun rebootStateCheckerResetsTransientExitAfterTvReboot() {
        assertTrue(
            RebootStateChecker.isSameBootSession(
                savedExitActive = true,
                savedBootCount = 12,
                currentBootCount = 12,
                savedExitElapsedMs = 50_000L,
                currentElapsedMs = 90_000L
            )
        )
        assertFalse(
            RebootStateChecker.isSameBootSession(
                savedExitActive = true,
                savedBootCount = 12,
                currentBootCount = 13,
                savedExitElapsedMs = 50_000L,
                currentElapsedMs = 90_000L
            )
        )
        // Fallback for API 21-23 without BOOT_COUNT: elapsedRealtime resets on reboot
        assertFalse(
            RebootStateChecker.isSameBootSession(
                savedExitActive = true,
                savedBootCount = -1,
                currentBootCount = -1,
                savedExitElapsedMs = 120_000L,
                currentElapsedMs = 8_000L
            )
        )
    }

    @Test
    fun guardPolicyEvaluatorEnforcesHomeTvProtectionRules() {
        val own = "com.tvguardian.antiaddiction"
        val oemHomes = setOf("com.tianci.movieplatform", "com.haier.tv.launcher")
        val base = GuardEvaluationInput(
            foregroundPackage = "com.qiyi.video",
            ownPackage = own,
            guardEnabled = true,
            hasParentPin = true,
            transientExitActive = false,
            superModeActive = false,
            settingsBypassActive = false,
            protectSettings = true,
            interceptOemHome = true,
            allowedWatchPackage = null,
            remainingWatchSeconds = 0,
            saturdayReviewRequired = false,
            oemHomePackages = oemHomes
        )

        // Never blocks before Parent PIN is set, or during transient parent exit / super mode
        assertEquals(GuardDecision.Allow, GuardPolicyEvaluator.evaluate(base.copy(hasParentPin = false)))
        assertEquals(GuardDecision.Allow, GuardPolicyEvaluator.evaluate(base.copy(transientExitActive = true)))
        assertEquals(GuardDecision.Allow, GuardPolicyEvaluator.evaluate(base.copy(superModeActive = true)))

        // Blocks third-party video apps and OEM launchers when no time remains
        assertTrue(GuardPolicyEvaluator.evaluate(base) is GuardDecision.Intercept)
        assertTrue(GuardPolicyEvaluator.evaluate(base.copy(foregroundPackage = "com.tianci.movieplatform")) is GuardDecision.Intercept)

        // Allows OEM launcher only if parent disabled OEM home interception
        assertEquals(
            GuardDecision.Allow,
            GuardPolicyEvaluator.evaluate(base.copy(foregroundPackage = "com.haier.tv.launcher", interceptOemHome = false))
        )

        // Allows the authorized watch app while watch time remains, but blocks other apps
        val watching = base.copy(allowedWatchPackage = "com.qiyi.video", remainingWatchSeconds = 300)
        assertEquals(GuardDecision.Allow, GuardPolicyEvaluator.evaluate(watching))
        assertTrue(GuardPolicyEvaluator.evaluate(watching.copy(foregroundPackage = "com.tencent.qqlivetv")) is GuardDecision.Intercept)

        // Saturday gate overrides remaining watch balance
        assertTrue(GuardPolicyEvaluator.evaluate(watching.copy(saturdayReviewRequired = true)) is GuardDecision.Intercept)

        // Settings protected unless parent granted bypass
        assertTrue(GuardPolicyEvaluator.evaluate(base.copy(foregroundPackage = "com.android.settings")) is GuardDecision.Intercept)
        assertEquals(
            GuardDecision.Allow,
            GuardPolicyEvaluator.evaluate(base.copy(foregroundPackage = "com.android.settings", settingsBypassActive = true))
        )

        // System UI never blocked
        assertEquals(GuardDecision.Allow, GuardPolicyEvaluator.evaluate(base.copy(foregroundPackage = "com.android.systemui")))
    }
}
