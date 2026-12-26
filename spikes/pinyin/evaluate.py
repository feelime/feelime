"""Batch evaluation. The child receives only unsegmented keys."""
import argparse
import csv
import hashlib
from pathlib import Path
import subprocess
import time


def normalize(keys):
    keys = keys.replace(" ", "").replace("'", "").lower().replace("ü", "v")
    if not (keys.isascii() and keys.isalpha() and len(keys) <= 256):
        raise ValueError(f"invalid benchmark keys: {keys!r}")
    return keys


def samples(path):
    with path.open(encoding="utf8") as f:
        if f.readline().startswith("id\tsplit\t"):
            f.seek(0)
            for r in csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
                yield normalize(r["pinyin"]), {r["sentence"]}
        else:
            f.seek(0)
            for line in f:
                if line.strip() and not line.startswith("#"):
                    keys, gold = line.strip().split("\t")
                    yield normalize(keys), set(gold.split("|"))


def verified(path, digest):
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"unexpected digest: {path}")
    return data


class Reranker:
    def __init__(self, folder):
        import onnxruntime as ort
        weights = verified(folder / "t9_rerank-rs1-dr5.onnx",
                           "7cd96bf53a456873062e729cfd3f914928b93bf06d3e6b896a3031b46a759bb8")
        chars = verified(folder / "t9_rerank-v1.vocab",
                         "19dcc77a208c458ef8a17593e642fb2ab560e6f2bbbef6f3190acbcb7826da43")
        self.tokens = {c: i for i, c in enumerate(chars.decode().splitlines())}
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = opts.inter_op_num_threads = 1
        self.session = ort.InferenceSession(weights, opts, providers=["CPUExecutionProvider"])

    def rank(self, paths):
        import numpy as np
        # CyIME tree attention. The extra first column is a masked KV placeholder.
        nodes, parents, targets, positions, branches = {}, [], [], [], []
        for _, text in paths:
            branch = []
            parent = -1
            for depth, ch in enumerate(text):
                token = self.tokens.get(ch, 3)
                edge = parent, token
                if edge not in nodes:
                    if len(nodes) == 288:
                        return None
                    nodes[edge] = len(nodes)
                    parents.append(parent)
                    positions.append(depth)
                    targets.append(token)
                parent = nodes[edge]
                branch.append(parent)
            branches.append(branch)
        n = len(nodes)
        mask = np.full((n, n+1), -np.inf, dtype=np.float32)
        for i, parent in enumerate(parents):
            if parent >= 0:
                mask[i] = mask[parent]
            mask[i, i+1] = 0
        past = np.zeros((4, 4, 1, 64), dtype=np.float32)
        ids = [targets[p] if p >= 0 else 1 for p in parents]
        out, = self.session.run(["logp"], dict(ids=np.array(ids), pos=np.array(positions),
                                              tgt=np.array(targets), past_k=past, past_v=past,
                                              mask=mask))
        if not np.isfinite(out).all():
            raise ValueError("non-finite neural scores")
        scores = [s + 2.05 * float(out[b].sum()) for (s, _), b in zip(paths, branches)]
        return sorted(range(len(paths)), key=lambda i: -scores[i])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("dataset", type=Path)
    parser.add_argument("dictionary")
    parser.add_argument("--lm")
    parser.add_argument("--neural", type=Path)
    parser.add_argument("--protect-word", action="store_true")
    args = parser.parse_args()
    if args.protect_word and not args.neural:
        parser.error("--protect-word requires --neural")
    batch = list(samples(args.dataset))
    if not batch:
        parser.error("empty dataset")
    cmd = [str(Path(__file__).with_name("pinyin").resolve()), args.dictionary]
    if args.lm:
        cmd.append(args.lm)
    output = subprocess.run(cmd, input="".join(k+"\n" for k, _ in batch),
                            text=True, stdout=subprocess.PIPE, check=True)
    neural = Reranker(args.neural) if args.neural else None
    hits = [0, 0, 0]
    partial = skipped = fixed = broken = 0
    times = []
    for (keys, gold), row in zip(batch, output.stdout.splitlines(), strict=True):
        covered, tail, single, *values = row.split("\t")
        if tail or int(covered) != len(keys):
            partial += 1
            continue
        paths = [(float(s), w) for s, w in (v.split(":", 1) for v in values)]
        if neural and len(paths) > 1 and not (args.protect_word and single == "1"):
            start = time.perf_counter()
            order = neural.rank(paths)
            if order is None:
                skipped += 1
            else:
                times.append((time.perf_counter()-start)*1000)
                was = paths[0][1] in gold
                paths = [paths[i] for i in order]
                now = paths[0][1] in gold
                fixed += now and not was
                broken += was and not now
        for i, k in enumerate((1, 3, 24)):
            hits[i] += any(w in gold for _, w in paths[:k])
    print("total", len(batch), "top1/3/24", hits, "partial", partial,
          "percent", [round(100*v/len(batch), 2) for v in hits])
    if neural:
        times.sort()
        print("reranked", len(times), "over budget", skipped, "fixed", fixed, "broken", broken,
              "p95_ms", times[int(.95*len(times))] if times else None)


if __name__ == "__main__":
    main()
