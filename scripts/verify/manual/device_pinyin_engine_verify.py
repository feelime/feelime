"""实验包中文引擎切换专项。调用方持有设备锁，使用独立调试包和设置页测试框。"""
import io
import os
import re
import shlex
import sys
import zipfile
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


def run_isolated(suite):
    check(d.SERIAL.startswith("emulator-") and os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1",
          "仅在临时模拟器上运行隔离包")
    start = d.shell("date +%s.%3N").strip()
    check(re.fullmatch(r"\d+\.\d{3}", start), "设备日志起始时间")
    packages = d.shell("pm path " + d.PKG).splitlines()
    check(len(packages) == 1 and packages[0].startswith("package:"), "单一安装包")
    path = packages[0].removeprefix("package:")
    with zipfile.ZipFile(io.BytesIO(d.adb("exec-out", "cat", path, timeout=90))) as apk:
        libs = {Path(name).name for name in apk.namelist() if name.endswith(".so")}
        check(not libs.intersection({"libfeelime_rime.so", "libfeelime_smoke.so"}), "安装包不含 Rime 和桥接库")
        check("libfeelime_pinyin.so" in libs and apk.getinfo("assets/pinyin.fpy").compress_type == zipfile.ZIP_DEFLATED,
              "独立引擎和压缩词库")
    check(ui.launch_settings(False), "启动独立测试包")
    # Select Feelime before enabling this IME for the first time.
    native("setPinyinEngine", "feelime")
    expect(backend, lambda v: v == "feelime", "已选择独立引擎")
    suite()
    uid = d.shell("run-as " + d.PKG + " id -u").strip()
    check(uid.isdecimal(), "取得独立测试包 UID")
    log = d.shell(f"logcat -d --uid={uid} -T {start}")
    check("Feelime" in log and not re.search(
        r"UnsatisfiedLinkError|NoClassDefFoundError|ExceptionInInitializerError|"
        r"libfeelime_(?:rime|smoke)\.so|rime global init|FATAL EXCEPTION", log),
        "应用日志未发现 Rime 初始化、动态库加载失败或崩溃")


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


def mode(name):
    ui.sev("document.activeElement?.blur(); true")
    native("selectKeyboard", name)
    focus()
    expect(lambda: ui.ev("Feelime.debugState().mode"), lambda value: value == name, name)
    expect(lambda: ui.ev("Feelime.debugState().warm"), lambda value: value == 0, "引擎就绪")
    check(ui.ev("!Feelime.debugState().degraded"), "未降级")
    clear()


def includes(keys, word):
    tap_code(keys)
    expect(candidates, lambda items: items and word in items, keys + " 候选含 " + word)
    clear()


def learning():
    # Only run on a disposable test profile with no existing selection history.
    for _ in range(2):
        clear()
        tap_code("tianqi")
        first("天气")
        ui.keyboard_text_tap("天启", "#candidates .candidate")
        expect(lambda: ui.sev("document.getElementById('testInput').value"),
               lambda value: value == "天启", "确认非首选")
    clear()
    tap_code("tianqi")
    first("天启")
    ui.ev("FeelimeNative.deleteHighlightedCandidate(Feelime.debugState().token); true")
    clear()
    tap_code("tianqi")
    first("天气")
    clear()


def grouped():
    from device_keyboard_v3_verify import create, install, payload, picker
    with ExitStack() as cleanup:
        for kind, keys in [("pinyin14", "bugao"), ("dp14", "bugj")]:
            draft = create(kind, "Engine test " + kind)
            cleanup.callback(payload, "deleteKeyboardDraftById", {"draftId": draft["draftId"]})
            install(draft)
            cleanup.callback(native, "deleteKeyboardAddon", draft["packageId"])
            cleanup.callback(native, "selectKeyboard", "pinyin")
            native("setDoublePinyinScheme", "ziranma")
            native("selectKeyboard", "pinyin")  # Refresh the settings catalog after async install.
            item = expect(lambda: ui.sev("lastState.keyboards.items.find(k=>k.id==='addon:" + draft["packageId"] + "')"),
                          lambda value: isinstance(value, dict), "已安装分组键盘")
            reason = item["unavailable"]
            if reason == "hardware":
                print("BLOCKED 分组键盘需要断开物理键盘")
                return
            check(reason == "", "分组键盘可用 " + reason)
            picker(draft, keys)
        mode("pinyin")


def other_modes():
    scheme = ui.sev("lastState.dpScheme")
    mask = ui.sev("lastState.fuzzyPinyinMask")
    check(scheme and isinstance(mask, int), "读取双拼和模糊音偏好")
    with ExitStack() as cleanup:
        cleanup.callback(restore_pref, "setDoublePinyinScheme", scheme, lambda: ui.sev("lastState.dpScheme"))
        cleanup.callback(restore_pref, "setFuzzyPinyinMask", mask, lambda: ui.sev("lastState.fuzzyPinyinMask"))
        native("setFuzzyPinyinMask", 0)
        mode("pinyin")
        includes("zhg", "中国")
        includes("nih", "你好")
        native("setFuzzyPinyinMask", 1)
        expect(lambda: ui.sev("lastState.fuzzyPinyinMask"), lambda value: value == 1, "平翘舌")
        mode("pinyin")
        includes("zongguo", "中国")
        native("setFuzzyPinyinMask", 0)
        mode("t9")
        includes("94664", "中")
        tap_code("64426")
        first("你好")
        ui.keyboard_text_tap("ni", "#t9Strip .t9-side-cell")
        composition("ni426")
        first("你好")
        commit("你好")
        mode("stroke")
        includes("121121126", "垚")
        tap_code("195")
        first("一乙")
        commit("一乙")
        for name, keys in [("ziranma", "nihk"), ("flypy", "nihc"), ("sogou", "nihk"), ("ziguang", "nihq")]:
            native("setDoublePinyinScheme", name)
            expect(lambda: ui.sev("lastState.dpScheme"), lambda value: value == name, "双拼方案")
            mode("double-pinyin")
            tap_code(keys)
            first("你好")
            commit("你好")
        mode("pinyin")
        if os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1":
            grouped()


def languages():
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original and d.IME_SVC in d.shell("ime list -s").splitlines(), "读取系统输入法")
    with ExitStack() as cleanup:
        cleanup.callback(restore_ime, original)
        d.shell("ime set " + shlex.quote(d.IME_SVC))
        check(ui.launch_settings(False), "启动设置")
        cleanup.callback(restore_pref, "selectKeyboard", current_keyboard(), current_keyboard)
        cleanup.callback(restore_pref, "setPinyinEngine", backend(), backend)
        native("setPinyinEngine", "feelime")
        expect(backend, lambda v: v == "feelime", "启用自研引擎")
        mode("pinyin")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(),
              "键盘版本")
        tap_code("nihao")
        first("你好")
        commit("你好")
        for language, keys, word in [("french", "bonjor", "bonjour"), ("russian", "превет", "привет"),
                                     ("french", "etre", "être")]:
            mode(language)
            tap_code(keys)
            expect(candidates, lambda v: word in v, language + " 纠错 " + word)
            ui.keyboard_text_tap(word, "#candidates .candidate")
            expect(lambda: ui.sev("document.getElementById('testInput').value"),
                   lambda v: v == word + " ", language + " 选词上屏")
        mode("pinyin")
        if "--isolated" not in sys.argv:
            switch("rime")
        clear()
        tap_code("nihao")
        first("你好")
        commit("你好")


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
        form = ui.sev("lastState.hwkbForm")
        if form and form != "full":
            cleanup.callback(restore_pref, "setHwkbForm", form, lambda: ui.sev("lastState.hwkbForm"))
            native("setHwkbForm", "full")
        native("selectKeyboard", "pinyin")
        switch("feelime")
        expect(lambda: ui.keyboard_rect('[data-key="n"]') is not None, bool, "全键盘可见")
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
        if os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1":
            learning()
        other_modes()
        if "--isolated" in sys.argv:
            return
        switch("rime")
        clear()
        tap_code("nihao")
        composition("ni hao")
        first("你好")
        commit("你好")


if __name__ == "__main__":
    suite = languages if "--languages" in sys.argv else run
    if "--isolated" in sys.argv:
        run_isolated(suite)
    else:
        suite()
