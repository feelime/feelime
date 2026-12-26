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
echo "e771be5b71d37894ea84675bb043da62f8f388c07c44ccca66a61e024e0a5819  $out/assets/pinyin.fpy" | sha256sum -c -
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++" \
  -std=c++20 -O3 -Wall -Wextra -fPIC -fvisibility=hidden -shared -Wl,-z,max-page-size=16384 \
  -Wl,--no-undefined -Wl,-s android.cpp -o "$out/jniLibs/arm64-v8a/libfeelime_pinyin.so"
