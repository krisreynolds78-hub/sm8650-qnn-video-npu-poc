#!/usr/bin/env bash
# Stages Qualcomm QAIRT / QNN SDK headers and Android arm64-v8a Hexagon HTP runtime libraries
# into TagVideoPlayer without committing proprietary Qualcomm binaries into Git.
#
# Usage:
#   ./npu-tools/setup_qnn_sdk.sh /path/to/qairt/2.49.0 v75
#   QNN_SDK_ROOT=/path/to/qairt/2.49.0 ./npu-tools/setup_qnn_sdk.sh "" all

set -euo pipefail

SDK_ROOT="${1:-${QNN_SDK_ROOT:-}}"
HTP_ARCH="${2:-v75}"

if [[ -z "$SDK_ROOT" || ! -f "$SDK_ROOT/include/QNN/QnnInterface.h" ]]; then
  echo "ERROR: Invalid QNN/QAIRT SDK root: '$SDK_ROOT'." >&2
  echo "Usage: $0 <QNN_SDK_ROOT> [v73|v75|v79|v81|all]" >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
INC_DST="$REPO_ROOT/feature/player/src/main/cpp/include/QNN"
JNI_DST="$REPO_ROOT/feature/player/src/main/jniLibs/arm64-v8a"
ANDROID_LIB="$SDK_ROOT/lib/aarch64-android"

mkdir -p "$INC_DST" "$JNI_DST"

echo "[1/2] Copying QNN C headers -> $INC_DST"
cp -R "$SDK_ROOT/include/QNN/." "$INC_DST/"

echo "[2/2] Copying Android arm64-v8a QNN HTP runtime libraries -> $JNI_DST"
for lib in libQnnHtp.so libQnnSystem.so libQnnHtpPrepare.so; do
  if [[ -f "$ANDROID_LIB/$lib" ]]; then
    cp -f "$ANDROID_LIB/$lib" "$JNI_DST/"
    echo "  + $lib"
  fi
done

if [[ "$HTP_ARCH" == "all" ]]; then
  ARCHS=(v73 v75 v79 v81)
else
  ARCHS=("$HTP_ARCH")
fi

for arch in "${ARCHS[@]}"; do
  VER_UPPER="$(echo "$arch" | tr '[:lower:]' '[:upper:]')"
  for lib in "libQnnHtp${VER_UPPER}.so" "libQnnHtp${VER_UPPER}Stub.so" "libQnnHtp${VER_UPPER}CalculatorStub.so"; do
    if [[ -f "$ANDROID_LIB/$lib" ]]; then
      cp -f "$ANDROID_LIB/$lib" "$JNI_DST/"
      echo "  + $lib"
    fi
  done
  SKEL="$SDK_ROOT/lib/hexagon-$arch/unsigned/libQnnHtp${VER_UPPER}Skel.so"
  if [[ -f "$SKEL" ]]; then
    cp -f "$SKEL" "$JNI_DST/"
    echo "  + libQnnHtp${VER_UPPER}Skel.so (hexagon-$arch)"
  else
    echo "WARN: Skeleton library not found at $SKEL" >&2
  fi
done

echo ""
echo "Done! QNN SDK headers and runtime libs staged cleanly (git-ignored)."
echo "Next step: python3 npu-tools/build_npu_models.py --soc sm8650"
