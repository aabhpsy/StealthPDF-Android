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
# Needs bash 4 and GNU tools (Linux), and from the Android SDK: NDK 27.2.12479018 and
# CMake 3.22.1 (sdkmanager "ndk;27.2.12479018" "cmake;3.22.1").
set -euo pipefail

T4A_REPO="https://github.com/adaptech-cz/Tesseract4Android.git"
T4A_COMMIT="15c534717b1cb58261b58d4e4c1200c7f81f668c"   # Tesseract 5.5.1, Leptonica 1.85.0
TESSDATA_COMMIT="87416418657359cb625c412a48b6e1d6d41c29bd" # tesseract-ocr/tessdata_fast
declare -A TESSDATA_SHA256=(
  [eng]="7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"
  [nep]="280ba9450b4f21afbf5985e0de87857b75a972577c50ef0603c141ddde4f1cb8"
)
ABIS=(arm64-v8a armeabi-v7a)
# Newer NDKs dropped the cpu-features module that Tesseract4Android's build uses.
NDK_VERSION="27.2.12479018"
# CMake 4 dropped the AndroidNdkModules helper the engine's build also uses, so use the
# Android SDK's own CMake, as Android Studio would.
CMAKE_VERSION="3.22.1"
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
  # The upstream repository uses SHA-1 ids, whatever this machine's default is.
  git -C "$SRC" init -q --object-format=sha1
  git -C "$SRC" fetch -q --depth 1 "$T4A_REPO" "$T4A_COMMIT"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
fi
GOT="$(git -C "$SRC" rev-parse HEAD)"
[ "$GOT" = "$T4A_COMMIT" ] || { echo "Got Tesseract4Android $GOT, expected $T4A_COMMIT" >&2; exit 1; }

# --- NDK ---
NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] || [ "$(basename "$NDK")" != "$NDK_VERSION" ]; then
  NDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/nonexistent}}/ndk/$NDK_VERSION"
fi
[ -f "$NDK/build/cmake/android.toolchain.cmake" ] || {
  echo "Android NDK $NDK_VERSION not found. Install it with: sdkmanager \"ndk;$NDK_VERSION\"" >&2; exit 1; }
echo "Using NDK $NDK"
CMAKE="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/nonexistent}}/cmake/$CMAKE_VERSION/bin/cmake"
[ -x "$CMAKE" ] || { echo "CMake $CMAKE_VERSION from the Android SDK not found. Install it with: sdkmanager \"cmake;$CMAKE_VERSION\"" >&2; exit 1; }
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
  "$CMAKE" -S "$SRC/tesseract4android/src/main/cpp" -B "$B" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$MIN_API" \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=Release >/dev/null
  "$CMAKE" --build "$B" -j "$(nproc)" --target jpeg pngx leptonica tesseract
  mkdir -p "$OUT/jniLibs/$ABI"
  for L in jpeg pngx leptonica tesseract; do
    F="$(find "$B" -name "lib$L.so" | head -1)"
    [ -n "$F" ] || { echo "lib$L.so missing for $ABI" >&2; exit 1; }
    "$STRIP" --strip-unneeded -o "$OUT/jniLibs/$ABI/lib$L.so" "$F"
  done
done

# --- Built-in language data ---
for CODE in "${!TESSDATA_SHA256[@]}"; do
  F="$OUT/assets/tessdata/$CODE.traineddata"
  curl -fsSL --retry 3 -o "$F" "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$TESSDATA_COMMIT/$CODE.traineddata"
  echo "${TESSDATA_SHA256[$CODE]}  $F" | sha256sum -c --quiet - || { echo "$CODE.traineddata hash mismatch" >&2; exit 1; }
done

echo "$WANT_STAMP" > "$STAMP"
du -sh "$OUT"/jniLibs/* "$OUT"/assets/tessdata/*
