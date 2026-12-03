#include "tvguardian/core/content_validator.h"

#include <unordered_set>

namespace tvguardian::core {

bool ContentValidator::isSafeRelativeAssetPath(const std::string& path) noexcept {
    if (path.empty()) {
        return false;
    }
    if (path.front() == '/' || path.front() == '\\') {
        return false;
    }
    if (path.find("..") != std::string::npos || path.find('\\') != std::string::npos) {
        return false;
    }
    return true;
}

ValidationReport ContentValidator::validateQuestions(
    const std::vector<QuestionCandidate>& questions,
    bool requireAudioAsset) const {
    ValidationReport report;
    report.totalChecked = questions.size();

    std::unordered_set<std::int64_t> seenQuestionIds;
    seenQuestionIds.reserve(questions.size());

    for (const QuestionCandidate& q : questions) {
        bool ok = true;

        if (q.questionId <= 0) {
            report.issues.push_back({q.questionId, ErrorCode::kInvalidArgument,
                                     "questionId must be positive"});
            ok = false;
        } else if (!seenQuestionIds.insert(q.questionId).second) {
            report.issues.push_back({q.questionId, ErrorCode::kDuplicateQuestion,
                                     "duplicate questionId in content pack"});
            ok = false;
        }

        if (q.gradeMin < 1 || q.gradeMax > 9 || q.gradeMin > q.gradeMax) {
            report.issues.push_back({q.questionId, ErrorCode::kInvalidArgument,
                                     "grade range must be within 1..9"});
            ok = false;
        }

        if (requireAudioAsset && !isSafeRelativeAssetPath(q.promptAudioId)) {
            report.issues.push_back({q.questionId, ErrorCode::kInvalidArgument,
                                     "missing or unsafe prompt audio reference"});
            ok = false;
        }

        if (q.options.size() != kRequiredOptionCount) {
            report.issues.push_back({q.questionId, ErrorCode::kInvalidOptionSet,
                                     "question must have exactly 4 options"});
            ok = false;
        } else {
            std::int32_t correctCount = 0;
            std::unordered_set<std::int64_t> optionIds;
            std::unordered_set<std::string> optionTexts;
            for (const OptionCandidate& opt : q.options) {
                if (opt.optionId <= 0 || !optionIds.insert(opt.optionId).second) {
                    report.issues.push_back({q.questionId, ErrorCode::kInvalidOptionSet,
                                             "invalid or duplicate optionId"});
                    ok = false;
                }
                const std::string& key = opt.normalizedText.empty() ? opt.text : opt.normalizedText;
                if (key.empty() || !optionTexts.insert(key).second) {
                    report.issues.push_back({q.questionId, ErrorCode::kInvalidOptionSet,
                                             "empty or duplicate option text"});
                    ok = false;
                }
                if (opt.isCorrect) {
                    ++correctCount;
                }
            }
            if (correctCount != 1) {
                report.issues.push_back({q.questionId, ErrorCode::kInvalidOptionSet,
                                         "question must have exactly 1 correct option"});
                ok = false;
            }
        }

        if (ok) {
            ++report.validCount;
        }
    }

    return report;
}

}  // namespace tvguardian::core
