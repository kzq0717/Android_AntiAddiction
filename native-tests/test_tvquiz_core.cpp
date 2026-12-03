#include <array>
#include <cassert>
#include <cstdint>
#include <iostream>
#include <unordered_set>
#include <vector>

#include "tvguardian/core/answer_evaluator.h"
#include "tvguardian/core/content_validator.h"
#include "tvguardian/core/distractor_ranker.h"
#include "tvguardian/core/quiz_engine.h"
#include "tvguardian/core/round_policy.h"

using namespace tvguardian::core;

namespace {

std::vector<QuestionCandidate> makeRichCandidatePool(std::int32_t grade) {
    std::vector<QuestionCandidate> pool;
    std::int64_t nextQid = 1000;
    std::int64_t nextOptId = 10000;

    for (std::size_t t = 0; t < kQuestionTypeCount; ++t) {
        for (int i = 0; i < 15; ++i) {
            QuestionCandidate qc;
            qc.questionId = nextQid++;
            qc.type = static_cast<QuestionType>(t);
            qc.gradeMin = 1;
            qc.gradeMax = 9;
            qc.published = true;
            qc.recentlyUsed = (i >= 12);
            qc.matchesTextbook = (i < 5);
            qc.promptAudioId = "audio/en/word/q_" + std::to_string(qc.questionId) + ".mp3";

            for (int k = 0; k < 4; ++k) {
                OptionCandidate oc;
                oc.optionId = nextOptId++;
                oc.text = "opt_" + std::to_string(qc.questionId) + "_" + std::to_string(k);
                oc.isCorrect = (k == 0);
                oc.gradeLevel = grade;
                qc.options.push_back(oc);
            }
            pool.push_back(std::move(qc));
        }
    }
    return pool;
}

void testGrade7ExactQuotaAndDeterminism() {
    QuizEngine engine;
    const auto candidates = makeRichCandidatePool(7);
    const RoundPolicy policy = RoundPolicy::forGrade(7, 424242ULL);

    const auto res1 = engine.buildRound(policy, candidates);
    assert(res1.isOk());
    assert(res1.value().questions.size() == 30);

    std::array<std::int32_t, kQuestionTypeCount> counts{};
    std::unordered_set<std::int64_t> ids;
    for (const auto& pq : res1.value().questions) {
        assert(ids.insert(pq.questionId).second);
        assert(pq.shuffledOptionIds.size() == 4);
        counts[static_cast<std::size_t>(pq.type)]++;
    }
    const std::array<std::int32_t, kQuestionTypeCount> expected{7, 5, 5, 4, 4, 3, 2};
    assert(counts == expected);

    // Same seed must yield byte-for-byte identical order and option shuffles
    const auto res2 = engine.buildRound(policy, candidates);
    assert(res2.isOk());
    for (std::size_t i = 0; i < 30; ++i) {
        assert(res1.value().questions[i].questionId == res2.value().questions[i].questionId);
        assert(res1.value().questions[i].shuffledOptionIds == res2.value().questions[i].shuffledOptionIds);
    }
    std::cout << "[PASS] testGrade7ExactQuotaAndDeterminism\n";
}

void testGrade1EnlightenmentQuotaZeroPos() {
    QuizEngine engine;
    const auto candidates = makeRichCandidatePool(1);
    const RoundPolicy policy = RoundPolicy::forGrade(1, 999ULL);

    const auto res = engine.buildRound(policy, candidates);
    assert(res.isOk());
    assert(res.value().questions.size() == 30);

    std::array<std::int32_t, kQuestionTypeCount> counts{};
    for (const auto& pq : res.value().questions) {
        counts[static_cast<std::size_t>(pq.type)]++;
    }
    // Grades 1-2: 10,8,4,3,2,0,3
    const std::array<std::int32_t, kQuestionTypeCount> expected{10, 8, 4, 3, 2, 0, 3};
    assert(counts == expected);
    std::cout << "[PASS] testGrade1EnlightenmentQuotaZeroPos\n";
}

void testInsufficientCandidatesFailsExplicitly() {
    QuizEngine engine;
    std::vector<QuestionCandidate> smallPool = makeRichCandidatePool(7);
    // Remove all LISTENING_MEANING questions
    std::vector<QuestionCandidate> filtered;
    for (const auto& q : smallPool) {
        if (q.type != QuestionType::kListeningMeaning) {
            filtered.push_back(q);
        }
    }
    const auto res = engine.buildRound(RoundPolicy::forGrade(7, 123ULL), filtered);
    assert(!res.isOk());
    assert(res.errorCode() == ErrorCode::kInsufficientCandidates);
    std::cout << "[PASS] testInsufficientCandidatesFailsExplicitly\n";
}

void testUnsupportedSchemaRejected() {
    QuizEngine engine;
    RoundPolicy policy = RoundPolicy::forGrade(7, 1ULL);
    policy.schemaVersion = 99;
    const auto res = engine.buildRound(policy, makeRichCandidatePool(7));
    assert(!res.isOk());
    assert(res.errorCode() == ErrorCode::kUnsupportedSchema);
    std::cout << "[PASS] testUnsupportedSchemaRejected\n";
}

void testDistractorRankingLexicographicOrder() {
    DistractorRanker ranker;
    OptionCandidate correct{
        .optionId = 1,
        .text = "apple",
        .normalizedText = "apple",
        .partOfSpeech = "noun",
        .initialLetter = 'a',
        .glossLength = 2,
        .gradeLevel = 3,
        .validityScore = 1.0,
        .isCorrect = true,
        .isSynonymConflict = false,
    };

    std::vector<OptionCandidate> pool{
        // Best: same POS (noun), same initial ('a'), glossDelta=0
        {2, "ant", "ant", "noun", 'a', 2, 3, 0.9, false, false},
        // Second: same POS (noun), same initial ('a'), glossDelta=2
        {3, "apricot", "apricot", "noun", 'a', 4, 4, 0.95, false, false},
        // Third: same POS (noun), diff initial ('b'), glossDelta=0
        {4, "banana", "banana", "noun", 'b', 2, 3, 1.0, false, false},
        // Fourth: diff POS (verb), same initial ('a'), glossDelta=0
        {5, "ask", "ask", "verb", 'a', 2, 3, 1.0, false, false},
        // Filtered out: synonym conflict
        {6, "malus", "malus", "noun", 'a', 2, 3, 1.0, false, true},
    };

    const auto ranked = ranker.rankAndSelect(QuestionType::kWordMeaning, correct, pool, 3);
    assert(ranked.isOk());
    assert(ranked.value().size() == 3);
    assert(ranked.value()[0].optionId == 2);
    assert(ranked.value()[1].optionId == 3);
    assert(ranked.value()[2].optionId == 4);
    std::cout << "[PASS] testDistractorRankingLexicographicOrder\n";
}

void testWordClassExcludesSamePos() {
    DistractorRanker ranker;
    OptionCandidate correct{
        .optionId = 10,
        .text = "名词 (n.)",
        .normalizedText = "名词 (n.)",
        .partOfSpeech = "noun",
        .initialLetter = 'n',
        .glossLength = 4,
        .gradeLevel = 7,
        .validityScore = 1.0,
        .isCorrect = true,
        .isSynonymConflict = false,
    };
    std::vector<OptionCandidate> pool{
        {11, "名词复数", "名词复数", "noun", 'n', 4, 7, 1.0, false, false},
        {12, "动词 (v.)", "动词 (v.)", "verb", 'v', 4, 7, 1.0, false, false},
        {13, "形容词 (adj.)", "形容词 (adj.)", "adj", 'a', 5, 7, 1.0, false, false},
        {14, "副词 (adv.)", "副词 (adv.)", "adv", 'a', 5, 7, 1.0, false, false},
    };
    const auto ranked = ranker.rankAndSelect(QuestionType::kWordClass, correct, pool, 3);
    assert(ranked.isOk());
    for (const auto& d : ranked.value()) {
        assert(d.optionId != 11);
    }
    std::cout << "[PASS] testWordClassExcludesSamePos\n";
}

void testAnswerEvaluationTimeoutPrecedenceAndDailyCap() {
    AnswerEvaluator eval;
    RewardPolicyConfig cfg{.rewardPerCorrectSeconds = 60, .dailyRewardCapSeconds = 100, .saturdayPenaltySeconds = 300};

    // Correct before deadline -> +60s
    const auto r1 = eval.evaluate(10, 10, 45000, 44999, 0, cfg);
    assert(r1.status == AnswerStatus::kCorrect);
    assert(r1.rewardSeconds == 60);
    assert(!r1.recordMistake);

    // Correct near daily cap (already 60s of 100s cap) -> truncated to +40s
    const auto r2 = eval.evaluate(10, 10, 45000, 10000, 60, cfg);
    assert(r2.status == AnswerStatus::kCorrect);
    assert(r2.rewardSeconds == 40);

    // Exact deadline with correct option -> TIMEOUT takes precedence, mistake recorded
    const auto r3 = eval.evaluate(10, 10, 45000, 45000, 0, cfg);
    assert(r3.status == AnswerStatus::kTimeout);
    assert(r3.rewardSeconds == 0);
    assert(r3.recordMistake);

    // Saturday penalty: first time deducts min(300, available), second time 0
    assert(eval.computeSaturdayPenalty(false, 500, cfg) == 300);
    assert(eval.computeSaturdayPenalty(false, 120, cfg) == 120);
    assert(eval.computeSaturdayPenalty(true, 500, cfg) == 0);
    std::cout << "[PASS] testAnswerEvaluationTimeoutPrecedenceAndDailyCap\n";
}

void testContentValidatorCatchesMultiAnswerAndPathTraversal() {
    ContentValidator validator;
    auto pool = makeRichCandidatePool(7);
    assert(validator.validateQuestions(pool, true).passed());

    // Break question 0 with 2 correct answers and unsafe path
    pool[0].options[1].isCorrect = true;
    pool[0].promptAudioId = "../secret.mp3";
    const auto report = validator.validateQuestions(pool, true);
    assert(!report.passed());
    assert(report.issues.size() >= 2);
    assert(!ContentValidator::isSafeRelativeAssetPath("../etc/passwd"));
    assert(!ContentValidator::isSafeRelativeAssetPath("/abs/path.mp3"));
    assert(ContentValidator::isSafeRelativeAssetPath("audio/en/word/apple.mp3"));
    std::cout << "[PASS] testContentValidatorCatchesMultiAnswerAndPathTraversal\n";
}

}  // namespace

int main() {
    testGrade7ExactQuotaAndDeterminism();
    testGrade1EnlightenmentQuotaZeroPos();
    testInsufficientCandidatesFailsExplicitly();
    testUnsupportedSchemaRejected();
    testDistractorRankingLexicographicOrder();
    testWordClassExcludesSamePos();
    testAnswerEvaluationTimeoutPrecedenceAndDailyCap();
    testContentValidatorCatchesMultiAnswerAndPathTraversal();
    std::cout << "ALL C++20 NATIVE CORE TESTS PASSED!\n";
    return 0;
}
