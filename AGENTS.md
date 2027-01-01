# AGENTS.md — AI 协作指南

给 AI agent（和新同事）的工程约定与操作手册。读完本文件即可安全地改代码、
跑门禁、发版本；产品语义的权威出处见 [docs/README.md](docs/README.md)。

## 项目一句话

Feelime 是一个 Android 离线输入法：Kotlin `InputMethodService` + WebView
渲染的 HTML 键盘（`app/src/main/assets/keyboard/`），通过 token 鉴权的
JS Bridge 调用 `InputConnection`；离线语音（sherpa-onnx 流式 + 整句
纠错双通道）与 librime 中文引擎。

## 仓库布局

```
app/src/main/assets/keyboard/   键盘前端（index.html / keyboard.js / keyboard.css / VERSION）
app/src/main/assets/settings/   完整设置页（HTML，不参与键盘热更新）
app/src/main/java/com/feelime/ime/   IME 服务、Bridge、引擎、面板、更新（Kotlin）
app/src/main/res/               图标与资源（ic_launcher.xml 与 docs/branding 同源）
scripts/verify/                 自动化验证套件（mock / css lint / 设备门禁）
scripts/research/               ASR 回归门禁、Hunspell 前缀索引生成、native
                                词典引擎 pinned 构建管线与验证脚本
docs/                           文档（见 docs/README.md 的主题索引）
tools/                          真实源码预览（keyboard-preview / settings-preview）
spikes/                         独立 Gradle 工程：librime 引擎冒烟、ASR 基线
test-fixtures/                  验证测试数据（旧代键盘源码、双拼键位表）
third_party/                    许可证清单与来源闭包
```

## 常用命令

```bash
./scripts/setup-assets.sh          # 首次：下载 sherpa-onnx AAR/模型（SHA-256 校验，
                                   #   安装到 ~/.config/feelime，全 worktree 共享）
./scripts/install-debug-apk.sh <serial>
                                   # 构建+装机一条龙：assembleDirectDebug → 核验
                                   #   APK 内键盘/设置资产 sha 与仓库一致（防「改完
                                   #   代码忘重建、装旧 APK 假失败」）+ 源码 mtime
                                   #   兜底（Kotlin 域旧产物同样拦截）→ adb install。
                                   #   --no-build 复用现有产物；--allow-stale 显式
                                   #   强装旧产物（仅复现历史 bug 用）
                                   # 默认 thin；语音测试显式 --models full。
                                   # 远端 HTTP 安装参数见脚本头，设备操作自动拿锁。
                                   # 真机验证装机必须走本脚本，禁止手搓
                                   #   「gradlew … | grep … && adb install」管道链：
                                   #   grep 命中 "BUILD FAILED" 也返回 0，构建失败
                                   #   照样装旧 APK 假成功（2026-09-29 两犯实录）
./scripts/push-keyboard.sh --local # 键盘热更新：打包本仓键盘并推到设备（裸调需要 zip 参数）
```

**debug 包名带 `.dev` 后缀**（`com.feelime.ime.dev`，名称 "Feelime Dev"），
与 Play/直装正式包（`com.feelime.ime`）**可同时安装**、数据目录独立。
配套约定：

- 验证脚本/工具的包名统一走解析：`FEELIME_PKG` 显式指定 > 设备装了
  `.dev` 就用 `.dev` > 正式包名（`device_verify.py::_resolve_pkg`、
  `run-all.sh`、`push-keyboard.sh` 同规则）。**正式包冒烟时显式
  `FEELIME_PKG=com.feelime.ime`**。
- **组件名字符串按命令分两类**（类在 namespace `com.feelime.ime` 下，
  不随 applicationId 变）：
  - `am start/force-stop` 等：宽松解析，任意形态都行——统一写全类名
    `{PKG}/com.feelime.ime.FeelimeService`（`.dev` 包下 `pkg/.Svc`
    缩写会按 applicationId 拼出不存在的类，全类名对两个包都对）。
  - **`ime enable/set`（ColorOS 实测）按 `flattenToShortString` 精确
    匹配注册表**：正式包注册形态是缩写 `com.feelime.ime/.FeelimeService`，
    写全类名反而报 Unknown input method；`.dev` 包类包不同、注册为全类名。
    一律用 `device_verify.py::IME_SVC`（按 PKG 自动选形态），不要手写
    组件串。

分享 Dev APK 时直接复制 Gradle 输出的 `Dev APK:` 文件到目标目录，保留完整文件名。
例如 direct 精简包用 `cp app/build/outputs/dev/direct/thin/*.apk "$DEST/"`。
`outputs/apk/` 下的固定文件名只供装机脚本使用。分享前核对下载文件与构建产物的 SHA-256。

## 本机构建环境（不入仓库）

换机器 / 新环境从零到出第一个 APK 的完整步骤（JDK 版本、gradle 代理、
SDK 定位等必踩坑的规避）见
[docs/development/building.md](docs/development/building.md)。

仓库面向开源，任何主机名、本机路径、签名凭据都不得入库；它们统一放在
每台机器的 `~/.config/feelime/`，所有 worktree/clone 共享一份：

```
~/.config/feelime/
├── env.sh      # KEY=VALUE 行、'#' 注释；键位表见下
├── models/     # ASR 模型树（setup-assets.sh 的安装目标，一次下载处处可用）
└── android/    # 大件构建资产（sherpa-onnx AAR）
```

加载语义（`scripts/feelime-env.sh` 与 `app/build.gradle.kts` 一致）：
文件被**解析**（不执行），只填充**未设置**的 `FEELIME_*` 变量——显式环境
变量永远优先。`env.sh` 键位（全部可选）：

| 键 | 用途 |
| --- | --- |
| `FEELIME_ANDROID_HOME` | Android SDK |
| `FEELIME_NDK_HOME` | NDK（pinned native 管线用） |
| `FEELIME_AAPT2` | aapt2 覆盖路径（x86_64 主机必配，见验证节） |
| `FEELIME_MODELS_DIR` | 共享模型树位置（默认 `~/.config/feelime/models`） |
| `FEELIME_ANDROID_DIR` | 共享 AAR 位置（默认 `~/.config/feelime/android`） |
| `FEELIME_ADB_SERIAL` | 门禁默认测试设备 |
| `FEELIME_ASR_FIXTURE` | ASR 门禁录音（16 kHz wav，自备、不入库） |
| `FEELIME_PREVIEW_ROOT` / `_URL` | demo 预览发布目录 / 访问链接前缀（`tools/deploy-preview.sh`，见外观变更流程） |
| `FEELIME_BUILDER_SSH` / `_DIR` / `_SDK` | 远端构建机（JVM 套件） |
| `FEELIME_DEBUG_KEYSTORE` / `_STORE_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD` | 调试签名（缺省用 Android 默认 debug.keystore） |
| `FEELIME_RELEASE_KEYSTORE` / `_STORE_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD` | 发布签名（正式私钥离线保存） |

**调试签名必须跨机构建一致**：默认 debug.keystore 每台机器不同，签名
不一致的包互相「升级」会被系统判定为不同应用、强制卸载重装——用户设置、
常用词、词库全部丢失（输入法还要重新启用）。所有参与构建的机器把同一份
`debug.keystore` 放在 `~/.config/feelime/` 并在 `env.sh` 配置
`FEELIME_DEBUG_KEYSTORE` 指向它。

模型目录解析优先级（`FEELIME_MODELS_DIR`）→ `~/.config/feelime/models` →
旧版仓库内 `app/src/modelAssets/full`（向后兼容，逐步废弃）。

**无模型 APK 的设置页下载验证**：thin/无模型 APK 在设置页走 ModelStore
下载。当前产品的下载源由设置页「模型源」选择驱动（`hf_mirror` /
`official` / `custom`），构建时嵌入的 `models/dev-urls.json` 镜像前缀
**只在设备端源选择为空时生效**。`custom` 接受 http/https（下载完整性
由 manifest 的 SHA-256 逐文件校验兜底，transport 不是信任边界）；custom
base 按 HuggingFace 仓库结构拼接（`base + <owner>/<repo>/resolve/main/ +
downloadPath`），自建源需镜像该目录布局：

```bash
# 生成本机 web 根并起 Range-aware 临时 server（设备下载器用 Range 续传，
# `python3 -m http.server` 不支持 Range 会损坏 .part，勿直接用）
scripts/dev-models.sh --serve <设备可达的主机或IP> 8765
# 之后构建 thin 包：-PfeelimeModels=thin -PfeelimeDevModels=true
# 注意：设备端「模型源」若已固定为 hf_mirror/official，需在设置页改回
# 或清除，dev 前缀才会生效；hf-mirror 上的部分模型对象与发布归档不一致
# （如 streaming encoder），固定走它必然校验失败
```

## 验证（改动的验收标准）

方法、套件清单与平台怪癖的完整说明见
[docs/testing/verification.md](docs/testing/verification.md)。速查：

```bash
# 本地三层（无设备，秒级）——任何改动至少过这三层
node scripts/verify/css_lint.js
node scripts/verify/mock_bridge_tests.js
ANDROID_HOME=… ./gradlew testDebugUnitTest

# 设备层（环境变量注入；run-all 第一步核对装机 APK SHA）
export FEELIME_ADB_SERIAL=<serial>
export FEELIME_VERIFY_APK=$PWD/app/build/outputs/apk/direct/debug/app-direct-debug.apk
export FEELIME_ASR_FIXTURE=$PWD/mixed-zh-en.wav   # 本地自备 16kHz wav，不入库
# 可选：FEELIME_BUILDER_SSH 可把 JVM 套件放到远端跑；仅本机构建时无需设置
bash scripts/verify/run-all.sh    # 默认 daily；全量显式 --profile full（--resume/--from 续跑；
                                  #  开头 pm clear 基线复位，段间清扫，flock 单设备锁）
bash scripts/verify/run-all.sh --release-evidence
                                  # 发版证据查询（不碰设备）：按段级证据账本
                                  #  （~/.config/feelime/gate-evidence.jsonl，每段
                                  #  跑绿自动记账）+ gate-trigger-map.json 判定每段
                                  #  对 HEAD 是否仍有效（FRESH/STALE/WEEKLY_DUE）。
                                  #  全 FRESH 退出 0=可发版；否则退出 4 列出须补跑段。
```

**快速发版序列（15 分钟改造，2026-11-15 codex 方案）**——发版不再从零重跑全量
门禁（v1.4.10 实测白烧 63min：当天 daily 绿过的段被整跑）：

1. `run-all.sh --release-evidence` 全 FRESH 是发版前置（STALE 段=diff 触发
   必跑、WEEKLY_DUE 段=周回归逾期 7 天，都要先补）；本地三段（~70s）照跑。
2. 产物只构建一次：`publish-release.sh v<x> --build-only` → ace 冒烟
   （`scripts/release-smoke.py`，产出 sha 清单）→ `--stage --verify-sha <清单>`
   （**不重建**，读 release-dist 固定字节，GitHub draft）→ Play
   `publish-play.py --stage-only`（edit 不 commit）→ 内网暂存 → 冒烟过了
   统一放行：`publish-release.sh v<x> --finalize` + `publish-play.py
   --finalize-edit <id>`。上传与 ace 冒烟并行。
3. 材料一份录入多处生成：`generate-release-pages.py --json release.json`
   （内网 index + googleplay 四处 + notes；锚点失配 fail loud）。
4. 周回归：设备段每 7 天至少一次全覆盖（`--profile full`，支持
   `--parallel-serials s1,s2` 多模拟器并行），证据账本自动判 WEEKLY_DUE；
   双 bump 版本 commit（仅改 `app/build.gradle.kts` 版本行、`VERSION`、
   `keyboard.js`/`keyboard.legacy.js` 的 `KEYBOARD_VERSION`）不再作废证据；
   发版前可用 `run-all.sh --stale` 一键只补跑 STALE/WEEKLY_DUE 段。
   `8-editor` 在 AVD 上自动跳过依赖物理触摸的光标滑动（真机用
   `device_cursor_host_verify.py` 单独覆盖），其余 30+ 条用例在 AVD 正常通过。

**键盘新增视图/浮层（互斥收口，2026-09-29 定案）**：

keyboard.js 的整屏级视图（键区替换层 `.kb-layer`、快捷设置/剪贴板/
模式菜单等抽屉）**必须登记 `EXCLUSIVE_VIEWS` 注册表**（判开方式 +
close 方法 + 返回层字段），自己的 toggle/open 入口开头调一行
`this.closeOtherViews('自己的名字')`。登记即与全部视图双向互斥；
`hideKeyLayers` 动态扫 `.kb-layer`，层叠加这条路也已堵死。**守门测试**
（mock `mutex gate` 两条）会枚举 DOM 层比对注册表、跑全对全矩阵——
新视图漏登记直接红，不要靠手点验收发现叠层（统计浮层、定制面板
两轮同款事故的教训）。局部小浮层（comboPopup/expandLayer/
panelEditor/phraseCard）语义上是叠放小部件，不进表。

**设备层手验（不走 run-all 时的两条铁律，2026-09-28 实录）**：

1. **双包并存必查默认 IME**：设备上 release 包（发版冒烟残留）与 .dev 包
   并存时，点编辑框唤起的是**系统默认 IME** 的键盘——CDP 会连到旧代码的
   键盘页白忙一场（症状：新行为完全不生效 / strictReady 模式恒
   preparing）。动手前先
   `adb shell ime set com.feelime.ime.dev/com.feelime.ime.FeelimeService`
   并核对设置页首页状态为「默认输入法在线」。
2. **覆盖安装新包后必须 `am force-stop` 重启 IME 进程**：输入法服务进程
   跨 `install -r` 存活并继续跑旧 dex，hello/新逻辑全是旧行为。CDP 的
   devtools socket 名随 pid 变（`/proc/net/unix` 现查）；force-stop 后
   系统 may 把默认 IME 回落给其他包，重新 `ime set`。

## 词典引擎数据（engine-data）

`app/src/main/assets/engine-data/`（rime/hunspell/mozc/assoc 数据，约 66MB）随仓库
分发，构建时 `checkEngineArtifacts` 按 `third_party/manifest.json` 与
`MANIFEST.json` 的 SHA-256 逐文件核对。只放**运行时消费**的文件——词库源
`luna_pinyin.table.txt`（18MB 文本，运行时只加载 .bin）住在
`scripts/data/`，host 生成脚本（char-pinyin / t9-syllables / t9-schema）
从那里读；它进 APK 曾白占 17MB（2026-09 定罪），别再搬回去。再生成走
pinned 管线（输入全部是上游开源归档，哈希钉死）：

**手加/改 engine-data 文件必须同步登记 `MANIFEST.json`**（bytes+sha256）：
`checkEngineArtifacts` 校验已列出文件的字节与哈希；设备端 `EngineDataStore`
按 MANIFEST 部署，不登记 = 永远不落位（2026-09-28 #20 实录：手加
feelime_flypy.schema.yaml 后设备报 `missing input schema`，登记后即好）。

**反向守卫（2026-11-21）**：`checkEngineArtifacts` 同时拒绝 `engine-data/`
下**未登记**的文件（`MANIFEST.json` 自身除外），构建直接失败。此前只管
「清单里有的文件」，多出来的会静默进包：#91 全链重编时生成脚本把
`luna_pinyin.table.txt`（18MB，`txt` 在 noCompress 名单里=原样进包）和
`rime/fuzzy/` 下 31 个与顶层重复的 fuzzy prism 拷回了 assets，APK 白胖
19MB，直到 1.4.12 查包体积才发现（运行时零消费）。如果 §4c 重编后又
冒出来，把文件挪回 `scripts/data/` 或删掉，别加登记——它们本来就不该
部署。

## 界面弹框纪律（2026-11-22 用户裁定）

- **禁止使用原生 `window.confirm/alert/prompt` 或系统原生确认框**：设置页/键盘页的确认一律用页面内自绘弹层（复用 `.ck-modal` 骨架），样式跟随主题，禁止出现突兀的系统白框。
- 破坏性操作（删除键盘、覆盖安装、签名异常继续安装等）用自绘确认框，危险按钮用 `btn danger`，取消/确认文案走 i18n。

## 可加载键盘（keyboard-addons/）

键盘是一等身份：内置键盘 id 就是模式名，外挂键盘 id 是
`addon:<packageId>`；14 键全拼与 14 键双拼是两个独立包，不再有
`kb_layout` 开关。包放在 `addons/<name>/policy.json`（生成器输入）与
`app/src/main/assets/keyboard-addons/bundled/`（随包 zip + index）；设计
见 `docs/design/keyboard-addons.md`。

- 生成器 `scripts/generate-keyboard-addon.py` 必须用与随包 table 配套的
  deployer 现场（`FEELIME_GROUPED_DEPLOYER/FEELIME_GROUPED_SHARED`），
  自带 `table_paired`、映射全集与固定用例校验；
- 产物 schema yaml 与 prism 部署时落 `rime-user/build/`——librime 的
  `select_schema` 只读 deployed config（staging → prebuilt），放 user 根
  会得到「返回成功但按键全不消费」的空壳会话（host/AVD 已定罪）；
- `checkEngineArtifacts` 复核 bundled index/zip：哈希、manifest 与 index
  一致、变体文件声明、table 哈希。改生成器/键行后必须重跑生成器，不要
  手改 assets；
- 安装器 `KeyboardAddonStore` 负责校验/落位/registry/删除与随包 seed；
  菜单/顺序/快捷对仍是 WebView localStorage 镜像，外挂 id 与内置模式名
  同列，备份恢复走同一镜像。

**词库导入/编译类功能的部署依赖**：`EngineDataStore.ensureAsync` 只挂在
IME service 的 onCreate——装新 APK 后直接进设置页（service 未起）时部署
从未跑过，任何依赖 `verifyGroup` 的入口（词库导入等）必须先调
`ensureSync`（BaseDictInstaller 两个导入入口已带，新入口照抄）。

```bash
./scripts/research/fetch-native-engine-inputs.sh ~/tmp/feelime-native-inputs
# NDK r29 解压到任意目录后：
FEELIME_NATIVE_INPUTS=… FEELIME_NATIVE_NDK=… FEELIME_NATIVE_WORK=… \
  bash scripts/research/build-cmake-native-engines.sh   # so + rime-data
# mozc.data 另由 scripts/research/build-mozc-android.sh 构建
```

## 键盘热更包签名身份

正式 Ed25519 私钥离线保存，仓库只有公钥（`ReleaseKeys`）。
`app/src/test/resources/keyboard-update-signed.zip` 由一次性测试身份
`feelime-roundtrip-test` 签名（私钥 PEM 就在测试资源里，只用于打包器↔校验器
的往返测试，不在生产信任集）。重打：

```bash
FEELIME_SIGNING_KEY=app/src/test/resources/keyboard-update-roundtrip-test-ed25519.pem \
  FEELIME_KEY_ID=feelime-roundtrip-test scripts/package-keyboard.sh \
  app/src/test/resources/keyboard-update-signed.zip
```

约定：**先模拟器收敛、再真机终验**；改可见语义先 grep
`scripts/verify/` 里的字形字面量与元素 id，级联更新套件；发布前对将
发布的 APK 本身跑真机冒烟（`scripts/release-smoke.py`）。

模拟器环境注意：API 36（Android 16）google_apis x86_64 镜像在
DevTools 合成 TouchEvent 切到符号层（`<123>`）时会触发 qemu **静默退出**
（host 无 OOM/信号记录，100% 复现；真实 `input tap` 未测出差异前先假定
模拟器缺陷）。这类"套件跑到某一步模拟器就没了"先换真机回归，别在
模拟器上死磕。

## 工程约定

- **InputConnection 查询不上主线程**（#93 实测定罪，2026-11-09）：
  `getSelectedText`/`getExtractedText`/`getTextBefore/AfterCursor` 等
  同步 IC 查询一律走 `cursorQueryExecutor`（光标/退格/分享三处既有
  先例），主线程捕获 connection+代际（`inputConnectionGeneration` +
  `hwInputGeneration` 双校验，onFinishInput/onUnbindInput 只换届后者）、
  回主线程终检后再用。原因：查询由宿主 App 主线程执行——自家设置页
  与 IME 同进程时互等，各等满 framework 2s 超时返回 null（logcat
  `RemoteInputConnection` 警告），真选区被报成空；跨进程慢宿主同样
  卡。已知存量例外：语音启动 `editorPort.selectedText()`（有选区前置
  门，带选区启动会白卡 2s，待修）。
- **设置不进 localStorage，壳提供统一 pref 接口**：一切「设置」（用户
  偏好，需要备份/换机跟随的值）的真相源必须是原生层（键盘侧走
  `feelime_keyboard.xml` + hello 下发 + `setQuickPref`/SettingsBridge
  回写；设置页走 SettingsBridge）。localStorage 只允许两类用途：
  ① 纯 UI 缓存（如系统主题镜像，壳每轮重发、丢了无害）；② 使用痕迹
  （最近符号/表情，明确不进备份）。新增设置项时直接接桥，别再落
  localStorage；旧项按批次迁移（色彩模式已于 3.45.1 迁 `theme_mode`）。
  违反后果真实发生过：tile 循环只写 localStorage，任何一次 hello 按旧
  pref 把主题洗回系统亮色（2026-09-17）。
- **UI 改动先过 preview**：本版若含任何键盘/设置页的外观变化，发布前
  必须已走「键盘外观变更流程（demo-first，强制）」并拿到确认；检查单
  先过这条，再看双 bump/tag/冒烟。外观改动的 hotfix 同样适用（热更
  ZIP 也是发布）。
- **版本双 bump**：发版本必须同时改 `app/build.gradle.kts`（versionCode/
  versionName）和键盘版本（`keyboard.js` 的 `KEYBOARD_VERSION` +
  `app/src/main/assets/keyboard/VERSION`，两处一致）。设备上 built-in
  键盘副本按 VERSION + 字节比对判断刷新；改键盘文件后要 `run-as … rm -rf
  files/keyboard/built-in` + force-stop 重建副本。
- **发版必留源码快照**：发布任何版本前，对应源码必须已 commit 并打 tag
  （`v<versionName>`）；发布产物从该 tag 构建，装机冒烟通过才算发布
  完成（冒烟入口见 docs/testing/verification.md §3；release 包冒烟走
  verification.md §4a 的系统级断言——release 没有测试字段与 DevTools）。
- **GitHub release 产物走 publish-release.sh**（issue #40 事故后固化，
  2026-09-27）：`scripts/publish-release.sh v<ver> [--upload]
  [--notes-file <f>]` 只构建 assembleDirectRelease 并逐产物硬校验——
  applicationId 精确等于 `com.feelime.ime`（debug 构建 1.0.19 起带
  `.dev` 后缀，**绝不复用 direct/debug 产物发版**）、versionName 精确
  等于 tag、签名者 CN=Feelime Release；任何一项失败拒绝输出/上传。
  `--upload` 自动完成全套发布：release 不存在先 create（1.2.2 实录：
  `gh release upload` 只能往已存在的 release 里传）→ 传资产 →
  **发布后自动核验**（资产 state、远端 digest 与本地 sha256 逐一比对、
  下载 thin 包复核包名/版本/签名）——核验不依赖人记得。补传历史 tag：
  git worktree add 钉在该 tag 后跑同脚本。
- **键盘版本双处一致**：keyboard.js 的 `KEYBOARD_VERSION` 常量与
  assets/keyboard/VERSION 必须同 bump（漏常量=设置页版本显示滞后，
  1.2.2 曾漂移 5 个版本）。mock 套件第一条断言强制校验，跑测试即拦截。
- **Play closed testing 发布**（1.0.2 起 established）：`./gradlew
  :app:bundlePlayRelease` → 产物在 `app/build/outputs/bundle/playRelease/`。
  上传前校验三件套：manifest 版本（bundletool dump）、签名证书
  （`keytool -printcert -jarfile`，须与历届上传密钥一致）、jarsigner
  verify。上传走 Play Developer API 脚本（机器私有，
  `~/.config/feelime/scripts/publish-play.py`，SA 密钥 `play-upload.json`，
  发布名 `feelime-play-release-<ver>.aab` 归档到内网 googleplay 目录并
  在其 index.html 加产物行）。closed testing = **alpha** 轨道；
  `--list-tracks` 先看现状，中英 release notes 各 ≤500 字符。
- **设计文档权威**：产品/交互语义以 `docs/design/keyboard.md` 的节为准，
  代码注释写「design §N」引用它；引用必须指向真实存在的节，改语义
  先改文档再改代码。
- **候选池语义**：候选条与展开区共享同一累积池，组合 key 变化才重置；
  「确认第 N 候选」类操作一律按 id 走 `chooseCandidate`，与分页游标
  解耦（design §7）。
- **中文标点通道分两态**（design §9.6）：空闲态发 ASCII 走引擎
  punctuator 转全角（全角直发绕过 punctuator 会被 librime 丢弃）；
  **组合中**Android 构建的 librime 会吞标点键——一律走 `enginePunct`
  两步流（按 id 确认池头候选，回声收组合后 `commitText` 直发全角），
  覆盖 qwerty 标点槽 tap/上滑/长按与 stroke 8 键。其余符号仍走
  `commitText` 直上屏。
- **WebView 限制**：`@JavascriptInterface` 代理对象无法从 JS 侧包装
  （静默 no-op）；观察桥调用要换通道（引擎事件 / 宿主编辑器 / native
  日志）。
- **桥方法三条铁律**（2026-09-24/25 深链七轮连环修的教训，详见
  docs/testing/verification.md §9 诊断流程）：
  ① **注解逐个检查**：`@JavascriptInterface` 只作用于紧随的声明，
  新增桥方法时确认注解在自己头上——漏注解 = JS 端 undefined、调用
  TypeError 静默崩，设备上无任何报错（批四 openSetupPage 实录）。
  ② **桥方法别与外类方法同形**：ImeBridge 的 `openSetup(token)` 与
  外类 `openSetup(page)` 单 String 参数重叠，inner class 里裸调
  `openSetup(page)` 被 Kotlin 静默解析到桥方法、page 被当 token 吃
  掉——跨层同名调用一律 `this@Outer.method(...)` 显式限定。
  ③ **门闸按语义分级**：导航类桥调用（跳自家设置页，用户明确点击、
  无数据面）不过 token/throttle 门闸——guarded 静默拒绝 × 导航可见性
  = 用户感知「按键失灵」；数据读写类照旧全量门闸。
- **深链/注入脚本只用同步表达式**：`WebView.evaluateJavascript`
  **不 await Promise**，回调拿到的是 "{}" 而非 resolve 值；需要 JS 侧
  重试或异步结果时，把重试调度放 Kotlin（postDelayed），注入脚本保持
  一次性同步返回（2026-09-25 pending 永不清实录）。
- **交互链路验收要证明链路归属**：看到「设置页显示目标内容」不等于
  「tile 链路通了」——am start 直发、上轮残留、CDP 僵尸读数都能伪造
  同样的终态。验收多环节交互时打开诊断开关（设置页 → 诊断），按
  verification.md §9 的 route 链对账：桥入口 → startActivity →
  Activity 到达 → 锚命中，四点齐了才算链路通。改时序/状态语义前先
  列全交互场景（冷启/热启/搜索/预览触发），每轮修完跑一遍清单，
  只回归报障场景必然把新 bug 带进下一轮。
- **环境变量注入**：仓库内不落设备序列号/主机名/绝对路径；一次性探针
  放 `scripts/verify/archive/check_*.py`，同样只读环境变量。
- **发布前**：敏感信息扫描（主机名/IP/绝对路径/私有项目引用/私人内容
  不得入库，测试数据放 .gitignore 并在文档说明自备方式）。

## 文档更新纪律

- 改交互/行为语义 → `docs/design/keyboard.md` 对应节（或新增主题节）。
- 改视觉/新增可见元素 → 对照 `docs/design/appearance.md` 的检查单。
- 需求变化（新增/放弃能力）→ `docs/product/requirements.md` 的对应条目
  或已知边界；不再维护按批次的需求存档。
- 改验证方法/门禁 → `docs/testing/verification.md`。

## 键盘外观变更流程（demo-first，强制）

所有涉及键盘**外观**的需求（布局、间距、键面、图标、配色、新增可见
控件，以及**任何用户能看见的变化**——现有控件的位置移动、字号/尺寸
调整、文案排版、显示与隐藏的形态），必须先出 demo、确认后再开发。
判断标准只看「用户眼睛能不能看到」，不区分「新控件」还是「老控件
换个样子」；拿不准算外观。**未经预览确认的外观改动禁止进入发布**
（包括搭其他改动的批次一起发——搭车也是发布）。

1. 外观方案直接实现到**真实键盘源码**
   （`app/src/main/assets/keyboard/`），用
   [`tools/keyboard-preview.html`](tools/keyboard-preview.html) 预览——
   该页 fetch 真实的 index.html/keyboard.css/keyboard.js，注入空操作桥
   （调用日志 + 假引擎），键盘行为与真机同源；不做手写模拟键盘。
2. 预览方式：`python3 -m http.server <port>`（仓库根）后打开
   `/tools/keyboard-preview.html`，或发布到静态目录：
   `./tools/deploy-preview.sh`。交付给人看时必须发布并附访问链接——
   目录取 `FEELIME_PREVIEW_ROOT`（落 `<root>/preview-<键盘版本>/`，版本
   取自 assets/keyboard/VERSION），链接前缀取 `FEELIME_PREVIEW_URL`
   （两个键都在 `~/.config/feelime/env.sh`，本机路径/域名不入库；都没配
   时落到 `~/tmp/feelime-preview`）。demo 截图（深浅 × 横竖）放进同一
   预览目录。发布后要在**部署出来的 URL** 上验证（禁用缓存的全新会话或
   确认服务端对预览路径发 `Cache-Control: no-cache`）——本地看过、线上
   是旧缓存，等于没交付。Chrome F12 设备模拟（手机模式）下可像
   手机一样触摸操作；页面按钮可切竖屏/横屏、模拟输入、开快捷设置、
   控制键层与九宫格。URL 可直达状态便于截图/评审：
   `?act=qs`（快捷设置，`&page=2` 翻页）、`?act=t9`、`?act=t9popup`、
   `?act=t9cancel`（T9 长按弹层/松手取消），可叠加 `&theme=light`、
   `&locale=en`、`&mode=landscape`。
3. 外观确认后才进入功能收尾（测试套件、设备回归、发布）；视觉验收看
   截图（深浅两主题、横竖两方向），DOM 断言不能代替视觉核对。
