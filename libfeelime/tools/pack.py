"""Build an mmap-friendly frequency index from the validated TSV."""
from pathlib import Path
from struct import Struct
import hashlib
import sys


def from_tsv(source):
    with source.open(encoding="utf-8") as f:
        for line in f:
            yield line.rstrip("\n").split("\t")


def pack(rows, dest):
    entries = bytearray()
    pool = bytearray()
    record = Struct("<QIf")
    prev = None
    for key, mask, text, score, _ in rows:
        if not key.isascii() or not key.isalpha() or not 1 <= len(key) <= 63:
            raise ValueError("invalid key")
        item = key, int(mask), -float(score)
        if prev and prev > item:
            raise ValueError("invalid order")
        prev = item
        entries.extend(record.pack(int(mask), len(pool), float(score)))
        pool.extend((key + "\0" + text + "\0").encode())
    data = Struct("<4sI").pack(b"FPY1", len(entries)//record.size) + entries + pool
    dest.write_bytes(data)
    print(len(data), hashlib.sha256(data).hexdigest())


if __name__ == "__main__":
    source, dest = map(Path, sys.argv[1:])
    if source.suffix == ".tsv":
        pack(from_tsv(source), dest)
    else:
        from build import EXTRA, compile_rows
        pack(compile_rows([source, EXTRA], desktop=False), dest)
