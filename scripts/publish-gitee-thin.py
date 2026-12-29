#!/usr/bin/env python3
"""Mirror the last three public stable Feelime thin APKs. Read-only unless --apply."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

import requests

REPO = "feelime/feelime"
BASE = "https://gitee.com/feelime/distribution/releases"
API = "https://gitee.com/api/v5/repos/feelime/distribution/releases"
STABLE = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+")
MARKER = "<!-- feelime-thin-mirror -->"
KEEP = 3


def filename(tag):
    return f"feelime-{tag}-thin.apk"


def latest(releases):
    stable = [r for r in releases if STABLE.fullmatch(r["tag_name"])
              and not r["draft"] and not r["prerelease"]]
    return sorted(stable, key=lambda r: r["published_at"], reverse=True)[:KEEP]


def github_releases():
    releases = []
    for page in range(1, 101):
        batch = json.loads(subprocess.check_output([
            "gh", "api", f"repos/{REPO}/releases?per_page=30&page={page}"]))
        releases.extend(batch)
        if len(latest(releases)) == KEEP or len(batch) < 30:
            return latest(releases)
    raise SystemExit("Cannot identify latest GitHub releases")


def metadata(release):
    tag = release["tag_name"]
    assets = {a["name"]: a for a in release["assets"] if a["state"] == "uploaded"}
    thin = assets[filename(tag)]
    full = assets[f"feelime-{tag}-full.apk"]["browser_download_url"]
    digest = thin["digest"]
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", digest or "") or thin["size"] <= 0:
        raise SystemExit(f"{tag}: no GitHub SHA-256 or size")
    notes = (f"{MARKER}\nGitee 仅保留最近三个正式版的精简包，语音模型可在应用内下载。\n\n"
             f"需要内置语音模型？[从 GitHub 下载 {tag} 完整版（full APK）]({full})。\n\n"
             f"[更新日志和历史安装包](https://github.com/{REPO}/releases/tag/{tag})\n\n"
             f"精简版 SHA-256：`{digest[7:]}`")
    return thin, notes


class AttachmentQuotaExceeded(SystemExit):
    pass


def api(method, path="", **kwargs):
    token = os.environ.get("FEELIME_GITEE_TOKEN") or Path(
        os.environ.get("FEELIME_GITEE_TOKEN_FILE", "~/.config/feelime/gitee-token")
    ).expanduser().read_text().strip()
    if not token:
        raise SystemExit("Missing Gitee token")
    try:
        res = requests.request(method, API + path, params={"access_token": token},
                               timeout=(12, 180), allow_redirects=False, **kwargs)
        if (method == "POST" and path.endswith("/attach_files") and res.status_code == 400
                and "文件大小已超出仓库附件配额" in res.text):
            raise AttachmentQuotaExceeded("Gitee attachment quota exceeded")
        if not 200 <= res.status_code < 300:
            raise SystemExit(f"Gitee {method} {path}: HTTP {res.status_code} "
                             + res.text[:180].replace(token, "***"))
        return res.json() if res.content and method != "DELETE" else None
    except requests.RequestException as exc:
        # Requests exceptions may include the authenticated URL.
        raise SystemExit(f"Gitee {method} {path}: {type(exc).__name__}") from None


def gitee_releases():
    found = {}
    for page in range(1, 101):
        batch = api("GET", f"?page={page}&per_page=100")
        if not batch:
            return found
        for r in batch:
            tag = r["tag_name"]
            if tag in found:
                raise SystemExit("Duplicate Gitee tag or repeated page")
            found[tag] = r
    raise SystemExit("Incomplete Gitee release list")


def check(stream, asset):
    digest = hashlib.sha256()
    size = 0
    for part in stream:
        digest.update(part)
        size += len(part)
    if size != asset["size"] or "sha256:" + digest.hexdigest() != asset["digest"]:
        raise SystemExit(f"Size or SHA-256 mismatch: {asset['name']}")


def mirror(release, existing, directory):
    tag = release["tag_name"]
    asset, notes = metadata(release)
    name = filename(tag)
    if existing and MARKER not in (existing["body"] or ""):
        raise SystemExit(f"Unmanaged Gitee release: {tag}")
    if not existing or not any(a["name"] == name for a in existing["assets"]):
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            apk = directory / name
            if not apk.is_file():
                subprocess.run(["gh", "release", "download", tag, "-R", REPO,
                                "-p", name, "-D", tmp], check=True)
                apk = Path(tmp) / name
            with apk.open("rb") as f:
                check(iter(lambda: f.read(1024 * 1024), b""), asset)
                f.seek(0)
                if not existing:
                    existing = api("POST", json={"tag_name": tag, "target_commitish": "main",
                        "name": f"Feelime {tag} 精简版", "body": notes, "prerelease": False})
                api("POST", f"/{existing['id']}/attach_files",
                    files={"file": (name, f, "application/vnd.android.package-archive")})
    # Anonymous read-back checks the actual public URL, including redirects.
    with requests.get(f"{BASE}/download/{tag}/{name}", stream=True, timeout=(12, 120)) as res:
        if res.status_code != 200:
            raise SystemExit(f"Gitee download {tag}: HTTP {res.status_code}")
        check(res.iter_content(1024 * 1024), asset)
    print(f"Verified public Gitee APK: {tag}", flush=True)


def obsolete(releases, keep):
    for tag, release in releases.items():
        if tag in keep or not STABLE.fullmatch(tag) or MARKER not in (release["body"] or ""):
            continue
        if any(a["name"] == filename(tag) for a in release["assets"]):
            yield tag, release["id"]


def sync(releases, directory, apply, expected=None):
    keep = {r["tag_name"] for r in releases}
    if len(keep) != KEEP or (expected and expected not in keep):
        raise SystemExit("Incomplete or stale GitHub release list. No changes made.")
    for release in releases:
        metadata(release)
    existing = gitee_releases()
    for r in reversed(releases):
        tag = r["tag_name"]
        print("Keep", tag, flush=True)
        if apply:
            try:
                mirror(r, existing.get(tag), directory)
            except AttachmentQuotaExceeded:
                # Only rotate early when the two previous APKs passed read-back
                # and the new APK matched GitHub before its upload.
                if tag != releases[0]["tag_name"] or not prune(existing, keep, apply):
                    raise
                existing = gitee_releases()
                mirror(r, existing.get(tag), directory)
    prune(existing, keep, apply)


def prune(existing, keep, apply):
    deleted = False
    for tag, rid in obsolete(existing, keep):
        path = f"/{rid}/attach_files"
        for a in api("GET", path):
            if a["name"] != filename(tag):
                continue
            print("Delete" if apply else "Would delete", tag, a["name"], flush=True)
            if apply:
                if {r["tag_name"] for r in github_releases()} != keep:
                    raise SystemExit("GitHub releases changed during sync. Retry.")
                api("DELETE", f"{path}/{a['id']}")
                deleted = True
    return deleted


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--expect")
    parser.add_argument("--dist", type=Path, default=Path("app/build/outputs/release-dist"))
    args = parser.parse_args()
    args.dist.mkdir(parents=True, exist_ok=True)
    sync(github_releases(), args.dist, args.apply, args.expect)
