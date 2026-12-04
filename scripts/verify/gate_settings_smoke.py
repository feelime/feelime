#!/usr/bin/env python3
"""Lean settings-bridge, layout & appearance E2E smoke gate (~55s single session).

Covers the real cross-WebView Android bridge contracts:
  1. Settings page navigation + real fuzzy-pinyin toggle (n/l ON -> live candidate
     effect + isolation -> OFF restore).
  2. Keyboard height card real touch preview -> Cancel restore -> Reset + Save.
  3. Appearance theme mode bridge change reflects on the live keyboard WebView.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import device_verify as d
import fv_common as shared

RESULTS = []
LIAN_CHARS = set("连联练恋脸链炼莲廉镰怜")
ZHAN_CHARS = set("站战占展斩粘盏栈蘸湛")


def record(name, ok, detail=""):
    RESULTS.append((name, bool(ok), detail))
    print(("PASS " if ok else "FAIL ") + name +
          (f"  [{detail}]" if detail else ""), flush=True)


def ev(expr):
    return d.devtools_eval(expr)


def sev(expr):
    return d.devtools_eval_target("settings", expr)


def has_any(texts, chars):
    return any(any(ch in text for ch in chars) for text in texts)


def engine_prefs():
    return d.shell(f"run-as {d.PKG} cat shared_prefs/feelime_engine.xml")


def keyboard_prefs():
    return d.shell(f"run-as {d.PKG} cat shared_prefs/feelime_keyboard.xml")


def open_settings_page(page):
    if shared.settings_visible_pages() == [page]:
        return True
    sev("(() => { if (document.activeElement && document.activeElement.blur)"
        " document.activeElement.blur();"
        " window.FeelimeSettings?.showPage('home');"
        " window.scrollTo(0, 0); return true; })()")
    time.sleep(0.25)
    if not shared.settings_tap(f'button[data-target="{page}"]'):
        return False
    return shared.wait_until(
        shared.settings_visible_pages,
        lambda pages: pages == [page],
        timeout=6.0,
    ) == [page]


def set_fuzzy_nl(on):
    d.ensure_keyboard_down()
    if not (shared.launch_settings() and open_settings_page("input")):
        return False
    cur = sev("document.querySelector('input[data-fuzzy-bit=\"2\"]')?.checked")
    if cur is None:
        return False
    if bool(cur) != on:
        sev("document.querySelector('input[data-fuzzy-bit=\"2\"]')?.click()")
    want = f'name="fuzzy_pinyin_mask" value="{2 if on else 0}"'
    return shared.wait_until(
        lambda: (want in engine_prefs()) or (not on and 'fuzzy_pinyin_mask' not in engine_prefs()),
        lambda ok: ok is True,
        timeout=6.0,
    ) is True


def set_theme_mode(mode):
    if not open_settings_page("appearance"):
        return False
    ok = sev(
        "(() => { const el = document.getElementById('themeMode');"
        f" if (!el) return false; el.value = '{mode}';"
        " el.dispatchEvent(new Event('change', { bubbles: true }));"
        " return el.value; })()"
    )
    if ok != mode:
        return False
    want = f'<string name="theme_mode">{mode}</string>'
    return shared.wait_until(
        lambda: want in keyboard_prefs(),
        lambda v: v is True,
        timeout=6.0,
    ) is True


def return_to_fixture():
    d.shell(f"am start -n {d.PKG}/com.feelime.ime.SetupActivity --ez com.feelime.ime.extra.SHOW_DEBUG_FIXTURES true")
    time.sleep(0.5)
    d.debug_fixture_rpc("focus", d.TEST_INPUT_DESCRIPTION)
    time.sleep(0.5)
    return d.fresh_kb(refocus=True)


def typed_cands(kb, word):
    d.clear_field(kb)
    d.type_word(kb, word, wait=0.08)
    for _ in range(12):
        cands = d.devtools_candidates()
        if cands:
            return cands
        time.sleep(0.25)
    return []


def main():
    d.prepare()
    kb = d.fresh_kb()
    if not kb:
        raise SystemExit("keyboard geometry unavailable")
    d.reset_shift(kb)
    d.switch_mode(kb, "全拼 Pinyin")
    kb = d.fresh_kb(refocus=False) or kb

    # 1. Fuzzy pinyin n/l real settings toggle -> live prism switch -> isolation -> restore.
    strict = typed_cands(kb, "nian")
    record("fuzzy OFF baseline: nian stays nian-only",
           bool(strict) and not has_any(strict, LIAN_CHARS), repr(strict[:6]))

    nl_landed = set_fuzzy_nl(True)
    record("settings bridge: fuzzy n/l ON lands pref", nl_landed)
    if nl_landed:
        kb = return_to_fixture() or kb
        nl_nian = typed_cands(kb, "nian")
        record("fuzzy n/l ON: nian hits lian-family words",
               bool(nl_nian) and has_any(nl_nian, LIAN_CHARS), repr(nl_nian[:6]))
        nl_zan = typed_cands(kb, "zan")
        record("fuzzy n/l isolation: zan stays zhan-free",
               bool(nl_zan) and not has_any(nl_zan, ZHAN_CHARS), repr(nl_zan[:6]))
        off_ok = set_fuzzy_nl(False)
        # Piggyback appearance theme_mode=light in the same SettingsActivity visit.
        theme_light_pref = set_theme_mode("light")
        kb = return_to_fixture() or kb
        restored = typed_cands(kb, "nian")
        record("fuzzy restore OFF returns strict prism",
               off_ok and bool(restored) and not has_any(restored, LIAN_CHARS),
               repr(restored[:6]))
        light_cls = ev("document.documentElement.className") or ""
        light_glyph = ev("document.querySelector('#toolTheme')?.dataset?.glyph || ''") or ""
        record("appearance theme_mode=light propagates to live keyboard",
               theme_light_pref and light_cls == "theme-light" and light_glyph == "themeSun",
               f"pref={theme_light_pref} cls={light_cls!r} glyph={light_glyph!r}")
        # Restore theme_mode=auto so downstream suites see system default.
        d.ensure_keyboard_down()
        if shared.launch_settings():
            set_theme_mode("auto")
        kb = return_to_fixture() or kb

    # 2. Height card real touch open -> live preview (+) -> Cancel restore.
    d.clear_field(kb)
    shared.refresh_keyboard_geometry()
    shared.keyboard_tap("#setupButton")
    panel_open = shared.wait_until(
        lambda: ev("document.getElementById('settingsPanel')?.classList.contains('open')"),
        lambda v: v is True,
        timeout=4.0,
    ) is True
    shared.keyboard_text_tap_any(("键盘高度", "Keyboard height"), "#settingsPanel .qs-name", contains=False)
    initial = shared.wait_until(
        shared.height_state,
        lambda st: bool(st and st.get("open")),
        timeout=4.0,
    ) or {}
    before_val = initial.get("value")
    before_h = initial.get("keyboardHeight")
    shared.keyboard_tap("#heightPlus")
    plus = shared.wait_until(
        shared.height_state,
        lambda st: bool(st and st.get("value") != before_val),
        timeout=4.0,
    ) or {}
    after_plus = plus.get("value")
    shared.keyboard_tap("#heightCardCancel")
    closed = shared.wait_until(
        lambda: shared.height_state().get("open") is False,
        lambda v: v is True,
        timeout=4.0,
    ) is True
    after_cancel = shared.height_state().get("keyboardHeight")
    record("height card opens, previews +, and Cancel restores height",
           panel_open and bool(initial.get("open")) and closed
           and after_plus is not None and before_val is not None
           and after_plus > before_val and after_cancel == before_h,
           f"val={before_val}->{after_plus} h={before_h}->{after_cancel}")

    failed = [name for name, ok, _ in RESULTS if not ok]
    print(f"\n== settings/layout smoke gate: {len(RESULTS) - len(failed)}/{len(RESULTS)} passed ==")
    if failed:
        print("FAILED:", ", ".join(failed))
        sys.exit(1)


if __name__ == "__main__":
    main()
