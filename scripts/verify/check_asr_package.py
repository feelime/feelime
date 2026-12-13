#!/usr/bin/env python3
"""Check the shipped bytes independently of Gradle's merged-asset cache."""
import hashlib
import json
from pathlib import Path
import sys
from zipfile import ZipFile


def check(apk, pack):
    if pack not in ('full', 'thin'):
        raise ValueError('Expected full or thin')
    manifest = Path(__file__).resolve().parents[2] / 'models/manifest.json'
    models = json.loads(manifest.read_text())['models']
    roles = {'asr-xasr-streaming', 'asr-xasr-final'}
    if {m['role'] for m in models if m.get('bundled')} != roles:
        raise ValueError('Expected exactly the two native-punctuation X-ASR sets')
    expected = {'assets/silero_vad.onnx': '2623a2953f6ff3d2c1e61740c6cdb7168133479b267dfef114a4a3cc5bdd788f'}
    if pack == 'full':
        for model in models:
            if model['role'] in roles:
                for spec in model['files']:
                    expected['assets/' + spec['path']] = spec['sha256']
    with ZipFile(apk) as archive:
        paths = [name for name in archive.namelist() if name.startswith((
            'assets/xasr-', 'assets/asr-model/', 'assets/final-model/', 'assets/punctuation/',
            'assets/silero_vad.onnx')) and not name.endswith('/')]
        if sorted(paths) != sorted(expected):
            raise ValueError(f'{pack} speech assets differ: {set(paths) ^ expected.keys()}')
        recognition_bytes = 0
        for path, digest in expected.items():
            if path.startswith('assets/xasr-'):
                recognition_bytes += archive.getinfo(path).compress_size
            h = hashlib.sha256()
            with archive.open(path) as src:
                for block in iter(lambda: src.read(1024 * 1024), b''):
                    h.update(block)
            if h.hexdigest() != digest:
                raise ValueError(f'Invalid {path}')
    print(f'{pack}: {len(expected)} speech assets verified')
    return recognition_bytes


if __name__ == '__main__':
    check(*sys.argv[1:])
