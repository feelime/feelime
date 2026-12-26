"""Compile the pinned frost subset to reverse-key sorted rows."""
from collections import Counter
from pathlib import Path
import math
import re
import sys


def compile_rows(paths):
    counts = Counter()
    words = {}
    for path in paths:
        data = path.read_text(encoding="utf8").split("\n...\n", 1)[1]
        for row in data.splitlines():
            if not row or row.startswith("#"):
                continue
            fields = row.split("\t")
            if len(fields) < 3 or not fields[2].isascii() or not fields[2].isdigit():
                counts["invalid_weight"] += 1
                continue
            word, code, freq = fields[:3]
            code = code.lower().replace("ü", "v")
            if not word or any(ch.isspace() or ord(ch) < 32 or 127 <= ord(ch) <= 159 for ch in word):
                counts["invalid_word"] += 1
                continue
            if not re.fullmatch("[a-z]+( [a-z]+)*", code):
                counts["invalid_code"] += 1
                continue
            key = code.replace(" ", "")
            if len(key) > 63:
                counts["too_long"] += 1
                continue
            mask = offset = 0
            for part in code.split():
                mask |= 1 << offset
                offset += len(part)
            entry = (key[::-1], mask, word)
            counts["duplicate" if entry in words else "accepted"] += 1
            words[entry] = max(int(freq), words.get(entry, 0))
    if not words:
        raise ValueError("empty dictionary")
    total = sum(words.values()) + len(words)
    by_word = Counter()
    for (_, _, word), freq in words.items():
        by_word[word] += freq + 1
    for (key, mask, word), freq in sorted(words.items(), key=lambda t: (
            t[0][0], t[0][1], -t[1], t[0][2])):
        print(key, mask, word, round(math.log((freq+1)/total), 6),
              round(math.log((freq+1)/by_word[word]), 6), sep="\t")
    print(counts, file=sys.stderr)


if __name__ == "__main__":
    root = Path(sys.argv[1])
    paths = [root / (name + ".dict.yaml")
             for name in ("8105", "41448", "base", "ext", "others", "corrections")]
    compile_rows(paths + [Path(__file__).resolve().parents[2] /
                          "scripts/research/rime-dicts/feelime-extra.dict.yaml"])
