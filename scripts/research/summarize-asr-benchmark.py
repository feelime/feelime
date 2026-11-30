#!/usr/bin/env python3
"""Aggregate private ASR evidence without including recordings or transcripts.

CER drops punctuation/whitespace and ignores case. English WER preserves word
boundaries, so acronym spacing differences remain errors. Device results use
the second replay for warm RTF and stop latency; fresh-process loads stay separate.
"""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
import statistics


def edit_distance(a, b):
    prev = list(range(len(b) + 1))
    for i, left in enumerate(a, 1):
        row = [i]
        for j, right in enumerate(b, 1):
            row.append(min(row[-1] + 1, prev[j] + 1, prev[j - 1] + (left != right)))
        prev = row
    return prev[-1]


def chars(text):
    return ''.join(c.lower() for c in text if c.isalnum())


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--quality', type=Path, required=True)
    p.add_argument('--device', type=Path)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    groups = defaultdict(list)
    for line in a.quality.read_text().splitlines():
        row = json.loads(line)
        if row['group'].startswith('excluded_'):
            continue
        groups[row['variant'], row['mode'], row['bias'], row['group']].append(row)
    quality = []
    for (variant, mode, bias, group), rows in groups.items():
        errors = sum(edit_distance(chars(r['text']), chars(r['expected'])) for r in rows)
        length = sum(len(chars(r['expected'])) for r in rows)
        summary = dict(variant=variant, mode=mode, bias=bias, group=group, count=len(rows),
                       cer=100 * errors / length, errors=errors, referenceChars=length,
                       exact=sum(chars(r['text']) == chars(r['expected']) for r in rows))
        if group == 'en':
            words = lambda s: re.findall(r"[a-z0-9]+(?:'[a-z]+)?", s.lower())
            summary['wer'] = 100 * sum(edit_distance(words(r['text']), words(r['expected'])) for r in rows) / sum(len(words(r['expected'])) for r in rows)
        quality.append(summary)
    output = dict(quality=quality)
    if a.device:
        data = json.loads(a.device.read_text())
        output['hardware'] = data['hardware']
        groups = defaultdict(list)
        for run in data['runs']:
            assert 'error' not in run
            groups[run['variant'], run['mode']].append(run)
        device = []
        for (variant, mode), runs in groups.items():
            warm = [c for run in runs for c in run['cases'] if c['repeat'] == 1]
            total_compute = sum(c['totalMs'] for c in warm)
            total_audio = sum(c['durationMs'] for c in warm)
            latency = [c.get('tailMs', 0) + c['finalMs'] + c['postMs'] for c in warm]
            device.append(dict(variant=variant, mode=mode, runs=len(runs), warmCases=len(warm),
                               loadMs=statistics.median(r['loadMs'] for r in runs),
                               verifyMs=statistics.median(r['verifyMs'] for r in runs),
                               warmRtf=total_compute / total_audio,
                               stopLatencyMs=statistics.median(latency),
                               stopLatencyMaxMs=max(latency),
                               decodedPssMiB=statistics.median(r['decodedPssKiB'] / 1024 for r in runs),
                               peakRssMiB=max(r['peakRssKiB'] / 1024 for r in runs)))
        output['device'] = device
    a.output.write_text(json.dumps(output, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps(output.get('device', []), indent=2))


if __name__ == '__main__':
    main()
