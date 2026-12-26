"""Offline oracle for frequency-only search. Never used by the decoder."""
from collections import Counter, defaultdict
from pathlib import Path
import subprocess
import sys
from evaluate import samples


def reachable(keys, target, lex, limit):
    offsets = [set() for _ in range(len(target)+1)]
    offsets[0].add(0)
    for i, char in enumerate(target):
        if not offsets[i]:
            continue
        for word, code, rank in lex.get(char, ()):
            if rank <= limit and target.startswith(word, i):
                for j in offsets[i]:
                    if keys.startswith(code, j):
                        offsets[i+len(word)].add(j+len(code))
    return len(keys) in offsets[-1]


def main(dataset, dictionary):
    batch = list(samples(Path(dataset)))
    result = subprocess.run([Path(__file__).with_name("pinyin").resolve(), dictionary],
                            input="".join(k+"\n" for k, _ in batch), text=True,
                            stdout=subprocess.PIPE, check=True)
    misses = []
    for item, row in zip(batch, result.stdout.splitlines(), strict=True):
        _, pending, _, *values = row.split("\t")
        if pending or not item[1].intersection(v.split(":", 1)[1] for v in values):
            misses.append(item)
    # Keep only substrings of missed targets, but count ranks over the entire group.
    needed = {w[i:j] for _, refs in misses for w in refs
              for i in range(len(w)) for j in range(i+1, len(w)+1)}
    lex = defaultdict(list)
    group = None
    with open(dictionary, encoding="utf8") as f:
        for line in f:
            key, mask, word, _, _ = line.split("\t")
            if group != (key, mask):
                group = key, mask
                rank = 0
            rank += 1
            if word in needed:
                lex[word[0]].append((word, key[::-1], rank))
    counts = Counter()
    for keys, refs in misses:
        if any(reachable(keys, w, lex, 32) for w in refs):
            counts["search_or_final_cut"] += 1
        elif any(reachable(keys, w, lex, float("inf")) for w in refs):
            counts["homophone_cut"] += 1
        else:
            counts["no_exact_path"] += 1
    print("top24 misses", len(misses), counts)


if __name__ == "__main__":
    main(*sys.argv[1:])
