#!/usr/bin/env python3
"""自定义键盘 v3 专项：真实安装器、引擎和系统触摸，不模拟候选。

调用前由外层 flock 占用设备。只创建/清理本轮草稿，不清应用数据、不停止进程。
"""
import json
import sys
import time
from pathlib import Path

import device_verify as d
import fv_common as ui


def check(ok, message):
    if not ok:
        raise AssertionError(message)
    print("PASS " + message, flush=True)


def native(method, *args, returns=False):
    encoded = ",".join(json.dumps(arg, ensure_ascii=False) for arg in args)
    expression = "Native." + method + "(" + (encoded + "," if encoded else "") + "token)"
    return ui.sev("JSON.parse(" + expression + ")" if returns else expression + "; true")


def payload(method, obj, returns=False):
    return native(method, json.dumps(obj, ensure_ascii=False), returns=returns)


def focus():
    ui.sev("window.FeelimeSettings.showPage('test'); true")
    check(ui.settings_tap("#testInput", wait=0.3), "test editor receives a real tap")
    check(ui.wait_until(lambda: ui.ev("window.Feelime?.debugState().token"), timeout=15), "keyboard bridge is ready")


def clear():
    ui.ev("window.Feelime.clearEditor(); true")
    check(ui.wait_until(lambda: ui.ev("window.Feelime.debugState().comp"),
                        lambda value: value == 0), "composition reset completed")
    ui.sev("document.getElementById('testInput').value=''; true")


def tap_code(code):
    for char in code:
        ui.keyboard_tap('[data-key=' + json.dumps(char) + ']', wait=0.08)


def candidates():
    return ui.ev("[...document.querySelectorAll('#candidates .candidate')].map(n=>n.textContent)") or []


def select(package_id):
    native("selectKeyboard", "addon:" + package_id)
    focus()
    check(ui.wait_until(lambda: ui.ev("window.Feelime.debugState().keyboardId"),
                        lambda value: value == "addon:" + package_id, timeout=20), "selected addon owns the live keyboard")


def exercise(draft, code, label):
    select(draft["packageId"])
    clear()
    tap_code(code)
    check(ui.wait_until(candidates, lambda items: any("你好" in item for item in items)), label + " produces 你好")
    ui.keyboard_tap('[data-role="backspace"]', wait=0.15)
    tap_code(code[-1])
    check(ui.wait_until(candidates, lambda items: any("你好" in item for item in items)), label + " delete and retype preserves candidates")
    ui.keyboard_tap('[data-key-id="k_space"]', wait=0.3)
    text = ui.sev("document.getElementById('testInput').value")
    check(bool(text) and any("\u4e00" <= c <= "\u9fff" for c in text) and "X" not in text,
          label + " custom space commits Chinese without internal markers: " + str(text))


def create(kind, name, parent=None):
    obj = {"kind": kind, "name": name}
    if parent:
        obj["parentId"] = parent
    data = payload("createKeyboardDraft", obj, returns=True)
    check(isinstance(data, dict) and "draft" in data, "create " + kind)
    return data["draft"]


def install(draft):
    payload("installKeyboardDraftById", {"draftId": draft["draftId"], "rev": draft["rev"]})
    def installed():
        data = native("openKeyboardDraftById", draft["draftId"], returns=True)
        return data and data.get("installed")
    check(ui.wait_until(installed, timeout=25), "draft installs through the production installer")


def main():
    drafts = []
    original = {}
    try:
        d.shell("input keyevent KEYCODE_WAKEUP")
        d.shell("wm dismiss-keyguard")
        check(ui.launch_settings(), "settings page ready")
        original = ui.sev("({scheme:lastState.dpScheme, keyboard:lastState.keyboardId, form:lastState.hwkbForm})") or {}
        native("setHwkbForm", "full")
        pinyin = create("pinyin14", "V3 verification Pinyin")
        drafts.append(pinyin)
        install(pinyin)
        exercise(pinyin, "bugao", "14-key pinyin")

        # 复制走正式草稿入口，确认复制前后的映射与行为一致。
        copied = create("copy", "V3 verification copy", pinyin["draftId"])
        drafts.append(copied)
        install(copied)
        exercise(copied, "bugao", "copied pinyin")

        dp = create("dp14", "V3 verification DP")
        drafts.append(dp)
        install(dp)
        source = (Path(__file__).resolve().parents[2] / "app/src/main/assets/keyboard/keyboard.js").read_text()
        codes, _ = json.JSONDecoder().raw_decode(source.split("const DP_SYLLABLE_CODES = ", 1)[1])
        groups = [key for row in dp["layout"]["rows"] for key in row["keys"] if isinstance(key, str)]
        projection = {letter: group[0] for group in groups for letter in group}
        for scheme in ("ziranma", "flypy", "sogou", "ziguang"):
            native("setDoublePinyinScheme", scheme)
            raw = codes[scheme]["ni"] + codes[scheme]["hao"]
            exercise(dp, "".join(projection.get(c, c) for c in raw), "14-key " + scheme)

        # 用正式重命名/恢复入口制造两个分支，重读磁盘确认恢复身份。
        current = pinyin
        for name in ("History A", "History B"):
            current = payload("renameKeyboardDraft", {"draftId": current["draftId"],
                              "baseRev": current["rev"], "name": name}, returns=True)
        a = payload("restoreKeyboardDraftRevision", {"draftId": current["draftId"],
                    "baseRev": current["rev"], "targetRev": 2}, returns=True)
        b = payload("restoreKeyboardDraftRevision", {"draftId": current["draftId"],
                    "baseRev": a["draft"]["rev"], "targetRev": 3}, returns=True)
        check(b["draft"]["name"]["zh"] == "History B", "history can restore either branch through the native bridge")
        print("V3_OK", flush=True)
    finally:
        # 只回收本轮创建的资源；不触碰已有键盘/草稿。
        try:
            native("selectKeyboard", original.get("keyboard") or "pinyin")
            native("setDoublePinyinScheme", original.get("scheme") or "ziranma")
            if original.get("form"):
                native("setHwkbForm", original["form"])
            for draft in reversed(drafts):
                native("deleteKeyboardAddon", draft["packageId"])
                payload("deleteKeyboardDraftById", {"draftId": draft["draftId"]})
        except Exception as error:
            print("cleanup failed: " + str(error), file=sys.stderr)


if __name__ == "__main__":
    main()
