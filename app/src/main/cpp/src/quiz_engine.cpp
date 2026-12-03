#include "tvguardian/core/quiz_engine.h"

#include <algorithm>
#include <array>
#include <random>
#include <string>
#include <unordered_set>

namespace tvguardian::core {
namespace {

bool isEligibleForGrade(const QuestionCandidate& q, std::int32_t grade) noexcept {
    if (!q.published || q.questionId <= 0) {
        return false;
    }
    if (grade < q.gradeMin || grade > q.gradeMax) {
        return false;
    }
    if (q.options.size() != kRequiredOptionCount) {
        return false;
    }
    std::int32_t correctCount = 0;
    for (const OptionCandidate& opt : q.options) {
        if (opt.optionId <= 0) {
            return false;
        }
        if (opt.isCorrect) {
            ++correctCount;
        }
    }
    return correctCount == 1;
}

// Deterministic SplitMix64 + Fisher-Yates shuffle so results are identical across libstdc++ / libc++ platforms.
std::uint64_t nextSplitMix64(std::uint64_t& state) noexcept {
    std::uint64_t z = (state += 0x9e3779b97f4a7c15ULL);
    z = (z ^ (z >> 30U)) * 0xbf58476d1ce4e5b9ULL;
    z = (z ^ (z >> 27U)) * 0x94d049bb133111ebULL;
    return z ^ (z >> 31U);
}

template <typename T>
void deterministicShuffle(std::vector<T>& items, std::uint64_t& rngState) {
    if (items.size() <= 1) {
        return;
    }
    for (std::size_t i = items.size() - 1; i > 0; --i) {
        const std::size_t j =
            static_cast<std::size_t>(nextSplitMix64(rngState) % static_cast<std::uint64_t>(i + 1));
        std::swap(items[i], items[j]);
    }
}

}  // namespace

Result<RoundPlan> QuizEngine::buildRound(
    const RoundPolicy& policy,
    const std::vector<QuestionCandidate>& candidates) const {
    if (policy.schemaVersion != kContentSchemaVersion) {
        return Result<RoundPlan>::err(
            ErrorCode::kUnsupportedSchema,
            "Unsupported content schemaVersion");
    }
    if (!policy.isValid()) {
        return Result<RoundPlan>::err(
            ErrorCode::kInvalidArgument,
            "Invalid RoundPolicy: grade must be 1..9 and type quotas must sum to 30");
    }

    std::array<std::vector<const QuestionCandidate*>, kQuestionTypeCount> buckets;
    std::unordered_set<std::int64_t> seenQuestionIds;
    seenQuestionIds.reserve(candidates.size());

    for (const QuestionCandidate& cand : candidates) {
        if (!isEligibleForGrade(cand, policy.grade)) {
            continue;
        }
        const auto typeIndex = static_cast<std::size_t>(cand.type);
        if (typeIndex >= kQuestionTypeCount) {
            continue;
        }
        if (!seenQuestionIds.insert(cand.questionId).second) {
            continue;
        }
        buckets[typeIndex].push_back(&cand);
    }

    std::uint64_t rngState = policy.seed ^ 0xa0761d6478bd642fULL;
    std::vector<PlannedQuestion> planned;
    planned.reserve(static_cast<std::size_t>(policy.questionCount));

    for (std::size_t typeIdx = 0; typeIdx < kQuestionTypeCount; ++typeIdx) {
        const auto quota = static_cast<std::size_t>(policy.typeCounts[typeIdx]);
        if (quota == 0) {
            continue;
        }
        auto& bucket = buckets[typeIdx];
        if (bucket.size() < quota) {
            return Result<RoundPlan>::err(
                ErrorCode::kInsufficientCandidates,
                std::string("Insufficient candidates for type ") +
                    questionTypeCode(static_cast<QuestionType>(typeIdx)));
        }

        // Partition into priority tiers:
        // Tier 0: textbook match & not recently used
        // Tier 1: general & not recently used
        // Tier 2: textbook match & recently used
        // Tier 3: general & recently used
        std::array<std::vector<const QuestionCandidate*>, 4> tiers;
        for (const QuestionCandidate* item : bucket) {
            std::size_t tierIdx = 0;
            if (item->matchesTextbook && !item->recentlyUsed) {
                tierIdx = 0;
            } else if (!item->matchesTextbook && !item->recentlyUsed) {
                tierIdx = 1;
            } else if (item->matchesTextbook && item->recentlyUsed) {
                tierIdx = 2;
            } else {
                tierIdx = 3;
            }
            tiers[tierIdx].push_back(item);
        }

        std::size_t picked = 0;
        for (auto& tier : tiers) {
            if (picked >= quota) {
                break;
            }
            std::sort(tier.begin(), tier.end(),
                      [](const QuestionCandidate* a, const QuestionCandidate* b) {
                          return a->questionId < b->questionId;
                      });
            deterministicShuffle(tier, rngState);

            for (const QuestionCandidate* chosen : tier) {
                if (picked >= quota) {
                    break;
                }
                std::vector<std::int64_t> optionIds;
                optionIds.reserve(kRequiredOptionCount);
                for (const OptionCandidate& opt : chosen->options) {
                    optionIds.push_back(opt.optionId);
                }
                std::sort(optionIds.begin(), optionIds.end());
                deterministicShuffle(optionIds, rngState);

                planned.push_back(PlannedQuestion{
                    .questionId = chosen->questionId,
                    .type = chosen->type,
                    .shuffledOptionIds = std::move(optionIds),
                });
                ++picked;
            }
        }
    }

    if (planned.size() != static_cast<std::size_t>(policy.questionCount)) {
        return Result<RoundPlan>::err(
            ErrorCode::kInternalError,
            "Planned question count does not match policy");
    }

    // Globally shuffle the 30 selected questions deterministically.
    deterministicShuffle(planned, rngState);

    // Final duplicate safeguard
    std::unordered_set<std::int64_t> finalIds;
    finalIds.reserve(planned.size());
    for (const PlannedQuestion& pq : planned) {
        if (!finalIds.insert(pq.questionId).second) {
            return Result<RoundPlan>::err(
                ErrorCode::kDuplicateQuestion,
                "Duplicate question detected in final round plan");
        }
    }

    return Result<RoundPlan>::ok(RoundPlan{
        .schemaVersion = policy.schemaVersion,
        .engineVersion = kNativeEngineVersion,
        .grade = policy.grade,
        .seed = policy.seed,
        .questions = std::move(planned),
    });
}

}  // namespace tvguardian::core
