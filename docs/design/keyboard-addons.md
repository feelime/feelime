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
  "version": "1.0.1",
  "modes": ["pinyin", "double-pinyin", "direct"],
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
- 偏好变化广播里，若当前是拼音/双拼会话，重建引擎会话，保证键面与
  schema 同步；
- hello 带 `kbAddon`（id/modes/rows），键盘按策略渲染；旧原生不带该字段
  → 键面回落 26 键。外挂不可用（自定义基底等）时 native 推 null，键面同样
  回落，不会出现「合并键发代表码、引擎还认 26 键」的假候选。

## 7. 首版限制

- **自定义基底暂不启用**：`rime-user/build/luna_pinyin.table.bin` 存在时
  外挂自动回落 26 键（预编译 prism 与设备 table 不保证配套）。
- **解析变体列关闭**：`DP_INITIAL_FINALS` 按 26 键字母推导，代表码不是
  原键位；展开候选层仍可用，只是不列解析变体。
- **手势键面**：长按/上滑/下滑仍挂在代表码上；组内第二字母没有独立触区。
- **按需安装**：首版把 demo 策略随 APK 放在 `keyboard-addons/kb14/`，
  运行时物化到 `filesDir/keyboard-addons/kb14/` 后按同一契约加载；
  第三方导入/回滚仍是后续工作，但换策略数据不需要改核心代码。

## 8. 已验

- host：五份 schema 的映射全集与固定用例全过；候选探针符合预期。
- AVD（thin debug）：14 键键面（QW/ER/…）；全拼与自然码/小鹤/搜狗/紫光
  五套会话都按 `*_kb14` schema 创建；`bu` 与 `qd` 候选与 host 一致；
  `kb_layout` 切回 26 后键面与 schema 同步回落。
