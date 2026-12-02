#!/usr/bin/env python3
"""Verify production hotword output against the App's pinned native version.

Run AsrHotwordsTest first to export the actual Kotlin protocol. Model files
and audio stay outside the repository; see docs/testing/verification.md.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import wave
import time

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--streaming-dir", type=Path, required=True)
    parser.add_argument("--offline-dir", type=Path, required=True)
    parser.add_argument("--wav", type=Path)
    parser.add_argument("--cases", type=Path, help="Private JSON list: id, wav, expected (whole offline sentence)")
    parser.add_argument("--hotwords", type=Path, default=ROOT / "app/build/asr-xasr-hotwords.txt")
    parser.add_argument("--expect", help="Text that both decoders must retain, e.g. a final word")
    parser.add_argument("--worker", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    if not args.wav and not args.cases:
        parser.error("--wav or --cases is required")
    import sherpa_onnx
    pinned = re.search(r'sherpa-onnx-static-link-onnxruntime-([\w.\-]+)\.aar',
                       (ROOT / "app/build.gradle.kts").read_text()).group(1)
    if sherpa_onnx.__version__ != pinned:
        raise SystemExit(f"Version mismatch: App={pinned}, Python={sherpa_onnx.__version__}")
    if not args.worker:
        # Native reports invalid hotwords on stderr but still creates a stream.
        # Treat that silent fallback as a test failure, even with exit code 0.
        result = subprocess.run([sys.executable, str(Path(__file__).resolve()),
                                 *sys.argv[1:], "--worker"], capture_output=True, text=True)
        print(result.stdout, end="")
        print(result.stderr, end="", file=sys.stderr)
        if result.returncode or re.search(r"Encode hotwords failed|Cannot find ID for token|Skipping hotwords", result.stderr, re.I):
            raise SystemExit(result.returncode or 1)
        print(f"PASS X-ASR native compatibility (sherpa-onnx {pinned})")
        return

    manifest = json.loads((ROOT / "models/manifest.json").read_text())
    for role, directory in [("asr-xasr-streaming", args.streaming_dir),
                            ("asr-xasr-final", args.offline_dir)]:
        spec = next(m for m in manifest["models"] if m["role"] == role)
        for f in spec["files"]:
            path = directory / Path(f["path"]).name
            if hashlib.sha256(path.read_bytes()).hexdigest() != f["sha256"]:
                raise SystemExit(f"Model hash mismatch: {path.name}")
    import numpy as np
    hotwords = args.hotwords.read_text()
    vocab = str(ROOT / "app/src/debug/assets/asr-hotwords/xasr-bpe.vocab")
    common = dict(num_threads=2, decoding_method="modified_beam_search_context", max_active_paths=16,
                  hotwords_score=1.5, modeling_unit="bpe", bpe_vocab=vocab)
    d = args.streaming_dir
    online = sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=str(d / "tokens.txt"), encoder=str(d / "encoder.int8.onnx"),
        decoder=str(d / "decoder.onnx"), joiner=str(d / "joiner.int8.onnx"),
        model_type="zipformer2", **common)
    d = args.offline_dir
    offline = sherpa_onnx.OfflineRecognizer.from_transducer(
        tokens=str(d / "tokens.txt"), encoder=str(d / "encoder-epoch-99-avg-1.int8.onnx"),
        decoder=str(d / "decoder-epoch-99-avg-1.onnx"),
        joiner=str(d / "joiner-epoch-99-avg-1.int8.onnx"), **common)
    cases = json.loads(args.cases.read_text()) if args.cases else [dict(id="wave", wav=str(args.wav))]
    normalize = lambda text: re.sub(r"[\s，。？！,.?!]", "", text).upper()
    for case in cases:
        path = Path(case["wav"])
        if case.get("sha256") and hashlib.sha256(path.read_bytes()).hexdigest() != case["sha256"]:
            raise SystemExit(f"Audio hash mismatch: {case['id']}")
        with wave.open(str(path), "rb") as wav:
            if (wav.getframerate(), wav.getnchannels(), wav.getsampwidth()) != (16000, 1, 2):
                raise SystemExit("Audio must be 16 kHz mono PCM16 WAV")
            samples = np.frombuffer(wav.readframes(wav.getnframes()), dtype=np.int16).astype(np.float32) / 32768
        started = time.monotonic()
        s = online.create_stream(hotwords)
        for start in range(0, len(samples), 1600):
            s.accept_waveform(16000, samples[start:start + 1600])
            while online.is_ready(s):
                online.decode_stream(s)
        s.accept_waveform(16000, np.zeros(16000, dtype=np.float32))
        s.input_finished()
        while online.is_ready(s):
            online.decode_stream(s)
        streaming = online.get_result(s)
        stream_ms = round((time.monotonic() - started) * 1000)
        started = time.monotonic()
        s = offline.create_stream(hotwords)
        s.accept_waveform(16000, samples)
        offline.decode_stream(s)
        final = s.result.text
        print(json.dumps(dict(id=case["id"], streaming=streaming, offline=final,
                              streaming_ms=stream_ms, offline_ms=round((time.monotonic()-started)*1000)), ensure_ascii=False), flush=True)
        if not streaming.strip() or not final.strip():
            raise SystemExit("Nonempty speech produced an empty transcript")
        if args.expect and any(normalize(args.expect) not in normalize(text) for text in [streaming, final]):
            raise SystemExit(f"Missing expected text: {args.expect}")
        if case.get("expected") and normalize(final) != normalize(case["expected"]):
            raise SystemExit(f"Whole-sentence mismatch: {case['id']}")


if __name__ == "__main__":
    main()
