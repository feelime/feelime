#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
bin="${ANDROID_HOME:?}/ndk/28.0.13004108/toolchains/llvm/prebuilt/linux-x86_64/bin"
libs=app/src/main/jniLibs/arm64-v8a
out=${1:?usage: build-hunspell-jni.sh output.so}
"$bin/aarch64-linux-android26-clang" -O2 -fPIC -shared -fvisibility=hidden -Wall -Werror \
    -Wl,--no-undefined,-s,-z,max-page-size=16384,-soname,libfeelime_hunspell_jni.so \
    spikes/native-engine-smoke/native-src/hunspell/hunspell_jni.c -L"$libs" -lfeelime_hunspell -o "$out"
deps=$("$bin/llvm-readelf" -d "$out" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')
grep -Fxq libfeelime_hunspell.so <<<"$deps"
if grep -Ev '^(libfeelime_hunspell|libc|libm|libdl)\.so$' <<<"$deps"; then
    echo 'Unexpected dependency in Hunspell JNI' >&2
    exit 1
fi
