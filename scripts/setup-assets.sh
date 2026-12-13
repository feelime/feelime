#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$PROJECT_DIR/scripts/feelime-env.sh"

# Install targets are machine-local and shared by every worktree/clone on
# this host (see AGENTS.md, "Machine-local build environment"); the repo
# never receives these bytes. Downloads cache under XDG_CACHE_HOME so a
# re-run after a worktree switch never re-downloads.
CONFIG_DIR="${FEELIME_CONFIG_DIR:-$HOME/.config/feelime}"
LIB_DIR="${FEELIME_ANDROID_DIR:-$CONFIG_DIR/android}"
MODELS_ROOT="${FEELIME_MODELS_DIR:-$CONFIG_DIR/models-xasr}"
CACHE_DIR="${XDG_CACHE_HOME:-/tmp}/feelime"

# 必须用 static-link-onnxruntime 变体：普通变体内嵌 libonnxruntime.so
# （1.27.1），与手写识别的 onnxruntime-android（1.27.0）同名 so 不能共存
# ——GNU symbol version 失配（OrtGetApiBase@VERS_1.27.x），dlopen 直接
# 报 cannot locate symbol（真机实测 2026-09-21，issue #28）。static-link
# 变体把 onnxruntime 静态链进 libsherpa-onnx-jni.so，两套推理栈互不相干。
AAR_NAME="sherpa-onnx-static-link-onnxruntime-1.13.6.aar"
AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.6/$AAR_NAME"
AAR_SHA256="01e87037afca2ed49085062aace5c012e60321e8e23e3a72b6d9ac02c843f66c"

mkdir -p "$LIB_DIR" "$CACHE_DIR"

download_and_verify() {
    local url="$1" output="$2" expected="$3"
    if [[ ! -f "$output" ]] || ! echo "$expected  $output" | sha256sum --check --status; then
        echo "Downloading $(basename "$output")..."
        curl -fL --retry 3 --continue-at - --output "$output" "$url"
    fi
    echo "$expected  $output" | sha256sum --check
}

download_and_verify "$AAR_URL" "$CACHE_DIR/$AAR_NAME" "$AAR_SHA256"
install -m 0644 "$CACHE_DIR/$AAR_NAME" "$LIB_DIR/$AAR_NAME"
python3 "$PROJECT_DIR/scripts/research/build-sherpa-context.py" --output "$LIB_DIR"

download_and_verify \
    "https://raw.githubusercontent.com/snakers4/silero-vad/6478567951ae5c9979ad7b234185b5515f4be7a1/src/silero_vad/data/silero_vad.onnx" \
    "$LIB_DIR/silero_vad.onnx" "2623a2953f6ff3d2c1e61740c6cdb7168133479b267dfef114a4a3cc5bdd788f"
python3 "$PROJECT_DIR/scripts/setup-xasr.py" "$MODELS_ROOT"
echo "Feelime X-ASR models are ready: $MODELS_ROOT"

# The :feelime-models PAD module resolves its assets through the in-tree
# path (gitignored); keep it pointing at the shared tree so Play builds see
# the same verified bytes as direct builds.
mkdir -p "$PROJECT_DIR/app/src/modelAssets"
ln -sfn "$MODELS_ROOT" "$PROJECT_DIR/app/src/modelAssets/full"
