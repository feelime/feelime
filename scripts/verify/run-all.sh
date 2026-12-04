#!/usr/bin/env bash
# Full verification gate (docs/testing/verification.md). All environment-specific
# values come from required environment variables — no real hostnames, serials
# or paths are stored in the repo:
#   FEELIME_ADB_SERIAL     adb serial of the connected test device
#   FEELIME_VERIFY_APK     exact main APK already installed on the test device
#   FEELIME_ASR_FIXTURE    frozen 16 kHz WAV used by 15-asr (only required when 15-asr is selected)
#   FEELIME_BUILDER_SSH    ssh target of the build host (optional; JVM suites only)
#   FEELIME_AAPT2          real AAPT2 executable (optional local Gradle override)
#
# 用法（2026-12 CI 域级重构：15 域段 + 子脚本重试隔离 + 智能补跑 + 多 AVD 并行）:
#   run-all.sh                                      daily 档（默认；全量请显式 --profile full）
#   run-all.sh --list                               列出全部段与 profiles
#   run-all.sh 4-core-input 9-panels                只跑指定段（label 前缀匹配）
#   run-all.sh --from 8-editor                      从某段跑到尾
#   run-all.sh --resume                             按状态文件跳过已绿段
#   run-all.sh --profile full                       按 profile 选段
#   run-all.sh --release-evidence                   只查不发：判定 HEAD 的每段证据（FRESH/STALE/WEEKLY_DUE）
#   run-all.sh --stale                              自动查询 --release-evidence 并仅补跑 STALE/WEEKLY_DUE 段
#   run-all.sh --profile full --parallel-serials s1,s2  多模拟器并行分片跑设备段（各自独立持锁，统一记账）
#   FEELIME_GATE_RETRIES                            单子脚本额外重试次数（默认 2）
#   FEELIME_GATE_NO_RESET=1                         跳过开头基线复位（调试用）
#   FEELIME_JVM_ALL_FLAVORS=1                       3-jvm 同时跑 testPlayDebugUnitTest（默认只跑 directDebug）
#   FEELIME_EMU_LOG / FEELIME_EMU_RESTART_CMD       模拟器图形通道病态检测与段边界重启（可选）
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# ---- 段定义（label|kind）。kind: local | device | asr ----
SEGMENTS=(
    "1-lint|local"
    "2-mock|local"
    "3-jvm|local"
    "4-core-input|device"
    "5-gestures|device"
    "6-chinese-modes|device"
    "7-handwriting|device"
    "8-editor|device"
    "9-panels|device"
    "10-control-tools|device"
    "11-layout-appearance|device"
    "12-prefs-degrade|device"
    "13-voice|device"
    "14-resource|device"
    "15-asr|asr"
)

# 敏感度 profiles：所有 profile 自动含本地三段（~15-25s）。
PROFILES=(
    "local|1-lint 2-mock 3-jvm"
    "daily|1-lint 2-mock 3-jvm 4-core-input 8-editor 9-panels 10-control-tools"
    "quick|1-lint 2-mock 3-jvm 4-core-input 9-panels 11-layout-appearance"
    "input|1-lint 2-mock 3-jvm 4-core-input 5-gestures 6-chinese-modes 7-handwriting 12-prefs-degrade"
    "keyboard-js|1-lint 2-mock 3-jvm 4-core-input 10-control-tools 11-layout-appearance"
    "native-engine|1-lint 2-mock 3-jvm 4-core-input 5-gestures 6-chinese-modes"
    "kotlin-service|1-lint 2-mock 3-jvm 4-core-input 7-handwriting 8-editor 12-prefs-degrade 14-resource"
    "voice|1-lint 2-mock 3-jvm 13-voice 15-asr"
    "resources|1-lint 2-mock 3-jvm 14-resource"
)

usage() {
    awk 'NR > 1 && !/^#/ { exit } NR > 1 { sub(/^# ?/, ""); print }' "$0"
    exit 2
}

LIST_ONLY=0; RESUME=0; FROM_SEG=""; PROFILE="daily"; PROFILE_EXPLICIT=0
LOCK_HELD=0; POSITIONAL=(); RELEASE_EVIDENCE=0; STALE_ONLY=0; PARALLEL_SERIALS=""
ORIG_ARGS=("$@")
while [[ $# -gt 0 ]]; do
    case "$1" in
        --list) LIST_ONLY=1 ;;
        --resume) RESUME=1 ;;
        --release-evidence) RELEASE_EVIDENCE=1 ;;
        --stale) STALE_ONLY=1 ;;
        --parallel-serials) [[ $# -ge 2 ]] || { echo "--parallel-serials needs comma-separated serials" >&2; usage; }; PARALLEL_SERIALS="$2"; shift ;;
        --gate-lock-held) LOCK_HELD=1 ;;
        --from) [[ $# -ge 2 ]] || { echo "--from needs a segment label" >&2; usage; }; FROM_SEG="$2"; shift ;;
        --profile) [[ $# -ge 2 ]] || { echo "--profile needs a name" >&2; usage; }; PROFILE="$2"; PROFILE_EXPLICIT=1; shift ;;
        -h|--help) usage ;;
        -*) echo "unknown flag: $1" >&2; usage ;;
        *) POSITIONAL+=("$1") ;;
    esac
    shift
done

if [[ "$PROFILE_EXPLICIT" == "0" && ( ${#POSITIONAL[@]} -gt 0 || -n "$FROM_SEG" || "$STALE_ONLY" == "1" ) ]]; then
    PROFILE="full"
fi

if [[ "$LIST_ONLY" == "1" ]]; then
    echo "segments:"
    printf '  %s\n' "${SEGMENTS[@]%%|*}"
    echo "profiles:"
    printf '  %s\n' "${PROFILES[@]%%|*}"
    exit 0
fi

if [[ "$RELEASE_EVIDENCE" == "1" ]]; then
    exec python3 "$HERE/gate-evidence.py" check --for-ref "${FEELIME_EVIDENCE_REF:-HEAD}"
fi

if [[ "$STALE_ONLY" == "1" ]]; then
    if [[ ${#POSITIONAL[@]} -gt 0 || -n "$FROM_SEG" ]]; then
        echo "--stale cannot be combined with positional segments or --from" >&2
        usage
    fi
    stale_json=$(python3 "$HERE/gate-evidence.py" check --for-ref "${FEELIME_EVIDENCE_REF:-HEAD}" --json || true)
    mapfile -t POSITIONAL < <(python3 -c 'import json,sys; print("\n".join(json.loads(sys.argv[1])["must_run"]))' "$stale_json")
    if [[ ${#POSITIONAL[@]} -eq 0 ]]; then
        echo "READY: no stale/due segments to run"
        exit 0
    fi
    echo "stale/due segments selected (${#POSITIONAL[@]}): ${POSITIONAL[*]}"
fi

# ---- 解析目标段列表 ----
selected_names=()
if [[ "$PROFILE" != "full" ]]; then
    profile_line=""
    for entry in "${PROFILES[@]}"; do
        [[ "${entry%%|*}" == "$PROFILE" ]] && profile_line="${entry#*|}"
    done
    [[ -n "$profile_line" ]] || { echo "unknown profile: $PROFILE" >&2; usage; }
    read -ra selected_names <<<"$profile_line"
fi
if [[ ${#POSITIONAL[@]} -gt 0 ]]; then
    if [[ "$PROFILE" != "full" ]]; then
        for seg in "${POSITIONAL[@]}"; do
            dup=0
            for have in "${selected_names[@]}"; do
                [[ "$have" == "$seg" ]] && { dup=1; break; }
            done
            [[ "$dup" == "0" ]] && selected_names+=("$seg")
        done
        echo "selection: --profile $PROFILE core + extra: ${POSITIONAL[*]}"
    else
        selected_names=("${POSITIONAL[@]}")
    fi
fi

segment_enabled() {
    local label="$1"
    if [[ ${#selected_names[@]} -eq 0 ]]; then return 0; fi
    for want in "${selected_names[@]}"; do
        [[ "$label" == "$want" || "$label" == "$want"* ]] && return 0
    done
    return 1
}

if [[ ${#POSITIONAL[@]} -gt 0 ]]; then
    for want in "${POSITIONAL[@]}"; do
        hit=0
        for entry in "${SEGMENTS[@]}"; do
            label="${entry%%|*}"
            [[ "$label" == "$want" || "$label" == "$want"* ]] && { hit=1; break; }
        done
        [[ "$hit" == "1" ]] || { echo "unknown segment: $want" >&2; usage; }
    done
fi
if [[ -n "$FROM_SEG" && ( ${#POSITIONAL[@]} -gt 0 || "$PROFILE" != "full" ) ]]; then
    echo "--from cannot be combined with positional segments or --profile" >&2
    usage
fi
if [[ -n "$FROM_SEG" ]]; then
    selected_names=()
    seen_from=0
    filtered=()
    for entry in "${SEGMENTS[@]}"; do
        label="${entry%%|*}"
        [[ "$label" == "$FROM_SEG" || "$label" == "$FROM_SEG"* ]] && seen_from=1
        if [[ "$seen_from" == "1" ]]; then filtered+=("$label"); fi
    done
    [[ "$seen_from" == "1" ]] || { echo "unknown --from segment: $FROM_SEG" >&2; usage; }
    selected_names=("${filtered[@]}")
fi

# 检查选中的段是否需要设备（纯 local profile 无需 ADB/APK！）
NEEDS_DEVICE=0
for entry in "${SEGMENTS[@]}"; do
    label="${entry%%|*}"
    kind="${entry#*|}"
    if segment_enabled "$label" && [[ "$kind" != "local" ]]; then
        NEEDS_DEVICE=1
        break
    fi
done

# ---- 多模拟器并行编排（--parallel-serials s1,s2,...）----
if [[ -n "$PARALLEL_SERIALS" ]]; then
    IFS=',' read -ra SERIALS <<<"$PARALLEL_SERIALS"
    [[ ${#SERIALS[@]} -ge 2 ]] || { echo "--parallel-serials needs at least 2 serials" >&2; exit 2; }
    : "${FEELIME_VERIFY_APK:?FEELIME_VERIFY_APK is required}"
    local_segs=(); dev_segs=()
    for entry in "${SEGMENTS[@]}"; do
        label="${entry%%|*}"; kind="${entry#*|}"
        segment_enabled "$label" || continue
        if [[ "$kind" == "local" ]]; then local_segs+=("$label"); else dev_segs+=("$label"); fi
    done
    par_t0=$(date +%s)
    if [[ ${#local_segs[@]} -gt 0 ]]; then
        echo "== parallel-gate: running local segments first: ${local_segs[*]} =="
        bash "$0" "${local_segs[@]}"
    fi
    if [[ ${#dev_segs[@]} -eq 0 ]]; then
        echo "GATE_OK (local only)"
        exit 0
    fi
    # 按轮询把设备段均匀分给各模拟器（重量级段 4/9/11/10 分散到不同桶）
    declare -a BUCKETS
    for ((i=0; i<${#SERIALS[@]}; i++)); do BUCKETS[$i]=""; done
    for ((i=0; i<${#dev_segs[@]}; i++)); do
        idx=$((i % ${#SERIALS[@]}))
        BUCKETS[$idx]="${BUCKETS[$idx]} ${dev_segs[$i]}"
    done
    LOG_DIR=$(mktemp -d /tmp/feelime-par-gate.XXXXXX)
    echo "== parallel-gate: fanning out ${#dev_segs[@]} device segments across ${#SERIALS[@]} devices (logs: $LOG_DIR) =="
    pids=(); active_serials=()
    for ((i=0; i<${#SERIALS[@]}; i++)); do
        read -ra bsegs <<<"${BUCKETS[$i]}"
        [[ ${#bsegs[@]} -gt 0 ]] || continue
        s="${SERIALS[$i]}"
        log="$LOG_DIR/${s}.log"
        echo "  [$s] -> ${bsegs[*]}"
        extra_flags=()
        [[ "$RESUME" == "1" ]] && extra_flags+=("--resume")
        ( FEELIME_ADB_SERIAL="$s" bash "$0" "${extra_flags[@]}" "${bsegs[@]}" ) >"$log" 2>&1 &
        pids+=($!)
        active_serials+=("$s")
    done
    par_rc=0
    for ((i=0; i<${#pids[@]}; i++)); do
        s="${active_serials[$i]}"
        log="$LOG_DIR/${s}.log"
        if wait "${pids[$i]}"; then
            echo "== [$s] PASS =="
            tail -n 20 "$log" | sed "s/^/  [$s] /"
        else
            rc=$?
            echo "== [$s] FAILED (rc=$rc; full log: $log) ==" >&2
            tail -n 40 "$log" | sed "s/^/  [$s] /" >&2
            [[ "$par_rc" == "0" || "$rc" != "3" ]] && par_rc=$rc
        fi
    done
    echo "== parallel-gate total wall time: $(( $(date +%s) - par_t0 ))s =="
    if [[ "$par_rc" == "0" ]]; then
        rm -rf "$LOG_DIR"
        echo "GATE_OK"
    fi
    exit "$par_rc"
fi

if [[ "$NEEDS_DEVICE" == "1" ]]; then
    : "${FEELIME_ADB_SERIAL:?FEELIME_ADB_SERIAL is required (adb serial of the test device)}"
    : "${FEELIME_VERIFY_APK:?FEELIME_VERIFY_APK is required (exact installed APK)}"

    FEELIME_PKG_RESOLVED="${FEELIME_PKG:-}"
    if [ -z "$FEELIME_PKG_RESOLVED" ]; then
        if adb -s "$FEELIME_ADB_SERIAL" shell pm list packages 2>/dev/null \
            | grep -q '^package:com\.feelime\.ime\.dev$'; then
            FEELIME_PKG_RESOLVED=com.feelime.ime.dev
        else
            FEELIME_PKG_RESOLVED=com.feelime.ime
        fi
    fi
    PKG="$FEELIME_PKG_RESOLVED"
    if [ "$PKG" = com.feelime.ime ]; then
        IME_SVC="$PKG/.FeelimeService"
    else
        IME_SVC="$PKG/com.feelime.ime.FeelimeService"
    fi

    GATE_LOCK="/tmp/feelime-gate-${FEELIME_ADB_SERIAL}.lock"
    if [[ "${FEELIME_DEVICE_NO_APP_RESET:-0}" == "1" ]]; then
        echo "run-all requires a resettable device; use an isolated emulator for the gate." >&2
        exit 2
    fi
    if [[ "$LOCK_HELD" != "1" ]]; then
        exec 9>"$GATE_LOCK"
        flock -n 9 || { echo "another gate/driver holds $GATE_LOCK - refusing to interleave" >&2; exit 3; }
        exec 9>&-
        exec flock --close -n "$GATE_LOCK" bash "$0" --gate-lock-held "${ORIG_ARGS[@]}"
    fi
    [[ -f "$FEELIME_VERIFY_APK" ]] || { echo "verification APK is missing: $FEELIME_VERIFY_APK" >&2; exit 2; }
    if segment_enabled "13-voice"; then
        python3 - "$FEELIME_VERIFY_APK" <<'PYVOICE'
import json, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as apk:
    models = json.loads(apk.read("assets/models/manifest.json"))["models"]
    paths = ["assets/" + file["path"] for model in models
             if model["role"] == "asr-streaming" for file in model["files"]]
    names = set(apk.namelist())
    if not paths or any(path not in names for path in paths):
        sys.exit("13-voice requires bundled streaming models. "
                 "Build with -PfeelimeModels=full; the gate reset clears downloaded models.")
PYVOICE
    fi
    apk_sha=$(sha256sum "$FEELIME_VERIFY_APK" | awk '{print $1}')
    device_apk_path=$(adb -s "$FEELIME_ADB_SERIAL" shell pm path "$PKG" | sed -n 's/^package://p' | tr -d '\r' | head -1)
    [[ -n "$device_apk_path" ]] || { echo "Feelime is not installed on the target" >&2; exit 2; }
    device_apk_sha=$(adb -s "$FEELIME_ADB_SERIAL" shell sha256sum "$device_apk_path" | awk '{print $1}')
    [[ "$apk_sha" == "$device_apk_sha" ]] || {
        echo "installed APK does not match FEELIME_VERIFY_APK" >&2
        exit 2
    }
    echo "installed APK identity verified: $apk_sha"
    STATE_FILE="/tmp/feelime-gate-state-${FEELIME_ADB_SERIAL}.json"
else
    apk_sha="local-only"
    STATE_FILE="/tmp/feelime-gate-state-local.json"
fi

git_sha=$(git -C "$HERE/../.." rev-parse HEAD 2>/dev/null || echo "unknown")
gate_env_sha() {
    python3 - "$HERE/../.." "${FEELIME_ASR_FIXTURE:-}" <<'PYEOF2'
import hashlib, os, subprocess, sys
repo, fixture = sys.argv[1], sys.argv[2]
h = hashlib.sha256()
try:
    out = subprocess.run(
        ["git", "-C", repo, "status", "--porcelain=v1", "-z", "--untracked-files=all"],
        capture_output=True, timeout=30).stdout
except Exception:
    print("poisoned-git"); sys.exit(0)
if not out and subprocess.run(["git", "-C", repo, "rev-parse", "--git-dir"],
                              capture_output=True).returncode != 0:
    print("poisoned-not-a-repo"); sys.exit(0)
for record in out.split(b"\0"):
    if not record: continue
    entry = record.decode("utf-8", "surrogateescape")
    status, path = entry[:2], entry[3:]
    if status.startswith("R"):
        path = path.split("\0")[0]
    h.update(status.encode("utf-8", "surrogateescape"))
    h.update(path.encode("utf-8", "surrogateescape"))
    full = os.path.join(repo, path)
    if status.strip().lstrip("RCA") == "D" or not os.path.exists(full):
        h.update(b"missing"); continue
    try:
        with open(full, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                h.update(chunk)
    except OSError:
        h.update(b"unreadable")
if fixture and os.path.isfile(fixture):
    h.update(b"fixture")
    try:
        with open(fixture, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                h.update(chunk)
    except OSError:
        h.update(b"fixture-unreadable")
else:
    h.update(b"fixture-missing")
h.update(os.environ.get("FEELIME_GATE_NO_RESET", "0").encode())
h.update(os.environ.get("FEELIME_GATE_RETRIES", "").encode())
print(h.hexdigest()[:12])
PYEOF2
}
tree_sha=$(gate_env_sha)
run_fingerprint="$apk_sha $git_sha $tree_sha"

state_load() {
    if [[ "$RESUME" == "1" && -f "$STATE_FILE" ]] \
        && grep -qF "\"fingerprint\": \"$run_fingerprint\"" "$STATE_FILE"; then
        return 0
    fi
    echo "{\"fingerprint\": \"$run_fingerprint\", \"done\": []}" > "$STATE_FILE"
    return 1
}
state_done() { [[ -f "$STATE_FILE" ]] && grep -qF "\"$1\"" "$STATE_FILE"; }
state_mark() {
    python3 - "$STATE_FILE" "$1" "$run_fingerprint" <<'PY'
import json, os, sys
path, seg, fingerprint = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    data = json.load(open(path))
    if data.get("fingerprint") != fingerprint:
        raise ValueError("fingerprint mismatch")
except Exception:
    data = {"fingerprint": fingerprint, "done": []}
if seg not in data["done"]:
    data["done"].append(seg)
tmppath = path + ".tmp"
json.dump(data, open(tmppath, "w"))
os.replace(tmppath, path)
PY
}

had_resume_state=$( [[ -f "$STATE_FILE" ]] && grep -cF "\"fingerprint\": \"$run_fingerprint\"" "$STATE_FILE" || true )
state_load || true
if [[ "$RESUME" == "1" && "$had_resume_state" == "0" ]]; then
    echo "--resume: no matching state (fingerprint changed or first run); starting fresh"
fi

GRADLE_AAPT_ARGS=()
if [[ -n "${FEELIME_AAPT2:-}" ]]; then
    GRADLE_AAPT_ARGS+=("-Pandroid.aapt2FromMavenOverride=$FEELIME_AAPT2")
fi

DEVICE_SUITE_RETRIES=${FEELIME_GATE_RETRIES:-2}
RETRIED_STEPS=()

settle_device() {
    local i dump btn bounds
    for i in $(seq 1 60); do
        [[ "$(adb -s "$FEELIME_ADB_SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '[:space:]')" == "1" ]] && break
        sleep 5
    done
    adb -s "$FEELIME_ADB_SERIAL" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
    for i in 1 2 3 4 5; do
        dump=$(adb -s "$FEELIME_ADB_SERIAL" exec-out uiautomator dump /dev/tty 2>/dev/null || true)
        btn=$(grep -oE '<node [^>]*text="(Wait|等待)"[^>]*/>' <<<"$dump" | head -1 || true)
        [[ -z "$btn" ]] && return 0
        bounds=$(sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' <<<"$btn")
        [[ -z "$bounds" ]] && return 0
        read -r x1 y1 x2 y2 <<<"$bounds" || true
        echo "settle: dismissing an ANR dialog (tap Wait)"
        adb -s "$FEELIME_ADB_SERIAL" shell input tap $((( x1 + x2 ) / 2)) $((( y1 + y2 ) / 2))
        sleep 5
    done
}

pin_hwkb_form() {
    local b64
    b64=$(printf "%s" "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"feelime_hwkb_form\">full</string></map>" | base64 -w0)
    adb -s "$FEELIME_ADB_SERIAL" shell \
        "echo $b64 | base64 -d > /data/local/tmp/hwkb_pin.xml && run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/hwkb_pin.xml shared_prefs/feelime_keyboard.xml'" \
        >/dev/null 2>&1 || true
    if ! adb -s "$FEELIME_ADB_SERIAL" shell "run-as $PKG cat shared_prefs/feelime_keyboard.xml" \
        2>/dev/null | grep -q 'feelime_hwkb_form">full'; then
        echo "reset: hwkb form pin failed - full-keyboard segments will fail" >&2
        exit 2
    fi
}

reset_device() {
    echo "reset: pm clear + regrant + IME re-select (baseline restore)"
    adb -s "$FEELIME_ADB_SERIAL" shell pm clear "$PKG" >/dev/null \
        || { echo "reset: pm clear failed - is $FEELIME_ADB_SERIAL alive?" >&2; exit 2; }
    adb -s "$FEELIME_ADB_SERIAL" shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    pin_hwkb_form
    adb -s "$FEELIME_ADB_SERIAL" shell \
        "ime enable $IME_SVC >/dev/null 2>&1 || true; ime set $IME_SVC && settings put global hide_error_dialogs 1 && settings put system accelerometer_rotation 0 && settings put system user_rotation 0 && svc power stayon true" \
        >/dev/null || { echo "reset: ime set failed - the keyboard cannot come up" >&2; exit 2; }
}

sweep_device() {
    if adb -s "$FEELIME_ADB_SERIAL" shell dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
        adb -s "$FEELIME_ADB_SERIAL" shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
        sleep 0.6
    fi
    adb -s "$FEELIME_ADB_SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
    for _ in 1 2 3; do
        pidof_out=$(adb -s "$FEELIME_ADB_SERIAL" shell pidof "$PKG" 2>/dev/null | tr -d '[:space:]') || true
        if [[ -z "$pidof_out" ]]; then break; fi
        sleep 0.6
    done
    adb -s "$FEELIME_ADB_SERIAL" shell \
        "run-as $PKG sh -c 'rm -f shared_prefs/*.xml shared_prefs/*.xml.bak'" \
        >/dev/null 2>&1 || { echo "sweep: prefs cleanup failed" >&2; return 1; }
    pin_hwkb_form
    # Re-stop after writing clean prefs so an auto-rebound IME process cannot
    # hold stale in-memory SharedPreferences into the next suite.
    adb -s "$FEELIME_ADB_SERIAL" shell "am force-stop $PKG; settings put global hide_error_dialogs 1" >/dev/null 2>&1 || true
}

EMU_ERR_COUNT=0
graphics_health_check() {
    [[ -n "${FEELIME_EMU_LOG:-}" && -f "$FEELIME_EMU_LOG" ]] || return 0
    local n
    n=$(grep -c "bad color buffer" "$FEELIME_EMU_LOG" 2>/dev/null) || n=0
    if [[ "$n" -gt "$EMU_ERR_COUNT" ]]; then
        echo "WARNING: emulator graphics channel is degrading (bad-color-buffer ${EMU_ERR_COUNT} -> ${n})." >&2
        if [[ -n "${FEELIME_EMU_RESTART_CMD:-}" ]]; then
            echo "         restarting the emulator at this segment boundary..." >&2
            adb -s "$FEELIME_ADB_SERIAL" emu kill >/dev/null 2>&1 || true
            sleep 4
            bash -c "$FEELIME_EMU_RESTART_CMD" || { echo "emulator restart command failed" >&2; exit 2; }
            settle_device
            echo "         emulator restarted (graphics state fresh)."
        fi
    fi
    EMU_ERR_COUNT=$n
}

run_suite() {
    local label="$1"; shift
    local attempt
    for attempt in 0 $(seq 1 "$DEVICE_SUITE_RETRIES"); do
        if [[ "$attempt" != "0" ]]; then
            if ! adb -s "$FEELIME_ADB_SERIAL" get-state >/dev/null 2>&1; then
                echo "RETRY-ABORT [$label]: device $FEELIME_ADB_SERIAL is gone; restart it, then rerun with --resume" >&2
                return 1
            fi
            echo "RETRY $attempt/$DEVICE_SUITE_RETRIES [$label]: previous attempt failed - rerunning"
            sweep_device
            settle_device
        fi
        # 刚做过 reset_device / sweep_device，传 PRE_SWEPT=1 让 prepare() 跳过重复 force-stop+pin
        if FEELIME_GATE_PRE_SWEPT=1 "$@"; then
            if [[ "$attempt" != "0" ]]; then
                RETRIED_STEPS+=("$label (passed on retry $attempt)")
            fi
            return 0
        fi
        sleep 3
    done
    echo "STILL FAILING after $DEVICE_SUITE_RETRIES retries [$label]" >&2
    return 1
}

# 域内多子脚本串行运行：每个子脚本独立重试+清 prefs，不连坐已通过的兄弟脚本
run_domain_scripts() {
    local domain="$1"; shift
    local sc sub_label sub_t0
    for sc in "$@"; do
        sub_label="${domain}:${sc}"
        sub_t0=$(date +%s)
        echo "  -> $sub_label"
        run_suite "$sub_label" python3 "$HERE/$sc"
        echo "  <- $sub_label: $(( $(date +%s) - sub_t0 ))s"
        sweep_device
        graphics_health_check
    done
}

print_retry_summary() {
    if [[ "${#RETRIED_STEPS[@]}" -gt 0 ]]; then
        echo "${#RETRIED_STEPS[@]} step(s) only passed on retry (flaky clues):"
        printf '  - %s\n' "${RETRIED_STEPS[@]}"
    fi
}

print_duration_summary() {
    [[ "${#SEG_DUR[@]}" -gt 0 ]] || return 0
    local total=0 label
    echo "per-segment wall time (this run, slowest first):"
    for label in "${!SEG_DUR[@]}"; do
        printf '%d\t%s\n' "${SEG_DUR[$label]}" "$label"
    done | sort -rn | while IFS=$'\t' read -r dur name; do
        printf '  %6ds  %s\n' "$dur" "$name"
    done
    for label in "${!SEG_DUR[@]}"; do
        total=$((total + SEG_DUR[$label]))
    done
    printf '  %6ds  = executed segments total\n' "$total"
    printf '  %6ds  = whole gate (incl. reset/settle/ASR)\n' "$(( $(date +%s) - gate_t0 ))"
}

run_local_lint() {
    node "$HERE/css_lint.js"
    node -e "require('$HERE/check_legacy_web.js')"
    python3 "$HERE/../generate-keyboard-data.py" --check
    python3 "$HERE/../generate-agent-skills.py" --check
    python3 "$HERE/../generate-phrase-initials.py" --check
}

run_local_mock() {
    python3 "$HERE/test_device_no_reset.py"
    FEELIME_SKIP_LEGACY_CHECK=1 node "$HERE/mock_bridge_tests.js"
    FEELIME_SKIP_LEGACY_CHECK=1 node "$HERE/mock_settings_tests.js"
    node "$HERE/calculator_tests.js"
    node "$HERE/bridge_surface_check.js"
    python3 "$HERE/test_devtools_ports.py"
}

run_local_jvm() {
    local task=":app:testDirectDebugUnitTest"
    if [[ "${FEELIME_JVM_ALL_FLAVORS:-0}" == "1" ]]; then
        task="testDebugUnitTest"
    fi
    if [[ -n "${FEELIME_BUILDER_SSH:-}" ]]; then
        BUILDER_DIR="${FEELIME_BUILDER_DIR:-~/code/feelime}"
        ssh "$FEELIME_BUILDER_SSH" "cd $BUILDER_DIR && ANDROID_HOME=\${FEELIME_BUILDER_SDK:-/opt/android-sdk} ./gradlew -q $task" >/dev/null
    else
        (cd "$HERE/../.." && ./gradlew -q "${GRADLE_AAPT_ARGS[@]}" "$task")
    fi
    echo "JVM suites green ($task)"
}

run_asr() {
    if [[ -z "${FEELIME_ASR_FIXTURE:-}" || ! -f "$FEELIME_ASR_FIXTURE" ]]; then
        echo "== 15-asr: BLOCKED（FEELIME_ASR_FIXTURE 不存在: ${FEELIME_ASR_FIXTURE:-<unset>}；本段未验证，不记绿） =="
        ASR_BLOCKED=1
        return 0
    fi
    if [[ "$(adb -s "$FEELIME_ADB_SERIAL" shell getprop ro.kernel.qemu | tr -d '[:space:]')" == "1" ]]; then
        echo "AVD detected: single ASR correctness smoke (perf gate is physical-device only)."
        ANDROID_SERIAL="$FEELIME_ADB_SERIAL" bash "$HERE/../research/run-asr-regression.sh" \
            --runs 1 --fixture "$FEELIME_ASR_FIXTURE" --waive-perf-gate
    else
        ANDROID_SERIAL="$FEELIME_ADB_SERIAL" bash "$HERE/../research/run-asr-regression.sh" \
            --runs 5 --fixture "$FEELIME_ASR_FIXTURE"
    fi
}

ASR_BLOCKED=0
ACTIVE_SEG=""
ACTIVE_T0=0
trap 'rc=$?; if [[ "$rc" != "0" && "$rc" != "3" ]]; then
        if [[ -n "$ACTIVE_SEG" ]]; then
            SEG_DUR["$ACTIVE_SEG (FAILED)"]=$(( $(date +%s) - ACTIVE_T0 ))
        fi
        echo "GATE FAILED (rc=$rc)"
        print_retry_summary
        print_duration_summary
    fi' EXIT

device_reset_pending=1
skipped=0
executed=0
declare -A SEG_DUR
gate_t0=$(date +%s)

for entry in "${SEGMENTS[@]}"; do
    label="${entry%%|*}"
    kind="${entry#*|}"
    segment_enabled "$label" || continue
    if state_done "$label"; then
        echo "== $label: already green in state file, skipping (--resume) =="
        skipped=$((skipped + 1))
        continue
    fi
    seg_t0=$(date +%s)
    ACTIVE_SEG="$label"; ACTIVE_T0=$seg_t0
    case "$kind" in
        local)
            echo "== $label =="
            case "$label" in
                "1-lint") run_local_lint ;;
                "2-mock") run_local_mock ;;
                "3-jvm")  run_local_jvm ;;
            esac
            ;;
        device)
            # 6-chinese-modes（T9 排名校验）需要干净的 Rime 学习词库基线，
            # 因此除首次 reset 外，进入 6-chinese-modes 前也做一次 clean reset。
            if [[ "${FEELIME_GATE_NO_RESET:-0}" != "1" && ( "$device_reset_pending" == "1" || "$label" == "6-chinese-modes" ) ]]; then
                if [[ "$device_reset_pending" == "1" ]]; then
                    settle_device
                fi
                reset_device
                device_reset_pending=0
            fi
            echo "== $label =="
            case "$label" in
                "4-core-input")
                    run_domain_scripts "$label" \
                        device_verify.py \
                        device_extended_verify.py \
                        device_caps_flick_verify.py ;;
                "5-gestures")
                    run_domain_scripts "$label" \
                        device_gesture_verify.py \
                        device_backspace_delete_verify.py \
                        device_candidate_delete_verify.py ;;
                "6-chinese-modes")
                    run_domain_scripts "$label" \
                        device_t9_verify.py \
                        device_stroke_verify.py \
                        device_keymap_verify.py ;;
                "7-handwriting")
                    run_domain_scripts "$label" \
                        device_handwriting_verify.py ;;
                "8-editor")
                    run_domain_scripts "$label" \
                        device_editor_verify.py \
                        device_editor_modes_verify.py ;;
                "9-panels")
                    run_domain_scripts "$label" \
                        device_panel_verify.py \
                        device_settings_phrases_verify.py \
                        device_phrase_codes_verify.py \
                        device_clipboard_suggestion_verify.py \
                        device_clipboard_edit_verify.py ;;
                "10-control-tools")
                    run_domain_scripts "$label" \
                        device_control_layer_verify.py \
                        device_control_switch_verify.py \
                        device_fn_custom_verify.py \
                        device_calculator_verify.py ;;
                "11-layout-appearance")
                    run_domain_scripts "$label" \
                        device_candidate_pool_verify.py \
                        device_height_card_verify.py \
                        device_replay_geometry_verify.py \
                        device_appearance_verify.py ;;
                "12-prefs-degrade")
                    run_domain_scripts "$label" \
                        device_input_prefs_verify.py \
                        device_feel_degrade_verify.py ;;
                "13-voice")
                    run_domain_scripts "$label" \
                        device_voice_hold_verify.py ;;
                "14-resource")
                    run_suite "$label" python3 "$HERE/device_resource_verify.py" --apk "$FEELIME_VERIFY_APK"
                    sweep_device
                    graphics_health_check ;;
                *) echo "unknown device segment: $label" >&2; exit 2 ;;
            esac
            ;;
        asr)
            echo "== $label =="
            run_asr
            ;;
    esac
    if [[ "$ASR_BLOCKED" == "1" && "$label" == "15-asr" ]]; then
        :
    else
        state_mark "$label"
        python3 "$HERE/gate-evidence.py" record --label "$label" \
            --result PASS --git-sha "$git_sha" --apk-sha "$apk_sha" \
            --dur "$(( $(date +%s) - seg_t0 ))" || true
    fi
    SEG_DUR[$label]=$(($(date +%s) - seg_t0))
    echo "-- $label: ${SEG_DUR[$label]}s"
    executed=$((executed + 1))
done

if [[ ${#selected_names[@]} -gt 0 && "$executed" -eq 0 && "$skipped" -eq 0 ]]; then
    echo "no segment ran for the given selection - refusing to report green" >&2
    exit 2
fi

print_retry_summary
print_duration_summary
if [[ "$skipped" -gt 0 ]]; then
    echo "$skipped segment(s) skipped via --resume state"
fi
if [[ "$ASR_BLOCKED" == "1" ]]; then
    echo "GATE_BLOCKED: 15-asr 未验证（fixture 缺失），补齐后 --resume 会重跑"
    exit 3
fi
echo "GATE_OK"
