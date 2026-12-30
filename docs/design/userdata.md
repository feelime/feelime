# 用户数据备份 / 语音权限 / 签名确认导入

本期三个原生侧需求的设计（2026-09）。对应验收点 #5/#6/#7。

## 1. 设置/常用语/词库整体备份（导入导出）

### 1.1 文件格式

单个 JSON 文件，带版本号，纯文本可直接编辑。值保留 Java 类型
（Boolean/整数/字符串），恢复后 getString/getBoolean/getInt 不串型：

```json
{
  "kind": "feelime-userdata",
  "version": 2,
  "appVersion": "1.0.4",
  "settings": {
    "feelime_ui":        { "key": "value" },
    "feelime_keyboard":  { "keyboard_height_portrait": 640 },
    "feelime_engine":    {},
    "feelime_asr":       { "strip_final_period": true },
    "feelime_custom_keys": { "json": "...", "enabled": true },
    "feelime_favorites": {},
    "keyboard_update":   { "update_url": "...", "update_source_url": "...", "update_auto_check_enabled": true }
  },
  "favorites": [
    { "id": "f12", "time": 1730000000000, "text": "常用语", "code": "cyy", "rank": 1 }
  ],
  "webviewStores": { "feelime_ui_locale": "zh" },
  "userdb": {
    "rime": { "user.yaml": "<base64>" },
    "mozc": { "user_dictionary.db": "<base64>" },
    "feelime": [["pinyin|tianqi|天启", "85899345922048"]]
  }
}
```

- `settings`：SharedPreferences 全量导出（类型保真）。
  `keyboard_update` 只保留三个配置键（update_url / source_url / auto_check），
  丢弃 update_state、content_hash 等过程状态——恢复时这些必须重新走一次
  安装/校验，直接搬会把新设备钉死在一个失效的热更指针上。
  `feelime_asr` 只迁移用户设置，上次实际录音的引擎、时间和加载失败原因
  留在原设备。导入旧备份时会跳过这三个运行状态。
- `favorites`：常用语，TSV（`items` 键）解码成 JSON 数组，方便人肉编辑；
  隐私常用语带有 `privateHint` 字段（空字符串也表示隐私），备份仍含明文正文。
  导入时用 PanelCodec 重新编码写回（上限同 FavoritesStore：200 条）。
- `customKeys`：自定义键位（feelime_custom_keys 的 json+enabled），随 settings 走。
- `webviewStores`：键盘 WebView localStorage 里设置级的键（见 §1.4）。
  最近符号/最近 emoji 属于使用痕迹，不备份。键盘高度走原生
  feelime_keyboard（物理 px），JS 副本是 CSS px，单位不同不进备份。
- `userdb`：`filesDir/rime-user`、`filesDir/mozc-user` 逐文件编码
  （rime 用户词库、mozc 词典）。**version 2 起**：可压缩的文件写成
  `{"gz": "<base64(gzip(bytes))>"}`（mozc 预分配的稀疏 DB 绝大部分是
  零字节、leveldb `.ldb` 也可压，实测 649KB 备份缩到 ~57KB）；压不动
  的小文件保持 v1 的纯 base64 字符串。导入双格式兼容（按条目形态区分，
  version 1/2 都收）。`LOCK`/`LOG`/`LOG.old` 是 leveldb 可再生文件，
  导出跳过；小写 `*.log` 是 write-ahead 日志（含未压实数据），保留。
- `userdb.feelime` 保存自研引擎的选词记录，最多 20,000 条，按从旧到新的顺序排列。旧版的学习记录可直接导入，读取时自动建立拼法索引。超过 2,048 条的备份无法导入仍使用旧上限的版本。
  每条由两个字符串组成。第一个用竖线分隔方案、按键和已确认上屏的汉字，
  第二个用十进制保存 64 位数值，高 32 位是自 1970 年以来的 UTC 天数，
  低 32 位是衰减后的权重，一次选择增加 1024。用字符串避免 JSON 编辑器舍入。
  **按键和汉字是明文**，本地导出及用户确认的 WebDAV 备份都包含这些信息。
  日常学习仍保存在应用私有的 noBackupFilesDir，两个引擎各自学习。
  旧备份没有该字段时保留本机学习记录，显式空数组才会清空。旧版应用会忽略此字段。
- **空即空状态**：favorites/webviewStores/userdb 即使为空也写出——备份表达
  「导出方的完整状态」，空列表的恢复语义就是清空目标（覆盖语义）。

### 1.2 通道与原子性

自研引擎导出进程内的选词快照，包含已确认但仍在等待写入数据库的记录。
恢复前检查每条记录的格式、按键、汉字、日期、权重和重复项。设备时钟落后时，
将未来的学习日期调整为恢复当天。校验通过后，在同一个 SQLite 事务中替换选词记录。
提交成功后更新正在使用的内存索引，并让恢复前排队的写入失效。
这个事务只覆盖自研引擎的学习记录。设置、Rime 和 Mozc 的文件仍各自写入，
后续磁盘写入失败时不能跨存储回滚。

- 导出：设置页「导出数据」→ SAF CreateDocument（默认文件名
  `feelime-backup-<yyyyMMdd-HHmm>.json`）→ bridge 组包后写流。
  已知限制：词库文件在输入法使用中被逐个复制，快照不保证引擎级一致
  （正在学习中的词条可能处于中间态）；空闲时导出最稳。
- 导入：设置页「导入数据」（先弹覆盖确认）→ SAF OpenDocument →
  bridge 有界读取（上限 64MiB，超限即拒绝）→ **阶段一全量校验**
  （kind/version、prefs 段落白名单、键类型契约、favorites 结构、
  webviewStores 白名单、userdb 路径穿越 + base64 解码）→
  **阶段二一次性提交**：写 prefs、favorites、镜像，userdb 写进
  `filesDir/rime-user.import` / `mozc-user.import` 暂存目录，
  `.ready` 标记最后落盘（半写的暂存永远不会被换入）。任何校验失败
  都不碰现有状态。
- 类型契约（防手编文件把 IME 写成持续崩溃）：getInt 的键（键盘高度）
  必须 Int 且在 [0,100000]；getBoolean 的键（custom_keys.enabled、
  asr.strip_final_period、update_auto_check_enabled）必须 Boolean；
  其余键只接受 String/Boolean/Int。白名单外的 prefs 段落忽略（前向兼容）。
- 广播 `ACTION_USERDATA_RESTORED`：**无论是否带词库都发**。设置页与 IME
  同进程，但恢复动作全部走 SharedPreferences + 广播，不做跨实例直调。
- IME 收到广播：有待换入的暂存（以 `.ready` 为准）时，走
  TextInputCoordinator.recreateEngineSession：主线程 accept → dispatch
  Close（异步，等旧引擎真正停写）→ **换目录** → 回主线程开新会话。
  不能在会话活着的时候换目录，也不能二次 rimeInitialize（死锁，
  见 keyboard.md §8）。
- **mozc 的边界**：mozc 的 JNI 全局引擎不随会话重建（上游 onPostLoad
  见全局即返回），恢复的 mozc 词库文件在其输入法进程下次启动时生效；
  rime（主引擎）走会话重建即时生效。engineRestartNeeded 只看 rime。

### 1.3 webviewStores 镜像与 rev 协议

镜像存 `feelime_webview_stores` prefs（key `stores`），
格式 `{"rev": N, "values": {...白名单键...}}`：

- 键盘页在握手完成和这些键变化时 `Native.pushStores(values, token)`，
  原生合并白名单、rev+1、返回新 rev，键盘页存入
  `localStorage['feelime_stores_rev']`。
- 键盘页握手时 `Native.getStores(token)`：远端 rev 大于本地已见
  （只可能因为设置页导入让 rev 跳号）→ 先把恢复值落地
  （`Feelime.onStoresRestored`：写 localStorage、applyTheme、刷新
  scrubSpeed/quickPair 等构造期缓存、语言变化重走渲染）再继续握手。
  恢复是**权威覆盖**：备份里没有的白名单键要从本机 localStorage 删除
  （quick_pair 等运行时缓存回默认；语言键缺席即回默认 zh），否则页面
  随后的「先拉后推」会把陈旧值推回镜像，导出方的空状态/缺省键就被
  恢复方旧值翻了案。语言切换分支也不得在 hello 里提前 push——hello
  尾部统一「先拉后推」，提前推会让陈旧值写回镜像并抬高 rev，把刚导入
  的恢复值顶掉。拉取只接受真正的键值对象（数组/字符串等异常载荷不算
  「空备份」，不触发删除；native 正常产出 JSONObject）。
  「先拉后推」保证导入与修改两个方向都收敛，页面不在时也不丢恢复值。
- 白名单：`feelime_ui_locale`、`feelime_scrub_speed`、
  `feelime_quick_pair`、`feelime_menu_modes`、`feelime_mode_order`
  （`feelime_theme` 已迁原生 theme_mode，localStorage 旧值只是迁移来源、
  不在备份白名单）。
- 旧原生（无 pushStores/getStores）上运行新键盘 JS：全部 `typeof`
  探测后调用，绝不抛错。

### 1.4 WebDAV 云端备份（issue #43，2026-10-09）

- 传输层 `WebDavBackup`：HTTP 直写（PUT/GET/PROPFIND/OPTIONS）零新依赖，
  Basic 认证（Digest-only 服务器 v1 不支持）；组包/换装完全复用本地
  导入导出管线（§1.1/§1.2 同一份 UserdataBackup）。
- **备份不覆盖历史**（用户裁定）：文件名 `feelime-backup-<yyyyMMdd-
  HHmmss>.json` 秒级时间戳，每次备份 PUT 新文件。
- **恢复先列后选**（用户裁定）：PROPFIND Depth 1 列远端（前缀过滤、
  文件名倒序=最新在前）→ 用户点选 → 覆盖确认（与本地导入同语义）→
  GET 有界读取（64MiB 同上限）→ 换装。
- 凭据存设备私有 prefs（`webdav_backup`：url/user/password），**不进
  备份包**——备份 JSON 用户可手工编辑/转发，密码不能随之旅行
  （PREFS_FILES 白名单不含它）；`webdavRestore` 的文件名走前缀+无斜杠
  白名单，URL 拼接不收路径穿越。
- GET 响应有界读取双重防线：Content-Length 头预检 + 实读计数，防
  超大响应撑爆内存。

## 2. 语音首用直弹系统权限

现状：FeelimeService.startVoice 无权限时只 toast 指引用户去设置页
（startVoice 的 MIC_PERMISSION_REQUIRED 分支）。Service 不能直接
requestPermissions，设置页的授权入口又埋得深。

方案：新增透明 `VoicePermissionActivity`（exported=false，
excludeFromRecents + finishOnTaskLaunch；**不能 noHistory**——官方
明确要求请求权限的 Activity 不得设置，否则授权回调不可靠）。
startVoice 无权限分支改为拉起它；Activity 调 requestPermissions(RECORD_AUDIO)：
- 授权 → 广播 `ACTION_VOICE_PERMISSION_GRANTED`，IME 接收后若仍停在
  ERROR/MIC_PERMISSION_REQUIRED 就重试 startVoice；
- 拒绝 → pushState 提示（保留去设置页的手动路径）。

## 2.1 语音浮层两种形态（撤销/说完了/上滑撤销）

原 ✕ 按钮长得像"关闭"，单击即整段丢弃听写，长篇听写误触挫败感强
（两击确认方案被否决：确认步骤本身挫败感更强）。按入口分两种形态：

- **mic 浮层**（点工具栏麦克风，「点击任意位置结束」不变）：
  - 「↺ 撤销」小按钮回**右上角**（描边幽灵、↺+文字、24px 高），
    单击弃稿 + toast「已撤销本次听写」；aria-label 撤销本次听写。
  - 「✓ 说完了」accent 实心大按钮**居中**（44px 高、卡片宽 78%），
    结束并上屏——浮层的主要出口。
- **长按空格浮层**（「松手上屏」）：无任何按钮，卡片收紧（只框住
  状态+识别内容+松手上屏）——
  - **上滑撤销手势**：按住期间上滑，浮层随进度（110px 满程）变小
    （scale 1→0.78）变透明（opacity 1→0.45）；
  - 「上滑撤销」提示是**卡片下方的常驻 toast 胶囊**（半透明底、
    不自动消失），上滑时字体和背景同步放大（translateX(-50%) 
    scale 0.85→1.30），过阈值进入 arm 态（底色转墨绿、字转 accent）；
  - 过阈值松手=撤销（toast），未过阈值或原地松手=上屏；
  - 提示只在 hold 形态显示（`#voiceOverlay.hold`）。
- 实现载体：`voiceSession`（'space-hold' / 其他）驱动 overlay 的
  hold 类；preview 页用 setVoiceSession/previewVoiceSlide 钩子模拟。
## 3. 键盘 zip 签名不符可确认导入

现状：KeyboardPackageVerifier 对 SIGNATURE_BAD 一律拒绝
（KeyboardStore.install → recordFailure，静默失败）。自签/改过的
键盘包没有任何导入通道。

方案（刻意开洞，但要留痕、绑请求）：
- `verify(zip, acceptBadSignature=false)`：只放行 SIGNATURE_BAD 这一类
  （长度不对/验签失败）；签名缺失(SIGNATURE_MISSING)与陌生密钥
  (KEY_UNKNOWN)仍然拒绝；放行时 signed=false、签名字节原样保留。
- `KeyboardStore.install(..., confirmBadSignature=false)`：透传；
  落盘时签名照存 + 额外写 `.signature-confirmed` 标记
  （区别于调试用的 `.unsigned`）。alreadyCurrent 分支同样补标记。
- `resolve()`/`loadVersion()` 三分支：签名有效 → 正常；签名存在但
  验不过 + 有确认标记 → signed=false、signatureConfirmed=true；
  无签名文件 → 仅 `.unsigned` 标记 + allowUnsignedVersions（调试）。
  ——必须做在 resolve 里，否则强制装上的键盘重启后就被回滚掉，
  "确认导入"形同虚设。
- 状态面板 `signed=false` + `signature_confirmed=true`，设置页
  「⚠ 当前键盘：签名不符（已手动确认导入）」。
- 入口三处，确认都**绑定包摘要 id**（sha256 前 16 位）：
  - 设置页本地导入与 URL 下载安装共用 `installWithConsent`：
    SIGNATURE_BAD 时 bridge 暂存 zip 字节 + id（pending/confirm 状态机），
    pushUpdateError 带 confirmable+confirmId；设置页确认 →
    `confirmKeyboardInstall(id)`、取消 → `dismissKeyboardInstall(id)`。
    pending 的 bytes/id/sha256= 钉扎三者**一体发布、一体取走**
    （bridge binder 线程与安装 worker 并发，拆散字段会绑错包或丢钉扎）；
    接受新导入请求与任何失败都作废旧 pending，旧 id 的确认/取消只拒绝
    自身、不清掉更新的请求。URL 带 `#sha256=` 钉扎时钉扎随包暂存、
    确认重装时重放（验签先于钉扎检查，否则确认通道会绕过钉扎）。
  - inbox 推送（scripts/push-keyboard.sh）：installFromInbox 遇
    SIGNATURE_BAD 弹 AlertDialog，确认后重装。

## 统计与键帽字号（#70/#71，2026-10-24）

- `input_stats` 恢复走 `onStatsRestore` 回调委托 `InputStats.restoreFromBackup`：
  统计锁内「flush 恢复前 pending → 覆盖写备份值 → 失效进程内缓存」。此前只写
  prefs 不动缓存，恢复窗口内任意一次 persist（上屏/满 64 击键/服务销毁 flush）
  都会用陈旧缓存把备份值冲掉（AVD 复现实录：恢复成功 3 秒内一次上屏即归零）。
  覆盖语义不变；缺段/空段/类型不符不触发回调。
- `feelime_keyboard.keycap_font`（#70 键帽字号，50–150 连续百分比）进
  `INT_KEYS` 类型契约——未登记的 int 键会把数值写成字符串，读侧 getInt 崩。
- 用户键盘字体（TTF/OTF 单槽位，存 `filesDir/fonts/keyboard/`）**不进备份**：
  备份只带偏好不带走字体文件，换机后键盘页按 hello 的空 digest 回落系统字体栈，
  设置页提示重新导入。存储即真相源（meta.json），没有可备份的字体偏好键。

## 从 Rime 迁移到 Feelime 的选词记录

平时切换引擎不会互相复制学习记录。需要迁移时，先在输入法空闲时用设置页的「导出数据」保存一份最新的本机备份。将自己的可信备份复制到离线电脑，保留原件。电脑需有 Python 3 和 `rime_dict_manager`（Debian、Ubuntu 可安装 `librime-bin`）。在项目根目录运行以下命令，输入和输出使用不同路径。

```sh
python3 scripts/migrate-rime-selections.py backup.json selections.json
```

默认将 `luna_pinyin` 的词条转为全拼，将 `feelime_dp` 的词条转为备份选定的双拼方案，未设置时使用自然码。也可在命令末尾加 `--schemes pinyin t9 flypy` 指定全拼、九宫格和小鹤双拼。其他双拼选项是 `ziranma`、`sogou`、`ziguang`。每种方案单独占用记录数。Rime 不保存当时的精确按键，工具只按标准音节生成每种方案的一种拼法，不能还原简拼、拼写纠错、九键点选过程或外挂键盘的原始按键。

把生成的文件复制到手机，在支持迁移的 Feelime 版本中使用「导入数据」选择该文件。现有确认框沿用普通备份的覆盖提示。迁移文件有独立的 `feelime-selection-import` 类型，仅通过本地文件入口合并学习记录。不会替换设置、常用语、Rime 或其他词库，不会自动切换引擎。旧版应用会拒绝这种类型。**原备份和迁移文件都含明文隐私数据**，验证完成后清理不需要的副本。不要把迁移文件当作完整备份。

转换时只读取临时目录中的用户词库副本，按上屏次数保留正计数的汉字词，每词最多 12 个汉字和 48 键，九宫格跳过单字。单个记录最多按 32 次计算，从转换当天起按 30 天半衰期衰减。原备份已含的选词不重复生成，总容量为 20,000 条。设备导入时再次保留本机已有记录和顺序，按剩余容量优先加入权重高的记录，重复导入不会累加。若导出后本机已经没有空位或导入时持续选词，导入可能失败。请先删除不需要的学习记录，再空闲时重新导出。
