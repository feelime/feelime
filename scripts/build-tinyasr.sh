#!/usr/bin/env bash
# Prerequisites: Rust stable, rustup target add aarch64-linux-android, Android NDK.
set -euo pipefail
cd "$(dirname "$0")/.."
rev=39021c5372df3d311c9968583c60331e03ab097b
src=${TINYASR_SRC:-$HOME/tmp/feelime-tinyasr/$rev}
if [[ ! -f $src/Cargo.toml ]]; then
    git clone --filter=blob:none --no-checkout https://github.com/dkaraush/tinyasr.git "$src"
    git -C "$src" checkout "$rev" -- Cargo.toml src include LICENSE
fi
target=aarch64-linux-android
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/28.0.13004108}
cargo build --manifest-path "$src/Cargo.toml" --offline --release --features c-api --target "$target"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" \
    -shared -Os -fPIC -I"$src/include" -Wl,--gc-sections,-z,max-page-size=16384,-z,defs,--exclude-libs,ALL,-soname,libtinyasr.so \
    third_party/tinyasr/bridge.c "$src/target/$target/release/libtinyasr.a" -ldl -llog -lm -s \
    -o app/src/main/jniLibs/arm64-v8a/libtinyasr.so
