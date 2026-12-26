"""Exercise bundled and user-created layouts on an isolated debug package without a physical keyboard."""
import shlex
import sys
from contextlib import ExitStack
from pathlib import Path

from device_keyboard_v3_verify import exercise, picker, select
from device_pinyin_engine_verify import (
    backend, check, clear, current_keyboard, d, expect, grouped, mode, native, restore_ime, run_isolated,
    restore_pref, tap_code, ui,
)


def three_syllables(package, code):
    select(package)
    clear()
    tap_code(code)
    ui.keyboard_tap("#composeExpand")
    keys = []
    for syllable in ("ni", "hao", "ma"):
        expect(lambda: ui.ev("""(() => {
            const column = document.getElementById('expandVariants');
            return column.hidden ? [] : [...column.querySelectorAll('.expand-variant')].map(el => el.textContent);
        })()"""), lambda words: words and syllable in words, "可选 " + syllable)
        ui.keyboard_text_tap(syllable, "#expandVariants .expand-variant")
        keys.append("X" + syllable)
        expect(lambda: ui.ev("Feelime.debugState().addonRaw"),
               lambda raw: raw and raw.startswith("'".join(keys)), "回显已选音节")
        check("X" not in ui.sev("document.getElementById('testInput').value"), "编辑器不显示内部标记")
    ui.keyboard_text_tap("你好吗", "#expandGrid .expand-candidate")
    expect(lambda: ui.sev("document.getElementById('testInput').value"),
           lambda text: text == "你好吗", "三音节上屏")


def continue_after_pick(package):
    select(package)
    clear()
    tap_code("bu")
    ui.keyboard_tap("#composeExpand")
    ui.keyboard_text_tap("ni", "#expandVariants .expand-variant")
    raw = lambda: ui.ev("Feelime.debugState().addonRaw")
    expect(raw, lambda v: v == "Xni", "点选单个音节")
    ui.keyboard_tap("#expandCollapse")
    tap_code("u")
    expect(raw, lambda v: v == "Xni'u", "续打不会把 ni 改成 niu")
    ui.keyboard_tap('[data-role="backspace"]')
    expect(raw, lambda v: v == "Xni", "退格只撤销续打")
    ui.keyboard_tap('[data-role="backspace"]')
    expect(raw, lambda v: v == "bu", "再次退格还原物理码")
    ui.keyboard_tap("#composeExpand")
    ui.keyboard_text_tap("ni", "#expandVariants .expand-variant")
    expect(raw, lambda v: v == "Xni", "重新固定首音节")
    ui.keyboard_tap("#expandCollapse")
    tap_code("gao")
    expect(raw, lambda v: v == "Xni'gao", "重新续打保留首音节")
    ui.keyboard_tap("#composeExpand")
    ui.keyboard_text_tap("hao", "#expandVariants .expand-variant")
    ui.keyboard_text_tap("你好", "#expandGrid .expand-candidate")
    expect(lambda: ui.sev("document.getElementById('testInput').value"),
           lambda text: text == "你好", "续打后点选上屏")


def run():
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original and d.IME_SVC in d.shell("ime list -s").splitlines(), "读取系统输入法")
    with ExitStack() as cleanup:
        cleanup.callback(restore_ime, original)
        d.shell("ime set " + shlex.quote(d.IME_SVC))
        check(ui.launch_settings(False), "启动设置")
        cleanup.callback(restore_pref, "selectKeyboard", current_keyboard(), current_keyboard)
        cleanup.callback(restore_pref, "setDoublePinyinScheme", ui.sev("lastState.dpScheme"),
                         lambda: ui.sev("lastState.dpScheme"))
        cleanup.callback(restore_pref, "setPinyinEngine", backend(), backend)
        native("setPinyinEngine", "feelime")
        expect(backend, lambda v: v == "feelime", "启用自研引擎")
        check(ui.sev("lastState.keyboards.items.find(k=>k.id==='addon:org.feelime.group14.pinyin')?.unavailable === ''"),
              "分组键盘可用")
        mode("pinyin")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(),
              "键盘版本 " + version)
        for scheme, code in [("pinyin", "bugao"), ("ziranma", "bugj"), ("flypy", "bugc"),
                             ("sogou", "bugj"), ("ziguang", "bugq")]:
            if scheme != "pinyin":
                native("setDoublePinyinScheme", scheme)
                expect(lambda: ui.sev("lastState.dpScheme"), lambda v: v == scheme, "双拼方案")
            package = "org.feelime.group14." + ("pinyin" if scheme == "pinyin" else "doublepinyin")
            draft = {"packageId": package}
            if scheme == "pinyin":
                continue_after_pick(package)
            if scheme in ("pinyin", "ziranma"):
                three_syllables(package, code + "ma")
            exercise(draft, code, scheme, "#spaceKey")
            picker(draft, code)
            check(not ui.ev("Feelime.debugState().degraded"), "未降级")
        mode("pinyin")
        grouped()


if __name__ == "__main__":
    if "--isolated" in sys.argv:
        run_isolated(run)
    else:
        run()
