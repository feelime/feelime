#!/usr/bin/env python3
"""WebView 文本框的光标跟随门禁：刷动移光标后，输入框要跟着滚、把光标留在可见区。

背景（2026-11-23 用户报）：WebView 宿主对输入法的 setSelection 只挪光标不滚动
——Blink 只为按键/编辑命令引起的选区变化把光标滚进可见区（FrameSelection 在
SetSelectionBy::kUser 时才 RevealSelection），页面自己的 setSelectionRange 同样
不滚。输入法侧的修法：setSelection 成功后补一次空的 setComposingText
（FeelimeService.revealWebViewCaret；Blink 的 InputMethodController
::SetComposition 整段包在 RevealSelectionScope 里，空文本在折叠光标上不改字）。

对着设置页自己的两个 WebView 输入框量：单行搜索框（横向滚动）与多行热词框
（纵向滚动）。光标经键盘页的桥 FeelimeNative.moveCursor 移动——和空格刷动手势
走的是同一条 native 路径；读数是输入框的 selectionStart 与 scrollLeft/scrollTop。
只在「光标确实出了当前可见区」的移动上断言滚动：浏览器的 ToEdgeIfNeeded 对
已经可见的光标不滚，那不是回归。
"""
import json
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import device_verify as d
from fv_common import launch_settings, new_recorder, sev, settings_tap, wait_until

record, RESULTS = new_recorder()

SEARCH = "#settingsSearch"
HOTWORDS = "#hotwords"
# 72 characters: offset 45 is well past the field's width, offset 10 near its start.
LONG_INPUT = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
# 12 lines, a CJK/ASCII line and a 75-character ASCII line alternating: every
# line wraps at the textarea's width, so offsets deep in the text sit on rows
# far below the box whatever the font metrics.
LONG_TEXTAREA = "\n".join("y" * 75 if i % 2 else "中英混排 test " * 6 for i in range(12))
# TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_WEB_EDIT_TEXT: the tag the web engine
# puts on its text fields, and the condition the caret reveal is gated on.
WEB_EDIT_TEXT_VARIATION = 0xA0


def element_js(selector, body):
    return f"(() => {{ const el = document.querySelector({json.dumps(selector)}); if (!el) return null; {body} }})()"


def probe(selector):
    """[selectionStart, selectionEnd, scrollLeft, scrollTop, clientWidth, clientHeight]."""
    return sev(element_js(
        selector,
        "return [el.selectionStart, el.selectionEnd, Math.round(el.scrollLeft),"
        " Math.round(el.scrollTop), el.clientWidth, el.clientHeight];"))


def caret(selector):
    state = probe(selector)
    return state[0] if state else None


def send(delta):
    """One scrub delta through the keyboard page's bridge, like the gesture."""
    return d.devtools_eval(
        "(() => { const n = window.FeelimeNative; return n ? n.moveCursor(%d, window.Feelime.token) : 'no bridge'; })()" % delta)


def wait_caret(selector, expected, timeout=5.0):
    return wait_until(lambda: caret(selector), lambda value: value == expected, timeout=timeout) == expected


def reported_input_type():
    """inputType of the newest editor the input method service bound (int)."""
    blocks = re.split(r"StartInput #", d.shell("dumpsys input_method | grep -A5 'StartInput #'"))[1:]
    found = re.search(r"inputType=0x([0-9a-f]+)", blocks[-1]) if blocks else None
    return int(found.group(1), 16) if found else None


def focus_from_start(selector):
    """Focus the field with a real tap (raises the keyboard), then park the
    caret at offset 0: the tap itself drops the caret where it landed."""
    if not settings_tap(selector, wait=1.2):
        return False
    time.sleep(1.0)
    sev(element_js(selector, "el.setSelectionRange(0, 0); el.scrollLeft = 0; el.scrollTop = 0; return true;"))
    time.sleep(0.6)
    return True


def restore(selector, value):
    sev(element_js(selector, "el.value = %s; return true;" % json.dumps(value)))
    time.sleep(0.3)
    sev("document.activeElement && document.activeElement.blur(); true")


def case_single_line():
    if not launch_settings(with_fixtures=True):
        record("search box: settings page ready", False)
        return
    original = sev(element_js(SEARCH, "return el.value;"))
    sev(element_js(SEARCH, "el.value = %s; return true;" % json.dumps(LONG_INPUT)))
    if not focus_from_start(SEARCH):
        record("search box: focused with the keyboard up", False)
        restore(SEARCH, original)
        return
    start = probe(SEARCH)
    record("search box: keyboard up, caret parked at 0", bool(start) and start[:2] == [0, 0], str(start))
    input_type = reported_input_type()
    record("search box: reports the web text variation (the reveal is gated on it)",
           input_type is not None and input_type & 0xF == 1 and input_type & 0xFF0 == WEB_EDIT_TEXT_VARIATION,
           hex(input_type) if input_type is not None else "no editor info")

    send(45)
    after = wait_caret(SEARCH, 45)
    forward = probe(SEARCH)
    record("search box: caret scrubbed 45 chars in", after and forward[0] == 45, str(forward))
    record("search box: field scrolled after the caret", bool(forward) and forward[0] == 45 and forward[2] > 0,
           f"scrollLeft={forward[2] if forward else None}")

    # The nudge must leave the editor intact: a key lands at the revealed
    # caret and backspace takes back exactly that character.
    try:
        d.switch_mode(d.key_geometry(), "英文 Direct")
        d.press(None, "q")
        landed = sev(element_js(SEARCH, "return [el.value[45], el.selectionStart];"))
        record("search box: typing lands at the revealed caret", landed == ["q", 46], str(landed))
        d.press(None, "<backspace>")
        undone = sev(element_js(SEARCH, "return [el.value.length, el.selectionStart];"))
        record("search box: backspace removes exactly that character",
               undone == [len(LONG_INPUT), 45], str(undone))
    except (RuntimeError, KeyError) as error:
        record("search box: typing lands at the revealed caret", False, repr(error))

    # A fast scrub queues several deltas before the first editor reply; the
    # last one still ends with the caret in view. Typing above already
    # revealed the caret at 46, so the burst has to scroll further than that.
    before_burst = probe(SEARCH)
    for _ in range(4):
        send(5)
    burst = wait_caret(SEARCH, 65)
    furthest = probe(SEARCH)
    record("search box: a burst of deltas ends on one caret, still revealed",
           burst and furthest[0] == 65 and furthest[2] > before_burst[2], str(furthest))

    send(-55)
    back = wait_caret(SEARCH, 10)
    state = probe(SEARCH)
    # Offset 10 is near the left edge of the text: back in front of the
    # position the burst scrolled to.
    record("search box: scrolling follows the caret back toward the start",
           back and 0 <= state[2] < furthest[2], str(state))
    restore(SEARCH, original)


def case_multiline():
    sev("window.FeelimeSettings.showPage('voice'); true")
    if not wait_until(lambda: sev(f"!!document.querySelector({json.dumps(HOTWORDS)})"), timeout=8.0):
        record("hotwords box: voice page opened", False)
        return
    time.sleep(1.0)
    original = sev(element_js(HOTWORDS, "return el.value;"))
    sev(element_js(HOTWORDS, "el.value = %s; return true;" % json.dumps(LONG_TEXTAREA)))
    if not focus_from_start(HOTWORDS):
        record("hotwords box: focused with the keyboard up", False)
        restore(HOTWORDS, original)
        return
    start = probe(HOTWORDS)
    record("hotwords box: keyboard up, caret parked at 0",
           bool(start) and start[:2] == [0, 0] and start[3] == 0, str(start))

    # Offset 250 sits around visual row 8 of this text: far below the 4-line
    # box. 256 is the bridge's per-call delta limit, so stay under it.
    send(250)
    after = wait_caret(HOTWORDS, 250)
    forward = probe(HOTWORDS)
    record("hotwords box: caret scrubbed 250 chars in", after and forward[0] == 250, str(forward))
    record("hotwords box: box scrolled after the caret",
           bool(forward) and forward[0] == 250 and forward[3] > 0,
           f"scrollTop={forward[3] if forward else None}")

    send(-230)
    back = wait_caret(HOTWORDS, 20)
    state = probe(HOTWORDS)
    # Offset 20 is on the first visual row: back above the scrolled viewport.
    record("hotwords box: scrolling follows the caret back toward the top",
           back and 0 <= state[3] < forward[3], str(state))
    restore(HOTWORDS, original)


def main():
    d.prepare()
    try:
        case_single_line()
        case_multiline()
    finally:
        d.ensure_keyboard_down()
    failed = [name for name, ok, _ in RESULTS if not ok]
    print(f"\n== {len(RESULTS) - len(failed)}/{len(RESULTS)} passed ==")
    if failed:
        print("FAILED:", " | ".join(failed))
        sys.exit(1)


if __name__ == "__main__":
    main()
