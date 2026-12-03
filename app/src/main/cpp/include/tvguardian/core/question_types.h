#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace tvguardian::core {

constexpr std::size_t kQuestionTypeCount = 7;
constexpr std::int32_t kFixedRoundQuestionCount = 30;
constexpr std::size_t kRequiredOptionCount = 4;

enum class QuestionType : std::int32_t {
    kWordMeaning = 0,
    kSocialPhrase = 1,
    kWordFill = 2,
    kSpellingCompletion = 3,
    kSoundRecognition = 4,
    kWordClass = 5,
    kListeningMeaning = 6,
};

inline bool isValidQuestionType(std::int32_t raw) noexcept {
    return raw >= 0 && raw < static_cast<std::int32_t>(kQuestionTypeCount);
}

inline const char* questionTypeCode(QuestionType type) noexcept {
    switch (type) {
        case QuestionType::kWordMeaning: return "WORD_MEANING";
        case QuestionType::kSocialPhrase: return "SOCIAL_PHRASE";
        case QuestionType::kWordFill: return "WORD_FILL";
        case QuestionType::kSpellingCompletion: return "SPELLING_COMPLETION";
        case QuestionType::kSoundRecognition: return "SOUND_RECOGNITION";
        case QuestionType::kWordClass: return "WORD_CLASS";
        case QuestionType::kListeningMeaning: return "LISTENING_MEANING";
    }
    return "UNKNOWN";
}

struct OptionCandidate {
    std::int64_t optionId{0};
    std::string text;
    std::string normalizedText;
    std::string partOfSpeech;
    char initialLetter{'\0'};
    std::int32_t glossLength{0};
    std::int32_t gradeLevel{1};
    double validityScore{1.0};
    bool isCorrect{false};
    bool isSynonymConflict{false};
};

struct QuestionCandidate {
    std::int64_t questionId{0};
    QuestionType type{QuestionType::kWordMeaning};
    std::int32_t gradeMin{1};
    std::int32_t gradeMax{9};
    bool published{true};
    bool recentlyUsed{false};
    bool matchesTextbook{false};
    std::string promptAudioId;
    std::vector<OptionCandidate> options;
};

}  // namespace tvguardian::core
