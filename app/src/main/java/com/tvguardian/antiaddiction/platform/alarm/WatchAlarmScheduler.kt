package com.tvguardian.antiaddiction.platform.alarm

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.tvguardian.antiaddiction.R
import com.tvguardian.antiaddiction.data.local.TimeLedgerEntity
import com.tvguardian.antiaddiction.data.local.UserDatabase
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.platform.boot.BootGuardPreferences
import com.tvguardian.antiaddiction.platform.guard.TvGuardService
import com.tvguardian.antiaddiction.platform.guard.TvPermissionHelper
import com.tvguardian.antiaddiction.platform.kiosk.KioskPolicyController
import com.tvguardian.antiaddiction.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

sealed interface AlarmScheduleResult {
    data object ExactScheduled : AlarmScheduleResult
    data class DegradedInexact(val reason: String) : AlarmScheduleResult
}

class WatchAlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun scheduleDeadline(watchId: String, deadlineEpochMs: Long): AlarmScheduleResult {
        val pendingIntent = buildPendingIntent(watchId)
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        deadlineEpochMs,
                        pendingIntent
                    )
                } else {
                    alarmManager.setExact(
                        AlarmManager.RTC_WAKEUP,
                        deadlineEpochMs,
                        pendingIntent
                    )
                }
                AlarmScheduleResult.ExactScheduled
            } catch (ex: SecurityException) {
                scheduleInexact(deadlineEpochMs, pendingIntent)
                AlarmScheduleResult.DegradedInexact("SecurityException: ${ex.message}")
            }
        }

        scheduleInexact(deadlineEpochMs, pendingIntent)
        return AlarmScheduleResult.DegradedInexact("SCHEDULE_EXACT_ALARM permission not granted")
    }

    private fun scheduleInexact(deadlineEpochMs: Long, pendingIntent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadlineEpochMs, pendingIntent)
        } else {
            alarmManager.set(AlarmManager.RTC_WAKEUP, deadlineEpochMs, pendingIntent)
        }
    }

    fun cancelDeadline(watchId: String) {
        alarmManager.cancel(buildPendingIntent(watchId))
    }

    private fun buildPendingIntent(watchId: String): PendingIntent {
        val intent = Intent(context, WatchEndReceiver::class.java).apply {
            action = ACTION_WATCH_EXPIRED
            putExtra(EXTRA_WATCH_ID, watchId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_WATCH_END,
            intent,
            flags
        )
    }

    companion object {
        const val ACTION_WATCH_EXPIRED = "com.tvguardian.antiaddiction.ACTION_WATCH_EXPIRED"
        const val EXTRA_WATCH_ID = "extra_watch_id"
        private const val REQUEST_CODE_WATCH_END = 9001
    }
}

class WatchEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val watchId = intent.getStringExtra(WatchAlarmScheduler.EXTRA_WATCH_ID) ?: return
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = UserDatabase.getInstance(context)
                val dao = db.ledgerAndWatchDao()
                val active = dao.findActiveWatchSession()
                // Ignore stale alarms from previous sessions
                if (active == null || active.watchId != watchId) return@launch

                dao.updateWatchSessionState(watchId, "EXPIRED")
                dao.insertLedgerIdempotent(
                    TimeLedgerEntity(
                        eventType = LedgerEventType.WATCH_CONSUMPTION.name,
                        deltaSeconds = -active.initialSeconds,
                        sourceId = "watch:$watchId",
                        eventAtEpochMs = System.currentTimeMillis(),
                        dayKey = WeekKeyCalculator.dayKey(System.currentTimeMillis())
                    )
                )

                // Managed Kiosk: shrink Lock Task allowlist to self so disallowed apps are reclaimed.
                val kiosk = KioskPolicyController(context)
                if (kiosk.isDeviceOwner()) {
                    kiosk.returnToStudyOnly()
                }

                // Ordinary Home TV Guard: immediately bring MainActivity back if overlay/BAL permits and notify TvGuardService.
                val prefs = BootGuardPreferences(context)
                if (prefs.isGuardEnabled() && prefs.hasParentPin() && !prefs.isTransientExitActive()) {
                    TvGuardService.ensureStarted(context)
                    TvGuardService.notifyForegroundChanged(context)
                    if (TvPermissionHelper.canDrawOverlays(context)) {
                        try {
                            val pullIntent = Intent(context, MainActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                )
                                putExtra(TvGuardService.EXTRA_GUARD_INTERCEPT_REASON, "WATCH_EXPIRED")
                            }
                            context.startActivity(pullIntent)
                        } catch (_: Throwable) {
                            // Fallback notification & TvGuardService overlay handle display.
                        }
                    }
                }

                // Soft Home & Managed Kiosk: post visible expiry notification (never rely solely on background BAL).
                postExpiryNotification(context)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postExpiryNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "观看时长提醒",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
        }

        val openHomeIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pi = PendingIntent.getActivity(
            context,
            9002,
            openHomeIntent,
            piFlags
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tv_guardian)
            .setContentTitle(context.getString(R.string.watch_expired_title))
            .setContentText(context.getString(R.string.watch_expired_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        try {
            nm.notify(9002, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied on API 33+; MainActivity HOME gate will still enforce on re-entry.
        }
    }

    companion object {
        private const val CHANNEL_ID = "tvguardian_watch_expiry"
    }
}
