# formatVersion 2

完整直出布局：

```json
{"formatVersion":2,"rows":[{"id":"r1","keys":[{"id":"thanks","label":"谢谢","altText":"谢啦","width":2,"tap":{"type":"text","text":"谢谢"},"up":{"type":"text","text":"谢啦"},"down":{"type":"edit","name":"backspace"},"hold":{"type":"choices","items":[{"id":"formal","label":"正式","text":"非常感谢"}]}}]}]}
```

- 顶层只有 formatVersion、rows；行只有 id、keys。rows 1–4；每行 1–12 键，全键盘最多 48 键。
- 行和键 id 均符合 `^[a-z][a-z0-9_]{0,31}$`。行 id 互不重复，键 id 在整个布局唯一。
- 键允许 id、label、altText、width、tap、up、down、hold，以及 style、icon、face、inheritGestures、horizontalGesture。label 1–12 字符；altText 0–8；width 1–4 的整数，缺省为 1。
- tap 必填，up/down/hold 可选。altText 是角标；启用默认手势且未指定 up 时，上滑输入其文字。文字动作最长 128 字符，可以是中文、英文、标点或 emoji。
- 1–3 行布局由宿主补默认底行；四行包含自己的底行。若重排字母要保留原底行，读取当前布局或 get_template 后再修改。

# 动作

```json
{"type":"text","text":"任意文本"}
{"type":"edit","name":"backspace"}
{"type":"edit","name":"enter"}
{"type":"edit","name":"shift"}
{"type":"system","name":"symbols"}
{"type":"system","name":"numpad"}
{"type":"system","name":"imeSwitch"}
{"type":"none"}
{"type":"choices","items":[{"id":"yes","label":"同意","text":"好的"}]}
```

choices 只用于 hold，1–8 项，候选 id 互不重复；每项只有 id、label、text。动作全集和 sequence 见 [编辑与定制键事件](commands.md)。没有自定义 JS、任意 Android keycode 或脚本。样式见 [外观](appearance.md)，继承和覆盖见 [手势](gestures.md)。

常用底行：123 点按 symbols、长按 numpad；句点 text "."；空格 text " "（常设 width=3）；中/英 system imeSwitch；回车 edit enter。退格 edit backspace 可以放在任意行。

# apply_ops

```json
{"op":"replaceRows","value":[{"id":"r1","keys":[{"id":"a","label":"a","tap":{"type":"text","text":"a"}}]}]}
{"op":"replaceKey","keyId":"a","key":{"id":"a","label":"a","altText":"1","tap":{"type":"text","text":"a"},"up":{"type":"text","text":"1"}}}
{"op":"setBinding","keyId":"a","gesture":"hold","value":{"type":"text","text":"A"}}
{"op":"setBinding","keyId":"a","gesture":"down","value":null}
```

setKeyOptions 的 value 为 label/altText/width/style/icon/face/inheritGestures/horizontalGesture 的局部更新；不改绑定。

replaceKey 要给完整新键，省略的旧绑定会被删除。setBinding 的 gesture 为 tap/up/down/hold；null 删除该绑定，tap 不能删除。整个结果仍按完整布局校验。
