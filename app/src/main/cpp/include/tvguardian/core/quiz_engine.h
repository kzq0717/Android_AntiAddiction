#pragma once

#include <cstdint>
#include <vector>

#include "tvguardian/core/question_types.h"
#include "tvguardian/core/result.h"
#include "tvguardian/core/round_policy.h"

namespace tvguardian::core {

struct PlannedQuestion {
    std::int64_t questionId{0};
    QuestionType type{QuestionType::kWordMeaning};
    std::vector<std::int64_t> shuffledOptionIds;
};

struct RoundPlan {
    std::int32_t schemaVersion{kContentSchemaVersion};
    std::int32_t engineVersion{kNativeEngineVersion};
    std::int32_t grade{7};
    std::uint64_t seed{0};
    std::vector<PlannedQuestion> questions;
};

class QuizEngine {
public:
    // Strictly samples fixed quotas per QuestionType without replacement,
    // prioritizing textbook-matched and non-recently-used candidates,
    // then shuffles the combined 30 questions and each question's 4 options deterministically.
    [[nodiscard]] Result<RoundPlan> buildRound(
        const RoundPolicy& policy,
        const std::vector<QuestionCandidate>& candidates) const;
};

}  // namespace tvguardian::core
