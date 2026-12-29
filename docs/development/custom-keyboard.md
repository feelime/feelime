# 自制键盘包

把自己写的 HTML 键盘装进 Feelime。正式版就能装：用自己的密钥签名，导入时
确认即可，不需要 debug 构建。设计语义见
[keyboard.md §8](../design/keyboard.md) 和
[userdata.md §3](../design/userdata.md)。

## 包里有什么

zip 根目录（不要套文件夹）恰好是这些文件，多一个、少一个都会被拒绝：

| 文件 | 说明 |
| --- | --- |
| `feelime-keyboard.json` | 清单，由打包脚本生成。**不叫 `manifest.json`** |
| `feelime-keyboard.sig` | 清单的 Ed25519 签名，由打包脚本生成；仅未签名包没有 |
| `index.html` | 键盘页面 |
| `keyboard.css` | 样式。CSP 禁止内联 `<style>` 和 `style="…"`，样式要放这里 |
| `keyboard.js` | 脚本，须含 `REQUIRED_CAPABILITIES = [...]` 字面量供打包脚本读取 |
| `keyboard.legacy.js` | 旧 WebView 的转译副本；用不到也要有这个文件，内容可以为空 |
| `VERSION` | 版本号，如 `100.0.0` |

图片、字体等其他文件不能进包，图片可以用 `data:` URI。页面不能联网。

`VERSION` 的主版本号.次版本号.修订号**不能低于 APK 内置键盘的版本**
（见 `app/src/main/assets/keyboard/VERSION`），否则会被当成旧热更残留，
回到内置键盘。自用包取一个很大的版本号最省事。

## 最小示例

新建目录 `my-keyboard/`，放入下面四个文件，再建一个空的
`keyboard.legacy.js`。

`VERSION`：

```text
100.0.0
```

`index.html`：

```html
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="stylesheet" href="keyboard.css?v=__KB_VERSION__">
</head>
<body>
  <button data-text="ñ">ñ</button>
  <button data-action="space">espacio</button>
  <button data-action="backspace">⌫</button>
  <button data-action="enter">⏎</button>
  <button data-action="voice">🎤</button>
  <script src="keyboard.js?v=__KB_VERSION__"></script>
</body>
</html>
```

`keyboard.css`：

```css
body { margin: 0; background: #11121a; }
button { min-width: 56px; height: 56px; font-size: 20px; }
```

`keyboard.js`：

```js
const KEYBOARD_VERSION = '100.0.0'; // 与 VERSION 一致
const REQUIRED_CAPABILITIES = ['commit-text-v1', 'text-input-v1', 'voice-session-v1'];
const Native = window.FeelimeNative;
let token = '';
let listening = false;

window.Feelime = {
    // 原生每次推 hello 都要重新握手；握手前的桥调用一律被拒绝。
    onBridgeHello(hello) {
        token = hello.pageGenerationToken;
        Native.keyboardReady(KEYBOARD_VERSION, 1, JSON.stringify(REQUIRED_CAPABILITIES), token);
    },
    // 这两个回调必须存在，原生会直接调用。
    onEditorInfo(info) {},
    onNativeState(payload) {
        // state：idle / loading / listening / stopping / error
        listening = payload.state === 'loading' || payload.state === 'listening';
    },
};

document.addEventListener('touchstart', event => {
    const button = event.target.closest('button');
    if (!button) return;
    event.preventDefault();
    const { text, action } = button.dataset;
    if (text) Native.commitText(text, token);
    else if (action === 'voice') listening ? Native.stopVoice(token) : Native.startVoice(token);
    else Native[action](token);
}, { passive: false });
```

所有桥方法的最后一个参数都是 `token`。方法表见
[keyboard.md §5.1](../design/keyboard.md)，可声明的能力见
`BridgeContract.CAPABILITIES`。

## 打包与导入

需要 bash、python3 和 OpenSSL 3 以上（macOS 自带的 LibreSSL 不支持
Ed25519，需另装），不需要 Android 构建环境：

```bash
# 只需一次：生成自己的签名密钥，妥善保存，不要提交或分享
openssl genpkey -algorithm ed25519 -out my-keyboard.key

FEELIME_SIGNING_KEY=my-keyboard.key \
  scripts/package-keyboard.sh --dir my-keyboard my-keyboard.zip
```

不要设置 `FEELIME_KEY_ID`：清单里的 `keyId` 必须保持默认值，换成别的会报
`KEY_UNKNOWN`，无法确认导入。

把 zip 传到手机，在 Feelime 设置里打开「键盘热更新」，点「从本地 ZIP
导入」。因为不是官方密钥签的，会提示「键盘包签名不符」，点「仍要导入」，
重启后仍然生效。「恢复内置」可以随时换回自带键盘。

键盘能读到你输入的内容，只导入自己写的或信得过的包。

### 未签名包（仅 debug 构建）

直装 debug 构建（`app-direct-debug.apk`，应用名 Feelime Dev）可以装未签名
包，打包时用 `--unsigned` 代替签名密钥。正式版会报 `SIGNATURE_MISSING`，
且不能确认导入。Releases 页不提供 debug 构建，需要[自行编译](building.md)。

## 清单字段

脚本会生成清单，一般不用手写。自己生成时要满足：

- `formatVersion`：固定为 `1`。
- `keyboardVersion`：与 `VERSION` 内容一致。
- `minNativeApi`：当前为 `1`。
- `requiredCapabilities`：非空、按字典序排列、不重复。
- `keyId`：固定用 `feelime-release-2026-08`（`ReleaseKeys.KEY_ID`）；未签名包
  也必须有这个字段。
- `payload`：恰好列出上表除清单和签名外的五个文件，每个值为
  `{"bytes":长度,"sha256":"小写十六进制"}`。
- 可选 `maxTestedNativeApi`；不能有其他字段。
- 必须是 canonical JSON：UTF-8 无 BOM，键按字典序，没有空格、缩进和
  结尾换行。

结构如下（为便于阅读加了换行，实际文件不能有）：

```json
{
  "formatVersion": 1,
  "keyId": "feelime-release-2026-08",
  "keyboardVersion": "100.0.0",
  "minNativeApi": 1,
  "payload": {
    "VERSION": {"bytes": 8, "sha256": "…"},
    "index.html": {"bytes": 1234, "sha256": "…"},
    "keyboard.css": {"bytes": 1234, "sha256": "…"},
    "keyboard.js": {"bytes": 1234, "sha256": "…"},
    "keyboard.legacy.js": {"bytes": 0, "sha256": "…"}
  },
  "requiredCapabilities": ["commit-text-v1", "text-input-v1", "voice-session-v1"]
}
```
