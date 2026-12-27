#!/usr/bin/env python3
"""Lean core-modes E2E smoke gate (runs in ~40s in a single AVD session).

Covers the cross-layer Android/WebView/Rime integrations not already exercised
by device_verify.py:
  1. Full-Pinyin OpenCC t2s (buliaojie -> 不了解), syllable split (xi'an -> 西安),
     and candidate-pool expansion layer opening/scrolling.
  2. Double-Pinyin zero-initial (aa -> 啊/阿) and t2s deduplication (fa -> 发).
  3. T9 nine-key keyface + wildcard pinyin (94664 -> 中族) + space commit.
  4. Stroke five-key keyface + stroke input (1 -> 一) + space commit.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import device_verify as d
import fv_common as shared

RESULTS = []


def record(name, ok, detail=""):
    RESULTS.append((name, bool(ok), detail))
    print(("PASS " if ok else "FAIL ") + name +
          (f"  [{detail}]" if detail else ""), flush=True)


def ev(expr):
    return d.devtools_eval(expr)


def wait_candidates(attempts=12, step=0.25, *, keys=None, minimum=1):
    for _ in range(attempts):
        # The first nonempty page can belong to the preceding keystroke.
        # Read the echoed keys and visible page in the same WebView turn.
        if keys is None:
            cands = d.devtools_candidates()
        else:
            raw, cands = ev("""[Feelime.debugState().addonRaw,
                [...document.querySelectorAll('#candidates .candidate:not(.clipboard-suggestion)')]
                .map(c => c.textContent)]""") or ["", []]
            if raw.replace(" ", "") != keys:
                time.sleep(step)
                continue
        if len(cands) >= minimum:
            return cands
        time.sleep(step)
    return []


def type_digits(geo, digits, wait=0.18):
    for ch in digits:
        pt = geo.get(ch)
        if not pt:
            raise RuntimeError(f"missing digit key {ch!r} in geometry")
        d.tap(*pt, wait=wait)


def main():
    d.prepare()
    kb = d.fresh_kb()
    if not kb:
        raise SystemExit("keyboard geometry unavailable")
    d.reset_shift(kb)

    # 1. Full Pinyin: OpenCC phrase t2s, syllable split, and expand grid.
    d.switch_mode(kb, "全拼 Pinyin")
    kb = d.fresh_kb(refocus=False) or kb

    d.clear_field(kb)
    d.type_word(kb, "buliaojie", wait=0.08)
    cands = wait_candidates()
    record("pinyin t2s: buliaojie -> 不了解",
           "不了解" in cands[:4], repr(cands[:6]))

    d.clear_field(kb)
    d.type_word(kb, "xi", wait=0.08)
    time.sleep(0.2)
    # Tap the split key (分词) on the keyboard DOM, matching device_extended_verify.
    sep = ev("document.querySelector('[data-role=\"sep\"]')?.textContent?.trim() || ''")
    ev("(() => { const b = document.querySelector('[data-role=\"sep\"]'); if (b) b.click(); return true; })()")
    time.sleep(0.2)
    d.type_word(kb, "an", wait=0.08)
    split_cands = wait_candidates()
    record("pinyin split: xi'an -> 西安",
           "西安" in split_cands[:4], f"sep={sep!r} cands={split_cands[:6]}")

    # Expand candidate pool and verify real candidate grid renders.
    d.clear_field(kb)
    d.type_word(kb, "shi", wait=0.08)
    pool = wait_candidates(keys="shi", minimum=6)
    opened = ev(
        "(() => { const b = document.getElementById('composeExpand');"
        " if (!b || b.hidden) return false; b.click(); return !document.getElementById('expandLayer')?.hidden; })()"
    ) is True
    time.sleep(0.35)
    grid_count = ev("document.querySelectorAll('#expandGrid .expand-candidate').length") or 0
    ev("document.getElementById('expandCollapse')?.click(); true")
    record("pinyin expand pool renders multi-page grid",
           len(pool) >= 6 and opened and grid_count >= 10,
           f"pool={len(pool)} opened={opened} grid={grid_count}")

    # 2. Double Pinyin: zero-initial aa & t2s fa.
    d.switch_mode(kb, "双拼")
    kb = d.fresh_kb(refocus=False) or kb
    d.clear_field(kb)
    d.type_word(kb, "aa", wait=0.08)
    aa_cands = wait_candidates(keys="aa")
    record("double-pinyin zero-initial aa -> 啊/阿",
           aa_cands[:2] == ["啊", "阿"], repr(aa_cands[:6]))

    d.clear_field(kb)
    d.type_word(kb, "fa", wait=0.08)
    fa_cands = wait_candidates(keys="fa")
    trad = set("發髮罰")
    record("double-pinyin t2s simplified & deduped (fa)",
           fa_cands[:1] == ["发"] and not (set("".join(fa_cands)) & trad)
           and len(fa_cands) == len(set(fa_cands)),
           repr(fa_cands[:6]))

    # 3. T9 nine-key mode: keyface + wildcard 94664 -> 中族 + space commit.
    d.clear_field(kb)
    d.switch_mode(kb, "九宫格 T9")
    time.sleep(0.8)
    shared.refresh_keyboard_geometry()
    t9_geo = d.devtools_key_geometry() or {}
    t9_keys = ev("[...document.querySelectorAll('#qwertyLayer .kb-key')].map(k => k.dataset.key)") or []
    record("t9: 1-9 keyface rendered",
           all(str(n) in t9_keys for n in range(1, 10)), repr(t9_keys[:12]))
    type_digits(t9_geo, "94664", wait=0.14)
    t9_cands = wait_candidates(attempts=16)
    record("t9: 94664 wildcard reaches 中-family",
           any(c.startswith("中") or c == "种" or c == "重" for c in t9_cands[:8]),
           repr(t9_cands[:8]))
    d.press(t9_geo, "<space>", wait=0.35)
    t9_text = d.field_text_retry() or ""
    record("t9: space commits candidate to host",
           bool(t9_text.strip()), repr(t9_text))

    # 4. Stroke five-key mode: keyface + tap 1 -> 一 + commit.
    d.clear_field()
    d.switch_mode(t9_geo, "笔画 Stroke")
    time.sleep(1.5)
    shared.refresh_keyboard_geometry()
    st_geo = d.devtools_key_geometry() or {}
    caps = ev(
        "[...document.querySelectorAll('#qwertyLayer .t9-key[data-key]')]"
        ".map(k => k.dataset.key + '=' + k.querySelector('.t9-group').textContent)"
    ) or []
    record("stroke: five-stroke keycaps present",
           caps[:5] == ["1=一", "2=丨", "3=丿", "4=丶", "5=乙"], repr(caps[:6]))
    type_digits(st_geo, "1", wait=0.18)
    st_cands = wait_candidates(attempts=16)
    record("stroke: tap 1 reaches 一 candidate",
           "一" in st_cands[:6], repr(st_cands[:6]))
    d.press(st_geo, "<space>", wait=0.35)
    st_text = d.field_text_retry() or ""
    record("stroke: space commits 一 to host",
           "一" in st_text, repr(st_text))

    # Restore Pinyin so downstream suites start on QWERTY.
    d.clear_field()
    d.switch_mode(st_geo, "全拼 Pinyin")

    failed = [name for name, ok, _ in RESULTS if not ok]
    print(f"\n== modes smoke gate: {len(RESULTS) - len(failed)}/{len(RESULTS)} passed ==")
    if failed:
        print("FAILED:", ", ".join(failed))
        sys.exit(1)


if __name__ == "__main__":
    main()
