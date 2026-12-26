"""Test slot activation or --documents imports on a disposable AVD under the device lock."""
import base64
import hashlib
import json
import os
import re
import shlex
import sys
from contextlib import ExitStack
from pathlib import Path

from device_pinyin_engine_verify import (
    backend, candidates, check, clear, commit, current_keyboard, d, expect, first, mode,
    native, restore_ime, restore_pref, switch, tap_code, ui,
)


def document(cleanup, method, label, text):
    ui.sev("document.activeElement?.blur(); true")
    name = f"/sdcard/Download/{label[0]}{os.getpid()}.txt"
    payload = base64.b64encode(text.encode()).decode()
    check(d.shell(f"set -C; echo {payload} | base64 -d > {name} && echo OK").strip() == "OK", "准备 " + name)
    cleanup.callback(d.shell, "rm -f " + shlex.quote(name))
    d.shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://" + name)
    native(method)
    expect(lambda: d.shell("dumpsys window | grep -m1 mCurrentFocus"),
           lambda v: "documentsui" in v, "系统文件选择器已打开", timeout=15)
    jar = shlex.quote(os.environ["FEELIME_UI_DUMP_JAR"])
    output = d.shell(f"uiautomator runtest {jar} -c com.feelime.verify.uidump.PickDocumentTest "
                     f"-e filename {os.path.basename(name)}", timeout=45)
    point = re.search(r"fileCenter=(\d+),(\d+)", output)
    if not point:
        raise AssertionError(output)
    d.tap(int(point[1]), int(point[2]), wait=1)
    expect(lambda: d.shell("dumpsys window | grep -m1 mCurrentFocus"),
           lambda v: d.PKG in v, "选中文件 " + label)


def extra_tables(cleanup):
    document(cleanup, "openDictDocument", "phrase", "霏灵试词\tfeilingshici\n")
    expect(lambda: ui.sev("lastState.customPhrases.importedCount"), lambda v: v == 1, "追加词库")
    mode("pinyin")
    tap_code("feilingshici")
    first("霏灵试词")
    commit("霏灵试词")
    native("clearImportedDict")
    expect(lambda: ui.sev("lastState.customPhrases.importedCount"), lambda v: v == 0, "清空追加词库")
    document(cleanup, "openFlypyDocument", "shape", "霏灵\tabcd\t20\n飞\tfei\t8\n")
    expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), bool, "音形码表启用", timeout=90)
    mode("flypy")
    tap_code("abcd")
    expect(lambda: ui.sev("document.getElementById('testInput').value"), lambda v: v == "霏灵", "四码上屏")
    mode("pinyin")
    native("clearFlypy")
    expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), lambda v: v is False, "恢复音形配置")


def run():
    check(d.SERIAL.startswith("emulator-") and os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1",
          "仅限临时模拟器")
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original, "读取系统输入法")
    data = "---\nname: source\nversion: '1'\nsort: by_weight\n...\n霏\tfei\t5\n灵\tling\t8\n霏灵霏\tfei ling fei\t5000\n"
    # Exercise both the native beam limit (24) and the per-reading cap (32).
    tail = ["词" + chr(0x4e00 + i) for i in range(55)]
    data += "".join(f"{word}\tfei ling fei\t{100-i}\n" for i, word in enumerate(tail))
    sha = hashlib.sha256(data.encode()).hexdigest()
    slot = sha[:12]
    root = "files/rime-user-dict/slots/" + slot
    def app(cmd):
        return d.shell("run-as " + d.PKG + " sh -c " + shlex.quote(cmd)).strip()

    with ExitStack() as cleanup:
        cleanup.callback(restore_ime, original)
        # Set the system IME before opening settings. Android may recreate
        # the activity when its input configuration changes.
        d.shell("ime set " + shlex.quote(d.IME_SVC))
        check(ui.launch_settings(False), "启动设置")
        check(ui.sev("lastState.baseDict.mode==='builtin' && !lastState.baseDict.slots.length"),
              "空白词库配置")
        documents = "--documents" in sys.argv
        check(ui.sev("!lastState.baseDict.flypy.installed && !lastState.customPhrases.importedCount"),
              "无已有追加和音形词库")
        cleanup.callback(restore_pref, "selectKeyboard", current_keyboard(), current_keyboard)
        cleanup.callback(restore_pref, "setPinyinEngine", backend(), backend)
        form = ui.sev("lastState.hwkbForm")
        cleanup.callback(restore_pref, "setHwkbForm", form, lambda: ui.sev("lastState.hwkbForm"))
        native("setHwkbForm", "full")
        native("selectKeyboard", "pinyin")
        expect(current_keyboard, lambda v: v == "pinyin", "已启用全拼键盘")
        expect(lambda: ui.sev("lastState.hwkbForm"), lambda v: v == "full", "全键盘布局")
        switch("feelime")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(), "键盘版本")
        ui.sev("document.activeElement?.blur(); true")
        cleanup.callback(native, "deleteBaseDictSlot", slot)
        if documents:
            document(cleanup, "openBaseDictDocument", "base", data)
        else:
            check(app("mkdir -p files/rime-user-dict/slots && mkdir " + root + " && echo OK") == "OK", "创建测试槽")
            for name, value in [("source.dict.yaml", data), ("meta.json", json.dumps(
                    dict(name="Test", sha=sha, entries=3 + len(tail), installedAt=1)))]:
                payload = base64.b64encode(value.encode()).decode()
                check(app("echo " + payload + " | base64 -d > " + root + "/" + name + " && echo OK") == "OK", name)
            native("activateBaseDictSlot", slot)
        expect(lambda: ui.sev("lastState.baseDict"), lambda v: v and v.get("activeSlot") == slot
               and not v.get("building"), "从源表激活", timeout=100)
        check(app("test -s " + root + "/feelime-v1.fpy && echo OK") == "OK", "生成独立词库")
        for name, code in [("pinyin", "feilingfei"), ("double-pinyin", "fzlyfz"), ("t9", "3345464334")]:
            mode(name)
            tap_code(code)
            first("霏灵霏")
            commit("霏灵霏")
        mode("pinyin")
        tap_code("feilingfei")
        first("霏灵霏")
        def scroll():
            return ui.ev("""(() => {
                const bar = document.getElementById('candidates');
                bar.scrollLeft = bar.scrollWidth;
                return [...bar.querySelectorAll('.candidate')].map(el => el.textContent);
            })()""")
        items = expect(scroll, lambda v: v and tail[-1] in v, "翻到末页", timeout=25)
        check([w for w in items if w in tail] == tail, "同音词完整、有序且无重复")
        ui.keyboard_text_tap(tail[-1], "#candidates .candidate")
        expect(lambda: ui.sev("document.getElementById('testInput').value"),
               lambda v: v == tail[-1], "末页选词上屏")
        clear()
        tap_code("feilingfei")
        expect(candidates, lambda v: v and tail[-1] in v[:3], "学习末页选词")
        ui.sev("document.activeElement?.blur(); true")
        native("clearBaseDict")
        expect(lambda: ui.sev("lastState.baseDict"), lambda v: v and v.get("mode") == "builtin"
               and not v.get("building"), "回到内置库", timeout=60)
        mode("pinyin")
        tap_code("nihao")
        first("你好")
        commit("你好")
        clear()
        if documents:
            extra_tables(cleanup)


if __name__ == "__main__":
    run()
