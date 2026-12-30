"""Offline neighbor-key recall experiment. Run from repo root with libfeelime.so and pinyin.fpy paths."""
import ctypes as c
import heapq
import random
import sys
from pathlib import Path

ASSETS = Path('app/src/main/assets')
ROWS = ['qwertyuiop', 'asdfghjkl', 'zxcvbnm']
N = 400


class Candidate(c.Structure):
    _fields_ = [('text', c.c_void_p), ('size', c.c_size_t), ('consumed', c.c_size_t),
                ('score', c.c_float), ('single', c.c_int)]


lib = c.CDLL(sys.argv[1])
data = Path(sys.argv[2]).read_bytes()
lib.fe_open.argtypes = [c.c_char_p, c.c_size_t, c.c_char_p, c.c_size_t, c.c_uint]
lib.fe_open.restype = c.c_void_p
lib.fe_query.argtypes = [c.c_void_p, c.c_char_p, c.c_size_t]
lib.fe_get.argtypes = [c.c_void_p, c.c_size_t, c.POINTER(Candidate)]
lib.fe_close.argtypes = [c.c_void_p]
english = {line.split()[0] for line in (ASSETS / 'english-words.txt').read_text().splitlines()
           if not line.startswith('#') and line.strip()}
phrases = []
for line in Path('scripts/data/luna_pinyin.table.txt').read_text().splitlines():
    fields = line.split('\t')
    if len(fields) == 3 and 2 <= len(fields[1].split()) <= 4 and fields[2].isdigit():
        phrases.append((int(fields[2]), fields[0], fields[1].split()))
phrases = heapq.nlargest(5000, phrases)


def neighbor(ch, step):
    for row in ROWS:
        if ch in row:
            i = row.index(ch) + step
            return row[i] if 0 <= i < len(row) else None


def evaluate(mode, table=b''):
    rng = random.Random(160)
    mappings = {}
    for line in table.decode().splitlines():
        key, syllable, kind, *_ = line.split('\t')
        if key and kind == '-' and len(key) == 2:
            mappings.setdefault(syllable, key)
    session = lib.fe_open(data, len(data), table, len(table), 0)
    assert session

    top = {}

    def lookup(code):
        if mode == 'English':
            return [code] if code in english else []
        size = lib.fe_query(session, code.encode(), len(code))
        assert size >= 0
        out = []
        for i in range(min(3, size)):
            item = Candidate()
            assert lib.fe_get(session, i, c.byref(item))
            if not i:
                top[code] = (bool(item.single), item.score)
            out.append((c.string_at(item.text, item.size).decode(), item.consumed))
        return out

    def alternatives(keys, offsets, threshold):
        # At most two single substitutions, closest to a shared boundary first.
        for i in sorted(range(len(keys)), key=lambda i: -abs(offsets[i])):
            if abs(offsets[i]) < threshold:
                break
            other = neighbor(keys[i], 1 if offsets[i] > 0 else -1)
            if other:
                yield keys[:i] + other + keys[i+1:]

    def suggest(keys, offsets, threshold=.35, guard=False):
        if guard and mode == 'English' and keys in english:
            return None
        for variant in list(alternatives(keys, offsets, threshold))[:2]:
            pool = lookup(variant)
            if not pool:
                continue
            if mode == 'English':
                return pool[0]
            if pool[0][1] != len(keys):
                continue
            if guard:
                single, score = top[variant]
                if not single or (keys in top and score <= top[keys][1]):
                    continue
            return pool[0]

    def merge(raw, alt):
        if not alt or alt in raw:
            return raw
        return [*raw[:1], alt, *raw[1:2]]

    if mode == 'English':
        samples = [(w, w) for w in sorted(english) if w.isascii() and w.isalpha() and 4 <= len(w) <= 9]
    else:
        samples = []
        for _, word, units in phrases:
            if table and not all(u in mappings for u in units):
                continue
            code = ''.join(mappings[u] if table else u for u in units)
            if code.isalpha() and code.isascii():
                samples.append((code, (word, len(code))))
    rng.shuffle(samples)
    policies = [(.35, False), (.44, False), (.35, True)]
    hits, extras, losses = ([0] * len(policies) for _ in range(3))
    done = before = 0
    for code, goal in samples:
        clean = lookup(code)
        if goal not in clean:
            continue
        opts = [(i, step) for i, ch in enumerate(code) for step in (-1, 1) if neighbor(ch, step)]
        if not opts:
            continue
        i, step = rng.choice(opts)
        typo = code[:i] + neighbor(code[i], step) + code[i+1:]
        offsets = [min(.499, max(-.499, rng.gauss(0, .18))) for _ in code]
        for j, policy in enumerate(policies):
            proposed = merge(clean, suggest(code, offsets, *policy))
            extras[j] += proposed != clean
            losses[j] += goal not in proposed
        offsets[i] = -step * rng.uniform(.4, .499)
        raw = lookup(typo)
        before += goal in raw
        for j, policy in enumerate(policies):
            hits[j] += goal in merge(raw, suggest(typo, offsets, *policy))
        done += 1
        if done == N:
            break
    assert done == N
    print(mode, done, 'raw', before, 'hits', hits, 'clean extra', extras, 'clean lost', losses)
    if mode == 'Pinyin':
        for code in ['nigao', 'nihao']:
            print(code, lookup(code), top[code])
    if table:
        print('ni + hao:', mappings.get('ni'), mappings.get('hao'), 'gao:', mappings.get('gao'))
    lib.fe_close(session)


evaluate('English')
evaluate('Pinyin')
for scheme in ['ziranma_double_pinyin', 'double_pinyin_flypy', 'double_pinyin_sogou', 'double_pinyin_ziguang']:
    evaluate(scheme, (ASSETS / 'engine-data/rime' / (scheme + '.prism.txt')).read_bytes())
