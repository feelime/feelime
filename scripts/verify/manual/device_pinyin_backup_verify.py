"""Local SAF backup on a fresh disposable emulator, under the device lock."""
import json
import os
import re
import shlex
import sqlite3
import subprocess
import sys
import tempfile
from contextlib import ExitStack
from pathlib import Path

from device_pinyin_base_verify import document
from device_pinyin_engine_verify import (
    backend, candidates, check, clear, d, expect, first, mode, native, restore_ime, run_isolated, tap_code, ui,
)


def wait_status(direction):
    expect(lambda: ui.sev('document.getElementById("backupNote").textContent === t("backup.done.'
                          + direction + '")'), bool, "备份操作完成 " + direction, timeout=30)


def restore(cleanup, name, userdb):
    ui.sev('document.getElementById("backupNote").textContent=""; true')
    payload = json.dumps(dict(kind="feelime-userdata", version=2, userdb=userdb), ensure_ascii=False)
    document(cleanup, "openBackupDocument", name, payload)
    wait_status("import")


def export(cleanup, full=False):
    def files():
        return set(d.shell("find /sdcard/Download -name 'feelime-backup-*.json'").splitlines())
    previous = files()
    ui.sev("document.activeElement?.blur(); true")
    native("exportUserdata")
    expect(lambda: d.shell("dumpsys activity activities | grep -m1 topResumedActivity"),
           lambda v: "documentsui" in v, "打开保存对话框", timeout=15)
    jar = shlex.quote(os.environ["FEELIME_UI_DUMP_JAR"])
    output = d.shell(f"uiautomator runtest {jar} -c com.feelime.verify.uidump.PickDocumentTest#testSaveBackup",
                     timeout=45)
    point = re.search(r"fileCenter=(\d+),(\d+)", output)
    if not point:
        raise AssertionError(output)
    d.tap(int(point[1]), int(point[2]), wait=1)
    wait_status("export")
    paths = files() - previous
    check(len(paths) == 1, "生成单个备份")
    path = shlex.quote(paths.pop())
    cleanup.callback(d.shell, "rm -f " + path)
    raw = d.adb("exec-out", "cat", shlex.split(path)[0])
    return raw if full else json.loads(raw)["userdb"]["feelime"]


def ranked(word):
    mode("pinyin")
    tap_code("tianqi")
    first(word)
    clear()


def undo_learning():
    native("setPinyinEngine", "feelime")
    expect(backend, lambda v: v == "feelime", "启用自研引擎")
    mode("pinyin")

    def entries():
        with sqlite3.connect(":memory:") as db:
            db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
            return {k: v & 0xffffffff for k, v in db.execute("SELECT entry,score FROM selections")}

    def test_text():
        return ui.sev("document.getElementById('testInput').value")

    for undo, expected in [(False, 1024), (True, 1024), (False, 2048)]:
        clear()
        tap_code("tianqi")
        first("天气")
        delete = ui.keyboard_point('[data-role="backspace"]')
        ui.keyboard_text_tap("天启", "#candidates .candidate", wait=0.18)
        if undo:
            d.tap(*delete, wait=0.2)
            expect(test_text, lambda v: v == "天", "立即退格删除最后一个字")
            clear()
            ranked("天气")
            check(entries() == {"pinyin|tianqi|天启": 1024}, "只保留之前一次学习")
        else:
            expect(test_text, lambda v: v == "天启", "非首选上屏")
            expect(entries, lambda v: v == {"pinyin|tianqi|天启": expected}, "超时确认学习")
    clear()
    ranked("天启")


def privacy(cleanup, previous):
    # Requires scripts/verify/cursor-host/build.sh's test APK on the same AVD.
    native("setPinyinEngine", "feelime")
    expect(backend, lambda v: v == "feelime", "启用自研引擎")
    day = int(d.shell("date +%s").strip()) // 86400
    saved = {"pinyin|tianqi|天启": (day << 32) + 3072, "pinyin|tianqi|天气": (day << 32) + 1024}
    check(not previous or previous == saved, "仅允许空库或同一测试数据")
    restore(cleanup, "privacy", {"feelime": [[k, str(v)] for k, v in saved.items()]})
    ranked("天启")
    d.shell("am start -W -n org.example.feelimecursorprobe/.MainActivity --ez noPersonalizedLearning true")
    def restricted():
        info = d.shell("dumpsys input_method | grep -A6 mCurrentEditorInfo")
        options = re.search(r"imeOptions=0x([0-9a-fA-F]+)", info)
        return "packageName=org.example.feelimecursorprobe" in info and options and int(options[1], 16) & 0x01000000

    expect(restricted, bool, "受限编辑器获得焦点且已设置禁止学习")
    expect(lambda: ui.ev("window.Feelime?.debugState().mode"), lambda v: v == "pinyin", "全拼")
    expect(lambda: ui.ev("Feelime.debugState().warm"), lambda v: v == 0, "引擎就绪")
    check(ui.ev("!Feelime.debugState().degraded"), "未降级")
    tap_code("tianqi")
    first("天气")
    ui.ev("FeelimeNative.deleteHighlightedCandidate(Feelime.debugState().token); true")
    ui.ev("FeelimeNative.clearComposing(Feelime.debugState().token); true")
    expect(lambda: ui.ev("Feelime.debugState().comp"), lambda v: v == 0, "已清空预编辑")
    tap_code("tianqi")
    first("天气")
    ui.keyboard_text_tap("天启", "#candidates .candidate")
    expect(lambda: ui.ev("Feelime.debugState().comp"), lambda v: v == 0, "受限框选词完成")
    from device_cursor_host_verify import HOST_UI_XML, host_ui_dump, node_by_id
    cleanup.callback(d.shell, "rm -f " + shlex.quote(HOST_UI_XML))
    editor = node_by_id(host_ui_dump(), "probe_editor")
    check(editor is not None and editor.attrib.get("text", "").endswith("天启"), "受限框已上屏")
    check(ui.launch_settings(False), "回到设置")
    ranked("天启")
    with sqlite3.connect(":memory:") as db:
        db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
        check(dict(db.execute("SELECT entry,score FROM selections")) == saved, "受限框未删除或更新学习记录")


def migration(cleanup):
    native("setPinyinEngine", "rime")
    expect(backend, lambda v: v == "rime", "启用 Rime")
    for keyboard, keys in [("pinyin", "tianqi"), ("double-pinyin", "tmqi")]:
        mode(keyboard)
        for _ in range(3):
            clear()
            tap_code(keys)
            expect(candidates, lambda v: v and "天启" in v, "Rime 候选含天启")
            ui.keyboard_text_tap("天启", "#candidates .candidate")
            expect(lambda: ui.sev("document.getElementById('testInput').value"),
                   lambda v: v == "天启", "Rime 上屏")
        clear()
    native("setPinyinEngine", "feelime")
    expect(backend, lambda v: v == "feelime", "切换自研")
    ranked("天气")
    with tempfile.TemporaryDirectory() as directory:
        source = Path(directory) / "backup.json"
        target = Path(directory) / "selection.json"
        source.write_bytes(export(cleanup, full=True))
        tool = Path(__file__).resolve().parents[2] / "migrate-rime-selections.py"
        subprocess.run([sys.executable, str(tool), str(source), str(target), "--schemes",
                        "pinyin", "t9", "ziranma", "flypy", "sogou", "ziguang"], check=True)
        entries = dict(json.loads(target.read_text())["entries"])
        check("pinyin|tianqi|天启" in entries and "t9|842674|天启" in entries, "生成全拼和九宫格记录")
        check("ziranma_double_pinyin|tmqi|天启" in entries, "提取双拼词库")
        for label in ("migration", "repeat"):
            ui.sev('document.getElementById("backupNote").textContent=""; true')
            document(cleanup, "openBackupDocument", label, target.read_text())
            wait_status("import")
            ranked("天启")
            check(backend() == "feelime", "保留本机引擎设置")
        mode("t9")
        tap_code("842674")
        first("天启")
        clear()
        for name, code in [("ziranma", "tmqi"), ("flypy", "tmqi"), ("sogou", "tmqi"), ("ziguang", "tfqi")]:
            native("setDoublePinyinScheme", name)
            expect(lambda: ui.sev("lastState.dpScheme"), lambda value: value == name, "双拼方案")
            mode("double-pinyin")
            tap_code(code)
            first("天启")
            clear()
        with sqlite3.connect(":memory:") as db:
            db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
            saved = dict(db.execute("SELECT entry,score FROM selections"))
            check(saved == {k: int(v) for k, v in entries.items()}, "重复导入不累加权重")


def run():
    check(d.SERIAL.startswith("emulator-") and os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1",
          "仅限临时模拟器")
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original, "读取系统输入法")
    with ExitStack() as cleanup:
        cleanup.callback(restore_ime, original)
        d.shell("ime set " + shlex.quote(d.IME_SVC))
        check(ui.launch_settings(False), "启动设置")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(),
              "键盘版本")
        previous = {}
        if d.shell(f"run-as {d.PKG} test -e no_backup/feelime-selections.db && echo present").strip() == "present":
            with sqlite3.connect(":memory:") as db:
                db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
                previous = dict(db.execute("SELECT entry,score FROM selections"))
                check(not previous or "--privacy" in sys.argv or
                      ("--undo" in sys.argv and set(previous) == {"pinyin|tianqi|天启"}), "检查历史学习记录")
        native("setHwkbForm", "full")
        native("selectKeyboard", "pinyin")
        if "--undo" in sys.argv:
            if previous:
                restore(cleanup, "undo", {"feelime": []})
            undo_learning()
            return
        if "--privacy" in sys.argv:
            privacy(cleanup, previous)
            return
        if "--migration" in sys.argv:
            migration(cleanup)
            return
        native("setPinyinEngine", "feelime")
        expect(backend, lambda v: v == "feelime", "启用自研引擎")
        mode("pinyin")
        for _ in range(2):
            clear()
            tap_code("tianqi")
            first("天气")
            expect(candidates, lambda v: "天启" in v, "可选择天启")
            ui.keyboard_text_tap("天启", "#candidates .candidate")
            expect(lambda: ui.sev("document.getElementById('testInput').value"),
                   lambda v: v == "天启", "已上屏")
        clear()
        ranked("天启")
        saved = export(cleanup)
        check(len(saved) == 1 and saved[0][0] == "pinyin|tianqi|天启" and int(saved[0][1]) & 0xffffffff == 2048,
              "备份保留两次选词")
        restore(cleanup, "empty", {"feelime": []})
        ranked("天气")
        restore(cleanup, "recover", {"feelime": saved})
        ranked("天启")
        restore(cleanup, "legacy", {})
        ranked("天启")
        # Verify persisted contents independently of the live in-memory ranker.
        with sqlite3.connect(":memory:") as db:
            db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
            check(db.execute("SELECT entry,score FROM selections").fetchall() == [(saved[0][0], int(saved[0][1]))],
                  "数据库保留原有日期和权重")


if __name__ == "__main__":
    if "--isolated" in sys.argv:
        check("--migration" not in sys.argv, "迁移测试需要双引擎包")
        run_isolated(run)
    else:
        run()
