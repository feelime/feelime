"""实验包全拼切换专项。调用方持有设备锁，使用独立调试包和设置页测试框。"""
import os
import re
import shlex
from contextlib import ExitStack
from pathlib import Path

if not re.fullmatch(r"com\.feelime\.ime\.dev\d+", os.environ.get("FEELIME_PKG", "")):
    raise SystemExit("请指定已启用的独立实验包 FEELIME_PKG")
os.environ["FEELIME_DEVICE_NO_APP_RESET"] = "1"

import device_verify as d
import fv_common as ui
from device_keyboard_v3_verify import candidates, check, clear, expect, focus, native, tap_code


def backend():
    return ui.sev("lastState.pinyinEngine")


def switch(name):
    ui.sev("document.activeElement?.blur(); FeelimeSettings.showPage('input'); true")
    if backend() != name:
        check(ui.settings_tap("#pinyinEngineControl"), "打开引擎列表")
        option = f'#settingsChoices .settings-option[data-value="{name}"]'
        check(ui.settings_tap(option, scroll=False), "选择 " + name)
        expect(backend, lambda value: value == name, "偏好已更新")
    focus()
    expect(lambda: ui.ev("Feelime.debugState().mode"), lambda value: value == "pinyin", "全拼")
    expect(lambda: ui.ev("Feelime.debugState().warm"), lambda value: value == 0, "引擎就绪")
    check(ui.ev("!Feelime.debugState().degraded"), "未降级")


def composition(expected):
    expect(lambda: ui.ev("Feelime.debugState().addonRaw"), lambda value: value == expected, "预编辑")


def first(word):
    expect(lambda: (candidates() or [None])[0], lambda value: value == word, "首选")


def commit(expected, selector="#spaceKey"):
    ui.keyboard_tap(selector)
    expect(lambda: ui.sev("document.getElementById('testInput').value"),
           lambda value: value == expected, "上屏结果")


def restore_ime(original):
    d.shell("ime set " + shlex.quote(original))
    check(d.shell("settings get secure default_input_method").strip() == original, "恢复系统输入法")


def restore_pref(method, value, read):
    native(method, value)
    expect(read, lambda actual: actual == value, "恢复 " + method)


def current_keyboard():
    return ui.sev("lastState.keyboards.currentId")


def run():
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original, "读取系统输入法")
    check(d.IME_SVC in d.shell("ime list -s").splitlines(), "实验包已启用")
    check(ui.launch_settings(False), "打开设置")
    initial = backend()
    keyboard = current_keyboard()
    check(initial in ("rime", "feelime") and keyboard, "读取实验包偏好")
    with ExitStack() as cleanup:
        cleanup.callback(restore_ime, original)
        cleanup.callback(restore_pref, "selectKeyboard", keyboard, current_keyboard)
        cleanup.callback(restore_pref, "setPinyinEngine", initial, backend)
        d.shell("ime set " + shlex.quote(d.IME_SVC))
        check(d.shell("settings get secure default_input_method").strip() == d.IME_SVC, "实验包生效")
        native("selectKeyboard", "pinyin")
        switch("feelime")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(), "键盘版本")
        clear()
        tap_code("nihao")
        composition("nihao")
        first("你好")
        commit("你好")
        tap_code("nihao")
        first("你好")
        ui.keyboard_text_tap("你", "#candidates .candidate")
        composition("你hao")
        first("好")
        commit("你好你好")
        clear()
        tap_code("woxiangqubeijing")
        first("我想去北京")
        commit("我想去北京")
        clear()
        tap_code("niao")
        composition("niao")
        ui.ev("""(() => {
            const t = Feelime.debugState().token;
            FeelimeNative.scrubCursor('test', -2, t);
            FeelimeNative.scrubCursorEnd('test', t);
            return true;
        })()""")
        tap_code("h")
        composition("nihao")
        first("你好")
        commit("nihao", '[data-role="enter"]')
        clear()
        ui.ev("""FeelimeNative.setComposition("xi'an", Feelime.debugState().token); true""")
        composition("xi'an")
        first("西安")
        ui.keyboard_tap('[data-role="backspace"]')
        composition("xi'a")
        clear()
        switch("rime")
        clear()
        tap_code("nihao")
        composition("ni hao")
        first("你好")
        commit("你好")


if __name__ == "__main__":
    run()
