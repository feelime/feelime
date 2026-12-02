# formatVersion 1 的引擎布局

这是草稿内部格式；v3 键盘包是导出封装版本。不要把当前引擎草稿的 formatVersion 改成 3。

```json
{"formatVersion":1,"rows":[{"keys":["q","w","e","r","t","y","u","i","o","p"]},{"keys":["a","s","d","f","g","h","j","k","l"],"indent":true},{"keys":["z","x","c","v","b","n","m"],"shift":true,"backspace":true},{"keys":[{"id":"space","label":"空格","width":3,"tap":{"type":"text","text":" "}},{"id":"enter","label":"回车","tap":{"type":"edit","name":"enter"}}]}],"alts":{"q":"1","a":"-"}}
```

- 顶层含 formatVersion、rows、可选 alts 和 keyOptions；行只含 keys、可选 indent/shift/backspace（布尔值），不加行 id。
- 全拼/双拼：1–4 行，每行 1–12 个键。字母键是 1–3 个 a-z 字母的字符串，整个布局恰好覆盖 26 字母一次。
- 三行以内由宿主追加默认底行；四行自己包含底行。width 仅适用于对象形式的动作键；字符串分组的宽度由宿主统一处理。
- alts 是完整角标表，键必须是所在分组的首字母，值 1–8 字符。全拼/双拼默认上滑会输入该字面；不改变组编码。自定义动作或关闭手势用 keyOptions，altText 覆盖显示与默认上滑文字。T9 的默认四向手势由宿主解释。
- 字母组之外可混排 direct-keyboard 中的动作键对象（键 id 全局唯一），不参与字母覆盖；动作键能设 tap/up/down/hold/width。
- shift/backspace 行标记在相应行首尾增加宿主功能键；全拼/双拼的 shift 标记是分词键（部分双拼方案为 ing），不是大写切换。
- 若要修改宿主生成的退格样式或关闭默认手势，关闭该行 backspace 标记，改放一个显式 edit backspace 动作键，就能配置其 style 和 inheritGestures；预览里的 host_backspace_* 是派生标识，不是布局中的 keyId。
- 对象形式的 edit shift 在引擎中不支持。不要凭空新增候选操作或引擎编程动作。

# T9

草稿按 3/3/2 存放八组 abc/def/ghi/jkl/mno/pqrs/tuv/wxyz。宿主按顺序把八组填入固定九宫格的第 2–9 格，第 1 格用于符号。换位置时改变分组顺序；行分隔和 indent/shift/backspace 不影响九宫格键面。每组发首字母对应的数字，候选引擎按 T9 规则解释。分组不能拆分、合并、改写，也不能混排动作键。用 get_template("t9") 读取真实布局。

# apply_ops

```json
{"op":"replaceRows","value":[{"keys":["q","w","e","r","t","y","u","i","o","p"]},{"keys":["a","s","d","f","g","h","j","k","l"]},{"keys":["z","x","c","v","b","n","m"]}]}
{"op":"setAlts","value":{"q":"1","a":"-"}}
```

replaceRows 整份替换行；setAlts 整份替换角标，空对象清空。setKeyOptions 的 value 为整份 keyOptions 表（按组首字母索引）；例如 {"op":"setKeyOptions","value":{"q":{"style":{"fontSize":16},"down":{"type":"edit","name":"paste"}}}}。可配置 style/label/altText/up/down/hold/inheritGestures/horizontalGesture，不可改 tap/id/width/face/icon。

引擎布局没有 replaceKey/setBinding op；修改混排动作键时读取当前布局、只调整目标键，再 replaceRows 或 replace_layout。

例如 18 组 `qw er ty ui o p / as df gh j k l / zx c v b n m`，keyOptions 和 alts 只能使用 `q e t u o p a d g j k l z c v b n m` 这 18 个组首字母，不能沿用 26 键模板的 w/r/y 等索引。混排动作键的 id 也不能放进 keyOptions。改分组时要同时重建或清空旧索引表。

分组主字默认大写；要求小写时要显式写 label，例如 `"q":{"label":"qw","style":{"fontSize":18,"fontFamily":"monospace"}}`。只改字体不会改变大小写。先在本地按 rows 推导合法索引，一次提交完整配置；工具返回的布局已通过结构校验，不必为了重复确认而原样重写。
