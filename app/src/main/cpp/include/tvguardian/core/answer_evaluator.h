#pragma once

#include <cstdint>

namespace tvguardian::core {

enum class AnswerStatus : std::int32_t {
    kCorrect = 0,
    kWrong = 1,
    kTimeout = 2,
    kInvalid = 3,
};

struct AnswerEvaluation {
    AnswerStatus status{AnswerStatus::kInvalid};
    std::int32_t rewardSeconds{0};
    bool recordMistake{false};
};

struct RewardPolicyConfig {
    std::int32_t rewardPerCorrectSeconds{60};
    std::int32_t dailyRewardCapSeconds{3600};
    std::int32_t saturdayPenaltySeconds{300};
};

class AnswerEvaluator {
public:
    // Timeout takes precedence when nowElapsedMs >= deadlineElapsedMs.
    [[nodiscard]] AnswerEvaluation evaluate(
        std::int64_t correctOptionId,
        std::int64_t selectedOptionId,
        std::int64_t deadlineElapsedMs,
        std::int64_t nowElapsedMs,
        std::int32_t alreadyRewardedTodaySeconds,
        const RewardPolicyConfig& config) const noexcept;

    // Pure Saturday review penalty calculation:
    // Once per (week_key, question_id), capped at current available seconds so balance never goes negative across days.
    [[nodiscard]] std::int32_t computeSaturdayPenalty(
        bool alreadyPenalizedThisWeek,
        std::int32_t currentAvailableSeconds,
        const RewardPolicyConfig& config) const noexcept;
};

}  // namespace tvguardian::core
