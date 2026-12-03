#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <utility>

namespace tvguardian::core {

constexpr std::int32_t kNativeEngineVersion = 1;
constexpr std::int32_t kContentSchemaVersion = 1;

enum class ErrorCode : std::int32_t {
    kOk = 0,
    kInvalidArgument = 1,
    kInsufficientCandidates = 2,
    kDuplicateQuestion = 3,
    kInvalidOptionSet = 4,
    kUnsupportedSchema = 5,
    kEngineVersionMismatch = 6,
    kInternalError = 7,
};

inline const char* errorCodeName(ErrorCode code) noexcept {
    switch (code) {
        case ErrorCode::kOk: return "OK";
        case ErrorCode::kInvalidArgument: return "INVALID_ARGUMENT";
        case ErrorCode::kInsufficientCandidates: return "INSUFFICIENT_CANDIDATES";
        case ErrorCode::kDuplicateQuestion: return "DUPLICATE_QUESTION";
        case ErrorCode::kInvalidOptionSet: return "INVALID_OPTION_SET";
        case ErrorCode::kUnsupportedSchema: return "UNSUPPORTED_SCHEMA";
        case ErrorCode::kEngineVersionMismatch: return "ENGINE_VERSION_MISMATCH";
        case ErrorCode::kInternalError: return "INTERNAL_ERROR";
    }
    return "INTERNAL_ERROR";
}

template <typename T>
class Result {
public:
    static Result<T> ok(T value) {
        return Result<T>(std::move(value));
    }

    static Result<T> err(ErrorCode code, std::string message) {
        return Result<T>(code, std::move(message));
    }

    [[nodiscard]] bool isOk() const noexcept { return code_ == ErrorCode::kOk; }
    [[nodiscard]] ErrorCode errorCode() const noexcept { return code_; }
    [[nodiscard]] const std::string& errorMessage() const noexcept { return message_; }

    [[nodiscard]] const T& value() const { return value_.value(); }
    [[nodiscard]] T& value() { return value_.value(); }

private:
    explicit Result(T value)
        : code_(ErrorCode::kOk), value_(std::move(value)) {}

    Result(ErrorCode code, std::string message)
        : code_(code), message_(std::move(message)) {}

    ErrorCode code_;
    std::string message_;
    std::optional<T> value_;
};

}  // namespace tvguardian::core
