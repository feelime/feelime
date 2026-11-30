#!/usr/bin/env python3
"""Package upstream native-punctuation X-ASR models, without copying other files.

Requires sentencepiece. Output contains release assets and manifest entries;
the encoder uses reproducible gzip and two parts below Gitee's 100 MB limit.
"""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil


def digest(path):
    return hashlib.file_digest(path.open('rb'), 'sha256').hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--streaming', type=Path, required=True)
    p.add_argument('--final', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    entries = []
    for kind, source, date, names in [
        ('streaming', a.streaming, '2026-06-05', ['encoder.int8.onnx', 'decoder.onnx', 'joiner.int8.onnx']),
        ('final', a.final, '2026-06-03', ['encoder-epoch-99-avg-1.int8.onnx', 'decoder-epoch-99-avg-1.onnx', 'joiner-epoch-99-avg-1.int8.onnx']),
    ]:
        tag = f'asr-xasr-punct-{kind}'
        target = a.output / tag
        target.mkdir(parents=True, exist_ok=True)
        files = []
        for name in names + ['tokens.txt', 'bpe.model']:
            original = source / name
            spec = dict(path=f'xasr-punct-{kind}/{name}', downloadPath=name,
                        sha256=digest(original), bytes=original.stat().st_size)
            if name.startswith('encoder'):
                packed = target / (name + '.gz')
                with original.open('rb') as inp, packed.open('wb') as out:
                    with gzip.GzipFile(filename='', mode='wb', fileobj=out, compresslevel=9, mtime=0) as gz:
                        shutil.copyfileobj(inp, gz)
                size = packed.stat().st_size
                spec.update(downloadPath=packed.name, gunzip=True, downloadSha256=digest(packed), downloadBytes=size, downloadParts=2)
                with packed.open('rb') as inp:
                    for part in range(2):
                        data = inp.read((size + 1) // 2)
                        assert len(data) < 100_000_000
                        (target / (packed.name + f'.part{part + 1:02d}')).write_bytes(data)
                packed.unlink()
            else:
                shutil.copyfile(original, target / name)
            files.append(spec)
        entries.append(dict(id=f'x-asr-punct-{"offline" if kind == "final" else kind}-zh-en',
                            role=f'asr-xasr-{kind}', version=date + '-punct', importable=False,
                            files=files, sources={
                                'gitee': f'https://gitee.com/feelime/distribution/releases/download/{tag}/',
                                'github': f'https://github.com/feelime/distribution/releases/download/{tag}/',
                                'ghproxy': f'https://gh-proxy.com/https://github.com/feelime/distribution/releases/download/{tag}/',
                            }, title=f'X-ASR {"流式" if kind == "streaming" else "整句"}识别（中英，自带标点）'))
    import sentencepiece as spm
    sp = spm.SentencePieceProcessor(model_file=str(a.streaming / 'bpe.model'))
    assert (a.streaming / 'bpe.model').read_bytes() == (a.final / 'bpe.model').read_bytes()
    (a.output / 'xasr-punct-bpe.vocab').write_text(''.join(
        f'{sp.id_to_piece(i)}\t{sp.get_score(i):.9g}\n' for i in range(sp.get_piece_size())))
    (a.output / 'manifest-entries.json').write_text(json.dumps(entries, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({e['role']: sum(f['bytes'] for f in e['files']) for e in entries}))


if __name__ == '__main__':
    main()
