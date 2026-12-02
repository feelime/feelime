# 每键样式和图标

键对象允许 style、icon、face，正式键盘与预览使用同一组件。没有指定的样式继承用户当前主题和全局键盘字体。

```json
{"op":"setKeyOptions","keyId":"b_ime","value":{"face":"imeSwitch","style":{"fontFamily":"sans-serif","fontSize":14,"altFontSize":8,"fontWeight":500,"color":{"light":"#17202a","dark":"#f2f5fa"},"backgroundColor":{"light":"#dce8ff","dark":"#263958"}}}}
```

- fontFamily：inherit、sans-serif、serif、monospace、user。user 跟随应用已导入并加载的字体；不下载字体，也不接受任意字体 URL。
- fontSize：8–64；altFontSize：6–32。是基础 CSS 像素，仍应用全局键帽字号倍率。
- fontWeight：100–900 整数。
- color、backgroundColor、altColor、pressedBackgroundColor：`#RGB`/`#RGBA`/`#RRGGBB`/`#RRGGBBAA`，或含 light/dark 的颜色对象。省略某主题则继承该主题原颜色。
- icon：backspace、enter、shift、globe、keyboard、symbols、none。使用应用内矢量图标，不传 SVG/HTML。backspace/enter/shift 默认使用图标；icon:none 恢复 label 文字。
- face:imeSwitch 为动态切换键面：当前键盘简称为主文本、目标简称在右下角；face:text 为普通静态 label/altText。默认 system imeSwitch 自动使用动态键面。

把切换键字体调小，应修改 style.fontSize；不要用“改成一个字/emoji”替代。动态主文本和目标角标会随键盘/快捷对变化，不把“中/英”写死成当前状态。

setKeyOptions 只修改 value 中提供的键选项，不影响 tap/up/down/hold。value 中属性为 null 表示删除该选项并恢复继承；style 本身整份替换，保留原颜色时先读取当前 style 并合并后提交。replaceKey 则是整颗键替换，会删除未提供的绑定。

字母组按键也可在引擎布局 keyOptions 中按组首字母配置 style、label、altText、up/down/hold 和继承选项，编码分组本身仍由 rows 定义。例：`{"keyOptions":{"q":{"style":{"fontSize":18,"color":"#2468cc"}}}}`。

普通功能键沿用当前主题的功能键背景，空格沿用普通键背景。功能键和空格的主字默认 14 号并垂直居中。显式字体、字号和颜色优先，无需为了居中另调字号。
