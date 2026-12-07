package com.tvguardian.antiaddiction.domain.policy

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

enum class SubjectCode(val code: String, val displayName: String) {
    ENGLISH("ENGLISH", "英语"),
    CHINESE("CHINESE", "语文"),
    MATH("MATH", "数学");

    fun next(): SubjectCode = when (this) {
        ENGLISH -> CHINESE
        CHINESE -> MATH
        MATH -> ENGLISH
    }

    companion object {
        fun fromCode(code: String): SubjectCode =
            entries.firstOrNull { it.code == code } ?: ENGLISH
    }
}

enum class QuestionType(val code: String, val nativeIndex: Int, val displayName: String) {
    // English (7 types -> nativeIndex 0..6)
    WORD_MEANING("WORD_MEANING", 0, "词义选择"),
    SOCIAL_PHRASE("SOCIAL_PHRASE", 1, "交际用语"),
    WORD_FILL("WORD_FILL", 2, "语境填空"),
    SPELLING_COMPLETION("SPELLING_COMPLETION", 3, "拼写补全"),
    SOUND_RECOGNITION("SOUND_RECOGNITION", 4, "辨音选词"),
    WORD_CLASS("WORD_CLASS", 5, "词性辨析"),
    LISTENING_MEANING("LISTENING_MEANING", 6, "听音选义"),

    // Chinese (5 types -> nativeIndex 0..4)
    CN_PINYIN("CN_PINYIN", 0, "字音字形"),
    CN_IDIOM("CN_IDIOM", 1, "成语俗语"),
    CN_POETRY("CN_POETRY", 2, "古诗文名句"),
    CN_WORD_CHOICE("CN_WORD_CHOICE", 3, "词义语境"),
    CN_LITERATURE("CN_LITERATURE", 4, "文学常识"),

    // Mathematics (5 types -> nativeIndex 0..4)
    MATH_ARITHMETIC("MATH_ARITHMETIC", 0, "口算与运算"),
    MATH_FRACTION_RATIO("MATH_FRACTION_RATIO", 1, "分数与比例"),
    MATH_EQUATION("MATH_EQUATION", 2, "方程与代数"),
    MATH_GEOMETRY("MATH_GEOMETRY", 3, "几何与图形"),
    MATH_WORD_PROBLEM("MATH_WORD_PROBLEM", 4, "生活应用题");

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

    fun typeQuotasFor(subject: SubjectCode, grade: Int): IntArray = when (subject) {
        SubjectCode.ENGLISH -> when {
            grade <= 2 -> intArrayOf(10, 8, 4, 3, 2, 0, 3)
            grade <= 4 -> intArrayOf(8, 6, 5, 4, 2, 1, 4)
            grade <= 6 -> intArrayOf(7, 5, 5, 4, 3, 2, 4)
            else -> intArrayOf(7, 5, 5, 4, 4, 3, 2)
        }
        SubjectCode.CHINESE -> when {
            grade <= 2 -> intArrayOf(10, 5, 7, 5, 3, 0, 0)
            grade <= 6 -> intArrayOf(6, 8, 6, 6, 4, 0, 0)
            else -> intArrayOf(5, 7, 7, 5, 6, 0, 0)
        }
        SubjectCode.MATH -> when {
            grade <= 2 -> intArrayOf(14, 0, 4, 6, 6, 0, 0)
            grade <= 6 -> intArrayOf(8, 6, 4, 6, 6, 0, 0)
            else -> intArrayOf(5, 6, 7, 6, 6, 0, 0)
        }
    }

    fun typeQuotasForGrade(grade: Int): IntArray = typeQuotasFor(SubjectCode.ENGLISH, grade)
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
    private fun isoCalendar(timeZone: TimeZone = TimeZone.getDefault()): Calendar {
        return Calendar.getInstance(timeZone, Locale.US).apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }
    }

    private fun calendarForDate(year: Int, month: Int, dayOfMonth: Int): Calendar {
        return isoCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, dayOfMonth, 12, 0, 0)
        }
    }

    private fun isoWeekKey(cal: Calendar): String {
        val weekNum = cal.get(Calendar.WEEK_OF_YEAR)
        val calYear = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val weekYear = when {
            month == 1 && weekNum >= 52 -> calYear - 1
            month == 12 && weekNum == 1 -> calYear + 1
            else -> calYear
        }
        return String.format(Locale.US, "%04d-W%02d", weekYear, weekNum)
    }

    fun weekKey(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = isoCalendar(timeZone).apply { timeInMillis = epochMs }
        return isoWeekKey(cal)
    }

    fun weekKey(year: Int, month: Int, dayOfMonth: Int): String {
        return isoWeekKey(calendarForDate(year, month, dayOfMonth))
    }

    fun dayKey(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = isoCalendar(timeZone).apply { timeInMillis = epochMs }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun isSaturdayReviewRequired(
        epochMs: Long,
        mistakeCount: Int,
        lastCompletedWeekKey: String?,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (mistakeCount <= 0) return false
        val cal = isoCalendar(timeZone).apply { timeInMillis = epochMs }
        if (lastCompletedWeekKey == isoWeekKey(cal)) return false
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        return dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
    }

    fun isSaturdayReviewRequired(
        year: Int,
        month: Int,
        dayOfMonth: Int,
        mistakeCount: Int,
        lastCompletedWeekKey: String?
    ): Boolean {
        if (mistakeCount <= 0) return false
        val cal = calendarForDate(year, month, dayOfMonth)
        if (lastCompletedWeekKey == isoWeekKey(cal)) return false
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        return dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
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
