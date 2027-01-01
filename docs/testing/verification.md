# 验证与门禁

改动怎么验收：本地三层（秒级、无设备）→ 模拟器收敛 → 真机终验 →
发布产物本身冒烟。本文只讲方法与门禁构成；不保留历史结果——任何
一轮的通过记录都不能代替当前产物的验收。

需求口径见 [../product/requirements.md](../product/requirements.md)，
设计语义见 [../design/keyboard.md](../design/keyboard.md)。

## 0. 原则

性能回归也走本地门禁，不用设备耗时猜测代替工作量断言：

- `mock_bridge_tests.js`：关闭诊断不续订心跳/rAF，重开只有一套；20 页
  纯追加只建 100 个候选按钮；手写 move 每帧最多一次绘制、密集笔迹
  先抽稀再检查桥预算；音量不刷新文本。
- `mock_settings_tests.js`：ASR 空闲开关默认关、带 token 回写及双语回显。
- `:app:testDirectDebugUnitTest`：前缀查询访问次数有界、候选 ID 字节不变、
  预热超时取消、诊断慢 fsync 的入队/同步完成语义、联想冷加载重试、
  ASR 空闲任务失效；联想用暖缓存与排队粘贴覆盖「Reset 回声 → 后续输入
  → 旧结果 → 输入回声」的真实 FIFO 顺序，单像素窄图覆盖采样和解码前预算；
  手写的 JVM 测试会调用 Node 跑真实 JS 抽稀，校验
  native 最终点列与模型特征不变。
- 改键盘或 mock 入口仍须双 bump、CSS lint 和完整 baseline；以上是
  主机侧正确性验证，实际内存、启动延迟、触摸截图仍需获准后设备验证。

双手交叉输入导致长按浮层残留时，设置 → 诊断先开启记录，复现后导出。
原生 `touchN in/out` 行包含 MotionEvent 动作（0=按下、1=最后一指松手、
2=移动、3=取消、5/6=新增/释放一指）、触点编号与物理坐标；网页
`touchTrace` 包含 changed/live 触点、编号到按键元素的匿名映射、长按
timer 与浮层归属。两层编号不保证相同，以坐标、事件顺序、density
换算对账。移动每 100ms 抽样，序号空洞可能来自抽样；边界不抽样。

`touchFault` 表示快照发现失联或编号复用，或 owner 停滞看门狗触发；
原生最后一指松手后 200ms 的 `allUp audit-result` 仅读取网页状态。
没有新的原生触摸时若仍有浮层或按压记录，会冻结事件窗口。导出的
`last touch incident` 独立保留最后一次异常，不被后续打字与打开设置页
覆盖；窗口可能重复普通事件，带 capture 的墙钟时间辨认历史现场。
网页 1.5 秒内未响应对账时冻结 `native-all-up-no-js-reply` 现场；只有
audit-request 没有 result、并且网页心跳也停了，应查网页执行停摆。
原生有释放而网页没有，查 WebView 投递；两层均收到释放却仍残留，
查按压/浮层状态处理。诊断桥分段保留动态心跳，超预算明确记 clamped。

mock 覆盖交叉按压、同键双指、取消、编号复用与丢结束事件的故障注入。
故障注入能证明代码路径，不能据此断言某次真机报告一定丢了结束事件；
设备层还必须使用真实 MotionEvent 或 CDP Input 接口验证。

专用回归入口：`FEELIME_ADB_SERIAL=<serial> python3
scripts/verify/device_touch_popup_verify.py`（需 debug 包与 websocket-client）。
它使用设置页测试输入框，检查 CDP 双指交叉/同键/长按/取消、Android
真实松手后的对账，再注入网页漏收结束和短暂停摆，验证异常冻结、日志
滚动、导出和进程重启后直接从设置页导出。CDP 执行异常直接失败，
每次原生探针用唯一标记排除旧日志。

语音长按专项（`6b/11 voice-hold`）需要完整包（`-PfeelimeModels=full`）。
门禁会清空模拟器数据，已下载模型不能作为本段的前置；运行前会检查
APK 内是否包含流式模型。只测设置或键盘时仍用瘦身包。

- **mock 优先**：UI 逻辑与桥接行为先在 `mock_bridge_tests.js`
  （fake DOM + fake Native，node 直跑）验证；Kotlin 纯函数用 JVM 单测
  钉住；设备只做端到端回归。
- **断言跟行为走**：改可见语义先 grep `scripts/verify/` 里的字形字面量
  与元素 id，级联更新套件后再发版。
- **设备断言以宿主编辑器文本为 oracle**（uiautomator dump 的 text 属性
  与截图），不信键盘自身的乐观 UI 状态。
- **触摸必须真实**：能被页面合成事件骗过的路径（滚动、手势、浮层）用
  adb input / CDP `Input.dispatchTouchEvent` 驱动；DevTools 只读 DOM、
  几何与状态。
- **失败即重跑该组**：任何 FAIL → 修复 → 该套件全部用例重跑；部分
  通过不算收敛。
- **发布冒烟针对将发布的 APK 本身**：在目标真机通过
  `scripts/release-smoke.py` 验证 thin/full 安装、打字上屏与引擎初始化，
  且装机 SHA 与发布产物一致。
- **环境全部注入**：仓库内没有硬编码的设备序列号/主机名/路径；一次性
  诊断探针放 `scripts/verify/archive/check_*.py`，同样只读环境变量。

设备脚本默认通过 `adb forward tcp:0` 分配独立调试端口，键盘与设置页各自
保留连接；正常退出时清理。多设备可并行，不能共用固定的宿主机调试端口。
只有对接外部工具需要固定地址时才设置 `FEELIME_DEVTOOLS_PORT`。设置页
拉起助手会先亮屏、解除无密码锁屏，避免页面可读但真实触摸被系统忽略。

## 1. 本地门禁（无设备）

```bash
node scripts/verify/css_lint.js              # CSS 静态规则（R1-R3）
python3 scripts/generate-agent-skills.py --check    # 随包 skill 目录、标准角标与 ABCD 示例
python3 scripts/generate-keyboard-data.py --check    # 键位图与 schema 一致
python3 scripts/generate-phrase-initials.py --check  # 常用语默认输入码表
node scripts/verify/mock_bridge_tests.js     # 键盘桥接功能套件（预编译 + 多进程并行）
node scripts/verify/mock_settings_tests.js   # 设置页调用面（预编译 + 多进程并行）
node scripts/verify/bridge_surface_check.js  # 桥面契约：JS 点名的方法原生必须暴露
ANDROID_HOME=… ./gradlew :app:testDirectDebugUnitTest  # 应用 JVM 套件（含 Ziranma/Fuzzy 引擎金标准）
```

- **css_lint**（零依赖 node）：R1 `touch-action:none` 只允许键位网格，
  滚动容器子元素必须 pan-x；R2 初始/动态 hidden 的 id 若有无条件
  display 声明必须有 `#id[hidden]{display:none}` 抵消；R3 mock 套件的
  滚动容器必须在 CSS 有对应 `overflow-x:auto`（防改名后 mock 假绿）。
- **桥面契约**（#115 教训）：键盘页/设置页 JS 点名的每个桥方法，原生侧
  必须有 `@JavascriptInterface`。WebView 只暴露带注解的方法，漏注解
  （`setKeyBubble` 漏过一次）调用静默失败、任何运行期测试都测不出；
  mock 夹具还会自带假实现把问题盖住（`setQuickSwitchPolicy` 在键盘桥
  从未存在，mock 却一直"绿"）。2026-11-20 起静态对表进 mock 段。
- **mock 基线**：`test-fixtures/keyboard-<旧版本>/` 内是与发布 APK 内嵌
  逐字节一致的键盘源码，套件按 `{since, until}` 键盘版本门控双代
  同跑，钉精确的 passed/failed/skipped 计数——harness 变更导致旧形态
  用例腐烂时在这里暴露。2026-09 起 baseline 只锁 failed=0 与通过数下限，
  让 skip 计数随 `since:` 门自然浮动（精确 pin 变成了每批次的复盘仪式）。
- **联想与自身选区回调**：`AssociationSelectionIntegrationTest` 用真实
  coordinator/cache、可控引擎与编辑器写入回调，分别排队回调和联想投递。
  覆盖自家/外部编辑器、暖/冷缓存、拼音族与法语组合替换、候选上屏、
  组合控制、降级落字、硬键补交及原生选区操作；真实选区变化和面板切换必须
  作废旧结果。清理空操作后选词，省略或合并候选回调再把光标移回原位，冷热
  缓存都必须作废旧联想；实际镜像 span 清理和正反向选区删除仍确认自身回调。
  面板自身写入的 JS 回调过滤另由键盘 mock 验证。
- **滚动模型**：mock harness 对滚动容器有 clientWidth/scrollWidth/
  scrollLeft 模型与 `world.drag()`（preventDefault 即 cancelled）——
  「拖到底弹回最左」「横滑被 touchstart 杀掉」这类缺陷在本地可复现。

## 2. 设备门禁

**设备套件跑 debug 构建**（依赖设置页测试字段与 DevTools，release 都没有
——release 包冒烟走 §4a）。debug 包名带 `.dev` 后缀，套件的包名/组件串
统一由 `FEELIME_PKG` / `IME_SVC` 解析（规则见 §4 与 AGENTS.md）。

同一台设备上几个分支的验收包并存：构建时给
`FEELIME_APP_ID_SUFFIX=.dev2 assembleDirectDebug`，包名变成
`com.feelime.ime.dev2`、名称变成「Feelime Dev2」，数据目录与输入法 id 都
独立（不设时仍是 `.dev`）。对这种包跑套件要显式
`FEELIME_PKG=com.feelime.ime.dev2`，各脚本的默认探测只认 `.dev`。

前置环境变量（`run-all.sh` 第一步会核对装机 APK 与本地字节一致）：

```bash
export FEELIME_ADB_SERIAL=<serial>          # 测试设备
export FEELIME_VERIFY_APK=$PWD/app/build/outputs/apk/direct/debug/app-direct-debug.apk
export FEELIME_ASR_FIXTURE=<16kHz wav>      # 本地自备，不入库
export FEELIME_ASR_AB_WAV=<短人名16kHz wav> # 热词 A/B 音频（--case all 必需，本地自备；建议真实人声——TTS 音频对 beam/score 的区分度不足）
export FEELIME_ASR_AB_HOTWORD=姚程          # A/B 断言的短人名热词（默认 姚程）
export FEELIME_AAPT2=/path/to/aapt2         # 可选（x86_64 主机构建）
export FEELIME_BUILDER_SSH=<user@host>      # 可选（远端 x86_64 构建机跑 JVM 门禁）
export FEELIME_BUILDER_DIR=<远端仓库路径>    # 可选，默认 ~/code/feelime
export FEELIME_BUILDER_SDK=<远端 SDK 路径>   # 可选，默认 /opt/android-sdk
export FEELIME_EMU_LOG=<模拟器日志路径>      # 可选（AVD：开启图形通道病态检测）
export FEELIME_EMU_RESTART_CMD=<重启命令>    # 可选（病态时在段边界计划内重启）
bash scripts/verify/run-all.sh             # 全量门禁
```

单跑某套件：`FEELIME_ADB_SERIAL=<serial> python3 scripts/verify/device_<name>_verify.py`
（环境变量见各脚本头部注释）。

### run-all 的段选择、续跑与 profiles

2026-09 评审落地：设备持久状态是假失败的第一来源，gate 开头做一次
**基线复位**（`pm clear` + 重授权 + 重选 IME + 关旋转），设备段之间做
轻量清扫（force-stop + 删套件可写的 prefs 文件）。同一设备同时只允许
一个 gate（`/tmp/feelime-gate-<serial>.lock`，并发第二个直接拒绝）。

```bash
bash scripts/verify/run-all.sh --list        # 列出 11 个核心段与 profiles
bash scripts/verify/run-all.sh 4-core 7-set  # 只跑指定段（前缀匹配）
bash scripts/verify/run-all.sh --from 6-ed   # 从某段跑到尾
bash scripts/verify/run-all.sh --resume      # 跳过状态文件里已绿的段
bash scripts/verify/run-all.sh --profile local   # 纯本地三段（~16s）
bash scripts/verify/run-all.sh --profile daily   # 日常档（本地+核心输入/手势/编辑器，~4.5min）
bash scripts/verify/run-all.sh --profile full    # 全量 11 段单 AVD 门禁（~8.8min）
FEELIME_GATE_NO_RESET=1 bash scripts/verify/run-all.sh  # 调试：跳过基线复位
# 另有 FEELIME_GATE_RETRIES=<n>（失败段自动重试次数）与 FEELIME_GATE_NO_RESET
```

在可重置的测试设备上运行 `FEELIME_VERIFY_ENGINE=feelime bash scripts/verify/run-all.sh --profile daily`，每次清理后都会重新写入并核对 Feelime 中文引擎偏好。引擎选择计入续跑指纹。此模式不写入默认发版证据，不能与跳过重置、查询发版证据或自动补跑过期段合用。可用[移除 Rime 的独立测试包](../../spikes/pinyin/README.md#移除-rime-动态库的隔离测试)排除运行时依赖。

段选择按 label 前缀匹配，可选中包括本地段在内的任意段，未知段名
直接报错退出；`--resume` 对所有段生效。状态文件
`/tmp/feelime-gate-state-<serial>.json` 记录 APK sha + git sha + 工作区
指纹（哈希每个脏文件的内容，同文件继续改也会翻转），换 APK/换
commit/改工作区自动作废（已绿的段重新验才算数）。qemu 死亡或单段
重试耗尽时 gate 响亮退出（EXIT trap 补打本轮耗时汇总），修复/重启后
用 `--resume` 续跑，不再整跑报废。段重试前会先 sweep（清 prefs+pin），
失败态不带入重跑。ASR fixture 缺失时该段记 BLOCKED：不落 done、
不算绿，补齐后 `--resume` 会重跑。

### 精干 11 段门禁架构（单 AVD <10 分钟）

2026-12 重构将单 AVD 全量门禁从早期 ~75 分钟压至 **~8.8 分钟（527s）**：
- **Debug 宿主快速通道**：`SetupActivity` 在 `BuildConfig.DEBUG` 下注册本地广播 `${packageName}.DEBUG_FIXTURE`，直接查询真实原生 `EditText` 的文本、坐标与焦点，替代重复的全屏 `uiautomator dump`；清理输入区经 `#composeClear` + `FeelimeNative.clearEditorText` 走真实 `InputConnection`，仍保留原生宿主真源与 `uiautomator` 兜底，不影响 release 构建。
- **纯逻辑下沉本地**：684 条 JS/桥接测试 6 进程并发（~14s），词典/模糊音/双拼校验下沉至本地 JVM 测试（`EngineLexiconGoldenTest`、`FuzzyPinyinPrismTest`、`ZiranmaDoublePinyinGoldenTest`，~2s）。
- **AVD 只留跨层集成**：全量精干为 11 段（3 本地 + 7 设备 + 1 ASR），原先 21 个高耗时的重型专项脚本归档到 `scripts/verify/manual/`，按需手动单跑。

profiles（所有 profile 自动含本地三段）：

| profile | 段 |
| --- | --- |
| local | `1-lint`、`2-mock`、`3-jvm`（~16s） |
| daily | 本地三段 + `4-core-input`、`5-gestures-ctrl`、`6-editor-panels`（~4.5min） |
| quick | 本地三段 + `4-core-input`、`6-editor-panels`、`7-settings-layout` |
| input | 本地三段 + `4-core-input`、`7-settings-layout`、`8-handwriting` |
| keyboard-js | 本地三段 + `4-core-input`、`5-gestures-ctrl`、`7-settings-layout` |
| native-engine | 本地三段 + `4-core-input`、`6-editor-panels` |
| kotlin-service | 本地三段 + `4-core-input`、`6-editor-panels`、`8-handwriting`、`10-resource` |
| voice | 本地三段 + `5-gestures-ctrl`、`9-voice`、`11-asr` |
| resources | 本地三段 + `10-resource` |
| full | 全部 11 段（单 AVD 实测 ~8.8min） |

### run-all 11 段清单

| 段名 | 内容 | 典型耗时 |
| --- | --- | --- |
| `1-lint` | CSS 规则、键位图/技能/常用语生成器 `--check`、legacy 兼容检查 | ~1s |
| `2-mock` | 524 条键盘 mock + 160 条设置 mock（6 worker 并行）、计算器、桥面对齐、发布门单测 | ~14s |
| `3-jvm` | Kotlin 单元测试（含 `EngineLexiconGoldenTest`、`FuzzyPinyinPrismTest`、`ZiranmaDoublePinyinGoldenTest`） | ~2s |
| `4-core-input` | `device_verify.py`（英/拼/双/法/俄/日、符号、持久化）+ `gate_modes_smoke.py`（OpenCC/分词/展开池/双拼零声母/T9/笔画） | ~115s |
| `5-gestures-ctrl` | `device_gesture_verify.py`（连删/上下滑/长按弹层/光标滑动）+ `device_control_layer_verify.py`（控制层/粘滞键/横竖屏/高度桥） | ~58s |
| `6-editor-panels` | `device_editor_verify.py`（选区/多行/密码框/日语选词/展开收起）+ `device_panel_verify.py`（剪贴板/常用语/敏感框） | ~103s |
| `7-settings-layout` | `gate_settings_smoke.py`（模糊音 n/l 开关与隔离恢复、外观浅色主题跨 WebView 同步、高度卡真实触摸预览与取消还原） | ~45s |
| `8-handwriting` | `device_handwriting_verify.py`（手写 ORT 识别、突发并发、服务重建、崩溃诊断与 SIGABRT 导出） | ~43s |
| `9-voice` | `device_voice_hold_verify.py`（空格长按语音浮层、收尾复位、DSL 面板长按） | ~59s |
| `10-resource` | `device_resource_verify.py`（最近符号高度不变、APK/数据目录/全引擎 PSS 预算） | ~45s |
| `11-asr` | `run-asr-regression.sh`（AVD 单次正确性 smoke；性能门只在冷真机五跑成立） | ~43s |

> 历史深度专项套件（21 个，如全量模糊音 5 组、外观背景图/不透明度、T9 全手势矩阵、降级故障注入、常用语导入等）已归档至 `scripts/verify/manual/`，可直接用 `FEELIME_ADB_SERIAL=<serial> python3 scripts/verify/manual/<script>.py` 按需单跑。

### 共享助手与新套件

共享的键盘/设置页触摸助手、模式标签表、PASS/FAIL 记录器统一放在
`scripts/verify/fv_common.py`（`new_recorder()` / `ev` / `sev` /
`wait_until` / `keyboard_*` / `settings_*` / `launch_settings` /
`switch_mode_real`）。新套件从这里导入，不要再复制私有副本，也不要
import 其它套件当库（历史教训：height_card 曾被 6 个套件当库用，
改一处坏一片）。

### ASR 门禁

`scripts/research/run-asr-regression.sh`（经 run-all 第 11 步）对冻结的
16 kHz WAV 跑五轮识别：识别结果必须包含关键 token；性能门限与
`scripts/research/asr-baseline.json`（**物理设备**上录制的基线）比较。
注意：

- x86_64 模拟器比物理设备慢一个量级，**跨设备类别的性能比较不可复现**：
  AVD 日常门只跑**单次正确性 smoke**（`--runs 1 --waive-perf-gate`），
  性能结论必须来自冷真机的五跑严格门限。
- 设备热状态直接决定性能结果（外壳温热即可使推理慢数倍）；性能门限
  必须在冷设备上跑。
- 该步的隔离 harness 会覆盖安装设备上的主应用，跑完必须重装主 debug
  APK 再做任何面板/编辑器类操作。

## 3. 套件清单

| 套件 | 覆盖点 |
| --- | --- |
| `device_verify` | 基础输入/布局/持久化（英文、全拼、双拼候选与确认、模式记忆） |
| `device_gesture_verify` | 退格连删、上滑/下滑、长按弹层与拖远取消、光标滑动（语音长按在 `device_voice_hold_verify`） |
| `device_extended_verify` | 法/俄/日、符号层、候选翻页与展开区真实滑动、主题切换 |
| `device_editor_verify` | 多行 Enter、密码框、imeOptions、日语转换、宿主动作 |
| `device_panel_verify` | 键盘收起时连续复制两条并检查历史顺序、剪贴板粘贴/删除、常用语增删、敏感编辑器置空 |
| `device_caps_flick` | 大写锁定隔离、中文 flick、标点墨迹居中、变体列存活、快捷切换 |
| `device_settings_phrases` | 设置子页、常用语 CRUD、组合落地、preedit 不上屏 |
| `device_keymap` | 自然码键位图、设置二级页、候选条横滑 |
| `device_candidate_pool` | 统一候选池收起保真、全角 flick、编辑卡、行菜单 |
| `device_control_layer` | 控制键层只换工具条、粘滞组合 keyEvent、横屏、高度桥 |
| `device_control_switch` | 控制层开关语义、槽位不压缩键盘、高度卡 |
| `device_backspace_delete` | 退格左滑清组合、删词（真实 librime）、组合浮层角标 |
| `device_candidate_delete` | 任意候选删除、meta 位线上形态、横屏四行、语音设置页 |
| `device_fn_custom` | Fn 键码、扩展带浮层、定制 JSON 全链路、语音界面、重弹回主界面 |
| `device_height_card` | 高度卡/编辑卡真实触摸、设置页导航、界面语言 |
| `device_phrase_codes` | 常用语自动输入码、法语卡内编辑、光标快慢一致性 |
| `device_editor_modes` | 编辑器级模式限制、全拼展开、触摸状态清理、收起重开 |
| `device_replay_geometry` | 稳定展开列表、快捷切换目标、Fn 键面、横屏槽位预算 |
| `device_t9_verify` | T9 九宫格（微信式键面）：五列结构/左列常用字符、点按通配回归（94664→中族、9426 歧义）、手势消歧（上滑字面数字、横滑首尾字母、下滑中字母、7 拆分浮层 q/r）、音节条收窄 + 确认键提交、长按全后选、123/emoji 直达、重输、mic scrub 不落空格、空格上屏、回全拼复原 |
| `device_input_prefs` | 输入偏好全链路：候选字号三档到真实候选文字、模糊音五组独立开关切 prism（nian→lian、zan→zhan、fu→hu、le→re、zhon→zhong）与复原、联想 bigram 上屏出接续词 + 连续联想 + 关闭复原 |
| `device_resource_verify` | 高度顶沿、APK/数据/PSS 预算 |
| `device_feel_degrade` | 统一降级状态机：注入失败矩阵（超时/工厂/初始化）断言徽标、键入排队回放、重试与自动恢复（9n） |
| `device_stroke_verify` | 笔画五键：键面/通配/分词造句/句子压后/空格确认/逗号两步/三行弹层/符号行（9r） |
| `device_appearance_verify` | 外观页：主题/背景图/键帽不透明度/单手压缩等真实控件链路（9q） |
| `release-smoke.py` | 发布冒烟：thin/full 真实装机、打字上屏、引擎初始化与 sha 清单 |
| `device_cursor_host_verify` | 光标滑动宿主探针（需 cursor-host 探针 APK，按需单独跑） |
| `device_models_verify` | 模型导入/下载面（需 models 探针 APK，按需单独跑） |
| `device_punctuation_verify` | 标点探针（punctuation-probe 宿主，按需单独跑） |
| `device_settings_entry_verify` | 系统入口/设置专项（依赖 model_import，按需单独跑） |
| `device_voice_stop_verify` | 生产语音停/取消专项（真实编辑器+触摸，按需单独跑） |
| `device_model_import_verify` | 模型本地导入（SAF 选择器 → 校验 → 安装 → 麦克风） |
| `device_asr_production_verify` | 生产录音链路（模拟器音频注入 → 真实 InputConnection）。热词效果断言由 `hotword-ab-empty/hit`（短人名 A/B，`FEELIME_ASR_AB_WAV`）承担：`--case all` 缺该音频直接 BLOCKED；礼拜二断言只作观察（beam 加宽后 baseline 可能已正确） |
| `archive/check_*.py` | 一次性探针（0.17.6 终端时代遗产，诊断用，不进 run-all） |

新增用户可见行为时：先补 mock/JVM 用例，再加对应设备套件用例，并把
新套件接进 `run-all.sh` 的步骤序列。

## 4. 平台差异与已知怪癖

以「SKIPPED/放宽预算并写明原因」处理，真机保持严格断言：

- 模拟器（SwiftShader/ART 常驻开销）PSS 增量预算放宽；WebView 冷启动
  慢，几何/面板用例放宽轮询窗口。
- **SwiftShader 图形通道会逐渐腐坏**（2026-09-12 定位）：qemu 死亡前几十
  分钟持续刷 `bad color buffer handle`，且病态期 WebView 渲染已失败——
  「settings 打不开/几何读不到」先查模拟器日志再怀疑代码。把
  `FEELIME_EMU_LOG` 指向模拟器日志即可让 gate 在段间检测并警告，配
  `FEELIME_EMU_RESTART_CMD` 可在段边界计划内重启（2026-09 根因：
  36.4.10 的 SwiftShader 绘制任务在 buffer churn 下命中 JIT 断言 →
  SIGABRT）。
- 部分 OEM 的密码输入框被系统安全键盘整体接管，IME 收不到 EditorInfo：
  设备断言记「平台接管」，敏感判定矩阵由 JVM `InputSensitivityTest`
  覆盖。
- WebView 收起后 DevTools 旧 target 可能僵尸：连接要按当前屏宽过滤、
  带超时重握手；旋转后可能残留多方向僵尸 target，不能按 pid 缓存命中。
- `dumpsys` 判定旋转成功要看实际字段（`mCurrentRotation`），uiautomator
  层级里的 rotation 属性优先于 SurfaceOrientation（部分设备横竖屏都可能
  缺失）。
- force-stop 当前默认 IME 可能触发系统切走默认输入法：套件开头重新
  `ime enable + set`；卸载重装后 RECORD_AUDIO 需重新授权（部分 OEM 拒绝
  adb 授权，走系统向导）。
- 引擎数据部署是异步的：全新安装后等 `.ready` 出现再跑套件。
- **`ime enable/set` 的组件串按 `flattenToShortString` 精确匹配**（ColorOS
  实测）：正式包必须写缩写 `com.feelime.ime/.FeelimeService`，全类名报
  Unknown input method；`.dev` 包（类包≠applicationId）注册为全类名。
  脚本一律用 `device_verify.py::IME_SVC`，不要手写。

### 4a. release 包冒烟（对将发布的 APK 本身）

release（`BuildConfig.DEBUG=false`）**没有**套件依赖的两样东西：设置页
测试输入字段（fixtures 块不建）与 DevTools（`setWebContentsDebuggingEnabled
(DEBUG)`）——设备套件直接跑会「test field not found」。冒烟走系统级断言：

1. 安装 release APK（正式签名，与已装的 debug 正式包互斥需先卸）；
   `am start SetupActivity` 后再 `ime enable/set`（fresh install 直接
   set 可能枚举不到）。
2. 首启断言用 firstlaunch 套件中对 release 有效的两项（F1b 设置内容进
   a11y 树、F2 无设置页 JS 错误），其余项 debug-only。
3. 键盘链路：打开 app 设置页「输入测试」（uiautomator 按文本找入口，
   正式功能非 fixtures）→ 聚焦输入框 → `dumpsys input_method` 的
   `mInputShown=true` → **键盘截图推 qwerty 键位坐标打键**（`nihao`+
   空格）→ ui_dump 断言 EditText 文本上屏「你好」。
4. 深层行为（stroke/标点两步流等）在同码 debug 包上跑设备套件覆盖；
   release 差异面只剩 R8/keep（keep 三件套已 established）。

### 4b. librime 行为排查：引擎侧日志是唯一真相源

「probe 正确而 app 异常」时先看**进程实际进引擎的按键流**——应用层以为
发了什么不算数。给 `spikes/.../feelime_rime_bridge.cpp` 的
`min_log_level` 临时改 0 重编 .so，librime 全量 INFO 日志（含
`process key:` 逐键序列、segmentation/translation 细节）经 stderr 进
logcat，tag `rime.feelime_m0`；查完还原。绕过 `checkEngineArtifacts`
gate：临时 .so 需同步改 `third_party/manifest.json` 对应条目的
sha256+bytes，构建完 `git checkout` 还原两者。实锤案例见
keyboard.md §9.3a「组合中禁自动追页」（JS 自动翻页产生的隐藏
PAGE_DOWN 在 librime 侧可见、在应用层不可见）。

### 4c. 词库换装/重编（issue #39 流程）

基底词库与全部 prism 必须成对同场编译（syllable_id 耦合；旧 prism 配新
table 实测词频错位到 51.7% 命中）。重编链路（host，无需 NDK）：

1. `scripts/research/fetch-native-engine-inputs.sh` 拉齐 pinned 源（含
   `rime-frost-96278d8.tar.gz`）。
2. 组装 shared 现场（prelude/essay/luna-pinyin schema + frost cn_dicts
   六件 + 仓内 umbrella 覆盖 `luna_pinyin.dict.yaml`；双拼/T9/fuzzy
   schema 从 assets 拷入），用 pinned host deployer
   （`build-cmake-native-engines.sh` 的 host-deployer 段单独构建）
   `--compile` 各 schema。
3. 模糊音矩阵：`scripts/generate-fuzzy-prisms.py --shared <现场>
   --deployer <bin>`；`--verify` 用 prism.txt 拼写集合做语义校验
   （byte 级会因 marisa 构建顺序差百字节，属预期）。
4. T9：先 `scripts/generate-t9-syllables.py`（读新 `table.txt` 重写
   keyboard.js 内联块，KEYBOARD_VERSION 两处 bump），再
   `FEELIME_T9_DEPLOYER=… FEELIME_T9_SHARED=… scripts/generate-t9-schema.py
   --compile`（顺带更新 engine-data MANIFEST）；模糊变体矩阵用
   `--fuzzy-all`（31 个 `luna_pinyin_t9_fuzzy_m{mask}.prism.bin` +
   部署模板，#73）。
5. 双拼键位图：`scripts/generate-keyboard-data.py`（prism.txt 派生，
   mock 有 golden 校验）。
6. `assets/engine-data/MANIFEST.json` 全量重算 sha/bytes；
   `third_party/manifest.json` 的 outputs 同步（checkEngineArtifacts
   gate 校验的就是它）。A/B 评测见 `scripts/research/dict-ab/README.md`。

## 5. 记录口径

验证记录绑定：被测产物（APK/键盘包 SHA-256）、运行环境（设备/模拟器）、
各套件通过计数、失败定性（功能回归 vs 环境怪癖）。修复后重跑的范围与
原失败范围一致；「上一轮该包通过过」不成立——换了字节就重新验。

## 6. 诊断可观测性（排查交互链路问题的标准流程）

黑盒交互（桥调用、深链跳转、触摸链）排查时**先建观测、再复现**，不要
目测截图猜。诊断体系（`Diagnostics.kt`）由设置页开关控制：内存环形
缓冲 400 条、只随「导出诊断」出设备、不落盘不进备份、**只记事件层位
与结构化值（锚 id / 屏幕几何 / 计数），不采用户输入内容**。

**排查流程**：设置页打开诊断开关 → 复现问题 → 导出诊断 → 按链对账。
已埋的关键链（tag `route`，2026-09-25 深链七轮连环修后建立）：

| 打点 | 含义 |
|---|---|
| `openSetupPage page=…` | JS 桥入口到达（缺 = 注解/JS 侧断） |
| `openSetup startActivity page=…` | Kotlin 发出跳转（page 空 = 只开首页） |
| `SetupActivity onCreate/onNewIntent target=…` | Activity 到达（冷启/热启两条） |
| `target hit=… attempt=N` | 锚命中（attempt>0 = 页面慢于首次注入） |
| `target MISS=…` | 重试耗尽未命中 |
| `pairSkip …` / `pair` | 成对符号字面回退现场：组合中/位置不可信/开关或分组拒绝/宿主条件（2026-11-20 起；查「偶尔不成对」先看这里） |
| `pairDel pair=… genOk=… caret=… known=… marker=…` | 每次退格时的成对记录账本：有无归属、代次是否匹配、预测光标、位置可信度、对内删除标记（2026-11-21 起；查「删除不成对」先看这里） |

配合已有 tag：`ui`（insets/焦点/触摸到达，issue #13 v3）、`engine`
（降级链路）。ace 上应用级 logcat 被 ColorOS 过滤（GC/framework 在、
应用 tag 全无）——**别指望 logcat，一律走诊断导出**；紧急定罪可临时
文件打点（`files/xxx.log` + run-as 读），合入前必须删净。

**验收纪律**（连环修的教训）：多环节交互的「验证通过」必须证明**链路
归属**——终态（如设置页显示目标内容）可能来自 am start 直发/上轮残留/
CDP 僵尸读数，只有链路打点能区分。改时序/状态语义前列全交互场景
（冷启/热启/搜索/预览触发的 ready 重入），每轮修完跑一遍场景清单，
只回归报障场景必然把新引入的 bug 带进下一轮。

## 手写原生崩溃回归

`FEELIME_ADB_SERIAL=<serial> python3 scripts/verify/device_handwriting_verify.py`
需要已核验安装的 debug APK 和 websocket-client；run-all 的 `9s handwriting`
及 input/kotlin-service profiles 会执行。本套件使用设置页测试输入框，
不清应用数据。真机 DevTools 端口可用 FEELIME_DEVTOOLS_PORT 指定。

检查实际 Melnyk 模型的冷/热加载与候选、NodeInfo 维度、无效请求后的恢复、
超过旧 4Ki 字符预算的笔迹、快速提交合并、切换默认 IME 后的服务销毁和
会话关闭、重新建立会话。最后对调试包主动发 SIGABRT，直接重启设置页
导出；校验原始 protobuf 的 PID、信号、模块帧和 Build ID，以及附件大小、
SHA-256 和截断标志。主动崩溃验证取证机制，不代表复现了用户的崩溃。
`--skip-crash` 仅调试识别段时使用，不能替代完整门禁。

新 `inkNative begin/done/throw` 包含引擎编号 e、req、线程 tid、阶段和耗时。
对同一引擎和请求逐段判读，包括 options/output/tensor/session 的 close；
业务 native 调用前同步写盘，图形路径按一笔构建/绘制分段。`inkReq` 的
arrive 是异步行，start 是 worker 同步行，waitMs 可判断积压。崩溃线程
可能在后台，不能单凭最后标记把某个 API 判作根因。

退出 trace 总是保留原始字节，不再以可打印率决定是否保存。每份 2MiB，
最近三份合计导出预算 6MiB；truncated=false 表示读到 EOF，true 表示超出
预算，unknown 是旧版附件。导出 header 带 SHA-256，可复核文件完整性。
缺失 trace、读取失败、保存失败和预算遗漏都有记录；系统可能已覆盖
trace，缺少附件时仍需从报障设备提供 bugreport/tombstone。

门禁临时移除模型来源这一项显式选择，验证 thin 默认能使用内置手写；
其余设置和数据保留，结束后恢复原来源选择。也检查进程以诊断关闭状态
启动后开启记录，主动 Java 主线程崩溃能同步保存栈。原始 trace 可离线
提取：`python3 scripts/verify/diagnostic_trace.py <诊断.txt> --output <目录>`。
无需设备或 protobuf 依赖；保存附件并生成 summary.json，含崩溃线程、
信号、模块、相对 PC、Build ID。旧截断附件解析失败会明确标记并保留原文。

Java 崩溃段使用 debug 且诊断开启时才响应的 DEBUG_JAVA_CRASH intent，
在应用主线程真实抛出异常；不采用 am crash 代替（部分设备实测返回
CRASH_NATIVE / SIGTRAP）。该入口没有产品控件，release 不响应。

## 候选分页不变量探针（#72，2026-10-27）

`scripts/research/run-candidate-paging-probe.sh <native-work-dir> [data-dir]`
对 host librime 跑 3 串（nihlkj/buysvkfhds/buvidku）× 3 词库（干净/
ASCII 学习词 fixture ×2：双词条与跨页变体）× 2 模式（none/iterator）矩阵，
none 与 iterator 均做逐帧断言（第 5 帧与终帧 preedit）；终帧首选断言定位
最后一条 KEY 行（不做全文搜索，防中间帧假通过）；每个用例断言恰好一次
COMMIT 且词正确（none/iterator 均查）。另跑 pages 模式留档旧壳病态。探针源
`scripts/research/probes/candidate-paging-probe.cc`（iterator 模式带
MUTATED 不变量：取页前后引擎状态必须逐字节一致；每帧另输出前 10 项候选
的 spans 顶点数 spanN 序列）。跨页 fixture 的前提成立有显式断言：buy 帧
前 9 项 spanN=0、buys 帧前 5 项 spanN=0（页大小 5），首个至少含两个
spans 顶点的候选确实在首页之外——前提不成立时整组断言按失败处理。修复回归的两层保证：
旧路径（每键 PAGE_DOWN×2 拖高亮）在 ace 词库上复现 `ni h lk/你好老`、
ASCII fixture 上复现 `b uy sv`；新路径（只读迭代器 + hint 取材 fallback）
全帧正确。注意：探针的 snapshot 会读取 top5/spanN 候选（触发惰性生成），
「none 模式」不是零读取 burst 对照。


## 发版证据账本（--release-evidence，2026-11-15）

发版不再从零重跑全量门禁（v1.4.10 实测白烧 63min）。段级证据持久化在
`~/.config/feelime/gate-evidence.jsonl`（repo 外，跨 commit 有效；run-all.sh
每段跑绿自动 `gate-evidence.py record`），发版入口一键判定：

```bash
bash scripts/verify/run-all.sh --release-evidence   # 不碰设备
# FRESH=有效证据；STALE=diff 触发须补跑；WEEKLY_DUE=设备段 7 天未跑
# 退出 0=READY；退出 4=NOT-READY（列出须补跑段）
```

有效性规则（`gate-trigger-map.json`，保守优先）：取该段最近一次 PASS 的
commit（须为 HEAD 祖先），其到 HEAD 的 diff 命中该段触发面即 STALE。
全局触发（任何段失效）：`app/src/main/java/**`、`scripts/verify/**`、
gradle 配置、`test-fixtures/**`；段级触发按资产域（keyboard assets 触发
键盘行为段、settings assets 触发设置页段）；白名单（docs/md/发布脚本）
不触发；`app/build.gradle.kts` 仅动 versionCode/versionName 行的 bump
commit 不触发。**代码与证据相同才复用**：日期相同不构成证据，branch 上
绿过不等于 main 上绿过（记账记的是跑绿时的 git_sha，非祖先记录作废）。

与 /tmp 中断续跑 state 的区别：state 绑 apk/git/tree 指纹、跨 commit 即
作废，只服务断点续跑；证据账本才是发版决策依据。发版双 bump commit
（仅修改 `app/build.gradle.kts` 版本行、`VERSION` 及 `keyboard.js`/
`keyboard.legacy.js` 的 `KEYBOARD_VERSION`）不再烧毁已有证据；可用
`run-all.sh --stale` 一键仅补跑过期段，并支持 `--parallel-serials s1,s2`
多模拟器并行加速。

## 发布产物门闸（--verify-sha）

`scripts/publish-release.sh v<ver> --upload --verify-sha <清单>` 把「必须发布
验收过的字节」固化成脚本门闸，任何不一致都在创建 release 之前失败：本地
tag 存在且 HEAD 即该 tag（从 tag worktree 构建）、工作区干净、`--verify-sha`
必填。清单为 sha256sum 格式，必须**恰好**列出本版本 thin/full 两个文件各
一次——畸形哈希、重复条目、无关文件、缺任一文件都拒绝（`sha256sum -c`
本身只验证清单已有条目，挡不住这些）；随后在 release-dist 内做字节比对。
清单路径按调用者目录解析，相对/绝对一致。冒烟通过后不要改动任何源码/
构建输入再触发构建；SHA 不一致时按新产物重新走验收，而不是放宽门闸。

隔离测试 `scripts/research/test-publish-release-gates.sh`（stub 临时仓库，
不碰真实仓库/SDK/GitHub）：10 个失败场景必须 REJECT 且 `gh release
create/upload` 零调用；完整正确清单（绝对/相对路径各一）门闸放行并恰好
调用一次 create 与 upload。post-upload 的远端 digest 核验依赖真实 gh api，
不在该测试的断言范围。

### X-ASR 本地兼容性回归

冷加载 A/B：debug-only `AsrLoadBenchmarkActivity` 在独立的
`:asrBenchmark` 进程构造相同的模型链，记录校验/各模型/整体初始化时间、
20ms 采样的 RSS 峰值，并回放私有 WAV 后只退出该测试进程。设备锁内执行
`device_asr_load_verify.py --wav <私有16kHz录音> --expected <预期整句>
--output <仓库外JSON>`，显式指定 `FEELIME_PKG`、`FEELIME_ADB_SERIAL`。
默认交替跑 `1,3,2,2,3,1` 个加载线程，每轮须有不同 PID，转写与标点结果
均须一致；不强停输入法，不清除模型与偏好。RSS 含共享页，仅比较同机
同构建的新进程，20ms 采样不保证捕获更短的峰值。
采用并行方案前还须运行 `AsrModelLoadsTest`：验证任务重叠、单模型不额外
起线程、一路失败或等待线程被中断时仍等待所有构造结束。生产日志中的
`Model part` 与 `Models ready` 分别给出分项和整体耗时；热启动不应再次
出现这些日志。测得收益只归于初始化阶段，不能当成推理速度提升。

先跑 `:app:testDirectDebugUnitTest --tests 'com.feelime.ime.AsrHotwordsTest'`，
它将实际 Kotlin 热词编码输出到 `app/build/asr-xasr-hotwords.txt`。随后用
安装了与 App AAR **相同版本** sherpa-onnx 的 Python 执行
`scripts/verify/asr_xasr_compat_verify.py --streaming-dir <流式模型目录>
--offline-dir <整句模型目录> --wav <16kHz单声道录音>`。
脚本检查依赖版本、模型文件哈希、真实 Kotlin 编码能否被 native 接受，
并打印补齐尾部后的转写。版本失配或 native 跳过热词直接失败，不能用
较新版主机依赖的成功结果代替 Android 验收。

当前版本为 `1.13.6-feelime-context1`，主机模块也须从同一补丁源码编译。
外部录音集可用 `--cases <JSON>`（数组，每项含 `id`、`wav`、`expected`，
可附 `sha256`）检查整句结果，包含重复/漏字；`--hotwords <协议文件>`
选择 JVM 导出的真实协议。运行 JVM 时指定 `FEELIME_ASR_HOTWORDS_FILE`
可从私有文本读取热词，导出到 `app/build/asr-xasr-private-hotwords.txt`。
这些文件和录音只放仓库外，英文权重需覆盖 12、15、20，中文需含叠字。

底层概率回归：用 C++17 编译 `scripts/research/sherpa-context-test.cc` 与
补丁源码的 `sherpa-onnx/csrc/{context-graph,log}.cc`，include 指向源码根。
它逐项对照完整词表的参考计算，覆盖重叠/后缀词、候选筛选前评分、静音与
未知字符不变、有声总概率守恒。无热词时两种方法应逐句一致；带热词还需
用无关中英文录音检查误插入，记录实际耗时。

Android 回放使用 debug-only `ModelSmokeTestActivity`：放置 16 kHz PCM16
到应用私有 `files/asr-smoke.wav`，启动时传 `--es engine xasr`；默认读取
设备已保存热词，也可用 `--es hotwords <换行分隔的热词>` 做权重对照，
不修改偏好。读取 `files/asr-smoke-result.txt`，核对 native 版本、流式、
整句与两段式结果；每次删去旧结果并等待本次完成，不能拿上次结果验收。
自动执行用 `device_asr_hotwords_verify.py --cases <私有JSON> --output
<仓库外的结果JSON>`，显式给 `FEELIME_PKG`、`FEELIME_ADB_SERIAL` 并在
设备锁内运行。可加 `--hotwords-file <私有文本> --latin-weights 12,15,20`
回放权重矩阵；每项 `stream_contains` 数组指定流式必须各出现一次的词。
脚本逐次校验应用内录音 SHA-256、等待新结果、对比整句并清理临时录音，
避免 stdin 截断或旧结果造成假验收。

改动识别模式时还须验证：短句说完立即停止；只整句录音超过 24 秒且尾段
仍出字；只整句连续两次录音第二次无模型重载；必需模型缺失时录音前报错；
两个引擎 × 三种模式的卡片、实际加载模型与热词提示对应。

真机明确禁止重置应用时，验证驱动必须设置 `FEELIME_DEVICE_NO_APP_RESET=1`。
`device_verify.prepare()` 会跳过强停与磁盘偏好修改；任何经过该模块的
`am force-stop` / `pm clear` 和 `app_hard_reset()` 都在调用 adb 前报错。
保护回归：`python3 scripts/verify/test_device_no_reset.py`。这一模式不用于
需要清空基线的完整门禁，完整门禁应在允许重置的独立模拟器上跑。

X-ASR 模型已就绪并已选中该引擎时，可在设备锁内运行
`python3 scripts/verify/device_asr_modes_verify.py`（显式给 `FEELIME_PKG` 与
`FEELIME_ADB_SERIAL`）。它检查三种模式的真实麦克风启动/停止、模型卡片
裁剪，以及只整句第二次启动不重载模型；结束时恢复原识别方式。加载日志
按每轮单独采集，避免 Android 环形日志覆盖早期记录而误报重载次数。


### 保留数据的验收设备

`run-all.sh` 会复位应用，只在可清空的模拟器上使用。需要保留模型和
用户设置的真机，设 `FEELIME_DEVICE_NO_APP_RESET=1` 后跑专项冒烟，
禁止清数据或 force-stop；升级后可结束指定应用 PID，再重新选择 IME。
并存包显式指定 `FEELIME_PKG`，安装前后核对包名、版本、APK SHA 和
内置键盘 VERSION。安装通过 `install-debug-apk.sh`，远程设备可设
`FEELIME_INSTALL_SSH` 与 `FEELIME_INSTALL_URL`，脚本保留资产核验并在
目标机 HTTP 下载、核对 SHA 后本地安装；测试后清除两端临时 APK。

1.5.0 专项覆盖：定制符号停用后的入口、常用表删行、九键单 3 首选「的」、
额外长按符号、边缘 L 原位松手、手写拼音、123 互斥提示、分词键动作
保存与恢复、超过 2000 字完整粘贴、新复制内容一次提示、独立振动参数
与光标反馈。强度体感仍须由使用者在目标设备确认。

复制提示专项使用 `run-all.sh 9t`（input profile 自动包含）：系统剪贴板实际复制
→ 首次显示提示 → 完整粘贴 → 重开不重复 → 删除最新条目不提示旧内容
→ 杀进程重开仍不重复。随后运行剪贴板编辑专项：完整 Unicode 保存留框、
关闭弃稿、粘贴前收束未完成的拼音并释放编辑路由、单条删除撤销、原位置恢复、
编辑后保留滚动位置、外部进入回顶部、保存后重启持久化。编辑卡的保存、
粘贴和关闭必须走设备真实触摸（DOM click 不覆盖按钮焦点切换）；剪贴板动作
不依赖引擎 flush 回执，延迟的旧会话回调不能让动作挂起或重复上屏。只在可复位的
模拟器上执行，测试会清空测试历史并写入生成的复制内容。


设置页的设备操作统一使用 `fv_common.settings_tap`：先真实点击展开目标外层的
折叠卡片，再滚动和点击控件；点击前检查目标命中，并避开原生状态栏、导航栏。
引擎候选读取排除顶栏剪贴板提示按钮，避免把复制内容误认成拼音候选。
验证证据脚本直接读取 run-all 的段注册表，新增段同时纳入发版证据检查。

1.5.0 本轮测试稳定性记录：手写段第一次触摸后等待可见候选超时，自动重试通过，
具体原因尚未确定。原始日志保留在本轮私有测试目录，后续应在超时现场保留
请求号、笔画状态和页面/原生诊断记录，区分触摸未到达、识别未完成与显示被重置。
本轮最慢段为 extended（591 秒），其次为 input-prefs（310 秒）；可作为后续
缩短测试等待与导航时间的优先目标，不代表输入法本身的响应耗时。

计算器设备专项使用 `run-all.sh 9u`（input 和 keyboard-js profile 自动包含），
本地 `calculator_tests.js` 验证括号、优先级、有限小数精确计算、循环小数
舍入、非法算式及第三方库哈希；键盘模拟测试覆盖工具栏上栏、面板互斥、两种
上屏及错误禁用。设备验收需走真实工具栏按钮和键盘点击，核对宿主上屏全文，
并重启验证两个上屏按钮可用、工具栏位置保留。长提示以实际渲染行数验证 1/1.25/1.5 倍停留时长。

### 自定义键盘 v3 的回归范围

日常入口 `run-all.sh` 默认 daily；全量需显式 `--profile full`。指定段和
`--from` 保留单段/续跑语义，显式 `--profile daily 9d` 才追加专项。测试装包
默认 thin，语音验证显式 `install-debug-apk.sh <serial> --models full`。

v3 的验收按连续操作检查：创建/复制 → 安装/启用 → 输入 → 删除尾键后
重输 → 展开逐音节选择 → 空格确认；全拼、四种双拼及三字母分组分别覆盖。
混排键需验证长按候选和收起取消。版本历史以真实文件存储测试为准：
`KeyboardHistoryTest` 覆盖分支恢复、摘要/统计、写盘中断与失败重发身份。
设置页只检查控件接线，不用预设的成功响应宣称存储正确。

设备专项：持有设备锁后运行 `python3 scripts/verify/device_keyboard_v3_verify.py`，
以真实安装器和触摸验证 14 键全拼、复制键盘、四种双拼的删除重输、空格
上屏及历史分支恢复；结束只删除该轮资源。与 daily 串行使用同一个 APK。

键面能力验收（3.76.0）：先用真实源码预览核对深浅 × 横竖四张图；随后用原草稿的临时副本调用实际模型，验证 read_skill 能发现样式和手势声明、修改后仍可安装。退格用非末尾光标验证：左右拖动期间连续删除/反向恢复，上滑只删除前缀、下滑恢复；关闭继承后拖动/长按无动作而点按仍退格。取消手势也要结束删除缓冲。字母下滑大写与横滑移动光标都检查宿主输入框，不能只断言桥函数被调用。原会话文件和选中键盘在收尾核对并恢复。

### 语音优先模式专项（#141）

在启用系统手势导航的 Android 10 以上设备上检查。使用含模型的 Dev 包，在「语音识别」里授予麦克风权限、打开「语音优先模式」。用普通文本和密码两个测试框，避免用真实账号或聊天内容。网页预览能检查外观和拖动，系统返回手势、窗口触摸范围和实际录音需要在 Android 上验证。

| 操作 | 应看到的结果 |
| --- | --- |
| 唤起输入法，单击话筒，等到可以说话再单击停止 | 只显示语音按钮。启动后出现红色停止键，结束后恢复话筒。未点击前没有录音。 |
| 按住话筒，等可以说话后松开。再试一次，按住后上滑取消 | 第一次正常结束。第二次显示取消提示，不提交本次尚未上屏的内容。 |
| 立即拖动话筒到屏幕内任意一点，松手，展开键盘再返回 | 保持松手位置，不开始录音。横竖屏分别记忆。 |
| 贴左边，从话筒中心向右拖到另一侧，再向内拖 | 两边都能吸附，离边恢复圆形，应用没有被系统返回手势关闭。按钮外的边缘仍能触发系统返回。 |
| 在完整键盘中切换驻留和悬浮，每种状态分别收成话筒再展开 | 保留之前的完整键盘状态和悬浮几何。关闭输入法再唤起，重新进入语音模式。 |
| 将横屏、悬浮键盘、语音按钮的不透明度分别调到 45%、65%、80% | 三项独立。横屏悬浮为 65%，语音按钮为 80%，停止键不随按钮变淡。 |
| 在录音或长按等待期间切换到密码框，再切换回普通文本框 | 录音停止，密码框里只有完整键盘，不出现返回话筒入口。回到普通框时没有残留录音。 |

检查结束后恢复原来的开关、显示方式和不透明度。复现拖动异常时记录系统导航模式、方向、起止位置和触摸事件类型，不采集输入内容。

### 完整版换精简版时的模型保留实验（#143）

在 Android 14 模拟器上，以同一签名、包名和 1.6.0 版本分别构建直装完整版与精简版。
两次实验开始前都确认没有已下载的模型，不清空用户数据。

- 直接用精简版覆盖完整版。完整版中 X-ASR 的 10 个文件只在 APK 内，
  覆盖后这 10 个文件全部消失，应用私有目录里也没有安装记录。
  因此不能直接把精简版当成所有用户的增量更新包。
- 在实验版中先将两套内置模型复制到私有目录的临时子目录，逐文件比对
  清单中的长度和 SHA-256，最后写入 INSTALL.json 并重命名目录。
  确认 ModelStore 对两个角色都返回 Directory 后再覆盖安装。
  使用同一段 mixed-zh-en.wav 测试，换包前后流式、整句及两阶段合并
  文本分别一致。此例模型副本占用约 329 MiB。

这只验证了模型文件相同的换包路径。正式提供精简升级前，还需要校验目标
版本的模型清单，处理可用空间不足、用户取消、复制中断、已有下载模型
及旧版回滚。不能仅根据当前版本显示「模型已内置」就推荐精简升级。

### 系统自动填充与敏感剪贴板的可行性验证（#111、#142）

Android 14 模拟器使用独立实验包，测试服务只响应自己的演示输入框。
测试时先启动设置页，等安装后的输入法注册完成再选择 Feelime；
输入框获得焦点后再次查询当前输入法，避免在系统键盘上误判。

- 自动填充服务提供一条虚构的数字建议。输入法通过 Android 的
  InlineSuggestionsRequest 发起请求，收到一个 InlineContentView 后
  在键盘上方展示。点击建议，从宿主 EditText 读到完整的六位字符串，
  首位为零。没有读取短信或通知。此验证不代表所有系统都提供验证码。
- 将带 EXTRA_IS_SENSITIVE 标记的纯文本放进系统剪贴板，在普通文本框
  验证历史与候选均无该条目，再执行选择面板已有的「粘贴」动作。
  宿主 EditText 收到完整测试文本。测试没有读取 IronFox 的实际标记，
  也不代表浏览器自绘编辑框支持系统粘贴。

### 自研中文引擎专项

实验资源准备和运行方法见 [spikes/pinyin/README.md](../../spikes/pinyin/README.md)。宿主回放同时验证原始全拼基线与新方案。基线 5736 条逐条比对不覆盖简拼或模糊音，这两项由独立断言覆盖。新方案另测全拼、九宫格的全部 32 种开关组合、混输、双拼和分组键盘、笔画、规范化音形码表、短语及学习行为。

设备专项使用独立调试包，先启动设置页，等待系统列出该输入法，启用后由持设备锁的调用方运行。用临时只读模拟器且实验包首次安装时可以设置 FEELIME_VERIFY_FRESH_PROFILE=1，额外检查重复点选「天启」、忘记后恢复「天气」，并通过真实草稿和安装接口测试 14 键键盘。系统声明物理键盘连接时，产品禁用分组键盘，此项记作 BLOCKED。测试会在实验包中生成学习记录，勿用于日常包。

基础词库专项在持锁的空白临时模拟器上运行，使用独立调试包，并设置 FEELIME_VERIFY_FRESH_PROFILE=1。脚本 scripts/verify/manual/device_pinyin_base_verify.py 从留档源表激活，检查独立索引落盘、全拼和自然码双拼及九键的专有词上屏，再切回内置库。加 --documents 时改由 Android 文件选择器选取文件，额外验证追加词条、清空和音形码表。两种路径均需独立的空白环境。宿主回放另测多音字、列顺序、旧映射保活、同槽更新、损坏索引重建。

文件选择器专项还需用 scripts/verify/ui-dump/build.sh 生成 feelime-ui-dump.jar。由持锁的调用方把它传到临时模拟器的 /data/local/tmp，设为只读，并将设备端路径写入环境变量 FEELIME_UI_DUMP_JAR。结束时删除设备端的 jar。Android 14 上系统自带的 XML 导出工具可能在遍历文件列表时遇到空节点并退出。测试使用 UiSelector 按文件名定位，再由 adb 触摸实际文件，最终以设置页的激活状态、键盘候选和上屏文字判定。

## M1 自然码回放

Linux x86_64、JDK 17 以上。先构建 directDebug 薄包，准备桌面版 ONNX Runtime JAR（实测 1.27.0）和解压的 M1 v0.4.1 目录。回放使用应用实际的 JNI、简体转换、候选筛选、编码和选首选逻辑，按应用常量校验模型与词表 SHA-256。不会下载或上传数据。

在仓库根目录运行，`ORT_JAR` 和 `M1_DIR` 分别指向上述文件和目录。首次建议运行十条固定用例，首选不符时脚本返回非零。学习词保护和迟到的编辑器回调另由 `ContextRerankerTest`、`WordContextTest` 单独覆盖。

```bash
./gradlew :app:assembleDirectDebug -PfeelimeModels=thin
d=$(mktemp -d "$HOME/tmp/feelime-m1.XXXXXXXX")
./spikes/pinyin/replay-m1.sh "$d" "$ORT_JAR" "$M1_DIR"
```

全量对照使用[公开 Nova 数据](../../spikes/pinyin/README.md#复现)，将原表路径放入 `NOVA_TSV`。输入文件前三列依次为自然码、前文、目标文字。第四列可选，填写该键串下已选过两次的词，每条独立清空学习记录。输出 `results.tsv` 依次为行号、关闭和开启模型的首选。统计首选精确命中，残留编码计错。自定义数据只输出统计，需同时比较改对数、改错数和具体错例。

```bash
echo "29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b  $NOVA_TSV" | sha256sum -c -
python3 - "$NOVA_TSV" "$d" <<'PY'
import random, sys
from pathlib import Path
root = Path(sys.argv[2])
rng = random.Random(42)
with (root / "full.tsv").open("w") as full, (root / "short.tsv").open("w") as short:
    for row in Path(sys.argv[1]).read_text().splitlines()[1:]:
        _, _, _, text, keys, _, left = row.split("\t")
        assert len(keys) == 2 * len(text) and len(text) >= 4
        print(keys, left, text, sep="\t", file=full)
        n = rng.choice([2, 2, 3, 4])
        print(keys[-2*n:], left + text[:-n], text[-n:], sep="\t", file=short)
PY
for kind in full short; do
    ./spikes/pinyin/replay-m1.sh "$d/$kind" "$ORT_JAR" "$M1_DIR" "$d/$kind.tsv" >/dev/null
done
```
