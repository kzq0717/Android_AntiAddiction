#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "tvguardian/core/question_types.h"
#include "tvguardian/core/result.h"

namespace tvguardian::core {

struct ValidationIssue {
    std::int64_t questionId{0};
    ErrorCode code{ErrorCode::kOk};
    std::string detail;
};

struct ValidationReport {
    std::size_t totalChecked{0};
    std::size_t validCount{0};
    std::vector<ValidationIssue> issues;

    [[nodiscard]] bool passed() const noexcept { return issues.empty(); }
};

class ContentValidator {
public:
    [[nodiscard]] ValidationReport validateQuestions(
        const std::vector<QuestionCandidate>& questions,
        bool requireAudioAsset = false) const;

    [[nodiscard]] static bool isSafeRelativeAssetPath(const std::string& path) noexcept;
};

}  // namespace tvguardian::core
