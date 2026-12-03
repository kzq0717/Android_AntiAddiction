#pragma once

#include <cstdint>
#include <vector>

#include "tvguardian/core/question_types.h"
#include "tvguardian/core/result.h"

namespace tvguardian::core {

struct RankedDistractor {
    std::int64_t optionId{0};
    bool samePos{false};
    bool sameInitial{false};
    std::int32_t glossLengthDelta{0};
    std::int32_t gradeDistance{0};
    double validityScore{0.0};
};

class DistractorRanker {
public:
    // Deterministic lexicographic sort:
    // (samePos DESC, sameInitial DESC, abs(glossLengthDelta) ASC,
    //  gradeDistance ASC, validityScore DESC, optionId ASC)
    // Special rule for WORD_CLASS: POS labels use distinct confusion categories rather than same-POS/initial matching.
    [[nodiscard]] Result<std::vector<RankedDistractor>> rankAndSelect(
        QuestionType questionType,
        const OptionCandidate& correctOption,
        const std::vector<OptionCandidate>& pool,
        std::size_t requiredCount = 3) const;
};

}  // namespace tvguardian::core
