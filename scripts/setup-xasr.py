#!/usr/bin/env python3
"""Install exactly the full-package ASR files, including split gzip downloads."""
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


def install(model, spec, dest, cache):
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
                        local = cache / model['role'].split('-')[-1] / part if cache else None
                        if local and local.is_file():
                            with local.open('rb') as data:
                                shutil.copyfileobj(data, out)
                        else:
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
    root = Path(sys.argv[1])
    root.mkdir(parents=True, exist_ok=True)
    cache = Path(sys.argv[2]) if len(sys.argv) > 2 else None
    manifest = json.loads((Path(__file__).resolve().parents[1] / 'models/manifest.json').read_text())
    for model in manifest['models']:
        for spec in model['files']:
            if model.get('bundled'):
                install(model, spec, root, cache)
            elif spec['path'] == 'asr-model/tokens.txt':
                # The standard tokenizer's JVM regression tests still need its vocabulary.
                install(model, spec, root.parent / 'models-test', None)
