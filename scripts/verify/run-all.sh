#!/usr/bin/env bash
# Full verification gate (docs/testing/verification.md). All environment-specific
# values come from required environment variables — no real
# hostnames, serials or paths are stored in the repo:
#   FEELIME_ADB_SERIAL  adb serial of the connected test device
#   FEELIME_VERIFY_APK  exact main APK already installed on the test device
#   FEELIME_ASR_FIXTURE frozen 16 kHz WAV used by the ASR gate
#   FEELIME_BUILDER_SSH ssh target of the build host (optional; JVM suites only)
#   FEELIME_AAPT2       real AAPT2 executable (optional local Gradle override)
#
# 用法（2026-09 评审落地：状态隔离 + 断点续跑 + 敏感度分层）:
#   run-all.sh                      daily gate（默认；全量请显式 --profile full）
#   run-all.sh --list               列出全部段与 profiles
#   run-all.sh 9n 9j                只跑指定段（label 前缀匹配，含本地段）
#   run-all.sh --from 9g            从某段跑到尾
#   run-all.sh --resume             按状态文件跳过已绿段（qemu 死亡/中断后续跑）
#   run-all.sh --profile quick      按 profile 选段（quick/keyboard-js/native-engine/
#                                   kotlin-service/voice/resources/full）
#   FEELIME_GATE_RETRIES            单段额外整跑重试次数（默认 2）
#   FEELIME_GATE_NO_RESET=1         跳过开头基线复位（调试用；不保证套件间隔离）
#   FEELIME_EMU_LOG                 模拟器日志路径（可选；开启图形通道病态检测，
#                                   SwiftShader 死亡前会刷 bad color buffer）
#   FEELIME_EMU_RESTART_CMD         重启模拟器的命令（可选；配合上一项在段边界
#                                   计划内重启，命令需自行后台化）
#
# 发版证据（15 分钟改造，codex 方案 2026-11-15）：
#   run-all.sh --release-evidence    只查不发：按 gate-trigger-map.json 判定每段
#                                    证据对 HEAD 是否有效（FRESH/STALE/WEEKLY_DUE），
#                                    全部 FRESH 退出 0（READY），否则退出 4 并列出
#                                    须补跑段。不碰设备，无需 ADB 环境变量。
#   每段跑绿后自动追加持久账本（~/.config/feelime/gate-evidence.jsonl，
#   gate-evidence.py record）——跨 commit 的发版证据，与 /tmp 的中断续跑
#   state 是两回事。
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# 设备环境必填校验放在参数解析/--list/--release-evidence 之后（这些
# 模式不碰设备，无 ADB 环境的机器也要能查证据/看帮助）。

# FEELIME_ASR_FIXTURE 不在头部硬性必填（codex review P1 附）：只在
# 本轮选中的段含 asr 时才要求——日常档/单段调试不需要录音。选中后
# 缺失走 BLOCKED（run_asr），未设置在此拦截。
# （PKG/IME_SVC 解析同样后置到设备环境校验之后。）

# ---- 段定义（label|kind）。kind: local | device | asr ----
SEGMENTS=(
    "1/11 css-lint|local"
    "2/11 mock-suites|local"
    "3/11 jvm|local"
    "5/11 base|device"
    "6/11 gesture|device"
    "6b/11 voice-hold|device"
    "7/11 extended|device"
    "8/11 editor|device"
    "9/11 panel|device"
    "9a caps-flick|device"
    "9b settings-phrases|device"
    "9c keymap|device"
    "9d pool|device"
    "9e control-layer|device"
    "9f ctrl-switch|device"
    "9g backspace|device"
    "9h delete|device"
    "9i fn-voice|device"
    "9j height-card|device"
    "9k phrase-codes|device"
    "9l editor-modes|device"
    "9m replay-geometry|device"
    "9n feel-degrade|device"
    "9o input-prefs|device"
    "9p t9|device"
    "9q appearance|device"
    "9r stroke|device"
    "9s handwriting|device"
    "9t clipboard-suggestion|device"
    "9u calculator|device"
    # 注：10/11 的 PSS 内存门在 AVD 上冷启才有效——连跑多段后系统碎片化
    # 会抬 ~10MiB（2026-09-30 实测：冷启绿、35 分钟套件链后红，代码零改
    # 动）。红时先冷启复测再定罪，不要直接放宽 budget（会吃掉真回归）。
    "10/11 resource|device"
    "11/11 asr|asr"
)

# 敏感度 profiles：按改动面选段（评审 P0-3「mock 优先在批次执行层失守」——
# 普通批次的设备验证应该是分层冒烟，不是全量）。
# 2026-11-14 codex 方案落地：所有 profile 自动包含本地三段（css-lint/
# mock/jvm 合计 ~53s，「改资产先跑 mock」从纪律变机制）；新增 daily 档
# （固定核心 ~10min：本地三层+base+gesture+editor+panel+control-layer，
# 预算=核心 596s+按 diff 追加专项 ≤180s+波动 ≤120s）。profile 只是起点，
# 按 diff 映射表（docs/testing/verification.md）追加专项段。
PROFILES=(
    "daily|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 6/11 gesture 8/11 editor 9/11 panel 9e control-layer"
    "quick|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 7/11 extended 9n feel-degrade 9o input-prefs 9/11 panel 9j height-card"
    "input|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 9n feel-degrade 9o input-prefs 9p t9 9q appearance 9r stroke 9s handwriting 9t clipboard-suggestion 9u calculator"
    "keyboard-js|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 7/11 extended 9a caps-flick 9c keymap 9d pool 9u calculator"
    "native-engine|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 7/11 extended 9g backspace 9h delete"
    "kotlin-service|1/11 css-lint 2/11 mock-suites 3/11 jvm 5/11 base 8/11 editor 9n feel-degrade 9s handwriting 10/11 resource"
    "voice|1/11 css-lint 2/11 mock-suites 3/11 jvm 6/11 gesture 6b/11 voice-hold 9i fn-voice 11/11 asr"
    "resources|1/11 css-lint 2/11 mock-suites 3/11 jvm 10/11 resource"
)

usage() {
    # 头注释块到第一个非注释行为止（别把源码当帮助文本打印出去）
    awk 'NR > 1 && !/^#/ { exit } NR > 1 { sub(/^# ?/, ""); print }' "$0"
    exit 2
}

LIST_ONLY=0; RESUME=0; FROM_SEG=""; PROFILE="daily"; PROFILE_EXPLICIT=0; LOCK_HELD=0; POSITIONAL=()
RELEASE_EVIDENCE=0
ORIG_ARGS=("$@")   # 解析循环会 shift 光 $@；flock 重入要带原始参数
while [[ $# -gt 0 ]]; do
    case "$1" in
        --list) LIST_ONLY=1 ;;
        --resume) RESUME=1 ;;
        --release-evidence) RELEASE_EVIDENCE=1 ;;
        --gate-lock-held) LOCK_HELD=1 ;;   # 内部标志：由下面的 flock 包装传入
        --from) [[ $# -ge 2 ]] || { echo "--from needs a segment label" >&2; usage; }; FROM_SEG="$2"; shift ;;
        --profile) [[ $# -ge 2 ]] || { echo "--profile needs a name" >&2; usage; }; PROFILE="$2"; PROFILE_EXPLICIT=1; shift ;;
        -h|--help) usage ;;
        -*) echo "unknown flag: $1" >&2; usage ;;
        *) POSITIONAL+=("$1") ;;
    esac
    shift
done

# 指定段和 --from 仍保留单段调试语义；显式 --profile daily 9d 才合并。
if [[ "$PROFILE_EXPLICIT" == "0" && ( ${#POSITIONAL[@]} -gt 0 || -n "$FROM_SEG" ) ]]; then
    PROFILE="full"
fi

if [[ "$LIST_ONLY" == "1" ]]; then
    echo "segments:"
    printf '  %s\n' "${SEGMENTS[@]%%|*}"
    echo "profiles:"
    printf '  %s\n' "${PROFILES[@]%%|*}"
    exit 0
fi

# 发版证据查询：纯 git/账本操作，不碰设备——放在 ADB/APK 环境校验之前，
# 无设备的机器（或设备正被别的 gate 占着）也能查。
if [[ "$RELEASE_EVIDENCE" == "1" ]]; then
    exec python3 "$HERE/gate-evidence.py" check --for-ref "${FEELIME_EVIDENCE_REF:-HEAD}"
fi

: "${FEELIME_ADB_SERIAL:?FEELIME_ADB_SERIAL is required (adb serial of the test device)}"
: "${FEELIME_VERIFY_APK:?FEELIME_VERIFY_APK is required (exact installed APK)}"

# debug 构建包名带 .dev 后缀（与正式包共存）：FEELIME_PKG 显式指定 >
# 设备装了 .dev 用 .dev > 正式包名（与 device_verify._resolve_pkg 同规）。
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
# shell `ime` 按 flattenToShortString 精确匹配（同 device_verify.IME_SVC）
if [ "$PKG" = com.feelime.ime ]; then
    IME_SVC="$PKG/.FeelimeService"
else
    IME_SVC="$PKG/com.feelime.ime.FeelimeService"
fi

# 并发锁：一台设备同时只允许一个 gate/驱动（2026-09-11 reg1 教训：两个驱动
# 并发打同一台 AVD，全部症状都是打架伪象，整跑作废）。锁由 flock 包装进程
# 持有，不能放在 gate 自己的 fd 上——fd 会被套件子进程继承，任何长命子进程
# （gradle daemon、ssh 控制连接）都会把锁拖过 gate 生命周期，之后这台设备
# 的所有 gate 永远拿不到锁。
GATE_LOCK="/tmp/feelime-gate-${FEELIME_ADB_SERIAL}.lock"
if [[ "${FEELIME_DEVICE_NO_APP_RESET:-0}" == "1" ]]; then
    echo "run-all requires a resettable device; use an isolated emulator for the gate." >&2
    exit 2
fi
if [[ "$LOCK_HELD" != "1" ]]; then
    exec 9>"$GATE_LOCK"
    flock -n 9 || { echo "another gate/driver holds $GATE_LOCK - refusing to interleave" >&2; exit 3; }
    exec 9>&-
    # bash "$0" 中转：脚本未必带可执行位（`bash run-all.sh` 是标准用法）
    # --close：锁 fd 只留在 flock 父进程手里。不带它，gate 派生的一切
    # 后代（含 FEELIME_EMU_RESTART_CMD 重启出的模拟器）都会继承 fd，
    # gate 退出后锁悬在活体进程上，下一次 gate 被拒之门外（2026-09-12）。
    exec flock --close -n "$GATE_LOCK" bash "$0" --gate-lock-held "${ORIG_ARGS[@]}"
fi

selected_names=()
# codex review P1 修复（2026-11-14）：显式 profile 与位置参数取并集去重
# ——「--profile daily 9d」是日常档+追加专项，旧实现位置参数会整个替换
# 掉 profile 选择（固定核心静默丢失，连本地三层一起丢）。纯位置参数
# （无 --profile）保持单段调试语义不变。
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
        # 并集：profile 核心之上追加位置参数（去重）
        for seg in "${POSITIONAL[@]}"; do
            dup=0
            for have in "${selected_names[@]}"; do
                [[ "$have" == "$seg" ]] && { dup=1; break; }
            done
            [[ "$dup" == "0" ]] && selected_names+=("$seg")
        done
        echo "selection: --profile $PROFILE core + extra: ${POSITIONAL[*]}"
    else
        # 纯位置参数：单段调试语义（不含 profile 核心）
        selected_names=("${POSITIONAL[@]}")
    fi
fi

# 把选择条件折算成"每个段是否启用"：--from/--profile 折算出的 selected_names
# 与位置参数走同一条 label 前缀匹配（如 `9n`、`9g`）。
segment_enabled() {
    local label="$1"
    if [[ ${#selected_names[@]} -eq 0 ]]; then return 0; fi
    for want in "${selected_names[@]}"; do
        [[ "$label" == "$want" || "$label" == "$want"* ]] && return 0
    done
    return 1
}

# 未知段名必须响亮报错：静默跑 0 段然后 GATE_OK，等于「绿灯但什么都没测」。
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

# 断点续跑状态：每个段绿了就记一行；--resume 时跳过。换 APK/换 commit/
# 改工作区（套件代码变了，旧绿段不再算数）后状态文件自动作废。
STATE_FILE="/tmp/feelime-gate-state-${FEELIME_ADB_SERIAL}.json"
[[ -f "$FEELIME_VERIFY_APK" ]] || { echo "verification APK is missing: $FEELIME_VERIFY_APK" >&2; exit 2; }
# reset_device clears downloaded models. Check the voice prerequisite before
# running unrelated suites, so a thin APK cannot burn voice-hold retries.
if segment_enabled "6b/11 voice-hold"; then
    python3 - "$FEELIME_VERIFY_APK" <<'PYVOICE'
import json, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as apk:
    models = json.loads(apk.read("assets/models/manifest.json"))["models"]
    paths = ["assets/" + file["path"] for model in models
             if model["role"] == "asr-streaming" for file in model["files"]]
    names = set(apk.namelist())
    if not paths or any(path not in names for path in paths):
        sys.exit("6b/11 voice-hold requires bundled streaming models. "
                 "Build with -PfeelimeModels=full; the gate reset clears downloaded models.")
PYVOICE
fi
apk_sha=$(sha256sum "$FEELIME_VERIFY_APK" | awk '{print $1}')
git_sha=$(git -C "$HERE/../.." rev-parse HEAD 2>/dev/null || echo "unknown")
# 工作区+输入指纹（codex review P1-3/P1-4 重写）：-z NUL 分隔规避
# 引号/转义路径（含空格、中文、` -> `字面量），--untracked-files=all
# 展开 untracked 目录（旧输出 `?? dir/` 折叠成一条、内容变化不翻指纹）；
# 单个 python 进程流式计算（状态+路径+类型+内容哈希），避免每文件两个
# 外部进程。失败时输出 poisoned 值——指纹异常必须让续跑失效（codex：
# 禁止复用旧状态），而不是拿固定占位值继续。fixture 与运行配置一并
# 纳入：ASR 绿后换录音/删录音，旧绿段不得被沿用。
gate_env_sha() {
    python3 - "$HERE/../.." "${FEELIME_ASR_FIXTURE:-}" <<'PYEOF2'
import hashlib, os, subprocess, sys
repo, fixture = sys.argv[1], sys.argv[2]
h = hashlib.sha256()
try:
    out = subprocess.run(
        ["git", "-C", repo, "status", "--porcelain=v1", "-z",
         "--untracked-files=all"],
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
        # rename 记录尾随第二个 NUL 字段=新路径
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
# fixture：存在则哈希内容，缺失编码为 blocked（缺失→存在会翻转）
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
# 影响语义的运行配置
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

state_done() {
    [[ -f "$STATE_FILE" ]] && grep -qF "\"$1\"" "$STATE_FILE"
}

state_mark() {
    # 文件被外部清掉（别的主机进程打扫 /tmp、或另一个 agent 误删）时降级重建
    # 而不是炸掉整跑：段本身已经绿了，丢的只是之前的记录（stderr 明说）。
    python3 - "$STATE_FILE" "$1" "$run_fingerprint" <<'PY'
import json, os, sys
path, seg, fingerprint = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    data = json.load(open(path))
    if data.get("fingerprint") != fingerprint:
        raise ValueError("fingerprint mismatch")
except Exception:
    print(f"state file {path} missing/foreign - recreated "
          f"(earlier segment marks lost)", file=sys.stderr)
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

local_apk_sha="$apk_sha"
device_apk_path=$(adb -s "$FEELIME_ADB_SERIAL" shell pm path "$PKG" | sed -n 's/^package://p' | tr -d '\r' | head -1)
[[ -n "$device_apk_path" ]] || { echo "Feelime is not installed on the target" >&2; exit 2; }
device_apk_sha=$(adb -s "$FEELIME_ADB_SERIAL" shell sha256sum "$device_apk_path" | awk '{print $1}')
[[ "$local_apk_sha" == "$device_apk_sha" ]] || {
    echo "installed APK does not match FEELIME_VERIFY_APK" >&2
    exit 2
}
echo "installed APK identity verified: $local_apk_sha"

GRADLE_AAPT_ARGS=()
if [[ -n "${FEELIME_AAPT2:-}" ]]; then
    GRADLE_AAPT_ARGS+=("-Pandroid.aapt2FromMavenOverride=$FEELIME_AAPT2")
fi

# Device suites flake on transient emulator/host state (a11y dumps, system
# ANR dialogs, screenshot hiccups, cross-suite panel residue) - observed as
# whole-suite failures that pass on an immediate standalone rerun. Re-run a
# failed suite whole, at most FEELIME_GATE_RETRIES extra times (default 2).
# A dead emulator must fail loudly instead of burning retries, and every
# retry that turned a step green is reported in the summary so a green gate
# stays honest.
DEVICE_SUITE_RETRIES=${FEELIME_GATE_RETRIES:-2}
RETRIED_STEPS=()

# A freshly (re)booted emulator can sit behind a SystemUI ANR dialog, which
# blocks the fixtures' editor focus ("test field not found" in every suite).
# Dismiss it deterministically instead of burning suite retries on it.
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
        sleep 6
    done
}

# 基线复位（每个 gate 一次，2026-09-11 评审 P0-1）：设备持久状态是今天
# 最大的假失败源（feel_hold_ms=600 残留把弹层用例全灭、height pref 让
# 候选池假回归、语音浮层泄漏污染下一个套件）。pm clear 一次性抹掉
# prefs/localStorage/热更 inbox/用户词库，之后重授权、重选 IME、关旋转。
reset_device() {
    echo "reset: pm clear + regrant + IME re-select (baseline restore)"
    # 关键步骤失败要带语境退出，不能让 set -e 在这里无声整跑退出
    # （pm clear 也会抹掉 files/ 下下载/导入的模型：全量 APK 走 assets 内置
    # 模型不受影响；thin 构建在 reset 后语音段会因无模型挂——用全量 APK 是
    # 本 gate 的前置）。
    adb -s "$FEELIME_ADB_SERIAL" shell pm clear "$PKG" >/dev/null \
        || { echo "reset: pm clear failed - is $FEELIME_ADB_SERIAL alive?" >&2; exit 2; }
    adb -s "$FEELIME_ADB_SERIAL" shell pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    # #H 形态钉 full 必须在 ime set 之前（codex 复审 P2：ime set 会拉起
    # IME 进程，SharedPreferences 启动加载后写盘会把夹具盖回去——pm
    # clear 刚杀完进程，此刻写最稳）。
    pin_hwkb_form
    # pm clear 后 IME 需要重新 enable/set；disabled 列表先查（记忆：直接
    # ime enable 可能 unrecognized）。
    adb -s "$FEELIME_ADB_SERIAL" shell ime enable "$IME_SVC" >/dev/null 2>&1 || true
    adb -s "$FEELIME_ADB_SERIAL" shell ime set "$IME_SVC" >/dev/null \
        || { echo "reset: ime set failed - the keyboard cannot come up" >&2; exit 2; }
    adb -s "$FEELIME_ADB_SERIAL" shell settings put global hide_error_dialogs 1 >/dev/null
    adb -s "$FEELIME_ADB_SERIAL" shell settings put system accelerometer_rotation 0 >/dev/null
    adb -s "$FEELIME_ADB_SERIAL" shell settings put system user_rotation 0 >/dev/null
    adb -s "$FEELIME_ADB_SERIAL" shell svc power stayon true >/dev/null 2>&1 || true
}

# #H 硬键盘形态钉 full（套件夹具）：AVD 配置自带硬键盘，feelime_hwkb_form
# 的默认档 candidates 会把引擎文本模式的软键盘收成候选条——依赖完整键面
# 的段（法语弹层/键位图/候选池…）会整段假失败。#H 形态行为有专用 AVD
# 验证（design hardware-keyboard.md §9），gate 在此固定 full 保持既有
# 回归面。base64 落盘规避 adb shell 多参数转义（run-as 整串单参数）。
# 注意：本函数整文件覆盖 feelime_keyboard.xml——仅限 pm clear / rm 之后
# 的空 prefs 场景调用（reset_device/sweep_device）。「prefs 已有内容」的
# 场景（单跑 prepare 等）必须用 device_verify.pin_hwkb_form 的键级合并式，
# 否则其他 pref 被抹、套件用例间经 pref 传递的状态全断（2026-11-13
# 9k 逐轮劣化实录）。
pin_hwkb_form() {
    local b64
    b64=$(printf "%s" "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"feelime_hwkb_form\">full</string></map>" | base64 -w0)
    adb -s "$FEELIME_ADB_SERIAL" shell "echo $b64 | base64 -d > /data/local/tmp/hwkb_pin.xml" >/dev/null 2>&1 || true
    adb -s "$FEELIME_ADB_SERIAL" shell \
        "run-as "$PKG" sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/hwkb_pin.xml shared_prefs/feelime_keyboard.xml'" \
        >/dev/null 2>&1 || true
    # 读回校验（codex 复审 P2：夹具静默失败=依赖完整键面的段整段假失败，
    # 必须响亮报错而非 || true 吞掉）。
    if ! adb -s "$FEELIME_ADB_SERIAL" shell "run-as "$PKG" cat shared_prefs/feelime_keyboard.xml" \
        2>/dev/null | grep -q 'feelime_hwkb_form">full'; then
        echo "reset: hwkb form pin failed - full-keyboard segments will fail" >&2
        exit 2
    fi
}

# 套件间轻量清扫：杀进程 + 清全部 prefs（app 实际有 9 个 prefs 文件：
# keyboard/clipboard/asr/engine/custom_keys/ui/favorites/webview_stores/
# keyboard_update——列清单必漏，gate 开头有 pm clear 兜底，段间可以全清）。
# 各套件自行 seed 自己需要的状态；跨套件依赖即污染（候选池套件注释里的
# 假回归就是这类）。
sweep_device() {
    # SIGKILL 前先优雅收起 IME：WebView 靠 destroy 才提交 localStorage，
    # 硬杀留 torn tail 会把 leveldb 恢复截断点之后的写入永久判丢失
    # （2026-09-12 9m replay-geometry 假失败实录）。收不起来就按原样硬杀。
    if adb -s "$FEELIME_ADB_SERIAL" shell dumpsys input_method 2>/dev/null |
        grep -q "mInputShown=true"; then
        adb -s "$FEELIME_ADB_SERIAL" shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
        sleep 1
    fi
    adb -s "$FEELIME_ADB_SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
    # codex review P2：确认进程停止（最多等 3s）——force-stop 异步未死透
    # 时 SharedPreferences 仍可能落盘覆盖后续清理；清理范围含 .xml.bak
    # （SP 的 backup 机制可从 .bak 恢复旧值，只删 .xml 留 .bak=清不干净）。
    # 清理/停止失败不静默：sweep 是失败重试与段间隔离的地基，带着污染
    # 重试比响亮中止更贵（9k 实录）。用户词库与 WebView 存储仍保留——
    # 本函数是轻量清扫，不承诺「与首次相同的完整基线」（完整复位在
    # 开头的 reset_device）。
    for _ in 1 2 3; do
        # `|| true` 必须有：pidof 无进程时退出码 1（shell 语义），set -o
        # pipefail 把它带给赋值语句，set -e 会在 if 判空前就炸掉整跑
        # （2026-11-14 trace 定罪：base 21/21 全绿、pidof_out 空、rc=1）。
        pidof_out=$(adb -s "$FEELIME_ADB_SERIAL" shell pidof "$PKG" 2>/dev/null | tr -d '[:space:]') || true
        # if 形式而非 `[[ ]] && break`：后者为假时把非零退出码留给 for
        # 复合命令，set -e 会在兜底 if 之前静默炸掉整跑（2026-11-14
        # daily 实测实录：base 21/21 全绿却 GATE FAILED rc=1 且无输出）。
        if [[ -z "$pidof_out" ]]; then break; fi
        sleep 1
    done
    if [[ -n "$pidof_out" ]]; then
        # IME 绑定型服务被系统自动重拉是正常行为（不是停止失败）：
        # 照常清理（复活进程加载的是清空后的 prefs，与原版行为一致），
        # 打警告留痕即可。
        echo "sweep: $PKG re-spawned (pid $pidof_out, IME rebind) - continuing with cleanup" >&2
    fi
    adb -s "$FEELIME_ADB_SERIAL" shell \
        "run-as "$PKG" sh -c 'rm -f shared_prefs/*.xml shared_prefs/*.xml.bak'" \
        >/dev/null 2>&1 \
        || { echo "sweep: prefs cleanup failed" >&2; return 1; }
    pin_hwkb_form
    adb -s "$FEELIME_ADB_SERIAL" shell settings put global hide_error_dialogs 1 >/dev/null 2>&1 || true
}

# 模拟器图形通道病态检测（2026-09-12 qemu 定位结论）：SwiftShader 死亡前
# 几十分钟持续刷 "bad color buffer handle"，且病态期 WebView 渲染已失败
# （套件假失败的最大来源：settings 打不开/几何读不到都不是产品回归）。
# FEELIME_EMU_LOG 指向模拟器日志时，每个设备段后检查计数；涨了就响亮
# 警告；再配 FEELIME_EMU_RESTART_CMD 时在段边界计划内重启（比死在段中
# 间 + --resume 便宜得多）。
EMU_ERR_COUNT=0
graphics_health_check() {
    [[ -n "${FEELIME_EMU_LOG:-}" && -f "$FEELIME_EMU_LOG" ]] || return 0
    local n
    n=$(grep -c "bad color buffer" "$FEELIME_EMU_LOG" 2>/dev/null) || n=0
    if [[ "$n" -gt "$EMU_ERR_COUNT" ]]; then
        echo "WARNING: emulator graphics channel is degrading (bad-color-buffer ${EMU_ERR_COUNT} -> ${n})." >&2
        echo "         Suite failures from here on are suspect: WebView rendering breaks before the emulator dies." >&2
        if [[ -n "${FEELIME_EMU_RESTART_CMD:-}" ]]; then
            echo "         restarting the emulator at this segment boundary..." >&2
            adb -s "$FEELIME_ADB_SERIAL" emu kill >/dev/null 2>&1 || true
            sleep 4
            bash -c "$FEELIME_EMU_RESTART_CMD" \
                || { echo "emulator restart command failed" >&2; exit 2; }
            settle_device
            echo "         emulator restarted (graphics state fresh)."
        fi
    fi
    EMU_ERR_COUNT=$n
}

run_suite() {
    local label="$1"
    shift
    local attempt
    for attempt in 0 $(seq 1 "$DEVICE_SUITE_RETRIES"); do
        if [[ "$attempt" != "0" ]]; then
            if ! adb -s "$FEELIME_ADB_SERIAL" get-state >/dev/null 2>&1; then
                echo "RETRY-ABORT [$label]: device $FEELIME_ADB_SERIAL is gone (emulator died?); restart it, then rerun with --resume" >&2
                return 1
            fi
            echo "RETRY $attempt/$DEVICE_SUITE_RETRIES [$label]: previous attempt failed - rerunning"
            # 重试前先清扫（2026-11-14 codex 方案核实：此前重试只 settle
            # 不 sweep，失败段的残留态（prefs/页面/键盘形态）原样带进
            # 重跑——9k 逐轮劣化的延续机制）。sweep 含 force-stop+清
            # prefs+pin，让重跑从与首次相同的基线出发。
            sweep_device
        fi
        settle_device
        if "$@"; then
            if [[ "$attempt" != "0" ]]; then
                RETRIED_STEPS+=("$label (passed on retry $attempt)")
            fi
            return 0
        fi
        sleep 5
    done
    echo "STILL FAILING after $DEVICE_SUITE_RETRIES retries [$label]" >&2
    return 1
}

print_retry_summary() {
    # codex review P2：旧文案「gate is green, but…」在失败汇总（trap）
    # 路径里会误导；改中性表述。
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

run_local_css() {
    node "$HERE/css_lint.js"
    python3 "$HERE/../generate-keyboard-data.py" --check
    python3 "$HERE/../generate-agent-skills.py" --check
    python3 "$HERE/../generate-phrase-initials.py" --check
}

run_local_mock() {
    python3 "$HERE/test_device_no_reset.py"
    node "$HERE/mock_bridge_tests.js"
    node "$HERE/mock_settings_tests.js"
    node "$HERE/calculator_tests.js"
    # 3.20.0 历史源码仅用于调试测试框架兼容性；不验证当前产品，按需手跑。
    # 桥面契约（#115 教训）：JS 点名的每个桥方法，原生必须有
    # @JavascriptInterface。WebView 漏注解是静默失败，mock 夹具还会
    # 自带假实现把问题盖住——只有静态对表能兜住。
    node "$HERE/bridge_surface_check.js"
    python3 "$HERE/test_devtools_ports.py"
}

run_local_jvm() {
    if [[ -n "${FEELIME_BUILDER_SSH:-}" ]]; then
        BUILDER_DIR="${FEELIME_BUILDER_DIR:-~/code/feelime}"
        ssh "$FEELIME_BUILDER_SSH" "cd $BUILDER_DIR && ANDROID_HOME=\${FEELIME_BUILDER_SDK:-/opt/android-sdk} ./gradlew -q testDebugUnitTest" >/dev/null
        ssh "$FEELIME_BUILDER_SSH" "cd $BUILDER_DIR && ANDROID_HOME=\${FEELIME_BUILDER_SDK:-/opt/android-sdk} ./gradlew -q --settings-file \"\$PWD/spikes/native-engine-smoke/settings.gradle.kts\" --project-dir \"\$PWD/spikes/native-engine-smoke\" testDebugUnitTest" >/dev/null
    else
        (cd "$HERE/../.." && ./gradlew -q "${GRADLE_AAPT_ARGS[@]}" testDebugUnitTest)
        (cd "$HERE/../.." && ./gradlew -q "${GRADLE_AAPT_ARGS[@]}" \
            --settings-file "$PWD/spikes/native-engine-smoke/settings.gradle.kts" \
            --project-dir "$PWD/spikes/native-engine-smoke" testDebugUnitTest)
    fi
    echo "JVM suites green"
}

run_asr() {
    # fixture 是用户录音（刻意不入库）：文件不存在时本段不可运行。
    # 2026-11-14 codex 方案核实修复：此前 SKIP 却 return 0，段会被
    # state_mark 记为绿——--resume 永远跳过语音验证（假绿）。改为
    # BLOCKED：本轮不算绿也不算红（语音没坏，是没验），但不落 done。
    if [[ ! -f "$FEELIME_ASR_FIXTURE" ]]; then
        echo "== 11/11 asr: BLOCKED（FEELIME_ASR_FIXTURE 不存在: $FEELIME_ASR_FIXTURE；本段未验证，不记绿） =="
        ASR_BLOCKED=1
        return 0
    fi
    # 性能门只在真机上成立（baseline 是 arm64 物理设备录的，AVD 上不可
    # 复现）。AVD 日常门跑单次正确性 smoke；发布前在真机跑完整 5 跑。
    if [[ "$(adb -s "$FEELIME_ADB_SERIAL" shell getprop ro.kernel.qemu | tr -d '[:space:]')" == "1" ]]; then
        echo "AVD detected: single ASR correctness smoke (perf gate is physical-device only)."
        ANDROID_SERIAL="$FEELIME_ADB_SERIAL" bash "$HERE/../research/run-asr-regression.sh" \
            --runs 1 --fixture "$FEELIME_ASR_FIXTURE" --waive-perf-gate
    else
        ANDROID_SERIAL="$FEELIME_ADB_SERIAL" bash "$HERE/../research/run-asr-regression.sh" \
            --runs 5 --fixture "$FEELIME_ASR_FIXTURE"
    fi
}

# ---- 遍历段（set -e：段重试耗尽即整跑退出，退出码非零；修复后 --resume 续跑）----
ASR_BLOCKED=0   # 1=本轮有 BLOCKED 段（未验证不记绿，尾部提示）
KNOWN_ENV_SKIPPED=0   # 1=本轮有已知环境缺陷跳过的段（9l on AVD）
# 失败长尾也要有耗时账（2026-11-14 codex 方案：汇总原本只在正常尾部
# 执行，段挂掉时 set -e 直接退出，本轮跑了什么/多久全丢）。EXIT trap
# 只在非零退出时补打，正常路径维持尾部显式汇总。
ACTIVE_SEG=""
ACTIVE_T0=0
trap 'rc=$?; if [[ "$rc" != "0" && "$rc" != "3" ]]; then
        # 失败中的活动段补记耗时（codex review P2：SEG_DUR 只在成功
        # 路径记录，最长的失败段恰好不在表里）。rc=3 是 GATE_BLOCKED
        # 的约定码（尾部分支已打过汇总），不在此重复。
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
declare -A SEG_DUR   # label -> 本段墙钟秒（--resume 跳过的段不计，尾汇总用）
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
    seg_no_mark=0
    case "$kind" in
        local)
            echo "== $label =="
            case "$label" in
                "1/11 css-lint") run_local_css ;;
                "2/11 mock-suites") run_local_mock ;;
                "3/11 jvm") run_local_jvm ;;
            esac
            ;;
        device)
            # T9 checks the built-in ranking. The normal sweep preserves Rime’s
            # learned candidates, so reuse the clean baseline before this suite.
            if [[ "${FEELIME_GATE_NO_RESET:-0}" != "1" && ( "$device_reset_pending" == "1" || "$label" == "9p t9" ) ]]; then
                if [[ "$device_reset_pending" == "1" ]]; then
                    settle_device   # 冷启 AVD 可能卡在 SystemUI ANR 弹窗后面，先排掉
                fi
                reset_device
                device_reset_pending=0
            fi
            echo "== $label =="
            case "$label" in
                "5/11 base") run_suite "$label" python3 "$HERE/device_verify.py" ;;
                "6/11 gesture") run_suite "$label" python3 "$HERE/device_gesture_verify.py" ;;
                "6b/11 voice-hold") run_suite "$label" python3 "$HERE/device_voice_hold_verify.py" ;;
                "7/11 extended") run_suite "$label" python3 "$HERE/device_extended_verify.py" ;;
                "8/11 editor") run_suite "$label" python3 "$HERE/device_editor_verify.py" ;;
                "9/11 panel") run_suite "$label" python3 "$HERE/device_panel_verify.py" ;;
                "9a caps-flick") run_suite "$label" python3 "$HERE/device_caps_flick_verify.py" ;;
                "9b settings-phrases") run_suite "$label" python3 "$HERE/device_settings_phrases_verify.py" ;;
                "9c keymap") run_suite "$label" python3 "$HERE/device_keymap_verify.py" ;;
                "9d pool") run_suite "$label" python3 "$HERE/device_candidate_pool_verify.py" ;;
                "9e control-layer") run_suite "$label" python3 "$HERE/device_control_layer_verify.py" ;;
                "9f ctrl-switch") run_suite "$label" python3 "$HERE/device_control_switch_verify.py" ;;
                "9g backspace") run_suite "$label" python3 "$HERE/device_backspace_delete_verify.py" ;;
                "9h delete") run_suite "$label" python3 "$HERE/device_candidate_delete_verify.py" ;;
                "9i fn-voice") run_suite "$label" python3 "$HERE/device_fn_custom_verify.py" ;;
                "9j height-card") run_suite "$label" python3 "$HERE/device_height_card_verify.py" ;;
                "9k phrase-codes") run_suite "$label" python3 "$HERE/device_phrase_codes_verify.py" ;;
                # 9l 的 cursor scrub 断言依赖 host 合成手势推进键盘光标——
                # AVD 上「IME 服务给自己前台 Activity 提供键盘」的注入到不了
                # 键盘窗口（1.3.12 同 APK 对照定罪的环境缺陷），每版在 AVD
                # 烧 ~694s 重试无意义。AVD 直接 KNOWN-ENV-SKIP（不记绿、
                # 尾部 GATE_BLOCKED 语义），该段验证归属真机。
                "9l editor-modes")
                    if [[ "$(adb -s "$FEELIME_ADB_SERIAL" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '[:space:]')" == "1" ]]; then
                        echo "== $label: KNOWN-ENV-SKIP（AVD 合成手势到不了自身键盘窗口；此段归属真机，1.3.12 定罪）=="
                        KNOWN_ENV_SKIPPED=1
                        seg_no_mark=1
                    else
                        run_suite "$label" python3 "$HERE/device_editor_modes_verify.py"
                    fi ;;
                "9m replay-geometry") run_suite "$label" python3 "$HERE/device_replay_geometry_verify.py" ;;
                "9n feel-degrade") run_suite "$label" python3 "$HERE/device_feel_degrade_verify.py" ;;
                "9o input-prefs") run_suite "$label" python3 "$HERE/device_input_prefs_verify.py" ;;
                "9p t9") run_suite "$label" python3 "$HERE/device_t9_verify.py" ;;
                "9q appearance") run_suite "$label" python3 "$HERE/device_appearance_verify.py" ;;
                "9r stroke") run_suite "$label" python3 "$HERE/device_stroke_verify.py" ;;
                "9s handwriting") run_suite "$label" python3 "$HERE/device_handwriting_verify.py" ;;
                "9t clipboard-suggestion")
                    run_suite "$label" python3 "$HERE/device_clipboard_suggestion_verify.py"
                    run_suite "$label" python3 "$HERE/device_clipboard_edit_verify.py" ;;
                "9u calculator") run_suite "$label" python3 "$HERE/device_calculator_verify.py" ;;
                "10/11 resource") run_suite "$label" python3 "$HERE/device_resource_verify.py" --apk "$FEELIME_VERIFY_APK" ;;
                *) echo "unknown device segment: $label" >&2; exit 2 ;;
            esac
            sweep_device
            graphics_health_check
            ;;
        asr)
            echo "== $label =="
            run_asr
            ;;
    esac
    # BLOCKED 段（ASR 缺 fixture 等）不落 done：本轮不算绿，--resume
    # 在 fixture 补齐后仍会重跑该段。标志保留到尾部（codex review P1：
    # 首版在此清零，尾部判断永远走不到 BLOCKED 分支=假绿）。
    # KNOWN-ENV-SKIP（9l on AVD）同语义：不落 done 也不记证据。
    if [[ "$ASR_BLOCKED" == "1" && "$label" == "11/11 asr" ]] || [[ "$seg_no_mark" == "1" ]]; then
        :   # 不落 done
    else
        state_mark "$label"
        # 发版证据账本（跨 commit 持久；与 /tmp 中断续跑 state 互补）。
        python3 "$HERE/gate-evidence.py" record --label "$label" \
            --result PASS --git-sha "$git_sha" --apk-sha "$apk_sha" \
            --dur "$(( $(date +%s) - seg_t0 ))" || true
    fi
    SEG_DUR[$label]=$(($(date +%s) - seg_t0))
    echo "-- $label: ${SEG_DUR[$label]}s"
    executed=$((executed + 1))
done

# 双保险：有选择条件却一个段都没跑（解析期校验已挡住绝大多数路径），
# 宁可红也不能静默绿灯。
if [[ ${#selected_names[@]} -gt 0 && "$executed" -eq 0 && "$skipped" -eq 0 ]]; then
    echo "no segment ran for the given selection - refusing to report green" >&2
    exit 2
fi

print_retry_summary
print_duration_summary
if [[ "$skipped" -gt 0 ]]; then
    echo "$skipped segment(s) skipped via --resume state"
fi
# BLOCKED 的退出语义（codex review P1）：GATE_BLOCKED + 非零码——
# 自动化不得把它当通过；与「验证失败」的 GATE FAILED 区分开。
if [[ "$ASR_BLOCKED" == "1" ]]; then
    echo "GATE_BLOCKED: 11/11 asr 未验证（fixture 缺失），补齐后 --resume 会重跑"
    exit 3
fi
if [[ "$KNOWN_ENV_SKIPPED" == "1" ]]; then
    echo "GATE_BLOCKED: 9l editor-modes 在 AVD 属已知环境缺陷被跳过（未验证，不记绿）——该段归属真机；证据账本无本段记录，发版 --release-evidence 会提示补跑"
    exit 3
fi
echo "GATE_OK"

# ---- 专项套件（不在全量序列里，按需单独跑；依赖额外宿主/探针 APK 或音频）----
# device_cursor_host_verify.py   光标滑动宿主探针（需安装 cursor-host APK）
# device_models_verify.py        模型导入/下载面（需 models 探针 APK）
# device_punctuation_verify.py   标点探针（punctuation-probe 宿主，见其 build.sh）
# device_settings_entry_verify.py 系统入口/设置专项（依赖 device_model_import_verify）
# device_voice_stop_verify.py    生产语音停/取消专项（真实编辑器+触摸）
