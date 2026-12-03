#include "tvguardian/core/distractor_ranker.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <unordered_set>

namespace tvguardian::core {
namespace {

std::string normalizeText(const std::string& input) {
    std::string out;
    out.reserve(input.size());
    bool prevSpace = true;
    for (unsigned char ch : input) {
        if (std::isspace(ch) != 0) {
            if (!prevSpace) {
                out.push_back(' ');
                prevSpace = true;
            }
        } else {
            out.push_back(static_cast<char>(std::tolower(ch)));
            prevSpace = false;
        }
    }
    if (!out.empty() && out.back() == ' ') {
        out.pop_back();
    }
    return out;
}

char lowerAscii(char c) noexcept {
    return static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
}

}  // namespace

Result<std::vector<RankedDistractor>> DistractorRanker::rankAndSelect(
    QuestionType questionType,
    const OptionCandidate& correctOption,
    const std::vector<OptionCandidate>& pool,
    std::size_t requiredCount) const {
    if (requiredCount == 0) {
        return Result<std::vector<RankedDistractor>>::err(
            ErrorCode::kInvalidArgument, "requiredCount must be > 0");
    }

    const std::string correctNorm = correctOption.normalizedText.empty()
                                        ? normalizeText(correctOption.text)
                                        : correctOption.normalizedText;
    const char correctInitial = lowerAscii(correctOption.initialLetter);

    std::unordered_set<std::string> seenTexts;
    seenTexts.insert(correctNorm);

    std::unordered_set<std::int64_t> seenIds;
    seenIds.insert(correctOption.optionId);

    std::vector<RankedDistractor> ranked;
    ranked.reserve(pool.size());

    for (const OptionCandidate& cand : pool) {
        if (cand.isCorrect || cand.isSynonymConflict) {
            continue;
        }
        if (seenIds.contains(cand.optionId)) {
            continue;
        }
        const std::string candNorm =
            cand.normalizedText.empty() ? normalizeText(cand.text) : cand.normalizedText;
        if (candNorm.empty() || seenTexts.contains(candNorm)) {
            continue;
        }

        if (questionType == QuestionType::kWordClass) {
            // Word class (POS) questions use POS category labels; never pick the same POS as distractor.
            if (!cand.partOfSpeech.empty() && cand.partOfSpeech == correctOption.partOfSpeech) {
                continue;
            }
        }

        seenIds.insert(cand.optionId);
        seenTexts.insert(candNorm);

        const bool samePos =
            (questionType != QuestionType::kWordClass) &&
            !correctOption.partOfSpeech.empty() &&
            cand.partOfSpeech == correctOption.partOfSpeech;

        const bool sameInitial =
            (questionType != QuestionType::kWordClass) &&
            correctInitial != '\0' &&
            lowerAscii(cand.initialLetter) == correctInitial;

        const std::int32_t glossDelta =
            std::abs(cand.glossLength - correctOption.glossLength);
        const std::int32_t gradeDist =
            std::abs(cand.gradeLevel - correctOption.gradeLevel);

        ranked.push_back(RankedDistractor{
            .optionId = cand.optionId,
            .samePos = samePos,
            .sameInitial = sameInitial,
            .glossLengthDelta = glossDelta,
            .gradeDistance = gradeDist,
            .validityScore = cand.validityScore,
        });
    }

    if (ranked.size() < requiredCount) {
        return Result<std::vector<RankedDistractor>>::err(
            ErrorCode::kInvalidOptionSet,
            "Insufficient validated distractors after deduplication and conflict filtering");
    }

    std::sort(ranked.begin(), ranked.end(),
              [](const RankedDistractor& a, const RankedDistractor& b) {
                  if (a.samePos != b.samePos) {
                      return a.samePos > b.samePos;
                  }
                  if (a.sameInitial != b.sameInitial) {
                      return a.sameInitial > b.sameInitial;
                  }
                  if (a.glossLengthDelta != b.glossLengthDelta) {
                      return a.glossLengthDelta < b.glossLengthDelta;
                  }
                  if (a.gradeDistance != b.gradeDistance) {
                      return a.gradeDistance < b.gradeDistance;
                  }
                  if (a.validityScore != b.validityScore) {
                      return a.validityScore > b.validityScore;
                  }
                  return a.optionId < b.optionId;
              });

    ranked.resize(requiredCount);
    return Result<std::vector<RankedDistractor>>::ok(std::move(ranked));
}

}  // namespace tvguardian::core
