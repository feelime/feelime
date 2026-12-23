#!/usr/bin/env python3
"""Crash the debug keyboard and settings renderers on an isolated, locked AVD."""
import json
import os
from pathlib import Path
import sys
import time
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import device_verify as d


def wait(check, label):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(0.3)
    raise AssertionError(label)


def crash_renderer(pid, marker):
    port = d._forward_devtools(pid)

    def target():
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=4) as response:
            return next((page for page in json.load(response)
                         if marker in page["url"] and d._attached_target(page)), {})

    old = target()
    assert old, marker
    # CDP Page.crash closes its own socket. Send one masked client text frame.
    with d._dt_handshake(old["webSocketDebuggerUrl"]) as sock:
        data = b'{"id":1,"method":"Page.crash"}'
        mask = os.urandom(4)
        payload = bytes(value ^ mask[i % 4] for i, value in enumerate(data))
        sock.sendall(bytes([0x81, 0x80 | len(data)]) + mask + payload)
        wait(lambda: target().get("id") not in (None, old["id"]), marker)
    d._DT_PID = None
    wait(lambda: d.devtools_eval_target("settings/index.html", "!!window.FeelimeSettings && !!token"),
         "settings handshake")
    assert d.shell(f"pidof {d.PKG}").strip() == pid, "app restarted"


def main():
    if not d.SERIAL.startswith("emulator-") or not d.PKG.startswith("com.feelime.ime.dev"):
        raise SystemExit("Requires an isolated debug emulator")
    d.prepare()
    pid = d.shell(f"pidof {d.PKG}").strip()
    kb = d.fresh_kb()
    d.switch_mode(kb, "全拼 Pinyin")
    ev = d.devtools_eval
    old = ev("Feelime.token")
    assert old
    ev("favoritesButton.click()")
    wait(lambda: ev("!panelManage.hidden"), "favorites")
    ev("panelManage.click()")
    wait(lambda: ev("!phraseCard.hidden"), "phrase editor")
    ev("phrasePrivate.click()")
    wait(lambda: ev("phraseHint.offsetWidth > 0"), "private mode")
    d.type_word(d.key_geometry(), "ni")
    wait(lambda: ev("Feelime.debugState().comp"), "panel composition")
    crash_renderer(pid, "feelime.local")
    # The test field belongs to the recreated settings Activity and can lose focus.
    if not d.input_shown():
        d.debug_fixture_rpc("focus")
    wait(lambda: ev("!!Feelime.token && phraseCard.hidden && !Feelime.debugState().comp")
         and ev("Feelime.token") != old, "keyboard handshake")
    assert d.field_text_retry() == ""
    d.switch_mode(d.fresh_kb(), "英文 Direct")
    d.type_word(d.fresh_kb(), "abc")
    assert d.field_text_retry() == "abc"
    print("PASS keyboard recovery and panel isolation")
    d.ensure_keyboard_down()
    crash_renderer(pid, "settings/index.html")
    print("PASS settings recovery")


if __name__ == "__main__":
    main()
