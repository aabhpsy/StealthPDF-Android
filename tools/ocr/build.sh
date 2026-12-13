#!/usr/bin/env bash
# Builds the offline OCR engine (Tesseract 5 with Leptonica, libjpeg and libpng, from the
# Tesseract4Android project) for phones, and fetches the built-in English and Nepali
# language data. Everything is pinned to an exact commit and checked by hash.
#
# Output goes to third_party/ (not committed):
#   third_party/tesseract4android/   the pinned source
#   third_party/out/java/            the engine's Java side (one line patched, see below)
#   third_party/out/jniLibs/<abi>/   the engine's native libraries
#   third_party/out/assets/tessdata/ eng.traineddata and nep.traineddata
#
# Needs the Android NDK (ANDROID_NDK_HOME, or the newest NDK under ANDROID_HOME/ndk) and cmake.
set -euo pipefail

T4A_REPO="https://github.com/adaptech-cz/Tesseract4Android.git"
T4A_COMMIT="15c534717b1cb58261b58d4e4c1200c7f81f668c"   # Tesseract 5.5.1, Leptonica 1.85.0
TESSDATA_COMMIT="87416418657359cb625c412a48b6e1d6d41c29bd" # tesseract-ocr/tessdata_fast
declare -A TESSDATA_SHA256=(
  [eng]="7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
  [nep]="280ba9450b4f21afbf5985e0de87857b75a972577c50ef0603c141ddde4f1cb8"
)
ABIS=(arm64-v8a armeabi-v7a)
MIN_API=24

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TP="$ROOT/third_party"
SRC="$TP/tesseract4android"
OUT="$TP/out"
STAMP="$OUT/.stamp"
WANT_STAMP="$(sha256sum "$0" | cut -c1-64)"

if [ -f "$STAMP" ] && [ "$(cat "$STAMP")" = "$WANT_STAMP" ]; then
  echo "OCR engine already built for this script version."
  exit 0
fi

# --- Source, pinned to one commit ---
if [ ! -d "$SRC/.git" ] || [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" != "$T4A_COMMIT" ]; then
  rm -rf "$SRC"
  mkdir -p "$SRC"
  git -C "$SRC" init -q
  git -C "$SRC" fetch -q --depth 1 "$T4A_REPO" "$T4A_COMMIT"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
fi
GOT="$(git -C "$SRC" rev-parse HEAD)"
[ "$GOT" = "$T4A_COMMIT" ] || { echo "Got Tesseract4Android $GOT, expected $T4A_COMMIT" >&2; exit 1; }

# --- NDK ---
NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] || [ ! -f "$NDK/build/cmake/android.toolchain.cmake" ]; then
  NDK="$( (ls -d "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/nonexistent}}"/ndk/*/ 2>/dev/null || true) | sort -V | tail -1)"
  NDK="${NDK%/}"
fi
[ -f "$NDK/build/cmake/android.toolchain.cmake" ] || { echo "Android NDK not found. Set ANDROID_NDK_HOME." >&2; exit 1; }
echo "Using NDK $NDK"
STRIP="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip 2>/dev/null | head -1 || true)"
[ -x "$STRIP" ] || { echo "llvm-strip not found in the NDK." >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/jniLibs" "$OUT/assets/tessdata"

# --- Java side of the engine ---
# The upstream code reads its build flavour from a generated BuildConfig. We only ship the
# standard flavour, so that becomes a plain string and the library needs no BuildConfig.
mkdir -p "$OUT/java"
cp -R "$SRC/tesseract4android/src/main/java/." "$OUT/java/"
TBA="$OUT/java/com/googlecode/tesseract/android/TessBaseAPI.java"
sed -i -e '/^import cz\.adaptech\.tesseract4android\.BuildConfig;/d' \
       -e 's/return BuildConfig\.FLAVOR;/return "standard";/' "$TBA"
if grep -q "BuildConfig" "$TBA"; then echo "Could not patch TessBaseAPI.java" >&2; exit 1; fi

# --- Native libraries ---
for ABI in "${ABIS[@]}"; do
  B="$TP/build/$ABI"
  cmake -S "$SRC/tesseract4android/src/main/cpp" -B "$B" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$MIN_API" \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release >/dev/null
  cmake --build "$B" -j "$(nproc)" --target jpeg pngx leptonica tesseract
  mkdir -p "$OUT/jniLibs/$ABI"
  for L in jpeg pngx leptonica tesseract; do
    F="$(find "$B" -name "lib$L.so" | head -1)"
    [ -n "$F" ] || { echo "lib$L.so missing for $ABI" >&2; exit 1; }
    "$STRIP" --strip-unneeded -o "$OUT/jniLibs/$ABI/lib$L.so" "$F"
  done
done

# --- Built-in language data ---
for LANG in "${!TESSDATA_SHA256[@]}"; do
  F="$OUT/assets/tessdata/$LANG.traineddata"
  curl -fsSL --retry 3 -o "$F" "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$TESSDATA_COMMIT/$LANG.traineddata"
  echo "${TESSDATA_SHA256[$LANG]}  $F" | sha256sum -c --quiet - || { echo "$LANG.traineddata hash mismatch" >&2; exit 1; }
done

echo "$WANT_STAMP" > "$STAMP"
du -sh "$OUT"/jniLibs/* "$OUT"/assets/tessdata/*
