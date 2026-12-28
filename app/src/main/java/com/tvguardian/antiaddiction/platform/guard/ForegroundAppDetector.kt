package com.tvguardian.antiaddiction.platform.guard

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

/**
 * Detects the active foreground application package via UsageStatsManager across Android 5.0-15.
 * Uses queryEvents (with persistent fallback to queryUsageStats) so idle periods inside a video app
 * continue reporting the currently playing app accurately.
 */
class ForegroundAppDetector(private val context: Context) {

    private val usageStatsManager: UsageStatsManager? =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

    private var lastEventScanMs: Long = 0L
    private var lastKnownForegroundPkg: String? = null

    fun detectForegroundPackage(): String? {
        val usm = usageStatsManager ?: return null
        if (!TvPermissionHelper.hasUsageStatsPermission(context)) {
            return null
        }

        val now = System.currentTimeMillis()
        val scanStart = if (lastEventScanMs > 0L && now > lastEventScanMs) {
            // Overlap slightly so boundary transitions are never missed.
            maxOf(0L, lastEventScanMs - 1_500L)
        } else {
            maxOf(0L, now - INITIAL_EVENT_LOOKBACK_MS)
        }

        val event = UsageEvents.Event()
        var latestPkg: String? = null
        var latestTs = -1L

        try {
            val events = usm.queryEvents(scanStart, now)
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForegroundEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                        event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                } else {
                    @Suppress("DEPRECATION")
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                }
                if (isForegroundEvent && !event.packageName.isNullOrBlank() && event.timeStamp >= latestTs) {
                    latestTs = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            lastEventScanMs = now
        } catch (_: Throwable) {
            // Ignore transient vendor UsageStats HAL errors and try queryUsageStats fallback.
        }

        if (!latestPkg.isNullOrBlank()) {
            lastKnownForegroundPkg = latestPkg
            return latestPkg
        }

        if (!lastKnownForegroundPkg.isNullOrBlank()) {
            return lastKnownForegroundPkg
        }

        // Initial cold-start fallback when user has been inside an app longer than INITIAL_EVENT_LOOKBACK_MS.
        try {
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - STATS_FALLBACK_LOOKBACK_MS,
                now
            )
            val recent = stats
                ?.filter { it.lastTimeUsed > 0L && !it.packageName.isNullOrBlank() }
                ?.maxByOrNull { it.lastTimeUsed }
            if (recent != null) {
                lastKnownForegroundPkg = recent.packageName
                return recent.packageName
            }
        } catch (_: Throwable) {
            // Ignore
        }

        return lastKnownForegroundPkg
    }

    fun resetCache() {
        lastEventScanMs = 0L
        lastKnownForegroundPkg = null
    }

    companion object {
        private const val INITIAL_EVENT_LOOKBACK_MS = 10L * 60L * 1_000L
        private const val STATS_FALLBACK_LOOKBACK_MS = 60L * 60L * 1_000L
    }
}
