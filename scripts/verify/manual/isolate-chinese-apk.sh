#!/usr/bin/env bash
# Test copy only. Keep the production build and its signatures untouched.
set -euo pipefail
src=${1:?usage: isolate-chinese-apk.sh input.apk output.apk}
out=${2:?missing output APK}
tools=${ANDROID_HOME:?}/build-tools/${ANDROID_BUILD_TOOLS_VERSION:-35.0.0}
[[ ! -e "$out" && ! -L "$out" ]] || { echo "Output already exists" >&2; exit 1; }
info=$("$tools/aapt" dump badging "$src")
grep -qE "^package: name='com\.feelime\.ime\.dev[0-9]+'" <<<"$info"
grep -q '^application-debuggable' <<<"$info"
work=$(mktemp -d "${TMPDIR:?set TMPDIR to a test directory}/isolate.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
cp "$src" "$work/raw.apk"
zip -qd "$work/raw.apk" 'lib/*/libfeelime_rime.so' 'lib/*/libfeelime_smoke.so' \
    'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' 'META-INF/*.EC' 'META-INF/MANIFEST.MF'
"$tools/zipalign" -f -P 16 4 "$work/raw.apk" "$work/aligned.apk"
keytool -genkeypair -alias test -keyalg RSA -keystore "$work/test.p12" -storepass android \
    -dname CN=IsolatedTest -validity 2 >/dev/null
"$tools/apksigner" sign --ks "$work/test.p12" --ks-pass pass:android --v4-signing-enabled false \
    --out "$work/test.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/test.apk"
"$tools/zipalign" -c -P 16 4 "$work/test.apk"
python3 - "$src" "$work/test.apk" <<'PY'
import sys
import zipfile

def libs(path):
    with zipfile.ZipFile(path) as apk:
        return {entry.filename: entry.CRC for entry in apk.infolist() if entry.filename.endswith(".so")}

before, after = map(libs, sys.argv[1:])
removed = {"lib/arm64-v8a/libfeelime_" + library + ".so" for library in ("rime", "smoke")}
if before.keys() - after.keys() != removed or not after.items() <= before.items():
    sys.exit("Unexpected native library changes")
if "lib/arm64-v8a/libfeelime_pinyin.so" not in after:
    sys.exit("Missing independent engine")
PY
mv "$work/test.apk" "$out"
echo "Isolated Chinese test APK: $out"
