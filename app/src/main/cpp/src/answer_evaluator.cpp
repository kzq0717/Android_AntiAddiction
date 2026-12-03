#include "tvguardian/core/answer_evaluator.h"

#include <algorithm>

namespace tvguardian::core {

AnswerEvaluation AnswerEvaluator::evaluate(
    std::int64_t correctOptionId,
    std::int64_t selectedOptionId,
    std::int64_t deadlineElapsedMs,
    std::int64_t nowElapsedMs,
    std::int32_t alreadyRewardedTodaySeconds,
    const RewardPolicyConfig& config) const noexcept {
    if (correctOptionId <= 0 || deadlineElapsedMs <= 0 || nowElapsedMs < 0) {
        return AnswerEvaluation{
            .status = AnswerStatus::kInvalid,
            .rewardSeconds = 0,
            .recordMistake = false,
        };
    }

    // Timeout strictly takes precedence over a simultaneous key press at deadline.
    if (nowElapsedMs >= deadlineElapsedMs) {
        return AnswerEvaluation{
            .status = AnswerStatus::kTimeout,
            .rewardSeconds = 0,
            .recordMistake = true,
        };
    }

    if (selectedOptionId <= 0) {
        return AnswerEvaluation{
            .status = AnswerStatus::kInvalid,
            .rewardSeconds = 0,
            .recordMistake = false,
        };
    }

    if (selectedOptionId == correctOptionId) {
        const std::int32_t clampedRewarded = std::max(0, alreadyRewardedTodaySeconds);
        const std::int32_t remainingCap =
            std::max(0, config.dailyRewardCapSeconds - clampedRewarded);
        const std::int32_t grant =
            std::min(std::max(0, config.rewardPerCorrectSeconds), remainingCap);
        return AnswerEvaluation{
            .status = AnswerStatus::kCorrect,
            .rewardSeconds = grant,
            .recordMistake = false,
        };
    }

    return AnswerEvaluation{
        .status = AnswerStatus::kWrong,
        .rewardSeconds = 0,
        .recordMistake = true,
    };
}

std::int32_t AnswerEvaluator::computeSaturdayPenalty(
    bool alreadyPenalizedThisWeek,
    std::int32_t currentAvailableSeconds,
    const RewardPolicyConfig& config) const noexcept {
    if (alreadyPenalizedThisWeek || currentAvailableSeconds <= 0) {
        return 0;
    }
    const std::int32_t penalty = std::max(0, config.saturdayPenaltySeconds);
    return std::min(penalty, currentAvailableSeconds);
}

}  // namespace tvguardian::core
