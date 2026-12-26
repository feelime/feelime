#!/usr/bin/env bash
# Run from a dedicated research directory containing nova.tsv.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
assets="$here/../../app/src/main/assets"
probe="$here/../../scripts/research/dict-ab"
echo '29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b  nova.tsv' | sha256sum -c -
scratch=$(mktemp -d "$PWD/rime.XXXXXXXX")
mkdir "$scratch"/{shared,short,long}
cp "$assets"/engine-data/rime/luna_pinyin.{schema.yaml,table.bin,prism.bin,reverse.bin} "$scratch/shared/"
cp "$assets/rime-compile/default.yaml" "$scratch/shared/"
cp -r /usr/share/opencc "$scratch/shared/"
gcc -O2 -include unistd.h "$probe/probe_eval.c" -lrime -o "$scratch/probe"
awk -F '\t' 'NR>1 {gsub(/ /,"",$6); print $6"\t"$4}' nova.tsv > "$scratch/cases.tsv"
"$scratch/probe" "$probe/cases.tsv" "$scratch/shared" "$scratch/short" 2>"$scratch/short.log" | grep '^RESULT'
"$scratch/probe" "$scratch/cases.tsv" "$scratch/shared" "$scratch/long" 2>"$scratch/long.log" | grep '^RESULT'
echo "Logs in $scratch"
