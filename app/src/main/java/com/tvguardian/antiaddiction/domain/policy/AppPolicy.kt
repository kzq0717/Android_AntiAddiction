package com.tvguardian.antiaddiction.domain.policy

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields

enum class QuestionType(val code: String, val nativeIndex: Int) {
    WORD_MEANING("WORD_MEANING", 0),
    SOCIAL_PHRASE("SOCIAL_PHRASE", 1),
    WORD_FILL("WORD_FILL", 2),
    SPELLING_COMPLETION("SPELLING_COMPLETION", 3),
    SOUND_RECOGNITION("SOUND_RECOGNITION", 4),
    WORD_CLASS("WORD_CLASS", 5),
    LISTENING_MEANING("LISTENING_MEANING", 6);

    companion object {
        fun fromCode(code: String): QuestionType? = entries.firstOrNull { it.code == code }
    }
}

object AppPolicy {
    const val FIXED_ROUND_QUESTION_COUNT = 30
    const val QUESTION_TIMEOUT_SECONDS = 45
    const val WARNING_SECONDS = 10
    const val TICK_START_SECONDS = 5
    const val REWARD_SECONDS_PER_CORRECT = 60
    const val SATURDAY_PENALTY_SECONDS = 300
    const val DEFAULT_DAILY_REWARD_CAP_SECONDS = 3600
    const val SAME_CONFIRM_DEBOUNCE_MS = 260L
    const val DPAD_DEBOUNCE_MS = 80L
    const val CONTENT_SCHEMA_VERSION = 1
    const val NATIVE_ENGINE_VERSION = 1

    fun typeQuotasForGrade(grade: Int): IntArray = when {
        grade <= 2 -> intArrayOf(10, 8, 4, 3, 2, 0, 3)
        grade <= 4 -> intArrayOf(8, 6, 5, 4, 2, 1, 4)
        grade <= 6 -> intArrayOf(7, 5, 5, 4, 3, 2, 4)
        else -> intArrayOf(7, 5, 5, 4, 4, 3, 2)
    }
}

enum class LedgerEventType {
    ANSWER_REWARD,
    SATURDAY_REVIEW_PENALTY,
    WATCH_CONSUMPTION,
    PARENT_ADJUSTMENT
}

data class LedgerEntryRecord(
    val eventType: LedgerEventType,
    val deltaSeconds: Int,
    val dayKey: String
)

object TimeAccountCalculator {
    fun remainingSecondsForDay(entries: List<LedgerEntryRecord>, dayKey: String): Int {
        val total = entries
            .asSequence()
            .filter { it.dayKey == dayKey }
            .sumOf { it.deltaSeconds }
        return maxOf(0, total)
    }

    fun rewardedSecondsForDay(entries: List<LedgerEntryRecord>, dayKey: String): Int {
        return entries
            .asSequence()
            .filter { it.dayKey == dayKey && it.eventType == LedgerEventType.ANSWER_REWARD }
            .sumOf { maxOf(0, it.deltaSeconds) }
    }

    fun computeRewardGrant(
        alreadyRewardedToday: Int,
        rewardPerCorrect: Int = AppPolicy.REWARD_SECONDS_PER_CORRECT,
        dailyCap: Int = AppPolicy.DEFAULT_DAILY_REWARD_CAP_SECONDS
    ): Int {
        val remainingCap = maxOf(0, dailyCap - maxOf(0, alreadyRewardedToday))
        return minOf(maxOf(0, rewardPerCorrect), remainingCap)
    }

    fun computeSaturdayPenalty(
        alreadyPenalizedThisWeek: Boolean,
        availableSeconds: Int,
        penaltySeconds: Int = AppPolicy.SATURDAY_PENALTY_SECONDS
    ): Int {
        if (alreadyPenalizedThisWeek || availableSeconds <= 0) return 0
        return minOf(maxOf(0, penaltySeconds), availableSeconds)
    }
}

object WeekKeyCalculator {
    fun weekKey(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val date = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()
        return weekKey(date)
    }

    fun weekKey(date: LocalDate): String {
        val wf = WeekFields.ISO
        val weekYear = date.get(wf.weekBasedYear())
        val weekNum = date.get(wf.weekOfWeekBasedYear())
        return "%04d-W%02d".format(weekYear, weekNum)
    }

    fun dayKey(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val date = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()
        return date.toString()
    }

    fun isSaturdayReviewRequired(
        date: LocalDate,
        mistakeCount: Int,
        lastCompletedWeekKey: String?
    ): Boolean {
        if (mistakeCount <= 0) return false
        val currentWeek = weekKey(date)
        if (lastCompletedWeekKey == currentWeek) return false
        // Trigger on Saturday or Sunday if Saturday was missed this week
        return date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
    }
}

enum class HomeDestination {
    SATURDAY_REVIEW_GATE,
    WATCH_HOME,
    NO_WATCH_TIME,
    LEARNING_HOME
}

object HomeRouter {
    fun resolve(
        superModeActive: Boolean,
        saturdayReviewRequired: Boolean,
        mistakeCount: Int,
        remainingWatchSeconds: Int,
        fromHomeIntent: Boolean
    ): HomeDestination {
        if (superModeActive) return HomeDestination.WATCH_HOME
        if (saturdayReviewRequired && mistakeCount > 0) return HomeDestination.SATURDAY_REVIEW_GATE
        if (remainingWatchSeconds > 0) return HomeDestination.WATCH_HOME
        return if (fromHomeIntent) HomeDestination.NO_WATCH_TIME else HomeDestination.LEARNING_HOME
    }
}
