"""Prepare a matched Android replay or summarize its per-key measurements."""
import argparse
from collections import defaultdict
import hashlib
import math
from pathlib import Path

NOVA = "29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b"
T9 = str.maketrans("abcdefghijklmnopqrstuvwxyz", "22233344455566677778889999")


def prepare(source, destination):
    raw = source.read_bytes()
    if hashlib.sha256(raw).hexdigest() != NOVA:
        raise ValueError("unexpected Nova data")
    by_split = defaultdict(list)
    # TSV contains literal quotation marks; CSV quoting would merge some lines.
    for line in raw.decode().splitlines()[1:]:
        index, split, _, sentence, double, pinyin, _ = line.split("\t")
        by_split[split].append(("nova-" + index, pinyin.replace(" ", ""), sentence, double))
    if sum(map(len, by_split.values())) != 5736 or len(by_split) != 4:
        raise ValueError("incomplete Nova split")
    cases = []
    short = Path(__file__).resolve().parents[2] / "scripts/research/dict-ab/cases.tsv"
    for i, line in enumerate(short.read_text().splitlines()):
        if line and not line.startswith("#"):
            keys, answers = line.split("\t")
            cases.append((f"short-{i + 1}", keys, answers, ""))
    if len(cases) != 172:
        raise ValueError("unexpected short set")
    for group in by_split.values():
        cases.extend(sorted(group, key=lambda row: hashlib.sha256(row[0].encode()).digest())[:64])
    with destination.open("w") as out:
        for index, keys, answers, double in cases:
            for mode, code in [("pinyin", keys), ("t9", keys.translate(T9)), ("double-pinyin", double)]:
                if code:
                    print(mode, index, code, answers, file=out, sep="\t")


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1] / 1e6


def report(cases, results, baseline=None):
    expected = {}
    for row in cases.read_text().splitlines():
        mode, index, keys, answers = row.split("\t")
        if (mode, index) in expected or not keys or not answers:
            raise ValueError(row)
        expected[mode, index] = keys, answers.split("|")
    records = defaultdict(list)
    seen = {}
    starts = set()
    for line in results.read_text().splitlines():
        if line.startswith("start\t"):
            _, layout, name, duration, _ = line.split("\t")
            if (layout, name) in starts or int(duration) <= 0:
                raise ValueError(line)
            starts.add((layout, name))
            print(line)
            continue
        mode, index, rnd, engine, exact, size, top, times = line.split("\t")
        key = mode, index, int(rnd), engine
        keys, answers = expected[mode, index]
        values = list(map(int, times.split(",")))
        if key in seen or len(values) != len(keys) or min(values) <= 0 or int(size) not in range(6):
            raise ValueError(key)
        if exact not in ("true", "false") or len(top.split("|") if top else []) != min(int(size), 3):
            raise ValueError(line)
        seen[key] = exact, int(size), top
        words = top.split("|") if exact == "true" else []
        hit = next((i for i, word in enumerate(words, 1) if word in answers), 0)
        records[mode, index.split("-")[0], engine, int(rnd)].append((hit, values, exact))
    if starts != {(m, e) for m, _ in expected for e in ("feelime", "rime")}:
        raise ValueError("missing or extra starts")
    if seen.keys() != {(m, i, r, e) for m, i in expected for r in range(3) for e in ("feelime", "rime")}:
        raise ValueError("missing or extra trials")
    print("mode set engine round n top1 top3 rawMismatch keys p50_ms p95_ms p99_ms first95_ms rest95_ms last95_ms")
    for key, rows in sorted(records.items()):
        durations = [v for _, times, _ in rows for v in times]
        print(*key, len(rows), sum(hit == 1 for hit, _, _ in rows), sum(hit > 0 for hit, _, _ in rows),
              sum(raw != "true" for _, _, raw in rows), len(durations),
              *(f"{percentile(durations, p):.3f}" for p in (.5, .95, .99)),
              f"{percentile([times[0] for _, times, _ in rows], .95):.3f}",
              f"{percentile([v for _, times, _ in rows for v in times[1:]], .95):.3f}",
              f"{percentile([times[-1] for _, times, _ in rows], .95):.3f}")

    if baseline is not None:
        for engine in ("feelime", "rime"):
            changes = [k for k in seen if k[-1] == engine and seen[k] != baseline[k]]
            print(engine, "changed final trials", len(changes), changes[:10])
    return seen


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cases", type=Path)
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--nova", type=Path)
    action.add_argument("--results", type=Path)
    parser.add_argument("--baseline", type=Path, help="compare final raw match, page size and top three")
    args = parser.parse_args()
    if args.baseline and not args.results:
        parser.error("--baseline requires --results")
    if args.nova:
        prepare(args.nova, args.cases)
    else:
        baseline = report(args.cases, args.baseline) if args.baseline else None
        report(args.cases, args.results, baseline)
