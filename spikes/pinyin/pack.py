"""Build an mmap-friendly frequency index from the validated TSV."""
from pathlib import Path
from struct import Struct
import hashlib
import sys


def pack(source, dest):
    entries = bytearray()
    pool = bytearray()
    record = Struct("<QIf")
    prev = None
    with source.open(encoding="utf-8") as f:
        for line in f:
            key, mask, text, score, _ = line.rstrip("\n").split("\t")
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
    pack(Path(sys.argv[1]), Path(sys.argv[2]))
