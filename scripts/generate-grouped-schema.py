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
import subprocess
import sys
import tempfile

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
    shutil.rmtree(work, ignore_errors=True)
    return 0 if ok else 1


def main() -> int:
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--policy", default=str(ROOT / "addons/kb14/policy.json"))
    parser.add_argument("--no-compile", action="store_true")
    args = parser.parse_args()

    policy = json.loads(pathlib.Path(args.policy).read_text(encoding="utf-8"))
    policy_id = policy["id"]
    mapping = group_map(policy)
    rule = xlit_rule(mapping)
    print(f"policy {policy_id}: reps {' '.join(sorted(set(mapping.values())))}")
    print(f"  {rule}")

    out = ADDON_DST / policy_id
    schemas_dir = out / "schemas"
    schemas_dir.mkdir(parents=True, exist_ok=True)
    layout = dict(policy["layout"])
    (out / "layout.json").write_text(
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
        schema_path.write_text(text, encoding="utf-8")
        prism_path = schemas_dir / f"{schema_id}.prism.bin"
        print(f"[{slot}] {base} -> {schema_id}")
        if not args.no_compile:
            rc = compile_schema(schema_path.name, text, prism_path, base, schema_id, mapping)
            if rc != 0:
                return rc
        manifest["schemas"].append({
            "slot": slot,
            "id": schema_id,
            "base": base,
            "schemaSha256": sha256(schema_path),
            "prismSha256": sha256(prism_path) if prism_path.is_file() else None,
            "prismBytes": prism_path.stat().st_size if prism_path.is_file() else None,
        })
    (out / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
