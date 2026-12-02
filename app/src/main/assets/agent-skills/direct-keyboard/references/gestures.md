# 默认手势和覆盖

`inheritGestures` 缺省为 true。它只控制默认交互，不改变图标、文字或样式。

| 按键 | 默认行为 |
| --- | --- |
| 单个英文字母的 text 键 | 点按原字符；下滑大写；左右滑动连续移动光标；长按提供已配置上滑文字及大小写候选 |
| 空格 text " " | 点按标准空格；左右滑动移动光标；长按沿用标准空格设置（默认语音） |
| edit backspace | 点按退格；长按连删；左滑跟手删除，回滑恢复本次已删内容；上滑删除光标前内容；下滑恢复该次上滑删除 |
| system imeSwitch | 点按快捷切换；长按完整键盘菜单；主文本为当前键盘，角标为切换目标 |
| edit shift | 点按下一字母大写；长按锁定大写；再次点按取消 |

未设 up 且启用默认手势时，上滑输入非空 altText。若要只显示角标，可显式设 up 为 none。shift/capsLock 针对字母的大小写，不再把上滑数字当成大写字母。

显式 tap/up/down/hold 优先于默认行为。`{"type":"none"}` 禁用单个手势；删除 override 会恢复其默认行为。例如退格保留跟手删，但禁用上滑：`"up":{"type":"none"}`。

`inheritGestures:false` 关闭全部默认手势，只执行显式绑定；点按动作不受影响。退格可设为纯点按退格，不触发滑动/长按。

`horizontalGesture` 可显式选择 cursor/delete/none，优先于默认值。cursor 是左右跟手移动；delete 是左滑删除、回滑恢复（初始右滑不删除）；none 禁用横滑。可以把它配置到其他动作键。

```json
{"op":"setKeyOptions","keyId":"k_backspace","value":{"inheritGestures":false,"horizontalGesture":"none"}}
{"op":"setBinding","keyId":"k_a","gesture":"down","value":{"type":"edit","name":"paste"}}
```

组合中光标移动沿用宿主的预编辑滑动开关与模式范围；关闭时不启动，也不转投宿主输入框。跟手在 touchmove 时执行，不等松手。方向反转按当前位置计算净移动/删除，松手不再追加一次点按。取消、收键、切布局会结束在途会话；回滑恢复仅限当前按住的删除会话，松手后缓冲失效。

组合中的退格左滑清除当前组合，不把拼音删除误投到宿主；标准退格垂直删除与恢复不在组合/密码框中执行。上滑不是“全选删除”：光标后的文本必须保留。下滑优先恢复这次光标前删除，没有可恢复快照时沿用宿主撤销行为。
