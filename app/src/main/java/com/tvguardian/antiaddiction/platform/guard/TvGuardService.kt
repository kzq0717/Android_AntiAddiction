package com.tvguardian.antiaddiction.platform.guard

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tvguardian.antiaddiction.R
import com.tvguardian.antiaddiction.TvGuardianApp
import com.tvguardian.antiaddiction.data.local.TimeLedgerEntity
import com.tvguardian.antiaddiction.data.local.UserDatabase
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.platform.boot.BootGuardPreferences
import com.tvguardian.antiaddiction.platform.boot.SystemHomeExitHelper
import com.tvguardian.antiaddiction.platform.kiosk.KioskPolicyController
import com.tvguardian.antiaddiction.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sticky foreground guard service for ordinary home smart TVs (Skyworth / Haier).
 * 1. Reconciles active WatchSession deadlines continuously even if vendor ROM delays AlarmManager.
 * 2. Detects unauthorized foreground apps / OEM launcher escapes via UsageStats + Accessibility.
 * 3. Pulls MainActivity back to front (and displays GuardOverlayBlocker if needed) when time is 0.
 */
class TvGuardService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wakeTrigger = Channel<Unit>(Channel.CONFLATED)

    private lateinit var bootPrefs: BootGuardPreferences
    private lateinit var foregroundDetector: ForegroundAppDetector
    private lateinit var overlayBlocker: GuardOverlayBlocker
    private lateinit var kioskController: KioskPolicyController

    private var loopJob: Job? = null
    private var cachedOemHomes: Set<String> = emptySet()
    private var lastOemRefreshElapsedMs: Long = 0L
    private var consecutiveInterceptCount: Int = 0

    override fun onCreate() {
        super.onCreate()
        bootPrefs = BootGuardPreferences(this)
        foregroundDetector = ForegroundAppDetector(this)
        overlayBlocker = GuardOverlayBlocker(this)
        kioskController = KioskPolicyController(this)
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()

        when (intent?.action) {
            ACTION_STOP_GUARD -> {
                overlayBlocker.dismiss()
                cancelRestartAlarm(this)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISMISS_OVERLAY -> {
                consecutiveInterceptCount = 0
                overlayBlocker.dismiss()
            }
        }

        if (!bootPrefs.isGuardEnabled() || bootPrefs.isTransientExitActive()) {
            overlayBlocker.dismiss()
            cancelRestartAlarm(this)
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureLoopRunning()
        wakeTrigger.trySend(Unit)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (bootPrefs.isGuardEnabled() && bootPrefs.hasParentPin() && !bootPrefs.isTransientExitActive()) {
            scheduleRestartAlarm(this)
        }
    }

    override fun onDestroy() {
        overlayBlocker.dismiss()
        loopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureLoopRunning() {
        if (loopJob?.isActive == true) return
        loopJob = serviceScope.launch {
            while (isActive) {
                try {
                    evaluateOnce()
                } catch (_: Throwable) {
                    // Never crash guard service on transient vendor/DB exceptions
                }
                withTimeoutOrNull(POLL_INTERVAL_MS) {
                    wakeTrigger.receive()
                }
            }
        }
    }

    private suspend fun evaluateOnce() {
        val guardEnabled = bootPrefs.isGuardEnabled()
        val transientExit = bootPrefs.isTransientExitActive()
        if (!guardEnabled || transientExit) {
            overlayBlocker.dismiss()
            stopForegroundCompat()
            stopSelf()
            return
        }

        val hasPin = bootPrefs.hasParentPin()
        if (!hasPin) {
            consecutiveInterceptCount = 0
            overlayBlocker.dismiss()
            return
        }

        val nowMs = System.currentTimeMillis()
        val dayKey = WeekKeyCalculator.dayKey(nowMs)
        val weekKey = WeekKeyCalculator.weekKey(nowMs)

        val db = UserDatabase.getInstance(this)
        val dao = db.ledgerAndWatchDao()
        var activeWatch = dao.findActiveWatchSession()
        if (activeWatch != null && nowMs >= activeWatch.deadlineEpochMs) {
            dao.updateWatchSessionState(activeWatch.watchId, "EXPIRED")
            dao.insertLedgerIdempotent(
                TimeLedgerEntity(
                    eventType = LedgerEventType.WATCH_CONSUMPTION.name,
                    deltaSeconds = -activeWatch.initialSeconds,
                    sourceId = "watch:${activeWatch.watchId}",
                    eventAtEpochMs = nowMs,
                    dayKey = dayKey
                )
            )
            if (kioskController.isDeviceOwner()) {
                kioskController.returnToStudyOnly()
            }
            activeWatch = null
        }

        val remainingSec = maxOf(0, dao.sumDayBalance(dayKey))
        val mistakeCount = db.mistakeDao().countMistakes()
        val reviewRun = dao.findReviewRun(weekKey)
        val saturdayGate = WeekKeyCalculator.isSaturdayReviewRequired(
            epochMs = nowMs,
            mistakeCount = mistakeCount,
            lastCompletedWeekKey = if (reviewRun?.state == "COMPLETED") weekKey else null
        )

        val superModeActive = (applicationContext as? TvGuardianApp)?.pinManager?.isSuperModeActive() == true

        val nowElapsed = SystemClock.elapsedRealtime()
        if (cachedOemHomes.isEmpty() || nowElapsed - lastOemRefreshElapsedMs > OEM_HOME_REFRESH_MS) {
            cachedOemHomes = SystemHomeExitHelper.findOriginalTvLaunchers(this)
                .map { it.packageName }
                .toSet()
            lastOemRefreshElapsedMs = nowElapsed
        }

        val foregroundPkg = resolveForegroundPackage()
        val allowedWatchPkg = if (activeWatch != null && nowMs < activeWatch.deadlineEpochMs) {
            activeWatch.targetPackage
        } else {
            null
        }

        val decision = GuardPolicyEvaluator.evaluate(
            GuardEvaluationInput(
                foregroundPackage = foregroundPkg,
                ownPackage = packageName,
                guardEnabled = guardEnabled,
                hasParentPin = hasPin,
                transientExitActive = transientExit,
                superModeActive = superModeActive,
                settingsBypassActive = GuardRuntimeState.isSettingsBypassActive(nowElapsed),
                protectSettings = bootPrefs.isProtectSettingsEnabled(),
                interceptOemHome = bootPrefs.isInterceptOemHomeEnabled(),
                allowedWatchPackage = allowedWatchPkg,
                remainingWatchSeconds = remainingSec,
                saturdayReviewRequired = saturdayGate,
                oemHomePackages = cachedOemHomes
            )
        )

        when (decision) {
            is GuardDecision.Allow -> {
                consecutiveInterceptCount = 0
                overlayBlocker.dismiss()
            }
            is GuardDecision.Intercept -> {
                if (GuardRuntimeState.tryAcquireInterceptSlot(INTERCEPT_COOLDOWN_MS)) {
                    consecutiveInterceptCount += 1
                    launchMainActivityForGuard(decision.reason, openParentPin = false)
                    if (consecutiveInterceptCount >= 2 &&
                        !GuardRuntimeState.isMainActivityForeground &&
                        TvPermissionHelper.canDrawOverlays(this)
                    ) {
                        overlayBlocker.show(
                            reasonCode = decision.reason,
                            onReturnToStudy = { launchMainActivityForGuard(decision.reason, openParentPin = false) },
                            onParentUnlock = { launchMainActivityForGuard(decision.reason, openParentPin = true) }
                        )
                    }
                }
            }
        }
    }

    private fun resolveForegroundPackage(): String? {
        if (GuardRuntimeState.isMainActivityForeground) {
            return packageName
        }
        val recentA11y = GuardRuntimeState.getRecentAccessibilityPackage(maxAgeMs = 3_000L)
        if (!recentA11y.isNullOrBlank()) {
            return recentA11y
        }
        val detected = foregroundDetector.detectForegroundPackage()
        if (!detected.isNullOrBlank()) {
            return detected
        }
        return GuardRuntimeState.getRecentAccessibilityPackage(maxAgeMs = 600_000L)
    }

    private fun launchMainActivityForGuard(reason: String, openParentPin: Boolean) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(EXTRA_GUARD_INTERCEPT_REASON, reason)
            if (openParentPin) {
                putExtra(EXTRA_OPEN_PARENT_PIN, true)
            }
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            // Backup overlay handles display if vendor BAL temporarily blocks startActivity.
        }
    }

    private fun startInForeground() {
        val notification = buildGuardNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    GUARD_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(GUARD_NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            // Ignore on restricted OEM states; Service still attempts evaluation when running.
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
            // Ignore
        }
    }

    private fun buildGuardNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                GUARD_CHANNEL_ID,
                getString(R.string.guard_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.guard_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getActivity(this, GUARD_NOTIFICATION_ID, openIntent, piFlags)

        return NotificationCompat.Builder(this, GUARD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tv_guardian)
            .setContentTitle(getString(R.string.guard_notif_title))
            .setContentText(getString(R.string.guard_notif_body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val EXTRA_GUARD_INTERCEPT_REASON = "tvguardian_guard_reason"
        const val EXTRA_OPEN_PARENT_PIN = "tvguardian_open_parent_pin"

        private const val ACTION_EVALUATE_NOW = "com.tvguardian.antiaddiction.ACTION_EVALUATE_NOW"
        private const val ACTION_DISMISS_OVERLAY = "com.tvguardian.antiaddiction.ACTION_DISMISS_OVERLAY"
        private const val ACTION_STOP_GUARD = "com.tvguardian.antiaddiction.ACTION_STOP_GUARD"

        private const val GUARD_CHANNEL_ID = "tvguardian_foreground_guard"
        private const val GUARD_NOTIFICATION_ID = 4201
        private const val RESTART_REQUEST_CODE = 4202
        private const val POLL_INTERVAL_MS = 1_200L
        private const val INTERCEPT_COOLDOWN_MS = 1_200L
        private const val OEM_HOME_REFRESH_MS = 60_000L

        fun ensureStarted(context: Context) {
            val prefs = BootGuardPreferences(context)
            if (!prefs.isGuardEnabled() || prefs.isTransientExitActive()) return
            startServiceCompat(context, Intent(context, TvGuardService::class.java))
        }

        fun notifyForegroundChanged(context: Context) {
            val intent = Intent(context, TvGuardService::class.java).apply {
                action = ACTION_EVALUATE_NOW
            }
            startServiceCompat(context, intent)
        }

        fun dismissOverlay(context: Context) {
            val intent = Intent(context, TvGuardService::class.java).apply {
                action = ACTION_DISMISS_OVERLAY
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
                // Service may not be running yet; safe to ignore.
            }
        }

        fun stop(context: Context) {
            cancelRestartAlarm(context)
            val intent = Intent(context, TvGuardService::class.java).apply {
                action = ACTION_STOP_GUARD
            }
            try {
                context.stopService(intent)
            } catch (_: Throwable) {
                // Ignore
            }
        }

        private fun startServiceCompat(context: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                try {
                    context.startService(intent)
                } catch (_: Throwable) {
                    // Android 12+ background FGS restriction when not exempt; Accessibility/MainActivity will wake it.
                }
            }
        }

        private fun scheduleRestartAlarm(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = buildRestartPendingIntent(context)
            try {
                am.set(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + 1_000L,
                    pi
                )
            } catch (_: Throwable) {
                // Ignore
            }
        }

        private fun cancelRestartAlarm(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            try {
                am.cancel(buildRestartPendingIntent(context))
            } catch (_: Throwable) {
                // Ignore
            }
        }

        private fun buildRestartPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, TvGuardService::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(context, RESTART_REQUEST_CODE, intent, flags)
            } else {
                PendingIntent.getService(context, RESTART_REQUEST_CODE, intent, flags)
            }
        }
    }
}
