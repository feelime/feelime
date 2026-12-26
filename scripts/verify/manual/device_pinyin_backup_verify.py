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
    backend, candidates, check, clear, d, expect, first, mode, native, restore_ime, tap_code, ui,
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
    expect(lambda: d.shell("dumpsys window | grep -m1 mCurrentFocus"),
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
        if d.shell(f"run-as {d.PKG} test -e no_backup/feelime-selections.db && echo present").strip() == "present":
            with sqlite3.connect(":memory:") as db:
                db.deserialize(d.adb("exec-out", "run-as", d.PKG, "cat", "no_backup/feelime-selections.db"))
                check(not db.execute("SELECT 1 FROM selections LIMIT 1").fetchone(), "无历史学习记录")
        native("setHwkbForm", "full")
        native("selectKeyboard", "pinyin")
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
    run()
