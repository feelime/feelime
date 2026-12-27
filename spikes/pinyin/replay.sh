#!/usr/bin/env bash
set -euo pipefail
d=$(realpath "$1")
cd "$(dirname "$0")"
jdk=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
g++ -std=c++20 -shared -fPIC -O2 -Wall -Wextra -I"$jdk/include" -I"$jdk/include/linux" \
  -I../../libfeelime/include -I../../libfeelime/src ../../libfeelime/src/feelime.cpp ../../libfeelime/android/android.cpp -o "$d/libfeelime.so"
stdlib=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" -name 'kotlin-stdlib-*.jar' | sort -V | tail -1)
json=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json" -name 'json-*.jar' | sort -V | tail -1)
cp="../../app/build/tmp/kotlin-classes/directDebug:$stdlib:$json:$d"
javac -cp "$cp" -d "$d" HostReplay.java ShapeSweep.java
java -ea -Xmx128m -cp "$cp" ShapeSweep
make
echo "29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b  $d/nova.tsv" | sha256sum -c -
awk -F '\t' 'NR>1 {gsub(/ /,"",$6); print $6}' "$d/nova.tsv" > "$d/keys"
./pinyin "$d/lex.tsv" < "$d/keys" | cut -f4 | cut -d: -f2- > "$d/best"
paste "$d/keys" "$d/best" > "$d/reference"
test "$(wc -l < "$d/reference")" = 5736
java -ea -Xcheck:jni -Djava.library.path="$d" -cp "$cp" HostReplay "$d/android/assets/pinyin.fpy" "$d/reference" "$d/rank.jni"
