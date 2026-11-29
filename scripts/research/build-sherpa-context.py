#!/usr/bin/env python3
"""Build the pinned X-ASR context decoder; retain the upstream Kotlin API."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
VERSION = "1.13.6-feelime-context1"
AAR = f"sherpa-onnx-static-link-onnxruntime-{VERSION}.aar"
BASE = "sherpa-onnx-static-link-onnxruntime-1.13.6.aar"
BASE_SHA = "01e87037afca2ed49085062aace5c012e60321e8e23e3a72b6d9ac02c843f66c"
REV = "1cb484af5e69d3c7803c1eb0b3b5ab8041e0e911"
SOURCE_SHA = "aef29b9ef1695933f7f577f18aa13e34ce8e937602dcedf1bb7f717b8ede917b"
ORT_SHA = {
    "arm64-v8a": "b36cec051d8cad6ec7ed3120b03adc9aad006e3d4b985af5ac0eeb99504e2d99",
    "x86_64": "f356045138a7bebad27b08df20d2b0dd035dd5f718c16ea7aad95230f254782e",
}


def run(*args, **kwargs):
    subprocess.run([str(a) for a in args], check=True, **kwargs)


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def fetch(url, path, expected):
    if not path.is_file() or sha(path) != expected:
        part = path.with_suffix(path.suffix + ".part")
        run("curl", "-fL", "--retry", "3", "--output", part, url)
        if sha(part) != expected:
            raise SystemExit(f"SHA-256 mismatch: {path.name}")
        part.replace(path)
    return path


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--work", type=Path, default=Path.home() / "tmp/feelime-sherpa-context")
    p.add_argument("--output", type=Path, default=Path(os.environ.get(
        "FEELIME_ANDROID_DIR", Path.home() / ".config/feelime/android")))
    p.add_argument("--ndk", type=Path, default=os.environ.get("FEELIME_NDK_HOME"))
    p.add_argument("--jobs", type=int, default=3)
    a = p.parse_args()
    if a.ndk is None or not (a.ndk / "build/cmake/android.toolchain.cmake").is_file():
        p.error("set FEELIME_NDK_HOME or --ndk (NDK 28.0.13004108)")
    if "Pkg.Revision = 28.0.13004108" not in (a.ndk / "source.properties").read_text():
        p.error("this recipe is pinned to NDK 28.0.13004108")
    a.work = a.work.resolve()
    a.output.mkdir(parents=True, exist_ok=True)
    deps = a.work / "deps"
    deps.mkdir(parents=True, exist_ok=True)
    base = fetch(f"https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.6/{BASE}",
                 a.output / BASE, BASE_SHA)
    archive = fetch(f"https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/{REV}",
                    deps / "sherpa-source.tar.gz", SOURCE_SHA)
    patch = ROOT / "scripts/research/patches/sherpa-onnx-1.13.6-context.patch"
    patch_sha = sha(patch)
    source = a.work / f"source-{patch_sha[:12]}"
    if not source.exists():
        staging = a.work / "source-staging"
        if staging.exists():
            shutil.rmtree(staging)
        staging.mkdir()
        with tarfile.open(archive) as t:
            # Upstream includes machine-specific links in Go examples; none
            # are build inputs for the C++/JNI target.
            t.extractall(staging, members=(m for m in t if not m.issym() and not m.islnk()), filter="data")
        extracted = next(staging.iterdir())
        run("patch", "-p1", "--input", patch, cwd=extracted)
        extracted.rename(source)
        staging.rmdir()
    libraries = {}
    for abi, digest in ORT_SHA.items():
        name = f"onnxruntime-android-{abi}-static_lib-1.27.1"
        archive = fetch(f"https://github.com/csukuangfj/onnxruntime-libs/releases/download/"
                        f"v1.27.1/{name}.zip", deps / f"ort-{abi}.zip", digest)
        ort = deps / abi / name
        if not (ort / "lib/libonnxruntime.a").is_file():
            with zipfile.ZipFile(archive) as z:
                z.extractall(deps / abi)
        build = a.work / f"build-{abi}-{patch_sha[:12]}"
        env = dict(os.environ, SHERPA_ONNXRUNTIME_LIB_DIR=str(ort / "lib"),
                   SHERPA_ONNXRUNTIME_INCLUDE_DIR=str(ort / "include"))
        run("cmake", "-S", source, "-B", build, "-G", "Ninja",
            f"-DCMAKE_TOOLCHAIN_FILE={a.ndk}/build/cmake/android.toolchain.cmake",
            f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-26",
            "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=OFF",
            "-DSHERPA_ONNX_ENABLE_JNI=ON", "-DSHERPA_ONNX_ENABLE_PYTHON=OFF",
            "-DSHERPA_ONNX_ENABLE_TTS=OFF", "-DSHERPA_ONNX_ENABLE_TESTS=OFF",
            "-DSHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF",
            "-DSHERPA_ONNX_ENABLE_PORTAUDIO=OFF", "-DSHERPA_ONNX_ENABLE_BINARY=OFF",
            "-DSHERPA_ONNX_ENABLE_C_API=OFF", "-DSHERPA_ONNX_ENABLE_WEBSOCKET=OFF",
            "-DSHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY=OFF", env=env)
        run("cmake", "--build", build, "--target", "sherpa-onnx-jni", "-j", a.jobs)
        lib = build / "lib/libsherpa-onnx-jni.so"
        strip = a.ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
        run(strip, "--strip-unneeded", lib)
        libraries[abi] = lib
    output = a.output / AAR
    temporary = output.with_suffix(".aar.tmp")
    with zipfile.ZipFile(base) as original, zipfile.ZipFile(
            temporary, "w", compression=zipfile.ZIP_DEFLATED) as result:
        for info in original.infolist():
            # Keep API/manifest/licenses and the exact upstream C++ runtime.
            # Both other native engines support these same two 64-bit ABIs.
            if info.filename.startswith("jni/"):
                parts = info.filename.split("/")
                if len(parts) < 3 or parts[1] not in libraries:
                    continue
                if parts[-1] == "libsherpa-onnx-jni.so":
                    result.writestr(info, libraries[parts[1]].read_bytes())
                    continue
            result.writestr(info, original.read(info))
    temporary.replace(output)
    metadata = dict(version=VERSION, source=REV, source_sha256=SOURCE_SHA,
                    patch_sha256=patch_sha, base_sha256=BASE_SHA, ort_sha256=ORT_SHA,
                    ndk="28.0.13004108", abis=list(libraries), aar_sha256=sha(output))
    output.with_suffix(".json").write_text(json.dumps(metadata, indent=2) + "\n")
    print(f"Built {output.name}: {metadata['aar_sha256']}", flush=True)


if __name__ == "__main__":
    main()
