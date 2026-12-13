#!/usr/bin/env python3
"""Install exactly the full-package ASR files, including split gzip downloads."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


def matches(path, size, digest):
    if not path.is_file() or path.stat().st_size != size:
        return False
    with path.open('rb') as f:
        sha = hashlib.sha256()
        for chunk in iter(lambda: f.read(1024 * 1024), b''):
            sha.update(chunk)
        return sha.hexdigest() == digest


def install(model, spec, dest):
    target = dest / spec['path']
    if matches(target, spec['bytes'], spec['sha256']):
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    name = spec['downloadPath']
    count = spec.get('downloadParts', 1)
    parts = [name] if count == 1 else [f'{name}.part{i+1:02d}' for i in range(count)]
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        wire = Path(tmp) / 'wire'
        unpacked = Path(tmp) / 'unpacked'
        for source in ('gitee', 'github'):
            try:
                with wire.open('wb') as out:
                    for part in parts:
                        subprocess.run(['curl', '-fsSL', '--retry', '2', '--connect-timeout', '15',
                                        '--max-time', '900', model['sources'][source] + part],
                                       stdout=out, check=True)
                if spec.get('gunzip'):
                    if not matches(wire, spec['downloadBytes'], spec['downloadSha256']):
                        raise ValueError('wire hash mismatch')
                    with gzip.open(wire, 'rb') as data, unpacked.open('wb') as out:
                        shutil.copyfileobj(data, out)
                else:
                    wire.replace(unpacked)
                if not matches(unpacked, spec['bytes'], spec['sha256']):
                    raise ValueError('model hash mismatch')
                unpacked.replace(target)
                print('verified', spec['path'])
                return
            except (subprocess.CalledProcessError, ValueError) as error:
                print(source, name, error, file=sys.stderr)
        raise SystemExit('Failed to install ' + spec['path'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('--baseline', action='store_true', help='Install the isolated legacy benchmark assets')
    args = parser.parse_args()
    root = args.root.resolve()
    root.mkdir(parents=True, exist_ok=True)
    manifest = json.loads((Path(__file__).resolve().parents[1] / 'models/manifest.json').read_text())
    for model in manifest['models']:
        for spec in model['files']:
            if args.baseline:
                if model['role'] in ('asr-streaming', 'asr-final', 'punctuation'):
                    install(model, spec, root)
            elif model.get('bundled'):
                install(model, spec, root)
            elif spec['path'] == 'asr-model/tokens.txt':
                # The standard tokenizer's JVM regression tests still need its vocabulary.
                install(model, spec, root.parent / 'models-test')
