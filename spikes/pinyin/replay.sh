#!/usr/bin/env bash
set -euo pipefail
d=$(realpath "$1")
cd "$(dirname "$0")"
jdk=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
g++ -std=c++20 -shared -fPIC -O2 -Wall -Wextra -I"$jdk/include" -I"$jdk/include/linux" \
  android.cpp -o "$d/libfeelime_pinyin.so"
stdlib=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" -name 'kotlin-stdlib-*.jar' | sort -V | tail -1)
cp="../../app/build/tmp/kotlin-classes/directDebug:$stdlib:$d"
javac -cp "$cp" -d "$d" HostReplay.java
make
awk -F '\t' 'NR>1 {gsub(/ /,"",$6); print $6}' "$d/nova.tsv" > "$d/keys"
./pinyin "$d/lex.tsv" < "$d/keys" | cut -f4 | cut -d: -f2- > "$d/best"
paste "$d/keys" "$d/best" > "$d/reference"
test "$(wc -l < "$d/reference")" = 5736
java -ea -Xcheck:jni -Djava.library.path="$d" -cp "$cp" HostReplay "$d/android/assets/pinyin.fpy" "$d/reference"
