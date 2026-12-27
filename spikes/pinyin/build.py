"""Compile the pinned frost subset to reverse-key sorted rows."""
from collections import Counter
from pathlib import Path
from decimal import Decimal, localcontext
from functools import lru_cache
import re
import sys


# Rime dumps these five counts with only six significant digits. Restore
# the original frost 96278d8 weights only for the exact rounded rows.
EXACT = {
    "的\tde\t1.53785e+07": "15378475",
    "和\the\t2.11174e+06": "2111735",
    "了\tle\t1.75834e+06": "1758342",
    "是\tshi\t1.79985e+06": "1799848",
    "在\tzai\t1.43632e+06": "1436325",
}
EXTRA = Path(__file__).resolve().parents[2] / "scripts/research/rime-dicts/feelime-extra.dict.yaml"


@lru_cache(maxsize=65536)
def log_ratio(n, d):
    # Decimal.ln is correctly rounded independent of the host libm.
    with localcontext() as ctx:
        ctx.prec = 40
        return float(round((Decimal(n) / d).ln(), 6))


def compile_rows(paths, *, desktop=True):
    counts = Counter()
    words = {}
    for path in paths:
        data = path.read_text(encoding="utf8")
        if path.suffix == ".yaml":
            data = data.split("\n...\n", 1)[1]
        for row in data.splitlines():
            if not row or row.startswith("#"):
                continue
            fields = row.split("\t")
            if row in EXACT:
                fields[2] = EXACT[row]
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
    if desktop:
        for (_, _, word), freq in words.items():
            by_word[word] += freq + 1
    for (key, mask, word), freq in sorted(words.items(), key=lambda t: (
            t[0][0], t[0][1], -t[1], t[0][2])):
        score = log_ratio(freq+1, total)
        reading = log_ratio(freq+1, by_word[word]) if desktop else None
        yield key, mask, word, score, reading
    print(counts, file=sys.stderr)


if __name__ == "__main__":
    root = Path(sys.argv[1])
    paths = [root / (name + ".dict.yaml")
             for name in ("8105", "41448", "base", "ext", "others", "corrections")]
    for entry in compile_rows(paths + [EXTRA]):
        print(*entry, sep="\t")
