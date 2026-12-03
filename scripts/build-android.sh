#!/usr/bin/env bash
set -euo pipefail

# TV Guardian Android TV 源码一键编译脚本 (Linux / macOS)
# 用法示例：
#   ./scripts/build-android.sh                          # 默认编译 Release APK
#   ./scripts/build-android.sh --type all --aab         # 编译 Debug + Release APK + Release AAB
#   ./scripts/build-android.sh --type debug --skip-tests

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

BUILD_TYPE="release"
BUILD_AAB="false"
SKIP_TESTS="false"
SKIP_CONTENT="false"

usage() {
  cat <<'EOF'
TV Guardian Android TV Build Script

Usage:
  ./scripts/build-android.sh [options]

Options:
  --type <debug|release|all>   Build variant (default: release)
  --aab                        Also generate Android App Bundle (.aab) for release
  --skip-tests                 Skip C++20 native tests and Kotlin unit tests
  --skip-content               Skip rebuilding content.db (still runs verification)
  -h, --help                   Show this help message

Release Signing Environment Variables (optional; falls back to debug signing if TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE=true):
  TVGUARDIAN_KEYSTORE_PATH
  TVGUARDIAN_KEYSTORE_PASSWORD
  TVGUARDIAN_KEY_ALIAS
  TVGUARDIAN_KEY_PASSWORD
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --type)
      BUILD_TYPE="${2:-}"
      shift 2
      ;;
    --aab)
      BUILD_AAB="true"
      shift
      ;;
    --skip-tests)
      SKIP_TESTS="true"
      shift
      ;;
    --skip-content)
      SKIP_CONTENT="true"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "[ERROR] Unknown option: $1" >&2
      usage
      exit 1
      ;;
  esac
done

if [[ "${BUILD_TYPE}" != "debug" && "${BUILD_TYPE}" != "release" && "${BUILD_TYPE}" != "all" ]]; then
  echo "[ERROR] Invalid --type '${BUILD_TYPE}'. Expected debug, release, or all." >&2
  exit 1
fi

log() {
  echo ""
  echo "==> $1"
}

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "[ERROR] Required command '$1' not found on PATH." >&2
    exit 1
  fi
}

log "1. Checking build prerequisites"
require_cmd python3
require_cmd java

GRADLE_BIN=""
if [[ -x "${REPO_ROOT}/gradlew" ]]; then
  GRADLE_BIN="${REPO_ROOT}/gradlew"
elif command -v gradle >/dev/null 2>&1; then
  GRADLE_BIN="$(command -v gradle)"
else
  echo "[ERROR] Neither ./gradlew nor 'gradle' found. Please install Gradle 8.11.1 (see docs/BUILD_GUIDE.md)." >&2
  exit 1
fi

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && ! -f "${REPO_ROOT}/local.properties" ]]; then
  echo "[ERROR] ANDROID_HOME / ANDROID_SDK_ROOT is not set and local.properties is missing." >&2
  echo "        Please export ANDROID_HOME=/path/to/Android/Sdk or create local.properties with sdk.dir=..." >&2
  exit 1
fi

if [[ "${SKIP_CONTENT}" == "false" ]]; then
  log "2. Building & verifying offline SQLite content.db"
  python3 content-pipeline/build_content.py
fi
python3 content-pipeline/verify_content.py

log "3. Verifying Android TV Manifest & Policy rules"
python3 scripts/verify_tv_manifest.py app/src/main/AndroidManifest.xml

if [[ "${SKIP_TESTS}" == "false" ]]; then
  if command -v g++ >/dev/null 2>&1; then
    log "4. Running C++20 Native Core unit tests"
    TMP_BIN="$(mktemp)"
    g++ -std=c++20 -Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror \
      -Iapp/src/main/cpp/include \
      native-tests/test_tvquiz_core.cpp \
      app/src/main/cpp/src/quiz_engine.cpp \
      app/src/main/cpp/src/distractor_ranker.cpp \
      app/src/main/cpp/src/answer_evaluator.cpp \
      app/src/main/cpp/src/content_validator.cpp \
      -o "${TMP_BIN}"
    "${TMP_BIN}"
    rm -f "${TMP_BIN}"
  else
    echo "[WARN] g++ not found; skipping host C++20 native tests (Android NDK will still compile native code)."
  fi

  log "5. Running Kotlin unit tests & Android Lint"
  "${GRADLE_BIN}" testDebugUnitTest lintDebug --stacktrace
fi

if [[ "${BUILD_TYPE}" == "release" || "${BUILD_TYPE}" == "all" ]]; then
  if [[ -z "${TVGUARDIAN_KEYSTORE_PATH:-}" ]]; then
    if [[ "${TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE:-}" != "true" ]]; then
      echo "[WARN] TVGUARDIAN_KEYSTORE_PATH not set. Generating unsigned Release APK (or export TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE=true to sign with debug keystore for local TV install)."
    fi
  fi
fi

GRADLE_TASKS=()
if [[ "${BUILD_TYPE}" == "debug" || "${BUILD_TYPE}" == "all" ]]; then
  GRADLE_TASKS+=("assembleDebug")
fi
if [[ "${BUILD_TYPE}" == "release" || "${BUILD_TYPE}" == "all" ]]; then
  GRADLE_TASKS+=("assembleRelease")
  if [[ "${BUILD_AAB}" == "true" ]]; then
    GRADLE_TASKS+=("bundleRelease")
  fi
fi

log "6. Running Gradle tasks: ${GRADLE_TASKS[*]}"
"${GRADLE_BIN}" "${GRADLE_TASKS[@]}" --stacktrace

DIST_DIR="${REPO_ROOT}/dist"
mkdir -p "${DIST_DIR}"

log "7. Collecting outputs & verifying 16 KB ELF alignment"
if [[ -f "app/build/outputs/apk/debug/app-debug.apk" && ( "${BUILD_TYPE}" == "debug" || "${BUILD_TYPE}" == "all" ) ]]; then
  cp "app/build/outputs/apk/debug/app-debug.apk" "${DIST_DIR}/tvguardian-android-tv-debug.apk"
  bash scripts/verify_16kb_alignment.sh "${DIST_DIR}/tvguardian-android-tv-debug.apk"
fi

if [[ "${BUILD_TYPE}" == "release" || "${BUILD_TYPE}" == "all" ]]; then
  RELEASE_APK=""
  if [[ -f "app/build/outputs/apk/release/app-release.apk" ]]; then
    RELEASE_APK="app/build/outputs/apk/release/app-release.apk"
    cp "${RELEASE_APK}" "${DIST_DIR}/tvguardian-android-tv-release.apk"
    bash scripts/verify_16kb_alignment.sh "${DIST_DIR}/tvguardian-android-tv-release.apk"
  elif [[ -f "app/build/outputs/apk/release/app-release-unsigned.apk" ]]; then
    RELEASE_APK="app/build/outputs/apk/release/app-release-unsigned.apk"
    cp "${RELEASE_APK}" "${DIST_DIR}/tvguardian-android-tv-release-unsigned.apk"
    bash scripts/verify_16kb_alignment.sh "${DIST_DIR}/tvguardian-android-tv-release-unsigned.apk"
  else
    echo "[ERROR] Expected release APK not found under app/build/outputs/apk/release/" >&2
    exit 1
  fi

  if [[ "${BUILD_AAB}" == "true" && -f "app/build/outputs/bundle/release/app-release.aab" ]]; then
    cp "app/build/outputs/bundle/release/app-release.aab" "${DIST_DIR}/tvguardian-android-tv-release.aab"
  fi
fi

if command -v sha256sum >/dev/null 2>&1; then
  (cd "${DIST_DIR}" && sha256sum *.apk *.aab 2>/dev/null > SHA256SUMS.txt || true)
elif command -v shasum >/dev/null 2>&1; then
  (cd "${DIST_DIR}" && shasum -a 256 *.apk *.aab 2>/dev/null > SHA256SUMS.txt || true)
fi

log "Build complete! Output artifacts in ${DIST_DIR}:"
ls -lh "${DIST_DIR}"
if [[ -f "${DIST_DIR}/SHA256SUMS.txt" ]]; then
  echo ""
  cat "${DIST_DIR}/SHA256SUMS.txt"
fi
