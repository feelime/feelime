#!/usr/bin/env python3
"""Generate 14-key grouped-key schemas from a loadable keyboard policy.

The policy (addons/<id>/policy.json) describes the key rows as groups of
letters, e.g. "qw" means one physical key that emits its representative
`q`; the engine schema maps every group member to that representative with
a single trailing `xlit` rule, so `qd` reaches both `qiang` (original `qd`)
and `wen` (original `wf`) — the T9-style ambiguous-key projection, without
T9's protect cascade (the keyboard never emits exact letters inside a
composition).

Output (app/src/main/assets/keyboard-addons/<id>/):
  layout.json                       runtime policy, no schema payload
  manifest.json                     table hash + per-schema hashes
  schemas/<schema_id>.schema.yaml
  schemas/<schema_id>.prism.bin

Prism compilation needs a scene whose luna_pinyin.table.bin matches the
shipped one (same rule as generate-t9-schema.py):

  FEELIME_GROUPED_DEPLOYER=~/tmp/.../rime_deployer \
  FEELIME_GROUPED_SHARED=~/tmp/.../rime-data \
  scripts/generate-grouped-schema.py --policy addons/kb14/policy.json

Usage:
  scripts/generate-grouped-schema.py --policy <policy.json> [--no-compile]
"""
import hashlib
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
RIME = ROOT / "app/src/main/assets/engine-data/rime"
TABLE_SHIPPED = RIME / "luna_pinyin.table.bin"
ADDON_DST = ROOT / "app/src/main/assets/keyboard-addons"

DEPLOYER = pathlib.Path(os.environ.get(
    "FEELIME_GROUPED_DEPLOYER",
    str(pathlib.Path.home() / "tmp/feelime-native-work-103d/build/rime-host/librime/bin/rime_deployer")))
_shared_env = os.environ.get("FEELIME_GROUPED_SHARED")
SHARED = pathlib.Path(_shared_env) if _shared_env else None


def sha256(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def expected_products(policy: dict, with_manifest: bool) -> set[str]:
    """本策略的精确产物清单（相对路径）。整目录替换只允许删这些。"""
    names = {"layout.json"}
    if with_manifest:
        names.add("manifest.json")
    for spec in policy["schemas"].values():
        schema_id = spec["id"]
        names.add(f"schemas/{schema_id}.schema.yaml")
        if with_manifest:
            names.add(f"schemas/{schema_id}.prism.bin")
    return names


def product_tree_problem(root: pathlib.Path, expected: set[str]) -> str | None:
    """返回 root 里第一个「不是本策略产物」的条目；全是产物则 None。
    按精确相对路径核对：只允许 root + schemas/ 两层，叶子必须是普通文件，
    符号链接/FIFO/设备文件一律视为异物。扫描出错也按异物处理——rglob
    会静默跳过不可读目录，这里不能把「没看见」当成「没有」。"""
    try:
        root_st = root.lstat()
    except OSError as error:
        return f"cannot stat {root}: {error}"
    if stat.S_ISLNK(root_st.st_mode):
        return f"symlink root {root}"
    if not stat.S_ISDIR(root_st.st_mode):
        return f"not a directory {root}"

    def scan(dir_path: pathlib.Path, prefix: str) -> str | None:
        try:
            entries = list(os.scandir(dir_path))
        except OSError as error:
            return f"cannot list {prefix or '.'}: {error}"
        for entry in entries:
            rel = f"{prefix}{entry.name}"
            try:
                st = entry.stat(follow_symlinks=False)
            except OSError as error:
                return f"cannot stat {rel}: {error}"
            if stat.S_ISDIR(st.st_mode):
                if rel != "schemas":
                    return f"unexpected directory {rel}"
                problem = scan(pathlib.Path(entry.path), rel + "/")
                if problem:
                    return problem
            elif not stat.S_ISREG(st.st_mode):
                return f"unexpected entry {rel}"
            elif rel not in expected:
                return f"unexpected path {rel}"
        return None

    return scan(root, "")


def discard_products(root: pathlib.Path, expected: set[str]) -> None:
    """只删除已核准的产物，再 rmdir 空目录。复核之后才出现的新文件会让
    rmdir 失败并保留现场——不能为了清一个备份把清单外的东西删掉。
    全程用目录 fd + O_NOFOLLOW 定位：中间目录被替换成符号链接时不会
    顺着链接删到外部目录。"""
    root = root.absolute()
    root_names = sorted(rel for rel in expected if "/" not in rel)
    schema_names = sorted(rel.split("/", 1)[1] for rel in expected if "/" in rel)
    parent_fd = os.open(str(root.parent), os.O_RDONLY | os.O_DIRECTORY)
    try:
        try:
            root_fd = os.open(root.name,
                              os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                              dir_fd=parent_fd)
        except OSError as error:
            raise SystemExit(f"refusing to clean {root}: {error}")
        try:
            for name in root_names:
                try:
                    os.unlink(name, dir_fd=root_fd)
                except FileNotFoundError:
                    pass
            try:
                schemas_fd = os.open("schemas",
                                     os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                                     dir_fd=root_fd)
            except FileNotFoundError:
                schemas_fd = None
            except OSError as error:
                raise SystemExit(f"refusing to clean {root}: schemas: {error}")
            if schemas_fd is not None:
                try:
                    for name in schema_names:
                        try:
                            os.unlink(name, dir_fd=schemas_fd)
                        except FileNotFoundError:
                            pass
                finally:
                    os.close(schemas_fd)
                # 非空会抛错留现场；被换成空目录时只删掉那个空目录，不会
                # 碰到任何文件内容。
                os.rmdir("schemas", dir_fd=root_fd)
        finally:
            os.close(root_fd)
        os.rmdir(root.name, dir_fd=parent_fd)
    finally:
        os.close(parent_fd)


def group_map(policy: dict) -> dict:
    """letter -> representative, derived from the row groups."""
    mapping = {}
    for row in policy["layout"]["rows"]:
        for group in row["keys"]:
            rep = group[0]
            for letter in group:
                if letter in mapping and mapping[letter] != rep:
                    raise SystemExit(f"letter {letter!r} in two groups with different reps")
                mapping[letter] = rep
    missing = [c for c in "abcdefghijklmnopqrstuvwxyz" if c not in mapping]
    if missing:
        raise SystemExit(f"policy does not cover letters: {''.join(missing)}")
    return mapping


def xlit_rule(mapping: dict) -> str:
    source = "abcdefghijklmnopqrstuvwxyz"
    target = "".join(mapping[c] for c in source)
    if len(target) != len(source):
        raise SystemExit("xlit target length mismatch")
    return f"xlit/{source}/{target}/"


def _block_range(lines: list, header: str) -> tuple:
    """Return (start, end) line indexes of a top-level YAML block."""
    try:
        start = next(i for i, line in enumerate(lines) if line == header)
    except StopIteration:
        raise SystemExit(f"missing top-level block: {header}")
    end = len(lines)
    for i in range(start + 1, len(lines)):
        line = lines[i]
        if line.strip() and not line.startswith(" "):
            end = i
            break
    return start, end


def append_algebra(text: str, rule: str) -> str:
    lines = text.splitlines()
    try:
        speller = lines.index("speller:")
    except ValueError:
        raise SystemExit("schema has no speller block")
    try:
        algebra = next(i for i in range(speller, len(lines)) if lines[i] == "  algebra:")
    except StopIteration:
        raise SystemExit("schema has no speller/algebra block")
    last = algebra
    for i in range(algebra + 1, len(lines)):
        if lines[i].startswith("    - "):
            last = i
        elif lines[i].strip() and not lines[i].startswith("    "):
            break
    lines.insert(last + 1, f'    - "{rule}"')
    return "\n".join(lines) + ("\n" if text.endswith("\n") else "")


def rewrite_translator(text: str, schema_id: str) -> str:
    lines = text.splitlines()
    start, end = _block_range(lines, "translator:")
    prism_at = next(
        (i for i in range(start + 1, end) if lines[i].lstrip().startswith("prism:")),
        None,
    )
    if prism_at is not None:
        lines[prism_at] = f"  prism: {schema_id}"
        return "\n".join(lines) + ("\n" if text.endswith("\n") else "")
    dictionary_at = next(
        (i for i in range(start + 1, end) if lines[i].strip() == "dictionary: luna_pinyin"),
        None,
    )
    if dictionary_at is None:
        raise SystemExit("translator has neither a prism line nor dictionary: luna_pinyin")
    lines.insert(dictionary_at + 1, f"  prism: {schema_id}")
    return "\n".join(lines) + ("\n" if text.endswith("\n") else "")


def rewrite_schema_id(text: str, schema_id: str) -> str:
    """schema_id 在 `schema:` 块内（2 空格缩进），不是顶层键。"""
    lines = text.splitlines()
    start, end = _block_range(lines, "schema:")
    for i in range(start + 1, end):
        if lines[i].strip().startswith("schema_id:"):
            lines[i] = f"  schema_id: {schema_id}"
            return "\n".join(lines) + ("\n" if text.endswith("\n") else "")
    lines.insert(start + 1, f"  schema_id: {schema_id}")
    return "\n".join(lines) + ("\n" if text.endswith("\n") else "")


def parse_prism_dump(path: pathlib.Path) -> dict:
    """prism.txt：首列只在每组第一行有拼写，后续同组行首列为空。"""
    result = {}
    current = None
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        cells = line.split("\t")
        if len(cells) < 2:
            continue
        spelling, syllable = cells[0], cells[1]
        if spelling:
            current = spelling
        if current is None:
            continue
        result.setdefault(current, set()).add(syllable)
    return result


def validate_projection(base: str, schema_id: str, build: pathlib.Path, mapping: dict) -> bool:
    """映射全集：把基底 prism 的拼写按分组逐字符投影，与新产品逐项比对。"""
    base_dump = RIME / f"{base}.prism.txt"
    built_dump = build / f"{schema_id}.prism.txt"
    if not base_dump.is_file() or not built_dump.is_file():
        print(f"mapping check skipped: missing {base_dump.name} or {built_dump.name}",
              file=sys.stderr)
        return False
    expected = {}
    for spelling, syllables in parse_prism_dump(base_dump).items():
        projected = "".join(mapping.get(c, c) for c in spelling)
        expected.setdefault(projected, set()).update(syllables)
    actual = parse_prism_dump(built_dump)
    missing = {k: v - actual.get(k, set()) for k, v in expected.items()}
    extra = {k: v - expected.get(k, set()) for k, v in actual.items()}
    missing = {k: v for k, v in missing.items() if v}
    extra = {k: v for k, v in extra.items() if v}
    if missing or extra:
        for key in sorted(missing)[:5]:
            print(f"  mapping missing {key}: {sorted(missing[key])}", file=sys.stderr)
        for key in sorted(extra)[:5]:
            print(f"  mapping extra {key}: {sorted(extra[key])}", file=sys.stderr)
        print(f"mapping check FAILED: {len(missing)} missing keys, {len(extra)} extra",
              file=sys.stderr)
        return False
    print(f"  mapping ok: {len(expected)} key strings, {sum(len(v) for v in expected.values())} syllable refs")
    return True


def check_cases(schema_id: str, build: pathlib.Path, cases: dict) -> bool:
    actual = parse_prism_dump(build / f"{schema_id}.prism.txt")
    ok = True
    for spelling, want in cases.items():
        got = actual.get(spelling, set())
        if not set(want).issubset(got):
            print(f"  case FAILED {spelling}: want {sorted(want)}, got {sorted(got)}",
                  file=sys.stderr)
            ok = False
    if ok:
        print(f"  cases ok: {', '.join(f'{k}->{len(v)}' for k, v in cases.items())}")
    return ok


def table_paired(build: pathlib.Path) -> bool:
    built = build / "luna_pinyin.table.bin"
    if not built.is_file():
        print(f"pairing: {built} missing (deployer built no table)", file=sys.stderr)
        return False
    if built.read_bytes() != TABLE_SHIPPED.read_bytes():
        print(
            "pairing FAILED: deployer table differs from shipped luna_pinyin.table.bin "
            "— FEELIME_GROUPED_SHARED is not the scene that built the shipped "
            "dictionary; prism syllable ids would silently drift.",
            file=sys.stderr)
        return False
    return True


CASES = {
    "luna_pinyin": {
        "bu": ["bi", "bu", "ni", "nu"],
        "qeb": ["wen"], "quabg": ["qiang"],
        "abg": ["ang"], "ebg": ["eng"], "jubdubg": ["junding"],
    },
    "ziranma_double_pinyin": {
        "bu": ["bi", "bu", "ni", "nu"],
        "qd": ["qiang", "wen"], "qq": ["qiu", "qia"],
        "jubdt": ["junding"],  # jundy 投影：j u b d t
    },
    "double_pinyin_flypy": {"bu": ["bi", "bu", "ni", "nu"]},
    "double_pinyin_sogou": {"bu": ["bi", "bu", "ni", "nu"]},
    "double_pinyin_ziguang": {"bu": ["bi", "bu", "ni", "nu"]},
}


def compile_schema(schema_name: str, schema_text: str, prism_out: pathlib.Path,
                   base: str, schema_id: str, mapping: dict) -> int:
    if SHARED is None:
        print("FEELIME_GROUPED_SHARED is required for compilation", file=sys.stderr)
        return 1
    if not DEPLOYER.exists():
        print(f"deployer missing: {DEPLOYER}", file=sys.stderr)
        return 1
    work = pathlib.Path(tempfile.mkdtemp(prefix="kb-grouped-"))
    try:
        (work / "build").mkdir()
        (work / schema_name).write_text(schema_text, encoding="utf-8")
        r = subprocess.run(
            [str(DEPLOYER), "--compile", schema_name, ".", str(SHARED), "build"],
            cwd=work, capture_output=True, text=True, timeout=1200)
        built = work / "build" / schema_name.replace(".schema.yaml", ".prism.bin")
        ok = r.returncode == 0 and built.is_file() and table_paired(work / "build")
        if ok:
            ok = validate_projection(base, schema_id, work / "build", mapping)
        if ok:
            ok = check_cases(schema_id, work / "build", CASES[base])
        if not ok:
            print(f"compile failed rc={r.returncode}\n{r.stdout[-600:]}\n{r.stderr[-600:]}",
                  file=sys.stderr)
        else:
            prism_out.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(built, prism_out)
            print(f"  prism {prism_out.name} = {prism_out.stat().st_size} bytes")
    finally:
        shutil.rmtree(work, ignore_errors=True)
    return 0 if ok else 1


def main() -> int:
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--policy", default=str(ROOT / "addons/kb14/policy.json"))
    parser.add_argument("--out", help="output dir (default: assets/keyboard-addons/<id>)")
    parser.add_argument(
        "--no-compile", action="store_true",
        help="generate schemas only into a preview dir (never touches the "
             "shipped add-on; a manifest with old prisms must not be published)")
    args = parser.parse_args()

    policy = json.loads(pathlib.Path(args.policy).read_text(encoding="utf-8"))
    policy_id = policy["id"]
    # 策略 id/schema id 直接参与输出路径拼接：必须是单段安全文件名，
    # 否则 --policy 里的 "../" 能把产物写到资产树之外。
    import re
    safe = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}")
    names = [policy_id] + list(policy["schemas"].keys()) + [
        spec["id"] for spec in policy["schemas"].values()
    ]
    for name in names:
        if not isinstance(name, str) or not safe.fullmatch(name):
            raise SystemExit(f"unsafe policy/schema id: {name!r}")
    mapping = group_map(policy)
    rule = xlit_rule(mapping)
    print(f"policy {policy_id}: reps {' '.join(sorted(set(mapping.values())))}")
    print(f"  {rule}")

    if args.no_compile:
        # 草稿只落 preview 目录：正式产物必须「全部编译 + table 配对 +
        # 投影校验」后一次写出。--out 指向正式资产树也不行——那会把新
        # YAML 和旧 prism 混登记，manifest 哈希还全部“正确”。
        if args.out:
            print("--no-compile cannot be combined with --out "
                  "(preview drafts never publish manifests)", file=sys.stderr)
            return 2
        out = ROOT / "addons" / policy_id / "preview"
        print(f"[preview] --no-compile writes only {out}")
    else:
        out = pathlib.Path(args.out) if args.out else ADDON_DST / policy_id
        print(f"[publish] {out}")

    # 发布是整目录替换（只删本策略产物）：目标里只允许上一轮产物
    # （layout/manifest/schemas 下的 yaml+prism），且绝不能包含本次
    # 读取的策略源——否则 --out 指向 addons/kb14 会把 policy.json 删掉。
    expected = expected_products(policy, with_manifest=not args.no_compile)
    # 先规范化路径再检查：missing/../existing 这类路径在父目录创建后可能
    # 指向别的目录，检查、加锁与发布必须用同一个规范路径。
    if out.is_symlink():
        raise SystemExit(f"refusing to replace {out}: symlink")
    out = out.resolve()
    policy_path = pathlib.Path(args.policy).resolve()
    if policy_path.is_relative_to(out):
        raise SystemExit(f"refusing to replace {out}: it contains the policy source")
    out.parent.mkdir(parents=True, exist_ok=True)
    # 同一输出目标的生成串行化：锁施加在父目录 fd 上（不落锁文件、不依赖
    # TMPDIR 配置），整目录替换（移走→发布→删备份）不能被另一个进程穿插。
    import fcntl
    lock_fd = os.open(str(out.parent), os.O_RDONLY)
    work = None
    try:
        fcntl.flock(lock_fd, fcntl.LOCK_EX)
        if out.exists():
            if out.is_symlink() or not out.is_dir():
                raise SystemExit(f"refusing to replace {out}: not a directory")
            problem = product_tree_problem(out, expected)
            if problem:
                raise SystemExit(f"refusing to replace {out}: {problem}")
        # 同文件系统内先组装整套产物：任何一个槽位失败/校验不过都直接放弃，
        # 正式目录一个字节都不动（旧版本继续可用）。
        work = pathlib.Path(tempfile.mkdtemp(prefix=f".{policy_id}-build-", dir=out.parent))
        schemas_dir = work / "schemas"
        schemas_dir.mkdir(parents=True)
        layout = dict(policy["layout"])
        (work / "layout.json").write_text(
            json.dumps({
                "formatVersion": policy["formatVersion"],
                "id": policy_id,
                "name": policy.get("name"),
                "version": policy["version"],
                "modes": policy.get("modes", []),
                "rows": layout["rows"],
                "schemas": {k: v["id"] for k, v in policy["schemas"].items()},
            }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

        manifest = {
            "formatVersion": 1,
            "id": policy_id,
            "version": policy["version"],
            "tableSha256": sha256(TABLE_SHIPPED),
            "schemas": [],
        }
        for slot, spec in policy["schemas"].items():
            base, schema_id = spec["base"], spec["id"]
            src = RIME / f"{base}.schema.yaml"
            text = src.read_text(encoding="utf-8")
            if rule in text:
                raise SystemExit(f"unexpected: rule already present in {base}")
            text = append_algebra(text, rule)
            text = rewrite_schema_id(text, schema_id)
            text = rewrite_translator(text, schema_id)
            schema_path = schemas_dir / f"{schema_id}.schema.yaml"
            prism_path = schemas_dir / f"{schema_id}.prism.bin"
            print(f"[{slot}] {base} -> {schema_id}")
            if not args.no_compile:
                rc = compile_schema(f"{schema_id}.schema.yaml", text, prism_path,
                                    base, schema_id, mapping)
                if rc != 0:
                    return rc
            schema_path.write_text(text, encoding="utf-8")
            manifest["schemas"].append({
                "slot": slot,
                "id": schema_id,
                "base": base,
                "schemaSha256": sha256(schema_path),
                "prismSha256": sha256(prism_path) if prism_path.is_file() else None,
                "prismBytes": prism_path.stat().st_size if prism_path.is_file() else None,
            })
        if not args.no_compile:
            # preview 没有 prism，写 manifest 只会登记空哈希；正式产物
            # 全部校验通过后，manifest 从工作目录的实际字节生成。
            (work / "manifest.json").write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        # 整套切换：旧目录先挪开，工作目录就位后再清理。交接区用
        # try/BaseException 包住：Ctrl-C、复核异常等任何失败都把旧目录
        # 放回原位（不能因为一次生成失败让随包资产凭空消失）。
        backup = out.with_name(
            f".{out.name}.old-{time.time_ns()}-{os.getpid()}")
        if os.path.lexists(backup):
            raise SystemExit(f"refusing to replace {out}: backup {backup} exists")
        moved = False
        try:
            if out.exists():
                # 先置位再 rename：rename 成功与赋值之间若收到 Ctrl-C，
                # 标志位必须已经是 True，还原逻辑才会执行。
                moved = True
                out.rename(backup)
                # 复核在切换时再做一次：编译期间新增的非产物文件不能
                # 跟着整目录替换被删掉。
                problem = product_tree_problem(backup, expected)
                if problem:
                    raise SystemExit(
                        f"refusing to replace {out}: {problem} appeared during generation")
            work.rename(out)
        except BaseException:
            if moved and not os.path.lexists(out) and os.path.lexists(backup):
                backup.rename(out)
            raise
        work = None  # 已改名为 out，finally 不能再清理
        if os.path.lexists(backup):
            discard_products(backup, expected)
    finally:
        if work is not None and work.exists():
            shutil.rmtree(work, ignore_errors=True)
        os.close(lock_fd)
    print(f"wrote {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
