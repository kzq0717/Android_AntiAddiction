package com.tvguardian.antiaddiction.nativebridge

import com.tvguardian.antiaddiction.domain.policy.AppPolicy
import com.tvguardian.antiaddiction.domain.policy.QuestionType
import com.tvguardian.antiaddiction.domain.policy.SubjectCode
import org.json.JSONObject

data class NativeCandidateDto(
    val questionId: Long,
    val type: QuestionType,
    val gradeMin: Int,
    val gradeMax: Int,
    val published: Boolean,
    val recentlyUsed: Boolean,
    val matchesTextbook: Boolean,
    val options: List<Pair<Long, Boolean>>
)

data class NativePlannedQuestion(
    val questionId: Long,
    val typeCode: String,
    val shuffledOptionIds: List<Long>
)

sealed interface NativeRoundResult {
    data class Success(val questions: List<NativePlannedQuestion>) : NativeRoundResult
    data class Failure(val errorCode: String, val message: String) : NativeRoundResult
}

object NativeQuizBridge {
    private var libraryLoaded = false

    init {
        try {
            System.loadLibrary("tvquiz_core")
            libraryLoaded = true
        } catch (_: UnsatisfiedLinkError) {
            libraryLoaded = false
        }
    }

    fun isAvailable(): Boolean = libraryLoaded

    external fun engineVersion(): Int

    external fun buildRoundNative(requestUtf8: ByteArray): ByteArray

    external fun evaluateAnswerNative(
        correctOptionId: Long,
        selectedOptionId: Long,
        deadlineElapsedMs: Long,
        nowElapsedMs: Long,
        alreadyRewardedTodaySeconds: Int,
        rewardPerCorrectSeconds: Int,
        dailyRewardCapSeconds: Int
    ): Int

    fun buildRound(
        grade: Int,
        seed: Long,
        candidates: List<NativeCandidateDto>,
        subject: SubjectCode = SubjectCode.ENGLISH
    ): NativeRoundResult {
        if (!libraryLoaded) {
            return NativeRoundResult.Failure("INTERNAL_ERROR", "Native tvquiz_core library not loaded")
        }
        val ver = engineVersion()
        if (ver != AppPolicy.NATIVE_ENGINE_VERSION) {
            return NativeRoundResult.Failure(
                "ENGINE_VERSION_MISMATCH",
                "Expected native engine ${AppPolicy.NATIVE_ENGINE_VERSION}, got $ver"
            )
        }

        val quotas = AppPolicy.typeQuotasFor(subject, grade).joinToString(",")
        val sb = StringBuilder()
        sb.append(AppPolicy.CONTENT_SCHEMA_VERSION).append('|')
            .append(AppPolicy.NATIVE_ENGINE_VERSION).append('|')
            .append(grade).append('|')
            .append(java.lang.Long.toUnsignedString(seed)).append('|')
            .append(quotas).append('\n')

        for (c in candidates) {
            sb.append(c.questionId).append('|')
                .append(c.type.nativeIndex).append('|')
                .append(c.gradeMin).append('|')
                .append(c.gradeMax).append('|')
                .append(if (c.published) '1' else '0').append('|')
                .append(if (c.recentlyUsed) '1' else '0').append('|')
                .append(if (c.matchesTextbook) '1' else '0').append('|')
                .append(c.options.joinToString(",") { "${it.first}:${if (it.second) 1 else 0}" })
                .append('\n')
        }

        val responseBytes = buildRoundNative(sb.toString().toByteArray(Charsets.UTF_8))
        val json = JSONObject(String(responseBytes, Charsets.UTF_8))
        if (!json.optBoolean("ok", false)) {
            return NativeRoundResult.Failure(
                errorCode = json.optString("errorCode", "INTERNAL_ERROR"),
                message = json.optString("errorMessage", "Unknown native failure")
            )
        }

        val arr = json.getJSONArray("questions")
        val planned = ArrayList<NativePlannedQuestion>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val optArr = item.getJSONArray("optionIds")
            val optIds = ArrayList<Long>(optArr.length())
            for (j in 0 until optArr.length()) {
                optIds.add(optArr.getLong(j))
            }
            planned.add(
                NativePlannedQuestion(
                    questionId = item.getLong("questionId"),
                    typeCode = item.getString("type"),
                    shuffledOptionIds = optIds
                )
            )
        }
        return NativeRoundResult.Success(planned)
    }
}
