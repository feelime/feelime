#!/usr/bin/env bash
# Run with a dedicated output directory and the pinned frost archive.
set -euo pipefail
cd "$(dirname "$0")"
d=$(realpath "$1")
ndk="${ANDROID_HOME:?}/ndk/28.0.13004108"
echo "ee4d2438bef22896dbad1d1027970370c53e3ffee3dd82a03f6615838036efbb  $d/frost.tgz" | sha256sum -c -
tar xzf "$d/frost.tgz" -C "$d" --wildcards '*/cn_dicts/*.dict.yaml'
python3 build.py "$d/rime-frost-96278d8/cn_dicts" > "$d/lex.tsv"
out="$d/android"
mkdir -p "$out/assets" "$out/jniLibs/arm64-v8a"
python3 pack.py "$d/lex.tsv" "$out/assets/pinyin.fpy"
python3 - "$out/assets/pinyin.fpy" <<'PYTHON'
import hashlib, json, pathlib, sys
manifest = json.loads(pathlib.Path("../../third_party/manifest.json").read_text(encoding="utf8"))
index = next(row for row in manifest["outputs"] if row["apkPath"] == "assets/pinyin.fpy")
data = pathlib.Path(sys.argv[1]).read_bytes()
if len(data) != index["bytes"] or hashlib.sha256(data).hexdigest() != index["sha256"]:
    sys.exit("pinyin.fpy does not match third_party/manifest.json")
PYTHON
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++" \
  -std=c++20 -O3 -Wall -Wextra -fPIC -fvisibility=hidden -shared -Wl,-z,max-page-size=16384 \
  -Wl,--no-undefined -Wl,-s -I../include -I../src ../src/feelime.cpp ../android/android.cpp -o "$out/jniLibs/arm64-v8a/libfeelime.so"

# Keep models in a separate opt-in directory. Ordinary debug experiments keep the small pack.
if [[ "${2:-}" == "--neural" ]]; then
    echo "7cd96bf53a456873062e729cfd3f914928b93bf06d3e6b896a3031b46a759bb8  $d/t9_rerank-rs1-dr5.onnx" | sha256sum -c -
    echo "19dcc77a208c458ef8a17593e642fb2ab560e6f2bbbef6f3190acbcb7826da43  $d/t9_rerank-v1.vocab" | sha256sum -c -
    mkdir -p "$d/neural/assets"
    cp "$d/t9_rerank-rs1-dr5.onnx" "$d/neural/assets/pinyin.onnx"
    cp "$d/t9_rerank-v1.vocab" "$d/neural/assets/pinyin.vocab"
    cp "$out/assets/pinyin.fpy" "$d/neural/assets/"
    cp -R "$out/jniLibs" "$d/neural/"
fi
