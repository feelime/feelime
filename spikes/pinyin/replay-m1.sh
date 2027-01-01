#!/usr/bin/env bash
# Run from the repo root after compiling the directDebug app. Keep all outputs in the experiment directory.
set -euo pipefail
if [[ $# != 3 && $# != 4 ]]; then
    echo "usage: $0 work-dir onnxruntime.jar model-dir [cases.tsv]" >&2
    exit 2
fi
mkdir -p "$1"
jdk=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
g++ -std=c++20 -shared -fPIC -O2 -I"$jdk/include" -I"$jdk/include/linux" \
    -Ilibfeelime/include -Ilibfeelime/src libfeelime/src/feelime.cpp libfeelime/android/android.cpp -o "$1/libfeelime.so"
stdlib=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" \
    -name 'kotlin-stdlib-*.jar' | sort -V | tail -1)
cp="app/build/tmp/kotlin-classes/directDebug:$stdlib:$2:$1"
javac -cp "$cp" -d "$1" spikes/pinyin/{HostReplay,M1Replay}.java
cases=${4:-spikes/pinyin/m1-cases.tsv}
java -Djava.library.path="$1" -cp "$cp" M1Replay app/build/generated/feelimePinyin/assets/pinyin.fpy "$3" "$cases" |
    tee "$1/results.tsv"
if [[ $# == 3 ]]; then
    diff -u <(cut -f3 "$cases") <(cut -f3 "$1/results.tsv")
fi
