#!/usr/bin/env python3
"""Old/new X-ASR quality, speed and memory on the same Android device.

Caller holds the device flock. Models must already be verified/installed;
never resets the IME or changes preferences. Every run uses a fresh private
process; each WAV repeats twice to distinguish first decode from warm decode.
Private cases JSON: [{id, wav, expected, group}]. Keep outputs outside git.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import time


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--cases', type=Path, required=True)
    p.add_argument('--hotwords', type=Path, required=True)
    p.add_argument('--old-protocol', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--rounds', type=int, default=2)
    a = p.parse_args()
    serial, pkg = os.environ['FEELIME_ADB_SERIAL'], os.environ['FEELIME_PKG']
    assert re.fullmatch(r'[a-zA-Z0-9_.]+', pkg)

    def adb(*args):
        return subprocess.run(['adb', '-s', serial, *args], check=True, capture_output=True,
                              text=True, timeout=120).stdout.strip()

    def shell(*args):
        return adb('shell', shlex.join(args))

    def copy(local, relative):
        temporary = f'/data/local/tmp/feelime-asr-perf-{os.getpid()}'
        adb('push', str(local), temporary)
        shell('run-as', pkg, 'sh', '-c', f'cat {temporary} > {shlex.quote(relative)}')
        assert shell('run-as', pkg, 'sha256sum', relative).split()[0] == hashlib.sha256(local.read_bytes()).hexdigest()
        shell('rm', '-f', temporary)

    cases = json.loads(a.cases.read_text())
    metadata = dict(device=serial, package=pkg, cases=cases, runs=[])
    metadata['hardware'] = {k: shell('getprop', k) for k in ['ro.product.model', 'ro.hardware', 'ro.build.version.release']}
    shell('run-as', pkg, 'mkdir', '-p', 'files/asr-performance')
    a.output.parent.mkdir(parents=True, exist_ok=True)
    config_path = a.output.with_suffix('.input.json')
    try:
        for i, case in enumerate(cases):
            case['deviceWav'] = f'files/asr-performance/{i:03d}.wav'
            copy(Path(case['wav']), case['deviceWav'])
        # Activity paths are relative to filesDir, not the run-as cwd.
        config = dict(cases=[dict(id=c['id'], wav=c['deviceWav'].removeprefix('files/')) for c in cases],
                      hotwords=a.hotwords.read_text(), oldHotwords=a.old_protocol.read_text().strip(), repeats=2)
        config_path.write_text(json.dumps(config, ensure_ascii=False))
        copy(config_path, 'files/asr-benchmark.json')
        modes = ['streaming_only', 'final_only', 'two_pass']
        for round in range(a.rounds):
            # Reverse both orders in alternating rounds to reduce heat/order bias.
            order = [(mode, old) for mode in modes for old in [True, False]]
            if round % 2:
                order.reverse()
            for mode, old in order:
                shell('run-as', pkg, 'rm', '-f', 'files/asr-load-result.json')
                thermal = shell('dumpsys', 'battery')
                shell('am', 'start', '-W', '-n', f'{pkg}/com.feelime.ime.AsrLoadBenchmarkActivity',
                      '--es', 'mode', mode, '--ez', 'baseline', str(old).lower(), '--ei', 'workers', '2')
                deadline = time.monotonic() + 300
                while True:
                    try:
                        row = json.loads(shell('run-as', pkg, 'cat', 'files/asr-load-result.json'))
                        break
                    except (subprocess.CalledProcessError, json.JSONDecodeError):
                        if time.monotonic() >= deadline:
                            raise RuntimeError('Private benchmark process timed out; inspect logcat')
                        time.sleep(1)
                row.update(round=round, batteryBefore=thermal)
                metadata['runs'].append(row)
                a.output.write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + '\n')
                print(json.dumps({k: row.get(k) for k in ['round', 'variant', 'mode', 'loadMs', 'decodedPssKiB', 'peakRssKiB', 'error']}, ensure_ascii=False), flush=True)
                assert 'error' not in row, row.get('error')
                assert row['native'] == '1.13.6-feelime-context1'
                assert len({r['pid'] for r in metadata['runs']}) == len(metadata['runs']), 'process reused'
    finally:
        shell('rm', '-f', f'/data/local/tmp/feelime-asr-perf-{os.getpid()}')
        shell('run-as', pkg, 'rm', '-rf', 'files/asr-performance')
        shell('run-as', pkg, 'rm', '-f', 'files/asr-benchmark.json', 'files/asr-load-result.json', 'files/asr-hotwords/xasr-baseline-bpe.vocab')
        config_path.unlink(missing_ok=True)
    print(f'PASS {len(metadata["runs"])} fresh-process runs', flush=True)


if __name__ == '__main__':
    main()
