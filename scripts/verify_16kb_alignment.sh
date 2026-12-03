#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:-app/build/outputs/apk/debug/app-debug.apk}"

if [[ ! -f "$APK_PATH" ]]; then
  echo "[FAIL] APK not found at: $APK_PATH" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

unzip -q "$APK_PATH" "lib/*" -d "$TMP_DIR" || {
  echo "[FAIL] No native libraries found under lib/ in $APK_PATH" >&2
  exit 1
}

if [[ ! -f "$TMP_DIR/lib/arm64-v8a/libtvquiz_core.so" ]]; then
  echo "[FAIL] Missing required 64-bit TV ABI: lib/arm64-v8a/libtvquiz_core.so" >&2
  exit 1
fi

READELF_BIN="$(command -v llvm-readelf || command -v readelf || true)"
if [[ -z "$READELF_BIN" ]]; then
  echo "[FAIL] Neither llvm-readelf nor readelf found on PATH" >&2
  exit 1
fi

FAILED=0
while IFS= read -r -d '' SO_FILE; do
  echo "Checking 16 KB ELF LOAD alignment for: ${SO_FILE#$TMP_DIR/}"
  ALIGN_HEX="$("$READELF_BIN" -lW "$SO_FILE" | awk '$1 == "LOAD" {print $NF}')"
  if [[ -z "$ALIGN_HEX" ]]; then
    echo "[FAIL] No LOAD segments found in $SO_FILE" >&2
    FAILED=1
    continue
  fi
  for VAL in $ALIGN_HEX; do
    DEC=$((VAL))
    if (( DEC < 16384 )); then
      echo "[FAIL] $SO_FILE has LOAD segment alignment $VAL ($DEC bytes) < 16384 (16 KB)" >&2
      FAILED=1
    fi
  done
done < <(find "$TMP_DIR/lib" -name "*.so" -print0)

if (( FAILED != 0 )); then
  exit 1
fi

echo "[PASS] All native .so libraries satisfy 16 KB ELF page-size alignment and include arm64-v8a."
