"""Test slot activation or --documents imports on a disposable AVD under the device lock."""
import base64
import hashlib
import json
import os
import re
import shlex
import sys
import tempfile
import time
import zipfile
from contextlib import ExitStack
from pathlib import Path

from device_pinyin_engine_verify import (
    backend, candidates, check, clear, commit, composition, current_keyboard, d, expect, first, mode,
    native, restore_ime, restore_pref, run_isolated, switch, tap_code, ui,
)


SHAPE = "霏灵\tabcd\t20\n飞\tfei\t8\n"
REPLACEMENT = "非零\tabcd\t20\n"
RIME_SOURCE = "飞灵\tabcd\t20\n飞\tfei\t8\n"


def document(cleanup, method, label, text):
    ui.sev("document.activeElement?.blur(); true")
    name = f"/sdcard/Download/{label[0]}{os.getpid()}"
    if isinstance(text, Path):
        name += ".zip"
        d.adb("push", str(text), name)
        check(d.shell("stat -c %s " + name).strip() == str(text.stat().st_size), "上传完整词库")
    else:
        name += ".txt"
        payload = base64.b64encode(text.encode()).decode()
        check(d.shell(f"set -C; echo {payload} | base64 -d > {name} && echo OK").strip() == "OK", "准备 " + name)
    cleanup.callback(d.shell, "rm -f " + shlex.quote(name))
    d.shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://" + name)
    native(method)
    expect(lambda: d.shell("dumpsys activity activities | grep -m1 topResumedActivity"),
           lambda v: "documentsui" in v, "系统文件选择器已打开", timeout=15)
    jar = shlex.quote(os.environ["FEELIME_UI_DUMP_JAR"])
    output = d.shell(f"uiautomator runtest {jar} -c com.feelime.verify.uidump.PickDocumentTest#testPickFile "
                     f"-e filename {os.path.basename(name)}", timeout=45)
    point = re.search(r"fileCenter=(\d+),(\d+)", output)
    if not point:
        raise AssertionError(output)
    started = time.monotonic()
    d.tap(int(point[1]), int(point[2]), wait=1)
    expect(lambda: d.shell("dumpsys activity activities | grep -m1 topResumedActivity"),
           lambda v: d.PKG in v, "选中文件 " + label)
    return started


def extra_tables(cleanup):
    document(cleanup, "openDictDocument", "phrase", "霏灵试词\tfeilingshici\n")
    expect(lambda: ui.sev("lastState.customPhrases.importedCount"), lambda v: v == 1, "追加词库")
    mode("pinyin")
    tap_code("feilingshici")
    first("霏灵试词")
    commit("霏灵试词")
    native("clearImportedDict")
    expect(lambda: ui.sev("lastState.customPhrases.importedCount"), lambda v: v == 0, "清空追加词库")
    shape_tables(cleanup)


def shape_tables(cleanup):
    def compiled():
        return d.shell(f"run-as {d.PKG} ls files/rime-user/build/flypy.table.bin "
                       "files/rime-user/build/flypy.prism.bin 2>/dev/null || true").strip()

    check(not compiled(), "初始无 Rime 音形产物")
    document(cleanup, "openFlypyDocument", "shape", SHAPE)
    expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), bool, "音形码表启用", timeout=90)
    check(not compiled(), "自研导入不编译 Rime 音形")

    def shape_word(word):
        mode("flypy")
        tap_code("abcd")
        expect(lambda: ui.sev("document.getElementById('testInput').value"),
               lambda v: v == word, backend() + " 四码上屏")
        mode("pinyin")

    shape_word("霏灵")
    if "--isolated" in sys.argv:
        native("clearFlypy")
        expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), lambda v: v is False, "移除音形")
        check(not compiled(), "音形全程未编译 Rime 文件")
        return
    for word in ("霏灵", "非零"):
        if word == "非零":
            document(cleanup, "openFlypyDocument", "replacement", REPLACEMENT)
            expect(lambda: ui.sev("lastState.baseDict.flypy.name"), lambda v: v and v.startswith("r"),
                   "自研替换已有音形表")
            shape_word(word)
            sha = hashlib.sha256(REPLACEMENT.encode()).hexdigest()
            code_table = d.shell(f"run-as {d.PKG} cat files/rime-flypy-source/{sha}.yaml")
            check(code_table.split("...\n")[-1].strip() == REPLACEMENT.strip(), "单条音形源表未改写")
        ui.sev("document.getElementById('flypyNote').textContent=''; true")
        native("setPinyinEngine", "rime")
        result = expect(lambda: ui.sev("""(() => {
            const message = document.getElementById('flypyNote').textContent;
            return lastState.pinyinEngine === 'rime' ? 'rime' : !lastState.baseDict.building && message;
        })()"""), bool, "音形编译结束", timeout=100)
        check(result == "rime", "补编成功后切回 Rime " + result)
        check(len(compiled().splitlines()) == 2, "Rime 表与拼写索引齐全")
        shape_word(word)
        if word == "霏灵":
            # Force a write failure when staging the replacement source.
            # The package and the AVD are both disposable.
            blocker = "files/rime-flypy-source/source.tmp"
            check(d.shell(f"run-as {d.PKG} mkdir {blocker} && echo OK").strip() == "OK", "制造写入失败")
            document(cleanup, "openFlypyDocument", "failed", "错误\tabcd\t50\n")
            expect(lambda: d.shell(f"run-as {d.PKG} ls -d {blocker} 2>/dev/null || echo gone").strip(),
                   lambda v: v == "gone", "已清理失败的源表写入", timeout=30)
            expect(lambda: ui.sev("lastState.baseDict"), lambda v: v and not v.get("building")
                   and v.get("flypy", {}).get("installed"), "保留旧音形索引")
            check(len(compiled().splitlines()) == 2, "旧产物仍可用")
            shape_word(word)
            document(cleanup, "openFlypyDocument", "direct", RIME_SOURCE)
            expect(lambda: ui.sev("lastState.baseDict.flypy.name"), lambda v: v and v.startswith("d"),
                   "Rime 直接替换音形表", timeout=90)
            word = "飞灵"
            shape_word(word)
        native("setPinyinEngine", "feelime")
        expect(backend, lambda v: v == "feelime", "切回自研")
        shape_word(word)
    if "--shape" in sys.argv:
        # The restored userdb excludes build/. Recreate the local table after
        # the swap, even though this preference bypasses the engine picker.
        def inode():
            return d.shell(f"run-as {d.PKG} stat -c %i files/rime-user/build/flypy.table.bin 2>/dev/null").strip()

        old = inode()
        check(old.isdigit(), "记录恢复前索引")
        payload = json.dumps(dict(kind="feelime-userdata", version=2, userdb={"rime": {}},
                                  settings={"feelime_engine": {"full_pinyin_engine": "rime"}}))
        document(cleanup, "openBackupDocument", "backup", payload)
        expect(backend, lambda v: v == "rime", "备份恢复 Rime 偏好")
        expect(inode, lambda v: v and v.isdigit() and v != old, "换入用户词库后重建音形索引", timeout=45)
        shape_word("非零")
        native("setPinyinEngine", "feelime")
        expect(backend, lambda v: v == "feelime", "恢复后切回自研")
    native("clearFlypy")
    expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), lambda v: v is False, "恢复音形配置")
    check(not compiled(), "移除音形清理编译文件")


def deferred_fuzzy(app):
    original = ui.sev("lastState.fuzzyPinyinMask")
    check(isinstance(original, int), "读取模糊音")
    mask = 1 if original != 1 else 2
    names = [f"files/rime-user/build/luna_pinyin{tag}_fuzzy_m{mask}.prism.bin" for tag in ("", "_t9")]

    def built():
        return app(" && ".join("test -s " + path for path in names) + " && echo OK || echo absent")

    with ExitStack() as cleanup:
        cleanup.callback(restore_pref, "setFuzzyPinyinMask", original, lambda: ui.sev("lastState.fuzzyPinyinMask"))
        check(built() == "absent", "未预编译目标模糊音")
        native("setFuzzyPinyinMask", mask)
        expect(lambda: ui.sev("lastState.fuzzyPinyinMask"), lambda v: v == mask, "自研启用模糊音")
        mode("pinyin")
        tap_code("feilingfei")
        first("霏灵霏")
        clear()
        check(all(app("test ! -e " + path + " && echo OK") == "OK" for path in names),
              "自研未启动全拼或九键模糊音补编")
        switch("rime")
        expect(built, lambda v: v == "OK", "切回后补编两种模糊音索引", timeout=90)
        expect(lambda: app("grep -c fuzzy_compiling_mask shared_prefs/feelime_base_dict.xml"),
               lambda v: v == "0", "模糊音编译事务已结束")
        switch("feelime")
    native("clearBaseDict")
    expect(lambda: ui.sev("lastState.baseDict.mode"), lambda v: v == "builtin", "恢复内置拼音词库")


def large_base(cleanup, app):
    directory = Path(os.environ["FEELIME_FROST_DIR"])
    archive = Path(cleanup.enter_context(tempfile.TemporaryDirectory())) / "frost.zip"
    tables = ["41448", "8105", "base", "ext", "others", "tencent"]
    digest = hashlib.sha256()
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as out:
        refs = "".join(f"  - cn_dicts/{name}\n" for name in tables)
        out.writestr("frost.dict.yaml", "---\nname: frost\nimport_tables:\n" + refs + "...\n")
        for stem in tables:
            name = stem + ".dict.yaml"
            data = (directory / name).read_bytes()
            out.writestr("cn_dicts/" + name, data)
            digest.update(name.encode())
            digest.update(data)
        # A unique high-weight word distinguishes the imported base from the bundled model.
        marker = "---\nname: verify\nversion: '1'\n...\n霏灵霏\tfei ling fei\t9000000\n".encode()
        out.writestr("verify.dict.yaml", marker)
        digest.update(b"verify.dict.yaml")
        digest.update(marker)
    slot = digest.hexdigest()[:12]
    cleanup.callback(native, "deleteBaseDictSlot", slot)
    started = document(cleanup, "openBaseDictDocument", "large", archive)
    expect(lambda: ui.sev("lastState.baseDict.activeSlot"), lambda v: v == slot, "激活百万词条 ZIP", timeout=240)
    print(f"import_seconds={time.monotonic()-started:.2f}", flush=True)
    root = "files/rime-user-dict/slots/" + slot
    index = root + "/feelime-v1.fpy"
    size = int(app("stat -c %s " + index))
    head = base64.b64decode(app("head -c 8 " + index + " | base64"))
    count = int.from_bytes(head[4:], "little")
    print(f"index_bytes={size} entries={count}", flush=True)
    check(head[:4] == b"FPY1" and count >= 990000, "完整索引")
    check(app("test ! -e files/rime-user/build/luna_pinyin.table.bin && echo OK") == "OK", "没有 Rime 基底")
    for name, marker_code, real_code in [
        ("pinyin", "feilingfei", "beiyesidingli"),
        ("double-pinyin", "fzlyfz", "bzyesidyli"),
        ("t9", "3345464334", "2349374346454"),
    ]:
        mode(name)
        for code, word in [(marker_code, "霏灵霏"), (real_code, "贝叶斯定理")]:
            tap_code(code)
            first(word)
            commit(word)
            clear()
    mode("pinyin")
    native("clearBaseDict")
    expect(lambda: ui.sev("lastState.baseDict.mode"), lambda v: v == "builtin", "恢复内置拼音词库")


def check_simplified():
    clear()
    tap_code("fa")
    first("发")
    words = candidates()
    check(words.count("发") == 1 and not {"發", "髮"}.intersection(words), "候选转简后去重")
    commit("发")
    clear()
    tap_code("qianlongnianjian")
    first("乾隆年间")
    commit("乾隆年间")
    clear()


def run():
    check(d.SERIAL.startswith("emulator-") and os.environ.get("FEELIME_VERIFY_FRESH_PROFILE") == "1",
          "仅限临时模拟器")
    original = d.shell("settings get secure default_input_method").strip()
    check("/" in original, "读取系统输入法")
    data = "---\nname: source\nversion: '1'\nsort: by_weight\n...\n霏\tfei\t5\n灵\tling\t8\n霏灵霏\tfei ling fei\t5000\n"
    # Exercise both the native beam limit (24) and the per-reading cap (32).
    tail = ["词" + chr(0x4e00 + i) for i in range(55)]
    data += "".join(f"{word}\tfei ling fei\t{100-i}\n" for i, word in enumerate(tail))
    initials = [chr(0x5100 + i) for i in range(40)]
    data += "".join(f"{word}\tling\t{100-i}\n" for i, word in enumerate(initials))
    data += "髮\tfa\t800\n發\tfa\t700\n发\tfa\t600\n乾隆年間\tqian long nian jian\t1000\n"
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
        if "--shape" in sys.argv and ui.sev("lastState.baseDict.flypy.installed"):
            expected = {hashlib.sha256(data.encode()).hexdigest() + ".yaml" for data in (SHAPE, REPLACEMENT, RIME_SOURCE)}
            check(app("ls files/rime-flypy-source") in expected, "确认仅有本专项的测试表")
            native("clearFlypy")
            expect(lambda: ui.sev("lastState.baseDict.flypy.installed"), lambda v: v is False, "清除上次测试表")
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
        if "--shape" in sys.argv or "--isolated" in sys.argv:
            native("setPinyinEngine", "feelime")
            expect(backend, lambda v: v == "feelime", "启用自研")
            mode("pinyin")
        else:
            if backend() == "feelime":
                switch("rime")
            switch("feelime")
        version = d.shell(f"run-as {d.PKG} cat files/keyboard/built-in/VERSION").strip()
        check(version == (Path(__file__).resolve().parents[3] / "app/src/main/assets/keyboard/VERSION").read_text().strip(), "键盘版本")
        ui.sev("document.activeElement?.blur(); true")
        if "--shape" in sys.argv:
            shape_tables(cleanup)
            return
        if "--large" in sys.argv:
            large_base(cleanup, app)
            return
        cleanup.callback(native, "deleteBaseDictSlot", slot)
        if documents:
            document(cleanup, "openBaseDictDocument", "base", data)
        else:
            check(app("mkdir -p files/rime-user-dict/slots && mkdir " + root + " && echo OK") == "OK", "创建测试槽")
            for name, value in [("source.dict.yaml", data), ("meta.json", json.dumps(
                    dict(name="Test", sha=sha, entries=7 + len(tail) + len(initials), installedAt=1)))]:
                payload = base64.b64encode(value.encode()).decode()
                check(app("echo " + payload + " | base64 -d > " + root + "/" + name + " && echo OK") == "OK", name)
            native("activateBaseDictSlot", slot)
        expect(lambda: ui.sev("lastState.baseDict"), lambda v: v and v.get("activeSlot") == slot
               and not v.get("building"), "从源表激活", timeout=100)
        check(app("test -s " + root + "/feelime-v1.fpy && echo OK") == "OK", "生成独立词库")
        rime = "files/rime-user/build/luna_pinyin.table.bin"
        check(app("test ! -e " + rime + " && test ! -e " + root + "/compiled && echo OK") == "OK",
              "自研激活未编译或缓存 Rime 基底")
        mode("pinyin")
        check_simplified()
        if "--base" in sys.argv:
            native("clearBaseDict")
            expect(lambda: ui.sev("lastState.baseDict.mode"), lambda v: v == "builtin", "回内置")
            native("activateBaseDictSlot", slot)
            expect(lambda: ui.sev("lastState.baseDict.activeSlot"), lambda v: v == slot, "重新启用自研槽")
            check(app("test ! -e " + rime + " && echo OK") == "OK", "重新激活仍无 Rime 基底")
            source = root + "/source.dict.yaml"
            check(app(f"mv {source} {source}.hold && echo OK") == "OK", "临时移走 Rime 编译源")
            try:
                ui.sev("document.getElementById('dictBaseNote').textContent=''; true")
                native("setPinyinEngine", "rime")
                expect(lambda: ui.sev("!lastState.baseDict.building && document.getElementById('dictBaseNote').textContent"),
                       bool, "Rime 编译失败有提示", timeout=60)
                check(backend() == "feelime" and ui.sev("lastState.baseDict.activeSlot") == slot,
                      "编译失败保留自研词库")
                mode("pinyin")
                tap_code("feilingfei")
                first("霏灵霏")
                commit("霏灵霏")
                clear()
            finally:
                check(app(f"mv {source}.hold {source} && echo OK") == "OK", "恢复编译源")
            switch("rime")
            check(app("test -s " + rime + " && echo OK") == "OK", "切回编译 Rime 基底")
            check_simplified()
            tap_code("feilingfei")
            first("霏灵霏")
            commit("霏灵霏")
            clear()
            index = root + "/feelime-v1.fpy"
            check(app(f"mv {index} {index}.hold && mv {source} {source}.hold && echo OK") == "OK",
                  "模拟缺索引且无法读取源表的旧槽")
            try:
                ui.sev("document.activeElement?.blur(); document.getElementById('dictBaseNote').textContent=''; true")
                native("setPinyinEngine", "feelime")
                expect(lambda: ui.sev("!lastState.baseDict.building && document.getElementById('dictBaseNote').textContent"),
                       bool, "旧槽预编译失败有提示", timeout=60)
                check(backend() == "rime", "预编译失败保留 Rime")
            finally:
                check(app(f"mv {source}.hold {source} && echo OK") == "OK", "恢复旧槽源表")
            native("setPinyinEngine", "feelime")
            expect(backend, lambda v: v == "feelime", "旧槽预编译后切换", timeout=60)
            check(app(f"test -s {index} && test -s {rime} && echo OK") == "OK", "进入输入框前两套索引均可用")
            switch("feelime")
            native("clearBaseDict")
            expect(lambda: ui.sev("lastState.baseDict.mode"), lambda v: v == "builtin", "恢复默认")
            switch("rime")
            tap_code("nihao")
            first("你好")
            commit("你好")
            return
        if "--cached" in sys.argv:
            switch("rime")
            check(app("test -s " + root + "/compiled/cache.properties && echo OK") == "OK", "已有 Rime 快照")
            switch("feelime")
            native("clearBaseDict")
            expect(lambda: ui.sev("lastState.baseDict.mode"), lambda v: v == "builtin", "清除活动基底")
            native("activateBaseDictSlot", slot)
            expect(lambda: ui.sev("lastState.baseDict.activeSlot"), lambda v: v == slot, "重新启用自研槽")
            check(app("test ! -e " + rime + " && echo OK") == "OK", "自研未还原 Rime 快照")
        if "--fuzzy" in sys.argv or "--cached" in sys.argv:
            deferred_fuzzy(app)
            return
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
        clear()
        tap_code("lingfei")
        items = expect(scroll, lambda v: v and initials[-1] in v, "翻到低频首字", timeout=25)
        check([w for w in items if w in initials] == initials, "首字完整、有序且无重复")
        ui.keyboard_text_tap(initials[-1], "#candidates .candidate")
        composition(initials[-1] + "fei")
        first("霏")
        commit(initials[-1] + "霏")
        clear()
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
    if "--isolated" in sys.argv:
        check(set(sys.argv[1:]) == {"--isolated", "--documents"}, "隔离测试使用系统文件选择器")
        run_isolated(run)
    else:
        run()
