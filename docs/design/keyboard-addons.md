# 可加载键盘（独立键盘包）

状态：2026-11-22 重构。键盘是**一等身份**，不是模式里的开关：内置键盘
（直接复用模式名）与外部键盘包（`addon:<pkgId>`）并列，菜单、快捷对、
排序、备份恢复、快捷切换对它们一视同仁。

## 1. 身份与边界

- 内置键盘 id = 现有模式 `wireName`：`direct`、`pinyin`、
  `double-pinyin`、`t9`、`stroke`、`flypy`、`japanese`、`french`、
  `russian`、`handwriting`。存量菜单/快捷对值天然兼容。
- 外挂键盘 id = `addon:<packageId>`，一个 zip 只装一块键盘。
- 不新增 `InputMode`：模式由键盘描述符推导，一个包只声明一个
  `inputMode`。14 键全拼与 14 键双拼是两个独立包，分别演示单模式与
  多双拼方案。
- `KeyboardCatalog` 负责把「id → 键盘描述符」解析成不可变结果（模式、
  可用性、方案、schema、键行）；引擎、键面、hello 共用同一份真相。
- 当前选择存原生 pref `current_keyboard_id`（`feelime_keyboard`）；
  `selected_input_mode` 继续写解析后的模式，作为兼容与降级依据。

## 2. 包格式（zip）

```
manifest.json
layout.json
schemas/<scheme>/<schemaId>.schema.yaml
schemas/<scheme>/<schemaId>.prism.bin
manifest.sig        # 可选，Ed25519(base64)
```

`manifest.json` 关键字段：

```json
{
  "formatVersion": 1,
  "id": "org.feelime.group14.pinyin",
  "name": {"zh": "14 键全拼", "en": "14-key Pinyin"},
  "short": {"zh": "14拼", "en": "14P"},
  "versionCode": 1,
  "versionName": "1.0.0",
  "inputMode": "pinyin",
  "variants": [
    {"scheme": "pinyin", "schemaId": "kb_241f6109d1_v1_pinyin",
     "schema": "schemas/pinyin/....schema.yaml",
     "prism": "schemas/pinyin/....prism.bin",
     "baseTableSha256": "<随包 luna_pinyin.table.bin 的 sha>"}
  ],
  "files": [{"path": "layout.json", "bytes": 703, "sha256": "..."}],
  "requires": {"layoutApi": 1, "engineDataAbi": 1}
}
```

- `variants` 的 scheme 集合就是支持范围：全拼包只有 `pinyin`，双拼包
  可以是 `ziranma/flypy/sogou/ziguang` 的任意子集。
- schema id 必须按「包 id 短哈希 + versionCode + scheme」命名，避免
  两个包写同名文件。
- `layout.json` 带键行与 `variants`（scheme → schemaId），安装器核对
  manifest/layout/schema 三方一致；键行是分组，一个分组 = 一个物理键，
  组首字母是代表码，整块触区只发代表码。
- `baseTableSha256` 必须等于随包 table；存在自定义基底
  （`rime-user/build/luna_pinyin.table.bin`）时该外挂标记不可用。

## 3. 安装、启用、删除

存储：`filesDir/keyboard-addons/packages/<safeId>/<versionCode>/` 不可变
版本目录；`registry.json` 原子写入，记录方案、文件归属、来源、签名状态。
schemas 部署到 `rime-user/build/`（librime 只读 deployed config）。

安装事务：下载/复制到私有临时文件 → 校验（路径穿越、重复项、符号链接、
zip ≤32MB / 解压 ≤64MB / 单文件 ≤32MB / ≤128 项、逐文件长度+SHA、
schema_id/prism 引用、table 哈希、可选签名）→ staging 解压复核 → rename
版本目录 → 部署 schema/prism → 提交 registry。失败清理 staging，旧版本
不动。

- URL 安装：设置页输入 `https://` 直链，后台下载（仅 https，重定向后仍
  必须 https），进度/错误事件回推。
- 本地安装：`SetupActivity` 的 SAF launcher 把文档复制成临时文件后走
  同一安装器。
- 签名可选；有 `manifest.sig` 就验，失败发警告事件，用户确认后可继续
  （提醒不阻断），registry 记录签名状态。
- 安装即启用（写入菜单/顺序镜像），**不切换**当前键盘。
- 删除当前外挂：先回落到同模式内置键盘；删除回收该包声明的文件、从
  菜单/顺序/快捷对中移除、写 tombstone（`deleted_addon_ids`）。
- 随包 demo：`assets/keyboard-addons/bundled/index.json` + 两个 zip，
  IME service 启动时对未安装且未 tombstone 的包走同一安装器（同样
  「安装即启用、不切换」）。用户删除后不再自动装回。

## 4. 引擎与键面同步

- `EngineFactory.create(context, mode, keyboardId)`：`addon:` 前缀按
  registry 解析当前双拼方案对应的 schema；解析失败不静默回退内置
  schema，由上层保留上一可用键盘并提示。
- `TextInputCoordinator` 的工厂签名是 `(InputMode, String) -> TextEngine`；
  内部降级/密码框等回落一律带对应内置键盘 id。
- hello 下发 `keyboardId`、`keyboards`（目录）与 `keyboard`（仅当会话
  真的建在该外挂 schema 上时带 rows）；键面只认 `keyboard`，其余回落
  26 键。
- 物理键盘接管、自定义基底不兼容：外挂标记不可用（原因可见），用户
  选择保留，恢复后重新建会话。

## 5. 生成器与门禁

- `scripts/generate-keyboard-addon.py --policy addons/*/policy.json`：
  按 variants 编译 schema/prism。投影不再用会覆盖原拼写的 xlit，而是
  为每个音节追加 derive 别名：保留原拼写（全拼/当前双拼方案的键码），
  再加「组代表码」，以及点选专用的 `vv<音节>` 别名。点选别名从「只
  映射到该音节」的拼写派生（v3 之外唯一可行的精确形）；a/e/o 没有
  独立拼写（缩写规则已把它们并入 a-/e-/o- 族），这三个音节的别名仍是
  族级扇出。退格时先把 `vv` 段还原成点选前的物理码。
  生成器按依赖顺序排 derive，逐条模拟并与独立投影做集合相等校验，
  防止级联别名把物理码候选集悄悄放大。写确定性 zip，并在
  `bundled/index.json` 里维护条目。
- 双拼音节目录由 `scripts/generate-keyboard-data.py` 生成的
  `DP_SYLLABLE_CODES`（音节 → 当前方案键码）反查，不能拿全拼字母直接
  投影——两套编码域不同。
- 编译需要与随包 table 配套的 deployer 现场：
  `FEELIME_GROUPED_DEPLOYER` / `FEELIME_GROUPED_SHARED`。table 不配对
  直接拒绝（prism 音节编号漂移会静默错词）。
- `checkEngineArtifacts` 复核 bundled index/zip：哈希、manifest 与 index
  一致、变体文件声明、表哈希。
- 改键盘资产必须双 bump `keyboard/VERSION` 与 `KEYBOARD_VERSION`，并
  重跑 `scripts/generate-legacy-web.sh`；mock 里的布局/目录直接读随包
  zip，禁止手写 fixture。

## 6. 直出键盘包（formatVersion 2）

v1 的键是「一组字母」，适合带候选的拼音类键盘；v2 的键是**封闭的动作
声明**，适合短语、符号、编辑动作组成的直出键区。一个包仍然只装一块
键盘，身份、安装/删除/菜单/快捷对全部沿用 v1。

```
manifest.json    formatVersion 2, inputMode "direct", 只声明 layout.json
layout.json      {"formatVersion":2,"rows":[{"id","keys":[Key...]}]}
```

- `Key`：`id`（`^[a-z][a-z0-9_]{0,31}$`，全局唯一）、`label`（1-12 码点）、
  可选 `altText`（0-8，继承手势且未设 up 时也作为上滑文字）、`width`（1-4，按权重分
  行宽）、`tap`（必填）、`up`/`down`/`hold`，以及 `style`、`face`、`icon`、`inheritGestures`、`horizontalGesture`。
- `Action`：`{"type":"text","text":"..."}`（1-128 码点，可含 emoji）、
  `{"type":"edit","name":"backspace"|"enter"|"shift"|...}`（完整枚举见随包 skills）、
  `{"type":"system","name":"symbols"|"numpad"|"imeSwitch"}`、`{"type":"none"}`。
  `shift` 只在直出键面有意义（组件本地结算，让下一次点按字母大写）；`system` 是宿主能力键（符号面板、数字键盘、中英快捷切换）。
- `hold` 还可以是 `{"type":"choices","items":[{id,label,text}...]}`（1-8
  项，长按弹层滑选）。长按直接动作与长按候选互斥。
- 默认继承标准手势：字母下滑大写、字母/空格横滑按字符移动光标，空格长按沿用宿主设置（默认语音）；退格横滑连续删除和反向恢复、上滑删除光标前内容、下滑恢复、长按重复。`inheritGestures:false` 关闭继承；显式 up/down/hold（含 none）与 horizontalGesture（cursor/delete/none）可逐项覆盖。拖动效果在手指移动时生效，松手不追加点按；取消时结束原生删除缓冲。
- `style` 可设字体、主字/角标字号、字重、文字/背景/按下颜色，颜色支持 light/dark；`face:imeSwitch` 显示当前输入法主字和目标角标，`icon` 从内置矢量图标选择。禁止任意 CSS/HTML。引擎字母组由顶层 keyOptions 按代表码设置，保留原编码；混排动作键沿用同一声明。
- `sequence` 声明有限的文字、组合键、编辑、面板、设置或链接步骤，接入已有定制键队列；校验完整结构后执行，不接收脚本。详细格式随 APK 的 direct-keyboard/references/{gestures,appearance,commands}.md 分开维护。
- 封闭对象：未知字段直接拒绝；标签/文字拒绝控制字符、孤立代理项和
  双向覆写控制符；换行只能通过 enter 动作，不塞进文字。
- 限额：rows 1-4、每行 1-12 键、总键数 48、layout 64 KiB、包 128 KiB。
  **四行布局自带底行**：123/空格/中英/回车由布局定义，可放在任意行也
  可删掉，宿主不再补底行；1-3 行布局沿用旧语义，宿主照旧补底行。
  这些判定集中在 `engine/DirectKeyboardLayout.kt`，安装器与 Agent 草稿
  共用同一份实现。
- v2 不产生 schema/prism，不依赖词库表配对；删除只回收包目录。
  `KeyboardCatalog` 把 v2 解析成 `InputMode.DIRECT` + rows，引擎使用内置
  Direct（承载提交、退格、回车）。密码框仍回落内置英文直出。

## 7. AI 键盘设计 Agent（多键盘 + 双 tab）

设置页「键盘选择 → AI 定制键盘」分「对话」「模型服务」两个 tab，
tab 贴在页头标题右侧（不单占一行）。对话页先选一块自定义键盘，再开始
聊天；每块键盘有自己的草稿、会话、试打反馈与撤销记录。

- 三种键盘：直出（`inputMode=direct`）、全拼（`pinyin`/`t9`）、双拼
  （`double-pinyin`）。直出用 v2 封闭动作布局；全拼/双拼/T9 用 v1
  分组字母布局，候选由 librime 按模式与当前双拼方案产生。全拼/双拼
  每键 1-3 个字母，整块只发组代表字母；T9 每键是同数字的 2-4 个字母
  （八组固定），点按发数字，由 T9 schema 的 xlit 还原音节。
- 全拼/双拼布局的行里可以混排直出键（对象，schema 与 v2 的 `Key` 相同）：
  emoji、短语、退格/回车、system 键都可以放在任意行，点按直接上屏，
  不参与字母覆盖与 prism 投影。文本动作恰好为一个空格时走标准空格：
  组合中确认可见首候选，空闲时插入空格。分组行先为混排及行首尾功能键预留宽度；参考行放不下全部键时按本行重新分配，不把分词/退格挤成零宽。混排键复用直出键面的手势
  组件，长按候选、上下滑与取消均同源。四行布局同样自带底行；T9 的九宫格
  只接受固定八组字母，不混排直出键。
- 草稿与模板：草稿按 ID 存 `noBackupFilesDir/keyboard-agent/drafts/<id>/`
  （`draft.json` + `session.json` + 可选 `pending-turn.json`）。创建分两
  步：先选键盘类型（直出/全拼/双拼），再选该类型的基础键位——直出
  提供空白/26，全拼提供 26/14/T9，双拼提供 26/14。也可以直接复制现有
  草稿（连 inputMode 与引擎来源一起复制）。26 键点按小写、上滑标准角标、下滑大写；
  全拼/双拼允许任意分组（每组 1-3 字母）；T9 的八组映射固定。
- 引擎键盘的安装：26 键单字母布局和 T9 通过 `builtin=true` 引用随包
  引擎；有分组的全拼/双拼导出为 v3 包，设备端按分组投影生成配套 prism
  （见下节）。分组可修改，每个字母必须恰好出现一次；`engineBase` 与
  `engineGroups` 仅保留来源信息。自定义基底暂不支持 v3，明确标为不可用。
  旧版单草稿首次打开时迁移到独立目录，旧文件保留一版供恢复。
模板目前没有模型额度预设；未配置时使用 262144 token 上下文、128000 token
单次输出上限。新建和重选模板使用默认额度，已保存的手动配置保留。

- Provider：OpenAI 兼容 `/chat/completions`，HTTP/HTTPS 根路径（拒绝 URL 内
  凭据/query/fragment），普通 `messages`、`stream:false`、`max_tokens`
  受单次输出上限约束；请求携带 `tools`（见下）并允许模型多轮调用。
  API key 用 Android Keystore 的不可导出 AES 密钥
  做 AES-GCM 加密，密文放 `noBackupFilesDir`；表单只回显 `hasKey` 与
  `credentialState`（可用/缺失/需重绑），请求头/正文/原始错误/模型回复
  都不进日志。Provider 配置与草稿不进用户数据备份。key 与
  `scheme+host+port` 绑定：改地址后必须重新输入，`"keep"` 不能把旧 key
  静默发给新服务；每次请求取一次 endpoint/key 快照，轮次中途改配置不
  影响在途请求。模型服务 tab 支持预置服务商（OpenAI/DeepSeek/智谱/
  Kimi/火山/百炼/硅基流动等）预填地址与候选模型、手填模型、连通性测试
  （只读表单，不带键面/历史，不写配置）。可保存多个 Provider：预设的
  名称默认取 identifier（如 `deepseek`），自定义必须手填；每个 Provider
  独立保存配置与 key（`provider-<id>.key`，同 origin 绑定）。已保存的
  key 在输入框里以首尾各 4 位掩码预填，原样保存等于 keep。对话输入区的
  「模型」按钮按 `[provider/model]` 聚合所有 Provider 的模型，选中即切换
  当前 Provider 与模型，下一轮生效。
- 工具：`get_layout`、`replace_layout`、`apply_ops`（每轮最多 32 条）。
  直出支持 `replaceRows` / `replaceKey` / `setBinding` / `setKeyOptions`；全拼/双拼支持
  `replaceRows` / `setAlts` / `setKeyOptions`。工具只改候选草稿，一律跑安装器同款布局
  校验；工具参数错误作为 tool 结果回给模型自行修正。写入失败后若直接结束，
  先提示模型修正；仍未修复则保留原草稿。一轮最多 10 个工具往返 / 24 次调用。
  次数用完时，若已有通过检查的改动且写入错误已解决，最后一轮只总结改动。
  全部修改在轮末折叠为一次 `rev+1` 和一级撤销，
  用户一次要求只占一个撤销点。
- 协议回退：不支持 tools 的 Provider 仍接受旧 JSON
  `{"protocol":1,"baseRev":N,"reply":"...","ops":[...]}`；格式/语义错误
  自动修复一次，认证/网络/超时/过期响应不重发。同一时刻只允许一个
  在途请求；取消或草稿 rev 已变化时，回包在落盘前重新核对，过期候选
  直接丢弃，不覆盖用户新编辑。
- 上下文与会话：system 说明写死在原生；当前草稿、用户要求和最近 32 条
  试打记录合并进当前 user 消息。对话与较早轮次的压缩摘要持久化在每块
  草稿自己的 `drafts/<id>/session.json`，重开设置页/重启进程后仍能接着
  调整。超过 `contextSize` 预算时，最旧消息并入摘要（摘要上限 3000
  字符）并只保留最近若干轮；渲染请求时再按预算截断。摘要为用户主动
  的「整理上下文」保留入口。键帽、摘要与试打结果都在数据区，明确声明
  不执行其中的指令。
- 界面对齐 Harness 的呈现：用户/助手气泡、每轮耗时（原生从受理到提交
  用单调时钟计时）、工具活动（读取/替换/修改，默认折叠为次数）、服务端
  `usage` 逐响应累加（缺报时如实显示「未报告」），累计用量按键盘会话
  持久化。切换键盘/取消/提交用请求号与草稿 ID 双重归属，迟到回执不能
  覆盖当前键盘。
- 预览：APK 内 `assets/addon-face/direct-layout-v2.{js,css}` 是正式 IME
  与设置页共用的唯一键面组件（手势识别、长按弹层、宽度、角标都在这里）。
  组件只接收已校验 rows 和有限 sink，不解释 HTML、不加载包内资源。
  试打框是只读展示区（键盘输入只走对话输入框，避免两个输入区混淆），
  按键结算记录 `{keyId,gesture,choiceId,status,effect}`；下一次发送时
  随请求携带。
- 失败重发：发送失败（网络/超时/服务端/过期）时用户消息保留在会话里，
  气泡下方用小字显示原因与一个刷新图标的重试按钮；重发带 `retryOf`
  （失败请求号），原生先摘掉失败时补写的队尾同一条用户消息，避免重试
  后同一句话在会话里出现两次。取消不算失败，不显示重试。
- 版本历史：旧草稿归档到 `drafts/<id>/history/rev-<n>.json`（最多 40
  份），同时保存该版的完整会话、摘要和统计。回退生成新 rev，恢复该版
  布局、名称及会话，当前分支仍在历史中；首次被撤掉的提问放回输入框。
  草稿与会话写盘之间有 `pending-restore.json` 恢复日志：重开时按草稿 rev
  补完已提交的恢复；草稿未提交则保持旧状态。旧格式历史没有会话快照时
  明确提示无法完整恢复，不猜测、截断或混用当前摘要。
- 导出/安装：同一时刻只保留一个待完成的 SAF 导出（落盘一份字节 +
  元数据，进程重建后仍能收尾）；导出冻结当前 `(draft, rev)`，规范化布局 → 固定条目顺序和
  零时间戳生成 ZIP → 先跑安装器只验证入口 → SAF `CreateDocument` 写入
  同一份字节。安装走现有 `installAddonFile`，安装即启用、不切换。
  导出的包在另一台设备上不需要 Provider/API key。
- 风险边界：模型不能写任意桥方法、URL、脚本或动作链；显示与输出统一
  按文本插入 DOM；v1 的 `cklang` 定制入口保持独立，不互相覆盖。

## 7. 声明式引擎键盘（formatVersion 3）

v1 把分组编译成 schema/prism 随包发行，用户只能改键位顺序，分组一变
就得重编；v3 把「分组」变成纯数据，**引擎产物在设备端现场生成**。

```
manifest.json    formatVersion 3, inputMode pinyin|double-pinyin
                 variants: [{"scheme":"pinyin","base":"luna_pinyin"} ...]
                 files: 只有 layout.json
layout.json      {"formatVersion":3,"id","inputMode","rows","alts"}
```

- **用户首次选用该键盘时**（不是安装时）`DeclarativeKeyboard` 读取当前
  部署的随包 table 与 base prism，把 base 的每条拼写按分组投影到代表
  码（`a→q` 这样的 26 字母映射），再为每个音节加一条 `X<音节>` 精确
  点选别名，调用原生 `buildKeyboardPrism` 写出 `<schemaId>.prism.bin`；
  双拼只生成当前方案，换方案时再生成对应的一份。schema yaml 只改
  `schema_id`、`translator/prism`，并把 `X` 加进 `speller/alphabet`
  （有显式 `initials` 的方案一并加）。
- `X` 在大写区，不属于任何物理代表码（a-z/`;`），任意分组都不会与
  投影码撞车；有自编译变体的 v1 包仍用 `vv` 前缀。hello 的
  `keyboard.pickPrefix` 按「该键盘是否真有别名」下发：v1 builtin
  26 键重排引用随包原 schema，没有 vv 别名，明确不下发，键盘关闭
  点选通道、按普通 26 键解析（否则 `vv` 会打进普通全拼，零候选）。
- 自研引擎从文本拼写表直接生成分组映射。组合串没有分段空格时，键盘按
  撇号保留显式边界，对每段尚未点选的物理码分别切分。例如 14 键全拼
  `bugaoma` 点选 ni 后得到 `Xni'gaoma`，后两段仍能依次点选 hao 和 ma。
  自动切分不改写按键串。引擎已经给出的分段空格和点选标记保持原义。
- 自研引擎在点选后续打时插入撇号，避免 ni 加 u 变成 niu。删完续打
  的字母时一并移除自动撇号，手动输入的撇号仍保留。整串回放不插入撇号。
  v1 按当前方案决定是否使用 vv，同时保留原方案的拼写和分组后的拼写。
- **点选别名只存在于引擎内部**：引擎回显的 preedit（如 `Xni Xhao`）
  原串供键盘解析分段，Kotlin 另算一份去掉 `X`/`vv` 的
  `displayComposing` 下发给宿主编辑器镜像和键盘显示；回车提交原始
  组合串时也先剥标记（提交候选文本时不动）。用户在任何输入框里都
  看不到 X。
- **自造词/英文词按布局各落一份**：生成 schema 的 `custom_phrase`
  指向 `custom_phrase_<schemaId>`，`CustomPhraseStore` 在派发全局
  `custom_phrase.txt` 的同时，把每条码按当前布局投影写到该文件
  （14 键上 `hao` 的物理流是 `gao`，原码不投影永远查不到）；全局表
  不受污染，26 键用户看不到分组码。
- 生成物与当前 table/base prism 绑定：`<schemaId>.gen` 记录
  table/prism 的长度与修改时间、base schema 内容摘要、生成规则版本、
  映射和前缀，任一变化就重算；产物存在且非空才算命中。自定义基底与
  随包 prism 不配套，v3 包在该状态下标记不可用。
- 全拼跟随模糊音设置选择 base（有激活变体就用 `luna_pinyin_fuzzy`），
  双拼不套模糊音；T9 仍是内置固定映射，不走 v3。
- schema id 仍按「包 id 短哈希 + versionCode + scheme」命名；删除包时
  只回收本包生成物。
- 随包 14 键全拼/双拼 demo 也使用 v3（包里只有布局，约 1KB）；
  `package.formatVersion: 3` 的 policy 由生成器直接出 v3 zip，不再需要
  deployer 现场。

字母投影只处理字符串分组。四行键盘里的直出键是对象，不得先转成
`[object Object]` 再参与投影，否则其中的字母会覆盖原映射，导致音节
选择、常用语和动态词等前端查表与真实引擎不一致。


### Agent 随包知识

知识放在 `app/src/main/assets/agent-skills/`，每个 skill 用标准
`SKILL.md`（YAML 的 name/description + 正文）和 `references/` 组织：
`keyboard-design` 管设计、标准角标与能力边界；`direct-keyboard` 管直出及
混排动作；`engine-keyboard` 管全拼/双拼/T9。入口保持简短，详细格式按需读。

模型每轮先获得目录描述，再通过 `list_skills` / `read_skill(name, path)`
只读清单内的文件。`get_template(kind)` 直接调用真实模板代码。请求明确携带
inputMode、sourceKind、名称及当前双拼方案；实际修改仍由原三个布局工具处理。
不支持 tools 的服务端改用同一 skill 包中对应模式的正文、布局格式及标准角标。

`scripts/generate-agent-skills.py` 从真实 keyboard.js 导出中英文标准角标和
有效的 ABCD 直出示例，并从 SKILL.md 生成发现目录。日常本地检查中的
`--check` 拒绝过期生成物，安装脚本同时核对 APK 内知识文件，避免知识与键面漂移。
读取知识不会推进草稿版本，界面显示“查阅键盘资料”，工具调用次数包含只读调用。
