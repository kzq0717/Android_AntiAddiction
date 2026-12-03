#pragma once

#include <array>
#include <cstdint>
#include <numeric>

#include "tvguardian/core/question_types.h"

namespace tvguardian::core {

struct RoundPolicy {
    std::int32_t schemaVersion{1};
    std::int32_t grade{7};
    std::int32_t questionCount{kFixedRoundQuestionCount};
    std::array<std::int32_t, kQuestionTypeCount> typeCounts{7, 5, 5, 4, 4, 3, 2};
    std::uint64_t seed{0};

    [[nodiscard]] bool isValid() const noexcept {
        if (grade < 1 || grade > 9) {
            return false;
        }
        if (questionCount != kFixedRoundQuestionCount) {
            return false;
        }
        std::int32_t sum = 0;
        for (std::int32_t c : typeCounts) {
            if (c < 0) {
                return false;
            }
            sum += c;
        }
        return sum == questionCount;
    }

    static RoundPolicy forGrade(std::int32_t grade, std::uint64_t seed) noexcept {
        RoundPolicy policy;
        policy.grade = grade;
        policy.seed = seed;
        if (grade <= 2) {
            // Grades 1-2 (Enlightenment): no formal POS terminology, phonics instead of IPA
            policy.typeCounts = {10, 8, 4, 3, 2, 0, 3};
        } else if (grade <= 4) {
            policy.typeCounts = {8, 6, 5, 4, 2, 1, 4};
        } else if (grade <= 6) {
            policy.typeCounts = {7, 5, 5, 4, 3, 2, 4};
        } else {
            // Grades 7-9: canonical V1.0 ratio 7/5/5/4/4/3/2
            policy.typeCounts = {7, 5, 5, 4, 4, 3, 2};
        }
        return policy;
    }
};

}  // namespace tvguardian::core
