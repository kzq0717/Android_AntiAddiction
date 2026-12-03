#include <jni.h>

#include <cstdint>
#include <exception>
#include <sstream>
#include <string>
#include <vector>

#include "tvguardian/core/answer_evaluator.h"
#include "tvguardian/core/content_validator.h"
#include "tvguardian/core/quiz_engine.h"
#include "tvguardian/core/result.h"
#include "tvguardian/core/round_policy.h"

namespace {

using namespace tvguardian::core;

std::string byteArrayToString(JNIEnv* env, jbyteArray arr) {
    if (arr == nullptr) {
        return {};
    }
    const jsize len = env->GetArrayLength(arr);
    if (len <= 0) {
        return {};
    }
    std::string out(static_cast<std::size_t>(len), '\0');
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(out.data()));
    return out;
}

jbyteArray stringToByteArray(JNIEnv* env, const std::string& text) {
    const auto len = static_cast<jsize>(text.size());
    jbyteArray arr = env->NewByteArray(len);
    if (arr != nullptr && len > 0) {
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(text.data()));
    }
    return arr;
}

std::string escapeJson(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (char c : input) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

std::string makeErrorJson(ErrorCode code, const std::string& message) {
    std::ostringstream oss;
    oss << "{\"ok\":false,\"engineVersion\":" << kNativeEngineVersion
        << ",\"errorCode\":\"" << errorCodeName(code)
        << "\",\"errorMessage\":\"" << escapeJson(message) << "\"}";
    return oss.str();
}

// Compact line-based deterministic wire format for JNI bulk round building:
// Line 0: schemaVersion|engineVersion|grade|seed|c0,c1,c2,c3,c4,c5,c6
// Line 1..N: questionId|typeInt|gradeMin|gradeMax|published(0/1)|recentlyUsed(0/1)|matchesTextbook(0/1)|optId0:c0,optId1:c1,optId2:c2,optId3:c3
std::vector<std::string> splitChar(const std::string& s, char delim) {
    std::vector<std::string> parts;
    std::string current;
    for (char c : s) {
        if (c == delim) {
            parts.push_back(current);
            current.clear();
        } else {
            current.push_back(c);
        }
    }
    parts.push_back(current);
    return parts;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_tvguardian_antiaddiction_nativebridge_NativeQuizBridge_engineVersion(
    JNIEnv* /*env*/,
    jobject /*thiz*/) {
    return static_cast<jint>(kNativeEngineVersion);
}

JNIEXPORT jbyteArray JNICALL
Java_com_tvguardian_antiaddiction_nativebridge_NativeQuizBridge_buildRoundNative(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray requestUtf8) {
    try {
        const std::string payload = byteArrayToString(env, requestUtf8);
        if (payload.empty()) {
            return stringToByteArray(env, makeErrorJson(ErrorCode::kInvalidArgument, "Empty request"));
        }

        std::istringstream iss(payload);
        std::string headerLine;
        if (!std::getline(iss, headerLine)) {
            return stringToByteArray(env, makeErrorJson(ErrorCode::kInvalidArgument, "Missing header"));
        }

        const auto headerCols = splitChar(headerLine, '|');
        if (headerCols.size() != 5) {
            return stringToByteArray(env, makeErrorJson(ErrorCode::kInvalidArgument, "Malformed header"));
        }

        const std::int32_t schemaVer = std::stoi(headerCols[0]);
        const std::int32_t requestedEngineVer = std::stoi(headerCols[1]);
        if (requestedEngineVer != kNativeEngineVersion) {
            return stringToByteArray(
                env, makeErrorJson(ErrorCode::kEngineVersionMismatch, "Native engine version mismatch"));
        }

        RoundPolicy policy;
        policy.schemaVersion = schemaVer;
        policy.grade = std::stoi(headerCols[2]);
        policy.seed = std::stoull(headerCols[3]);

        const auto quotaCols = splitChar(headerCols[4], ',');
        if (quotaCols.size() != kQuestionTypeCount) {
            return stringToByteArray(env, makeErrorJson(ErrorCode::kInvalidArgument, "Invalid type quota array"));
        }
        for (std::size_t i = 0; i < kQuestionTypeCount; ++i) {
            policy.typeCounts[i] = std::stoi(quotaCols[i]);
        }

        std::vector<QuestionCandidate> candidates;
        std::string line;
        while (std::getline(iss, line)) {
            if (line.empty()) {
                continue;
            }
            const auto cols = splitChar(line, '|');
            if (cols.size() != 8) {
                continue;
            }
            const std::int32_t rawType = std::stoi(cols[1]);
            if (!isValidQuestionType(rawType)) {
                continue;
            }

            QuestionCandidate qc;
            qc.questionId = std::stoll(cols[0]);
            qc.type = static_cast<QuestionType>(rawType);
            qc.gradeMin = std::stoi(cols[2]);
            qc.gradeMax = std::stoi(cols[3]);
            qc.published = (cols[4] == "1");
            qc.recentlyUsed = (cols[5] == "1");
            qc.matchesTextbook = (cols[6] == "1");

            const auto optParts = splitChar(cols[7], ',');
            for (const std::string& optSpec : optParts) {
                const auto kv = splitChar(optSpec, ':');
                if (kv.size() == 2) {
                    OptionCandidate oc;
                    oc.optionId = std::stoll(kv[0]);
                    oc.isCorrect = (kv[1] == "1");
                    qc.options.push_back(oc);
                }
            }
            candidates.push_back(std::move(qc));
        }

        QuizEngine engine;
        const auto result = engine.buildRound(policy, candidates);
        if (!result.isOk()) {
            return stringToByteArray(env, makeErrorJson(result.errorCode(), result.errorMessage()));
        }

        const RoundPlan& plan = result.value();
        std::ostringstream out;
        out << "{\"ok\":true,\"schemaVersion\":" << plan.schemaVersion
            << ",\"engineVersion\":" << plan.engineVersion
            << ",\"grade\":" << plan.grade
            << ",\"seed\":" << plan.seed
            << ",\"questions\":[";
        for (std::size_t i = 0; i < plan.questions.size(); ++i) {
            if (i > 0) {
                out << ',';
            }
            const PlannedQuestion& pq = plan.questions[i];
            out << "{\"questionId\":" << pq.questionId
                << ",\"type\":\"" << questionTypeCode(pq.type)
                << "\",\"optionIds\":[";
            for (std::size_t j = 0; j < pq.shuffledOptionIds.size(); ++j) {
                if (j > 0) {
                    out << ',';
                }
                out << pq.shuffledOptionIds[j];
            }
            out << "]}";
        }
        out << "]}";
        return stringToByteArray(env, out.str());
    } catch (const std::exception& ex) {
        return stringToByteArray(env, makeErrorJson(ErrorCode::kInternalError, ex.what()));
    } catch (...) {
        return stringToByteArray(env, makeErrorJson(ErrorCode::kInternalError, "Unknown native error"));
    }
}

JNIEXPORT jint JNICALL
Java_com_tvguardian_antiaddiction_nativebridge_NativeQuizBridge_evaluateAnswerNative(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong correctOptionId,
    jlong selectedOptionId,
    jlong deadlineElapsedMs,
    jlong nowElapsedMs,
    jint alreadyRewardedTodaySeconds,
    jint rewardPerCorrectSeconds,
    jint dailyRewardCapSeconds) {
    AnswerEvaluator evaluator;
    RewardPolicyConfig cfg;
    cfg.rewardPerCorrectSeconds = rewardPerCorrectSeconds;
    cfg.dailyRewardCapSeconds = dailyRewardCapSeconds;
    const AnswerEvaluation res = evaluator.evaluate(
        correctOptionId,
        selectedOptionId,
        deadlineElapsedMs,
        nowElapsedMs,
        alreadyRewardedTodaySeconds,
        cfg);
    // Pack status in upper 16 bits and rewardSeconds in lower 16 bits for zero-allocation primitive return.
    return (static_cast<jint>(res.status) << 16) | (static_cast<jint>(res.rewardSeconds) & 0xFFFF);
}

}  // extern "C"
