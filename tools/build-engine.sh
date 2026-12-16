#!/usr/bin/env bash
# Builds the Patricia 5.1 engine as an Android arm64 executable and places it
# in app/src/main/jniLibs/arm64-v8a/libpatricia.so.
#
# Requirements: Android NDK r27c (or newer) with ANDROID_NDK_HOME set.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/27.2.12479018}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CXX="$BIN/aarch64-linux-android26-clang++"
CC="$BIN/aarch64-linux-android26-clang"
STRIP="$BIN/llvm-strip"

if [ ! -x "$CXX" ]; then
  echo "NDK compiler not found: $CXX" >&2
  echo "Set ANDROID_NDK_HOME to an installed NDK (r27c or newer)." >&2
  exit 1
fi

OUT_DIR="$ROOT/app/src/main/jniLibs/arm64-v8a"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT_DIR"

cd "$ROOT/engine"
"$CXX" src/patricia.cpp -O3 -std=c++20 -ffast-math -march=armv8-a -pthread \
  -Wl,-z,max-page-size=16384 -c -o "$TMP/patricia.o"
"$CC" -O3 -march=armv8-a -c src/fathom/src/tbprobe.c -o "$TMP/tbprobe.o"
"$CXX" -static-libstdc++ -pthread -Wl,-z,max-page-size=16384 \
  "$TMP/patricia.o" "$TMP/tbprobe.o" -o "$OUT_DIR/libpatricia.so" -lm
"$STRIP" --strip-unneeded "$OUT_DIR/libpatricia.so"
chmod 755 "$OUT_DIR/libpatricia.so"

echo "Built $OUT_DIR/libpatricia.so"
ls -lh "$OUT_DIR/libpatricia.so"
