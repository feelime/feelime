# 可加载键位策略（分组键位 / 14 键等）

状态：首版 demo（2026-11-22）。核心只实现机制，键行、分组、代表键与派生
schema 都是 `keyboard-addons/<id>/` 下的数据；换布局不改输入法核心。

## 1. 边界

- 核心负责：策略加载与校验、键面渲染、代表码发键、按「模式 × 双拼方案」
  解析 schema、把产物落到 librime 能读的位置、与引擎会话同步切换。
- 外挂负责：`layout.json`（键行/分组/适用模式）、每个方案的
  `schema.yaml` + `prism.bin`、`manifest.json`（哈希与基底 table 哈希）。
- 输入法不新增 `InputMode`；14 键仍是 pinyin / double-pinyin 模式。

## 2. 数据契约

```
keyboard-addons/<id>/
  layout.json
  manifest.json
  schemas/<schema_id>.schema.yaml
  schemas/<schema_id>.prism.bin
```

`layout.json`：

```json
{
  "formatVersion": 1,
  "id": "kb14",
  "version": "1.0.2",
  "modes": ["pinyin", "double-pinyin"],
  "rows": [
    { "keys": ["qw", "er", "ty", "ui", "op"] },
    { "keys": ["as", "df", "gh", "jk", "l"], "indent": true },
    { "keys": ["zx", "cv", "bn", "m"], "shift": true, "backspace": true }
  ],
  "schemas": {
    "pinyin": "luna_pinyin_kb14",
    "ziranma": "ziranma_double_pinyin_kb14",
    "flypy": "double_pinyin_flypy_kb14",
    "sogou": "double_pinyin_sogou_kb14",
    "ziguang": "double_pinyin_ziguang_kb14"
  }
}
```

- 一个分组 = 一个物理键；组首字母是代表码，整块触区只发代表码。
- `modes` 是输入模式名（`wireName`），`schemas` 的键是双拼方案 id
  （`pinyin` 槽位给全拼）。
- `manifest.json` 的 `tableSha256` 必须是随包 `luna_pinyin.table.bin` 的
  哈希：prism 里的音节编号与该 table 耦合，源漂移会静默错词。

## 3. 引擎侧投影

生成器在基底 schema 的 `speller/algebra` 末尾追加**一条 xlit**，把组内
每个字母映射到代表码：

```
xlit/abcdefghijklmnopqrstuvwxyz/abcdedggujjlmbooqeatucqztz/
```

`DictCompiler::BuildPrism` 对音节表的每个拼写执行完整 algebra；不同拼写
落到同一键串时 `Script::Merge` 保留各自原音节。运行时 syllabifier 反查
得到一对多音节集合，即编译期多对一、打字期一对多。自然码 `[q,w]→q`、
`[d,f]→d` 后，键入 `qd` 同时命中 `qiang`（原码 `qd`）与 `wen`（原码
`wf`）。

T9 的 protect 级联 / 2^k 展开在这里不需要：那套机制服务「同段组合里
数字通配与精确字母混用」，而分组键只发代表码，没有混合入口。若以后手势
要在同一段组合里精确指定组内字母，组键与精确字母必须发不同的引擎码，
属于后续设计。

约束：

- 代表码必须是可作首键的字母（不要把 `;` 选成代表，旧 `initials` 会在
  串首拒绝整组）；`;` 是搜狗/紫光的 `ing` 码元，参与分组，但由独立的
  `ing` 键发出，不并入 `[l,;]`。
- 空格与 `'` 是 rime delimiter，键盘保留独立分词键，不参与分组。
- 基底 algebra 原样保留，简拼/纠错自动覆盖。

## 4. 生成与校验

```
FEELIME_GROUPED_DEPLOYER=<pinned rime_deployer> \
FEELIME_GROUPED_SHARED=<build-cmake-native-engines.sh 的 rime-data/shared> \
scripts/generate-grouped-schema.py --policy addons/kb14/policy.json
```

生成器做四道检查：

1. `table_paired`：deployer 同场产出的 `luna_pinyin.table.bin` 与随包
   逐字节一致；
2. **映射全集**：用基底 prism 的每个拼写按分组逐字符投影，与新产品逐项
   比较（kb14 实测：全拼 531 键串、自然码 206 键串，零缺零多）；
3. 固定用例：`qd→qiang/wen`、`bu→bi/bu/ni/nu`、`qq→qiu/qia`、
   `jubdt→junding`、全拼 `qeb→wen` / `quabg→qiang`；
4. 构建期 `checkEngineArtifacts` 复核 manifest 哈希、table 哈希、清单外
   产物。

host 候选探针（candidate-paging-probe）实测：全拼/四双拼 `bu` 首选
「你|比|不|部|补」，自然码 `qd` 首选「问|强|文|抢|枪」。

## 5. 运行时落位（关键）

librime 的 `select_schema` 走 `DeployedConfigResourceProvider`：
**staging（`rime-user/build`）→ prebuilt（`engine-data/rime`）**。
`user` 根目录不在解析链里。

因此 `KeyboardAddonStore.ensureInstalled` 把 schema yaml 与 prism 都写进
`rime-user/build/`。host 探针定罪：schema yaml 只放 user 根时，
`select_schema` 仍返回成功，但会话是空壳——按键全部不消费、直接字面上屏
（AVD 同样复现）。

## 6. 激活与切换

- 设置页「字母键盘布局」仍写 `kb_layout`（`14`/`26`），14 = 启用外挂；
- `EngineFactory` 按 `(mode, dpScheme)` 取外挂 schema；外挂不可用时走
  原内置路径；
- **键面只认会话实际 schema**：`TextInputCoordinator.sessionSchemaId` 记录
  本次会话真正建起来的 rime schema，hello 只在它属于当前外挂、且模式/槽位
  对得上时才下发 `kbAddon`。安装失败、降级到 Direct、物理键盘让位时键面
  自动回落 26 键，不会出现「合并键发代表码、引擎还认 26 键」。会话切换是
  异步的，换代事件里检测到外挂归属变化会补推一次 hello；
- 偏好变化广播里，若目标 schema 与会话 schema 不同（布局、双拼方案、
  基底换装、备份恢复都算），重建引擎会话；
- 旧原生不带 `kbAddon` 字段 → 键面回落 26 键；旧策略若把 direct 写进
  `modes`，JS 侧也固定 direct 用 26 键面（组键没有引擎投影，会吞字母）。

## 6.1 安装事务

- `ensureInstalled` 逐文件校验 manifest 的 SHA，先写 `.tmp`、复核长度/SHA
  后再 rename；manifest 的 slot→id 映射必须与 layout 完全一致，空表/缺槽
  直接拒绝（否则会建出指向不存在文件的空壳会话）；
- 物化目录用「元数据字节哈希」命名的 seed 标记，缺 layout/manifest/prism
  任一项或零字节都整套重种；重种前清掉旧 seed（APK 回退 A→B→A 时旧标记
  不能给另一版内容背书）。已加载的外挂在进程内缓存（每次按键都要判定
  归属）；外部替换 `filesDir/keyboard-addons` 从下一次进程启动生效；
- 生成器先在输出目录旁的暂存目录组装五套 schema，全部编译 + table 配对 +
  投影校验通过后才整体切换；任一槽失败旧目录原样保留。`--no-compile`
  只写 `addons/<id>/preview`，与 `--out` 互斥；
- 整目录替换前按本策略的精确产物清单核对目标：多余文件、`schemas` 之外的
  目录、符号链接一律拒绝（不做猜测性清理），需要人工处理后再发布。同一
  目标的并发生成用 `flock` 串行化：锁施加在输出父目录的目录 fd 上，不产生
  锁文件、也不依赖 `TMPDIR`，避免备份与切换互相穿插。

## 7. 首版限制

- **自定义基底暂不启用**：`rime-user/build/luna_pinyin.table.bin` 存在时
  外挂自动回落 26 键（预编译 prism 与设备 table 不保证配套）。
- **解析变体列关闭**：`DP_INITIAL_FINALS` 按 26 键字母推导，代表码不是
  原键位；展开候选层仍可用，只是不列解析变体。
- **手势键面**：长按/上滑/下滑仍挂在代表码上；组内第二字母没有独立触区。
- **英文直出维持 26 键**：direct 没有派生 schema，合并键无法还原第二个
  字母（`f/h/i/k/...` 会打不出来），策略不声明 direct。
- **物理键盘与配置回调赛跑**：硬键盘接管靠 `Configuration` 变化触发会话
  切回 26。切换窗口内（配置回调到达前）的字符按字面提交，不进入分组
  schema，随后会话重建；这些键不参与联想，紧随的控制键最多等一次
  120ms 的硬键屏障超时。
- **普通数字框不强制 26**：只有密码类输入框走 Direct（既有编辑器策略），
  普通数字框仍用用户保存的拼音会话，14 键键面照常。
- **切换瞬间的在途输入**：预热队列里旧键面的代表码可能在切换后按新
  schema 回放（`qd` 被当成普通 q、d），软键桥又只带页面 token，旧键面
  的软键若恰在新会话启动后的极短窗口内到达也会按新 schema 解释。这是
  既有会话切换（26↔14、双拼方案、基底换装共用同一条重建路径）的限制；
  本版不引入新的队列改写，未做键面代号协议。
- **自定义短语**：custom_phrase 按实际按键串匹配，现有词条存的是 26 键
  码（如 `wf`）；14 键下输入的是代表码（`qd`），这类词条暂不命中。
  首版不派生布局专用的短语表。
- **按需安装**：首版把 demo 策略随 APK 放在 `keyboard-addons/kb14/`，
  运行时物化到 `filesDir/keyboard-addons/kb14/` 后按同一契约加载；
  第三方导入/回滚仍是后续工作，但换策略数据不需要改核心代码。

## 8. 已验

- host：五份 schema 的映射全集与固定用例全过；候选探针符合预期。
- AVD（thin debug）：14 键键面（QW/ER/…）；全拼与自然码/小鹤/搜狗/紫光
  五套会话都按 `*_kb14` schema 创建；`bu` 与 `qd` 候选与 host 一致；
  `kb_layout` 切回 26 后键面与 schema 同步回落；`tume` 池头出现 `03:15`
  式时间候选；删除 `rime-user/build` 里一个已部署 prism 后，切换布局
  重建会话时补回（`ensureInstalled`）；物理键盘插拔双向切换（插=26、
  拔=14）；英文 direct 固定 26 键。
