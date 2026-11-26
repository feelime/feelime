#!/usr/bin/env python3
"""Generate a loadable keyboard package from a policy file.

A policy describes one keyboard: the package identity, the input mode it
binds to, the grouped key rows, and the engine variants (one per supported
double-pinyin scheme, or one for full pinyin).

package.formatVersion 1 compiles each variant against the shipped
luna_pinyin table/background scene and ships the schema/prism; formatVersion
3 ships only layout.json and lets the device generate schema/prism when the
keyboard is first selected. Both write a deterministic zip:

  manifest.json
  manifest.sig          # only when a signing key is supplied
  layout.json
  schemas/<scheme>/<schema_id>.schema.yaml    # v1 only
  schemas/<scheme>/<schema_id>.prism.bin      # v1 only

The runtime installs the same zip whether it comes from APK assets, a URL,
or a local file.

Prism compilation needs a scene whose luna_pinyin.table.bin matches the
shipped one (same rule as generate-t9-schema.py):

  FEELIME_GROUPED_DEPLOYER=~/tmp/.../rime_deployer \
  FEELIME_GROUPED_SHARED=~/tmp/.../rime-data/shared \
  scripts/generate-keyboard-addon.py --policy addons/kb14-pinyin/policy.json

Signed packages: FEELIME_KB_SIGN_KEY=<ed25519 pem> (or --sign-key).
"""
import argparse
import base64
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
RIME = ROOT / "app/src/main/assets/engine-data/rime"
TABLE_SHIPPED = RIME / "luna_pinyin.table.bin"
BUNDLED = ROOT / "app/src/main/assets/keyboard-addons/bundled"
DEFAULT_POLICIES = [
    ROOT / "addons/kb14-pinyin/policy.json",
    ROOT / "addons/kb14-doublepinyin/policy.json",
]

DEPLOYER = pathlib.Path(os.environ.get(
    "FEELIME_GROUPED_DEPLOYER",
    str(pathlib.Path.home() / "tmp/feelime-native-work-103d/build/rime-host/librime/bin/rime_deployer")))
_shared_env = os.environ.get("FEELIME_GROUPED_SHARED")
SHARED = pathlib.Path(_shared_env) if _shared_env else None
SIGN_KEY = os.environ.get("FEELIME_KB_SIGN_KEY")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256(path: pathlib.Path) -> str:
    return sha256_bytes(path.read_bytes())


def group_map(policy: dict) -> dict:
    """letter -> representative, derived from the row groups."""
    mapping = {}
    for row in policy["layout"]["rows"]:
        for group in row["keys"]:
            if not group:
                raise SystemExit("empty key group in layout")
            rep = group[0]
            for letter in group:
                if letter in mapping and mapping[letter] != rep:
                    raise SystemExit(f"letter {letter!r} in two groups with different reps")
                mapping[letter] = rep
    missing = [c for c in "abcdefghijklmnopqrstuvwxyz" if c not in mapping]
    if missing:
        raise SystemExit(f"policy does not cover letters: {''.join(missing)}")
    return mapping


def project(spelling: str, mapping: dict) -> str:
    return "".join(mapping.get(c, c) for c in spelling)


def alias_rules(base: str, mapping: dict) -> tuple[list[str], dict[str, set[str]]]:
    """Add two kinds of alias spellings without losing the original:

    - ``vv<syllable>``: the picker's exact-choice channel. Derived from a
      canonical spelling that maps to that syllable alone, so ``vvai`` is
      only 爱 even though the abbreviated spelling ``a`` fans out to the
      whole a-family.
    - ``<projected group code>``: what the 14-key face types. Rime prism
      keeps every alias -> syllable edge, so one code can fan out to all
      syllables in its group.

    Projected rules are topologically ordered so an alias never gets fed
    through another spelling's rule (the lue/lve/lce cascade), and the
    simulated prism is compared with an independent projection. A mismatch
    fails generation instead of shipping a silently broadened code.
    """
    dump = RIME / f"{base}.prism.txt"
    if not dump.is_file():
        raise SystemExit(f"missing prism dump: {dump}")
    edges = parse_prism_dump(dump)

    # Exact picker aliases: one spelling per syllable, taken from a base
    # spelling that maps to that syllable *alone*. The old rule-per-edge
    # version derived vvai from the abbreviated spelling "a" (which fans out
    # to a/ai/an/ang/ao), so picking ai still offered 啊 first and a fixed
    # segment carried the whole fan-out.
    canonical: dict[str, str] = {}
    for spelling, syllables in edges.items():
        if len(syllables) != 1:
            continue
        syllable = next(iter(syllables))
        current = canonical.get(syllable)
        if current is None or (spelling != syllable, len(spelling)) < (
            current != syllable, len(current)
        ):
            canonical[syllable] = spelling
    # a/e/o have no spelling of their own: the abbreviation rule already
    # folded them into the a-/e-/o- family keys. Take the smallest fan-out
    # available for them; the picker still offers the intended syllable,
    # it just cannot be narrowed to it alone.
    all_syllables = {syllable for syllables in edges.values() for syllable in syllables}
    fallback = {
        syllable: min(
            (spelling for spelling, syllables in edges.items() if syllable in syllables),
            key=lambda spelling: (len(edges[spelling]), len(spelling), spelling),
        )
        for syllable in all_syllables - set(canonical)
    }
    if fallback:
        print(f"  [{base}] inexact pick aliases: {sorted(fallback)}", file=sys.stderr)
    chosen = {**canonical, **fallback}
    pick_rules = sorted({
        f"derive/^{spelling}$/vv{syllable}/"
        for syllable, spelling in chosen.items()
    })
    projected = {spelling: project(spelling, mapping) for spelling in edges}
    projected = {k: v for k, v in projected.items() if v != k}

    # If proj[x] == s then s's rule must run before x's, otherwise s's
    # newly-derived state is transformed again by x's rule.
    pending = dict(projected)
    ordered: list[str] = []
    while pending:
        # s depends on projected[s] when that alias is itself a source:
        # run the alias-target's rule before the creator's rule.
        ready = sorted(s for s in pending if projected.get(s) not in pending)
        if not ready:
            raise SystemExit(
                f"{base}: projected alias cycle prevents stable ordering: "
                f"{sorted(pending)[:8]}")
        for source in ready:
            ordered.append(f"derive/^{source}$/{pending.pop(source)}/")
    rules = pick_rules + ordered

    # Independent expectation: physical code = union of syllables whose
    # own spelling projects to it; a pick alias carries exactly one syllable.
    expected: dict[str, set[str]] = {k: set(v) for k, v in edges.items()}
    for spelling, syllables in edges.items():
        expected.setdefault(project(spelling, mapping), set()).update(syllables)
    for syllable, spelling in chosen.items():
        expected.setdefault(f"vv{syllable}", set()).update(edges[spelling])

    # Rime runs the rules in file order; our topo order is the file order.
    simulated: dict[str, set[str]] = {k: set(v) for k, v in edges.items()}
    for rule in rules:
        source, target = rule[len("derive/^"):-1].split("$/", 1)
        if source in simulated:
            simulated.setdefault(target, set()).update(simulated[source])
    missing = {k: v - simulated.get(k, set()) for k, v in expected.items()}
    extra = {k: v - expected.get(k, set()) for k, v in simulated.items()}
    missing = {k: v for k, v in missing.items() if v}
    extra = {k: v for k, v in extra.items() if v}
    if missing or extra:
        for key in sorted(missing)[:5]:
            print(f"  alias missing {key}: {sorted(missing[key])}", file=sys.stderr)
        for key in sorted(extra)[:5]:
            print(f"  alias extra {key}: {sorted(extra[key])}", file=sys.stderr)
        raise SystemExit(f"{base}: derive ordering broadened the prism "
                         f"({len(missing)} missing, {len(extra)} extra)")
    return rules, expected


def _block_range(lines: list, header: str) -> tuple:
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
    lines = text.splitlines()
    start, end = _block_range(lines, "schema:")
    for i in range(start + 1, end):
        if lines[i].strip().startswith("schema_id:"):
            lines[i] = f"  schema_id: {schema_id}"
            return "\n".join(lines) + ("\n" if text.endswith("\n") else "")
    lines.insert(start + 1, f"  schema_id: {schema_id}")
    return "\n".join(lines) + ("\n" if text.endswith("\n") else "")


def parse_prism_dump(path: pathlib.Path) -> dict:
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


def validate_projection(expected: dict, schema_id: str, build: pathlib.Path) -> bool:
    built_dump = build / f"{schema_id}.prism.txt"
    if not built_dump.is_file():
        print(f"mapping check skipped: missing {built_dump.name}", file=sys.stderr)
        return False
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
    print(f"  mapping ok: {len(expected)} key strings, "
          f"{sum(len(v) for v in expected.values())} syllable refs")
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
        "jubdt": ["junding"],
    },
    "double_pinyin_flypy": {"bu": ["bi", "bu", "ni", "nu"]},
    "double_pinyin_sogou": {"bu": ["bi", "bu", "ni", "nu"]},
    "double_pinyin_ziguang": {"bu": ["bi", "bu", "ni", "nu"]},
}


def compile_variant(schema_name: str, schema_text: str, prism_out: pathlib.Path,
                    base: str, schema_id: str, expected: dict) -> bool:
    if SHARED is None:
        print("FEELIME_GROUPED_SHARED is required for compilation", file=sys.stderr)
        return False
    if not DEPLOYER.exists():
        print(f"deployer missing: {DEPLOYER}", file=sys.stderr)
        return False
    work = pathlib.Path(tempfile.mkdtemp(prefix="kb-addon-"))
    try:
        (work / "build").mkdir()
        (work / schema_name).write_text(schema_text, encoding="utf-8")
        r = subprocess.run(
            [str(DEPLOYER), "--compile", schema_name, ".", str(SHARED), "build"],
            cwd=work, capture_output=True, text=True, timeout=1200)
        built = work / "build" / schema_name.replace(".schema.yaml", ".prism.bin")
        ok = r.returncode == 0 and built.is_file() and table_paired(work / "build")
        if ok:
            ok = validate_projection(expected, schema_id, work / "build")
        if ok:
            ok = check_cases(schema_id, work / "build", CASES[base])
        if not ok:
            print(f"compile failed rc={r.returncode}\n{r.stdout[-600:]}\n{r.stderr[-600:]}",
                  file=sys.stderr)
            return False
        prism_out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(built, prism_out)
        print(f"  prism {prism_out.name} = {prism_out.stat().st_size} bytes")
        return True
    finally:
        shutil.rmtree(work, ignore_errors=True)


def sign_manifest(manifest_bytes: bytes, key_path: pathlib.Path, meta: dict) -> tuple:
    """Return (manifest_with_publisher_bytes, signature_bytes)."""
    pub = subprocess.run(
        ["openssl", "pkey", "-in", str(key_path), "-pubout", "-outform", "DER"],
        capture_output=True)
    if pub.returncode != 0:
        raise SystemExit(f"cannot read signing key: {pub.stderr.decode(errors='replace')}")
    public_key = base64.b64encode(pub.stdout).decode()
    meta["publisher"] = {
        "keyId": hashlib.sha256(pub.stdout).hexdigest()[:16],
        "publicKey": public_key,
    }
    payload = (json.dumps(meta, ensure_ascii=False, indent=2) + "\n").encode()
    with tempfile.NamedTemporaryFile(prefix="kb-manifest-", suffix=".json", delete=False) as fh:
        fh.write(payload)
        manifest_path = fh.name
    try:
        sig = subprocess.run(
            ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", str(key_path),
             "-in", manifest_path], capture_output=True)
        if sig.returncode != 0:
            raise SystemExit(f"signing failed: {sig.stderr.decode(errors='replace')}")
    finally:
        os.unlink(manifest_path)
    return payload, sig.stdout


def zip_entry(name: str) -> zipfile.ZipInfo:
    info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    info.create_system = 3
    return info


def write_zip(path: pathlib.Path, entries: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for name in sorted(entries):
            zf.writestr(zip_entry(name), entries[name])
    tmp.replace(path)


def scheme_schema_id(package_id: str, version_code: int, scheme: str) -> str:
    digest = hashlib.sha256(package_id.encode()).hexdigest()[:10]
    return f"kb_{digest}_v{version_code}_{scheme}"


def validate_policy(policy: dict) -> tuple:
    if policy.get("formatVersion") != 1:
        raise SystemExit("policy formatVersion must be 1")
    pkg = policy["package"]
    package_id = pkg["id"]
    if not isinstance(package_id, str) or not package_id.count(".") >= 2:
        raise SystemExit(f"package id must be a reverse-DNS name: {package_id!r}")
    if any(part in ("", ".", "..") for part in package_id.split(".")):
        raise SystemExit(f"unsafe package id: {package_id!r}")
    if len(package_id) > 128:
        raise SystemExit("package id too long")
    mode = policy["inputMode"]
    if mode not in ("pinyin", "double-pinyin"):
        raise SystemExit(f"unsupported inputMode: {mode!r}")
    variants = policy.get("variants") or {}
    if not variants:
        raise SystemExit("policy has no variants")
    if mode == "pinyin" and set(variants) != {"pinyin"}:
        raise SystemExit("pinyin package must declare exactly the 'pinyin' variant")
    if mode == "double-pinyin":
        allowed = {"ziranma", "flypy", "sogou", "ziguang"}
        bad = set(variants) - allowed
        if bad:
            raise SystemExit(f"unknown double-pinyin schemes: {sorted(bad)}")
    for scheme, spec in variants.items():
        if not isinstance(spec.get("base"), str):
            raise SystemExit(f"variant {scheme} has no base schema")
    package_format = pkg.get("formatVersion", 1)
    if package_format not in (1, 3):
        raise SystemExit(f"unsupported package formatVersion: {package_format!r}")
    if package_format == 3:
        # 声明式包不带引擎产物；base 必须与包内方案一一对应，设备端按
        # 当前词库现场生成 prism/schema。
        expected = {"pinyin": {"pinyin": "luna_pinyin"},
                    "double-pinyin": {"ziranma": "ziranma_double_pinyin",
                                      "flypy": "double_pinyin_flypy",
                                      "sogou": "double_pinyin_sogou",
                                      "ziguang": "double_pinyin_ziguang"}}[mode]
        for scheme, spec in variants.items():
            if expected.get(scheme) != spec["base"]:
                raise SystemExit(
                    f"variant {scheme} base must be {expected.get(scheme)!r}")
    name = pkg.get("name") or {}
    short = pkg.get("short") or {}
    if not name.get("zh") or not short.get("zh"):
        raise SystemExit("package needs zh name and short label")
    if not isinstance(pkg.get("versionCode"), int) or pkg["versionCode"] < 1:
        raise SystemExit("versionCode must be a positive integer")
    return package_id, mode, variants, package_format


def generate(policy_path: pathlib.Path, out_dir: pathlib.Path, no_compile: bool,
             sign_key: pathlib.Path | None) -> dict | None:
    policy = json.loads(policy_path.read_text(encoding="utf-8"))
    package_id, mode, variants, package_format = validate_policy(policy)
    pkg = policy["package"]
    version_code = pkg["versionCode"]
    mapping = group_map(policy)
    print(f"[{package_id}] {mode}, {len(variants)} variant(s)")

    if no_compile:
        out = out_dir / "preview"
        shutil.rmtree(out, ignore_errors=True)
    else:
        out = pathlib.Path(tempfile.mkdtemp(prefix=f".{package_id}-", dir=out_dir.parent))
    try:
        schema_map = {}
        manifest_variants = []
        files = []
        if package_format == 3:
            # 声明式包：只有布局，schema/prism 由设备在首次选用时生成。
            for scheme, spec in variants.items():
                manifest_variants.append({"scheme": scheme, "base": spec["base"]})
                print(f"  [{scheme}] declarative, base {spec['base']}")
        else:
            schemas_dir = out / "schemas"
            schemas_dir.mkdir(parents=True)
            for scheme, spec in variants.items():
                base = spec["base"]
                schema_id = scheme_schema_id(package_id, version_code, scheme)
                src = RIME / f"{base}.schema.yaml"
                text = src.read_text(encoding="utf-8")
                source = "abcdefghijklmnopqrstuvwxyz"
                target = "".join(mapping[c] for c in source)
                text = f"# feelime-group-map: {source} -> {target}\n" + text
                rules, expected = alias_rules(base, mapping)
                for rule in rules:
                    text = append_algebra(text, rule)
                text = rewrite_schema_id(text, schema_id)
                text = rewrite_translator(text, schema_id)
                variant_dir = schemas_dir / scheme
                variant_dir.mkdir(parents=True)
                schema_path = variant_dir / f"{schema_id}.schema.yaml"
                prism_path = variant_dir / f"{schema_id}.prism.bin"
                print(f"  [{scheme}] {base} -> {schema_id} "
                      f"({len(rules)} alias rules)")
                if not no_compile:
                    if not compile_variant(f"{schema_id}.schema.yaml", text, prism_path,
                                           base, schema_id, expected):
                        raise SystemExit(f"variant {scheme} failed")
                schema_path.write_text(text, encoding="utf-8")
                schema_map[scheme] = schema_id
                rel_schema = f"schemas/{scheme}/{schema_id}.schema.yaml"
                rel_prism = f"schemas/{scheme}/{schema_id}.prism.bin"
                manifest_variants.append({
                    "scheme": scheme,
                    "schemaId": schema_id,
                    "schema": rel_schema,
                    "prism": rel_prism if not no_compile else None,
                    "baseTableSha256": sha256(TABLE_SHIPPED) if not no_compile else None,
                })
                files.append({"path": rel_schema, "bytes": schema_path.stat().st_size,
                              "sha256": sha256(schema_path)})
                if not no_compile:
                    files.append({"path": rel_prism, "bytes": prism_path.stat().st_size,
                                  "sha256": sha256(prism_path)})

        layout = {
            "formatVersion": package_format,
            "id": package_id,
            "name": pkg["name"],
            "short": pkg["short"],
            "versionCode": version_code,
            "versionName": pkg.get("versionName", str(version_code)),
            "inputMode": mode,
            "rows": policy["layout"]["rows"],
        }
        if package_format == 1:
            layout["variants"] = schema_map
        # 上滑/长按的键面候选（可选）：键=分组代表字母，值=上滑字面。
        alts = policy["layout"].get("alts")
        if alts:
            reps = {group[0] for row in policy["layout"]["rows"] for group in row["keys"]}
            bad = [k for k in alts if k not in reps]
            if bad:
                raise SystemExit(f"alts keys must be group representatives: {bad}")
            layout["alts"] = alts
        layout_bytes = (json.dumps(layout, ensure_ascii=False, indent=2) + "\n").encode()
        (out / "layout.json").write_text(layout_bytes.decode(), encoding="utf-8")
        files.append({"path": "layout.json", "bytes": len(layout_bytes),
                      "sha256": sha256_bytes(layout_bytes)})

        manifest = {
            "formatVersion": package_format,
            "id": package_id,
            "name": pkg["name"],
            "short": pkg["short"],
            "versionCode": version_code,
            "versionName": pkg.get("versionName", str(version_code)),
            "inputMode": mode,
            "variants": manifest_variants,
            "files": sorted(files, key=lambda item: item["path"]),
            "requires": {"layoutApi": package_format, "engineDataAbi": 1},
        }
        if policy.get("updateUrl"):
            manifest["updateUrl"] = policy["updateUrl"]
        manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode()

        entries = {"manifest.json": manifest_bytes}
        for path in sorted(files, key=lambda item: item["path"]):
            entries[path["path"]] = (out / path["path"]).read_bytes()

        if no_compile:
            (out / "manifest.json").write_bytes(manifest_bytes)
            print(f"  preview -> {out}")
            return None

        if sign_key is not None:
            manifest_bytes, signature = sign_manifest(
                manifest_bytes, sign_key, dict(manifest))
            entries["manifest.json"] = manifest_bytes
            entries["manifest.sig"] = base64.b64encode(signature)
            print(f"  signed with {sign_key}")

        out_dir.mkdir(parents=True, exist_ok=True)
        zip_path = out_dir / f"{package_id}.zip"
        write_zip(zip_path, entries)
        print(f"  zip {zip_path.name} = {zip_path.stat().st_size} bytes")
        return {
            "id": package_id,
            "versionCode": version_code,
            "versionName": manifest["versionName"],
            "inputMode": mode,
            "schemes": sorted(variants),
            "name": pkg["name"],
            "short": pkg["short"],
            "zip": zip_path.name,
            "sha256": sha256(zip_path),
            "bytes": zip_path.stat().st_size,
            "signed": sign_key is not None,
        }
    finally:
        if not no_compile:
            shutil.rmtree(out, ignore_errors=True)


def write_index(out_dir: pathlib.Path, entries: list) -> None:
    index_path = out_dir / "index.json"
    current = {"formatVersion": 1, "packages": []}
    if index_path.is_file():
        try:
            current = json.loads(index_path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as error:
            raise SystemExit(f"bundled index is corrupt: {error}")
        if current.get("formatVersion") != 1:
            raise SystemExit("bundled index formatVersion is not 1")
    by_id = {item["id"]: item for item in current.get("packages", [])}
    for item in entries:
        by_id[item["id"]] = item
    ordered = {"formatVersion": 1, "packages": [by_id[k] for k in sorted(by_id)]}
    tmp = index_path.with_name(index_path.name + ".tmp")
    tmp.write_text(json.dumps(ordered, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(index_path)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--policy", action="append",
                        help="policy file (repeatable; defaults to the two bundled demos)")
    parser.add_argument("--out", default=str(BUNDLED), help="zip output directory")
    parser.add_argument("--no-compile", action="store_true",
                        help="write only a preview tree (no zip, no manifest publish)")
    parser.add_argument("--sign-key", default=SIGN_KEY,
                        help="Ed25519 private key in PEM (default: $FEELIME_KB_SIGN_KEY)")
    args = parser.parse_args()
    policies = [pathlib.Path(p) for p in args.policy] if args.policy else DEFAULT_POLICIES
    out_dir = pathlib.Path(args.out)
    # 同一输出目录串行化：index 是读-合并-写，不能并发穿插。
    import fcntl
    out_dir.mkdir(parents=True, exist_ok=True)
    lock_fd = os.open(str(out_dir), os.O_RDONLY)
    try:
        fcntl.flock(lock_fd, fcntl.LOCK_EX)
        entries = []
        for policy_path in policies:
            result = generate(policy_path, out_dir, args.no_compile,
                              pathlib.Path(args.sign_key) if args.sign_key else None)
            if result:
                entries.append(result)
        if entries:
            write_index(out_dir, entries)
            print(f"index: {out_dir / 'index.json'} ({len(entries)} package(s) updated)")
    finally:
        os.close(lock_fd)
    return 0


if __name__ == "__main__":
    sys.exit(main())
