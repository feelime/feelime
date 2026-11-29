#!/usr/bin/env python3
"""Replay private WAV cases through the packaged Kotlin/JNI X-ASR chain.

Caller holds the per-device flock. FEELIME_ADB_SERIAL and FEELIME_PKG are
required. No preferences, app resets or microphone access are needed.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import time
import wave

ROOT = Path(__file__).resolve().parents[2]


def normalize(text):
    return re.sub(r"[\s，。？！,.?!]", "", text).upper()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--cases", type=Path, required=True, help="JSON list: id, wav, expected, optional stream_contains/sha256")
    p.add_argument("--hotwords-file", type=Path, help="Raw user hotwords; omitted = saved device preferences")
    p.add_argument("--latin-weights", help="Comma-separated weights, e.g. 12,15,20; requires --hotwords-file")
    p.add_argument("--output", type=Path, required=True, help="Private evidence JSON (outside the repository)")
    a = p.parse_args()
    serial, pkg = os.environ.get("FEELIME_ADB_SERIAL"), os.environ.get("FEELIME_PKG")
    if not serial or not pkg:
        p.error("FEELIME_ADB_SERIAL and FEELIME_PKG are required")
    if a.latin_weights and not a.hotwords_file:
        p.error("--latin-weights requires --hotwords-file")
    version = re.search(r'sherpa-onnx-static-link-onnxruntime-([\w.\-]+)\.aar',
                        (ROOT / "app/build.gradle.kts").read_text()).group(1)

    def adb(*args):
        if re.search(r"\b(?:am\s+force-stop|pm\s+clear)\b", " ".join(args)):
            raise RuntimeError("App reset is forbidden in this recording replay")
        return subprocess.run(["adb", "-s", serial, *args], check=True,
                              capture_output=True, text=True, timeout=90).stdout

    def shell(*args):
        return adb("shell", shlex.join(args))

    variants = [(None, a.hotwords_file.read_text() if a.hotwords_file else None)]
    if a.latin_weights:
        variants = []
        for literal in a.latin_weights.split(","):
            weight = float(literal)
            if not 1 <= weight <= 20:
                p.error("weights must be between 1 and 20")
            lines = []
            for line in a.hotwords_file.read_text().splitlines():
                word = line.replace("：", ":").split(":")[0].strip()
                lines.append(f"{word}:{weight:g}" if re.search("[A-Za-z]", word) else line)
            variants.append((weight, "\n".join(lines)))
    cases = json.loads(a.cases.read_text())
    temporary = f"/data/local/tmp/feelime-hotword-{os.getpid()}.wav"
    rows = []
    a.output.parent.mkdir(parents=True, exist_ok=True)
    try:
        for weight, words in variants:
            for case in cases:
                path = Path(case["wav"])
                digest = hashlib.sha256(path.read_bytes()).hexdigest()
                if case.get("sha256") and case["sha256"] != digest:
                    raise RuntimeError(f"Audio hash mismatch: {case['id']}")
                with wave.open(str(path), "rb") as wav:
                    if (wav.getframerate(), wav.getnchannels(), wav.getsampwidth()) != (16000, 1, 2):
                        raise RuntimeError("Audio must be 16 kHz mono PCM16 WAV")
                shell("run-as", pkg, "rm", "-f", "files/asr-smoke-result.txt")
                # exec-in may truncate stdin on EOF; push small WAVs and verify
                # their hash in app storage before launching the decoder.
                adb("push", str(path), temporary)
                shell("run-as", pkg, "sh", "-c", f"cat {shlex.quote(temporary)} > files/asr-smoke.wav")
                remote = shell("run-as", pkg, "sha256sum", "files/asr-smoke.wav").split()[0]
                if remote != digest:
                    raise RuntimeError("Device audio hash mismatch")
                shell("rm", "-f", temporary)
                command = ["am", "start", "-W", "-n", f"{pkg}/com.feelime.ime.ModelSmokeTestActivity",
                           "--es", "engine", "xasr"]
                if words is not None:
                    command += ["--es", "hotwords", words]
                shell(*command)
                deadline = time.monotonic() + 60
                while True:
                    try:
                        result = shell("run-as", pkg, "cat", "files/asr-smoke-result.txt").strip()
                    except subprocess.CalledProcessError:
                        result = ""
                    if result:
                        break
                    if time.monotonic() >= deadline:
                        raise RuntimeError(f"Smoke timeout: {case['id']}")
                    time.sleep(0.5)
                rows.append(dict(id=case["id"], weight=weight, audio_sha256=digest, output=result))
                a.output.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n")
                print(json.dumps(rows[-1], ensure_ascii=False), flush=True)
                if f"native={version}" not in result or "ERROR" in result:
                    raise RuntimeError("Native version mismatch or decoder failure")
                for tag in ["final-pass", "two-pass"]:
                    line = next(s for s in result.splitlines() if s.startswith(tag))
                    text = line.split("text=[", 1)[1].rsplit("]", 1)[0]
                    if normalize(text) != normalize(case["expected"]):
                        raise RuntimeError(f"Whole-sentence mismatch: {case['id']}, {tag}")
                stream = next(s for s in result.splitlines() if s.startswith("streaming"))
                for word in case.get("stream_contains", []):
                    if normalize(stream).count(normalize(word)) != 1:
                        raise RuntimeError(f"Streaming word missing/repeated: {case['id']}")
        print(f"PASS packaged X-ASR replay: {len(rows)} cases", flush=True)
    finally:
        shell("rm", "-f", temporary)
        shell("run-as", pkg, "rm", "-f", "files/asr-smoke.wav", "files/asr-smoke-result.txt")


if __name__ == "__main__":
    main()
