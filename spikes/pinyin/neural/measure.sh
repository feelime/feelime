#!/usr/bin/env bash
set -euo pipefail
d=$(realpath "$1")
shift
cd "$(dirname "$0")/.."
test "$#" -gt 0 || set -- 48+ 72 72+ 288
ort="$d/onnxruntime-1.27.0.jar"
echo "00546de2041215df2771c7665f318ba4b40f024feefa3903ceb2600983e159c5  $ort" | sha256sum -c -
echo "29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b  $d/nova.tsv" | sha256sum -c -
lib=( "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.12-bin/*/gradle-8.12/lib )
cp="$ort:$lib/kotlin-stdlib-2.0.21.jar"
java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -classpath "$cp" -d "$d/rank.jar" neural/Measure.kt ../../app/src/main/java/com/feelime/ime/engine/PinyinRanker.kt
bash replay.sh "$d"
for dataset in ../../scripts/research/dict-ab/cases.tsv "$d/nova.tsv"; do
    python3 - "$dataset" "$d" <<'PY'
from evaluate import samples
from pathlib import Path
import sys
out = Path(sys.argv[2])
with (out/'rank.keys').open('w') as keys, (out/'rank.refs').open('w') as refs:
    for k, ref in samples(Path(sys.argv[1])):
        print(k, file=keys)
        print('|'.join(sorted(ref)), file=refs)
PY
    if [[ "$dataset" == "$d/nova.tsv" ]]; then
        cp "$d/rank.jni" "$d/rank.paths"
    else
        ./pinyin "$d/lex.tsv" < "$d/rank.keys" > "$d/rank.paths"
    fi
    java -cp "$d/rank.jar:$cp" MeasureKt "$d" "$d/rank.refs" "$d/rank.paths" "$@"
done
