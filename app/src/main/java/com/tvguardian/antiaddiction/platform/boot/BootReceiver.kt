package com.tvguardian.antiaddiction.platform.boot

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
import com.tvguardian.antiaddiction.platform.alarm.WatchAlarmScheduler
import com.tvguardian.antiaddiction.platform.guard.GuardRuntimeState
import com.tvguardian.antiaddiction.platform.guard.TvGuardService
import com.tvguardian.antiaddiction.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles TV reboot, quick-boot (STR), package update, and clock changes:
 * 1. Resets any per-boot temporary parent exit flag on reboot so anti-addiction never stays disabled.
 * 2. Starts TvGuardService (foreground UsageStats/Overlay guard) when armed.
 * 3. Reconciles any active WatchSession in Room so expired time is settled cleanly.
 * 4. Auto-launches MainActivity when BootGuardPreferences.isAutoStartEnabled() is true,
 *    with a high-priority full-screen boot notification fallback on Android 10+ BAL-restricted TVs.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isBootEvent = BootLaunchPolicy.BOOT_LAUNCH_ACTIONS.contains(action)
        val isClockEvent = action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        if (!isBootEvent && !isClockEvent) {
            return
        }

        val bootPrefs = BootGuardPreferences(context)
        if (action in BootLaunchPolicy.REBOOT_ONLY_ACTIONS) {
            bootPrefs.clearTransientExit()
            GuardRuntimeState.clearSettingsBypass()
        }

        val guardShouldRun = bootPrefs.isGuardEnabled() &&
            bootPrefs.hasParentPin() &&
            !bootPrefs.isTransientExitActive()
        if (guardShouldRun) {
            TvGuardService.ensureStarted(context)
        }

        if (BootLaunchPolicy.shouldAutoLaunchOnAction(action, bootPrefs.isAutoStartEnabled()) &&
            !bootPrefs.isTransientExitActive()
        ) {
            launchMainActivityOnBoot(context)
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = UserDatabase.getInstance(context)
                val dao = db.ledgerAndWatchDao()
                val active = dao.findActiveWatchSession() ?: return@launch
                val now = System.currentTimeMillis()
                if (now >= active.deadlineEpochMs) {
                    dao.updateWatchSessionState(active.watchId, "EXPIRED")
                    dao.insertLedgerIdempotent(
                        TimeLedgerEntity(
                            eventType = LedgerEventType.WATCH_CONSUMPTION.name,
                            deltaSeconds = -active.initialSeconds,
                            sourceId = "watch:${active.watchId}",
                            eventAtEpochMs = now,
                            dayKey = WeekKeyCalculator.dayKey(now)
                        )
                    )
                } else {
                    WatchAlarmScheduler(context).scheduleDeadline(active.watchId, active.deadlineEpochMs)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun launchMainActivityOnBoot(context: Context) {
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            putExtra(EXTRA_FROM_BOOT, true)
        }

        try {
            context.startActivity(launchIntent)
        } catch (_: Throwable) {
            // Android 10+ BAL may block direct startActivity if not Default HOME; fallback to full-screen notification.
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            postBootLaunchFallbackNotification(context, launchIntent)
        }
    }

    private fun postBootLaunchFallbackNotification(context: Context, launchIntent: Intent) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                BOOT_CHANNEL_ID,
                context.getString(R.string.boot_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.boot_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(context, BOOT_NOTIFICATION_ID, launchIntent, piFlags)

        val notification = NotificationCompat.Builder(context, BOOT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tv_guardian)
            .setContentTitle(context.getString(R.string.boot_launch_title))
            .setContentText(context.getString(R.string.boot_launch_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setFullScreenIntent(pendingIntent, true)
            .build()

        try {
            nm.notify(BOOT_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted on Android 13+; Default HOME mode handles auto-boot natively.
        }
    }

    companion object {
        const val EXTRA_FROM_BOOT = "tvguardian_from_boot"
        private const val BOOT_CHANNEL_ID = "tvguardian_boot_launch"
        private const val BOOT_NOTIFICATION_ID = 4102
    }
}
