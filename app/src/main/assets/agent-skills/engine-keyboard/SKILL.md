---
name: engine-keyboard
description: 设计 Feelime 全拼、双拼、T9 的字母排列、分组、角标和混排动作键；涉及候选引擎与布局边界时使用。
---

# 引擎键盘

请求的 inputMode 决定语义，doublePinyinScheme 告诉你当前双拼方案。读 [引擎布局格式](references/layout.md)，需要起点时用 get_template(pinyin26/pinyin14/dp26/dp14/t9)。全拼和双拼同样可以排列为 ABCD，不能因排列名字而切换键盘类型。

全拼/双拼的字母组可任意定义，每组 1–3 个字母，26 个字母必须各出现一次。组首字母是实际发出的代表码；设备会按分组生成配套编码数据。按位置搬键、重新分组和修改双拼方案是三件不同的事；布局不能修改双拼方案本身。

标准角标查 keyboard-design 的 builtin-qwerty.json，分组模板的角标由真实 get_template 返回。两者是不同来源，不要混用。全拼/双拼的 alts 提供默认角标及上滑字面，不改变组编码；keyOptions.altText 覆盖角标，未指定 up 且启用默认手势时也会成为上滑文字。T9 默认手势继续由宿主解释。分组键的字体、颜色、上下滑、长按和横滑通过 keyOptions 按组首字母配置，见引擎布局格式与 direct-keyboard 的手势、样式资料。混排动作键使用相同声明。

T9 是固定八组 abc/def/ghi/jkl/mno/pqrs/tuv/wxyz，不支持任意拆组或动作键混排。T9 默认上滑/长按由宿主处理，可用 keyOptions 覆盖或关闭。不要把任意三个字母的分组自动当作九宫格。
