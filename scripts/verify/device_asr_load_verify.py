#!/usr/bin/env python3
"""Fresh-process X-ASR load A/B; caller holds device flock, never resets IME.

Supply FEELIME_ADB_SERIAL, FEELIME_PKG, a private WAV and a private output.
The debug Activity terminates only its own :asrBenchmark process after saving.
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


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--wav", type=Path, required=True)
    p.add_argument("--expected", required=True, help="Expected whole sentence (punctuation/case/spacing ignored)")
    p.add_argument("--workers", default="1,3,2,2,3,1", help="Interleave serial and parallel runs to limit order bias")
    p.add_argument("--output", type=Path, required=True)
    a = p.parse_args()
    serial, pkg = os.environ.get("FEELIME_ADB_SERIAL"), os.environ.get("FEELIME_PKG")
    if not serial or not pkg:
        p.error("FEELIME_ADB_SERIAL and FEELIME_PKG are required")
    workers = [int(x) for x in a.workers.split(",")]
    if not workers or any(x not in [1, 2, 3] for x in workers):
        p.error("workers must be 1, 2 or 3")
    with wave.open(str(a.wav), "rb") as wav:
        if (wav.getframerate(), wav.getnchannels(), wav.getsampwidth()) != (16000, 1, 2):
            p.error("WAV must be 16 kHz mono PCM16")

    def adb(*args):
        if re.search(r"\b(?:am\s+force-stop|pm\s+clear)\b", " ".join(args)):
            raise RuntimeError("App reset is forbidden in the load benchmark")
        return subprocess.run(["adb", "-s", serial, *args], check=True, capture_output=True,
                              text=True, timeout=90).stdout.strip()

    def shell(*args):
        return adb("shell", shlex.join(args))

    normalize = lambda text: re.sub(r"[\s，。？！,.?!]", "", text).upper()
    temporary = f"/data/local/tmp/feelime-asr-load-{os.getpid()}.wav"
    rows = []
    a.output.parent.mkdir(parents=True, exist_ok=True)
    try:
        adb("push", str(a.wav), temporary)
        shell("run-as", pkg, "sh", "-c", f"cat {shlex.quote(temporary)} > files/asr-load.wav")
        digest = hashlib.sha256(a.wav.read_bytes()).hexdigest()
        assert shell("run-as", pkg, "sha256sum", "files/asr-load.wav").split()[0] == digest
        shell("rm", "-f", temporary)
        for count in workers:
            shell("run-as", pkg, "rm", "-f", "files/asr-load-result.json")
            shell("am", "start", "-W", "-n", f"{pkg}/com.feelime.ime.AsrLoadBenchmarkActivity",
                  "--ei", "workers", str(count))
            deadline = time.monotonic() + 120
            while True:
                try:
                    result = json.loads(shell("run-as", pkg, "cat", "files/asr-load-result.json"))
                    break
                except (subprocess.CalledProcessError, json.JSONDecodeError):
                    if time.monotonic() >= deadline:
                        raise RuntimeError("Benchmark timed out; check :asrBenchmark process logs")
                    time.sleep(0.5)
            result["audio_sha256"] = digest
            rows.append(result)
            a.output.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n")
            print(json.dumps(result, ensure_ascii=False), flush=True)
            assert "error" not in result, result
            assert result["workers"] == count
            assert len({x["pid"] for x in rows}) == len(rows), "benchmark process was reused"
            for field in ["finalText", "punctuatedText"]:
                assert normalize(result[field]) == normalize(a.expected), (field, result[field])
    finally:
        shell("rm", "-f", temporary)
        shell("run-as", pkg, "rm", "-f", "files/asr-load.wav", "files/asr-load-result.json")
    print(f"PASS {len(rows)} fresh-process load/decode runs", flush=True)


if __name__ == "__main__":
    main()
