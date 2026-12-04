#!/usr/bin/env python3
"""域级验证证据账本：record（run-all.sh 每段跑绿后追加）+ check（发版入口判定）。

按 gate-trigger-map.json 的触发面判定每段证据对目标 commit 是否仍有效：
  FRESH       存在祖先 PASS 记录且 C0..C 的 diff 不触发该段失效面
  STALE       diff 触发失效面（或没有祖先 PASS）→ 发版前必须补跑
  WEEKLY_DUE  设备段距上次 PASS 超 weekly_days → 周回归逾期，发版前补跑

关键特性（2026-12 CI 重构）：
  1. 双 bump 豁免：发版 commit 只修改 app/build.gradle.kts（versionCode/versionName）、
     assets/keyboard/VERSION、keyboard.js / keyboard.legacy.js 的 KEYBOARD_VERSION 行时，
     不再烧毁已有门禁证据。
  2. Kotlin 模块精细路由：scoped_java_rules 命中的独立子模块仅失效对应域段；
     未命中的核心/新增 app/src/main/java/** 文件自动保守兜底为全局失效。
  3. 并发安全记账：record 写入加 fcntl.flock，支持多模拟器并行跑全量。

用法：
  gate-evidence.py record --label "4-core-input" --result PASS \
      --git-sha <sha> [--apk-sha <sha>] [--dur 180]
  gate-evidence.py check [--for-ref HEAD] [--json]
      退出码：0=READY（全部段 FRESH）；4=NOT-READY（stdout 列出须补跑段）
"""
import argparse
import datetime as dt
import fcntl
import fnmatch
import json
import os
import pathlib
import re
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parent.parent
LEDGER = pathlib.Path(os.environ.get(
    "FEELIME_GATE_EVIDENCE",
    os.path.expanduser("~/.config/feelime/gate-evidence.jsonl")))
TRIGGER_MAP = json.loads((HERE / "gate-trigger-map.json").read_text())

_registry = re.search(r"^SEGMENTS=\(\n(.*?)^\)",
                      (HERE / "run-all.sh").read_text(), re.M | re.S)
if _registry is None:
    raise RuntimeError("run-all.sh segment registry not found")
_specs = re.findall(r'^\s*"([^"\n]+)\|(local|device|asr)"\s*(?:#.*)?$', _registry[1], re.M)
if not _specs:
    raise RuntimeError("run-all.sh segment registry is empty")
ALL_SEGMENTS = [label for label, _ in _specs]
LOCAL_SEGMENTS = {label for label, kind in _specs if kind == "local"}


def git(*args, cwd=REPO):
    return subprocess.run(["git", *args], cwd=cwd, capture_output=True,
                          text=True, timeout=60)


def load_ledger():
    if not LEDGER.is_file():
        return []
    out = []
    for line in LEDGER.read_text().splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            out.append(json.loads(line))
        except json.JSONDecodeError:
            print(f"warning: skipping malformed ledger line: {line[:80]}",
                  file=sys.stderr)
    return out


def cmd_record(args):
    LEDGER.parent.mkdir(parents=True, exist_ok=True)
    rec = {
        "ts": dt.datetime.now().astimezone().isoformat(timespec="seconds"),
        "label": args.label,
        "result": args.result,
        "git_sha": args.git_sha or (git("rev-parse", "HEAD").stdout.strip()
                                    or "unknown"),
    }
    if args.apk_sha:
        rec["apk_sha"] = args.apk_sha
    if args.dur is not None:
        rec["dur"] = args.dur
    line = json.dumps(rec, ensure_ascii=False) + "\n"
    with LEDGER.open("a", encoding="utf-8") as f:
        fcntl.flock(f.fileno(), fcntl.LOCK_EX)
        try:
            f.write(line)
            f.flush()
        finally:
            fcntl.flock(f.fileno(), fcntl.LOCK_UN)


def is_ancestor(old, new):
    if old == new:
        return True
    r = git("merge-base", "--is-ancestor", old, new)
    if r.returncode == 0:
        return True
    if r.returncode == 1:
        t_old = git("rev-parse", f"{old}^{{tree}}")
        t_new = git("rev-parse", f"{new}^{{tree}}")
        if (t_old.returncode == 0 and t_new.returncode == 0
                and t_old.stdout.strip() == t_new.stdout.strip()):
            return True
        return False
    return None


def diff_files(old, new):
    r = git("diff", "--name-only", old, new)
    if r.returncode != 0:
        return None
    return [l for l in r.stdout.splitlines() if l]


_VER_RE = re.compile(r"^\d+\.\d+\.\d+$")
_KB_VER_LINE_RE = re.compile(
    r"^(?:const|var|let)\s+KEYBOARD_VERSION\s*=\s*['\"]\d+\.\d+\.\d+['\"];?$"
)


def diff_is_bump_only(old, new, path, kind):
    """检查指定文件的 diff 是否仅包含允许的版本号 bump 行。"""
    r = git("diff", "-U0", old, new, "--", path)
    if r.returncode != 0:
        return False
    changed = []
    for line in r.stdout.splitlines():
        if not line.startswith(("+", "-")) or line.startswith(("+++", "---")):
            continue
        body = line[1:].strip()
        if not body:
            continue
        changed.append(body)
    if not changed:
        return True
    if kind == "gradle_version":
        return all(b.startswith(("versionCode", "versionName")) for b in changed)
    if kind == "version_line":
        return all(bool(_VER_RE.match(b)) for b in changed)
    if kind == "keyboard_version_const":
        return all(bool(_KB_VER_LINE_RE.match(b)) for b in changed)
    return False


def match_any(path, patterns):
    for pat in patterns:
        if fnmatch.fnmatch(path, pat):
            return True
    return False


def scoped_java_segments(path):
    """返回独立 Kotlin 子模块对应的受影响段集合；None 表示非独立子模块（走保守全局触发）。"""
    for rule in TRIGGER_MAP.get("scoped_java_rules", []):
        if match_any(path, rule["patterns"]):
            return set(rule["segments"])
    return None


def triggers_invalidate(label, files, old_sha, new_sha):
    seg_cfg = TRIGGER_MAP["segments"].get(label)
    whitelist = TRIGGER_MAP.get("whitelist", [])
    global_triggers = TRIGGER_MAP.get("global_triggers", [])
    bump_files = TRIGGER_MAP.get("version_bump_files", {})
    # 向后兼容旧字段
    legacy_bump = TRIGGER_MAP.get("version_bump_only_file")
    if legacy_bump and legacy_bump not in bump_files:
        bump_files = {**bump_files, legacy_bump: "gradle_version"}

    for f in files:
        if match_any(f, whitelist):
            continue
        if f in bump_files:
            if diff_is_bump_only(old_sha, new_sha, f, bump_files[f]):
                continue
            # bump 文件夹带了非版本号改动：继续按正常触发规则判定
        if match_any(f, global_triggers):
            return True
        if f.startswith("app/src/main/java/"):
            scoped = scoped_java_segments(f)
            if scoped is None:
                return True  # 未分类核心/新增 Kotlin 文件：保守触发全局
            if label in scoped:
                return True
            continue
        if seg_cfg is None:
            return True
        if match_any(f, seg_cfg["triggers"]):
            return True
    return False


def latest_valid_pass(label, ref, ledger):
    recs = [r for r in ledger if r.get("label") == label
            and r.get("result") == "PASS" and r.get("git_sha")]
    recs.sort(key=lambda r: r.get("ts", ""), reverse=True)
    for rec in recs:
        anc = is_ancestor(rec["git_sha"], ref)
        if anc is False:
            continue
        if anc is None:
            return None, f"git history unreadable for {rec['git_sha'][:8]}"
        files = diff_files(rec["git_sha"], ref)
        if files is None:
            return None, "git diff unreadable"
        if not triggers_invalidate(label, files, rec["git_sha"], ref):
            return rec, None
        return None, f"diff since {rec['git_sha'][:8]} touches this segment's trigger set"
    return None, "no ancestor PASS record"


def cmd_check(args):
    ref = args.for_ref
    r = git("rev-parse", ref)
    if r.returncode != 0:
        sys.exit(f"REJECT: cannot resolve ref {ref}")
    ref_sha = r.stdout.strip()
    ledger = load_ledger()
    now = dt.datetime.now().astimezone()
    weekly = TRIGGER_MAP["weekly_days"]
    rows, must_run = [], []
    for label in ALL_SEGMENTS:
        rec, why = latest_valid_pass(label, ref_sha, ledger)
        if rec is None:
            rows.append((label, "STALE", why))
            must_run.append(label)
            continue
        age_days = None
        ts = rec.get("ts")
        if ts:
            try:
                age = now - dt.datetime.fromisoformat(ts)
                age_days = age.total_seconds() / 86400
            except ValueError:
                pass
        if label not in LOCAL_SEGMENTS and age_days is not None and age_days > weekly:
            rows.append((label, "WEEKLY_DUE",
                         f"last PASS {age_days:.1f}d ago (> {weekly}d weekly regression)"))
            must_run.append(label)
            continue
        age_txt = f"{age_days:.1f}d" if age_days is not None else "?"
        rows.append((label, "FRESH", f"pass@{rec['git_sha'][:8]} {age_txt} ago"))
    if args.json:
        print(json.dumps({
            "ref": ref_sha,
            "ready": not must_run,
            "must_run": must_run,
            "segments": [{"label": l, "status": s, "detail": d}
                         for l, s, d in rows],
        }, ensure_ascii=False, indent=2, default=str))
    else:
        for l, s, d in rows:
            print(f"{s:11s} {l:22s} {d}")
    if must_run:
        print(f"\nNOT-READY: {len(must_run)} segment(s) need a run before release:")
        print("  " + " ".join(must_run))
        sys.exit(4)
    print("\nREADY: all segments have valid evidence for release")


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)
    pr = sub.add_parser("record")
    pr.add_argument("--label", required=True)
    pr.add_argument("--result", default="PASS")
    pr.add_argument("--git-sha", default="")
    pr.add_argument("--apk-sha", default="")
    pr.add_argument("--dur", type=int, default=None)
    pr.set_defaults(fn=cmd_record)
    pc = sub.add_parser("check")
    pc.add_argument("--for-ref", default="HEAD")
    pc.add_argument("--json", action="store_true")
    pc.set_defaults(fn=cmd_check)
    args = p.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
