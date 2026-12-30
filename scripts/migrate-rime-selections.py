#!/usr/bin/env python3
"""从本人导出的 Feelime 备份提取 Rime 选词，生成仅供本机导入的学习记录。"""
import argparse
import base64
import gzip
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import unicodedata

LIMIT = 20_000
MAX_BYTES = 64 << 20
SCHEMES = {
    "pinyin": "pinyin", "t9": "t9", "ziranma": "ziranma_double_pinyin",
    "flypy": "double_pinyin_flypy", "sogou": "double_pinyin_sogou",
    "ziguang": "double_pinyin_ziguang",
}
DIGITS = str.maketrans("abcdefghijklmnopqrstuvwxyz", "22233344455566677778889999")
ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
DB_FILE = re.compile(r"CURRENT|MANIFEST-[0-9]+|[0-9]+[.](?:ldb|sst|log)")


class MigrationError(ValueError):
    """A diagnostic that does not contain the user's words or key sequences."""


def unpack(files, db, directory):
    prefix = db + ".userdb/"
    targets = {name[len(prefix):]: v for name, v in files.items() if name.startswith(prefix)}
    if not targets:
        return False
    if "CURRENT" not in targets or len(targets) > 4096:
        raise MigrationError("用户词库缺少 CURRENT 或文件过多")
    folder = directory / (db + ".userdb")
    folder.mkdir(mode=0o700)
    remaining = MAX_BYTES
    for name, value in targets.items():
        if name in ("LOG", "LOCK", "LOG.old"):
            continue
        if not DB_FILE.fullmatch(name):
            raise MigrationError("用户词库包含异常文件名")
        if isinstance(value, dict) and set(value) == {"gz"}:
            packed = base64.b64decode(value["gz"], validate=True)
            with gzip.GzipFile(fileobj=io.BytesIO(packed)) as stream:
                data = stream.read(remaining + 1)
        elif isinstance(value, str):
            data = base64.b64decode(value, validate=True)
        else:
            raise MigrationError("无效的词库文件")
        remaining -= len(data)
        if remaining < 0:
            raise MigrationError("解压后词库超过 64 MiB")
        (folder / name).write_bytes(data)
    current = (folder / "CURRENT").read_bytes()
    if not re.fullmatch(rb"MANIFEST-[0-9]+\n", current) or current[:-1].decode() not in targets:
        raise MigrationError("无效的词库清单")
    return True


def export(files, db, directory):
    if not unpack(files, db, directory):
        return
    output = directory / (db + ".txt")
    try:
        subprocess.run(["rime_dict_manager", "-e", db, output.name], cwd=directory,
                       env={**os.environ, "HOME": str(directory), "TMPDIR": str(directory)},
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True, timeout=120)
    except FileNotFoundError:
        raise MigrationError("请先安装 rime_dict_manager（Debian/Ubuntu 的 librime-bin）") from None
    with output.open(encoding="utf-8") as stream:
        for line in stream:
            if line.startswith("#"):
                continue
            fields = line.rstrip("\r\n").split("\t")
            if len(fields) != 3:
                continue
            text, code, count = fields
            if not (count.isascii() and count.isdecimal() and len(count) <= 10 and int(count) > 0):
                continue
            if not 1 <= len(text) <= 12 or not all(
                unicodedata.name(c, "").startswith(("CJK UNIFIED IDEOGRAPH-", "CJK COMPATIBILITY IDEOGRAPH-"))
                for c in text
            ):
                continue
            parts = code.split()
            if len(parts) == len(text):
                yield text, parts, int(count)


def convert(root, schemes, directory):
    if root.get("kind") != "feelime-userdata" or root.get("version") not in (1, 2):
        raise MigrationError("仅支持 Feelime v1/v2 本地备份")
    files = root.get("userdb", {}).get("rime")
    if not isinstance(files, dict):
        raise MigrationError("备份没有 Rime 用户词库")
    existing = {row[0] for row in root["userdb"].get("feelime", [])}
    if len(existing) >= LIMIT:
        raise MigrationError("备份中的 Feelime 记录已满，未生成文件。请先删除不需要的记录再导出")
    if not schemes:
        dp = root.get("settings", {}).get("feelime_engine", {}).get("dp_scheme", "ziranma")
        schemes = ["pinyin", dp if dp in SCHEMES and dp not in ("pinyin", "t9") else "ziranma"]
    table = json.loads((ASSETS / "custom-phrase-codes.json").read_text(encoding="utf-8"))
    scores = {}
    for db in ("luna_pinyin", "feelime_dp"):
        targets = [s for s in schemes if (s in ("pinyin", "t9")) == (db == "luna_pinyin")]
        if not targets:
            continue
        for word, syllables, count in export(files, db, directory):
            for scheme in targets:
                if scheme == "t9" and len(word) == 1:
                    continue
                layout = "full" if scheme in ("pinyin", "t9") else scheme
                codes = [table.get(s, {}).get(layout) for s in syllables]
                if not all(codes):
                    continue
                keys = "".join(options[0] for options in codes)
                if scheme == "t9":
                    keys = keys.translate(DIGITS)
                if not re.fullmatch("[a-z2-9;]{1,48}", keys):
                    continue
                key = f"{SCHEMES[scheme]}|{keys}|{word}"
                if key not in existing:
                    scores[key] = max(scores.get(key, 0), count)
    if not scores:
        raise MigrationError("指定方案没有可迁移的有效选词")
    day = int(time.time() // 86400)
    rows = sorted(scores.items(), key=lambda row: (row[1], row[0]))[-(LIMIT - len(existing)):]
    return {"kind": "feelime-selection-import", "version": 1,
            "entries": [[key, str((day << 32) + min(count, 32) * 1024)] for key, count in rows]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("backup", type=Path, help="自己的可信备份 JSON")
    parser.add_argument("output", type=Path, help="新的迁移文件路径，不能已存在")
    parser.add_argument("--schemes", nargs="+", choices=SCHEMES, help="默认全拼和备份选用的双拼")
    args = parser.parse_args()
    try:
        with args.backup.open("rb") as stream:
            raw = stream.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            raise MigrationError("备份超过 64 MiB")
        with tempfile.TemporaryDirectory(prefix="feelime-migration-") as temp:
            result = convert(json.loads(raw), args.schemes, Path(temp))
        with open(args.output, "x", encoding="utf-8", opener=lambda path, flags: os.open(path, flags, 0o600)) as out:
            json.dump(result, out, ensure_ascii=False, separators=(",", ":"))
        print(f"已生成 {len(result['entries'])} 条记录。文件含明文输入历史，导入后请妥善清理。")
    except MigrationError as error:
        parser.error(str(error))
    except FileExistsError:
        parser.error("目标文件已存在，请选择新文件")
    except (ValueError, TypeError, KeyError, IndexError, AttributeError, OSError, EOFError, subprocess.SubprocessError):
        parser.error("无法迁移，请检查备份、所选方案、输出路径及 rime_dict_manager 是否可用")


if __name__ == "__main__":
    main()
