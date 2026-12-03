package com.tvguardian.antiaddiction.platform.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tvguardian.antiaddiction.data.local.TimeLedgerEntity
import com.tvguardian.antiaddiction.data.local.UserDatabase
import com.tvguardian.antiaddiction.domain.policy.LedgerEventType
import com.tvguardian.antiaddiction.domain.policy.WeekKeyCalculator
import com.tvguardian.antiaddiction.platform.alarm.WatchAlarmScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Reconciles persisted WatchSession after device reboot, system clock changes, or timezone changes.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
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
}
