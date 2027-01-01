"use strict";
var __defProp = Object.defineProperty;
var __name = (target, value) => __defProp(target, "name", { value, configurable: true });
window.__feelimeES = 1;
if (typeof Element !== "undefined" && !Element.prototype.replaceChildren) {
  Element.prototype.replaceChildren = function(...nodes) {
    this.textContent = "";
    for (const n of nodes) this.append(n);
  };
}
if (!Object.fromEntries) {
  Object.fromEntries = function(entries) {
    const out = {};
    for (const [k, v] of entries) out[k] = v;
    return out;
  };
}
if (!Array.prototype.flat) {
  Array.prototype.flat = function(depth) {
    const d = depth === void 0 ? 1 : Math.floor(depth);
    const out = [];
    const walk = /* @__PURE__ */ __name((arr, level) => {
      for (const v of arr) {
        if (level > 0 && Array.isArray(v)) walk(v, level - 1);
        else out.push(v);
      }
    }, "walk");
    walk(this, d);
    return out;
  };
}
let keySoundVolumeTimer = 0;
const BRIDGE = window.Native || { ready() {
} };
let token = "";
let lastState = null;
let uiChoice = "auto";
let uiLocale = browserLocale();
let pendingModelConsent = null;
let lastModelError = null;
const $ = /* @__PURE__ */ __name((id) => document.getElementById(id), "$");
const rangeOut = /* @__PURE__ */ __name((id, text) => {
  const out = $(id + "Out");
  if (out) out.textContent = text;
}, "rangeOut");
const KEYBOARD_MODES = [
  ["direct", "\u82F1\u6587\u76F4\u51FA"],
  ["pinyin", "\u5168\u62FC"],
  ["double-pinyin", "\u53CC\u62FC"],
  ["t9", "\u4E5D\u5BAB\u683C"],
  ["stroke", "\u7B14\u753B"],
  ["flypy", "\u97F3\u5F62"],
  ["handwriting", "\u624B\u5199"],
  ["french", "\u6CD5\u8BED"],
  ["russian", "\u4FC4\u8BED"],
  ["japanese", "\u65E5\u8BED"]
];
const DEFAULT_MENU_MODES = ["direct", "pinyin", "double-pinyin", "t9", "stroke"];
const CK_MODES = [
  ["text", "ck.f.mode.text"],
  ["single", "ck.f.mode.single"],
  ["combo", "ck.f.mode.combo"],
  ["open", "ck.f.mode.open"],
  ["setting", "ck.f.mode.setting"],
  ["panel", "ck.f.mode.panel"],
  ["advanced", "ck.f.mode.advanced"],
  ["op", "ck.f.mode.op"]
];
const CK_EDIT_OPS = [
  ["undo", "ck.op.undo"],
  ["redo", "ck.op.redo"],
  ["cut", "ck.op.cut"],
  ["copy", "ck.op.copy"],
  ["paste", "ck.op.paste"],
  ["selectAll", "ck.op.selectAll"],
  ["clear", "ck.op.clear"],
  ["cursorLeft", "ck.op.cursorLeft"],
  ["cursorRight", "ck.op.cursorRight"],
  ["lineStart", "ck.op.lineStart"],
  ["lineEnd", "ck.op.lineEnd"],
  // #93 分享选中文字：系统分享面板（与键盘 [edit:share]/工具栏同源）。
  ["share", "ck.op.share"]
];
const LANG_KB = {
  /* leftKey：第三行左键形态（复刻 keyboard.js isChineseMode 分支）——
   * 中文键盘（pinyin/dp）是「分词」，非中文键盘（法俄英）是 Shift
   * 图标；双拼 sogou/ziguang 方案的 ing 特例不在预览层复刻（方案是
   * 运行时设置，预览画主形态即可）。 */
  pinyin: {
    title: "ck.lang.pinyin",
    rows: ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    leftKey: "sep",
    alts: {
      q: "1",
      w: "2",
      e: "3",
      r: "4",
      t: "5",
      y: "6",
      u: "7",
      i: "8",
      o: "9",
      p: "0",
      a: "-",
      s: "/",
      d: ":",
      f: ";",
      g: "(",
      h: ")",
      j: "~",
      k: '"',
      l: "'",
      z: "@",
      x: "_",
      c: "#",
      v: "&",
      b: "?",
      n: "!",
      m: "\u2026",
      ".": ","
    }
  },
  dp: { title: "ck.lang.dp", rows: ["qwertyuiop", "asdfghjkl", "zxcvbnm"], leftKey: "sep", share: "pinyin" },
  flypy: {
    title: "ck.lang.flypy",
    rows: ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    leftKey: "shift",
    alts: {
      q: "1",
      w: "2",
      e: "3",
      r: "4",
      t: "5",
      y: "6",
      u: "7",
      i: "8",
      o: "9",
      p: "0",
      a: "-",
      s: "/",
      d: "\uFF1A",
      f: "\uFF1B",
      g: "\uFF08",
      h: "\uFF09",
      j: "\uFF5E",
      k: "\u201C",
      l: "\u201D",
      z: "@",
      x: ".",
      c: "#",
      v: "\u3001",
      b: "\uFF1F",
      n: "\uFF01",
      m: "\u2026"
    }
  },
  english: { title: "ck.lang.english", rows: ["qwertyuiop", "asdfghjkl", "zxcvbnm"], leftKey: "shift", share: "pinyin" },
  french: {
    title: "ck.lang.french",
    rows: ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    leftKey: "shift",
    alts: {
      q: "1",
      w: "2",
      e: "\xE9",
      r: "4",
      t: "5",
      y: "\xFF",
      u: "\xF9",
      i: "\xEE",
      o: "\xF4",
      p: "0",
      a: "\xE0",
      s: "/",
      d: ":",
      f: ";",
      g: "(",
      h: ")",
      j: "\xAB",
      k: "\xBB",
      l: "\u2019",
      z: "@",
      x: "_",
      c: "\xE7",
      v: "&",
      b: "?",
      n: "!",
      m: ".",
      ".": ","
    }
  },
  russian: {
    title: "ck.lang.russian",
    rows: ["\u0439\u0446\u0443\u043A\u0435\u043D\u0433\u0448\u0449\u0437\u0445\u044A", "\u0444\u044B\u0432\u0430\u043F\u0440\u043E\u043B\u0434\u0436\u044D", "\u044F\u0447\u0441\u043C\u0438\u0442\u044C\u0431\u044E"],
    leftKey: "shift",
    alts: {
      \u0439: "1",
      \u0446: "2",
      \u0443: "3",
      \u043A: "4",
      \u0435: "5",
      \u043D: "6",
      \u0433: "7",
      \u0448: "8",
      \u0449: "9",
      \u0437: "0",
      \u0445: "-",
      \u044A: "=",
      \u0444: "\\",
      \u044B: "/",
      \u0432: ":",
      \u0430: ";",
      \u043F: "(",
      \u0440: ")",
      \u043E: "~",
      \u043B: '"',
      \u0434: "'",
      \u0436: "\xAB",
      \u044D: "\xBB",
      \u044F: "@",
      \u0447: "_",
      \u0441: "#",
      \u043C: "&",
      \u0438: "?",
      \u0442: "!",
      \u044C: "\u2026",
      \u0431: ",",
      \u044E: ".",
      ".": ","
    }
  },
  /* #118 T9 九宫格：预览渲染 3×3（renderLangKb 分支）。可定制面：
   * 2-9 的左右长按符号（syms，与此表逐项同值，mock 双侧锁内容防
   * 漂移）、1-9 的上滑/下滑（默认语义见键盘端 t9Flick）、1 键的单击
   * （默认=符号行）。 */
  t9: {
    title: "ck.lang.t9",
    rows: ["123", "456", "789"],
    t9: true,
    keySymbols: {
      "2": ["\u2014", "&"],
      "3": ["\uFF08", "\uFF09"],
      "4": ["\u300C", "\u300D"],
      "5": ["\u3001", "\uFF1A"],
      "6": ["\uFF1B", "\uFF5E"],
      "7": ["\u300A", "\u300B"],
      "8": ["\u2026", "\xB7"],
      "9": ["%", "/"]
    },
    alts: {
      "2": "abc",
      "3": "def",
      "4": "ghi",
      "5": "jkl",
      "6": "mno",
      "7": "pqrs",
      "8": "tuv",
      "9": "wxyz"
    }
  }
};
const THEME_PRESET_LIST = ["classic", "ocean", "violet", "amber", "sakura", "teal"];
const THEME_PRESET_COLORS = {
  classic: "#23c890",
  ocean: "#4da3ff",
  violet: "#a78bfa",
  amber: "#ff9f45",
  sakura: "#ff8fb1",
  teal: "#2ec8c8"
};
const PRESET_HUE = { classic: 160, ocean: 212, violet: 255, amber: 27, sakura: 344, teal: 180 };
const I18N = {
  zh: {
    "title": "Feelime \u8BBE\u7F6E",
    "hero.tag": "\u79BB\u7EBF\u4E2D\u82F1\u6DF7\u5408\u8BED\u97F3\u8F93\u5165\u6CD5",
    "status.title": "\u72B6\u6001",
    "ime.title": "\u8F93\u5165\u6CD5\u72B6\u6001",
    "ime.enabled": "\u5728\u7CFB\u7EDF\u4E2D\u542F\u7528 Feelime",
    "ime.default": "\u8BBE\u4E3A\u9ED8\u8BA4\u8F93\u5165\u6CD5",
    "ime.enableAction": "\u53BB\u542F\u7528",
    "ime.pickAction": "\u53BB\u5207\u6362",
    "ime.addShortcut": "\u6DFB\u52A0\u684C\u9762\u5FEB\u6377\u65B9\u5F0F",
    "ime.addTile": "\u6DFB\u52A0\u5FEB\u6377\u8BBE\u7F6E\u78C1\u8D34",
    "language.title": "\u754C\u9762\u8BED\u8A00",
    "language.badge": "\u754C\u9762",
    "language.label": "\u663E\u793A\u8BED\u8A00",
    "language.hint": "\u9ED8\u8BA4\u8DDF\u968F\u7CFB\u7EDF\uFF1B\u53EA\u5F71\u54CD Feelime \u754C\u9762\uFF0C\u4E0D\u6539\u53D8\u8F93\u5165\u8BED\u8A00\u3002",
    "language.note": "\u8F93\u5165\u8BED\u8A00\u4ECD\u7531\u952E\u76D8\u6A21\u5F0F\u51B3\u5B9A\u3002",
    "language.auto": "\u8DDF\u968F\u7CFB\u7EDF",
    "language.zh": "\u4E2D\u6587",
    "language.en": "English",
    "nav.groups": "\u8BBE\u7F6E\u5206\u7EC4",
    "nav.back": "\u8FD4\u56DE\u9996\u9875",
    "entry.input.title": "\u952E\u76D8\u4E0E\u8F93\u5165",
    "entry.input.subtitle": "\u53CC\u62FC \xB7 \u5B9A\u5236\u6309\u952E",
    "entry.dict.title": "\u8BCD\u5E93",
    "entry.dict.subtitle": "\u5BFC\u5165 rime \u8BCD\u5E93 \xB7 \u53E0\u52A0\u5019\u9009",
    "entry.voice.title": "\u8BED\u97F3\u8BC6\u522B",
    "entry.voice.subtitle": "\u8BED\u97F3\u6A21\u578B \xB7 \u8BC6\u522B\u8BBE\u7F6E",
    "entry.engine.title": "\u5F15\u64CE\u8BBE\u7F6E",
    "entry.engine.subtitle": "Feelime \u9ED8\u8BA4\u5F15\u64CE \xB7 \u8BED\u5883\u6A21\u578B \xB7 \u63A8\u7406\u52A0\u901F",
    "entry.accel.title": "\u5F15\u64CE\u8BBE\u7F6E",
    "entry.accel.subtitle": "Feelime \u9ED8\u8BA4\u5F15\u64CE \xB7 \u8BED\u5883\u6A21\u578B \xB7 \u63A8\u7406\u52A0\u901F",
    "entry.update.title": "\u952E\u76D8\u70ED\u66F4\u65B0",
    "entry.update.subtitle": "\u952E\u76D8\u524D\u7AEF\u6587\u4EF6\u66F4\u65B0",
    "entry.backup.title": "\u5907\u4EFD\u4E0E\u6062\u590D",
    "entry.backup.subtitle": "\u8BBE\u7F6E \xB7 \u5E38\u7528\u8BED \xB7 \u8BCD\u5E93",
    "entry.about.title": "\u5173\u4E8E",
    "entry.about.subtitle": "\u7248\u672C\u4FE1\u606F \xB7 \u7EC4\u4EF6\u8BF4\u660E",
    "entry.test.title": "\u8F93\u5165\u6D4B\u8BD5",
    "entry.test.subtitle": "\u5524\u8D77\u952E\u76D8\u8BD5\u4E00\u8BD5",
    "page.input": "\u952E\u76D8\u4E0E\u8F93\u5165",
    "page.dict": "\u8BCD\u5E93",
    "dict.badge": "\u53E0\u52A0",
    "dict.import.title": "\u5BFC\u5165\u8BCD\u5E93",
    "dict.import.enable": "rime \u8BCD\u5E93\u6587\u4EF6\uFF08.dict.yaml\uFF09",
    "dict.import.note": "\u8BCD<TAB>\u7801<TAB>\u4F4D\u7F6E \u9010\u884C\u5BFC\u5165\uFF0C\u4E0A\u9650 5000 \u6761\u3002\u7B2C\u4E09\u5217\uFF081-9 \u5019\u9009\u4F4D\u6B21\uFF09\u9ED8\u8BA4\u53EA\u5BF9\u7EAF\u7B26\u53F7\u8BCD\u751F\u6548\uFF1B\u8981\u8BA9\u5168\u90E8\u8BCD\uFF08\u6C49\u5B57/\u5B57\u6BCD/Emoji\uFF09\u90FD\u6309\u7B2C\u4E09\u5217\u5B9A\u4F4D\u6B21\uFF0C\u5728\u6587\u4EF6\u5934\u90E8\u52A0\u4E00\u884C\u58F0\u660E columns: [text, code, rank]\u3002\u6CE8\u610F\u672A\u58F0\u660E\u7684 rime \u8BCD\u5E93\u7B2C\u4E09\u5217\u539F\u672C\u662F\u6743\u91CD\u2014\u2014\u4F1A\u88AB\u5F53\u4F5C\u4F4D\u7F6E\u89E3\u91CA\uFF0C\u8D85\u8FC7 9 \u6309 9 \u5904\u7406\uFF0C\u5EFA\u8BAE\u5BFC\u5165\u524D\u5220\u6389\u6216\u6539\u5199\u8BE5\u5217\u3002",
    "dict.userwords.title": "\u81EA\u9020\u8BCD",
    "dict.userwords.enable": "\u624B\u52A8\u7EF4\u62A4\u7684\u5E38\u7528\u8BCD",
    "dict.userwords.hint": "\u9010\u6761\u6DFB\u52A0\u300C\u8BCD + \u5168\u62FC\u8F93\u5165\u7801\u300D\uFF0C\u8F93\u5165\u7801\u547D\u4E2D\u5373\u51FA\u8FD9\u4E2A\u8BCD\uFF1B\u9002\u5408\u540D\u5B57\u3001\u7F29\u5199\u3001\u884C\u8BDD\u3002\u6539\u52A8\u5373\u65F6\u751F\u6548\uFF0C\u91CD\u542F\u4FDD\u7559\u3002",
    "dict.userwords.manage": "\u7BA1\u7406\u8BCD\u6761",
    "page.userwords": "\u81EA\u9020\u8BCD",
    "page.pairs": "\u6210\u5BF9\u7B26\u53F7",
    "page.fuzzy": "\u6A21\u7CCA\u97F3",
    "page.keyboards": "\u952E\u76D8\u9009\u62E9",
    "userwords.list.title": "\u8BCD\u6761",
    "userwords.list.empty": "\u8FD8\u6CA1\u6709\u8BCD\u6761\uFF0C\u5728\u4E0B\u65B9\u6DFB\u52A0\u3002",
    "userwords.form.text": "\u8BCD\u6761\uFF08\u5982 \u4F60\u597D\u4E16\u754C\uFF09",
    "userwords.form.code": "\u8F93\u5165\u7801\uFF08\u7559\u7A7A\u81EA\u52A8\u6309\u62FC\u97F3\u751F\u6210\uFF09",
    "userwords.form.add": "\u6DFB\u52A0",
    "userwords.form.save": "\u4FDD\u5B58",
    "userwords.form.cancel": "\u53D6\u6D88",
    "userwords.list.note": "\u8F93\u5165\u7801\u7559\u7A7A\u5373\u81EA\u52A8\u6309\u62FC\u97F3\u751F\u6210\uFF08\u591A\u97F3\u5B57\u4F1A\u751F\u6210\u5168\u90E8\u8BFB\u97F3\u7EC4\u5408\uFF0C\u5E76\u81EA\u52A8\u9002\u914D\u53CC\u62FC\u6309\u952E\uFF09\uFF1B\u70B9\u8BCD\u6761\u53EF\u4FEE\u6539\uFF0C\u2715 \u5220\u9664\u3002\u6539\u52A8\u5373\u65F6\u751F\u6548\uFF0C\u4E0A\u9650 200 \u6761\u3002",
    "userwords.note.saved": "\u5DF2\u4FDD\u5B58",
    "userwords.note.deleted": "\u5DF2\u5220\u9664",
    "userwords.err.notReady": "\u6B63\u5728\u8BFB\u53D6\u8BCD\u8868\uFF0C\u7A0D\u540E\u518D\u8BD5",
    "userwords.err.duplicate": "\u8FD9\u4E2A\u8F93\u5165\u7801\u5DF2\u5B58\u5728",
    "userwords.err.limit": "\u6700\u591A 200 \u6761",
    "userwords.form.textErr": "\u8BCD\u6761\u4E0D\u80FD\u4E3A\u7A7A",
    "userwords.form.codeErr": "\u8F93\u5165\u7801\u9700\u4E3A 1-48 \u4F4D\u5B57\u6BCD",
    "userwords.count": "\u5171 {0} \u6761",
    "nav.backDict": "\u8FD4\u56DE\u8BCD\u5E93",
    "dict.base.title": "\u57FA\u5E95\u8BCD\u5E93",
    "dict.base.badge": "\u57FA\u5E95",
    "dict.base.hint": "\u6362\u88C5\u6574\u4E2A\u8BCD\u5E93\uFF1A\u9009\u62E9 zip \u6574\u5305\uFF08\u96FE\u51C7 rime-ice \u9009\u6574\u5305 zip\u3001\u4E07\u8C61\u62FC\u97F3\u9009\u53BB\u58F0\u8C03\u7684 Lite \u7248 zip\uFF1B\u5355\u4E2A .dict.yaml \u53EA\u9002\u5408\u81EA\u5E26\u8BCD\u6761\u884C\u7684\u8BCD\u5178\uFF0C\u53EA\u542B import_tables \u5F15\u7528\u7684\u4F1E\u8868\u4E3B\u6587\u4EF6\u5355\u72EC\u5BFC\u5165\u5FC5\u5931\u8D25\uFF09\uFF0C\u5728\u672C\u673A\u91CD\u65B0\u7F16\u8BD1\uFF08\u51E0\u5206\u949F\uFF09\uFF0C\u6A21\u7CCA\u97F3/\u53CC\u62FC/T9 \u4E00\u8D77\u91CD\u5EFA\uFF1B\u53EF\u968F\u65F6\u6062\u590D\u5185\u7F6E\u3002",
    "dict.base.pick": "\u9009\u62E9\u8BCD\u5E93\u6587\u4EF6\u6362\u88C5",
    "dict.base.revert": "\u6062\u590D\u5185\u7F6E\u8BCD\u5E93",
    "dict.slot.delete": "\u5220\u9664",
    "dict.base.builtin": "\u5185\u7F6E rime-frost\uFF08\u767D\u971C\u62FC\u97F3\uFF09",
    "dict.base.custom": "\u81EA\u5B9A\u4E49\uFF1A{0}",
    "dict.base.builtinNote": "\u5185\u7F6E rime-frost \u8BCD\u5E93",
    "dict.base.entries": "{0} \u8BCD\u6761",
    "dict.base.nonPinyin": "\u62BD\u6837\u53D1\u73B0\u6B64\u8BCD\u5E93\u7684\u8F83\u591A\u7F16\u7801\u4E0D\u662F\u62FC\u97F3\u97F3\u8282\u7EC4\u5408\uFF08\u5F62\u7801/\u97F3\u5F62\u7801\u8868\u7279\u5F81\uFF09\uFF1A\u53EF\u80FD\u65E0\u6CD5\u6309\u8BFB\u97F3\uFF08\u62FC\u97F3\uFF09\u9884\u671F\u6253\u51FA\u8FD9\u4E9B\u5B57\uFF1B\u5982\u9700\u5F62\u7801\u8F93\u5165\u8BF7\u5173\u6CE8\u540E\u7EED\u7684\u4E13\u5C5E\u65B9\u6848\u652F\u6301\u3002",
    "dict.base.t9Skip": "\u6B64\u8BCD\u5E93\u7531\u65E7\u7248\u672C\u5BFC\u5165\uFF1A\u5F53\u65F6\u7684\u5185\u5B58\u4FDD\u62A4\u8DF3\u8FC7\u4E86\u4E5D\u5BAB\u683C\u7F16\u8BD1\uFF08\u65B0\u7248\u672C\u5DF2\u6839\u6CBB\uFF0C\u4E0D\u518D\u8DF3\u8FC7\uFF09\uFF0C\u62FC\u97F3/\u53CC\u62FC\u4E0D\u53D7\u5F71\u54CD\uFF1B\u91CD\u65B0\u5BFC\u5165\u8BE5\u8BCD\u5E93\u5373\u53EF\u6062\u590D\u4E5D\u5BAB\u683C\u3002",
    "dict.base.toned": "\u6B64\u8BCD\u5E93\u7684\u7F16\u7801\u5E26\u58F0\u8C03\uFF08\u7591\u4F3C\u5B8C\u6574\u7248\uFF0C\u5982\u4E07\u8C61\u62FC\u97F3 Base\uFF09\uFF1A\u952E\u76D8\u6253\u4E0D\u51FA\u58F0\u8C03\u7B26\u53F7\uFF0C\u5F88\u591A\u5B57\u5C06\u65E0\u6CD5\u547D\u4E2D\uFF0C\u8BF7\u6539\u7528\u53BB\u58F0\u8C03\u7684 Lite \u7248\uFF08\u6216\u6362\u56DE\u5185\u7F6E\u8BCD\u5E93\uFF09\u3002",
    "flypy.title": "\u97F3\u5F62\u7801\u8868",
    "flypy.badge": "\u97F3\u5F62",
    "flypy.hint": "\u5BFC\u5165\u5F62\u7801\u65B9\u6848\u7801\u8868\uFF08\u5982\u5C0F\u9E64\u97F3\u5F62\u7684 rime \u8BCD\u8868 .dict.yaml\uFF0C\u6216 TAB \u5206\u9694\u7684\u300C\u8BCD\u3001\u7801\u300D\u7EAF\u6587\u672C\uFF09\uFF1A\u4E24\u7801\u97F3 + \u4E24\u7801\u5F62\uFF0C\u56DB\u7801\u552F\u4E00\u9876\u5B57\u4E0A\u5C4F\u3002\u5728\u672C\u673A\u7F16\u8BD1\u4E3A\u72EC\u7ACB\u7684\u97F3\u5F62\u6A21\u5F0F\uFF0C\u4E0D\u5F71\u54CD\u62FC\u97F3\u8BCD\u5E93\uFF1B\u53EF\u968F\u65F6\u79FB\u9664\u3002",
    "flypy.pick": "\u5BFC\u5165\u97F3\u5F62\u7801\u8868",
    "flypy.revert": "\u79FB\u9664\u7801\u8868",
    "flypy.none": "\u672A\u5BFC\u5165\uFF08\u6A21\u5F0F\u83DC\u5355\u6682\u65E0\u97F3\u5F62\u6A21\u5F0F\uFF09",
    "flypy.custom": "\u5DF2\u5BFC\u5165\uFF1A{0}",
    "flypy.building": "\u6B63\u5728\u5904\u7406\u97F3\u5F62\u7801\u8868\u2026",
    "dict.base.stageCopy": "\u6B63\u5728\u8BFB\u53D6\u8BCD\u5E93\u6587\u4EF6\u2026",
    "dict.base.stageActivate": "\u6B63\u5728\u5207\u6362\u8BCD\u5E93\u2026",
    "dict.base.stageAnalyze": "\u6B63\u5728\u5206\u6790\u8BCD\u8868\u7279\u6027\u2026",
    "dict.base.stageCompile": "\u6B63\u5728\u7F16\u8BD1\u8BCD\u5E93\uFF08\u671F\u95F4\u4E2D\u6587\u8F93\u5165\u6682\u4E0D\u53EF\u7528\uFF09\uFF0C\u53EF\u79BB\u5F00\u6B64\u9875\uFF0C\u5B8C\u6210\u540E\u81EA\u52A8\u6362\u88C5",
    "dict.base.elapsed": "\u5DF2\u7528\u65F6 {0} \u79D2",
    "dict.base.readingPct": "\u8BFB\u53D6\u8BCD\u8868 {0}%\uFF08{1}/{2}\uFF09",
    "dict.base.compilingStep": "\u7F16\u8BD1 {0}/{1}\uFF0C\u6B63\u5728\u7F16\uFF1A{2}",
    "dict.base.compilingFinalize": "\u7F16\u8BD1 {0}/{1}\uFF0C\u6536\u5C3E\u4E2D",
    "dict.base.compilingCount": "\u7F16\u8BD1 {0}/{1}",
    "dict.base.canLeave": "\u53EF\u79BB\u5F00\u6B64\u9875",
    "dict.base.etaSec": "\u7EA6 {0} \u79D2\u540E\u5B8C\u6210",
    "dict.base.etaMin": "\u7EA6 {0} \u5206\u949F\u540E\u5B8C\u6210",
    "dict.base.part.main": "\u4E3B\u8BCD\u8868",
    "dict.base.part.t9": "\u4E5D\u5BAB\u683C",
    "dict.base.part.dp": "\u53CC\u62FC",
    "dict.base.part.fuzzy": "\u6A21\u7CCA\u97F3",
    "dict.base.part.flypy": "\u97F3\u5F62",
    "dict.base.switching": "\u5F53\u524D\u751F\u6548 {0}\uFF0C\u6B63\u5728\u5207\u6362\u5230 {1}\uFF1A",
    "page.appearance": "\u5916\u89C2",
    "themeMode.auto": "\u8DDF\u968F\u7CFB\u7EDF",
    "themeMode.light": "\u6D45\u8272",
    "themeMode.dark": "\u6DF1\u8272",
    "page.voice": "\u8BED\u97F3\u8BC6\u522B",
    "page.engine": "\u5F15\u64CE\u8BBE\u7F6E",
    "page.domaindicts": "\u9886\u57DF\u9644\u52A0\u8BCD\u5E93",
    "page.accel": "\u5F15\u64CE\u8BBE\u7F6E",
    "engine.switchToFeelime": "\u5207\u6362\u5230 Feelime \u5F15\u64CE",
    "engine.entry.feelime": "Feelime \xB7 \u52A0\u901F {backend}{ms}",
    "engine.entry.rime": "Rime\uFF08\u56DE\u9000\u6A21\u5F0F\uFF09",
    "accel.summary.title": "\u5F53\u524D\u52A0\u901F\u65B9\u6848",
    "accel.summary.device": "\u672C\u673A\u786C\u4EF6",
    "accel.summary.active": "\u751F\u6548\u540E\u7AEF",
    "accel.summary.testedAt": "\u4E0A\u6B21\u9A8C\u8BC1",
    "accel.summary.never": "\u5C1A\u672A\u9A8C\u8BC1\uFF08\u9ED8\u8BA4\u6309 CPU \u515C\u5E95\uFF09",
    "accel.summary.stale": "\u7CFB\u7EDF\u6216\u7248\u672C\u5DF2\u66F4\u65B0\uFF0C\u5EFA\u8BAE\u91CD\u65B0\u9A8C\u8BC1",
    "accel.summary.scope": "\u7528\u4E8E\u7AEF\u4FA7\u795E\u7ECF\u7F51\u7EDC\u63A8\u7406\uFF08\u5982\u62FC\u97F3\u8BED\u5883\u6A21\u578B\uFF09\uFF1B\u6D41\u5F0F\u8BED\u97F3\u8BC6\u522B\u9ED8\u8BA4\u4FDD\u7559 CPU \u4EE5\u907F\u514D\u8C03\u5EA6\u635F\u8017\u3002",
    "accel.summary.fallback": "\u5DF2\u81EA\u52A8\u56DE\u9000\u5230 CPU\uFF08\u539F\u56E0\uFF1A{reason}\uFF09",
    "accel.entry.auto": "\u81EA\u9002\u5E94 \xB7 \u5F53\u524D {backend}{ms}",
    "accel.entry.forced": "\u5DF2\u5F3A\u5236\u6307\u5B9A {backend}",
    "accel.mode.title": "\u8FD0\u884C\u6A21\u5F0F",
    "accel.mode.badge": "\u7B56\u7565",
    "accel.mode.label": "\u786C\u4EF6\u540E\u7AEF\u9009\u62E9",
    "accel.mode.hint": "\u9ED8\u8BA4\u81EA\u9002\u5E94\u4F1A\u81EA\u52A8\u5BF9\u6BD4\u5E76\u9009\u7528\u6700\u5FEB\u4E14\u901A\u8FC7\u7CBE\u5EA6\u6821\u9A8C\u7684\u65B9\u6848\uFF1B\u9047\u5230\u517C\u5BB9\u6027\u6216\u53D1\u70ED\u95EE\u9898\u65F6\u53EF\u5F3A\u5236\u6307\u5B9A CPU\u3002",
    "accel.mode.auto": "\u81EA\u9002\u5E94\uFF08\u63A8\u8350\uFF09",
    "accel.mode.npu": "\u5F3A\u5236 NPU",
    "accel.mode.gpu": "\u5F3A\u5236 GPU",
    "accel.mode.cpu": "\u5F3A\u5236 CPU",
    "accel.bench.title": "\u672C\u673A\u5B9E\u6D4B\u9A8C\u8BC1",
    "accel.bench.run": "\u5F00\u59CB\u9A8C\u8BC1",
    "accel.bench.rerun": "\u91CD\u65B0\u9A8C\u8BC1",
    "accel.bench.running": "\u9A8C\u8BC1\u4E2D\u2026",
    "accel.bench.runningNote": "\u6B63\u5728\u9694\u79BB\u8FDB\u7A0B\u4E2D\u4F9D\u6B21\u6D4B\u8BD5 CPU / GPU\uFF0C\u901A\u5E38\u9700\u8981 2\u20135 \u79D2\u2026",
    "accel.bench.doneNote": "\u9A8C\u8BC1\u5B8C\u6210\uFF0C\u5DF2\u66F4\u65B0\u63A8\u8350\u65B9\u6848",
    "accel.bench.hint": "\u5728\u9694\u79BB\u8FDB\u7A0B\u4E2D\u4F9D\u6B21\u6D4B\u8BD5 CPU \u4E0E GPU \u7684\u771F\u5B9E\u8017\u65F6\u548C\u6570\u503C\u4E00\u81F4\u6027\uFF1B\u5373\u4FBF\u9A71\u52A8\u5F02\u5E38\u4E5F\u4E0D\u4F1A\u5F71\u54CD\u8F93\u5165\u6CD5\u8FD0\u884C\u3002",
    "accel.bench.recommended": "\u63A8\u8350",
    "accel.bench.metrics": "\u4E2D\u4F4D {p50} ms \xB7 P95 {p95} ms \xB7 \u9996\u6B21 {first} ms \xB7 \u76F8\u4F3C\u5EA6 {cos}",
    "accel.bench.metricsCpu": "\u4E2D\u4F4D {p50} ms \xB7 P95 {p95} ms \xB7 \u52A0\u8F7D {load} ms\uFF08\u57FA\u51C6\uFF09",
    "accel.backend.npu": "NPU\uFF08\u9AD8\u901A QNN HTP\uFF09",
    "accel.backend.gpu": "GPU\uFF08WebGPU\uFF09",
    "accel.backend.cpu": "CPU\uFF083 \u7EBF\u7A0B INT8\uFF09",
    "accel.backendShort.npu": "NPU",
    "accel.backendShort.gpu": "GPU",
    "accel.backendShort.cpu": "CPU",
    "accel.status.ok": "\u901A\u8FC7",
    "accel.status.unsupported": "\u4E0D\u652F\u6301",
    "accel.status.missing_runtime": "\u672A\u88C5\u8FD0\u884C\u65F6",
    "accel.status.accuracy_fail": "\u7CBE\u5EA6\u4E0D\u8FBE\u6807",
    "accel.status.crashed": "\u5DF2\u7194\u65AD",
    "accel.status.error": "\u5F02\u5E38",
    "accel.status.not_tested": "\u672A\u6D4B\u8BD5",
    "accel.reason.non_qualcomm_soc": "\u5F53\u524D\u975E\u9AD8\u901A\u5E73\u53F0\uFF0C\u6682\u4E0D\u652F\u6301 QNN HTP",
    "accel.reason.qnn_ep_not_bundled": "\u5F53\u524D\u6784\u5EFA\u672A\u5305\u542B QNN NPU \u6A21\u5757\uFF08\u53EF\u6309\u9700\u4E0B\u53D1\uFF09",
    "accel.reason.qnn_runtime_not_installed": "\u5C1A\u672A\u5B89\u88C5\u9AD8\u901A QNN \u8FD0\u884C\u65F6\u5305",
    "accel.reason.webgpu_ep_unavailable": "\u5F53\u524D\u6784\u5EFA\u4E0D\u652F\u6301 WebGPU",
    "accel.reason.probe_crash": "\u63A2\u6D4B\u65F6\u9A71\u52A8\u5F02\u5E38\u5D29\u6E83\uFF0C\u5DF2\u81EA\u52A8\u9694\u79BB\u7194\u65AD",
    "accel.reason.low_cosine_similarity": "\u8F93\u51FA\u4E0E CPU \u57FA\u51C6\u504F\u5DEE\u8FC7\u5927",
    "accel.reason.non_finite_output": "\u8F93\u51FA\u542B NaN/Inf \u5F02\u5E38\u503C",
    "accel.blacklist.title": "\u517C\u5BB9\u6027\u7194\u65AD\u8BB0\u5F55",
    "accel.blacklist.reset": "\u6E05\u9664\u5E76\u91CD\u8BD5",
    "contextRerank.title": "\u62FC\u97F3\u8BED\u5883\u6A21\u578B\uFF08M1\uFF09",
    "contextRerank.toggle": "\u542F\u7528\u8BED\u5883\u667A\u80FD\u6392\u5E8F",
    "contextRerank.hint": "Feelime \u81EA\u7814\u5F15\u64CE\u4E13\u5C5E\u7279\u6027\uFF1A\u7ED3\u5408\u5149\u6807\u524D\u4E0A\u6587\u91CD\u6392\u540C\u97F3\u6574\u53E5\uFF08\u5982\u533A\u5206\u300C\u518D\u89E3\u91CA\u4E00\u4E0B / \u5728\u89E3\u91CA\u4E00\u4E0B\u300D\uFF09\uFF0C\u81EA\u52A8\u8C03\u7528\u4E0B\u65B9\u6700\u4F18 GPU/CPU \u540E\u7AEF\u3002",
    "contextRerank.feelimeOnlyBadge": "Feelime \u4E13\u5C5E",
    "contextRerank.rimeLock": "\u62FC\u97F3\u8BED\u5883\u6A21\u578B\u4EC5 Feelime \u81EA\u7814\u5F15\u64CE\u652F\u6301\uFF08\u5F53\u524D\u4E3A Rime \u5F15\u64CE\uFF09\u3002\u5207\u6362\u56DE Feelime \u5F15\u64CE\u540E\u5373\u53EF\u542F\u7528\u3002",
    "contextRerank.downloadGpu": "\u4E0B\u8F7D GPU \u7248\uFF08\u7EA6 25 MB\uFF09",
    "contextRerank.removeGpu": "\u5220\u9664 GPU \u7248",
    "contextRerank.cpuNote": "\u5DF2\u5185\u7F6E {ver}\uFF08CPU INT8\uFF09",
    "contextRerank.download": "\u4E0B\u8F7D\u6A21\u578B\uFF08\u7EA6 32 MB\uFF09",
    "contextRerank.downloading": "\u6B63\u5728\u4E0B\u8F7D {pct}%\u2026",
    "contextRerank.downloadingFrom": "\u6B63\u4ECE {src} \u4E0B\u8F7D {pct}%\u2026",
    "contextRerank.sourceLabel": "\u6A21\u578B\u4E0B\u8F7D\u6E90",
    "contextRerank.sourceHint": "\u9ED8\u8BA4\u81EA\u52A8\u5E76\u53D1\u6D4B\u901F ModelScope \u4E0E Hugging Face\uFF0C\u9009\u7528\u6700\u5FEB\u7684\u6E90\u4E0B\u8F7D\uFF1B\u4E5F\u53EF\u624B\u52A8\u6307\u5B9A\u504F\u597D\u6E90\u3002",
    "contextRerank.sourceAuto": "\u81EA\u52A8\u6D4B\u901F\uFF08\u63A8\u8350\uFF09",
    "contextRerank.testSpeed": "\u6E90\u6D4B\u901F",
    "contextRerank.testingSpeed": "\u6D4B\u901F\u4E2D\u2026",
    "contextRerank.sourceUnreachable": "\u4E0D\u53EF\u8FBE",
    "contextRerank.sourceFastest": "\u6700\u5FEB",
    "contextRerank.uninstall": "\u5220\u9664\u6A21\u578B",
    "contextRerank.badgeNotInstalled": "\u672A\u5B89\u88C5",
    "contextRerank.badgeEnabled": "\u5DF2\u542F\u7528",
    "contextRerank.badgeDisabled": "\u5DF2\u505C\u7528",
    "contextRerank.badgeDownloading": "\u4E0B\u8F7D\u4E2D",
    "contextRerank.readyNote": "\u5DF2\u5B89\u88C5 {ver}\uFF08CPU INT8 + WebGPU FP16\uFF09",
    "contextRerank.runtime": "\u5F53\u524D\u540E\u7AEF\uFF1A{backend} \xB7 \u4E0A\u6B21\u63A8\u7406 {ms} ms",
    "domainDict.title": "\u9886\u57DF\u9644\u52A0\u8BCD\u5E93",
    "domainDict.badge": "\u6309\u9700\u53E0\u52A0",
    "domainDict.feelimeOnlyBadge": "Feelime \u4E13\u5C5E",
    "domainDict.manage": "\u7BA1\u7406\u9886\u57DF\u9644\u52A0\u8BCD\u5E93",
    "domainDict.entryHint": "Feelime \u81EA\u7814\u5F15\u64CE\u7279\u6027\uFF1A\u6309\u4E13\u4E1A\u9886\u57DF\u52FE\u9009\u53E0\u52A0\uFF0C\u514D\u91CD\u7F16\u4E3B\u8BCD\u5E93\u3001\u5373\u65F6\u751F\u6548\u3002",
    "domainDict.entryActive": "Feelime \u4E13\u5C5E \xB7 \u5DF2\u542F\u7528 {count} \u4E2A\u9886\u57DF\u8BCD\u5E93",
    "domainDict.hint": "Feelime \u81EA\u7814\u5F15\u64CE\u7279\u6027\uFF1A\u6309\u4F60\u7684\u4E13\u4E1A\u6216\u5174\u8DA3\u52FE\u9009\u9886\u57DF\u8BCD\u5E93\uFF0C\u9996\u6B21\u52FE\u9009\u81EA\u52A8\u4E0B\u8F7D\u5E76\u5728\u672C\u673A\u5FEB\u901F\u7F16\u8BD1\uFF0C\u4E4B\u540E\u5F00\u5173\u5373\u65F6\u751F\u6548\u3001\u4E0D\u91CD\u7F16\u4E3B\u8BCD\u5E93\uFF0C\u5E76\u81EA\u52A8\u964D\u6743\u907F\u514D\u5E72\u6270\u65E5\u5E38\u5E38\u7528\u8BCD\u3002",
    "domainDict.rimeLock": "\u9886\u57DF\u9644\u52A0\u8BCD\u5E93\u4EC5 Feelime \u81EA\u7814\u5F15\u64CE\u652F\u6301\uFF08\u5F53\u524D\u4E3A Rime \u5F15\u64CE\uFF09\u3002\u5207\u6362\u56DE Feelime \u5F15\u64CE\u540E\u5373\u53EF\u6309\u4E13\u4E1A\u52FE\u9009\u3002",
    "domainDict.rimeOnly": "\u9886\u57DF\u9644\u52A0\u8BCD\u5E93\u4EC5 Feelime \u81EA\u7814\u5F15\u64CE\u652F\u6301\uFF08\u5F53\u524D\u4E3A Rime \u5F15\u64CE\uFF09\u3002\u5207\u6362\u56DE Feelime \u5F15\u64CE\u540E\u5373\u53EF\u6309\u4E13\u4E1A\u52FE\u9009\u3002",
    "domainDict.notDownloaded": "\u7EA6 {size} \xB7 \u52FE\u9009\u540E\u81EA\u52A8\u4E0B\u8F7D",
    "domainDict.installed": "\u5DF2\u7F13\u5B58\uFF08{size}\uFF09",
    "domainDict.enabled": "\u5DF2\u542F\u7528\uFF08{size}\uFF09",
    "domainDict.working": "\u4E0B\u8F7D\u5E76\u7F16\u8BD1\u4E2D {pct}%\u2026",
    "domainDict.delete": "\u6E05\u9664\u7F13\u5B58",
    "accel.blacklist.hint": "\u4EE5\u4E0B\u540E\u7AEF\u5728\u63A2\u6D4B\u6216\u8FD0\u884C\u4E2D\u66FE\u51FA\u73B0\u5F02\u5E38\uFF0C\u7CFB\u7EDF\u5DF2\u81EA\u52A8\u5207\u56DE CPU \u4FDD\u62A4\u8F93\u5165\u6CD5\u7A33\u5B9A\u3002",
    "page.update": "\u952E\u76D8\u70ED\u66F4\u65B0",
    "page.about": "\u5173\u4E8E",
    "page.test": "\u8F93\u5165\u6D4B\u8BD5",
    "input.fuzzy.title": "\u6A21\u7CCA\u97F3",
    "input.fuzzy.manage": "\u7BA1\u7406\u6A21\u7CCA\u97F3",
    "input.engine.title": "\u4E2D\u6587\u5F15\u64CE",
    "input.engine.badge": "\u5B9E\u9A8C",
    "input.engine.label": "\u8F93\u5165\u5F15\u64CE",
    "input.engine.hint": "\u4E0B\u6B21\u8FDB\u5165\u8F93\u5165\u6846\u65F6\u751F\u6548\u3002\u4E24\u4E2A\u5F15\u64CE\u5171\u7528\u5BFC\u5165\u7684\u62FC\u97F3\u8BCD\u5E93\uFF0C\u5B66\u4E60\u8BB0\u5F55\u76F8\u4E92\u72EC\u7ACB\u3002",
    "input.fuzzy.manageHint": "\u5206\u4E0D\u6E05\u7684\u97F3\u4E00\u8D77\u6253\uFF1A\u4F5C\u7528\u4E8E\u5168\u62FC\u4E0E\u4E5D\u5BAB\u683C T9\uFF08\u53CC\u62FC\u9664\u5916\uFF09\u3002",
    "input.fuzzy.badge": "\u8F93\u5165",
    "input.fuzzy.g.ping": "\u5E73\u7FD8\u820C",
    "input.fuzzy.g.ping.hint": "z/zh\u3001c/ch\u3001s/sh\uFF1A\u6253 zang \u4E5F\u80FD\u51FA\u300C\u5F20\u300D\uFF0C\u6253 zhang \u4E5F\u80FD\u51FA\u300C\u810F\u300D\u3002",
    "input.fuzzy.g.nl": "\u58F0\u6BCD n/l",
    "input.fuzzy.g.nl.hint": "\u6253 nai \u4E5F\u80FD\u51FA\u300C\u6765\u300D\uFF0C\u6253 lai \u4E5F\u80FD\u51FA\u300C\u5976\u300D\u3002",
    "input.fuzzy.g.fh": "\u58F0\u6BCD f/h",
    "input.fuzzy.g.fh.hint": "\u6253 fu \u4E5F\u80FD\u51FA\u300C\u6E56\u300D\uFF0C\u6253 hu \u4E5F\u80FD\u51FA\u300C\u7236\u300D\u3002",
    "input.fuzzy.g.rl": "\u58F0\u6BCD r/l",
    "input.fuzzy.g.rl.hint": "\u6253 re \u4E5F\u80FD\u51FA\u300C\u4E50\u300D\uFF0C\u6253 le \u4E5F\u80FD\u51FA\u300C\u70ED\u300D\u3002",
    "input.fuzzy.g.nasal": "\u524D\u540E\u9F3B\u97F3",
    "input.fuzzy.g.nasal.hint": "an/ang\u3001en/eng\u3001in/ing\uFF1A\u6253 zang \u4E5F\u80FD\u51FA\u300C\u5F20\u300D\uFF0C\u6253 zhon \u4E5F\u80FD\u51FA\u300C\u4E2D\u300D\u3002",
    "input.assoc.title": "\u4E2D\u6587\u8054\u60F3",
    "input.assoc.badge": "\u8F93\u5165",
    "input.assoc.enable": "\u9009\u8BCD\u540E\u8054\u60F3\u4E0B\u4E00\u4E2A\u8BCD",
    "input.assoc.hint": "\u4E0A\u5C4F\u540E\u5728\u5019\u9009\u6761\u7ED9\u51FA\u9AD8\u9891\u63A5\u7EED\u8BCD\uFF0C\u70B9\u51FB\u53EF\u8FDE\u7EED\u8054\u60F3\uFF1B\u53EA\u5728\u5168\u62FC/\u53CC\u62FC\u751F\u6548\u3002",
    "input.assoc.backspaceClear": "\u8054\u60F3\u65F6\u9000\u683C\u6E05\u9664\u8054\u60F3",
    "input.hwkb.title": "\u7269\u7406\u952E\u76D8",
    "input.hwkb.badge": "\u8F93\u5165",
    "input.hwkb.form": "\u8FDE\u63A5\u7269\u7406\u952E\u76D8\u65F6",
    "input.hwkb.formHint": "\u4EC5\u5019\u9009\u6761\uFF1A\u952E\u76D8\u6536\u6210\u4E00\u6761\u5019\u9009\uFF08\u62FC\u97F3/\u53CC\u62FC\u7B49\u6A21\u5F0F\uFF09\uFF1B\u5B8C\u6574\u952E\u76D8\uFF1A\u7167\u5E38\u663E\u793A\uFF1B\u8DDF\u968F\u7CFB\u7EDF\uFF1A\u7531\u7CFB\u7EDF\u7684\u300C\u8FDE\u63A5\u952E\u76D8\u65F6\u663E\u793A\u5C4F\u5E55\u952E\u76D8\u300D\u5F00\u5173\u51B3\u5B9A\u3002",
    "input.hwkb.candidates": "\u4EC5\u5019\u9009\u6761",
    "input.hwkb.full": "\u5B8C\u6574\u952E\u76D8",
    "input.hwkb.follow": "\u8DDF\u968F\u7CFB\u7EDF",
    "input.hwkb.hint": "\u786C\u952E\u76D8\u6253\u5B57\uFF1A\u5B57\u6BCD\u76F4\u63A5\u8FDB\u62FC\u97F3\u7EC4\u5408\u3001\u7A7A\u683C\u9009\u8BCD\u3001Ctrl+\u7A7A\u683C \u6216 \u5355\u6309 Shift \u5207\u6362\u4E2D\u82F1\u3002",
    "input.quickSwitch.policy": "\u5FEB\u6377\u5207\u6362\uFF08\u5207\u6362\u952E/Ctrl+\u7A7A\u683C\uFF09",
    "input.quickSwitch.policyHint": "\u56FA\u5B9A\u914D\u5BF9\uFF1A\u59CB\u7EC8\u5728\u4F60\u9009\u5B9A\u7684\u4E24\u4E2A\u952E\u76D8\u95F4\u5207\u6362\uFF1B\u5F53\u524D\u952E\u76D8\u2194\u82F1\u6587\uFF1A\u4ECE\u82F1\u6587\u5207\u56DE\u6700\u8FD1\u4F7F\u7528\u7684\u952E\u76D8\u3002",
    "input.quickSwitch.follow": "\u5F53\u524D\u952E\u76D8\u2194\u82F1\u6587",
    "input.quickSwitch.fixed": "\u56FA\u5B9A\u914D\u5BF9",
    "input.assoc.backspaceClearHint": "\u8054\u60F3\u5019\u9009\u663E\u793A\u65F6\u6309\u9000\u683C\u5148\u6E05\u8054\u60F3\u3001\u6062\u590D\u5DE5\u5177\u680F\uFF08\u4E0D\u5220\u5B57\uFF09\uFF1B\u5173\u95ED\u5219\u9000\u683C\u7167\u65E7\u5220\u5B57\u3002",
    "input.datetime.title": "\u65E5\u671F\u65F6\u95F4\u5019\u9009",
    "input.datetime.badge": "\u8F93\u5165",
    "input.datetime.enable": "\u6253 date/time/week \u51FA\u65E5\u671F\u65F6\u95F4",
    "input.datetime.hint": "\u5019\u9009\u6761\u76F4\u63A5\u7ED9\u5F53\u524D\u65E5\u671F\u3001\u65F6\u95F4\u3001\u661F\u671F\uFF08\u5168\u62FC\u6253 riqi/shijian/xingqi \u4E5F\u51FA\uFF09\uFF1B\u4E0D\u9700\u8981\u53EF\u5173\u3002",
    "input.candidates.title": "\u5019\u9009\u589E\u5F3A",
    "input.phrases.title": "\u5019\u9009\u7B26\u53F7\u8BCD",
    "input.phrases.badge": "\u8F93\u5165",
    "input.phrases.enable": "\u9644\u52A0\u7B26\u53F7/emoji \u5019\u9009",
    "input.phrases.hint": "\u6253 shang \u51FA \u2191\u3001dui \u51FA \u2713 \u8FD9\u7C7B\u7B26\u53F7\u8BCD\uFF0C\u9ED8\u8BA4\u6392\u5728\u5019\u9009\u7B2C 3 \u4F4D\uFF0C\u53EF\u5728\u300C\u7BA1\u7406\u8BCD\u6761\u300D\u91CC\u9010\u8BCD\u6307\u5B9A\u4F4D\u7F6E\uFF1B\u5168\u62FC\u548C\u53CC\u62FC\u901A\u7528\u3002",
    "input.phrases.freqSort": "\u57FA\u4E8E\u8BCD\u9891\u6392\u5E8F",
    "input.phrases.freqSortHint": "\u672A\u6307\u5B9A\u4F4D\u7F6E\u7684\u7B26\u53F7\u8BCD\u968F\u4F7F\u7528\u6B21\u6570\u524D\u79FB\uFF085 \u6B21\u540E\u53EF\u5347\u5230\u9996\u4F4D\uFF0C\u7A7A\u683C\u76F4\u9009\uFF09\uFF1B\u5173\u95ED\u65F6\u4E00\u5F8B\u56FA\u5B9A\u5728\u7B2C 3 \u4F4D\u9644\u8FD1\u3002\u624B\u52A8\u6307\u5B9A\u7684\u4F4D\u7F6E\u4E0D\u53D7\u6B64\u5F00\u5173\u5F71\u54CD\u3002",
    "input.phrases.manage": "\u7BA1\u7406\u8BCD\u6761",
    "input.phrases.importHint": "rime \u8BCD\u5E93\u6587\u4EF6\u7684\u8BCD\u6761\u53E0\u52A0\u8FDB\u5019\u9009\uFF08\u4E0D\u66FF\u6362\u5185\u7F6E\u8BCD\u5E93\u3001\u4E0D\u5E26\u539F\u8BCD\u9891\uFF09\u3002\u518D\u6B21\u5BFC\u5165\u4F1A\u66FF\u6362\u4E0A\u4E00\u6B21\u7684\u5BFC\u5165\u8868\u3002",
    "input.phrases.importBtn": "\u9009\u62E9\u6587\u4EF6\u5BFC\u5165",
    "input.phrases.clearBtn": "\u6E05\u7A7A\u5BFC\u5165\u8BCD",
    "input.phrases.confirmClear": "\u786E\u8BA4\u6E05\u7A7A",
    "input.phrases.importedCount": "\u5DF2\u5BFC\u5165 {0} \u6761",
    "page.phrases": "\u5019\u9009\u7B26\u53F7\u8BCD",
    "nav.backInput": "\u8FD4\u56DE\u952E\u76D8\u4E0E\u8F93\u5165",
    "phrases.list.title": "\u8BCD\u6761",
    "phrases.list.empty": "\u8FD8\u6CA1\u6709\u8BCD\u6761\uFF0C\u5728\u4E0B\u65B9\u6DFB\u52A0\u3002",
    "phrases.list.note": "\u8F93\u5165\u7801\u7528\u5168\u62FC\uFF08\u5355\u4E2A\u97F3\u8282\u81EA\u52A8\u9002\u914D\u53CC\u62FC\u6309\u952E\uFF09\uFF1B\u4F4D\u7F6E 1-9 \u6307\u5B9A\u8BE5\u8BCD\u56FA\u5B9A\u6392\u5728\u5019\u9009\u7B2C\u51E0\u4F4D\uFF0C\u7559\u7A7A\u9ED8\u8BA4\u7B2C 3 \u4F4D\uFF1B\u70B9\u8BCD\u6761\u53EF\u4FEE\u6539\uFF0C\u2715 \u5220\u9664\u3002\u6539\u52A8\u5373\u65F6\u751F\u6548\u3002",
    "phrases.rank.aria": "\u56FA\u5B9A\u5728\u7B2C {0} \u4F4D",
    "phrases.form.text": "\u8BCD\u6761\uFF08\u5982 \u2191 \u6216 \u4F60\u597D\uFF09",
    "phrases.form.rank": "\u5019\u9009\u4F4D\u7F6E",
    "phrases.form.code": "\u8F93\u5165\u7801\uFF08\u5982 shang\uFF09",
    "phrases.form.add": "\u6DFB\u52A0",
    "phrases.form.save": "\u4FDD\u5B58\u4FEE\u6539",
    "phrases.form.cancel": "\u53D6\u6D88",
    "phrases.note.saved": "\u5DF2\u4FDD\u5B58",
    "phrases.note.deleted": "\u5DF2\u5220\u9664",
    "phrases.err.duplicate": "\u5DF2\u6709\u76F8\u540C\u5185\u5BB9\u548C\u8F93\u5165\u7801\u7684\u8BCD\u6761",
    "phrases.err.notReady": "\u8BCD\u8868\u8FD8\u5728\u52A0\u8F7D\uFF0C\u7A0D\u7B49\u518D\u8BD5",
    "phrases.err.limit": "\u6700\u591A 200 \u6761\uFF0C\u5148\u5220\u6389\u4E00\u4E9B\u518D\u6DFB\u52A0",
    "input.double.title": "\u53CC\u62FC\u65B9\u6848",
    "input.double.badge": "\u8F93\u5165",
    "input.double.scheme": "\u65B9\u6848",
    "input.double.hint": "\u952E\u76D8\u5207\u5230\u300C\u53CC\u62FC\u300D\u6A21\u5F0F\u540E\u6309\u6240\u9009\u65B9\u6848\u51FA\u5B57\u3002",
    "input.keyboards.install": "\u5B89\u88C5\u952E\u76D8",
    "input.keyboards.restoreBundled": "\u6062\u590D\u968F\u5305\u952E\u76D8",
    "input.keyboards.restoreBundledHint": "\u5220\u9664\u8FC7\u7684\u968F\u5305\u6F14\u793A\u952E\u76D8\u53EF\u4ECE\u8FD9\u91CC\u88C5\u56DE\uFF08\u4E0D\u4F1A\u81EA\u52A8\u5207\u6362\uFF09\u3002",
    "input.keyboards.restoring": "\u6B63\u5728\u6062\u590D\u968F\u5305\u952E\u76D8\u2026",
    "input.keyboards.restored": "\u968F\u5305\u952E\u76D8\u5DF2\u6062\u590D",
    "input.keyboards.restoredCount": "\u5DF2\u6062\u590D {count} \u4E2A\u968F\u5305\u952E\u76D8",
    "input.keyboards.restoredNone": "\u6CA1\u6709\u9700\u8981\u6062\u590D\u7684\u968F\u5305\u952E\u76D8",
    "input.agent.title": "AI \u5B9A\u5236\u952E\u76D8",
    "input.agent.guideTitle": "\u6559\u7A0B",
    "input.agent.guideAccount": "\u51C6\u5907 DeepSeek API Key",
    "input.agent.guidePlatform": "\u6253\u5F00 DeepSeek \u5F00\u653E\u5E73\u53F0",
    "input.agent.guideTopUp": "\u6CE8\u518C\u5E76\u767B\u5F55\u3002\u4F59\u989D\u4E0D\u8DB3\u65F6\uFF0C\u53EF\u4EE5\u5148\u5145\u503C 10 \u5143\u8BD5\u7528\uFF0C\u4EE5\u5E73\u53F0\u663E\u793A\u7684\u91D1\u989D\u4E3A\u51C6\u3002\u5728\u300CAPI Keys\u300D\u521B\u5EFA\u5E76\u590D\u5236\u5BC6\u94A5\u3002",
    "input.agent.guideProvider": "\u8FDE\u63A5 DeepSeek",
    "input.agent.guideProviderText": "\u7C98\u8D34 API Key\uFF0C\u70B9\u300C\u786E\u5B9A\u300D\u3002Feelime \u4F1A\u5411 DeepSeek \u53D1\u9001\u4E00\u6761\u6D4B\u8BD5\u8BF7\u6C42\uFF0C\u6210\u529F\u540E\u81EA\u52A8\u4FDD\u5B58\u3002",
    "input.agent.guideConfirm": "\u786E\u5B9A",
    "input.agent.guideStart": "\u5F00\u59CB",
    "input.agent.guideKeyRequired": "\u8BF7\u7C98\u8D34\u5B8C\u6574\u7684 DeepSeek API Key\u3002",
    "input.agent.guideTesting": "\u6B63\u5728\u6D4B\u8BD5 DeepSeek \u8FDE\u63A5\u2026",
    "input.agent.guideReady": "DeepSeek \u5DF2\u8BBE\u7F6E\uFF0C\u53EF\u4EE5\u5F00\u59CB\u5B9A\u5236\u3002",
    "input.agent.guideSetupFailed": "\u8BBE\u7F6E\u5931\u8D25\u3002{error}",
    "input.agent.guideAuth": "\u8BF7\u68C0\u67E5 API Key \u662F\u5426\u590D\u5236\u5B8C\u6574\u3002",
    "input.agent.guideBalance": "DeepSeek \u8D26\u6237\u4F59\u989D\u4E0D\u8DB3\uFF0C\u8BF7\u5148\u5145\u503C\u3002",
    "input.agent.guideCreate": "\u521B\u5EFA 18 \u952E\u53CC\u62FC",
    "input.agent.guideDraftName": "18 \u952E\u53CC\u62FC",
    "input.agent.guideCreateText": "\u7528\u300C\u53CC\u62FC \u2192 14 \u952E\u300D\u4F5C\u4E3A\u8D77\u70B9\u3002\u6309\u4E0B\u9762\u7684\u793A\u4F8B\u5206\u4E24\u8F6E\u804A\u300218 \u952E\u53EA\u6570\u4E09\u6392\u5B57\u6BCD\u952E\u3002",
    "input.agent.guideOpenTemplate": "\u6253\u5F00\u53CC\u62FC\u6A21\u677F",
    "input.agent.guidePromptOne": "\u8BF7\u628A\u5F53\u524D\u8349\u7A3F\u6539\u6210\u81EA\u7136\u7801\u53CC\u62FC\uFF0C\u4E09\u6392\u5B57\u6BCD\u952E\u4E00\u5171 18 \u4E2A\u3002\u4ECE\u5DE6\u5230\u53F3\uFF1AQW E R TY U I OP / AS D F GH J KL / ZX C V BN M\u3002\u540C\u4E00\u7EC4\u7684\u5B57\u6BCD\u653E\u5728\u4E00\u952E\uFF0C\u70B9\u6309\u7EC4\u952E\u8D70\u53CC\u62FC\u51FA\u5019\u9009\u3002\u4FDD\u7559\u5E95\u884C\u548C\u9000\u683C\u952E\u7684\u539F\u52A8\u4F5C\u3002",
    "input.agent.guideReply": "\u793A\u4F8B\u56DE\u590D\uFF1A\u5DF2\u628A U \u548C I \u62C6\u5F00\uFF0C\u4E09\u6392\u5206\u522B\u662F 7\u30016\u30015 \u4E2A\u5B57\u6BCD\u952E\u3002\u53EF\u4EE5\u6253\u5F00\u9884\u89C8\u8BD5\u6309\u3002",
    "input.agent.guidePromptTwo": "\u5E03\u5C40\u4FDD\u7559\u3002\u8BF7\u628A\u7B2C\u4E00\u6392\u7684\u4E0A\u6ED1\u52A8\u4F5C\u4F9D\u6B21\u8BBE\u4E3A 1 \u5230 7\uFF0C\u89D2\u6807\u663E\u793A\u5BF9\u5E94\u6570\u5B57\u3002\u7A7A\u683C\u952E\u957F\u6309\u4FDD\u7559\u8BED\u97F3\u8F93\u5165\u3002",
    "input.agent.guideCopy": "\u590D\u5236\u8FD9\u8F6E\u793A\u4F8B",
    "input.agent.guideFinish": "\u8BD5\u6253\u65F6\u6570\u4E00\u4E0B\u4E09\u6392\u952E\uFF0C\u68C0\u67E5 U \u548C I \u662F\u5426\u5206\u5F00\u3001\u4E0A\u6ED1\u662F\u5426\u8F93\u5165\u6570\u5B57\u3002\u5B89\u88C5\u540E\uFF0C\u5728\u300C\u952E\u76D8\u4E0E\u8F93\u5165 \u2192 \u53CC\u62FC\u65B9\u6848\u300D\u9009\u81EA\u7136\u7801\uFF0C\u518D\u5207\u6362\u5230\u65B0\u952E\u76D8\u3002\u8BD5\u6253 ni\u3001hk\uFF0C\u786E\u8BA4\u80FD\u9009\u5230\u300C\u4F60\u300D\u300C\u597D\u300D\u3002",
    "input.agent.open": "\u7528 AI \u5236\u4F5C\u952E\u76D8",
    "input.agent.openHint": "\u76F4\u51FA\u3001\u5168\u62FC\u3001\u53CC\u62FC\u4E09\u79CD\u952E\u76D8\uFF1B\u63CF\u8FF0\u952E\u4F4D\u548C\u89D2\u6807\uFF0C\u9884\u89C8\u91CC\u8BD5\u6309\uFF0C\u518D\u5B89\u88C5\u6216\u5BFC\u51FA\u5206\u4EAB\u3002",
    "input.agent.provider": "\u6A21\u578B\u670D\u52A1",
    "input.agent.providerBadge": "OpenAI \u517C\u5BB9",
    "input.agent.configured": "\u5DF2\u914D\u7F6E\u7684\u670D\u52A1\u5546",
    "input.agent.configuredHint": "\u53EF\u4FDD\u5B58\u591A\u4E2A\u670D\u52A1\u5546\uFF1B\u5207\u6362\u540E\u7F16\u8F91\u5BF9\u5E94\u914D\u7F6E\u3002",
    "input.agent.providerName": "\u540D\u79F0",
    "input.agent.providerNameHint": "\u9884\u8BBE\u670D\u52A1\u5546\u9ED8\u8BA4\u586B identifier\uFF1B\u81EA\u5B9A\u4E49\u670D\u52A1\u5546\u8BF7\u624B\u52A8\u586B\u5199\u3002",
    "input.agent.newProvider": "\uFF0B \u65B0\u5EFA\u670D\u52A1\u5546",
    "input.agent.deleteProvider": "\u5220\u9664\u670D\u52A1\u5546",
    "input.agent.deleteProviderConfirm": "\u5220\u9664\u8FD9\u4E2A\u670D\u52A1\u5546\u53CA\u5176\u5BC6\u94A5\uFF1F",
    "input.agent.baseUrlHint": "\u4F8B\u5982 https://example.com/v1\u3002\u7701\u7565\u534F\u8BAE\u65F6\u4F7F\u7528 HTTPS\u3002\u663E\u5F0F\u586B\u5199 http:// \u65F6\uFF0C\u8BF7\u6C42\u548C API Key \u6CA1\u6709 TLS \u52A0\u5BC6\u3002",
    "input.agent.transferTitle": "\u53D1\u9001\u524D\u786E\u8BA4",
    "input.agent.transferMessage": "\u5C06\u53D1\u9001\u7ED9 {provider}\n{endpoint}\n\u53D1\u9001\u672C\u6B21\u63D0\u793A\u8BCD\u3001\u952E\u76D8\u8349\u7A3F\uFF08\u542B\u81EA\u5B9A\u4E49\u6309\u952E\u6587\u5B57\uFF09\u3001\u4F1A\u8BDD\u4E0A\u4E0B\u6587\u548C\u6700\u591A 32 \u6761\u9884\u89C8\u8BD5\u6309\u8BB0\u5F55\u3002\u670D\u52A1\u5546\u6309\u5176\u9690\u79C1\u653F\u7B56\u5904\u7406\u8FD9\u4E9B\u5185\u5BB9\u3002",
    "input.agent.transferHttp": "\u6B64\u5730\u5740\u4F7F\u7528 HTTP\u3002\u53D1\u9001\u5185\u5BB9\u548C API Key \u6CA1\u6709 TLS \u52A0\u5BC6\u3002",
    "input.agent.transferSend": "\u540C\u610F\u5E76\u53D1\u9001",
    "input.agent.err.PROVIDER_CHANGED": "\u6A21\u578B\u670D\u52A1\u5730\u5740\u5DF2\u66F4\u6362\uFF0C\u8BF7\u786E\u8BA4\u65B0\u5730\u5740\u540E\u91CD\u8BD5\u3002",
    "input.agent.err.TRANSFER_NOT_CONFIRMED": "\u672A\u80FD\u4FDD\u5B58\u53D1\u9001\u786E\u8BA4\uFF0C\u8BF7\u91CD\u8BD5\u3002",
    "input.agent.model": "\u6A21\u578B",
    "input.agent.context": "\u4E0A\u4E0B\u6587\u5927\u5C0F",
    "input.agent.contextHint": "\u8F93\u5165\u4E0E\u8F93\u51FA\u5408\u8BA1\u9884\u7B97\uFF08token\uFF09",
    "input.agent.enginePreview": "\u6B64\u5904\u8BD5\u6253\u5C55\u793A\u8F93\u5165\u5B57\u6BCD/\u6570\u5B57\u6D41\uFF1B\u5019\u9009\u548C\u7EC4\u5408\u8BF7\u5B89\u88C5\u540E\u9A8C\u8BC1\u3002",
    "input.agent.maxOutput": "\u5355\u6B21\u8F93\u51FA\u4E0A\u9650",
    "input.agent.keyHint": "\u5DF2\u4FDD\u5B58\u7684\u5BC6\u94A5\u4F1A\u4EE5\u9996\u5C3E\u5404 4 \u4F4D\u9884\u586B\uFF1B\u6539\u52A8\u540E\u6309\u65B0\u5BC6\u94A5\u4FDD\u5B58",
    "input.agent.endpoint": "\u8BF7\u6C42\u5730\u5740\uFF1A{url}",
    "input.agent.keySaved": "\u5DF2\u4FDD\u5B58\u5BC6\u94A5\uFF1B\u7559\u7A7A\u4FDD\u6301\u4E0D\u53D8",
    "input.agent.saveProvider": "\u4FDD\u5B58",
    "input.agent.clearKey": "\u6E05\u9664\u5BC6\u94A5",
    "input.agent.saved": "\u6A21\u578B\u670D\u52A1\u5DF2\u4FDD\u5B58",
    "input.agent.providerDeleted": "\u670D\u52A1\u5546\u5DF2\u5220\u9664",
    "input.agent.chat": "\u5BF9\u8BDD",
    "input.agent.chatBadge": "\u8BBE\u8BA1",
    "input.agent.inputHint": "\u4F8B\u5982\uFF1A\u505A\u4E00\u4E2A\u201C\u8C22\u8C22/\u597D\u7684/\u6536\u5230\u201D\u4E09\u4E2A\u952E\u7684\u952E\u76D8",
    "input.agent.send": "\u53D1\u9001",
    "input.agent.cancel": "\u53D6\u6D88",
    "input.agent.thinking": "\u6B63\u5728\u751F\u6210\u2026",
    "input.agent.undo": "\u64A4\u9500",
    "input.agent.back": "\u8FD4\u56DE",
    "input.agent.model": "\u6A21\u578B",
    "input.agent.install": "\u5B89\u88C5",
    "input.agent.export": "\u5BFC\u51FA",
    "input.agent.preview": "\u9884\u89C8",
    "input.agent.trialHint": "\u8BD5\u6309\u7ED3\u679C\u663E\u793A\u5728\u8FD9\u91CC\uFF08\u53EA\u8BFB\uFF1B\u64CD\u4F5C\u4F1A\u4F5C\u4E3A\u53CD\u9988\u9644\u7ED9\u4E0B\u4E00\u8F6E\uFF09",
    "input.agent.rev": "v{rev}",
    "input.agent.failed": "\u53D1\u9001\u5931\u8D25\uFF1A{reason}",
    "input.agent.retry": "\u91CD\u8BD5",
    "input.agent.history": "\u7248\u672C\u5386\u53F2",
    "input.agent.historyHint": "\u6BCF\u6B21\u4FEE\u6539\u90FD\u4F1A\u81EA\u52A8\u7559\u4E00\u7248\uFF1B\u56DE\u9000\u4F1A\u628A\u5BF9\u8BDD\u9000\u56DE\u5230\u90A3\u4E00\u7248\uFF0C\u4E4B\u540E\u7684\u95EE\u7B54\u4F1A\u6536\u8D77\u3002",
    "input.agent.historyEmpty": "\u8FD8\u6CA1\u6709\u5386\u53F2\u7248\u672C",
    "input.agent.historyCurrent": "\u5F53\u524D",
    "input.agent.restore": "\u56DE\u9000",
    "input.agent.restoreConfirm": "\u56DE\u9000\u5230 v{rev}\uFF1F\u5BF9\u8BDD\u4F1A\u9000\u56DE\u5230\u8FD9\u4E00\u7248\uFF0C\u4E4B\u540E\u7684\u95EE\u7B54\u4F1A\u6536\u8D77\uFF0C\u88AB\u79FB\u9664\u7684\u7B2C\u4E00\u6761\u63D0\u95EE\u4F1A\u653E\u56DE\u8F93\u5165\u6846\u3002",
    "input.agent.restored": "\u5DF2\u56DE\u9000\u5230 v{rev}",
    "input.agent.applied": "\u5DF2\u5E94\u7528 {count} \u5904\u4FEE\u6539",
    "input.agent.sessionUnsaved": "\u952E\u76D8\u5DF2\u66F4\u65B0\uFF0C\u4F46\u5BF9\u8BDD\u5386\u53F2\u4FDD\u5B58\u5931\u8D25\uFF1B\u672C\u6B21\u56DE\u590D\u91CD\u542F\u540E\u53EF\u80FD\u770B\u4E0D\u5230\u3002",
    "input.agent.installed": "\u5DF2\u5B89\u88C5\u5230\u672C\u673A\uFF0C\u53EF\u5728\u952E\u76D8\u9009\u62E9\u91CC\u542F\u7528",
    "input.agent.exported": "\u5DF2\u5BFC\u51FA {name}",
    "input.agent.exporting": "\u6B63\u5728\u5BFC\u51FA\u2026",
    "input.agent.noProvider": "\u8BF7\u5148\u586B\u5199\u5E76\u4FDD\u5B58\u6A21\u578B\u670D\u52A1",
    "input.agent.emptyDraft": "\u8FD8\u6CA1\u6709\u952E\u76D8\u8349\u7A3F",
    "input.agent.tabChat": "\u5BF9\u8BDD",
    "input.agent.tabProvider": "\u6A21\u578B\u670D\u52A1",
    "input.agent.pickKeyboard": "\u9009\u62E9\u8981\u5B9A\u5236\u7684\u952E\u76D8",
    "input.agent.pickKeyboardHint": "\u6BCF\u5757\u952E\u76D8\u6709\u81EA\u5DF1\u7684\u8349\u7A3F\u3001\u5BF9\u8BDD\u548C\u64A4\u9500\u8BB0\u5F55\uFF1B\u5148\u9009\u4E00\u5757\uFF0C\u518D\u5F00\u59CB\u5B9A\u5236\u3002",
    "input.agent.newKeyboard": "\uFF0B \u65B0\u5EFA",
    "input.agent.createKeyboard": "\u65B0\u5EFA\u952E\u76D8",
    "input.agent.templateHint": "\u5148\u9009\u952E\u76D8\u7C7B\u578B\uFF0C\u518D\u9009\u57FA\u7840\u952E\u4F4D\u3002\u76F4\u51FA\uFF1A\u6309\u952E\u76F4\u63A5\u4E0A\u5C4F\u6587\u5B57\uFF1B\u5168\u62FC/\u53CC\u62FC\uFF1A\u6309\u952E\u51FA\u5B57\u6BCD\uFF0C\u518D\u4ECE\u5019\u9009\u91CC\u9009\u5B57\u3002",
    "input.agent.categoryDirect": "\u76F4\u51FA",
    "input.agent.categoryPinyin": "\u5168\u62FC",
    "input.agent.categoryDouble": "\u53CC\u62FC",
    "input.agent.templateBlank": "\u7A7A\u767D",
    "input.agent.templateBlankHint": "\u4ECE\u96F6\u5F00\u59CB\uFF0C\u81EA\u5DF1\u5B89\u6392\u6309\u952E\u52A8\u4F5C",
    "input.agent.templateT9": "T9 \u4E5D\u5BAB\u683C",
    "input.agent.templateT9Hint": "\u70B9\u6309\u51FA\u62FC\u97F3\uFF0C\u5019\u9009\u91CC\u9009\u5B57",
    "input.agent.templateQwerty": "26 \u952E",
    "input.agent.templateQwertyHint": "\u70B9\u6309\u5C0F\u5199\uFF0C\u4E0A\u6ED1\u5927\u5199",
    "input.agent.templatePinyin26": "26 \u952E",
    "input.agent.templatePinyin26Hint": "26 \u4E2A\u5B57\u6BCD\u952E\uFF0C\u5019\u9009\u7531\u5168\u62FC\u5F15\u64CE\u63D0\u4F9B",
    "input.agent.templatePinyin14": "14 \u952E",
    "input.agent.templatePinyin14Hint": "\u7D27\u51D1\u952E\u4F4D\uFF0C\u5019\u9009\u7531\u5168\u62FC\u5F15\u64CE\u63D0\u4F9B",
    "input.agent.templateDp26": "26 \u952E",
    "input.agent.templateDp26Hint": "\u6309\u5F53\u524D\u53CC\u62FC\u65B9\u6848\u51FA\u5019\u9009",
    "input.agent.templateDp14": "14 \u952E",
    "input.agent.templateDp14Hint": "\u7D27\u51D1\u952E\u4F4D\uFF0C\u6309\u5F53\u524D\u53CC\u62FC\u65B9\u6848\u51FA\u5019\u9009",
    "input.agent.name": "\u540D\u79F0",
    "input.agent.short": "\u7F29\u5199",
    "input.agent.shortHint": "\u663E\u793A\u5728\u5FEB\u6377\u5207\u6362\u952E\u4E0A\uFF0C\u6700\u591A 4 \u4E2A\u5B57\u7B26\uFF1B\u7559\u7A7A\u53D6\u540D\u79F0\u524D\u4E24\u5B57\u3002",
    "input.agent.shortBadge": "\u7F29\u5199 {short}",
    "input.agent.modelRemove": "\u5220\u9664",
    "input.agent.modelEmpty": "\u8FD8\u6CA1\u6709\u6A21\u578B\uFF0C\u70B9\u300C\u6DFB\u52A0\u6A21\u578B\u300D\u65B0\u589E\u4E00\u884C\u3002",
    "input.agent.keySavedPreview": "\u5BC6\u94A5\u5DF2\u4FDD\u5B58\uFF08\u8F93\u5165\u6846\u5185\u4E3A\u9996\u5C3E\u5404 4 \u4F4D\u7684\u63A9\u7801\uFF0C\u4FDD\u6301\u4E0D\u52A8\u5373\u4E0D\u4FEE\u6539\uFF09",
    "input.agent.modelRequired": "\u81F3\u5C11\u586B\u5199\u4E00\u4E2A\u6A21\u578B\u540D",
    "input.agent.providerNameRequired": "\u8BF7\u586B\u5199\u670D\u52A1\u5546\u540D\u79F0",
    "input.agent.keyIncomplete": "\u63A9\u7801\u4E0D\u662F\u5BC6\u94A5\uFF0C\u8BF7\u5B8C\u6574\u7C98\u8D34\u65B0\u7684 API Key",
    "input.agent.alertTestFailed": "\u8FDE\u63A5\u6D4B\u8BD5\u5931\u8D25\uFF1A{error}",
    "input.agent.err.BAD_CONTEXT": "\u4E0A\u4E0B\u6587\u5927\u5C0F\u5FC5\u987B\u5927\u4E8E 0",
    "input.agent.err.BAD_MAX_OUTPUT": "\u5355\u6B21\u8F93\u51FA\u4E0A\u9650\u5FC5\u987B\u5927\u4E8E 0 \u4E14\u5C0F\u4E8E\u4E0A\u4E0B\u6587\u5927\u5C0F",
    "input.agent.err.BAD_URL": "\u670D\u52A1\u5730\u5740\u5FC5\u987B\u662F HTTP \u6216 HTTPS \u6839\u8DEF\u5F84",
    "input.agent.err.BAD_MODEL": "\u6A21\u578B\u540D\u4E0D\u5408\u6CD5",
    "input.agent.err.BAD_KEY": "API \u5BC6\u94A5\u4E0D\u5408\u6CD5",
    "input.agent.err.BAD_PROTOCOL": "\u534F\u8BAE\u4E0D\u5408\u6CD5",
    "input.agent.err.KEY_REBIND": "\u670D\u52A1\u5730\u5740\u5DF2\u66F4\u6362\uFF0C\u8BF7\u91CD\u65B0\u8F93\u5165\u5BC6\u94A5",
    "input.agent.err.NO_KEY": "\u8FD8\u6CA1\u6709\u4FDD\u5B58 API \u5BC6\u94A5",
    "input.agent.err.AUTH": "\u670D\u52A1\u5546\u62D2\u7EDD\u4E86\u8FD9\u628A\u5BC6\u94A5\uFF08401/403\uFF09",
    "input.agent.err.NOT_FOUND": "\u6A21\u578B\u6216\u63A5\u53E3\u4E0D\u5B58\u5728\uFF08404\uFF09",
    "input.agent.err.RESPONSE_INVALID": "\u670D\u52A1\u8FD4\u56DE\u7684\u5185\u5BB9\u4E0D\u7B26\u5408\u6240\u9009\u534F\u8BAE",
    "input.agent.err.TIMEOUT": "\u8BF7\u6C42\u8D85\u65F6",
    "input.agent.err.NETWORK": "\u7F51\u7EDC\u8BF7\u6C42\u5931\u8D25",
    "input.agent.err.RATE_LIMIT": "\u670D\u52A1\u5546\u9650\u6D41\uFF08429\uFF09",
    "input.agent.err.CONTEXT_TOO_LONG": "\u4E0A\u4E0B\u6587\u8D85\u51FA\u6A21\u578B\u9650\u5236",
    "input.agent.err.TOOL_LOOP": "\u5DE5\u5177\u8C03\u7528\u6B21\u6570\u8FC7\u591A",
    "input.agent.err.LAYOUT_UNFINISHED": "\u5E03\u5C40\u4FEE\u6539\u672A\u901A\u8FC7\u68C0\u67E5\uFF0C\u5DF2\u4FDD\u7559\u539F\u8349\u7A3F",
    "input.agent.err.OUTPUT_TRUNCATED": "\u6A21\u578B\u56DE\u590D\u8FBE\u5230\u8F93\u51FA\u4E0A\u9650\uFF0C\u5DF2\u4FDD\u7559\u539F\u8349\u7A3F",
    "input.agent.err.SESSION_UNSAVED": "\u5BF9\u8BDD\u8FD8\u6CA1\u4FDD\u5B58\u6210\u529F\uFF0C\u8BF7\u91CD\u65B0\u6253\u5F00\u6B64\u952E\u76D8",
    "input.agent.err.HISTORY_UNAVAILABLE": "\u6B64\u65E7\u7248\u672C\u672A\u4FDD\u5B58\u5BF9\u8BDD\uFF0C\u65E0\u6CD5\u5B8C\u6574\u6062\u590D",
    "input.agent.err.NO_PROVIDER": "\u8FD8\u6CA1\u6709\u914D\u7F6E\u6A21\u578B\u670D\u52A1",
    "input.agent.err.PROVIDER_UNSAVED": "\u914D\u7F6E\u6CA1\u6709\u6210\u529F\u4FDD\u5B58",
    "input.agent.inputRequired": "\u8BF7\u5148\u8F93\u5165\u8981 AI \u600E\u4E48\u6539\u952E\u76D8",
    "input.agent.protocol": "\u534F\u8BAE",
    "input.agent.protocolHint": "OpenAI \u517C\u5BB9\u8D70 /chat/completions\uFF1BAnthropic \u8D70 /v1/messages\u3002",
    "input.agent.protocolOpenai": "OpenAI \u517C\u5BB9",
    "input.agent.protocolAnthropic": "Anthropic \u517C\u5BB9",
    "input.agent.interactionHint": "\u70B9\u51FB\u9884\u89C8\u91CC\u7684\u6309\u952E\u91C7\u96C6\u8BD5\u6309\u4E8B\u4EF6\uFF1B\u4E8B\u4EF6\u4F1A\u968F\u4E0B\u4E00\u8F6E\u53D1\u7ED9 AI\uFF0C\u4E5F\u53EF\u4EE5\u590D\u5236\u6216\u6E05\u7A7A\u3002",
    "input.agent.interactionEmpty": "\u8FD8\u6CA1\u6709\u91C7\u96C6\u5230\u8BD5\u6309\u4E8B\u4EF6\u3002",
    "input.agent.interactionCopy": "\u590D\u5236\u4E8B\u4EF6",
    "input.agent.interactionClear": "\u6E05\u7A7A\u4E8B\u4EF6",
    "input.agent.interactionCopied": "\u8BD5\u6309\u4E8B\u4EF6\u5DF2\u590D\u5236",
    "input.agent.interactionCleared": "\u8BD5\u6309\u4E8B\u4EF6\u5DF2\u6E05\u7A7A",
    "input.agent.createStart": "\u521B\u5EFA\u5E76\u5F00\u59CB\u5BF9\u8BDD",
    "input.agent.copyCurrent": "\u590D\u5236\u5F53\u524D\u952E\u76D8",
    "input.agent.copySuffix": "\u526F\u672C",
    "input.agent.duplicate": "\u590D\u5236",
    "input.agent.deleteDraft": "\u5220\u9664\u8349\u7A3F",
    "input.agent.deleteDraftConfirm": "\u5220\u9664\u952E\u76D8\u300C{name}\u300D\uFF1F\u5DF2\u5B89\u88C5\u5230\u672C\u673A\u7684\u952E\u76D8\u4F1A\u4FDD\u7559\u3002",
    "input.agent.noDrafts": "\u8FD8\u6CA1\u6709\u81EA\u5B9A\u4E49\u952E\u76D8\u3002\u70B9\u300C\u65B0\u5EFA\u300D\u4ECE\u7A7A\u767D\u6216\u6807\u51C6\u952E\u4F4D\u5F00\u59CB\u3002",
    "input.agent.untitled": "\u672A\u547D\u540D",
    "input.agent.updatedAt": "\u66F4\u65B0\u4E8E {time}",
    "input.agent.installedBadge": "\u5DF2\u5B89\u88C5",
    "input.agent.notInstalledBadge": "\u672A\u5B89\u88C5",
    "input.agent.openFailed": "\u6253\u5F00\u952E\u76D8\u5931\u8D25\uFF0C\u8BF7\u91CD\u8BD5",
    "input.agent.createFailed": "\u521B\u5EFA\u952E\u76D8\u5931\u8D25",
    "input.agent.created": "\u5DF2\u521B\u5EFA\u300C{name}\u300D\uFF0C\u5F00\u59CB\u63CF\u8FF0\u4F60\u60F3\u600E\u4E48\u6539",
    "input.agent.stopFirst": "\u6B63\u5728\u751F\u6210\uFF0C\u5148\u505C\u6B62\u518D\u5207\u6362\u952E\u76D8",
    "input.agent.summary": "\u8F83\u65E9\u5BF9\u8BDD\u5DF2\u6574\u7406\uFF08{count} \u6761\uFF09",
    "input.agent.toolCount": "\u5DE5\u5177\u8C03\u7528 {count} \u6B21",
    "input.agent.usage": "\u8F93\u5165 {input} / \u8F93\u51FA {output}",
    "input.agent.usageMissing": "\u53E6 {count} \u6B21\u672A\u62A5\u544A\u7528\u91CF",
    "input.agent.statsEmpty": "\u6682\u65E0\u5BF9\u8BDD\u7EDF\u8BA1",
    "input.agent.statsTurns": "\u7D2F\u8BA1 {count} \u8F6E",
    "input.agent.statsUsage": "\u8F93\u5165 {input} / \u8F93\u51FA {output}",
    "input.agent.statsUnavailable": "\u670D\u52A1\u672A\u8FD4\u56DE\u7528\u91CF",
    "input.agent.ms": "{n} \u6BEB\u79D2",
    "input.agent.seconds": "{n} \u79D2",
    "input.agent.waiting": "\u6B63\u5728\u7B49\u5F85\u6A21\u578B\u2026",
    "input.agent.phaseWaiting": "\u6B63\u5728\u7B49\u5F85\u6A21\u578B\u2026",
    "input.agent.phaseTool": "\u6B63\u5728\u4FEE\u6539\u952E\u4F4D\uFF08{tool}\uFF09\u2026",
    "input.agent.phaseReading": "\u6B63\u5728\u67E5\u9605\u952E\u76D8\u8D44\u6599\u2026",
    "input.agent.phaseRepair": "\u6B63\u5728\u4FEE\u6B63\u8F93\u51FA\u2026",
    "input.agent.toolRead": "\u8BFB\u53D6\u952E\u4F4D",
    "input.agent.toolReplace": "\u66FF\u6362\u5E03\u5C40",
    "input.agent.toolApply": "\u4FEE\u6539\u6309\u952E",
    "input.agent.stop": "\u505C\u6B62",
    "input.agent.stopped": "\u5DF2\u505C\u6B62\u672C\u8F6E\u751F\u6210",
    "input.agent.alreadyCommitted": "\u8FD9\u4E00\u8F6E\u5DF2\u5B8C\u6210\u5E76\u4FDD\u5B58\uFF0C\u65E0\u6CD5\u518D\u505C\u6B62",
    "input.agent.jumpLatest": "\u56DE\u5230\u6700\u65B0\u6D88\u606F",
    "input.agent.rename": "\u91CD\u547D\u540D",
    "input.agent.renameSave": "\u4FDD\u5B58\u540D\u79F0",
    "input.agent.renamed": "\u5DF2\u91CD\u547D\u540D\u4E3A\u300C{name}\u300D",
    "input.agent.compact": "\u6574\u7406\u4E0A\u4E0B\u6587",
    "input.agent.compacting": "\u6B63\u5728\u6574\u7406\u8F83\u65E9\u5BF9\u8BDD\u2026",
    "input.agent.compacted": "\u5DF2\u6574\u7406 {count} \u6761\u8F83\u65E9\u6D88\u606F",
    "input.agent.compactNothing": "\u6682\u65E0\u9700\u8981\u6574\u7406\u7684\u5BF9\u8BDD",
    "input.agent.preset": "\u670D\u52A1\u5546",
    "input.agent.presetHint": "\u9009\u62E9\u540E\u81EA\u52A8\u586B\u5165\u5730\u5740\u4E0E\u5E38\u7528\u6A21\u578B\uFF0C\u4ECD\u53EF\u624B\u52A8\u4FEE\u6539\u3002",
    "input.agent.presetCustom": "\u81EA\u5B9A\u4E49",
    "input.agent.modelHint": "\u6BCF\u884C\u4E00\u4E2A\u6A21\u578B\u540D\uFF0C\u53EF\u589E\u5220\uFF1B\u5BF9\u8BDD\u9875\u9876\u90E8\u5207\u6362\u5F53\u524D\u6A21\u578B\u3002",
    "input.agent.modelAdd": "\uFF0B \u65B0\u589E\u6A21\u578B",
    "input.agent.test": "\u6D4B\u8BD5\u8FDE\u63A5",
    "input.agent.testing": "\u6D4B\u8BD5\u4E2D\u2026",
    "input.agent.testOk": "{model} \u53EF\u54CD\u5E94 \xB7 {ms} \u6BEB\u79D2",
    "input.agent.testFailed": "\u6D4B\u8BD5\u5931\u8D25\uFF1A{code}",
    "input.agent.connStatus": "\u8FDE\u63A5\u72B6\u6001",
    "input.agent.statusUnconfigured": "\u5C1A\u672A\u914D\u7F6E\u6A21\u578B\u670D\u52A1\u3002",
    "input.agent.statusUsable": "\u5DF2\u4FDD\u5B58\u5BC6\u94A5\uFF0C\u7ED1\u5B9A {host}\u3002",
    "input.agent.statusRebind": "\u5730\u5740\u5DF2\u6362\u6210 {host}\uFF1B\u4FDD\u5B58\u524D\u5FC5\u987B\u91CD\u65B0\u8F93\u5165\u5BC6\u94A5\u3002",
    "input.agent.statusMissingKey": "\u672A\u4FDD\u5B58\u5BC6\u94A5\uFF08{host}\uFF09\u3002",
    "input.agent.keyRebind": "\u5730\u5740\u5DF2\u66F4\u6362\uFF0C\u8BF7\u91CD\u65B0\u8F93\u5165\u5BC6\u94A5",
    "input.agent.keyNeedsUrl": "\u8BF7\u5148\u586B\u5199\u670D\u52A1\u5730\u5740\uFF0C\u518D\u8F93\u5165\u5BC6\u94A5",
    "input.agent.noKey": "\u8BF7\u5148\u5728\u300C\u6A21\u578B\u670D\u52A1\u300D\u91CC\u4FDD\u5B58 API \u5BC6\u94A5",
    "input.agent.noSelection": "\u8BF7\u5148\u9009\u62E9\u8981\u5B9A\u5236\u7684\u952E\u76D8",
    "input.agent.clearKeyConfirm": "\u6E05\u9664\u5DF2\u4FDD\u5B58\u7684 API \u5BC6\u94A5\uFF1F",
    "input.keyboards.confirmTitle": "\u8BF7\u786E\u8BA4",
    "common.cancel": "\u53D6\u6D88",
    "common.confirm": "\u786E\u5B9A",
    "input.keyboards.installHint": "\u4ECE HTTPS \u94FE\u63A5\u6216\u672C\u5730 ZIP \u5B89\u88C5\u72EC\u7ACB\u952E\u76D8\u5305\uFF1B\u5B89\u88C5\u540E\u81EA\u52A8\u542F\u7528\uFF0C\u4E0D\u5207\u6362\u5F53\u524D\u952E\u76D8\u3002",
    "input.keyboards.installUrl": "\u4ECE\u94FE\u63A5\u5B89\u88C5",
    "input.keyboards.installUrlHint": "\u8BF7\u8F93\u5165\u4EE5 https:// \u5F00\u5934\u7684\u5305\u5730\u5740",
    "input.keyboards.installFile": "\u4ECE\u6587\u4EF6\u5B89\u88C5",
    "input.keyboards.chooseFile": "\u8BF7\u9009\u62E9\u952E\u76D8 ZIP \u5305",
    "input.keyboards.installing": "\u6B63\u5728\u4E0B\u8F7D\u5E76\u5B89\u88C5\u2026",
    "input.keyboards.installed": "\u952E\u76D8\u5DF2\u5B89\u88C5\u5E76\u542F\u7528",
    "input.keyboards.installFailed": "\u952E\u76D8\u5B89\u88C5\u5931\u8D25",
    "input.keyboards.signatureWarning": "\u7B7E\u540D\u6821\u9A8C\u5931\u8D25\u3002\u4ECD\u7136\u5B89\u88C5\uFF1F",
    "input.keyboards.overwrite": "\u8986\u76D6\u5B89\u88C5",
    "input.keyboards.overwriteConfirm": "\u952E\u76D8\u300C{name}\u300D\u5DF2\u5B89\u88C5\uFF08{oldVersion}\uFF09\u3002\u7528\u65B0\u5305\uFF08{newVersion}\uFF09\u8986\u76D6\uFF1F",
    "input.keyboards.sourceBundled": "\u968F\u5305",
    "input.keyboards.sourceExternal": "\u5916\u90E8",
    "input.keyboards.signed": "\u5DF2\u7B7E\u540D",
    "input.keyboards.sigInvalid": "\u7B7E\u540D\u5F02\u5E38",
    "input.keyboards.use": "\u8BBE\u4E3A\u5F53\u524D",
    "input.keyboards.current": "\u5F53\u524D",
    "input.keyboards.remove": "\u5220\u9664",
    "input.keyboards.removeConfirm": "\u5220\u9664\u952E\u76D8\u300C{name}\u300D\uFF1F",
    "input.keyboards.removed": "\u5DF2\u5220\u9664",
    "input.keyboards.switched": "\u5DF2\u5207\u6362\u5230 {name}",
    "input.keyboards.unavailable.hardware": "\u7269\u7406\u952E\u76D8\u63A5\u7BA1\u4E2D",
    "input.keyboards.unavailable.custom-base": "\u81EA\u5B9A\u4E49\u8BCD\u5E93\u4E0D\u517C\u5BB9",
    "input.keyboards.unavailable.mode": "\u5F53\u524D\u7248\u672C\u4E0D\u652F\u6301\u8BE5\u6A21\u5F0F",
    "input.keyboards.unavailable.table": "\u4E0E\u5F53\u524D\u8BCD\u5E93\u7248\u672C\u4E0D\u5339\u914D\uFF0C\u8BF7\u91CD\u88C5\u8BE5\u952E\u76D8",
    "input.keyboards.unavailable.engine-data": "\u5F15\u64CE\u6570\u636E\u5C1A\u672A\u5C31\u7EEA",
    "input.keyboards.unavailable.default": "\u5F53\u524D\u4E0D\u53EF\u7528",
    "input.double.ziranma": "\u81EA\u7136\u7801",
    "input.double.flypy": "\u5C0F\u9E64\u53CC\u62FC",
    "input.double.sogou": "\u641C\u72D7 / \u5FAE\u8F6F\u53CC\u62FC",
    "input.double.ziguang": "\u7D2B\u5149\u53CC\u62FC",
    "input.double.note.ziranma": "\u58F0\u6BCD\u4E0E\u5168\u62FC\u76F8\u540C\uFF08zh=V\u3001ch=I\u3001sh=U \u9664\u5916\uFF09\u3002\u96F6\u58F0\u6BCD\uFF08a/e \u5F00\u5934\uFF09\u76F4\u63A5\u6253\u5168\u62FC\uFF1A\u554A=aa\u3001\u7231=ai\u3001\u5B89=an\u3001\u6069=en\u3001\u4E8C=er\u3002",
    "input.double.note.flypy": "\u58F0\u6BCD\u4E0E\u5168\u62FC\u76F8\u540C\uFF08zh=V\u3001ch=I\u3001sh=U \u9664\u5916\uFF09\u3002\u96F6\u58F0\u6BCD\uFF08a/e/o \u5F00\u5934\uFF09\u53CC\u6253\u9996\u5B57\u6BCD\uFF0C\u4E5F\u53EF\u6253\u5168\u62FC\uFF1A\u554A=aa\u3001\u7231=ai\u3001\u6069=ef\u3001\u4E8C=er\u3002",
    "input.double.note.sogou": "\u58F0\u6BCD\u4E0E\u5168\u62FC\u76F8\u540C\uFF08zh=V\u3001ch=I\u3001sh=U \u9664\u5916\uFF09\uFF1Bing \u5728\u300C;\u300D\u952E\uFF08\u952E\u76D8\u4E0A\u5373\u5206\u8BCD\u952E\u4F4D\u7F6E\uFF09\uFF0C\xFC \u5728 Y\u3002\u96F6\u58F0\u6BCD\u56FA\u5B9A\u5148\u6253 O\uFF1A\u554A=oa\u3001\u7231=ol\u3001\u5B89=oj\u3001\u6069=of\u3001\u4E8C=or\u3002\u641C\u72D7\u4E0E\u5FAE\u8F6F\u53CC\u62FC\u952E\u4F4D\u5B8C\u5168\u4E00\u81F4\uFF0C\u7528\u5FAE\u8F6F\u53CC\u62FC\u4E60\u60EF\u7684\u9009\u8FD9\u9879\u5373\u53EF\u3002",
    "input.double.note.ziguang": "\u7D2B\u5149\u534E\u5B87\u62FC\u97F3\u7684\u53CC\u62FC\u952E\u4F4D\u3002zh=U\u3001ch=A\u3001sh=I\uFF1Bing \u5728\u300C;\u300D\u952E\uFF0C\xFC \u5728 V\uFF08ju/qu/xu \u4E5F\u53EF\u7528 v \u952E\uFF09\u3002\u96F6\u58F0\u6BCD\u56FA\u5B9A\u5148\u6253 O\uFF1A\u554A=oa\u3001\u7231=op\u3001\u5B89=or\u3002",
    "input.double.mapCaption": "\u97F5\u6BCD\u952E\u4F4D\u56FE\uFF08\u952E\u540D\u4E0B\u65B9\u4E3A\u8BE5\u952E\u97F5\u6BCD\uFF0C\u53F3\u4E0B\u4E3A\u53CC\u58F0\u6BCD\uFF09",
    "input.custom.title": "\u5B9A\u5236\u6309\u952E",
    "input.custom.badge": "\u9AD8\u7EA7",
    "input.custom.enabled": "\u542F\u7528\u7B26\u53F7\u9875\u5B9A\u5236",
    "input.custom.jsonLabel": '\u5B9A\u5236 JSON\uFF08{"version":1,"rows":[[{"t":"\u952E\u9762","tap":"\u70B9\u51FB\u8F93\u51FA","note":"\u5907\u6CE8"}]]}\uFF09',
    "input.custom.jsonPlaceholder": "\u7C98\u8D34\u5B9A\u5236 JSON",
    "input.custom.note": "\u4FDD\u5B58\u5728\u672C\u673A\uFF0C\u952E\u76D8\u4E0B\u6B21\u8F7D\u5165\u65F6\u751F\u6548\u3002",
    "input.custom.manage": "\u7BA1\u7406\u5B9A\u5236\u6309\u952E",
    "input.custom.badjson": "JSON \u65E0\u6548\uFF0C\u8BF7\u68C0\u67E5\u683C\u5F0F\uFF08version/rows\uFF09",
    "page.customkeys": "\u5B9A\u5236\u6309\u952E",
    "ck.status.title": "\u5B9A\u5236\u6309\u952E",
    "ck.openEditor": "\u6253\u5F00\u7F16\u8F91\u5668",
    "ck.openEditor.hint": "\u70B9\u9009\u521B\u5EFA\u6309\u952E\uFF0C\u4E0D\u7528\u5199\u4EE3\u7801",
    "ck.json.title": "\u9AD8\u7EA7",
    "ck.json.hint": "\u7F16\u8F91\u5668\u591F\u7528\u7684\u65E5\u5E38\u4E0D\u9700\u8981\u52A8\u8FD9\u91CC\uFF1B\u6279\u91CF\u5BFC\u5165/\u5BFC\u51FA\u6216\u9AD8\u7EA7\u73A9\u6CD5\u53EF\u76F4\u63A5\u7C98\u8D34 JSON\u3002",
    "ck.rows.title": "\u6309\u952E\uFF1A\u70B9\u6309\u4FEE\u6539\uFF0C\u957F\u6309\u53EF\u79FB\u52A8/\u5220\u9664",
    "ck.quick.title": "\u5E38\u7528\u952E\uFF0C\u4E00\u952E\u52A0",
    "ck.quick.title.hint": "\u70B9\u6309\u952E\u6539\u5185\u5BB9\uFF0C\u957F\u6309\u8C03\u6574\u4F4D\u7F6E\uFF1B\u70B9\u300C\uFF0B\u300D\u6DFB\u52A0\u65B0\u6309\u952E\u3002",
    "ck.edit.title": "\u7F16\u8F91\u6309\u952E",
    "ck.apply": "\u786E\u5B9A",
    "ck.save": "\u4FDD\u5B58",
    "ck.add": "\uFF0B",
    "ck.f.t": "\u952E\u9762\u6587\u6848",
    "ck.f.t.hint": "\u6309\u94AE\u4E0A\u663E\u793A\u7684\u5B57",
    "ck.f.action": "\u70B9\u51FB\u8F93\u51FA",
    "ck.f.mode": "\u7C7B\u578B",
    "ck.f.mode.text": "\u6587\u672C",
    "ck.f.mode.single": "\u6309\u952E",
    "ck.f.mode.combo": "\u7EC4\u5408",
    "ck.f.mode.advanced": "\u9AD8\u7EA7",
    "ck.f.mode.open": "\u6253\u5F00",
    "ck.f.mode.setting": "\u8BBE\u7F6E",
    "ck.f.mode.panel": "\u9762\u677F",
    "ck.f.kind": "\u7C7B\u578B",
    "ck.lang.title": "\u8BED\u8A00\u952E\u76D8",
    "ck.t9.title": "\u952E\u76D8\u7B26\u53F7\u680F",
    "ck.t9.entryT9": "T9 \u4E5D\u5BAB\u683C\u7B26\u53F7\u680F",
    "ck.t9.entryStroke": "\u7B14\u753B\u952E\u76D8\u7B26\u53F7\u680F",
    "ck.t9.entryInk": "\u624B\u5199\u952E\u76D8\u7B26\u53F7\u680F",
    "ck.t9.entryNumpad": "\u6570\u5B57\u4E5D\u5BAB\u683C\u7B26\u53F7\u680F",
    "ck.t9.pageTitleT9": "T9 \u7B26\u53F7\u680F",
    "ck.t9.pageTitleStroke": "\u7B14\u753B\u7B26\u53F7\u680F",
    "ck.t9.pageTitleInk": "\u624B\u5199\u7B26\u53F7\u680F",
    "ck.t9.pageTitleNumpad": "\u6570\u5B57\u4E5D\u5BAB\u683C\u7B26\u53F7\u680F",
    "ck.t9.hintT9": "\u4E5D\u5BAB\u683C\u952E\u76D8\u7A7A\u95F2\u65F6\u5DE6\u5217\u7684\u5E38\u7528\u7B26\u53F7\uFF0C\u62D6\u52A8 \u2261 \u8C03\u6574\u987A\u5E8F\uFF0C\u70B9 \u2715 \u5220\u9664\uFF1B\u6253\u5B57\u4E2D\u8BE5\u5217\u4E34\u65F6\u663E\u793A\u62FC\u97F3\u97F3\u8282\uFF0C\u4E0E\u7B26\u53F7\u680F\u4E92\u4E0D\u5F71\u54CD\u3002",
    "ck.t9.hintStroke": "\u7B14\u753B\u952E\u76D8\u5DE6\u5217\u7684\u5E38\u7528\u7B26\u53F7\uFF0C\u62D6\u52A8 \u2261 \u8C03\u6574\u987A\u5E8F\uFF0C\u70B9 \u2715 \u5220\u9664\u3002",
    "ck.t9.hintInk": "\u624B\u5199\u952E\u76D8\u53F3\u4FA7\u6EDA\u52A8\u7B26\u53F7\u5217\uFF0C\u62D6\u52A8 \u2261 \u8C03\u6574\u987A\u5E8F\uFF0C\u70B9 \u2715 \u5220\u9664\u3002",
    "ck.t9.hintNumpad": "\u6570\u5B57\u4E5D\u5BAB\u683C\uFF08\u957F\u6309 123 \u8FDB\u5165\uFF09\u5DE6\u4FA7\u7B26\u53F7\u5217\uFF0C\u62D6\u52A8 \u2261 \u8C03\u6574\u987A\u5E8F\uFF0C\u70B9 \u2715 \u5220\u9664\u3002",
    "ck.t9.drag": "\u62D6\u52A8\u6392\u5E8F",
    "ck.t9.resetConfirm": "\u6062\u590D\u6B64\u7B26\u53F7\u680F\u7684\u9ED8\u8BA4\u5185\u5BB9\u548C\u987A\u5E8F\uFF1F",
    "ck.t9.lastOne": "\u81F3\u5C11\u4FDD\u7559\u4E00\u4E2A\u7B26\u53F7",
    "ck.t9.resetOne": "\u6062\u590D\u9ED8\u8BA4",
    "ck.t9.addLabel": "\u6DFB\u52A0\u7B26\u53F7",
    "ck.t9.addPlaceholder": "\u7B26\u53F7",
    "ck.t9.addBtn": "\u6DFB\u52A0",
    "ck.t9.limitHint": "\u6700\u591A 24 \u4E2A\u7B26\u53F7",
    "ck.t9.up": "\u4E0A\u79FB",
    "ck.t9.down": "\u4E0B\u79FB",
    "ck.t9.remove": "\u5220\u9664",
    "ck.t9.defaultSummary": "\u9ED8\u8BA4",
    "ck.t9.sameAsDefault": "\u4E0E\u9ED8\u8BA4\u76F8\u540C",
    "ck.lang.pinyin": "\u5168\u62FC\u952E\u76D8",
    "ck.lang.dp": "\u53CC\u62FC\u952E\u76D8",
    "ck.lang.flypy": "\u97F3\u5F62\u952E\u76D8",
    "ck.lang.hintShape": "\u70B9\u6309\u5B57\u6BCD\u7167\u5E38\u8F93\u5165\u5F62\u7801\u3002\u70B9\u9884\u89C8\u4E2D\u7684\u952E\uFF0C\u53EF\u7F16\u8F91\u89D2\u6807\u548C\u4E0A\u4E0B\u6ED1\u52A8\u4F5C\u3002",
    "ck.lang.english": "\u82F1\u6587\u952E\u76D8",
    "ck.lang.french": "\u6CD5\u8BED\u952E\u76D8",
    "ck.lang.russian": "\u4FC4\u8BED\u952E\u76D8",
    "ck.lang.t9": "\u4E5D\u5BAB\u683C\u952E\u76D8",
    "ck.lang.t9SymL": "\u5DE6\u7B26\u53F7",
    "ck.lang.t9SymR": "\u53F3\u7B26\u53F7",
    "ck.lang.slotTap": "\u5355\u51FB",
    "ck.lang.t9DefTap": "\u9ED8\u8BA4 \xB7 \u7B26\u53F7\u884C",
    "ck.lang.t9Def1Up": "\u9ED8\u8BA4 \xB7 \u5B57\u9762 1",
    "ck.lang.t9Def1Down": "\u9ED8\u8BA4 \xB7 \u65E0\u52A8\u4F5C",
    "ck.lang.t9DefUp": "\u9ED8\u8BA4 \xB7 \u5B57\u9762 {0}",
    "ck.lang.t9DefDown": "\u9ED8\u8BA4 \xB7 \u4E2D\u95F4\u5B57\u6BCD\uFF087/9 \u62C6\u9009\uFF09",
    "ck.lang.t9OneNote": "1 \u952E\u9ED8\u8BA4\u5355\u51FB = \u6253\u5F00\u897F\u6587/\u6280\u672F\u7B26\u53F7\u884C\uFF08@ # . * + - _ / =\uFF09\u3002",
    "ck.lang.hintT9": "\u70B9 1-9 \u952E\u5B9A\u5236\uFF1A1 \u952E\u7684\u5355\u51FB\u3001\u957F\u6309\u7B26\u53F7\u4E0E\u4E0A\u6ED1/\u4E0B\u6ED1\uFF1B\u5B57\u6BCD\u7EC4\u4E0E\u70B9\u6309\u6570\u5B57\u4E0D\u53D8\u3002",
    "ck.lang.hint2T9": "0/\u7A7A\u683C\u4E0E\u9000\u683C\u4E0D\u53EF\u5B9A\u5236\u3002",
    "ck.err.t9Syms": "\u5DE6\u53F3\u7B26\u53F7\u90FD\u5FC5\u586B\uFF081-3 \u4E2A\u5B57\u7B26\uFF09",
    "ck.lang.count": "\u5DF2\u5B9A\u5236 {count} \u952E",
    "ck.lang.default": "\u9ED8\u8BA4",
    "ck.lang.hint1": "\u70B9\u5B57\u6BCD\u952E / \u9017\u53F7\u53E5\u53F7\u952E\u5B9A\u5236\u89D2\u6807\u4E0E\u4E0A\u6ED1\u3001\u4E0B\u6ED1\uFF1B\u5E03\u5C40\u3001\u5355\u51FB\u4E0E\u957F\u6309\u4E0D\u53D8\u3002",
    "ck.lang.hint2": "\u5206\u8BCD / \u9000\u683C / 123 / \u4E2D\u82F1 / \u56DE\u8F66\u4E0D\u53EF\u5B9A\u5236\uFF1B\u7A7A\u683C\u957F\u6309\u6CBF\u7528\u300C\u957F\u6309\u7A7A\u683C\u52A8\u4F5C\u300D\uFF08\u8DE8\u952E\u76D8\u7EDF\u4E00\uFF09\u3002",
    "ck.lang.reset": "\u5168\u90E8\u6062\u590D",
    "ck.lang.resetDone": "\u5DF2\u6062\u590D\u9ED8\u8BA4\uFF08\u8BB0\u5F97\u4FDD\u5B58\uFF09",
    "ck.lang.editTitle": "\u7F16\u8F91\u952E {0}",
    "ck.lang.editKey": "\u5B9A\u5236\u952E {0}",
    "ck.lang.editPunct": "\u5B9A\u5236\u9017\u53F7\u952E",
    "ck.lang.lock": "\u8F93\u51FA\u5B57\u6BCD {0} \xB7 \u5355\u51FB\u4E0E\u957F\u6309\u56FA\u5B9A",
    "ck.lang.lockPunct": "\u8F93\u51FA\u9017\u53F7\uFF0C \xB7 \u5355\u51FB\u4E0E\u957F\u6309\u56FA\u5B9A",
    "ck.lang.alt": "\u89D2\u6807",
    "ck.lang.altPlaceholder": "\u9ED8\u8BA4\uFF1A{0}",
    "ck.lang.altAsUp": "\u4E0A\u6ED1\u76F4\u63A5\u8F93\u5165\u89D2\u6807\u5185\u5BB9",
    "ck.lang.slotUp": "\u2197 \u4E0A\u6ED1",
    "ck.lang.slotDown": "\u2198 \u4E0B\u6ED1",
    "ck.lang.defUp": "\u952E\u76D8\u9ED8\u8BA4 \xB7 \u5927\u5199 {0}",
    "ck.lang.defDown": "\u952E\u76D8\u9ED8\u8BA4 \xB7 \u89D2\u6807\u5B57\u7B26",
    "ck.lang.shiftKey": "\u5206\u8BCD",
    "ck.lang.cnEn": "\u4E2D/\u82F1",
    "ck.sym.title": "\u7B26\u53F7\u952E\u76D8",
    "ck.sym.entry": "\u300C\u5B9A\u5236\u300D\u7B26\u53F7\u9875",
    "ck.category.title": "\u7B26\u53F7\u5206\u7C7B",
    "ck.category.hint": "\u62D6\u52A8\u53F3\u4FA7\u624B\u67C4\u8C03\u6574\u987A\u5E8F\u3002\u9690\u85CF\u7684\u5206\u7C7B\u53EF\u4EE5\u91CD\u65B0\u663E\u793A\uFF0C\u5185\u7F6E\u7B26\u53F7\u53EF\u7F16\u8F91\u3001\u8FD8\u539F\u3002",
    "ck.category.add": "\u6DFB\u52A0\u5206\u7C7B",
    "ck.category.name": "\u5206\u7C7B\u540D\u79F0",
    "ck.category.values": "\u7B26\u53F7",
    "ck.category.valuesHint": "\u540C\u4E00\u884C\u7528\u7A7A\u683C\u5206\u9694\u6309\u952E\uFF0C\u6362\u884C\u4F1A\u5728\u952E\u76D8\u4E0A\u53E6\u8D77\u4E00\u884C\u3002\u6BCF\u884C\u6700\u591A 10 \u952E\u3002\u8FDE\u5728\u4E00\u8D77\u7684\u5B57\u7B26\u4F5C\u4E3A\u4E00\u4E2A\u952E\u3002",
    "ck.category.drag": "\u62D6\u52A8\u6392\u5E8F {name}",
    "ck.category.show": "\u663E\u793A",
    "ck.category.hide": "\u9690\u85CF",
    "ck.category.removeFromPanel": "\u4ECE\u9762\u677F\u79FB\u9664",
    "ck.category.restoreToPanel": "\u6062\u590D\u5230\u9762\u677F",
    "ck.category.edit": "\u7F16\u8F91",
    "ck.category.default": "\u6253\u5F00\u65F6\u663E\u793A",
    "ck.category.hidden": "{name}\uFF08\u5DF2\u9690\u85CF\uFF09",
    "ck.category.restoreConfirm": "\u6062\u590D\u300C{name}\u300D\u7684\u539F\u59CB\u952E\u4F4D\uFF1F",
    "ck.category.clearCustomConfirm": "\u6062\u590D\u300C\u5B9A\u5236\u300D\u7684\u539F\u59CB\u952E\u4F4D\u4F1A\u6E05\u7A7A\u8FD9\u4E2A\u5206\u7C7B\u7684\u6309\u952E\u3002",
    "ck.category.restoreSymbols": "\u6062\u590D\u539F\u59CB\u952E\u4F4D",
    "ck.category.delete": "\u5220\u9664\u5206\u7C7B",
    "ck.category.deleteTitle": "\u786E\u8BA4\u5220\u9664\u5206\u7C7B",
    "ck.category.deleteConfirm": "\u786E\u5B9A\u8981\u5220\u9664\u81EA\u5B9A\u4E49\u5206\u7C7B\u300C{name}\u300D\u5417\uFF1F\u5220\u9664\u540E\u5C06\u65E0\u6CD5\u6062\u590D\u3002",
    "ck.category.deleted": "\u5DF2\u5220\u9664",
    "ck.category.valuesZh": "\u4E2D\u6587\u7B26\u53F7",
    "ck.category.valuesEn": "\u82F1\u6587\u7B26\u53F7",
    "ck.category.nameRequired": "\u8BF7\u586B\u5199\u5206\u7C7B\u540D\u79F0\uFF08\u6700\u591A 18 \u4E2A\u5B57\u7B26\uFF09\u3002",
    "ck.category.restore": "\u6062\u590D\u9ED8\u8BA4\u6392\u5E8F\u548C\u663E\u793A",
    "ck.category.invalid": "\u6BCF\u7EC4\u586B\u5199 1\u2013{limit} \u4E2A\u6309\u952E\uFF0C\u6BCF\u884C\u6700\u591A 10 \u952E\uFF0C\u6BCF\u4E2A\u952E\u6700\u591A 24 \u4E2A\u5B57\u7B26\u3002",
    "ck.category.failed": "\u5206\u7C7B\u4FDD\u5B58\u5931\u8D25",
    "ck.category.saved": "\u5DF2\u4FDD\u5B58",
    "ck.category.common": "\u5E38\u7528",
    "ck.category.custom": "\u5B9A\u5236",
    "ck.category.recent": "\u6700\u8FD1",
    "ck.category.quote": "\u5F15\u53F7",
    "ck.category.money": "\u8D27\u5E01",
    "ck.category.math": "\u6570\u5B66",
    "ck.category.special": "\u7279\u6B8A",
    "ck.category.boxdraw": "\u5236\u8868",
    "ck.category.arrows": "\u65B9\u5411",
    "ck.category.num": "\u5E8F\u53F7",
    "ck.category.pinyin": "\u62FC\u97F3",
    "ck.category.hira": "\u5E73\u5047\u540D",
    "ck.category.kata": "\u7247\u5047\u540D",
    "ck.category.greek": "\u5E0C\u814A",
    "ck.sym.hint": "\u70B9\u6309\u4FEE\u6539\uFF0C\u957F\u6309\u79FB\u52A8/\u5220\u9664",
    "ck.sym.pageTitle": "\u300C\u5B9A\u5236\u300D\u7B26\u53F7\u9875",
    "ck.f.mode.def": "\u952E\u76D8\u9ED8\u8BA4",
    "ck.f.mode.none": "\u5173\u95ED",
    "ck.f.mode.op": "\u52A8\u4F5C",
    "ck.f.op": "\u52A8\u4F5C",
    "ck.op.undo": "\u64A4\u9500",
    "ck.op.redo": "\u91CD\u505A",
    "ck.op.cut": "\u526A\u5207",
    "ck.op.copy": "\u590D\u5236",
    "ck.op.paste": "\u7C98\u8D34",
    "ck.op.selectAll": "\u5168\u9009",
    "ck.op.share": "\u5206\u4EAB\u9009\u4E2D\u6587\u5B57",
    "ck.op.clear": "\u6E05\u7A7A\u7F16\u8F91\u6846",
    "ck.op.cursorLeft": "\u5149\u6807\u5DE6\u79FB\u4E00\u8BCD",
    "ck.op.cursorRight": "\u5149\u6807\u53F3\u79FB\u4E00\u8BCD",
    "ck.op.lineStart": "\u5230\u884C\u9996",
    "ck.op.lineEnd": "\u5230\u884C\u5C3E",
    "ck.spaceTitle": "\u957F\u6309\u7A7A\u683C\u52A8\u4F5C",
    "ck.space.edit": "\u7F16\u8F91\u52A8\u4F5C",
    "ck.space.hint": "\u957F\u6309\u7A7A\u683C\u89E6\u53D1\u8BE5\u52A8\u4F5C\uFF08350ms\uFF09\uFF1B\u8BED\u97F3\u8F93\u5165\u4E3A\u6309\u4F4F\u8BF4\u8BDD\uFF0C\u5176\u4F59\u52A8\u4F5C\u89E6\u53D1\u4E00\u6B21\u3002",
    "ck.space.face": "\u7A7A\u683C\u952E\u9762\u6587\u6848",
    "ck.space.faceHint": "\u663E\u793A\u5728\u7A7A\u683C\u952E\u4E0A\uFF08\u5982 \u{1F4CB} \u6216\u300C\u526A\u8D34\u677F\u300D\uFF0C\u6700\u591A 8 \u5B57\uFF09",
    "ck.f.panel.pick": "\u6253\u5F00\u54EA\u4E2A\u9762\u677F",
    "ck.f.text": "\u8981\u8F93\u5165\u7684\u6587\u672C\uFF0C\u5982 :w \u6216 me@example.com",
    "ck.f.mods": "\u4FEE\u9970\u952E",
    "ck.f.key": "\u6309\u952E",
    "ck.f.open.uri": "\u94FE\u63A5\u5730\u5740",
    "ck.f.setting.pick": "\u8981\u6253\u5F00\u7684\u8BBE\u7F6E\u9879",
    "ck.f.open.placeholder": "\u5982 doubao:// \u6216 https://fanyi.baidu.com",
    "ck.f.open.presets": "\u5E38\u7528\u9884\u8BBE",
    "ck.f.open.presetPick": "\u9009\u62E9\u5E38\u7528\u5E94\u7528\u2026",
    "ck.f.open.hint": "\u652F\u6301\u5E94\u7528\u4E13\u5C5E\u94FE\u63A5\uFF08\u9700\u5DF2\u5B89\u88C5\u8BE5\u5E94\u7528\uFF09\u6216\u7F51\u9875\u5730\u5740\uFF1B\u70B9\u51FB\u540E\u5207\u5230\u76EE\u6807\u5E94\u7528\u3001\u952E\u76D8\u6536\u8D77\u3002\u4E0D\u652F\u6301 intent:// \u7B49\u94FE\u63A5\uFF1B\u9700\u952E\u76D8 3.73.22+\uFF08App 1.3.4 \u540E\u968F\u70ED\u66F4/\u5347\u7EA7\u53EF\u7528\uFF09\u3002",
    "ck.f.dsl": "DSL\uFF08\u5982 [esc]ggVGD \u6216 [open:doubao://]\uFF09",
    "ck.help.aria": "DSL \u8BF4\u660E",
    "ck.help.dsl": "<b>\u70B9\u4E86\u8FD9\u9897\u952E\u4F1A\u53D1\u751F\u4EC0\u4E48\uFF0C\u6309\u987A\u5E8F\u5199\u4E0B\u6765\u5C31\u884C\uFF1A</b><br>\xB7 \u8981\u6253\u5B57\uFF0C\u76F4\u63A5\u5199\uFF1A<code>:w</code>\uFF08\u8F93\u5165 :w\uFF09\u3001<code>me@example.com</code>\uFF08\u8F93\u5165\u90AE\u7BB1\uFF09<br>\xB7 \u6309\u4E00\u4E2A\u952E\uFF0C\u5957\u4E0A\u65B9\u62EC\u53F7\uFF1A<code>[esc]</code>\uFF08Esc\uFF09\u3001<code>[f5]</code>\uFF08F5 \u5237\u65B0\uFF09\u3001<code>[backspace]</code>\uFF08\u9000\u683C\uFF09<br>\xB7 \u7EC4\u5408\u952E\uFF1A<code>[ctrl+s]</code>\uFF08\u4FDD\u5B58\uFF09\u3001<code>[alt+f4]</code>\uFF08\u5173\u7A97\u53E3\uFF09<br>\xB7 \u6253\u5F00\u5E94\u7528/\u7F51\u9875\uFF1A<code>[open:doubao://]</code>\uFF08\u8C46\u5305\uFF09\u3001<code>[open:https://fanyi.baidu.com]</code>\uFF08\u7F51\u9875\u7FFB\u8BD1\uFF09<br>\xB7 \u8FDE\u7740\u6765\uFF1A<code>[esc]ggVGD</code> = Vim \u5220\u9664\u5168\u6587\uFF08Esc\uFF0Cgg \u56DE\u5F00\u5934\uFF0CVG \u9009\u5230\u7ED3\u5C3E\uFF0CD \u5220\u9664\uFF09<br>\xB7 \u53EF\u7528\u7684\u952E\u540D\uFF1Aesc\u3001tab\u3001enter\u3001space\u3001backspace\u3001del\u3001left\u3001right\u3001up\u3001down\u3001home\u3001end\u3001pgup\u3001pgdn\u3001f1\uFF5Ef12\u3001\u5355\u5B57\u6BCD\u3001\u6570\u5B57\uFF1B\u7EC4\u5408\u952E\u7684\u4FEE\u9970\uFF1Actrl\u3001alt\u3001shift\u3001win\u3002",
    "ck.f.span": "\u5BBD\u5EA6",
    "ck.f.color": "\u989C\u8272",
    "ck.color.default": "\u9ED8\u8BA4",
    "ck.color.custom": "\u81EA\u5B9A\u4E49",
    "ck.color.hex": "\u8272\u53F7",
    "ck.color.hexLabel": "\u952E\u5E3D\u8272\u53F7",
    "ck.color.hue": "\u8272\u8C03",
    "ck.color.sat": "\u9971\u548C\u5EA6",
    "ck.f.note": "\u5907\u6CE8",
    "ck.f.note.hint": "\u957F\u6309\u952E\u9762\u65F6\u663E\u793A",
    "ck.editBar.hint": "\u62D6\u52A8\u79FB\u52A8\uFF0C\u70B9x\u5220\u9664",
    "ck.editBar.done": "\u5B8C\u6210",
    "ck.common": "\u5E38\u7528",
    "ck.common.hint": "\u9009\u4E00\u9897\u76F4\u63A5\u586B\u597D\uFF0C\u6539\u6539\u5C31\u80FD\u7528",
    "ck.err.t": "\u952E\u9762\u4E0D\u80FD\u4E3A\u7A7A",
    "ck.err.tap": "\u70B9\u51FB\u8F93\u51FA\u4E0D\u80FD\u4E3A\u7A7A",
    "ck.err.open": "\u94FE\u63A5\u9700\u4E3A http(s) \u7F51\u9875\u5730\u5740\u6216\u5E94\u7528\u94FE\u63A5\uFF08\u5982 doubao://\uFF09\uFF0C\u4E14\u4E0D\u80FD\u542B\u7A7A\u683C",
    "ck.err.setting": "\u8BF7\u9009\u62E9\u8981\u6253\u5F00\u7684\u8BBE\u7F6E\u9879",
    "ck.err.panel": "\u9762\u677F\u76EE\u6807\u65E0\u6548",
    "ck.err.tapLong": "\u70B9\u51FB\u8F93\u51FA\u8D85\u8FC7 128 \u5B57\u7B26\uFF08\u94FE\u63A5\u592A\u957F\uFF09\uFF0C\u8BF7\u6362\u77ED\u94FE\u63A5",
    "ck.note.saved": "\u5DF2\u4FDD\u5B58\uFF0C\u952E\u76D8\u4E0B\u6B21\u8F7D\u5165\u65F6\u751F\u6548",
    "ck.note.deleted": "\u5DF2\u5220\u9664",
    "ck.row": "\u7B2C {n} \u884C",
    "ck.none": "\uFF08\u7A7A\u884C\uFF09",
    "ck.align.aria": "\u884C\u5BF9\u9F50",
    "ck.align.left": "\u5DE6",
    "ck.align.center": "\u4E2D",
    "ck.align.right": "\u53F3",
    "ck.dirty": "\u6709\u672A\u4FDD\u5B58\u7684\u4FEE\u6539",
    "ck.back.title": "\u6B63\u5728\u7F16\u8F91\u6309\u952E",
    "ck.back.text": "\u8FD8\u5728\u7F16\u8F91\u6A21\u5F0F\uFF08\u62D6\u52A8\u79FB\u52A8\u3001\u70B9x\u5220\u9664\uFF09\u3002\u653E\u5F03\u7F16\u8F91\u8FD8\u662F\u7EE7\u7EED\uFF1F",
    "ck.back.go": "\u653E\u5F03\u7F16\u8F91",
    "ck.back.stay": "\u7EE7\u7EED\u7F16\u8F91",
    "ck.del.title": "\u5220\u9664\u6309\u952E",
    "ck.del.confirm": "\u786E\u5B9A\u5220\u9664\u300C{t}\u300D\u5417\uFF1F",
    "ck.del.go": "\u5220\u9664",
    "ck.del.cancel": "\u53D6\u6D88",
    "ck.add.aria": "\u7B2C {n} \u884C\u6DFB\u52A0\u6309\u952E",
    "ck.newTitle": "\u65B0\u5EFA\u6309\u952E",
    "ck.cancel": "\u53D6\u6D88",
    "ck.confirmLeave": "\u6709\u672A\u4FDD\u5B58\u7684\u4FEE\u6539\uFF0C\u79BB\u5F00\u5C06\u4E22\u5931\u3002\u4ECD\u8981\u79BB\u5F00\u5417\uFF1F",
    "ck.confirmLeaveTitle": "\u672A\u4FDD\u5B58\u7684\u4FEE\u6539",
    "ck.leaveGo": "\u4E22\u5F03\u5E76\u79BB\u5F00",
    "ck.leaveStay": "\u7559\u4E0B",
    "input.keyboards.title": "\u952E\u76D8\u9009\u62E9",
    "input.keyboards.manage": "\u7BA1\u7406\u952E\u76D8\u4E0E\u5FEB\u6377\u5207\u6362",
    "input.keyboards.manageHint": "\u957F\u6309\u83DC\u5355\u5217\u51FA\u54EA\u4E9B\u952E\u76D8\u3001\u5FEB\u6377\u5207\u6362\u952E\u5728\u4E24\u4E2A\u952E\u76D8\u95F4\u5F80\u8FD4\u3002",
    "input.keyboards.badge": "\u83DC\u5355",
    "input.keyboards.enable": "\u957F\u6309\u83DC\u5355\u91CC\u5217\u51FA\u54EA\u4E9B\u952E\u76D8",
    "input.keyboards.hint": "\u52FE\u9009\u7684\u952E\u76D8\u51FA\u73B0\u5728\u957F\u6309\u5207\u6362\u952E\u7684\u83DC\u5355\u91CC\uFF0C\u884C\u5E8F\u5373\u83DC\u5355\u987A\u5E8F\uFF08\u7BAD\u5934\u8C03\u6574\uFF09\uFF1B\u4E0D\u52FE\u7684\u8FD8\u53EF\u4EE5\u5728\u83DC\u5355\u91CC\u4E34\u65F6\u52FE\u56DE\u6765\u3002\u6539\u52A8\u5373\u65F6\u751F\u6548\u3002",
    "input.keyboards.drag": "\u62D6\u52A8\u6392\u5E8F",
    "input.keyboards.moveUp": "\u4E0A\u79FB",
    "input.keyboards.moveDown": "\u4E0B\u79FB",
    "input.english.enable": "\u82F1\u6587\u8BCD\u76F4\u51FA",
    "input.english.hint": "\u62FC\u97F3\u7EC4\u5408\u91CC\u76F4\u63A5\u6572 github\u3001ios\u3001android \u8FD9\u7C7B\u82F1\u6587\u8BCD\u51FA\u5019\u9009\uFF0C\u4E0D\u7528\u5207\u82F1\u6587\u6A21\u5F0F\uFF1B\u5168\u62FC\u548C\u53CC\u62FC\u901A\u7528\u3002",
    "input.phrases.wxSlash": "\u4E07\u8C61 / \u952E\u529F\u80FD\u5F15\u5BFC",
    "input.phrases.wxSlashHint": "\u6362\u88C5\u4E07\u8C61\u62FC\u97F3\u65B9\u6848\u540E\uFF0C\u5F00\u542F\u53EF\u5728\u5168\u62FC/\u53CC\u62FC\u952E\u76D8\u7528 / \u8FDB\u5165\u7B26\u53F7\u5F15\u5BFC\uFF08\u5982 /sj \u51FA\u65F6\u95F4\u7C7B\u5B57\u7B26\u3001/rq \u51FA\u65E5\u671F\u7C7B\u5B57\u7B26\uFF0C\u6765\u81EA\u5185\u7F6E\u9759\u6001\u7B26\u53F7\u8868\uFF0C\u4E0D\u662F\u4E07\u8C61\u65B9\u6848\u7684\u52A8\u6001\u65F6\u95F4\uFF09\uFF1B\u97F3\u5F62\u3001\u4E5D\u5BAB\u3001\u624B\u5199\u3001\u82F1\u6587\u952E\u76D8\u4E0D\u652F\u6301\uFF0C/ \u5728\u8FD9\u4E9B\u952E\u76D8\u76F4\u63A5\u4E0A\u5C4F\uFF1B\u5173\u95ED\u5219 / \u76F4\u63A5\u4E0A\u5C4F\u3002",
    "input.keyboards.pairA": "\u5FEB\u6377\u5207\u6362 \xB7 \u7B2C\u4E00\u4E2A",
    "input.keyboards.pairB": "\u5FEB\u6377\u5207\u6362 \xB7 \u7B2C\u4E8C\u4E2A",
    "input.keyboards.pairHint": "\u70B9\u5207\u6362\u952E\u5728\u4E24\u4E2A\u952E\u76D8\u4E4B\u95F4\u5F80\u8FD4\uFF1B\u9009\u6700\u5E38\u7528\u7684\u4E24\u4E2A\u3002",
    "input.keyboards.saved": "\u5DF2\u4FDD\u5B58\uFF0C\u952E\u76D8\u5373\u65F6\u751F\u6548",
    "input.feel.bubbleLinger": "\u6C14\u6CE1\u505C\u7559\u65F6\u957F",
    "input.feel.bubbleLingerHint": "\u677E\u624B\u540E\u6C14\u6CE1\u591A\u505C\u7559\u4E00\u4F1A\u513F\u518D\u6D88\u5931\uFF0C\u770B\u5F97\u6E05\u6309\u4E86\u4EC0\u4E48\uFF1B0 \u4E3A\u7ACB\u5373\u6D88\u5931\u3002",
    "input.feel.toastMs": "\u63D0\u793A\u505C\u7559\u65F6\u957F",
    "input.feel.toastMsHint": "\u952E\u76D8\u4E0A\u7684\u63D0\u793A\u6761\uFF08\u5982\u300C\u5DF2\u64A4\u9500\u672C\u6B21\u542C\u5199\u300D\uFF09\u663E\u793A\u591A\u4E45\uFF0C300-10000 \u6BEB\u79D2\uFF0C\u9ED8\u8BA4 1600\uFF1B\u591A\u884C\u957F\u63D0\u793A\u4F1A\u9002\u5F53\u5EF6\u957F\uFF0C\u6700\u591A\u589E\u52A0 50%\u3002",
    "search.placeholder": "\u641C\u7D22\u8BBE\u7F6E\uFF1A\u9AD8\u5EA6\u3001\u6C14\u6CE1\u3001\u53CC\u62FC\u3001\u8BCD\u5E93\u2026",
    "search.noResults": "\u6CA1\u6709\u5339\u914D\u7684\u8BBE\u7F6E\u9879",
    "action.saveCustom": "\u4FDD\u5B58\u5B9A\u5236",
    "action.insertTemplate": "\u63D2\u5165\u5B9E\u7528\u6A21\u677F",
    "action.insertTemplateDev": "\u5F00\u53D1\u8005\u6A21\u677F",
    "action.viewDocs": "\u67E5\u770B\u8BF4\u660E",
    "voice.models.title": "\u9EA6\u514B\u98CE\u4E0E\u8BED\u97F3\u6A21\u578B",
    "voice.models.badge": "\u8BED\u97F3",
    "voice.backend.label": "\u6A21\u578B\u6765\u6E90",
    "voice.backend.auto": "\u5B89\u88C5\u5305\u4F18\u5148",
    "voice.backend.remote": "\u4F7F\u7528\u4E0B\u8F7D\u6A21\u578B",
    "voice.backend.hint": "\u5207\u6362\u540E\u4E0B\u6B21\u5F55\u97F3\u751F\u6548\u3002\u9009\u62E9\u4E0B\u8F7D\u6A21\u578B\u540E\uFF0C\u8BF7\u5728\u4E0B\u65B9\u8865\u9F50\u6240\u9700\u6A21\u578B\u518D\u5F55\u97F3\u3002",
    "japanese.source": "\u4E0B\u8F7D\u6E90",
    "voice.downloadSource.label": "\u6A21\u578B\u4E0B\u8F7D\u6E90",
    "voice.downloadSource.pick": "\u70B9\u9009\u9879\u5373\u4FDD\u5B58\uFF1B\u300C\u6D4B\u901F\u300D\u6BD4\u8F83\u5404\u6E90\u5EF6\u8FDF",
    "voice.downloadSource.speedTest": "\u6D4B\u901F",
    "voice.downloadSource.testing": "\u6D4B\u901F\u4E2D\u2026",
    "voice.downloadSource.gitee": "Gitee \u955C\u50CF",
    "voice.tiny.size": "\u4E0B\u8F7D {download}\uFF0C\u5B89\u88C5\u540E\u5360\u7528 {installed}",
    "voice.tiny.language": "\u8BC6\u522B\u8BED\u8A00",
    "voice.tiny.pc": "\u7528\u7535\u8111\u4E0B\u8F7D",
    "voice.tiny.help": "\u590D\u5236\u4EFB\u4E00\u94FE\u63A5\u5230\u7535\u8111\u6D4F\u89C8\u5668\u4E0B\u8F7D\uFF0C\u5C06 .tzf.gz \u539F\u6587\u4EF6\u4F20\u5230\u624B\u673A\uFF0C\u5728\u4E0B\u65B9\u6A21\u578B\u7BA1\u7406\u4E2D\u5BFC\u5165\uFF0C\u65E0\u9700\u89E3\u538B\u3002",
    "voice.tiny.hint": "\u6BCF\u6B21\u9009\u4E00\u79CD\u8BED\u8A00\uFF0C\u6A21\u578B\u6309\u9700\u4E0B\u8F7D\u3002\u9ED8\u8BA4\u4EC5\u6574\u53E5\u8BC6\u522B\u3002",
    "voice.tiny.streaming": "\u6D41\u5F0F\u8BC6\u522B",
    "voice.tiny.streamingHint": "\u5173\u95ED\u65F6\u5728\u65AD\u53E5\u6216\u677E\u624B\u540E\u51FA\u5B57\u3002\u5F00\u542F\u540E\u8FB9\u8BF4\u8FB9\u9884\u89C8\uFF0C\u518D\u7528\u6574\u53E5\u7ED3\u679C\u4FEE\u6B63\u3002",
    "voice.tiny.copy": "\u590D\u5236 {name} \u94FE\u63A5",
    "voice.downloadSource.modelscope": "ModelScope",
    "voice.downloadSource.huggingface": "Hugging Face",
    "voice.downloadSource.github": "GitHub \u76F4\u8FDE",
    "voice.downloadSource.ghproxy": "GitHub\uFF08gh-proxy \u52A0\u901F\uFF09",
    "voice.downloadSource.fastest": "\u6700\u5FEB \u2713",
    "voice.downloadSource.unavailable": "\u4E0D\u53EF\u7528",
    "voice.downloadSource.custom": "\u81EA\u5B9A\u4E49\u6E90",
    "voice.downloadSource.customPlaceholder": "\u4F8B\u5982\uFF1Ahttps://example.com/download/handwriting/\uFF08\u5355\u4E2A\u6A21\u578B\u7684\u9891\u9053\u76EE\u5F55\uFF09",
    "voice.downloadSource.save": "\u4FDD\u5B58\u81EA\u5B9A\u4E49\u6E90",
    "voice.downloadSource.hint": "\u81EA\u52A8\u63A2\u6D4B\u4F1A\u6BD4\u8F83\u5404\u6E90\u7684\u4E0B\u8F7D\u901F\u5EA6\u3002\u4E0B\u8F7D\u540E\u4F1A\u6821\u9A8C\u6587\u4EF6\u5B8C\u6574\u6027\u3002",
    "voice.holdSpace": "\u957F\u6309\u7A7A\u683C",
    "voice.holdSpaceHint": "\u957F\u6309\u7A7A\u683C\u952E\u89E6\u53D1\u7684\u52A8\u4F5C\uFF1B\u300C\u8BED\u97F3\u8F93\u5165\u300D\u663E\u793A\u9EA6\u514B\u98CE\uFF0C\u300C\u5173\u95ED\u300D\u5219\u957F\u6309\u65E0\u54CD\u5E94\u3002",
    "voice.hold.voice": "\u8BED\u97F3\u8F93\u5165",
    "voice.hold.clipboard": "\u526A\u8D34\u677F\u9762\u677F",
    // #65：旧文案「表情/常用面板」承诺了表情，但该面板只有常用语
    // ——表情改由独立的「表情面板」目标直达（[panel:emoji]）。
    "voice.hold.favorites": "\u5E38\u7528\u8BED\u9762\u677F",
    "voice.hold.emoji": "\u8868\u60C5\u9762\u677F",
    "voice.hold.edit": "\u5FEB\u6377\u7F16\u8F91\u9762\u677F",
    "voice.hold.control": "\u63A7\u5236\u952E\u5C42",
    "voice.hold.custom": "\u5B9A\u5236\u952E\u9762\u677F",
    "voice.hold.none": "\u5173\u95ED",
    "voice.mic.permission": "\u9EA6\u514B\u98CE\u6743\u9650",
    "voice.mic.hint": "\u8BED\u97F3\u8F93\u5165\u5FC5\u9700\uFF0C\u5168\u7A0B\u672C\u5730\u5904\u7406",
    "voice.mic.action": "\u53BB\u6388\u6743",
    "voice.models.note": "\u5B8C\u6574\u7248\u5185\u7F6E X-ASR 2026 \u6574\u53E5\u6A21\u578B\uFF0C\u6D41\u5F0F\u6A21\u578B\u6309\u9700\u4E0B\u8F7D\u3002\u7CBE\u7B80\u7248\u6309\u8BC6\u522B\u6A21\u5F0F\u4E0B\u8F7D\u6240\u9700\u6A21\u578B\uFF0C\u6807\u51C6\u7248\u5F15\u64CE\u53EF\u53E6\u884C\u4E0B\u8F7D\u3002",
    "voice.asr.title": "\u8BED\u97F3\u8BC6\u522B\u8BBE\u7F6E",
    "voice.asr.badge": "\u8BC6\u522B",
    "voice.asr.stripPeriod": "\u53BB\u6389\u53E5\u5C3E\u53E5\u53F7",
    "voice.asr.compactSingleLetters": "\u53BB\u6389\u5355\u4E2A\u82F1\u6587\u5B57\u6BCD\u65C1\u7684\u7A7A\u683C",
    "voice.asr.compactSingleLettersHint": "\u5B57\u6BCD\u7D27\u6328\u6C49\u5B57\u6216\u6570\u5B57\u65F6\u751F\u6548\uFF0C\u4F8B\u5982\u300C\u4E1C\u98CE\u8DEFA\u5E62\u300D\u548C\u300C123456X\u300D\u3002",
    "voice.asr.idleUnload": "\u7A7A\u95F2\u65F6\u91CA\u653E\u8BED\u97F3\u6A21\u578B",
    "voice.asr.idleUnloadHint": "\u9ED8\u8BA4\u5173\u95ED\uFF1B\u5F00\u542F\u540E\u7A7A\u95F2 5 \u5206\u949F\u91CA\u653E\uFF0C\u4E0B\u6B21\u8BED\u97F3\u9700\u8981\u91CD\u65B0\u52A0\u8F7D",
    "voice.asr.echoCancellation": "\u56DE\u58F0\u6D88\u9664\u4E0E\u964D\u566A",
    "voice.asr.echoCancellationHint": "\u9ED8\u8BA4\u5173\u95ED\uFF1B\u5F00\u542F\u540E\u4F7F\u7528\u901A\u8BDD\u901A\u9053\u5E76\u542F\u7528\u7CFB\u7EDF\u56DE\u58F0\u6D88\u9664\u4E0E\u964D\u566A\uFF0C\u9002\u5408\u5916\u653E\u97F3\u89C6\u9891\u65F6\u4F7F\u7528",
    "voice.asr.stripHint": "\u95EE\u53F7\u3001\u53F9\u53F7\u4FDD\u7559\uFF1B\u5173\u95ED\u540E\u4FDD\u7559\u6A21\u578B\u8F93\u51FA",
    "voice.asr.numItn": "\u6570\u5B57\u5199\u6210\u963F\u62C9\u4F2F\u6570\u5B57",
    "voice.asr.numItnHint": "\u6570\u91CF\u3001\u65E5\u671F\u3001\u91D1\u989D\u3001\u5C0F\u6570\u81EA\u52A8\u8F6C\u6362\uFF08\u4E09\u4E2A \u2192 3\u4E2A\uFF09\uFF1B\u9ED8\u8BA4\u5173\u95ED",
    "voice.asr.numItnForceAll": "\u5F3A\u5236\u5168\u90E8\u8F6C\u4E3A\u963F\u62C9\u4F2F\u6570\u5B57",
    "voice.asr.numItnForceAllHint": "\u9ED8\u8BA4\u5173\u95ED\uFF1B\u5F00\u542F\u540E\u8DF3\u8FC7\u667A\u80FD\u8BED\u5883\u4FDD\u7559\uFF0C\u6240\u6709\u4E2D\u6587\u6570\u5B57\u5747\u8F6C\u4E3A\u963F\u62C9\u4F2F\u6570\u5B57",
    "voice.asr.engine.label": "\u8BED\u97F3\u8BC6\u522B\u5F15\u64CE",
    "voice.asr.engine.default": "\u6807\u51C6\u5F15\u64CE",
    "voice.asr.engine.xasr": "X-ASR \u5F15\u64CE",
    "voice.asr.engine.hintDefault": "\u6807\u51C6\u5F15\u64CE\uFF1A\u6D41\u5F0F\u8BC6\u522B\u8FB9\u8BF4\u8FB9\u51FA\u5B57\uFF0C\u505C\u4E0B\u540E\u7528 Paraformer \u7EA0\u9519\u6574\u53E5\uFF0C\u518D\u8865\u6807\u70B9\u3002\u652F\u6301\u70ED\u8BCD\u3002",
    "voice.asr.engine.hintXasr": "X-ASR \u5F15\u64CE\uFF1A\u5F00\u6E90\u7684 X-ASR \u4E2D\u82F1\u53CC\u8BED\u6A21\u578B\uFF0C\u9ED8\u8BA4\u6D41\u5F0F\u9884\u89C8\u3001\u6574\u53E5\u5B9A\u7A3F\uFF0C\u4E5F\u53EF\u9009\u62E9\u53EA\u6D41\u5F0F\u6216\u53EA\u6574\u53E5\uFF1B\u6A21\u578B\u81EA\u5E26\u6807\u70B9\uFF0C\u65E0\u9700\u53E6\u8F7D\u6807\u70B9\u6A21\u578B\u3002\u652F\u6301\u70ED\u8BCD\uFF1B\u6570\u5B57\u70ED\u8BCD\u8BF7\u5199\u6210\u6C49\u5B57\u8BFB\u97F3\u3002",
    "voice.asr.engine.hintMissing": "X-ASR \u5F15\u64CE\u7684\u8BED\u97F3\u6A21\u578B\u5C1A\u672A\u4E0B\u8F7D\uFF0C\u5F53\u524D\u4ECD\u7528\u6807\u51C6\u5F15\u64CE\u3002\u8BF7\u5728\u4E0B\u65B9\u4E0B\u8F7D\u300CX-ASR \u5F15\u64CE\u8BED\u97F3\u6A21\u578B\u300D\u3002",
    "voice.asr.engine.hintLoadFailed": "X-ASR \u5F15\u64CE\u7684\u8BED\u97F3\u6A21\u578B\u4E0A\u6B21\u52A0\u8F7D\u5931\u8D25\uFF1B\u518D\u6B21\u52A0\u8F7D\u5931\u8D25\u65F6\u4F1A\u6539\u7528\u6807\u51C6\u5F15\u64CE\u3002\u53EF\u4EE5\u5220\u9664\u540E\u91CD\u65B0\u4E0B\u8F7D\uFF0C\u6216\u5207\u56DE\u6807\u51C6\u5F15\u64CE\u3002",
    "voice.asr.mode.label": "\u8BC6\u522B\u65B9\u5F0F",
    "voice.asr.mode.twoPass": "\u4E24\u6BB5\u5F0F",
    "voice.asr.mode.streamingOnly": "\u53EA\u6D41\u5F0F",
    "voice.asr.mode.finalOnly": "\u53EA\u6574\u53E5",
    "voice.asr.mode.hint": "\u4E24\u6BB5\u5F0F\u8FB9\u8BF4\u8FB9\u51FA\u5B57\uFF0C\u518D\u505A\u6574\u53E5\u7EA0\u9519\uFF1B\u53EA\u6D41\u5F0F\u4E0D\u52A0\u8F7D\u6574\u53E5\u548C\u6807\u70B9\u6A21\u578B\uFF1B\u53EA\u6574\u53E5\u4E0D\u52A0\u8F7D\u6D41\u5F0F\u6A21\u578B\uFF0C\u505C\u987F\u6216\u7ED3\u675F\u65F6\u51FA\u5B57\uFF0C\u957F\u5F55\u97F3\u81EA\u52A8\u5206\u6BB5\u3002\u5207\u6362\u540E\u6309\u9700\u4E0B\u8F7D\u3002",
    "voice.asr.lastEngine.never": "\u8FD8\u6CA1\u6709\u5F55\u8FC7\u97F3\u3002\u5207\u6362\u5F15\u64CE\u540E\u4E0B\u6B21\u5F55\u97F3\u751F\u6548\uFF1B\u5F15\u64CE\u5DF2\u5728\u5185\u5B58\u65F6\u76F4\u63A5\u5F00\u59CB\uFF0C\u4E0D\u4F1A\u91CD\u65B0\u52A0\u8F7D\u3002",
    "voice.asr.lastEngine.used": "\u4E0A\u6B21\u5F55\u97F3\u7528\u7684\u662F\uFF1A{engine}\uFF08{time}\uFF09\u3002\u5207\u6362\u5F15\u64CE\u540E\u4E0B\u6B21\u5F55\u97F3\u751F\u6548\uFF1B\u5F15\u64CE\u5DF2\u5728\u5185\u5B58\u65F6\u76F4\u63A5\u5F00\u59CB\uFF0C\u4E0D\u4F1A\u91CD\u65B0\u52A0\u8F7D\u3002",
    "voice.asr.hotwordsLabel": "\u70ED\u8BCD\uFF08\u4E00\u884C\u4E00\u4E2A\uFF0C\u53EF\u586B\u4E2D\u6587\u6216\u82F1\u6587\uFF1B\u8BC6\u522B\u4F18\u5148\u8003\u8651\u8FD9\u4E9B\u8BCD\uFF09",
    "voice.asr.hotwordsFinalOnly": "\u70ED\u8BCD\uFF08\u6807\u51C6\u5F15\u64CE\u7684\u53EA\u6574\u53E5\u6A21\u5F0F\u6682\u4E0D\u751F\u6548\uFF1B\u5DF2\u4FDD\u5B58\u7684\u70ED\u8BCD\u4F1A\u4FDD\u7559\uFF09",
    "voice.asr.hotwordsWeightHint": "\u67D0\u4E2A\u8BCD\u603B\u8BC6\u522B\u9519\uFF1F\u5728\u8BCD\u540E\u9762\u52A0\u300C:\u6570\u5B57\u300D\u52A0\u5927\u7EA0\u6B63\u529B\u5EA6\uFF0C\u5982 \u59DA\u7A0B:10\u3002\u8303\u56F4 1~20\uFF08\u6700\u591A\u4E00\u4F4D\u5C0F\u6570\uFF09\uFF0C\u4E0D\u586B\u7528\u9ED8\u8BA4\u529B\u5EA6\uFF1B\u6570\u5B57\u8FC7\u5927\u53EF\u80FD\u51FA\u73B0\u91CD\u590D\u8BCD\u6216\u8BEF\u8BC6\u522B\u5176\u4ED6\u8BCD\uFF0C\u8C03\u5C0F\u5373\u53EF\u3002",
    "voice.asr.hotwordsPlaceholder": "\u4F8B\u5982\uFF1A\n\u502A\u59AE\n\u59DA\u7A0B:10 \u2190 \u603B\u8BC6\u522B\u9519\u65F6\u52A0\u6743\u91CD\nGPU",
    "action.saveAsr": "\u4FDD\u5B58\u8BC6\u522B\u8BBE\u7F6E",
    "update.title": "\u952E\u76D8\u70ED\u66F4\u65B0",
    "update.badge": "\u66F4\u65B0",
    "update.note": "\u4EC5\u66FF\u6362 HTML/CSS/JS\uFF0C\u4E0D\u6D89\u53CA\u5F15\u64CE\u3001\u8BCD\u5178\u4E0E\u8BED\u97F3\u6A21\u578B\u3002",
    "update.sourceLabel": "\u66F4\u65B0\u6E90\u5730\u5740\uFF08metainfo.json\uFF09",
    "update.sourcePlaceholder": "https://example.com/feelime/metainfo.json",
    "update.autoCheck": "\u542F\u52A8\u65F6\u81EA\u52A8\u68C0\u67E5\u66F4\u65B0",
    "update.autoCheckHint": "\u6BCF\u5929\u6700\u591A\u68C0\u67E5\u4E00\u6B21\uFF1B\u6E05\u7A7A\u66F4\u65B0\u6E90\u540E\u81EA\u52A8\u68C0\u67E5\u505C\u7528",
    "update.urlLabel": "\u952E\u76D8\u5305\u5730\u5740\uFF08\u8054\u7F51\u4E0B\u8F7D\uFF09",
    "update.urlPlaceholder": "https://example.com/feelime-keyboard.zip",
    "action.checkUpdate": "\u68C0\u67E5\u66F4\u65B0",
    "action.install": "\u8054\u7F51\u4E0B\u8F7D\u5B89\u88C5",
    "action.importLocal": "\u4ECE\u672C\u5730 ZIP \u5BFC\u5165",
    "action.restore": "\u6062\u590D\u5185\u7F6E",
    "update.localHint": "\u4ECE\u672C\u5730 ZIP \u5BFC\u5165\u4E0D\u9700\u8981\u7F51\u7EDC\uFF0C\u4ECD\u4F1A\u6821\u9A8C\u7B7E\u540D\u548C\u517C\u5BB9\u6027\u3002",
    "update.unsigned": "\u26A0 \u672A\u7B7E\u540D\u952E\u76D8\u62E5\u6709 IME \u6743\u9650\uFF08\u4EC5\u9650\u8C03\u8BD5\u6784\u5EFA\uFF09",
    "update.sigConfirmed": "\u26A0 \u5F53\u524D\u952E\u76D8\uFF1A\u7B7E\u540D\u4E0D\u7B26\uFF08\u5DF2\u624B\u52A8\u786E\u8BA4\u5BFC\u5165\uFF09",
    "page.backup": "\u5907\u4EFD\u4E0E\u6062\u590D",
    "backup.title": "\u5907\u4EFD\u4E0E\u6062\u590D",
    "backup.badge": "\u5907\u4EFD",
    "backup.note": "\u628A\u8BBE\u7F6E\u3001\u5E38\u7528\u8BED\u3001\u81EA\u5B9A\u4E49\u952E\u4F4D\u4E0E\u8F93\u5165\u8BCD\u5E93\u6253\u5305\u6210\u4E00\u4E2A JSON \u6587\u4EF6\uFF0C\u65B9\u4FBF\u6362\u673A\u6216\u624B\u5DE5\u7F16\u8F91\u3002",
    "backup.export": "\u5BFC\u51FA\u6570\u636E",
    "backup.import": "\u5BFC\u5165\u6570\u636E",
    "backup.consent.title": "\u786E\u8BA4\u8986\u76D6",
    "backup.consent.badge": "\u8986\u76D6\u63D0\u793A",
    "backup.consent.message": "\u5BFC\u5165\u4F1A\u8986\u76D6\u5F53\u524D\u7684\u8BBE\u7F6E\u3001\u5E38\u7528\u8BED\u3001\u81EA\u5B9A\u4E49\u952E\u4F4D\u4E0E\u8BCD\u5E93\uFF0C\u4E14\u65E0\u6CD5\u64A4\u9500\u3002\u786E\u5B9A\u7EE7\u7EED\u5417\uFF1F",
    "backup.consent.cancel": "\u53D6\u6D88",
    "webdav.title": "\u4E91\u7AEF\u5907\u4EFD\uFF08WebDAV\uFF09",
    "webdav.note": "\u5907\u4EFD\u4E0A\u4F20\u5230\u4F60\u81EA\u5DF1\u7684 WebDAV \u7F51\u76D8\uFF08\u5982\u575A\u679C\u4E91\uFF09\u3002\u6BCF\u6B21\u5907\u4EFD\u90FD\u662F\u5E26\u65F6\u95F4\u6233\u7684\u65B0\u6587\u4EF6\uFF0C\u4E0D\u8986\u76D6\u5386\u53F2\uFF1B\u6062\u590D\u65F6\u4ECE\u5217\u8868\u91CC\u6311\u4E00\u4EFD\u4E0B\u8F7D\u3002\u51ED\u636E\u53EA\u4FDD\u5B58\u5728\u672C\u673A\uFF0C\u4E0D\u8FDB\u5907\u4EFD\u6587\u4EF6\u3002",
    "webdav.urlLabel": "\u670D\u52A1\u5668\u5730\u5740",
    "webdav.dirLabel": "\u5B50\u76EE\u5F55",
    "webdav.dir": "feelime-backup",
    "webdav.dirHint": "\u5907\u4EFD\u6587\u4EF6\u5B58\u653E\u5728\u670D\u52A1\u5668\u5730\u5740\u4E0B\u7684\u8FD9\u4E2A\u5B50\u76EE\u5F55\u91CC\u3002\u90E8\u5206\u670D\u52A1\u5546\uFF08\u5982\u575A\u679C\u4E91\uFF09\u4E0D\u652F\u6301\u628A\u6587\u4EF6\u76F4\u63A5\u5B58\u5230\u6839\u76EE\u5F55\uFF0C\u5EFA\u8BAE\u4FDD\u7559\u5B50\u76EE\u5F55\uFF1B\u7559\u7A7A\u5219\u5B58\u5230\u6839\u76EE\u5F55\u3002",
    "webdav.providerLabel": "\u670D\u52A1\u5546",
    "webdav.provider.jg": "\u575A\u679C\u4E91",
    "webdav.provider.inf": "InfiniCLOUD",
    "webdav.provider.nc": "Nextcloud / \u7FA4\u6656",
    "webdav.provider.custom": "\u81EA\u5B9A\u4E49\u2026",
    "webdav.url": "https://dav.jianguoyun.com/dav/feelime/",
    "webdav.userLabel": "\u7528\u6237\u540D",
    "webdav.user": "\u7528\u6237\u540D",
    "webdav.passLabel": "\u5E94\u7528\u5BC6\u7801",
    "webdav.pass": "\u5E94\u7528\u5BC6\u7801\uFF08\u4E0D\u662F\u767B\u5F55\u5BC6\u7801\uFF09",
    "webdav.save": "\u4FDD\u5B58\u5E76\u6D4B\u8BD5",
    "webdav.backup": "\u7ACB\u5373\u5907\u4EFD",
    "webdav.restoreBtn": "\u6062\u590D\u4E91\u7AEF\u5907\u4EFD",
    "webdav.backupModal.title": "\u5907\u4EFD\u5230\u4E91\u7AEF",
    "webdav.backupModal.hint": "\u8BBE\u7F6E\u3001\u5E38\u7528\u8BED\u548C\u7528\u6237\u8BCD\u5E93\u7B49\u5C06\u4E0A\u4F20\u5230\u4F60\u914D\u7F6E\u7684 WebDAV \u670D\u52A1\u5668\u3002\u5907\u4EFD\u7531\u8BE5\u670D\u52A1\u5668\u4FDD\u5B58\uFF0C\u53EF\u5728\u670D\u52A1\u5668\u4E0A\u5220\u9664\u3002",
    "webdav.backupModal.nameLabel": "\u5907\u4EFD\u6587\u4EF6\u540D",
    "webdav.backupModal.go": "\u5F00\u59CB\u5907\u4EFD",
    "webdav.backupModal.dup": "\u26A0 \u4E91\u7AEF\u5DF2\u6709\u540C\u540D\u6587\u4EF6\uFF0C\u4FDD\u5B58\u5C06\u8986\u76D6\u5B83",
    "webdav.backupModal.dupBtn": "\u8986\u76D6\u540C\u540D\u6587\u4EF6",
    "webdav.backupModal.unknownDup": "\u672A\u80FD\u6838\u5BF9\u4E91\u7AEF\u662F\u5426\u91CD\u540D\uFF1B\u82E5\u91CD\u540D\uFF0C\u4E0A\u4F20\u65F6\u4F1A\u88AB\u670D\u52A1\u5668\u62E6\u622A",
    "webdav.backupModal.sending": "\u4E0A\u4F20\u4E2D\u2026",
    "webdav.backupModal.badName": "\u6587\u4EF6\u540D\u9700\u4EE5 feelime-backup- \u5F00\u5934\u3001\u4EE5 .json \u7ED3\u5C3E\uFF0C\u4E14\u4E0D\u542B /\u3001\u7A7A\u683C\u6216 +",
    "webdav.restoreModal.title": "\u6062\u590D\u4E91\u7AEF\u5907\u4EFD",
    "webdav.restoreModal.back": "\u8FD4\u56DE",
    "webdav.empty": "\u4E91\u7AEF\u8FD8\u6CA1\u6709\u5907\u4EFD\u3002",
    "webdav.consent.title": "\u786E\u8BA4\u6062\u590D",
    "webdav.consent.message": "\u6062\u590D\u4F1A\u8986\u76D6\u5F53\u524D\u7684\u8BBE\u7F6E\u3001\u5E38\u7528\u8BED\u3001\u81EA\u5B9A\u4E49\u952E\u4F4D\u4E0E\u8BCD\u5E93\uFF0C\u4E14\u65E0\u6CD5\u64A4\u9500\u3002\u786E\u5B9A\u7EE7\u7EED\u5417\uFF1F",
    "webdav.consent.confirm": "\u6062\u590D\u8FD9\u4EFD\u5907\u4EFD",
    "webdav.note.testing": "\u8FDE\u63A5\u6D4B\u8BD5\u4E2D\u2026",
    "webdav.note.ok": "\u8FDE\u63A5\u6B63\u5E38",
    "webdav.note.backupOk": "\u5DF2\u5907\u4EFD\uFF1A{0}",
    "webdav.note.restoreOk": "\u5DF2\u6062\u590D\uFF1A{0}",
    "webdav.note.listing": "\u6B63\u5728\u62C9\u53D6\u4E91\u7AEF\u5217\u8868\u2026",
    "webdav.note.backing": "\u6B63\u5728\u5907\u4EFD\u2026",
    "webdav.note.restoring": "\u6B63\u5728\u4E0B\u8F7D\u5E76\u6062\u590D\u2026",
    "webdav.err.AUTH": "\u8BA4\u8BC1\u5931\u8D25\uFF1A\u7528\u6237\u540D\u6216\u5BC6\u7801\u4E0D\u5BF9",
    "webdav.err.NOT_FOUND": "\u5730\u5740\u4E0D\u5B58\u5728\uFF08\u68C0\u67E5\u8DEF\u5F84\uFF09",
    "webdav.err.NO_DAV": "\u8BE5\u5730\u5740\u4E0D\u652F\u6301 WebDAV",
    "webdav.err.EMPTY_URL": "\u5148\u586B\u670D\u52A1\u5668\u5730\u5740",
    "webdav.err.BAD_LIST": "\u65E0\u6CD5\u8BFB\u53D6 WebDAV \u76EE\u5F55\uFF0C\u8BF7\u68C0\u67E5\u670D\u52A1\u5668\u5730\u5740\u548C\u76EE\u5F55\u8BBE\u7F6E",
    "webdav.err.NETWORK": "\u7F51\u7EDC\u8FDE\u63A5\u5931\u8D25",
    "webdav.err.TOO_LARGE": "\u6587\u4EF6\u8D85\u51FA\u5927\u5C0F\u4E0A\u9650",
    "webdav.err.TOO_LONG": "\u8F93\u5165\u8FC7\u957F",
    "webdav.err.BAD_NAME": "\u5907\u4EFD\u540D\u4E0D\u5408\u6CD5",
    "webdav.err.CONFLICT": "\u4E91\u7AEF\u5DF2\u6709\u540C\u540D\u6587\u4EF6",
    "webdav.err.RESTORE_FAILED": "\u6062\u590D\u5931\u8D25\uFF1A\u5907\u4EFD\u5185\u5BB9\u672A\u901A\u8FC7\u6821\u9A8C",
    "webdav.err.INTERNAL": "\u5185\u90E8\u9519\u8BEF",
    "webdav.err.GENERIC": "\u64CD\u4F5C\u5931\u8D25",
    "webdav.size.kb": "{0} KB",
    "backup.consent.confirm": "\u9009\u62E9\u6587\u4EF6\u5BFC\u5165",
    "backup.done.export": "\u5DF2\u5BFC\u51FA\u5230\u6240\u9009\u4F4D\u7F6E\u3002",
    "backup.done.import": "\u5BFC\u5165\u5B8C\u6210\uFF0C\u6B63\u5728\u751F\u6548\u3002",
    "backup.failed.export": "\u5BFC\u51FA\u5931\u8D25",
    "backup.failed.import": "\u5BFC\u5165\u5931\u8D25",
    "backup.error.FORMAT": "\u6587\u4EF6\u4E0D\u662F\u6709\u6548\u7684 JSON\u3002",
    "backup.error.KIND": "\u8FD9\u4E0D\u662F Feelime \u5907\u4EFD\u6587\u4EF6\u3002",
    "backup.error.SCHEMA": "\u5907\u4EFD\u4E2D\u6709\u8BBE\u7F6E\u9879\u7684\u7C7B\u578B\u6216\u53D6\u503C\u65E0\u6548\u3002",
    "backup.error.STORES": "\u5907\u4EFD\u4E2D\u7684\u952E\u76D8\u8BBE\u7F6E\u683C\u5F0F\u6709\u8BEF\u3002",
    "backup.error.VERSION": "\u5907\u4EFD\u6587\u4EF6\u7248\u672C\u8F83\u65B0\uFF0C\u8BF7\u5148\u5347\u7EA7 Feelime\u3002",
    "backup.error.IO_ERROR": "\u8BFB\u53D6\u6216\u5199\u5165\u6587\u4EF6\u5931\u8D25\u3002",
    "backup.error.PATH": "\u5907\u4EFD\u91CC\u5305\u542B\u4E0D\u5B89\u5168\u7684\u8DEF\u5F84\uFF0C\u5DF2\u62D2\u7EDD\u3002",
    "backup.error.BASE64": "\u5907\u4EFD\u4E2D\u7684\u8BCD\u5E93\u6570\u636E\u635F\u574F\u3002",
    "kbSig.title": "\u952E\u76D8\u5305\u7B7E\u540D\u4E0D\u7B26",
    "kbSig.badge": "\u5B89\u5168\u63D0\u793A",
    "kbSig.message": "\u8FD9\u4E2A\u952E\u76D8\u5305\u7684\u7B7E\u540D\u4E0E\u5B98\u65B9\u53D1\u5E03\u5BC6\u94A5\u4E0D\u4E00\u81F4\uFF08\u53EF\u80FD\u662F\u81EA\u6539\u5305\u6216\u7B2C\u4E09\u65B9\u5305\uFF09\u3002\u4ECD\u8981\u5BFC\u5165\u5C06\u4EE5\u201C\u5DF2\u786E\u8BA4\u7B7E\u540D\u4E0D\u7B26\u201D\u7684\u72B6\u6001\u8FD0\u884C\uFF0C\u91CD\u542F\u540E\u4ECD\u751F\u6548\u3002",
    "kbSig.cancel": "\u53D6\u6D88",
    "kbSig.confirm": "\u4ECD\u8981\u5BFC\u5165",
    "about.versionTitle": "\u7248\u672C\u4FE1\u606F",
    "about.badge": "\u4FE1\u606F",
    "action.copyVersion": "\u590D\u5236\u7248\u672C\u4FE1\u606F",
    "action.appStore": "\u5728 Google Play \u67E5\u770B\u5E94\u7528",
    "action.githubRepo": "GitHub \u4ED3\u5E93",
    "action.githubIssues": "\u95EE\u9898\u53CD\u9988",
    "action.feishuGroup": "\u52A0\u5165\u98DE\u4E66\u4EA4\u6D41\u7FA4",
    "action.checkUpdate": "\u68C0\u67E5\u66F4\u65B0",
    "action.checkUpdatePlay": "\u53BB Google Play \u66F4\u65B0",
    "action.dlThin": "\u4E0B\u8F7D\u7CBE\u7B80\u7248",
    "action.dlFull": "\u4E0B\u8F7D\u5B8C\u6574\u7248",
    "update.checking": "\u6B63\u5728\u68C0\u67E5\u66F4\u65B0\u2026",
    "update.upToDate": "\u5DF2\u662F\u6700\u65B0\u7248\u672C\uFF08v{0}\uFF09",
    "update.available": "\u53D1\u73B0\u65B0\u7248\u672C v{0}\uFF08\u5F53\u524D v{1}\uFF09\uFF0C\u5EFA\u8BAE\u4E0B\u8F7D\uFF1A",
    "update.failed": "\u68C0\u67E5\u66F4\u65B0\u5931\u8D25\uFF0C\u8BF7\u7A0D\u540E\u518D\u8BD5\uFF08\u6216\u5230 GitHub Releases \u9875\u67E5\u770B\uFF09",
    "about.copyHint": "\u53CD\u9988\u95EE\u9898\u65F6\u76F4\u63A5\u7C98\u8D34\uFF1B\u590D\u5236\u5185\u5BB9\u6807\u8BB0\u4E3A\u654F\u611F\uFF0C\u4E0D\u4F1A\u8FDB\u5165\u952E\u76D8\u526A\u8D34\u677F\u5386\u53F2\u3002",
    "about.offlineHint": "\u65E5\u5E38\u8F93\u5165\u3001\u6587\u5B57\u5019\u9009\u4E0E\u8BED\u97F3\u8BC6\u522B\u5728\u672C\u673A\u5B8C\u6210\u3002\u4F7F\u7528 AI \u5B9A\u5236\u6216 WebDAV \u5907\u4EFD\u65F6\uFF0C\u76F8\u5173\u5185\u5BB9\u4F1A\u53D1\u5F80\u4F60\u9009\u62E9\u7684\u670D\u52A1\u3002",
    "about.privacyPolicy": "\u9690\u79C1\u653F\u7B56",
    "about.noticesTitle": "\u7B2C\u4E09\u65B9\u8BB8\u53EF\u4E0E\u7EC4\u4EF6\u8BF4\u660E",
    "about.legalBadge": "\u8BB8\u53EF",
    "about.expandNotices": "\u5C55\u5F00\u5B8C\u6574\u8BF4\u660E",
    "about.openLicenses": "\u5F00\u6E90\u8BB8\u53EF\u4E0E\u81F4\u8C22",
    "about.openLicensesHint": "\u7EC4\u4EF6\u6E05\u5355 \xB7 \u4E0A\u6E38\u94FE\u63A5 \xB7 \u5B8C\u6574\u8BF4\u660E",
    "page.licenses": "\u5F00\u6E90\u8BB8\u53EF\u4E0E\u81F4\u8C22",
    "nav.backAbout": "\u8FD4\u56DE\u5173\u4E8E",
    "licenses.self.title": "\u672C\u5E94\u7528\u8BB8\u53EF",
    "licenses.self.note": "Feelime \u6574\u4F53\u4EE5 GPL-3.0 \u63D0\u4F9B\uFF1A\u5185\u7F6E\u4E2D\u6587\u57FA\u5E95\u8BCD\u5E93\u6765\u81EA rime-frost\uFF08\u540C\u6837 GPL-3.0\uFF09\uFF0C\u5BF9\u5E94\u6E90\u7801\u5373\u5E94\u7528\u6E90\u7801\u4ED3\u5E93\u3002",
    "licenses.components.title": "\u81F4\u8C22\u7EC4\u4EF6",
    "licenses.components.badge": "\u5F00\u6E90",
    "licenses.thanks": "Feelime \u7AD9\u5728\u4EE5\u4E0B\u5F00\u6E90\u9879\u76EE\u7684\u80A9\u8180\u4E0A\uFF0C\u7279\u6B64\u81F4\u8C22\uFF1B\u70B9\u51FB\u94FE\u63A5\u53EF\u8DF3\u8F6C\u4E0A\u6E38\u3002",
    "licenses.full.title": "\u5B8C\u6574\u8BF4\u660E",
    "licenses.cmp.frost": "\u4E2D\u6587\u57FA\u5E95\u8BCD\u5E93\uFF08\u8BED\u6599\u8BCD\u9891\u91CD\u7EDF\uFF09",
    "licenses.cmp.librime": "\u4E2D\u6587\u8F93\u5165\u5F15\u64CE\uFF08\u5185\u5D4C Boost/OpenCC/marisa-trie \u7B49\uFF09",
    "licenses.cmp.rimedata": "Rime \u65B9\u6848\u4E0E\u6570\u636E\u6587\u4EF6",
    "licenses.cmp.sherpa": "\u79BB\u7EBF\u8BED\u97F3\u8BC6\u522B\u8FD0\u884C\u65F6\u4E0E\u6A21\u578B",
    "licenses.cmp.mozc": "\u65E5\u6587\u5F15\u64CE\uFF08Abseil/Protobuf/zlib \u7B49\u968F\u9644\uFF09",
    "licenses.cmp.hunspell": "\u62FC\u5199\u68C0\u67E5\uFF08\u6CD5/\u4FC4\u8BCD\u5178\u968F\u9644\uFF09",
    "licenses.cmp.okhttp": "\u6A21\u578B\u4E0B\u8F7D\u7F51\u7EDC\uFF08\u4EC5\u4E0B\u8F7D\u65F6\u8054\u7F51\uFF09",
    "licenses.cmp.othersName": "\u5176\u4F59\u5185\u5D4C\u4F9D\u8D56",
    "licenses.cmp.others": "Commons Compress\u3001yaml-cpp\u3001LevelDB\u3001RapidJSON \u7B49 \xB7 \u89C1\u4E0B\u65B9\u5B8C\u6574\u8BF4\u660E",
    "test.title": "\u8BD5\u8F93\u5165\u4E00\u6BB5\u6587\u5B57",
    "test.badge": "\u6D4B\u8BD5",
    "test.placeholder": "\u70B9\u8FD9\u91CC\u5524\u8D77 Feelime \u8BD5\u4E00\u8BD5",
    "test.note": "\u8F93\u5165\u5185\u5BB9\u53EA\u7559\u5728\u5F53\u524D\u7F16\u8F91\u6846\u4E2D\u3002",
    "model.builtIn": "\u5DF2\u968F\u5B89\u88C5\u5305\u63D0\u4F9B",
    "model.transferSize": "\u4E0B\u8F7D {download}\uFF08\u6574\u5305\u5305\u542B\u989D\u5916\u6587\u4EF6\uFF09\n\u5B89\u88C5\u540E\u5360\u7528 {installed}",
    "model.installed": "\u5DF2\u4E0B\u8F7D\uFF0C\u6821\u9A8C\u901A\u8FC7",
    "model.downloading": "\u4E0B\u8F7D\u4E2D {percent}%",
    "model.downloadingBytes": "\u4E0B\u8F7D\u4E2D {percent}%\uFF08{done} / {total}\uFF09",
    "model.broken": "\u6587\u4EF6\u5F02\u5E38\uFF0C\u8BF7\u91CD\u65B0\u4E0B\u8F7D",
    "model.missing": "\u672A\u4E0B\u8F7D\uFF08\u7EA6 {size}\uFF09",
    "model.download": "\u4E0B\u8F7D",
    "model.cancel": "\u53D6\u6D88",
    "model.remove": "\u5220\u9664",
    "model.redownload": "\u91CD\u65B0\u4E0B\u8F7D",
    "model.import": "\u5BFC\u5165\u6A21\u578B\u6587\u4EF6",
    "model.importOne": "\u5BFC\u5165\u5355\u4E2A\u6A21\u578B",
    "model.importing": "\u6B63\u5728\u8BFB\u53D6\u6A21\u578B\u6587\u4EF6\u2026",
    "model.memberDownloading": "\u4E0B\u8F7D\u4E2D\u2026",
    "model.partial": "\u90E8\u5206\u5C31\u7EEA\uFF08{ready}/{total}\uFF09",
    "model.memberError": "{name}\uFF1A{message}",
    "model.importValidating": "\u6B63\u5728\u9A8C\u8BC1\u6A21\u578B\u6587\u4EF6\u2026",
    "model.importInstalling": "\u6B63\u5728\u5B89\u88C5\u5DF2\u9A8C\u8BC1\u6A21\u578B\u2026",
    "model.importFormat": "\u4EC5\u652F\u6301\u4E0E\u5185\u7F6E\u6E05\u5355\u5BF9\u5E94\u7684\u5B98\u65B9\u6A21\u578B tar.bz2 \u6216 zip \u5F52\u6863\u3002",
    "model.title.streaming": "\u6D41\u5F0F\u8BED\u97F3\u8BC6\u522B\uFF08\u4E2D\u82F1\uFF09",
    "model.title.final": "\u6574\u53E5\u7EA0\u9519\u8BC6\u522B",
    "model.title.punctuation": "\u4E2D\u82F1\u6807\u70B9\u6062\u590D",
    "model.consent.title": "\u786E\u8BA4\u4E0B\u8F7D\u6D41\u91CF",
    "model.consent.badge": "\u6D41\u91CF\u63D0\u793A",
    "model.consent.message": "\u6A21\u578B\u201C{name}\u201D\u7EA6 {bytes}\uFF0C\u5F53\u524D\u7F51\u7EDC\u53EF\u80FD\u4EA7\u751F\u6D41\u91CF\u8D39\u7528\u3002\u662F\u5426\u7EE7\u7EED\uFF1F",
    "model.consent.cancel": "\u53D6\u6D88",
    "model.consent.confirm": "\u7EE7\u7EED\u4E0B\u8F7D",
    "update.sourceBuiltIn": "APK \u5185\u7F6E",
    "update.sourceHot": "\u70ED\u66F4\u65B0\u7248\u672C",
    "update.version": "\u7248\u672C\uFF1A{value}",
    "update.hash": "\u5185\u5BB9\u6821\u9A8C\uFF1A{value}\u2026",
    "update.state": "\u72B6\u6001\uFF1A{value}",
    "update.lastError": "\u6700\u8FD1\u9519\u8BEF\uFF1A{value}",
    "update.lastSuccess": "\u4E0A\u6B21\u6210\u529F\uFF1A{value}",
    "update.sourceStatus": "\u66F4\u65B0\u6E90\uFF1A{value}",
    "update.sourceDefault": "\u5B98\u65B9\u9ED8\u8BA4\u6E90",
    "update.sourceCustom": "\u7528\u6237\u8BBE\u7F6E",
    "update.sourceDisabled": "\u5DF2\u505C\u7528",
    "update.states.BUILT_IN": "\u5185\u7F6E",
    "update.states.DOWNLOADING": "\u4E0B\u8F7D\u4E2D",
    "update.states.VERIFYING": "\u6821\u9A8C\u4E2D",
    "update.states.CHECKING_COMPATIBILITY": "\u68C0\u67E5\u517C\u5BB9\u6027",
    "update.states.READY": "\u5DF2\u5C31\u7EEA",
    "update.states.ACTIVE": "\u5DF2\u542F\u7528",
    "update.states.ACTIVATING": "\u542F\u7528\u4E2D",
    "update.states.ROLLED_BACK": "\u5DF2\u56DE\u9000",
    "update.states.FAILED": "\u5931\u8D25",
    "about.appVersion": "App \u7248\u672C",
    "about.activeKeyboard": "\u952E\u76D8\u7248\u672C\uFF08\u5F53\u524D\uFF09",
    "about.builtInKeyboard": "\u952E\u76D8\u7248\u672C\uFF08\u5185\u7F6E\uFF09",
    "about.device": "\u624B\u673A\u578B\u53F7",
    "about.android": "\u7CFB\u7EDF\u7248\u672C",
    "about.androidValue": "Android {release}\uFF08API {sdk}\uFF09",
    "about.inputStats": "\u8F93\u5165\u5B57\u6570",
    "about.inputStatsValue": "\u4ECA\u65E5 {today} \xB7 \u7D2F\u8BA1 {total}",
    "note.saved": "\u5DF2\u4FDD\u5B58",
    "note.copied": "\u5DF2\u590D\u5236",
    "custom.none": "\u672A\u5B9A\u5236",
    "custom.count": "\u5DF2\u5B9A\u5236 {count} \u4E2A\u952E",
    "error.INVALID_CUSTOM_JSON": "\u5B9A\u5236 JSON \u683C\u5F0F\u4E0D\u6B63\u786E\u3002",
    "error.INVALID_DP_SCHEME": "\u53CC\u62FC\u65B9\u6848\u9009\u9879\u65E0\u6548\u3002",
    "input.ink.title": "\u624B\u5199\u8F93\u5165",
    "input.ink.badge": "\u624B\u5199",
    "input.ink.delay": "\u505C\u987F\u89E6\u53D1\u8BC6\u522B",
    "input.ink.delayHint": "\u505C\u7B14\u540E\u7B49\u8FD9\u4E48\u4E45\u5C31\u8BC6\u522B\u4E0A\u4E00\u4E2A\u5B57\uFF1B\u5199\u5F97\u6162\u9009\u300C\u6162\u300D\uFF0C\u62A2\u7740\u8BC6\u522B\u9009\u300C\u5FEB\u300D\u3002",
    "input.ink.live": "\u5B9E\u65F6\uFF08\u9010\u7B14\u8BC6\u522B\uFF09",
    "input.ink.fast": "\u5FEB\uFF08\u7EA6 300 \u6BEB\u79D2\uFF09",
    "input.ink.standard": "\u6807\u51C6\uFF08\u7EA6 600 \u6BEB\u79D2\uFF09",
    "input.ink.slow": "\u6162\uFF08\u7EA6 1200 \u6BEB\u79D2\uFF09",
    "input.feel.title": "\u952E\u76D8\u624B\u611F",
    "input.feel.badge": "\u5FAE\u8C03",
    "input.feel.padHint": "\u952E\u76D8\u4E0B\u65B9\u7684\u7A7A\u767D\u9AD8\u5EA6\uFF0C0 \u4FDD\u6301\u8D34\u5E95\uFF08\u7EC8\u7AEF\u573A\u666F\uFF09\uFF0C\u8865\u507F\u5168\u9762\u5C4F\u624B\u52BF\u6761\u6216\u7CFB\u7EDF\u5143\u7D20\u3002",
    "page.landscape": "\u6A2A\u5C4F\u663E\u793A",
    "input.landscape.title": "\u6A2A\u5C4F\u663E\u793A",
    "input.landscape.badge": "\u6A2A\u5C4F",
    "entry.landscape.title": "\u6A2A\u5C4F\u663E\u793A",
    "entry.landscape.subtitle": "\u6316\u5B54\u5B89\u5168\u533A \xB7 \u9AD8\u5EA6\u4E0A\u9650 \xB7 \u900F\u660E\u5EA6",
    "input.landscape.safeArea": "\u5DE6\u53F3\u7559\u5B89\u5168\u533A",
    "input.landscape.safeAreaHint": "\u952E\u76D8\u80CC\u666F\u94FA\u6EE1\u542B\u6316\u5B54\u7684\u6574\u6761\u77ED\u8FB9\uFF0C\u4F46\u6309\u952E\u533A\u907F\u5F00\u6316\u5B54\u4FA7\uFF1B\u5173\u95ED\u540E\u6309\u952E\u4E5F\u94FA\u6EE1\u3002",
    "input.landscape.ceil": "\u9AD8\u5EA6\u4E0A\u9650",
    "input.landscape.ceilHint": "\u6A2A\u5C4F\u952E\u76D8\u6700\u9AD8\u53EF\u5360\u5C4F\u5E55\u9AD8\u5EA6\u7684\u767E\u5206\u6BD4\uFF0840%\u2013100%\uFF09\u3002",
    "input.floating.opacity": "\u60AC\u6D6E\u952E\u76D8\u4E0D\u900F\u660E\u5EA6",
    "input.floating.opacityHint": "\u8C03\u4F4E\u53EF\u900F\u8FC7\u952E\u76D8\u770B\u5230\u4E0B\u65B9\u5185\u5BB9\u3002\u6A2A\u7AD6\u5C4F\u60AC\u6D6E\u65F6\u90FD\u4F7F\u7528\u8FD9\u4E2A\u503C\u3002",
    "input.voiceButton.opacity": "\u8BED\u97F3\u60AC\u6D6E\u6309\u94AE\u4E0D\u900F\u660E\u5EA6",
    "input.voiceButton.opacityHint": "\u540C\u65F6\u8C03\u8282\u60AC\u6D6E\u548C\u8D34\u8FB9\u65F6\u7684\u4E24\u4E2A\u6309\u94AE\u3002\u5F55\u97F3\u65F6\u505C\u6B62\u952E\u4FDD\u6301\u6E05\u6670\u3002",
    "input.landscape.opacity": "\u6574\u4F53\u4E0D\u900F\u660E\u5EA6",
    "input.landscape.opacityHint": "\u6A2A\u5C4F\u65F6\u952E\u76D8\u6574\u5C42\uFF08\u542B\u80CC\u666F\uFF09\u7684\u900F\u660E\u7A0B\u5EA6\uFF0C\u8C03\u4F4E\u53EF\u770B\u5230\u88AB\u952E\u76D8\u76D6\u4F4F\u7684\u5185\u5BB9\u3002",
    "input.feel.padPortrait": "\u5E95\u90E8\u7559\u767D \xB7 \u7AD6\u5C4F",
    "input.feel.padLandscape": "\u5E95\u90E8\u7559\u767D \xB7 \u6A2A\u5C4F",
    "input.feel.padLandscapeHint": "\u6A2A\u5C4F\u5355\u72EC\u4FDD\u5B58\uFF0C\u4E92\u4E0D\u5F71\u54CD\u3002",
    "input.feel.candFont": "\u5019\u9009\u5B57\u53F7",
    "input.feel.candFontHint": "\u5019\u9009\u8BCD\u6587\u5B57\u7684\u5927\u5C0F\uFF0880%-150%\uFF09\uFF0C\u4E0D\u6539\u53D8\u952E\u76D8\u884C\u9AD8\u3002",
    "input.feel.keycapFont": "\u952E\u5E3D\u5B57\u53F7",
    "input.feel.keycapFontHint": "\u952E\u5E3D\u4E3B\u6587\u5B57\u7684\u5927\u5C0F\uFF0850-150%\uFF09\uFF0C\u4E0D\u6539\u53D8\u952E\u76D8\u884C\u9AD8\uFF1B\u8FC7\u5927\u65F6\u81EA\u52A8\u6536\u5728\u89D2\u6807\u4E0B\u65B9\u3002",
    "input.feel.userFont": "\u952E\u76D8\u5B57\u4F53",
    "input.feel.userFontHint": "\u7528\u5BFC\u5165\u7684\u5B57\u4F53\u6E32\u67D3\u952E\u76D8\u6587\u5B57\uFF08TTF/OTF\uFF09\uFF1B\u4E0D\u968F\u6570\u636E\u5907\u4EFD\uFF0C\u6362\u673A\u540E\u9700\u91CD\u65B0\u5BFC\u5165\u3002",
    "input.feel.userFontImport": "\u5BFC\u5165\u5B57\u4F53\u2026",
    "input.feel.userFontClear": "\u6062\u590D\u7CFB\u7EDF\u5B57\u4F53",
    "input.feel.userFontActive": "\u5F53\u524D\uFF1A{name}",
    "input.feel.userFontImported": "\u5DF2\u5BFC\u5165\uFF1A{name}",
    "error.font.IO_ERROR": "\u5B57\u4F53\u5BFC\u5165\u5931\u8D25\uFF1A\u6587\u4EF6\u8BFB\u53D6\u5931\u8D25\uFF0C\u8BF7\u91CD\u8BD5\u3002",
    "error.font.TOO_LARGE": "\u5B57\u4F53\u5BFC\u5165\u5931\u8D25\uFF1A\u6587\u4EF6\u8D85\u8FC7 100MB \u4E0A\u9650\u3002",
    "error.font.BAD_MAGIC": "\u5B57\u4F53\u5BFC\u5165\u5931\u8D25\uFF1A\u4E0D\u662F\u6709\u6548\u7684 TTF/OTF \u5B57\u4F53\u6587\u4EF6\u3002",
    "error.font.BAD_FONT": "\u5B57\u4F53\u5BFC\u5165\u5931\u8D25\uFF1A\u6587\u4EF6\u65E0\u6CD5\u88AB\u7CFB\u7EDF\u89E3\u6790\u4E3A\u53EF\u7528\u5B57\u4F53\u3002",
    "fontLarge.title": "\u5B57\u4F53\u6587\u4EF6\u8F83\u5927",
    "fontLarge.badge": "\u63D0\u793A",
    "fontLarge.message": "\u8FD9\u4E2A\u5B57\u4F53\u6587\u4EF6\u6709 {mb} MB\uFF0C\u8D85\u8FC7 20MB\u3002\u5927\u5B57\u4F53\u4F1A\u589E\u52A0\u5185\u5B58\u5360\u7528\u548C\u52A0\u8F7D\u65F6\u95F4\uFF0C\u914D\u7F6E\u8F83\u4F4E\u7684\u8BBE\u5907\u53EF\u80FD\u51FA\u73B0\u5361\u987F\u3002\u4ECD\u8981\u5BFC\u5165\u5417\uFF1F",
    "fontLarge.cancel": "\u53D6\u6D88",
    "fontLarge.confirm": "\u4ECD\u8981\u5BFC\u5165",
    "input.feel.preeditFont": "\u62FC\u97F3\u5B57\u53F7",
    "input.feel.preeditFontHint": "\u6253\u5B57\u65F6\u62FC\u97F3\u5B57\u6BCD\u7684\u5927\u5C0F\uFF1B\u7279\u5927\u6863\u4F1A\u5360\u4E00\u884C\u66F4\u591A\u9AD8\u5EA6\u3002",
    "input.feel.preeditBold": "\u62FC\u97F3\u52A0\u7C97",
    "input.feel.preeditBoldHint": "\u6253\u5B57\u65F6\u7684\u62FC\u97F3\u5B57\u6BCD\u7528\u7C97\u4F53\u663E\u793A\uFF0C\u9ED8\u8BA4\u5173\u3002",
    "input.feel.oneHand": "\u5355\u624B\u6A21\u5F0F",
    "input.feel.oneHandHint": "\u952E\u76D8\u8D34\u5DE6\u6216\u8D34\u53F3\uFF0C\u7A7A\u51FA\u7684\u4FA7\u8FB9\u6761\u653E\u5149\u6807\u4E0E\u7F16\u8F91\u64CD\u4F5C\u3002",
    "input.feel.oneHandPad": "\u5355\u624B\u538B\u7F29\u6BD4\u4F8B",
    "input.feel.oneHandPadHint": "\u5927\u5C4F\u4E0A\u628A\u952E\u76D8\u8FDB\u4E00\u6B65\u6536\u7A84\uFF0C\u65B9\u4FBF\u62C7\u6307\u591F\u5230\u5168\u90E8\u6309\u952E\u3002",
    "pad.default": "\u4E0D\u538B\u7F29",
    "pad.15": "\u6536\u7A84 15%",
    "pad.25": "\u6536\u7A84 25%",
    "pad.35": "\u6536\u7A84 35%",
    "input.feel.sideContent": "\u4FA7\u8FB9\u6761\u5185\u5BB9",
    "input.feel.sideContentHint": "\u5355\u624B\u6A21\u5F0F\u4E0B\u7A7A\u51FA\u533A\u57DF\u7684\u5185\u5BB9\u3002",
    "input.feel.bgImageLight": "\u4EAE\u8272\u80CC\u666F",
    "error.BAD_BG_IMAGE": "\u56FE\u7247\u8FC7\u5927\u6216\u65E0\u6CD5\u8BFB\u53D6\uFF0C\u8BF7\u5148\u7F29\u5C0F\u56FE\u7247\u540E\u91CD\u8BD5",
    "input.feel.bgImageDark": "\u6697\u8272\u80CC\u666F",
    "input.feel.themeMode": "\u8272\u5F69\u6A21\u5F0F",
    "input.feel.themePreset": "\u952E\u76D8\u8272\u8C03",
    "input.feel.themePresetHint": "\u4E00\u4E2A\u8272\u76F8\u9A71\u52A8\u6574\u5957\u952E\u76D8\u914D\u8272\uFF08\u952E\u5E3D/\u9762\u677F/\u5F3A\u8C03\u8272\uFF09\uFF1B\u62D6\u6ED1\u6761\u81EA\u5B9A\u4E49\uFF0C\u6216\u70B9\u9884\u7F6E\u5FEB\u6377\u6863\u3002",
    "input.feel.themeSat": "\u952E\u76D8\u9971\u548C\u5EA6",
    "input.feel.themePreview": "\u6548\u679C\u9884\u89C8",
    "input.feel.themePreviewHint": "\u8272\u8C03\u3001\u9971\u548C\u5EA6\u3001\u6309\u952E\u4E0D\u900F\u660E\u5EA6\u4E0E\u80CC\u666F\u56FE\u5728\u8FD9\u91CC\u5B9E\u65F6\u53CD\u6620\uFF1B\u4EAE\u6697\u5404\u4E00\u7EC4\u3002",
    "preview.light": "\u4EAE\u8272",
    "preview.dark": "\u6697\u8272",
    "entry.skin.title": "\u76AE\u80A4",
    "entry.skin.subtitle": "\u8272\u8C03 \xB7 \u9971\u548C\u5EA6 \xB7 \u80CC\u666F\u56FE",
    "page.skin": "\u76AE\u80A4",
    "nav.backAppearance": "\u8FD4\u56DE\u5916\u89C2",
    "input.feel.keyHue": "\u952E\u9762\u8272\u8C03",
    "input.feel.keyHueHint": "\u53EA\u8C03\u952E\u5E3D/\u5F3A\u8C03\u8272\u7684\u8272\u76F8\uFF08\u80CC\u666F\u4E0D\u52A8\uFF09\uFF1B\u70B9\u300C\u8DDF\u952E\u76D8\u300D\u8FD8\u539F\u8DDF\u968F\u3002",
    "preset.followKey": "\u8DDF\u952E\u76D8\u8272",
    "input.feel.keySat": "\u952E\u9762\u9971\u548C\u5EA6",
    "input.feel.keySatHint": "\u53EA\u8C03\u952E\u5E3D\u7EC4\u7684\u8272\u5F69\u6D53\u5EA6\uFF1B\u6700\u5DE6=\u952E\u5E3D\u53D8\u9ED1\u767D\u7070\u3002",
    "input.english.posLabel": "\u82F1\u6587\u8BCD\u5019\u9009\u4F4D\u7F6E",
    "input.english.posHint": "\u81EA\u52A8\uFF1A\u4E0D\u6253\u6270\u62FC\u97F3\u7684\u8BCD\u6392\u7B2C 1 \u4F4D\u3001\u4E0E\u62FC\u97F3\u952E\u5E8F\u91CD\u53E0\u7684\u6392\u7B2C 3 \u4F4D\uFF1B\u4E5F\u53EF\u56FA\u5B9A\u3002",
    "input.english.posAuto": "\u81EA\u52A8",
    "input.english.pos1": "\u7B2C 1 \u4F4D",
    "input.english.pos3": "\u7B2C 3 \u4F4D",
    "input.english.pos5": "\u7B2C 5 \u4F4D",
    "input.feel.themeSatHint": "\u62C9\u5230\u6700\u5DE6\u662F\u9ED1\u767D\u7070\uFF08\u660E\u6697\u6A21\u5F0F\u5B9A\u9ED1\u767D\u57FA\u5E95\uFF09\uFF0C\u5F80\u53F3\u8272\u5F69\u6E10\u6D53\u3002",
    "input.feel.kbGroup": "\u952E\u76D8",
    "input.feel.keyGroup": "\u952E\u9762",
    "input.feel.keyFollow": "\u8DDF\u968F\u952E\u76D8",
    "input.feel.keyFollowHint": "\u5F00\u542F\u65F6\u952E\u9762\u7684\u8272\u8C03/\u9971\u548C\u5EA6\u8DDF\u968F\u952E\u76D8\u7EC4\uFF1B\u5173\u95ED\u540E\u5404\u81EA\u72EC\u7ACB\u3002",
    "input.feel.themeHex": "\u952E\u76D8\u539F\u8272",
    "input.feel.themeHexHint": "\u751F\u6210\u80CC\u666F/\u9762\u677F\u914D\u8272\u7684\u8F93\u5165\u8272\uFF08\u4E0D\u662F\u6700\u7EC8\u50CF\u7D20\u8272\uFF09\uFF1B\u952E\u9762\u8DDF\u968F\u300C\u952E\u76D8\u300D\u65F6\u4E00\u8D77\u8C03\u6574\u3002",
    "input.feel.keyHex": "\u952E\u9762\u539F\u8272",
    "input.feel.keyHexHint": "\u751F\u6210\u952E\u5E3D/\u5F3A\u8C03\u8272\u7684\u8F93\u5165\u8272\uFF1B\u8DDF\u968F\u5F00\u542F\u65F6\u663E\u793A\u952E\u76D8\u539F\u8272\uFF0C\u5B9E\u9645\u6548\u679C\u89C1\u4E0B\u65B9\u9884\u89C8\u3002",
    "input.feel.hexPlaceholder": "#RRGGBB",
    "preset.classic": "\u9ED8\u8BA4\u7EFF",
    "preset.ocean": "\u6D77\u84DD",
    "preset.violet": "\u7D2B\u7F57\u5170",
    "preset.amber": "\u871C\u6A59",
    "preset.sakura": "\u6A31\u7C89",
    "preset.teal": "\u9752\u78A7",
    "input.feel.themeModeHint": "\u8DDF\u968F\u7CFB\u7EDF\uFF0C\u6216\u56FA\u5B9A\u6D45\u8272/\u6DF1\u8272\u3002",
    "input.feel.keyOpacity": "\u6309\u952E\u4E0D\u900F\u660E\u5EA6",
    "input.feel.kbHeight": "\u952E\u76D8\u9AD8\u5EA6",
    "input.feel.kbHeightHint": "\u7AD6\u5C4F\u952E\u76D8\u7684\u9AD8\u5EA6\uFF1B\u952E\u76D8\u4E0A\u62D6\u62FD\u8C03\u8282\u4E0E\u6B64\u5904\u7B49\u6548\u3002",
    "input.feel.kbHeightReset": "\u6062\u590D\u9ED8\u8BA4",
    "input.feel.keyOpacityHint": "\u952E\u5E3D\u5728\u80CC\u666F\u56FE\u4E0A\u7684\u900F\u660E\u7A0B\u5EA6\uFF0C\u6587\u5B57\u59CB\u7EC8\u5B9E\u8272\u3002",
    "input.symbols.title": "\u7B26\u53F7\u8F93\u5165",
    "input.symbols.paired": "\u6210\u5BF9\u7B26\u53F7\u81EA\u52A8\u8865\u5168",
    "input.symbols.pairedHint": "\u8F93\u5165\u5DE6\u62EC\u53F7\u6216\u5F15\u53F7\u65F6\u8865\u4E0A\u53F3\u534A\uFF0C\u5149\u6807\u505C\u5728\u4E2D\u95F4\u3002\u7D27\u63A5\u7740\u6309\u9000\u683C\u53EF\u5220\u6389\u6574\u5BF9\u3002",
    "input.symbols.choose": "\u9009\u62E9\u8865\u5168\u7684\u7B26\u53F7",
    "input.symbols.chooseHint": "\u5206\u4E2D\u6587/\u82F1\u6587\u4E24\u7EC4\u52FE\u9009\u9700\u8981\u6210\u5BF9\u8865\u5168\u7684\u62EC\u53F7\u548C\u5F15\u53F7\u3002",
    "input.pairs.cn": "\u4E2D\u6587\u7B26\u53F7\uFF08\u5168\u89D2\uFF09",
    "input.pairs.en": "\u82F1\u6587\u7B26\u53F7\uFF08\u534A\u89D2\uFF09",
    "input.pairs.hint": "\u52FE\u9009\u7684\u7B26\u53F7\u8F93\u5165\u65F6\u4F1A\u81EA\u52A8\u8865\u4E0A\u53F3\u534A\uFF0C\u5149\u6807\u505C\u5728\u4E2D\u95F4\uFF1B\u7D27\u63A5\u7740\u6309\u9000\u683C\u53EF\u5220\u6389\u6574\u5BF9\u3002\u603B\u5F00\u5173\u5728\u4E0A\u4E00\u5C42\u300C\u7B26\u53F7\u8F93\u5165\u300D\u3002",
    "input.feel.keyBubble": "\u6309\u952E\u6C14\u6CE1",
    "input.appearance.keyShadow": "\u6309\u952E\u9634\u5F71",
    "input.appearance.pinyinLowercase": "\u62FC\u97F3\u952E\u5E3D\u663E\u793A\u5C0F\u5199",
    "input.appearance.pinyinLowercaseHint": "\u9002\u7528\u4E8E\u5168\u62FC\u548C\u53CC\u62FC\u3002",
    "input.feel.cnEnComposingGuard": "\u62FC\u97F3\u7EC4\u8BCD\u4E2D\u7981\u6B62\u5207\u6362\u8BED\u8A00",
    "input.feel.cnEnComposingGuardHint": "\u9632\u6B62\u5FEB\u901F\u6253\u5B57\u8BEF\u89E6\u4E2D\u82F1\u5207\u6362\u952E\u628A\u7EC4\u8BCD\u6253\u65AD\uFF08\u9ED8\u8BA4\u5173\u95ED\uFF0C\u5F00\u542F\u540E\u7EC4\u8BCD\u4E2D\u5355\u51FB\u5207\u6362\u952E\u4E0D\u751F\u6548\uFF09\u3002",
    "input.feel.preeditScrub": "\u7A7A\u683C\u6A2A\u6ED1\u79FB\u52A8\u62FC\u97F3\u5149\u6807",
    "input.feel.preeditScrubHint": "\u8F93\u5165\u62FC\u97F3\u65F6\u5DE6\u53F3\u6ED1\u52A8\u7A7A\u683C\u952E\uFF0C\u79FB\u52A8\u62FC\u97F3\u4E32\u5185\u7684\u5149\u6807\u65B9\u4FBF\u4FEE\u6539\u9519\u5B57\uFF1B\u6CA1\u6709\u8F93\u5165\u65F6\u4ECD\u79FB\u52A8\u6B63\u6587\u5149\u6807\u3002\u9ED8\u8BA4\u5F00\u542F\uFF0C\u4E0D\u9700\u8981\u53EF\u5728\u672C\u884C\u5173\u6389\u3002\u76EE\u524D\u652F\u6301\u5168\u62FC\u4E0E\u53CC\u62FC\uFF08#103\uFF09\u3002",
    "input.feel.bottomSymSplit": "\u5E95\u884C\u7B26\u53F7/\u6570\u5B57\u5206\u952E",
    "input.feel.bottomSymSplitHint": "\u5F00\u542F\u540E\u62C6\u6210\u7B26\u53F7\u4E0E\u6570\u5B57\u4E24\u4E2A\u952E\uFF0C\u5E76\u81EA\u52A8\u5173\u95ED\u300C123 \u5355\u51FB\u8FDB\u6570\u5B57\u952E\u76D8\u300D\u3002",
    "search.clear": "\u6E05\u7A7A\u641C\u7D22",
    "voice.first": "\u8BED\u97F3\u4F18\u5148\u6A21\u5F0F",
    "voice.firstHint": "\u6253\u5F00\u8F93\u5165\u6846\u65F6\u53EA\u663E\u793A\u60AC\u6D6E\u8BDD\u7B52\u548C\u952E\u76D8\u56FE\u6807\u3002\u70B9\u4E00\u4E0B\u5F00\u59CB\uFF0C\u518D\u70B9\u505C\u6B62\u3002\u4E5F\u53EF\u4EE5\u6309\u4F4F\u8BF4\u8BDD\uFF0C\u677E\u5F00\u7ED3\u675F\u3002",
    "voice.firstGuide": "\u62D6\u52A8\u8BDD\u7B52\u53EF\u4EE5\u79FB\u52A8\u6216\u8D34\u8FB9\u3002\u70B9\u4E0A\u65B9\u952E\u76D8\u56FE\u6807\u5C55\u5F00\uFF0C\u70B9\u5DE5\u5177\u680F\u7684\u7EFF\u8272\u8BDD\u7B52\u8FD4\u56DE\u3002",
    "voice.readyHaptic": "\u8BED\u97F3\u5C31\u7EEA\u9707\u52A8",
    "voice.readyHapticHint": "\u8BED\u97F3\u6A21\u578B\u52A0\u8F7D\u5B8C\u6210\u3001\u5F00\u59CB\u8046\u542C\u65F6\u9707\u52A8\u63D0\u793A\u4E00\u4E0B\uFF1B\u6A21\u578B\u5DF2\u5C31\u7EEA\u7684\u518D\u6B21\u8FDB\u5165\u4E0D\u9707\uFF08\u9ED8\u8BA4\u5173\u95ED\uFF09\u3002",
    "input.feel.keyBubbleHint": "\u6309\u4E0B\u6309\u952E\u65F6\u5728\u952E\u5E3D\u4E0A\u65B9\u653E\u5927\u663E\u793A\u6240\u6309\u7684\u5B57\u7B26\uFF0C\u65B9\u4FBF\u786E\u8BA4\u6709\u6CA1\u6709\u6309\u9519\uFF08\u9ED8\u8BA4\u5173\u95ED\uFF09\u3002",
    "entry.appearance.title": "\u5916\u89C2",
    "entry.appearance.subtitle": "\u8272\u5F69\u6A21\u5F0F \xB7 \u80CC\u666F\u56FE\u7247 \xB7 \u900F\u660E\u5EA6",
    "input.appearance.title": "\u5916\u89C2",
    "input.appearance.preview": "\u9884\u89C8",
    "input.appearance.previewHint": "\u952E\u76D8\u4E0D\u518D\u81EA\u52A8\u5F39\u51FA\uFF08\u60F3\u5B9E\u65F6\u770B\u914D\u8272\u53BB\u300C\u76AE\u80A4\u300D\u9875\uFF09\uFF1B\u70B9\u8FD9\u4E2A\u8F93\u5165\u6846\u53EF\u4EE5\u5524\u8D77\u952E\u76D8\u8BD5\u6253\u3002",
    "input.appearance.previewPlaceholder": "\u76F4\u63A5\u5728\u8FD9\u91CC\u6253\u5B57\u8BD5\u8BD5",
    "input.appearance.badge": "\u4E3B\u9898",
    "input.feel.bgImageHint": "\u94FA\u6EE1\u6574\u4E2A\u952E\u76D8\u533A\u57DF\uFF08\u5DE5\u5177\u6761\u5230\u5E95\u90E8\u7559\u767D\uFF09\uFF0C\u538B\u7F29\u5230 720px \u5BBD\u5B58\u50A8\uFF0C\u53EA\u5728\u672C\u673A\u751F\u6548\u3002",
    "input.feel.bgImageHintDark": "\u4EAE\u6697\u5207\u6362\u65F6\u5404\u81EA\u4F7F\u7528\u5BF9\u5E94\u7EC4\u7684\u56FE\u7247\u3002",
    "\u81EA\u5B9A\u4E49": "Custom",
    "\u5149\u6807\u63A7\u5236": "\u5149\u6807\u63A7\u5236",
    "\u81EA\u5B9A\u4E49\u56FE\u7247": "\u81EA\u5B9A\u4E49\u56FE\u7247",
    "\u5DE6\u624B": "\u5DE6\u624B",
    "\u53F3\u624B": "\u53F3\u624B",
    "input.feel.hold": "\u957F\u6309\u89E6\u53D1\u65F6\u957F",
    "input.feel.holdHint": "\u957F\u6309\u5F39\u51FA\u9009\u5B57\u3001\u9501\u5B9A\u5927\u5199\u3001\u6253\u5F00\u6A21\u5F0F\u83DC\u5355\u7684\u7B49\u5F85\u65F6\u95F4\u3002",
    "input.feel.flickSwap": "\u4E0A\u4E0B\u6ED1\u65B9\u5411\u4E92\u6362",
    "input.feel.flickSwapHint": "\u9ED8\u8BA4\u4E0A\u6ED1\u51FA\u6570\u5B57/\u7B26\u53F7\u3001\u4E0B\u6ED1\u51FA\u5927\u5199\uFF1B\u5F00\u542F\u540E\u5BF9\u8C03\uFF08\u952E\u9762\u5C0F\u5B57\u63D0\u793A\u968F\u4E4B\u4E0B\u79FB\uFF09\u3002",
    "input.feel.doubleShiftLock": "\u53CC\u51FB Shift \u9501\u5B9A\u5927\u5199",
    "input.feel.doubleShiftLockHint": "300 \u6BEB\u79D2\u5185\u8FDE\u70B9\u4E24\u4E0B Shift \u9501\u5B9A\u5927\u5199\uFF08\u4E0E\u957F\u6309\u9501\u5B9A\u7B49\u6548\uFF09\uFF1B\u5173\u95ED\u540E\u9000\u56DE\u70B9\u6309\u5207\u6362\u3002",
    "input.feel.scrub": "\u5149\u6807\u79FB\u52A8\u901F\u5EA6",
    "input.feel.scrubHint": "\u5149\u6807\u62D6\u62FD\u65F6\u6BCF\u4E2A\u523B\u5EA6\u79FB\u52A8\u7684\u8DDD\u79BB\u3002",
    "input.feel.snap": "\u6ED1\u52A8\u9009\u5B57\u8303\u56F4",
    "input.feel.snapHint": "\u957F\u6309\u6ED1\u9009\u65F6\u624B\u6307\u504F\u79BB\u591A\u8FDC\u53D6\u6D88\u9009\u62E9\uFF1A\u677E=\u66F4\u8FDC\u4E5F\u6709\u6548\uFF0C\u7D27=\u66F4\u65E9\u53D6\u6D88\u3002",
    "input.feel.snapLoose": "\u677E",
    "input.feel.snapStandard": "\u6807\u51C6",
    "input.feel.snapTight": "\u7D27",
    "input.feel.keySound": "\u6309\u952E\u58F0\u97F3",
    "input.feel.keySoundVolume": "\u6309\u952E\u97F3\u91CF",
    "input.feel.keySoundVolumeHint": "\u54D4\u58F0\u3001\u7CFB\u7EDF\u952E\u51FB\u97F3\u4E0E\u81EA\u5B9A\u4E49\u97F3\u6548\u5171\u7528\u3002",
    "input.feel.keyHapticStrength": "\u632F\u52A8\u5F3A\u5EA6",
    "input.feel.keyHapticStrengthHint": "\u672C\u673A\u9A6C\u8FBE\u4E0D\u652F\u6301\u5F3A\u5F31\u8C03\u8282\u65F6\u6309\u8F7B\u91CD\u7684\u65F6\u957F\u8FD1\u4F3C\u3002",
    "input.feel.hapticLight": "\u5F31",
    "input.feel.hapticMedium": "\u4E2D",
    "input.feel.hapticStrong": "\u5F3A",
    "input.feel.keySoundHint": "\u6309\u952E\u65F6\u8F7B\u54CD\u4E00\u58F0\uFF0C\u8DDF\u968F\u7CFB\u7EDF\u97F3\u91CF\uFF0C\u9759\u97F3\u65F6\u4E0D\u54CD\u3002",
    "input.feel.keySoundStyle": "\u6309\u952E\u97F3\u6548",
    "input.feel.keySoundStyleHint": "\u9ED8\u8BA4\u54D4\u58F0\u4E4B\u5916\u7684\u97F3\u6548\uFF1B",
    "input.feel.kssDefault": "\u9ED8\u8BA4\u54D4\u58F0",
    "input.feel.kssKeypress": "\u7CFB\u7EDF\u952E\u51FB\u97F3",
    "input.feel.kssCustom": "\u81EA\u5B9A\u4E49\u97F3\u6548",
    "input.feel.keySoundFile": "\u81EA\u5B9A\u4E49\u97F3\u6548\u6587\u4EF6",
    "input.feel.keySoundFileHint": "\u9009\u4E00\u6BB5 2MB \u5185\u7684\u77ED\u97F3\u9891\uFF08ogg/mp3/wav\uFF09\uFF1B\u4E0D\u5408\u9002\u53EF\u6E05\u9664\u6362\u56DE\u9ED8\u8BA4\u3002",
    "input.feel.keySoundPick": "\u9009\u62E9\u6587\u4EF6",
    "input.feel.keySoundClear": "\u6E05\u9664",
    "feel.keySound.current": "\u5F53\u524D\uFF1A",
    "feel.keySound.none": "\u672A\u9009\u62E9",
    "input.feel.keyHaptic": "\u6309\u952E\u632F\u52A8",
    "diag.title": "\u8BCA\u65AD\u8BB0\u5F55",
    "diag.badge": "\u8C03\u8BD5",
    "diag.toggle": "\u8BB0\u5F55\u5F15\u64CE\u8BCA\u65AD\u4E8B\u4EF6",
    "diag.toggleHint": "\u590D\u73B0\u300C\u6309\u952E\u5B57\u6BCD\u76F4\u63A5\u4E0A\u5C4F\u300D\u8FD9\u7C7B\u6545\u969C\u524D\u6253\u5F00\u3002\u53EA\u8BB0\u5F55\u5F15\u64CE\u4E0E\u7F16\u8F91\u5668\u4E8B\u4EF6\uFF08\u5305\u540D\u3001inputType\u3001\u964D\u7EA7\u539F\u56E0\uFF09\uFF0C\u4E0D\u542B\u4EFB\u4F55\u8F93\u5165\u5185\u5BB9\u3002",
    "diag.copy": "\u5BFC\u51FA\u8BCA\u65AD\u4FE1\u606F",
    "diag.on": "\u8BCA\u65AD\u8BB0\u5F55\u5DF2\u5F00\u542F\uFF0C\u590D\u73B0\u95EE\u9898\u540E\u56DE\u5230\u8FD9\u91CC\u5BFC\u51FA\u8BCA\u65AD\u4FE1\u606F\u3002",
    "diag.exported": "\u8BCA\u65AD\u6587\u4EF6\u5DF2\u751F\u6210\uFF0C\u5728\u5F39\u51FA\u7684\u5206\u4EAB\u9762\u677F\u91CC\u9009\u5FAE\u4FE1 / \u90AE\u4EF6\u7B49\u65B9\u5F0F\u53D1\u9001\u3002",
    "diag.off": "\u8BCA\u65AD\u8BB0\u5F55\u672A\u5F00\u542F\u3002",
    "input.feel.keyHapticHint": "\u6309\u952E\u65F6\u8F7B\u77ED\u632F\u52A8\u4E00\u4E0B\uFF0C\u5F3A\u5EA6\u8DDF\u968F\u673A\u578B\uFF1B\u7CFB\u7EDF\u89E6\u611F\u603B\u5F00\u5173\u5173\u95ED\u65F6\u4E0D\u9707\u3002",
    "error.INVALID_FEEL_OPTION": "\u624B\u611F\u53C2\u6570\u65E0\u6548\uFF0C\u5DF2\u8FD8\u539F\u4E3A\u539F\u503C\u3002",
    "error.EMPTY_SOURCE": "\u8BF7\u5148\u586B\u5165\u66F4\u65B0\u6E90\u5730\u5740\uFF08metainfo.json\uFF09\u3002",
    "error.EMPTY_URL": "\u8BF7\u5148\u586B\u5165\u952E\u76D8\u5305\u5730\u5740\u3002",
    "error.INVALID_SOURCE": "\u66F4\u65B0\u6E90\u5730\u5740\u65E0\u6548\u3002",
    "error.NO_RELEASE": "\u5C1A\u65E0\u53EF\u7528\u53D1\u5E03\u3002",
    "error.NO_INSTALLABLE_ASSET": "\u53D1\u5E03\u4E2D\u6CA1\u6709\u53EF\u5B89\u88C5\u7684\u952E\u76D8\u5305\u3002",
    "error.AMBIGUOUS_ASSET": "\u53D1\u5E03\u4E2D\u7684\u952E\u76D8\u5305\u4E0D\u552F\u4E00\u3002",
    "error.INVALID_ASSET_URL": "\u53D1\u5E03\u8D44\u4EA7\u4E0B\u8F7D\u5730\u5740\u65E0\u6548\u3002",
    "error.RATE_LIMITED": "GitHub \u8BF7\u6C42\u53D7\u5230\u9650\u6D41\uFF0C\u8BF7\u7A0D\u540E\u91CD\u8BD5\u3002",
    "error.NETWORK_ERROR": "\u7F51\u7EDC\u8BF7\u6C42\u5931\u8D25\u3002",
    "error.BAD_RESPONSE": "\u66F4\u65B0\u6E90\u8FD4\u56DE\u4E86\u65E0\u6CD5\u8BC6\u522B\u7684\u5185\u5BB9\u3002",
    "error.INTERNAL_ERROR": "\u66F4\u65B0\u5931\u8D25\uFF0C\u8BF7\u7A0D\u540E\u91CD\u8BD5\u3002",
    "error.URL_NOT_HTTPS": "\u66F4\u65B0\u5730\u5740\u5FC5\u987B\u4F7F\u7528 HTTPS\u3002",
    "error.URL_USER_INFO": "\u66F4\u65B0\u5730\u5740\u4E0D\u80FD\u5305\u542B\u8D26\u53F7\u6216\u5BC6\u7801\u3002",
    "error.TIMEOUT": "\u7F51\u7EDC\u8BF7\u6C42\u8D85\u65F6\u3002",
    "error.TLS_ERROR": "\u5B89\u5168\u8FDE\u63A5\u5931\u8D25\u3002",
    "error.REDIRECT_LIMIT": "\u91CD\u5B9A\u5411\u6B21\u6570\u8FC7\u591A\u3002",
    "error.REDIRECT_NOT_HTTPS": "\u91CD\u5B9A\u5411\u5730\u5740\u5FC5\u987B\u4F7F\u7528 HTTPS\u3002",
    "error.DOWNLOAD_TOO_LARGE": "\u4E0B\u8F7D\u6587\u4EF6\u8D85\u8FC7\u5927\u5C0F\u9650\u5236\u3002",
    "error.ZIP_TOO_LARGE": "\u952E\u76D8\u5305\u8D85\u8FC7\u5927\u5C0F\u9650\u5236\u3002",
    "error.NOT_ZIP": "\u952E\u76D8\u5305\u683C\u5F0F\u4E0D\u6B63\u786E\u3002",
    "error.SIGNATURE_MISSING": "\u952E\u76D8\u5305\u7F3A\u5C11\u7B7E\u540D\u3002",
    "error.SIGNATURE_BAD": "\u952E\u76D8\u5305\u7B7E\u540D\u6821\u9A8C\u5931\u8D25\u3002",
    "error.PAYLOAD_HASH": "\u952E\u76D8\u6587\u4EF6\u6821\u9A8C\u5931\u8D25\u3002",
    "error.VERSION_MISMATCH": "\u952E\u76D8\u7248\u672C\u4FE1\u606F\u4E0D\u4E00\u81F4\u3002",
    "error.COMPAT_MIN_NATIVE_API": "\u5F53\u524D\u7248\u672C\u7684 Feelime \u4E0D\u652F\u6301\u6B64\u952E\u76D8\u5305\u3002",
    "error.COMPAT_CAPABILITIES": "\u6B64\u952E\u76D8\u5305\u9700\u8981\u672A\u63D0\u4F9B\u7684\u80FD\u529B\u3002",
    "error.FRAGMENT_PIN_MISMATCH": "\u952E\u76D8\u5305\u6821\u9A8C\u6307\u7EB9\u4E0D\u5339\u914D\u3002",
    "error.IO_ERROR": "\u672C\u5730\u6587\u4EF6\u64CD\u4F5C\u5931\u8D25\u3002",
    "error.ENTRY_LIMIT": "\u952E\u76D8\u5305\u5305\u542B\u8FC7\u591A\u6587\u4EF6\u3002",
    "error.DUPLICATE_ENTRY": "\u952E\u76D8\u5305\u5305\u542B\u91CD\u590D\u6587\u4EF6\u3002",
    "error.PATH_TRAVERSAL": "\u952E\u76D8\u5305\u5305\u542B\u4E0D\u5B89\u5168\u8DEF\u5F84\u3002",
    "error.PATH_ABSOLUTE": "\u952E\u76D8\u5305\u5305\u542B\u7EDD\u5BF9\u8DEF\u5F84\u3002",
    "error.PATH_BACKSLASH": "\u952E\u76D8\u5305\u8DEF\u5F84\u683C\u5F0F\u4E0D\u5B89\u5168\u3002",
    "error.PATH_NUL": "\u952E\u76D8\u5305\u8DEF\u5F84\u5305\u542B\u65E0\u6548\u5B57\u7B26\u3002",
    "error.SYMLINK_OR_SPECIAL": "\u952E\u76D8\u5305\u5305\u542B\u4E0D\u652F\u6301\u7684\u7279\u6B8A\u6587\u4EF6\u3002",
    "error.UNICODE_CONFLICT": "\u952E\u76D8\u5305\u6587\u4EF6\u540D\u5B58\u5728\u51B2\u7A81\u3002",
    "error.UNKNOWN_ENTRY": "\u952E\u76D8\u5305\u5305\u542B\u672A\u77E5\u6587\u4EF6\u3002",
    "error.ENVELOPE_MISSING": "\u952E\u76D8\u5305\u7F3A\u5C11\u6821\u9A8C\u5143\u6570\u636E\u3002",
    "error.MANIFEST_INVALID_JSON": "\u952E\u76D8\u5305\u6E05\u5355\u683C\u5F0F\u65E0\u6548\u3002",
    "error.MANIFEST_UNKNOWN_KEY": "\u952E\u76D8\u5305\u6E05\u5355\u5305\u542B\u672A\u77E5\u5B57\u6BB5\u3002",
    "error.MANIFEST_MISSING_KEY": "\u952E\u76D8\u5305\u6E05\u5355\u7F3A\u5C11\u5FC5\u8981\u5B57\u6BB5\u3002",
    "error.MANIFEST_LISTS_ENVELOPE": "\u952E\u76D8\u5305\u6E05\u5355\u7ED3\u6784\u65E0\u6548\u3002",
    "error.MANIFEST_PAYLOAD_ALLOWLIST": "\u952E\u76D8\u5305\u5305\u542B\u4E0D\u5141\u8BB8\u7684\u5185\u5BB9\u3002",
    "error.KEY_UNKNOWN": "\u952E\u76D8\u5305\u7B7E\u540D\u5BC6\u94A5\u672A\u77E5\u3002",
    "error.PAYLOAD_LENGTH": "\u952E\u76D8\u6587\u4EF6\u5927\u5C0F\u6821\u9A8C\u5931\u8D25\u3002",
    "error.INFLATED_TOO_LARGE": "\u952E\u76D8\u5305\u89E3\u538B\u540E\u8D85\u8FC7\u5927\u5C0F\u9650\u5236\u3002",
    "error.HOTWORDS_TRUNCATED": "\u5DF2\u4FDD\u5B58\uFF0C\u4F46\u6709 {count} \u884C\u70ED\u8BCD\u8D85\u51FA\u9650\u5236\uFF08\u6700\u591A {max} \u884C\uFF0C\u6BCF\u884C {chars} \u5B57\uFF09\u3002",
    "error.NO_NETWORK": "\u5F53\u524D\u6CA1\u6709\u53EF\u7528\u7684\u7F51\u7EDC\u8FDE\u63A5\u3002",
    "error.STALE_CONFIRMATION": "\u4E0B\u8F7D\u786E\u8BA4\u5DF2\u8FC7\u671F\uFF0C\u8BF7\u91CD\u65B0\u70B9\u51FB\u4E0B\u8F7D\u3002",
    "error.MODEL_DOWNLOAD_FAILED": "\u6A21\u578B\u4E0B\u8F7D\u5931\u8D25\uFF0C\u8BF7\u7A0D\u540E\u91CD\u8BD5\u3002",
    "error.MODEL_IMPORT_FAILED": "\u6A21\u578B\u5BFC\u5165\u5931\u8D25\uFF0C\u8BF7\u68C0\u67E5\u5B98\u65B9\u5F52\u6863\u683C\u5F0F\u540E\u91CD\u8BD5\u3002",
    "error.MODEL_IMPORT_BUSY": "\u6A21\u578B\u6B63\u5728\u5904\u7406\uFF0C\u8BF7\u7A0D\u5019\u3002",
    "error.MODEL_NETWORK_CHANGED": "\u7F51\u7EDC\u5DF2\u53D8\u5316\uFF0C\u4E0B\u8F7D\u5DF2\u6682\u505C\uFF1B\u8BF7\u91CD\u65B0\u786E\u8BA4\u540E\u91CD\u8BD5\u3002",
    "error.INVALID_MODEL_SOURCE": "\u81EA\u5B9A\u4E49\u6E90\u9700\u8981 HTTPS \u4ED3\u5E93\u5730\u5740\u548C\u5BF9\u5E94\u7684 tar.bz2 \u5F52\u6863\u5730\u5740\u3002"
  },
  en: {
    "title": "Feelime Settings",
    "hero.tag": "Offline Chinese-English voice input",
    "status.title": "Status",
    "ime.title": "Input method status",
    "ime.enabled": "Enable Feelime in system settings",
    "ime.default": "Set as the default input method",
    "ime.enableAction": "Enable",
    "ime.pickAction": "Switch",
    "ime.addShortcut": "Add home-screen shortcut",
    "ime.addTile": "Add Quick Settings tile",
    "language.title": "Interface language",
    "language.badge": "UI",
    "language.label": "Display language",
    "language.hint": "Follows the system by default; this changes Feelime UI only, not input language.",
    "language.note": "Input language is still controlled by the keyboard mode.",
    "language.auto": "Follow system",
    "language.zh": "\u4E2D\u6587",
    "language.en": "English",
    "nav.groups": "Settings sections",
    "nav.back": "Back to home",
    "nav.backAppearance": "Back to appearance",
    "entry.input.title": "Keyboard & input",
    "entry.input.subtitle": "Double pinyin \xB7 Custom keys",
    "entry.dict.title": "Lexicon",
    "entry.dict.subtitle": "Import rime dicts \xB7 Extra candidates",
    "entry.backup.title": "Backup & restore",
    "entry.backup.subtitle": "Settings \xB7 Phrases \xB7 Lexicons",
    "entry.voice.title": "Voice recognition",
    "entry.voice.subtitle": "Voice models \xB7 Recognition options",
    "entry.engine.title": "Engine settings",
    "entry.engine.subtitle": "Feelime default \xB7 Context model \xB7 Acceleration",
    "entry.accel.title": "Engine settings",
    "entry.accel.subtitle": "Feelime default \xB7 Context model \xB7 Acceleration",
    "entry.update.title": "Keyboard updates",
    "entry.update.subtitle": "Update keyboard HTML/CSS/JS",
    "entry.about.title": "About",
    "entry.about.subtitle": "Version info \xB7 Components",
    "entry.test.title": "Input test",
    "entry.test.subtitle": "Wake Feelime and try it",
    "page.input": "Keyboard & input",
    "page.dict": "Lexicon",
    "dict.badge": "Overlay",
    "dict.import.title": "Import a dictionary",
    "dict.import.enable": "rime dictionary file (.dict.yaml)",
    "dict.import.note": "Lines of word<TAB>code are imported, up to 5000 entries; handy for cherry-picking words from community dicts such as rime-ice. The optional 3rd column (candidate rank 1-9) only applies to symbol words unless the file header declares columns: [text, code, rank].",
    "dict.userwords.title": "User words",
    "dict.userwords.enable": "Hand-maintained words",
    "dict.userwords.hint": "Add word + full-pinyin code pairs one by one; typing the code surfaces the word. Great for names, abbreviations, jargon. Applies immediately, survives restart.",
    "dict.userwords.manage": "Manage words",
    "page.userwords": "User words",
    "page.pairs": "Paired symbols",
    "page.fuzzy": "Fuzzy input",
    "page.keyboards": "Keyboard selection",
    "userwords.list.title": "Words",
    "userwords.list.empty": "No words yet - add one below.",
    "userwords.form.text": "Word (e.g. hello world)",
    "userwords.form.code": "Code (leave empty for auto pinyin)",
    "userwords.form.add": "Add",
    "userwords.form.save": "Save",
    "userwords.form.cancel": "Cancel",
    "userwords.list.note": "Leave the code empty to auto-generate pinyin (polyphones expand to every reading; double-pinyin keys auto-adapt); tap a word to edit, \u2715 deletes. Applies immediately, 200-entry cap.",
    "userwords.note.saved": "Saved",
    "userwords.note.deleted": "Deleted",
    "userwords.err.notReady": "Word list still loading, try again shortly",
    "userwords.err.duplicate": "That code already exists",
    "userwords.err.limit": "200 entries max",
    "userwords.form.textErr": "Word cannot be empty",
    "userwords.form.codeErr": "Code must be 1-48 letters",
    "userwords.count": "{0} entries",
    "nav.backDict": "Back to dictionary",
    "dict.base.title": "Base dictionary",
    "dict.base.badge": "Base",
    "dict.base.hint": "Swap the whole lexicon: pick a zip bundle (rime-ice: the whole zip; wanxiang: the tone-free Lite zip; a lone .dict.yaml only works when it carries its own entries \u2014 umbrella files with just import_tables always fail), recompiles on this device (a few minutes); fuzzy/double-pinyin/T9 rebuild with it. Built-in can be restored anytime.",
    "dict.base.pick": "Pick a dictionary file",
    "dict.base.revert": "Restore built-in",
    "dict.slot.delete": "Delete",
    "dict.base.builtin": "Built-in rime-frost",
    "dict.base.custom": "Custom: {0}",
    "dict.base.builtinNote": "Bundled rime-frost dictionary",
    "dict.base.entries": "{0} entries",
    "dict.base.nonPinyin": "A large share of codes in this dictionary are not pinyin syllable sequences (shape-code layout): characters may not be reachable by typing their pronunciation. Dedicated shape-code schema support may come later.",
    "dict.base.t9Skip": "This dictionary was imported by an older version whose memory guard skipped 9-key compilation (since fixed; it no longer skips). Pinyin and double-pinyin are unaffected; re-importing the dictionary restores the 9-key mode.",
    "dict.base.toned": "Codes in this dictionary carry tone marks (likely the full variant, e.g. wanxiang Base): tones are not typeable on this keyboard, so many entries will never match. Use the tone-free Lite variant (or restore the built-in).",
    "flypy.title": "Shape-code table",
    "flypy.badge": "Shape",
    "flypy.hint": "Import a shape-code table (e.g. the flypy rime dict .dict.yaml, or plain TAB-separated word/code text): two sound codes + two shape codes, unique 4-code auto-commit. Compiled on this device into a standalone mode - the pinyin lexicon is untouched. Removable anytime.",
    "flypy.pick": "Import shape-code table",
    "flypy.revert": "Remove table",
    "flypy.none": "Not imported (no shape mode in the mode menu yet)",
    "flypy.custom": "Imported: {0}",
    "flypy.building": "Processing the shape-code table\u2026",
    "dict.base.stageCopy": "Reading the dictionary file\u2026",
    "dict.base.stageActivate": "Switching dictionary\u2026",
    "dict.base.stageAnalyze": "Analyzing the dictionary\u2026",
    "dict.base.stageCompile": "Compiling (Chinese input pauses meanwhile) - you can leave this page; the keyboard swaps over when done",
    "dict.base.elapsed": "{0}s elapsed",
    "dict.base.readingPct": "Reading {0}% ({1}/{2})",
    "dict.base.compilingStep": "Compiling {0}/{1}, now: {2}",
    "dict.base.compilingFinalize": "Compiling {0}/{1}, finalizing",
    "dict.base.compilingCount": "Compiling {0}/{1}",
    "dict.base.canLeave": "you can leave this page",
    "dict.base.etaSec": "about {0}s remaining",
    "dict.base.etaMin": "about {0} min remaining",
    "dict.base.part.main": "main table",
    "dict.base.part.t9": "9-key",
    "dict.base.part.dp": "double pinyin",
    "dict.base.part.fuzzy": "fuzzy variants",
    "dict.base.part.flypy": "shape-code",
    "dict.base.switching": "Active: {0}, switching to {1}: ",
    "page.appearance": "Appearance",
    "themeMode.auto": "Follow system",
    "themeMode.light": "Light",
    "themeMode.dark": "Dark",
    "page.voice": "Voice recognition",
    "page.engine": "Engine settings",
    "page.domaindicts": "Domain dictionaries",
    "page.accel": "Engine settings",
    "engine.switchToFeelime": "Switch to Feelime engine",
    "engine.entry.feelime": "Feelime \xB7 {backend}{ms}",
    "engine.entry.rime": "Rime (fallback)",
    "accel.summary.title": "Active acceleration",
    "accel.summary.device": "Device hardware",
    "accel.summary.active": "Effective backend",
    "accel.summary.testedAt": "Last verified",
    "accel.summary.never": "Not verified yet (CPU fallback)",
    "accel.summary.stale": "System or app updated; re-verification recommended",
    "accel.summary.scope": "Applies to on-device neural inference (such as Pinyin context models). Streaming ASR stays on CPU to avoid dispatch overhead.",
    "accel.summary.fallback": "Automatically fell back to CPU ({reason})",
    "accel.entry.auto": "Adaptive \xB7 {backend}{ms}",
    "accel.entry.forced": "Forced {backend}",
    "accel.mode.title": "Mode",
    "accel.mode.badge": "Policy",
    "accel.mode.label": "Hardware backend",
    "accel.mode.hint": "Adaptive picks the fastest verified backend automatically. Switch to Force CPU if you hit compatibility or thermal issues.",
    "accel.mode.auto": "Adaptive (recommended)",
    "accel.mode.npu": "Force NPU",
    "accel.mode.gpu": "Force GPU",
    "accel.mode.cpu": "Force CPU",
    "accel.bench.title": "On-device verification",
    "accel.bench.run": "Verify now",
    "accel.bench.rerun": "Re-verify",
    "accel.bench.running": "Verifying\u2026",
    "accel.bench.runningNote": "Testing CPU / GPU in an isolated process (about 2\u20135 s)\u2026",
    "accel.bench.doneNote": "Verification complete; recommendation updated",
    "accel.bench.hint": "Tests latency and numerical accuracy for CPU and GPU in an isolated process so driver crashes never affect the keyboard.",
    "accel.bench.recommended": "Fastest",
    "accel.bench.metrics": "p50 {p50} ms \xB7 p95 {p95} ms \xB7 1st {first} ms \xB7 cos {cos}",
    "accel.bench.metricsCpu": "p50 {p50} ms \xB7 p95 {p95} ms \xB7 load {load} ms (baseline)",
    "accel.backend.npu": "NPU (Qualcomm QNN HTP)",
    "accel.backend.gpu": "GPU (WebGPU)",
    "accel.backend.cpu": "CPU (3-thread INT8)",
    "accel.backendShort.npu": "NPU",
    "accel.backendShort.gpu": "GPU",
    "accel.backendShort.cpu": "CPU",
    "accel.status.ok": "Passed",
    "accel.status.unsupported": "Unsupported",
    "accel.status.missing_runtime": "Runtime missing",
    "accel.status.accuracy_fail": "Accuracy mismatch",
    "accel.status.crashed": "Tripped",
    "accel.status.error": "Error",
    "accel.status.not_tested": "Not tested",
    "accel.reason.non_qualcomm_soc": "Non-Qualcomm SoC; QNN HTP unavailable",
    "accel.reason.qnn_ep_not_bundled": "QNN NPU module is not bundled in this build",
    "accel.reason.qnn_runtime_not_installed": "Qualcomm QNN runtime package not installed",
    "accel.reason.webgpu_ep_unavailable": "WebGPU is not available in this build",
    "accel.reason.probe_crash": "Driver crashed during probe; isolated and blocked",
    "accel.reason.low_cosine_similarity": "Output diverged from CPU baseline",
    "accel.reason.non_finite_output": "Output contained NaN/Inf values",
    "accel.blacklist.title": "Compatibility circuit-breaker",
    "accel.blacklist.reset": "Clear & retry",
    "contextRerank.title": "Context Model (M1)",
    "contextRerank.toggle": "Enable contextual ranking",
    "contextRerank.hint": "Feelime engine exclusive: reranks homophone sentences using left-of-cursor context, automatically using the fastest GPU/CPU backend below.",
    "contextRerank.feelimeOnlyBadge": "Feelime only",
    "contextRerank.rimeLock": "Context model is exclusive to the Feelime engine (currently using Rime). Switch to Feelime engine to enable it.",
    "contextRerank.downloadGpu": "Download GPU model (~25 MB)",
    "contextRerank.removeGpu": "Remove GPU model",
    "contextRerank.cpuNote": "Bundled {ver} (CPU INT8)",
    "contextRerank.download": "Download model (~32 MB)",
    "contextRerank.downloading": "Downloading {pct}%\u2026",
    "contextRerank.downloadingFrom": "Downloading from {src} {pct}%\u2026",
    "contextRerank.sourceLabel": "Download source",
    "contextRerank.sourceHint": "Auto tests ModelScope and Hugging Face in parallel and downloads from the fastest source, or pick a preferred source manually.",
    "contextRerank.sourceAuto": "Auto fastest (Recommended)",
    "contextRerank.testSpeed": "Test speed",
    "contextRerank.testingSpeed": "Testing\u2026",
    "contextRerank.sourceUnreachable": "unreachable",
    "contextRerank.sourceFastest": "fastest",
    "contextRerank.uninstall": "Remove model",
    "contextRerank.badgeNotInstalled": "Not installed",
    "contextRerank.badgeEnabled": "Active",
    "contextRerank.badgeDisabled": "Off",
    "contextRerank.badgeDownloading": "Downloading",
    "contextRerank.readyNote": "Installed {ver} (CPU INT8 + WebGPU FP16)",
    "contextRerank.runtime": "Backend: {backend} \xB7 Last run {ms} ms",
    "domainDict.title": "Domain Dictionaries",
    "domainDict.badge": "Optional",
    "domainDict.feelimeOnlyBadge": "Feelime only",
    "domainDict.manage": "Manage domain dictionaries",
    "domainDict.entryHint": "Feelime engine exclusive: check specialty packs on demand without rebuilding the base dictionary.",
    "domainDict.entryActive": "Feelime only \xB7 {count} enabled",
    "domainDict.hint": "Feelime engine exclusive: check domain packs for your specialty \u2014 downloaded and compiled locally on first check, then toggled instantly without rebuilding the base dictionary.",
    "domainDict.rimeLock": "Domain dictionaries are exclusive to the Feelime engine (currently using Rime). Switch to Feelime engine to use them.",
    "domainDict.rimeOnly": "Domain dictionaries are exclusive to the Feelime engine (currently using Rime). Switch to Feelime engine to use them.",
    "domainDict.notDownloaded": "~{size} \xB7 downloads on check",
    "domainDict.installed": "Cached ({size})",
    "domainDict.enabled": "Enabled ({size})",
    "domainDict.working": "Downloading & compiling {pct}%\u2026",
    "domainDict.delete": "Remove cache",
    "accel.blacklist.hint": "These backends failed during probing or inference and were automatically blocked in favor of CPU.",
    "page.update": "Keyboard updates",
    "page.about": "About",
    "page.test": "Input test",
    "input.fuzzy.title": "Fuzzy input",
    "input.fuzzy.manage": "Manage fuzzy pinyin",
    "input.engine.title": "Chinese input engine",
    "input.engine.badge": "Experimental",
    "input.engine.label": "Input engine",
    "input.engine.hint": "Applies in the next text field. Both engines use the imported pinyin dictionary and learn separately.",
    "input.fuzzy.manageHint": "Type confusable sounds interchangeably (z/zh, n/l, nasal endings). Applies to full pinyin and T9, not double pinyin.",
    "input.fuzzy.badge": "Input",
    "input.fuzzy.g.ping": "Retroflex z/zh, c/ch, s/sh",
    "input.fuzzy.g.ping.hint": "Typing zang also matches \u5F20, typing zhang also matches \u810F.",
    "input.fuzzy.g.nl": "n/l initials",
    "input.fuzzy.g.nl.hint": "Typing nai also matches \u6765, typing lai also matches \u5976.",
    "input.fuzzy.g.fh": "f/h initials",
    "input.fuzzy.g.fh.hint": "Typing fu also matches \u6E56, typing hu also matches \u7236.",
    "input.fuzzy.g.rl": "r/l initials",
    "input.fuzzy.g.rl.hint": "Typing re also matches \u4E50, typing le also matches \u70ED.",
    "input.fuzzy.g.nasal": "Front/back nasals",
    "input.fuzzy.g.nasal.hint": "an/ang, en/eng, in/ing: typing zang also matches \u5F20, typing zhon also matches \u4E2D.",
    "input.assoc.title": "Chinese word association",
    "input.assoc.badge": "Input",
    "input.assoc.enable": "Suggest the next word after a commit",
    "input.assoc.hint": "Shows frequent followers in the candidates bar after a word commits; tap to keep the chain going. Full/Double Pinyin only.",
    "input.assoc.backspaceClear": "Backspace dismisses associations",
    "input.hwkb.title": "Physical keyboard",
    "input.hwkb.badge": "Input",
    "input.hwkb.form": "When a physical keyboard is connected",
    "input.hwkb.formHint": "Candidates only: the keyboard collapses to a candidates bar (pinyin/double-pinyin etc.); Full keyboard: unchanged; Follow system: obey the system's show-on-screen-keyboard setting.",
    "input.hwkb.candidates": "Candidates only",
    "input.hwkb.full": "Full keyboard",
    "input.hwkb.follow": "Follow system",
    "input.hwkb.hint": "Type with a hard keyboard: letters feed the pinyin composer, space picks a candidate, Ctrl+Space or a lone Shift toggles Chinese/English.",
    "input.quickSwitch.policy": "Quick switch (toggle / Ctrl+Space)",
    "input.quickSwitch.policyHint": "Fixed pair: always flips between the two keyboards you picked; Current keyboard \u2194 English: returns to the last keyboard you used.",
    "input.quickSwitch.follow": "Current keyboard \u2194 English",
    "input.quickSwitch.fixed": "Fixed pair",
    "input.assoc.backspaceClearHint": "When association candidates are showing, backspace clears them and restores the toolbar (nothing deleted); off = backspace deletes as usual.",
    "input.datetime.title": "Date & time candidates",
    "input.datetime.badge": "Input",
    "input.datetime.enable": "Type date/time/week for quick stamps",
    "input.datetime.hint": "The candidates bar offers the current date, time and weekday (full pinyin riqi/shijian/xingqi works too); turn off if unwanted.",
    "input.candidates.title": "Candidate extras",
    "input.phrases.title": "Symbol candidates",
    "input.phrases.badge": "Input",
    "input.phrases.enable": "Symbol / emoji candidates",
    "input.phrases.hint": "Adds words like \u2191 for shang and \u2713 for dui; they sit near candidate #3 by default and each word can get an explicit position under Manage entries; works in full and double Pinyin.",
    "input.phrases.freqSort": "Rank by use frequency",
    "input.phrases.freqSortHint": "Words without an explicit position climb as you pick them (5 picks can move one to the front for space-bar entry); off keeps them near slot #3. Explicit positions ignore this switch.",
    "input.english.enable": "English word candidates",
    "input.english.hint": "Type english words like github, ios or android right inside Pinyin composing \u2014 no mode switch; works in full and double Pinyin.",
    "input.phrases.wxSlash": "wanxiang / feature guide",
    "input.phrases.wxSlashHint": "After installing the wanxiang Pinyin schema, enable to route / into the engine on the full/double-Pinyin keyboards (/sj offers time characters, /rq date characters \u2014 from the built-in static tables, not wanxiang's dynamic time); the shape-code, T9, handwriting and English keyboards are not supported \u2014 / commits directly there, as it does when off.",
    "input.phrases.manage": "Manage entries",
    "input.phrases.importHint": "Entries from a rime dictionary join the candidates as an overlay (the built-in lexicon stays; original frequencies are not carried). Importing again replaces the previous import.",
    "input.phrases.importBtn": "Pick a file",
    "input.phrases.clearBtn": "Clear imported",
    "input.phrases.confirmClear": "Confirm clear",
    "input.phrases.importedCount": "{0} entries imported",
    "page.phrases": "Symbol candidates",
    "nav.backInput": "Back to Keyboard & input",
    "phrases.list.title": "Entries",
    "phrases.list.empty": "No entries yet \u2014 add one below.",
    "phrases.list.note": "Codes use full Pinyin (single-syllable entries also match double-pinyin keys); tap an entry to edit, \u2715 to delete. Changes apply immediately.",
    "phrases.form.text": "Text (e.g. \u2191 or a word)",
    "phrases.form.rank": "Slot",
    "phrases.form.code": "Code (e.g. shang)",
    "phrases.form.add": "Add",
    "phrases.form.save": "Save changes",
    "phrases.form.cancel": "Cancel",
    "phrases.note.saved": "Saved",
    "phrases.note.deleted": "Deleted",
    "phrases.err.duplicate": "An entry with this text and code already exists",
    "phrases.err.notReady": "Entries are still loading \u2014 try again shortly",
    "phrases.err.limit": "Limit is 200 entries \u2014 remove some first",
    "input.double.title": "Double-pinyin scheme",
    "input.double.badge": "Input",
    "input.double.scheme": "Scheme",
    "input.double.hint": "Takes effect when the keyboard is in Double Pinyin mode.",
    "input.keyboards.install": "Install keyboard",
    "input.keyboards.restoreBundled": "Restore bundled keyboards",
    "input.keyboards.restoreBundledHint": "Reinstall the bundled demo keyboards you deleted (the current keyboard is not switched).",
    "input.keyboards.restoring": "Restoring bundled keyboards\u2026",
    "input.keyboards.restored": "Bundled keyboards restored",
    "input.keyboards.restoredCount": "Restored {count} bundled keyboard(s)",
    "input.keyboards.restoredNone": "No bundled keyboards needed restoring",
    "input.agent.title": "AI keyboard designer",
    "input.agent.guideTitle": "Guide",
    "input.agent.guideAccount": "Get a DeepSeek API key",
    "input.agent.guidePlatform": "Open the DeepSeek platform",
    "input.agent.guideTopUp": "Sign up and sign in. If you need to add funds, start with a small top-up such as CNY 10 where available. Create a key under API Keys and copy it.",
    "input.agent.guideProvider": "Connect to DeepSeek",
    "input.agent.guideProviderText": "Paste your API key and select Confirm. Feelime sends one test request to DeepSeek and saves the setup if the test succeeds.",
    "input.agent.guideConfirm": "Confirm",
    "input.agent.guideStart": "Start",
    "input.agent.guideKeyRequired": "Paste your full DeepSeek API key.",
    "input.agent.guideTesting": "Testing the DeepSeek connection\u2026",
    "input.agent.guideReady": "DeepSeek is ready. You can start customizing.",
    "input.agent.guideSetupFailed": "Setup failed. {error}",
    "input.agent.guideAuth": "Check that you copied the full API key.",
    "input.agent.guideBalance": "Add funds to your DeepSeek account and try again.",
    "input.agent.guideCreate": "Make an 18-key double Pinyin keyboard",
    "input.agent.guideDraftName": "18-key Double Pinyin",
    "input.agent.guideCreateText": "Start from Double Pinyin \u2192 14-key. Try the two example prompts. Count only the letter keys.",
    "input.agent.guideOpenTemplate": "Open the double Pinyin template",
    "input.agent.guidePromptOne": "Turn this draft into a Ziranma double Pinyin keyboard with 18 letter keys. From left to right: QW E R TY U I OP / AS D F GH J KL / ZX C V BN M. Put each group on one key and keep it in the double Pinyin engine. Keep the bottom row and backspace actions.",
    "input.agent.guideReply": "Example reply: U and I are separate. The three rows have 7, 6, and 5 letter keys. Try the preview.",
    "input.agent.guidePromptTwo": "Keep the layout. Set upward swipes on the top row to 1 through 7 and show those digits as hints. Keep voice input on long-pressing space.",
    "input.agent.guideCopy": "Copy this prompt",
    "input.agent.guideFinish": "Count the three rows in Preview. Check that U and I are separate and upward swipes type digits. After installing, select Ziranma under Keyboard & input \u2192 Double Pinyin scheme. Switch to the new keyboard and try ni and hk to find \u4F60 and \u597D.",
    "input.agent.open": "Design a keyboard with AI",
    "input.agent.openHint": "Direct, pinyin or double-pinyin; describe keys and corner labels, try them in the preview, then install or export to share.",
    "input.agent.provider": "Model provider",
    "input.agent.providerBadge": "OpenAI compatible",
    "input.agent.configured": "Configured providers",
    "input.agent.configuredHint": "Save multiple providers; switch to edit each one.",
    "input.agent.providerName": "Name",
    "input.agent.providerNameHint": "Presets default to their identifier; custom providers need a name.",
    "input.agent.newProvider": "\uFF0B New provider",
    "input.agent.deleteProvider": "Delete provider",
    "input.agent.deleteProviderConfirm": "Delete this provider and its key?",
    "input.agent.baseUrlHint": "For example, https://example.com/v1. Addresses without a scheme use HTTPS. With an explicit http:// address, requests and the API key have no TLS protection.",
    "input.agent.transferTitle": "Confirm before sending",
    "input.agent.transferMessage": "Sending to {provider}\n{endpoint}\nThis sends your prompt, keyboard draft (including custom key text), conversation context, and up to 32 preview key interactions. The provider handles this data under its privacy policy.",
    "input.agent.transferHttp": "This endpoint uses HTTP. The content and API key have no TLS protection.",
    "input.agent.transferSend": "Agree and send",
    "input.agent.err.PROVIDER_CHANGED": "The provider endpoint has changed. Review the new address and retry.",
    "input.agent.err.TRANSFER_NOT_CONFIRMED": "The confirmation could not be saved. Please retry.",
    "input.agent.model": "Model",
    "input.agent.context": "Context size",
    "input.agent.contextHint": "Combined input and output budget (tokens)",
    "input.agent.enginePreview": "Trial shows the input stream; install to verify composition and candidates.",
    "input.agent.maxOutput": "Max output",
    "input.agent.keyHint": "Saved keys are prefilled as first/last 4 characters; edit to replace",
    "input.agent.endpoint": "Endpoint: {url}",
    "input.agent.keySaved": "A key is saved; leave blank to keep it",
    "input.agent.saveProvider": "Save",
    "input.agent.clearKey": "Clear key",
    "input.agent.saved": "Provider saved",
    "input.agent.providerDeleted": "Provider deleted",
    "input.agent.chat": "Chat",
    "input.agent.chatBadge": "Design",
    "input.agent.inputHint": "e.g. make a keyboard with Thanks / OK / Got it keys",
    "input.agent.send": "Send",
    "input.agent.cancel": "Cancel",
    "input.agent.thinking": "Generating\u2026",
    "input.agent.undo": "Undo",
    "input.agent.back": "Back",
    "input.agent.model": "Model",
    "input.agent.install": "Install",
    "input.agent.export": "Export",
    "input.agent.preview": "Preview",
    "input.agent.trialHint": "Tap results appear here (read-only; taps are sent with the next message)",
    "input.agent.rev": "v{rev}",
    "input.agent.failed": "Failed: {reason}",
    "input.agent.retry": "Retry",
    "input.agent.history": "History",
    "input.agent.historyHint": "Every change is saved; restoring rolls the conversation back to that version.",
    "input.agent.historyEmpty": "No earlier versions yet",
    "input.agent.historyCurrent": "Current",
    "input.agent.restore": "Restore",
    "input.agent.restoreConfirm": "Restore v{rev}? The conversation rolls back to that version; later turns are removed and the first removed message returns to the input box.",
    "input.agent.restored": "Restored v{rev}",
    "input.agent.applied": "Applied {count} change(s)",
    "input.agent.sessionUnsaved": "The keyboard was updated, but the conversation history could not be saved.",
    "input.agent.installed": "Installed on this device; enable it in the keyboard list",
    "input.agent.exported": "Exported {name}",
    "input.agent.exporting": "Exporting\u2026",
    "input.agent.noProvider": "Configure and save the model provider first",
    "input.agent.emptyDraft": "No keyboard draft yet",
    "input.agent.tabChat": "Chat",
    "input.agent.tabProvider": "Models",
    "input.agent.pickKeyboard": "Choose a keyboard to customize",
    "input.agent.pickKeyboardHint": "Each keyboard keeps its own draft, conversation and undo history. Pick one first.",
    "input.agent.newKeyboard": "+ New",
    "input.agent.createKeyboard": "New keyboard",
    "input.agent.templateHint": "Pick a keyboard type, then a base layout. Direct keys commit literal text; pinyin/double-pinyin keys feed letters to the engine and you pick from candidates.",
    "input.agent.categoryDirect": "Direct",
    "input.agent.categoryPinyin": "Pinyin",
    "input.agent.categoryDouble": "Double Pinyin",
    "input.agent.templateBlank": "Blank",
    "input.agent.templateBlankHint": "Start from scratch and arrange every action",
    "input.agent.templateT9": "T9 grid",
    "input.agent.templateT9Hint": "Tap digits for pinyin, pick characters from candidates",
    "input.agent.templateQwerty": "26-key",
    "input.agent.templateQwertyHint": "Tap lowercase, swipe up for uppercase",
    "input.agent.templatePinyin26": "26-key",
    "input.agent.templatePinyin26Hint": "26 letter keys; candidates come from the pinyin engine",
    "input.agent.templatePinyin14": "14-key",
    "input.agent.templatePinyin14Hint": "Compact layout; candidates come from the pinyin engine",
    "input.agent.templateDp26": "26-key",
    "input.agent.templateDp26Hint": "Candidates follow the current double-pinyin scheme",
    "input.agent.templateDp14": "14-key",
    "input.agent.templateDp14Hint": "Compact layout; candidates follow the current scheme",
    "input.agent.name": "Name",
    "input.agent.short": "Short label",
    "input.agent.shortHint": "Shown on the quick-switch key, up to 4 characters; blank uses the first two.",
    "input.agent.shortBadge": "Short label {short}",
    "input.agent.modelRemove": "Remove",
    "input.agent.modelEmpty": "No models yet; tap Add model to add a row.",
    "input.agent.keySavedPreview": "Key saved (the field shows first/last 4 characters; leave it unchanged to keep)",
    "input.agent.modelRequired": "Add at least one model name",
    "input.agent.providerNameRequired": "Enter a provider name",
    "input.agent.keyIncomplete": "The mask is not a key; paste the full new API key",
    "input.agent.alertTestFailed": "Connection test failed: {error}",
    "input.agent.err.BAD_CONTEXT": "Context size must be greater than 0",
    "input.agent.err.BAD_MAX_OUTPUT": "Max output must be greater than 0 and smaller than the context size",
    "input.agent.err.BAD_URL": "The service address must be an HTTP or HTTPS root URL",
    "input.agent.err.BAD_MODEL": "Invalid model name",
    "input.agent.err.BAD_KEY": "Invalid API key",
    "input.agent.err.BAD_PROTOCOL": "Invalid protocol",
    "input.agent.err.KEY_REBIND": "The address changed; re-enter the key",
    "input.agent.err.NO_KEY": "No API key is saved",
    "input.agent.err.AUTH": "The provider rejected the key (401/403)",
    "input.agent.err.NOT_FOUND": "Model or endpoint not found (404)",
    "input.agent.err.RESPONSE_INVALID": "The response does not match the selected protocol",
    "input.agent.err.TIMEOUT": "Request timed out",
    "input.agent.err.NETWORK": "Network request failed",
    "input.agent.err.RATE_LIMIT": "Provider rate limit (429)",
    "input.agent.err.CONTEXT_TOO_LONG": "Context exceeds the model limit",
    "input.agent.err.TOOL_LOOP": "Too many tool calls",
    "input.agent.err.LAYOUT_UNFINISHED": "Layout changes could not be validated. The original draft was kept.",
    "input.agent.err.OUTPUT_TRUNCATED": "The model hit its output limit. The original draft was kept.",
    "input.agent.err.SESSION_UNSAVED": "Conversation was not saved; reopen this keyboard",
    "input.agent.err.HISTORY_UNAVAILABLE": "This old revision has no conversation snapshot",
    "input.agent.err.NO_PROVIDER": "Model service is not configured",
    "input.agent.err.PROVIDER_UNSAVED": "The settings were not saved",
    "input.agent.inputRequired": "Type what the AI should change first",
    "input.agent.protocol": "Protocol",
    "input.agent.protocolHint": "OpenAI-compatible uses /chat/completions; Anthropic uses /v1/messages.",
    "input.agent.protocolOpenai": "OpenAI-compatible",
    "input.agent.protocolAnthropic": "Anthropic-compatible",
    "input.agent.interactionHint": "Tap keys in the preview to record trial events; they are sent with the next turn and can be copied or cleared.",
    "input.agent.interactionEmpty": "No trial events recorded yet.",
    "input.agent.interactionCopy": "Copy events",
    "input.agent.interactionClear": "Clear events",
    "input.agent.interactionCopied": "Trial events copied",
    "input.agent.interactionCleared": "Trial events cleared",
    "input.agent.createStart": "Create and start chatting",
    "input.agent.copyCurrent": "Duplicate current keyboard",
    "input.agent.copySuffix": "copy",
    "input.agent.duplicate": "Duplicate",
    "input.agent.deleteDraft": "Delete draft",
    "input.agent.deleteDraftConfirm": 'Delete keyboard "{name}"? An installed keyboard on this device is kept.',
    "input.agent.noDrafts": "No custom keyboards yet. Tap New to start from blank or a standard layout.",
    "input.agent.untitled": "Untitled",
    "input.agent.updatedAt": "updated {time}",
    "input.agent.installedBadge": "Installed",
    "input.agent.notInstalledBadge": "Not installed",
    "input.agent.openFailed": "Could not open the keyboard; try again",
    "input.agent.createFailed": "Could not create the keyboard",
    "input.agent.created": 'Created "{name}" \u2014 describe what to change',
    "input.agent.stopFirst": "A reply is still running; stop it before switching keyboards",
    "input.agent.summary": "Earlier conversation compacted ({count} messages)",
    "input.agent.toolCount": "{count} tool call(s)",
    "input.agent.usage": "in {input} / out {output}",
    "input.agent.usageMissing": "{count} call(s) reported no usage",
    "input.agent.statsEmpty": "No conversation stats yet",
    "input.agent.statsTurns": "{count} turn(s)",
    "input.agent.statsUsage": "total in {input} / out {output}",
    "input.agent.statsUnavailable": "provider reported no usage",
    "input.agent.ms": "{n} ms",
    "input.agent.seconds": "{n} s",
    "input.agent.waiting": "Waiting for the model\u2026",
    "input.agent.phaseWaiting": "Waiting for the model\u2026",
    "input.agent.phaseTool": "Editing keys ({tool})\u2026",
    "input.agent.phaseReading": "Reading keyboard references\u2026",
    "input.agent.phaseRepair": "Fixing the model output\u2026",
    "input.agent.toolRead": "read layout",
    "input.agent.toolReplace": "replace layout",
    "input.agent.toolApply": "edit keys",
    "input.agent.stop": "Stop",
    "input.agent.stopped": "Stopped this turn",
    "input.agent.alreadyCommitted": "This turn already finished and was saved",
    "input.agent.jumpLatest": "Jump to latest message",
    "input.agent.rename": "Rename",
    "input.agent.renameSave": "Save name",
    "input.agent.renamed": 'Renamed to "{name}"',
    "input.agent.compact": "Compact context",
    "input.agent.compacting": "Compacting earlier messages\u2026",
    "input.agent.compacted": "Compacted {count} earlier message(s)",
    "input.agent.compactNothing": "Nothing to compact yet",
    "input.agent.preset": "Provider",
    "input.agent.presetHint": "Picks a base URL and common models; everything stays editable.",
    "input.agent.presetCustom": "Custom",
    "input.agent.modelHint": "One model name per row; switch the current model at the top of the chat tab.",
    "input.agent.modelAdd": "\uFF0B New model",
    "input.agent.test": "Test connection",
    "input.agent.testing": "Testing\u2026",
    "input.agent.testOk": "{model} responded \xB7 {ms} ms",
    "input.agent.testFailed": "Test failed: {code}",
    "input.agent.connStatus": "Connection",
    "input.agent.statusUnconfigured": "No model service configured yet.",
    "input.agent.statusUsable": "Key saved for {host}.",
    "input.agent.statusRebind": "Address changed to {host}; re-enter the key before saving.",
    "input.agent.statusMissingKey": "No key saved ({host}).",
    "input.agent.keyRebind": "The address changed; re-enter the key",
    "input.agent.keyNeedsUrl": "Enter the service address before the key",
    "input.agent.noKey": "Save an API key in Model service first",
    "input.agent.noSelection": "Choose a keyboard to customize first",
    "input.agent.clearKeyConfirm": "Clear the saved API key?",
    "input.keyboards.confirmTitle": "Please confirm",
    "common.cancel": "Cancel",
    "common.confirm": "OK",
    "input.keyboards.installHint": "Install a standalone keyboard package from an HTTPS URL or a local ZIP. It is enabled automatically and does not switch the current keyboard.",
    "input.keyboards.installUrl": "Install from URL",
    "input.keyboards.installUrlHint": "Enter a package URL starting with https://",
    "input.keyboards.installFile": "Install from file",
    "input.keyboards.chooseFile": "Choose a keyboard ZIP",
    "input.keyboards.installing": "Downloading and installing\u2026",
    "input.keyboards.installed": "Keyboard installed and enabled",
    "input.keyboards.installFailed": "Keyboard install failed",
    "input.keyboards.signatureWarning": "Signature check failed. Install anyway?",
    "input.keyboards.overwrite": "Replace",
    "input.keyboards.overwriteConfirm": "\u201C{name}\u201D is installed ({oldVersion}). Replace it with {newVersion}?",
    "input.keyboards.sourceBundled": "Bundled",
    "input.keyboards.sourceExternal": "External",
    "input.keyboards.signed": "Signed",
    "input.keyboards.sigInvalid": "Bad signature",
    "input.keyboards.use": "Use",
    "input.keyboards.current": "Current",
    "input.keyboards.remove": "Remove",
    "input.keyboards.removeConfirm": 'Remove keyboard "{name}"?',
    "input.keyboards.removed": "Removed",
    "input.keyboards.switched": "Switched to {name}",
    "input.keyboards.unavailable.hardware": "Hardware keyboard is active",
    "input.keyboards.unavailable.custom-base": "Custom dictionary is incompatible",
    "input.keyboards.unavailable.mode": "This mode is not supported yet",
    "input.keyboards.unavailable.table": "Incompatible with the current dictionary; reinstall this keyboard",
    "input.keyboards.unavailable.engine-data": "Engine data is not ready yet",
    "input.keyboards.unavailable.default": "Unavailable",
    "input.double.ziranma": "Ziranma",
    "input.double.flypy": "Flypy (\u5C0F\u9E64)",
    "input.double.sogou": "Sogou / MSPY",
    "input.double.ziguang": "Ziguang (\u7D2B\u5149)",
    "input.double.note.ziranma": "Initials match full Pinyin (except zh=V, ch=I, sh=U). Zero-initial syllables (a/e) use full Pinyin: \u554A=aa\u3001\u7231=ai\u3001\u5B89=an\u3001\u6069=en\u3001\u4E8C=er.",
    "input.double.note.flypy": "Initials match full Pinyin (except zh=V, ch=I, sh=U). Zero-initial syllables (a/e/o) double the first letter; full Pinyin also works: \u554A=aa\u3001\u7231=ai\u3001\u6069=ef\u3001\u4E8C=er.",
    "input.double.note.sogou": "Initials match full Pinyin (except zh=V, ch=I, sh=U); ing sits on the \u201C;\u201D key (the wide key on the keyboard), \xFC on Y. Zero-initial syllables always start with O: \u554A=oa\u3001\u7231=ol\u3001\u5B89=oj\u3001\u6069=of\u3001\u4E8C=or. Sogou and MSPY share the exact same layout.",
    "input.double.note.ziguang": "The Ziguang (\u7D2B\u5149) layout. zh=U\u3001ch=A\u3001sh=I; ing sits on the \u201C;\u201D key, \xFC on V (ju/qu/xu also take v). Zero-initial syllables always start with O: \u554A=oa\u3001\u7231=op\u3001\u5B89=or.",
    "input.double.mapCaption": "Final key map (finals under each key, double initials bottom-right)",
    "input.custom.title": "Custom keys",
    "input.custom.badge": "Advanced",
    "input.custom.enabled": "Enable the custom symbols page",
    "input.custom.jsonLabel": 'Custom JSON ({"version":1,"rows":[[{"t":"key label","tap":"output","note":"note"}]]})',
    "input.custom.jsonPlaceholder": "Paste custom JSON",
    "input.custom.note": "Saved on this device and applied the next time the keyboard loads.",
    "input.custom.manage": "Manage custom keys",
    "input.custom.badjson": "Invalid JSON \u2014 check the format (version/rows)",
    "page.customkeys": "Custom keys",
    "ck.status.title": "Custom keys",
    "ck.openEditor": "Open editor",
    "ck.openEditor.hint": "Build keys by tapping - no code needed",
    "ck.json.title": "Advanced",
    "ck.json.hint": "The editor covers everyday needs; use JSON for bulk import/export or advanced tricks.",
    "ck.rows.title": "Keys: tap to edit, hold to move/delete",
    "ck.quick.title": "Quick add",
    "ck.quick.title.hint": "Tap a key to edit it, hold to rearrange; tap \uFF0B to add.",
    "ck.edit.title": "Edit key",
    "ck.apply": "Apply",
    "ck.save": "Save",
    "ck.add": "\uFF0B",
    "ck.f.t": "Label",
    "ck.f.t.hint": "Text shown on the key",
    "ck.f.action": "Tap action",
    "ck.f.mode": "Type",
    "ck.f.mode.text": "Text",
    "ck.f.mode.single": "Key",
    "ck.f.mode.combo": "Combo",
    "ck.f.mode.advanced": "Adv",
    "ck.f.mode.open": "Open",
    "ck.f.mode.setting": "Settings",
    "ck.f.mode.panel": "Panel",
    "ck.f.kind": "Type",
    "ck.lang.title": "Language keyboards",
    "ck.t9.title": "Keyboard symbol strips",
    "ck.t9.entryT9": "T9 nine-key strip",
    "ck.t9.entryStroke": "Stroke keyboard strip",
    "ck.t9.entryInk": "Handwriting strip",
    "ck.t9.entryNumpad": "Number pad strip",
    "ck.t9.pageTitleT9": "T9 strip",
    "ck.t9.pageTitleStroke": "Stroke strip",
    "ck.t9.pageTitleInk": "Handwriting strip",
    "ck.t9.pageTitleNumpad": "Number pad strip",
    "ck.t9.hintT9": "Symbols in the left column of the nine-key keyboard when idle. Drag \u2261 to reorder, tap \u2715 to remove; while typing the column shows pinyin syllables instead.",
    "ck.t9.hintStroke": "Symbols in the stroke keyboard's left column. Drag \u2261 to reorder, tap \u2715 to remove.",
    "ck.t9.hintInk": "Symbols in the handwriting keyboard's scrolling column. Drag \u2261 to reorder, tap \u2715 to remove.",
    "ck.t9.hintNumpad": "Symbols in the number pad's left column (long-press 123). Drag \u2261 to reorder, tap \u2715 to remove.",
    "ck.t9.drag": "Drag to reorder",
    "ck.t9.resetConfirm": "Restore the default symbols and order for this strip?",
    "ck.t9.lastOne": "Keep at least one symbol",
    "ck.t9.resetOne": "Reset",
    "ck.t9.addLabel": "Add symbol",
    "ck.t9.addPlaceholder": "Symbol",
    "ck.t9.addBtn": "Add",
    "ck.t9.limitHint": "Up to 24 symbols",
    "ck.t9.up": "Move up",
    "ck.t9.down": "Move down",
    "ck.t9.remove": "Remove",
    "ck.t9.defaultSummary": "Default",
    "ck.t9.sameAsDefault": "Same as default",
    "ck.lang.pinyin": "Pinyin (26-key)",
    "ck.lang.dp": "Double Pinyin",
    "ck.lang.flypy": "Shape-code keyboard",
    "ck.lang.hintShape": "Tapping letters still enters shape codes. Tap a key in the preview to edit its hint and swipe actions.",
    "ck.lang.english": "English",
    "ck.lang.french": "French",
    "ck.lang.russian": "Russian",
    "ck.lang.t9": "Nine-key pad",
    "ck.lang.t9SymL": "Left symbol",
    "ck.lang.t9SymR": "Right symbol",
    "ck.lang.slotTap": "Tap",
    "ck.lang.t9DefTap": "Default \xB7 symbol row",
    "ck.lang.t9Def1Up": "Default \xB7 literal 1",
    "ck.lang.t9Def1Down": "Default \xB7 none",
    "ck.lang.t9DefUp": "Default \xB7 literal {0}",
    "ck.lang.t9DefDown": "Default \xB7 middle letter (7/9 split)",
    "ck.lang.t9OneNote": "The 1 key opens the symbol row by default (@ # . * + - _ / =).",
    "ck.lang.hintT9": "Tap keys 1-9 to customize: key 1's tap, long-press symbols and up/down flicks; letter groups and digit taps stay unchanged.",
    "ck.lang.hint2T9": "0/space and backspace are fixed.",
    "ck.err.t9Syms": "Both symbols are required (1-3 characters each)",
    "ck.lang.count": "{count} keys customized",
    "ck.lang.default": "Default",
    "ck.lang.hint1": "Tap a letter or the comma key to customize its hint and flick actions; layout, tap and long-press stay unchanged.",
    "ck.lang.hint2": "Split / backspace / 123 / CN-EN / enter are fixed; space long-press keeps its global action.",
    "ck.lang.reset": "Reset all",
    "ck.lang.resetDone": "Reset (remember to save)",
    "ck.lang.editTitle": "Edit key {0}",
    "ck.lang.editKey": "Customize key {0}",
    "ck.lang.editPunct": "Customize comma key",
    "ck.lang.lock": "Types letter {0} \xB7 tap & long-press fixed",
    "ck.lang.lockPunct": "Types comma \xB7 tap & long-press fixed",
    "ck.lang.alt": "Hint",
    "ck.lang.altPlaceholder": "Default: {0}",
    "ck.lang.altAsUp": "Swipe up to type the hint",
    "ck.lang.slotUp": "\u2197 Flick up",
    "ck.lang.slotDown": "\u2198 Flick down",
    "ck.lang.defUp": "Default \xB7 uppercase {0}",
    "ck.lang.defDown": "Default \xB7 hint character",
    "ck.lang.shiftKey": "split",
    "ck.lang.cnEn": "\u4E2D/EN",
    "ck.sym.title": "Symbol keyboard",
    "ck.sym.entry": "\u201CCustom\u201D symbol tab",
    "ck.category.title": "Symbol categories",
    "ck.category.hint": "Drag the handle to reorder tabs. Hidden tabs can be shown again, and built-in symbols can be edited and restored.",
    "ck.category.add": "Add category",
    "ck.category.name": "Category name",
    "ck.category.values": "Symbols",
    "ck.category.valuesHint": "Separate keys with spaces. Start a new line to create a new keyboard row, with up to 10 keys per row. Text without spaces becomes one key.",
    "ck.category.drag": "Drag to reorder {name}",
    "ck.category.show": "Show",
    "ck.category.hide": "Hide",
    "ck.category.removeFromPanel": "Remove from panel",
    "ck.category.restoreToPanel": "Restore to panel",
    "ck.category.edit": "Edit",
    "ck.category.default": "Open to",
    "ck.category.hidden": "{name} (hidden)",
    "ck.category.restoreConfirm": "Restore the original keys for {name}?",
    "ck.category.clearCustomConfirm": "Restoring the original keys for Custom will clear its keys.",
    "ck.category.restoreSymbols": "Restore original keys",
    "ck.category.delete": "Delete category",
    "ck.category.deleteTitle": "Delete category",
    "ck.category.deleteConfirm": 'Delete custom category "{name}"? This cannot be undone.',
    "ck.category.deleted": "Deleted",
    "ck.category.valuesZh": "Chinese symbols",
    "ck.category.valuesEn": "English symbols",
    "ck.category.nameRequired": "Enter a category name (up to 18 characters).",
    "ck.category.restore": "Restore default order and visibility",
    "ck.category.invalid": "Enter 1\u2013{limit} keys per list, with up to 10 keys per row and 24 characters per key.",
    "ck.category.failed": "Could not save categories",
    "ck.category.saved": "Saved",
    "ck.category.common": "Common",
    "ck.category.custom": "Custom",
    "ck.category.recent": "Recent",
    "ck.category.quote": "Quotes",
    "ck.category.money": "Currency",
    "ck.category.math": "Math",
    "ck.category.special": "Special",
    "ck.category.boxdraw": "Box drawing",
    "ck.category.arrows": "Arrows",
    "ck.category.num": "Numbers",
    "ck.category.pinyin": "Pinyin",
    "ck.category.hira": "Hiragana",
    "ck.category.kata": "Katakana",
    "ck.category.greek": "Greek",
    "ck.sym.hint": "Tap to edit, long-press to move/delete",
    "ck.sym.pageTitle": "\u201CCustom\u201D symbol tab",
    "ck.f.mode.def": "Keyboard default",
    "ck.f.mode.none": "Off",
    "ck.f.mode.op": "Action",
    "ck.f.op": "Action",
    "ck.op.undo": "Undo",
    "ck.op.redo": "Redo",
    "ck.op.cut": "Cut",
    "ck.op.copy": "Copy",
    "ck.op.paste": "Paste",
    "ck.op.selectAll": "Select all",
    "ck.op.share": "Share selected text",
    "ck.op.clear": "Clear editor",
    "ck.op.cursorLeft": "Cursor left by word",
    "ck.op.cursorRight": "Cursor right by word",
    "ck.op.lineStart": "Line start",
    "ck.op.lineEnd": "Line end",
    "ck.spaceTitle": "Hold-space action",
    "ck.space.edit": "Edit action",
    "ck.space.face": "Space key label",
    "ck.space.faceHint": "Shown on the space bar (e.g. \u{1F4CB}, up to 8 chars)",
    "ck.space.hint": "A 350ms press on the space bar runs this action; Voice is hold-to-talk, others fire once.",
    "ck.f.panel.pick": "Which panel to open",
    "ck.f.text": "Text to type, e.g. :w or me@example.com",
    "ck.f.mods": "Mods",
    "ck.f.key": "Key",
    "ck.f.open.uri": "Link",
    "ck.f.setting.pick": "Setting to open",
    "ck.f.open.placeholder": "e.g. doubao:// or https://example.com",
    "ck.f.open.presets": "Presets",
    "ck.f.open.presetPick": "Pick a preset\u2026",
    "ck.f.open.hint": "App deeplinks (app must be installed) or web addresses; tapping switches to the target app and hides the keyboard. intent:// etc. are not allowed; requires keyboard 3.73.22+.",
    "ck.f.dsl": "DSL (e.g. [esc]ggVGD or [open:doubao://])",
    "ck.help.aria": "DSL help",
    "ck.help.dsl": "<b>Write what should happen, in order:</b><br>\xB7 Type text: just write it, e.g. <code>:w</code>, <code>me@example.com</code><br>\xB7 One key: bracket it, e.g. <code>[esc]</code>, <code>[f5]</code>, <code>[backspace]</code><br>\xB7 Combos: <code>[ctrl+s]</code> (save), <code>[alt+f4]</code><br>\xB7 Open an app/web page: <code>[open:doubao://]</code>, <code>[open:https://translate.google.com]</code><br>\xB7 Sequences: <code>[esc]ggVGD</code> = Vim delete the whole file: <code>[esc]ggVGD</code><br>\xB7 Key names: esc, tab, enter, space, backspace, del, arrows, home, end, pgup, pgdn, f1-f12, letters, digits; modifiers: ctrl, alt, shift, win.",
    "ck.f.span": "Width",
    "ck.f.color": "Color",
    "ck.color.default": "Default",
    "ck.color.custom": "Custom",
    "ck.color.hex": "Hex",
    "ck.color.hexLabel": "Keycap color code",
    "ck.color.hue": "Hue",
    "ck.color.sat": "Saturation",
    "ck.f.note": "Note",
    "ck.f.note.hint": "Shown on long-press",
    "ck.editBar.hint": "Drag to move, tap \xD7 to delete",
    "ck.editBar.done": "Done",
    "ck.common": "Common",
    "ck.common.hint": "Pick one to prefill, tweak, apply",
    "ck.err.t": "Key face is required",
    "ck.err.tap": "Tap action is required",
    "ck.err.open": "Link must be an http(s) web address or an app link like doubao://, with no spaces",
    "ck.err.setting": "Pick a setting first",
    "ck.err.panel": "Invalid panel target",
    "ck.err.tapLong": "Tap action exceeds 128 characters (link too long) - please use a shorter link",
    "ck.note.saved": "Saved; applied the next time the keyboard loads",
    "ck.note.deleted": "Deleted",
    "ck.row": "Row {n}",
    "ck.none": "(empty)",
    "ck.align.aria": "Row alignment",
    "ck.align.left": "L",
    "ck.align.center": "C",
    "ck.align.right": "R",
    "ck.dirty": "Unsaved changes",
    "ck.back.title": "Editing keys",
    "ck.back.text": "Still in edit mode (drag to move, tap \xD7 to delete). Discard editing or continue?",
    "ck.back.go": "Discard editing",
    "ck.back.stay": "Keep editing",
    "ck.del.title": "Delete key",
    "ck.del.confirm": 'Delete "{t}"?',
    "ck.del.go": "Delete",
    "ck.del.cancel": "Cancel",
    "ck.add.aria": "Add a key to row {n}",
    "ck.newTitle": "New key",
    "ck.cancel": "Cancel",
    "ck.confirmLeave": "You have unsaved changes. Leave anyway?",
    "ck.confirmLeaveTitle": "Unsaved changes",
    "ck.leaveGo": "Discard and leave",
    "ck.leaveStay": "Stay",
    "input.keyboards.title": "Keyboard selection",
    "input.keyboards.manage": "Manage keyboards & quick switch",
    "input.keyboards.manageHint": "Which keyboards appear in the long-press menu, and the quick-switch pair.",
    "input.keyboards.badge": "Menu",
    "input.keyboards.enable": "Keyboards listed in the long-press menu",
    "input.keyboards.hint": "Checked keyboards appear in the mode-key long-press menu; row order is the menu order (arrow buttons). Unchecked ones can be re-enabled from that menu. Applies immediately.",
    "input.keyboards.drag": "Drag to reorder",
    "input.keyboards.moveUp": "Move up",
    "input.keyboards.moveDown": "Move down",
    "input.keyboards.pairA": "Quick switch \xB7 first",
    "input.keyboards.pairB": "Quick switch \xB7 second",
    "input.keyboards.pairHint": "The switch key toggles between these two; pick your two most-used keyboards.",
    "input.keyboards.saved": "Saved; the keyboard applies it immediately",
    "input.feel.bubbleLinger": "Bubble linger",
    "input.feel.bubbleLingerHint": "How long the bubble stays after release; 0 hides it instantly.",
    "input.feel.toastMs": "Toast duration",
    "input.feel.toastMsHint": "How long on-keyboard notices stay up, 300-10000 ms; default 1600. Multiline notices may stay up to 50% longer.",
    "search.placeholder": "Search settings: height, bubble, double-pinyin, lexicon\u2026",
    "search.noResults": "No matching settings",
    "action.saveCustom": "Save custom layout",
    "action.insertTemplate": "Insert practical template",
    "action.insertTemplateDev": "Developer template",
    "action.viewDocs": "View guide",
    "voice.models.title": "Microphone & voice models",
    "voice.models.badge": "Voice",
    "voice.backend.label": "Model source",
    "voice.backend.auto": "Prefer app models",
    "voice.backend.remote": "Downloaded models",
    "voice.backend.hint": "Changes apply to the next recording. After selecting downloaded models, download any missing models below before recording.",
    "japanese.source": "Download source",
    "voice.downloadSource.label": "Model download source",
    "voice.downloadSource.pick": 'Tap an option to save it; "Speed test" compares latency',
    "voice.downloadSource.speedTest": "Speed test",
    "voice.downloadSource.testing": "Testing\u2026",
    "voice.downloadSource.gitee": "Gitee mirror",
    "voice.tiny.size": "Download {download}, installed size {installed}",
    "voice.tiny.language": "Speech language",
    "voice.tiny.pc": "Download on a computer",
    "voice.tiny.help": "Copy either link, download the .tzf.gz file on a computer and transfer it to your phone. Import it under model management below without extracting it.",
    "voice.tiny.hint": "Choose one language per recording. Packs download on demand. Final results only by default.",
    "voice.tiny.streaming": "Streaming recognition",
    "voice.tiny.streamingHint": "When off, text appears at sentence breaks or when you stop. Turn on for a live preview followed by corrections.",
    "voice.tiny.copy": "Copy {name} link",
    "voice.downloadSource.modelscope": "ModelScope",
    "voice.downloadSource.huggingface": "Hugging Face",
    "voice.downloadSource.github": "GitHub direct",
    "voice.downloadSource.ghproxy": "GitHub (gh-proxy)",
    "voice.downloadSource.fastest": "fastest \u2713",
    "voice.downloadSource.unavailable": "unavailable",
    "voice.downloadSource.custom": "Custom source",
    "voice.downloadSource.customPlaceholder": "For example: https://example.com/download/handwriting/ (one model's channel directory)",
    "voice.downloadSource.save": "Save custom source",
    "voice.downloadSource.hint": "Automatic mode compares download speeds. Files are verified after transfer.",
    "voice.holdSpace": "Hold space",
    "voice.holdSpaceHint": "What a long-press on the space bar does; Voice shows the mic glyph, Off disables the hold.",
    "voice.hold.voice": "Voice input",
    "voice.hold.clipboard": "Clipboard panel",
    "voice.hold.favorites": "Phrases panel",
    "voice.hold.emoji": "Emoji panel",
    "voice.hold.edit": "Quick edit panel",
    "voice.hold.control": "Control-key layer",
    "voice.hold.custom": "Custom keys panel",
    "voice.hold.none": "Off",
    "voice.mic.permission": "Microphone permission",
    "voice.mic.hint": "Required for voice input; processing stays on this device",
    "voice.mic.action": "Allow",
    "voice.models.note": "The full package includes the X-ASR 2026 sentence model. Streaming is an optional download. The thin package downloads models for your mode. Standard is available separately.",
    "voice.asr.title": "Voice recognition options",
    "voice.asr.badge": "Recognition",
    "voice.asr.stripPeriod": "Remove final periods",
    "voice.asr.compactSingleLetters": "Remove spaces next to single letters",
    "voice.asr.compactSingleLettersHint": "Applies next to Chinese characters or digits, such as \u4E1C\u98CE\u8DEFA\u5E62 and 123456X.",
    "voice.asr.idleUnload": "Release speech models when idle",
    "voice.asr.idleUnloadHint": "Off by default. Release after 5 idle minutes; the next recording reloads the models.",
    "voice.asr.echoCancellation": "Echo cancellation & noise suppression",
    "voice.asr.echoCancellationHint": "Off by default. Uses voice communication input with system AEC and noise suppression to reduce speaker bleed.",
    "voice.asr.stripHint": "Question and exclamation marks stay; turn off to keep model output unchanged",
    "voice.asr.numItn": "Write numbers as digits",
    "voice.asr.numItnHint": "Quantities, dates, amounts and decimals convert automatically (\u4E09\u4E2A \u2192 3\u4E2A); off by default",
    "voice.asr.numItnForceAll": "Force all numbers to digits",
    "voice.asr.numItnForceAllHint": "Off by default. Skip context filtering and convert every Chinese number to Arabic digits.",
    "voice.asr.engine.label": "Speech recognition engine",
    "voice.asr.engine.default": "Standard engine",
    "voice.asr.engine.xasr": "X-ASR engine",
    "voice.asr.engine.hintDefault": "Standard engine: streaming recognition shows words as you speak, Paraformer corrects each full sentence after a pause, then punctuation is added. Hotwords supported.",
    "voice.asr.engine.hintXasr": "X-ASR engine: bilingual models with built-in punctuation. Two-pass by default; streaming-only and sentence-only modes load just one model. Hotwords supported; spell digits out in hotwords.",
    "voice.asr.engine.hintMissing": "The X-ASR engine's speech models are not downloaded; the standard engine is still in use. Download \u201CX-ASR engine speech models\u201D below.",
    "voice.asr.engine.hintLoadFailed": "The X-ASR engine's speech models failed to load last time; if it fails again, the standard engine is used instead. Delete and download it again, or switch back to the standard engine.",
    "voice.asr.mode.label": "Recognition mode",
    "voice.asr.mode.twoPass": "Two-pass",
    "voice.asr.mode.streamingOnly": "Streaming only",
    "voice.asr.mode.finalOnly": "Sentence only",
    "voice.asr.mode.hint": "Two-pass previews and then corrects each sentence. Streaming-only skips the sentence and punctuation models. Sentence-only skips streaming, outputs at pauses or Stop, and splits long recordings. Download only the models needed.",
    "voice.asr.lastEngine.never": "No recording yet. A switch takes effect on the next recording; an engine already in memory starts at once without reloading.",
    "voice.asr.lastEngine.used": "Last recording used: {engine} ({time}). A switch takes effect on the next recording; an engine already in memory starts at once without reloading.",
    "voice.asr.hotwordsLabel": "Hotwords (one per line; Chinese or English; recognition gives these words priority)",
    "voice.asr.hotwordsFinalOnly": "Hotwords (not active in Standard sentence-only mode; saved words are kept)",
    "voice.asr.hotwordsWeightHint": 'A word keeps being misrecognized? Append ":number" for a stronger pull, e.g. \u59DA\u7A0B:10. Range 1-20 (one decimal at most), omitted = default strength; too high may duplicate the word or misrecognize others - lower it then.',
    "voice.asr.hotwordsPlaceholder": "For example:\n\u502A\u59AE\n\u59DA\u7A0B:10 \u2190 stronger pull when misrecognized\nGPU",
    "action.saveAsr": "Save recognition options",
    "update.title": "Keyboard updates",
    "update.badge": "Update",
    "update.note": "Only keyboard HTML/CSS/JS are replaced. The engine, dictionaries, and voice models stay untouched.",
    "update.sourceLabel": "Update source (metainfo.json)",
    "update.sourcePlaceholder": "https://example.com/feelime/metainfo.json",
    "update.autoCheck": "Check for updates when settings opens",
    "update.autoCheckHint": "At most once a day; clearing the source disables automatic checks",
    "update.urlLabel": "Keyboard package URL (network download)",
    "update.urlPlaceholder": "https://example.com/feelime-keyboard.zip",
    "action.checkUpdate": "Check for updates",
    "action.install": "Download and install",
    "action.importLocal": "Import local ZIP",
    "action.restore": "Restore built-in",
    "update.localHint": "Importing a local ZIP needs no network; its signature and compatibility are still verified.",
    "update.unsigned": "\u26A0 An unsigned keyboard has IME access (debug builds only)",
    "update.sigConfirmed": "\u26A0 Active keyboard: signature unverified (manually confirmed)",
    "page.backup": "Backup & restore",
    "backup.title": "Backup & restore",
    "backup.badge": "Backup",
    "backup.note": "Pack settings, saved phrases, custom keys and input lexicons into one editable JSON file for device migration.",
    "backup.export": "Export data",
    "backup.import": "Import data",
    "backup.consent.title": "Confirm overwrite",
    "backup.consent.badge": "Overwrite",
    "backup.consent.message": "Importing overwrites your current settings, saved phrases, custom keys and lexicons. This cannot be undone. Continue?",
    "backup.consent.cancel": "Cancel",
    "webdav.title": "Cloud backup (WebDAV)",
    "webdav.note": "Uploads backups to your own WebDAV server (e.g. Jianguoyun). Each backup is a new timestamped file - history is never overwritten; pick one from the list to restore. Credentials stay on this device and never travel inside backups.",
    "webdav.urlLabel": "Server URL",
    "webdav.dirLabel": "Subdirectory",
    "webdav.dir": "feelime-backup",
    "webdav.dirHint": "Backups are stored under this subdirectory of the server URL. Some providers (e.g. Jianguoyun) cannot store files in the root, so keeping a subdirectory is recommended; leave empty to use the root.",
    "webdav.providerLabel": "Provider",
    "webdav.provider.jg": "Jianguoyun",
    "webdav.provider.inf": "InfiniCLOUD",
    "webdav.provider.nc": "Nextcloud / Synology",
    "webdav.provider.custom": "Custom\u2026",
    "webdav.url": "https://dav.jianguoyun.com/dav/feelime/",
    "webdav.userLabel": "Username",
    "webdav.user": "Username",
    "webdav.passLabel": "App password",
    "webdav.pass": "App password (not the login password)",
    "webdav.save": "Save & test",
    "webdav.backup": "Back up now",
    "webdav.restoreBtn": "Restore from cloud",
    "webdav.backupModal.title": "Back up to cloud",
    "webdav.backupModal.hint": "Your settings, saved phrases, and user dictionaries will be uploaded to the WebDAV server you configured. You can delete the backup from that server.",
    "webdav.backupModal.nameLabel": "Backup file name",
    "webdav.backupModal.go": "Start backup",
    "webdav.backupModal.dup": "\u26A0 A file with this name already exists in the cloud; saving will overwrite it",
    "webdav.backupModal.dupBtn": "Overwrite existing file",
    "webdav.backupModal.unknownDup": "Could not check the cloud for duplicates; if the name exists, the server will reject the upload",
    "webdav.backupModal.sending": "Uploading\u2026",
    "webdav.backupModal.badName": "The name must start with feelime-backup- and end with .json, with no /, space or +",
    "webdav.restoreModal.title": "Restore from cloud",
    "webdav.restoreModal.back": "Back",
    "webdav.empty": "No cloud backups yet.",
    "webdav.consent.title": "Confirm restore",
    "webdav.consent.message": "Restoring overwrites current settings, favorites, custom keys and dictionaries. This cannot be undone. Continue?",
    "webdav.consent.confirm": "Restore this backup",
    "webdav.note.testing": "Testing connection\u2026",
    "webdav.note.ok": "Connection OK",
    "webdav.note.backupOk": "Backed up: {0}",
    "webdav.note.restoreOk": "Restored: {0}",
    "webdav.note.listing": "Fetching cloud list\u2026",
    "webdav.note.backing": "Backing up\u2026",
    "webdav.note.restoring": "Downloading and restoring\u2026",
    "webdav.err.AUTH": "Auth failed: wrong username or password",
    "webdav.err.NOT_FOUND": "URL not found (check the path)",
    "webdav.err.NO_DAV": "This URL does not speak WebDAV",
    "webdav.err.EMPTY_URL": "Enter the server URL first",
    "webdav.err.BAD_LIST": "Cannot read the WebDAV listing. Check the server URL and directory.",
    "webdav.err.NETWORK": "Network error",
    "webdav.err.TOO_LARGE": "File exceeds the size limit",
    "webdav.err.TOO_LONG": "Input too long",
    "webdav.err.BAD_NAME": "Invalid backup name",
    "webdav.err.CONFLICT": "A file with this name already exists in the cloud",
    "webdav.err.RESTORE_FAILED": "Restore failed: the backup content failed validation",
    "webdav.err.INTERNAL": "Internal error",
    "webdav.err.GENERIC": "Operation failed",
    "webdav.size.kb": "{0} KB",
    "backup.consent.confirm": "Choose a file",
    "backup.done.export": "Exported to the chosen location.",
    "backup.done.import": "Import complete; applying changes.",
    "backup.failed.export": "Export failed",
    "backup.failed.import": "Import failed",
    "backup.error.FORMAT": "The file is not valid JSON.",
    "backup.error.KIND": "This is not a Feelime backup file.",
    "backup.error.SCHEMA": "A setting in this backup has an invalid type or value.",
    "backup.error.STORES": "The backup contains invalid keyboard settings.",
    "backup.error.VERSION": "The backup is from a newer version; update Feelime first.",
    "backup.error.IO_ERROR": "Could not read or write the file.",
    "backup.error.PATH": "The backup contains unsafe paths and was rejected.",
    "backup.error.BASE64": "The lexicon data in the backup is corrupted.",
    "kbSig.title": "Keyboard package signature mismatch",
    "kbSig.badge": "Security",
    "kbSig.message": 'This keyboard package was not signed with the official release key (it may be self-modified or third-party). After importing it runs marked as "signature unverified" and survives restart.',
    "kbSig.cancel": "Cancel",
    "kbSig.confirm": "Import anyway",
    "about.versionTitle": "Version information",
    "about.badge": "Info",
    "action.copyVersion": "Copy version info",
    "action.appStore": "View app on Google Play",
    "action.githubRepo": "GitHub repository",
    "action.githubIssues": "Report an issue",
    "action.feishuGroup": "Join the Feishu group",
    "action.checkUpdate": "Check for updates",
    "action.checkUpdatePlay": "Update on Google Play",
    "action.dlThin": "Download thin build",
    "action.dlFull": "Download full build",
    "update.checking": "Checking for updates\u2026",
    "update.upToDate": "Up to date (v{0})",
    "update.available": "New version v{0} available (current v{1}). Download:",
    "update.failed": "Update check failed. Try again later, or visit GitHub Releases.",
    "about.copyHint": "Paste this when reporting a problem. The copied report is marked sensitive and is kept out of keyboard clipboard history.",
    "about.offlineHint": "Typing, suggestions, and speech recognition run on device. Optional AI customization and WebDAV backups send the relevant content to the services you choose.",
    "about.privacyPolicy": "Privacy policy",
    "about.noticesTitle": "Third-party licenses & components",
    "about.legalBadge": "Licenses",
    "about.expandNotices": "Show full notices",
    "about.openLicenses": "Open-source licenses & credits",
    "about.openLicensesHint": "Components \xB7 Upstream links \xB7 Full notices",
    "page.licenses": "Licenses & credits",
    "nav.backAbout": "Back to about",
    "licenses.self.title": "This app's license",
    "licenses.self.note": "Feelime as a whole is offered under GPL-3.0: the built-in Chinese base lexicon comes from rime-frost (also GPL-3.0), and the corresponding source is the app's source repository.",
    "licenses.components.title": "Credits",
    "licenses.components.badge": "Open source",
    "licenses.thanks": "Feelime stands on the shoulders of these open-source projects; tap a link to visit the upstream.",
    "licenses.full.title": "Full notices",
    "licenses.cmp.frost": "Chinese base lexicon (re-curated word frequencies)",
    "licenses.cmp.librime": "Chinese input engine (bundles Boost/OpenCC/marisa-trie etc.)",
    "licenses.cmp.rimedata": "Rime schemas & data files",
    "licenses.cmp.sherpa": "Offline speech recognition runtime & models",
    "licenses.cmp.mozc": "Japanese engine (Abseil/Protobuf/zlib bundled)",
    "licenses.cmp.hunspell": "Spell checking (FR/RU dictionaries bundled)",
    "licenses.cmp.okhttp": "Networking for model downloads (online only while downloading)",
    "licenses.cmp.othersName": "Other bundled dependencies",
    "licenses.cmp.others": "Commons Compress, yaml-cpp, LevelDB, RapidJSON etc. \xB7 see the full notices below",
    "test.title": "Type a test sentence",
    "test.badge": "Test",
    "test.placeholder": "Tap here to wake Feelime and try it",
    "test.note": "Text stays in this editor.",
    "model.builtIn": "Included with the app",
    "model.transferSize": "Download {download} (archive includes extra files)\nInstalled size {installed}",
    "model.installed": "Downloaded and verified",
    "model.downloading": "Downloading {percent}%",
    "model.downloadingBytes": "Downloading {percent}% ({done} / {total})",
    "model.broken": "File is invalid; download again",
    "model.missing": "Not downloaded (about {size})",
    "model.download": "Download",
    "model.cancel": "Cancel",
    "model.remove": "Delete",
    "model.redownload": "Download again",
    "model.import": "Import model file",
    "model.importOne": "Import one model",
    "model.importing": "Reading model file\u2026",
    "model.memberDownloading": "Downloading\u2026",
    "model.partial": "Partly ready ({ready}/{total})",
    "model.memberError": "{name}: {message}",
    "model.importValidating": "Verifying model file\u2026",
    "model.importInstalling": "Installing verified model\u2026",
    "model.importFormat": "Only official tar.bz2 or zip archives matching the built-in model list are accepted.",
    "model.title.streaming": "Streaming speech recognition (Chinese/English)",
    "model.title.final": "Full-sentence correction",
    "model.title.punctuation": "Chinese-English punctuation restoration",
    "model.consent.title": "Confirm download",
    "model.consent.badge": "Data notice",
    "model.consent.message": "\u201C{name}\u201D is about {bytes}. Your current network may incur data charges. Continue?",
    "model.consent.cancel": "Cancel",
    "model.consent.confirm": "Continue download",
    "update.sourceBuiltIn": "Built-in APK",
    "update.sourceHot": "Hot-updated version",
    "update.version": "Version: {value}",
    "update.hash": "Content hash: {value}\u2026",
    "update.state": "Status: {value}",
    "update.lastError": "Latest error: {value}",
    "update.lastSuccess": "Last success: {value}",
    "update.sourceStatus": "Update source: {value}",
    "update.sourceDefault": "Official default",
    "update.sourceCustom": "User configured",
    "update.sourceDisabled": "Disabled",
    "update.states.BUILT_IN": "Built-in",
    "update.states.DOWNLOADING": "Downloading",
    "update.states.VERIFYING": "Verifying",
    "update.states.CHECKING_COMPATIBILITY": "Checking compatibility",
    "update.states.READY": "Ready",
    "update.states.ACTIVE": "Active",
    "update.states.ACTIVATING": "Activating",
    "update.states.ROLLED_BACK": "Rolled back",
    "update.states.FAILED": "Failed",
    "about.appVersion": "App version",
    "about.activeKeyboard": "Keyboard version (current)",
    "about.builtInKeyboard": "Keyboard version (built-in)",
    "about.device": "Device",
    "about.android": "System version",
    "about.androidValue": "Android {release} (API {sdk})",
    "about.inputStats": "Characters typed",
    "about.inputStatsValue": "Today {today} \xB7 Total {total}",
    "note.saved": "Saved",
    "note.copied": "Copied",
    "custom.none": "No custom keys",
    "custom.count": "{count} custom keys",
    "error.INVALID_CUSTOM_JSON": "The custom JSON format is invalid.",
    "error.INVALID_DP_SCHEME": "Invalid double-pinyin scheme.",
    "input.ink.title": "Handwriting",
    "input.ink.badge": "Hand",
    "input.ink.delay": "Pause before recognition",
    "input.ink.delayHint": "How long to wait after the pen lifts before recognizing; pick Slow if you write slowly, Fast if it fires too eagerly.",
    "input.ink.live": "Live (per stroke)",
    "input.ink.fast": "Fast (~300 ms)",
    "input.ink.standard": "Standard (~600 ms)",
    "input.ink.slow": "Slow (~1200 ms)",
    "input.feel.title": "Keyboard feel",
    "input.feel.badge": "Tuning",
    "input.feel.pad": "Bottom padding",
    "input.feel.padHint": "Blank strip under the keys; 0 keeps the keyboard flush with the screen (terminal use). Saved per orientation to compensate gesture bars or OEM IME buttons.",
    "page.landscape": "Landscape display",
    "input.landscape.title": "Landscape display",
    "input.landscape.badge": "Landscape",
    "entry.landscape.title": "Landscape display",
    "entry.landscape.subtitle": "Cutout safe area \xB7 height ceiling \xB7 opacity",
    "input.landscape.safeArea": "Keep side safe areas",
    "input.landscape.safeAreaHint": "The keyboard background fills the full short edge including the cutout, while the keys avoid it; off lets keys fill it too.",
    "input.landscape.ceil": "Height ceiling",
    "input.landscape.ceilHint": "Maximum share of the screen height the landscape keyboard may take (40%\u2013100%).",
    "input.floating.opacity": "Floating keyboard opacity",
    "input.floating.opacityHint": "Lower it to see content through the floating keyboard in either orientation.",
    "input.voiceButton.opacity": "Floating voice button opacity",
    "input.voiceButton.opacityHint": "Applies to both floating and edge buttons. The stop button stays opaque while recording.",
    "input.landscape.opacity": "Overall opacity",
    "input.landscape.opacityHint": "Opacity of the whole landscape keyboard (background included); lower it to see the content underneath.",
    "input.feel.padPortrait": "Bottom padding \xB7 Portrait",
    "input.feel.padLandscape": "Bottom padding \xB7 Landscape",
    "input.feel.padLandscapeHint": "Saved separately from portrait.",
    "input.feel.candFont": "Candidate text size",
    "input.feel.candFontHint": "Size of the candidate words (80%-150%); keyboard row height is unchanged.",
    "input.feel.keycapFont": "Keycap text size",
    "input.feel.keycapFontHint": "Size of the keycap labels (50%-150%); row height is unchanged. Oversized labels are clamped under the superscripts.",
    "input.feel.userFont": "Keyboard font",
    "input.feel.userFontHint": "Render keyboard text with an imported font (TTF/OTF). Not included in backups; re-import after switching devices.",
    "input.feel.userFontImport": "Import font\u2026",
    "input.feel.userFontClear": "Use system font",
    "input.feel.userFontActive": "Current: {name}",
    "input.feel.userFontImported": "Imported: {name}",
    "error.font.IO_ERROR": "Font import failed: could not read the file, please retry.",
    "error.font.TOO_LARGE": "Font import failed: file exceeds the 100MB limit.",
    "error.font.BAD_MAGIC": "Font import failed: not a valid TTF/OTF font file.",
    "error.font.BAD_FONT": "Font import failed: the file could not be parsed as a usable font.",
    "fontLarge.title": "Large font file",
    "fontLarge.badge": "Notice",
    "fontLarge.message": "This font file is {mb} MB, over 20MB. Large fonts use more memory and take longer to load; lower-end devices may feel sluggish. Import anyway?",
    "fontLarge.cancel": "Cancel",
    "fontLarge.confirm": "Import anyway",
    "input.feel.preeditFont": "Pinyin text size",
    "input.feel.preeditFontHint": "Size of the pinyin letters while typing; the largest level takes extra band height.",
    "input.feel.preeditBold": "Bold pinyin",
    "input.feel.preeditBoldHint": "Show the composing pinyin letters in bold; off by default.",
    "input.feel.oneHand": "One-handed mode",
    "input.feel.oneHandHint": "Shift the keys left or right; the freed side strip holds cursor and editing actions.",
    "input.feel.oneHandPad": "One-handed shrink",
    "input.feel.oneHandPadHint": "Narrow the keyboard further on big screens so your thumb reaches every key.",
    "pad.default": "Off",
    "pad.15": "Shrink 15%",
    "pad.25": "Shrink 25%",
    "pad.35": "Shrink 35%",
    "input.feel.sideContent": "Side strip content",
    "input.feel.sideContentHint": "What fills the freed strip in one-handed mode.",
    "input.feel.bgImageLight": "Light background",
    "error.BAD_BG_IMAGE": "Image is too large or unreadable. Resize it and try again.",
    "input.feel.bgImageDark": "Dark background",
    "input.feel.themeMode": "Color mode",
    "input.feel.themePreset": "Keyboard tint",
    "input.feel.themePresetHint": "One hue drives the whole keyboard palette; drag the slider or tap a preset.",
    "input.feel.themeSat": "Keyboard saturation",
    "input.feel.themeSatHint": "Far left is grayscale (light/dark sets the base); colors deepen to the right.",
    "input.feel.themePreview": "Preview",
    "input.feel.themePreviewHint": "Reflects tint, saturation, key opacity and background images live; one board per theme.",
    "preview.light": "Light",
    "preview.dark": "Dark",
    "input.feel.keyHue": "Keycap tint",
    "input.feel.keyHueHint": "Recolors keycaps/accents only (background stays); tap Follow to inherit again.",
    "input.feel.keySat": "Keycap saturation",
    "input.feel.keySatHint": "Color intensity of the keycap group only; far left makes keycaps grayscale.",
    "input.feel.kbGroup": "Keyboard",
    "input.feel.keyGroup": "Keycaps",
    "input.feel.keyFollow": "Follow keyboard",
    "input.feel.keyFollowHint": "Keycap hue/saturation follow the keyboard group while on; turn off to tune them independently.",
    "input.feel.themeHex": "Keyboard source color",
    "input.feel.themeHexHint": "The input color that generates backgrounds and panels (not the final pixel color); keycaps follow it while Follow is on.",
    "input.feel.keyHex": "Keycap source color",
    "input.feel.keyHexHint": "The input color that generates keycaps and accents; shows the keyboard source color while following.",
    "input.feel.hexPlaceholder": "#RRGGBB",
    "preset.followKey": "Follow keyboard",
    "preset.classic": "Classic green",
    "preset.ocean": "Ocean",
    "preset.violet": "Violet",
    "preset.amber": "Amber",
    "preset.sakura": "Sakura",
    "preset.teal": "Teal",
    "input.feel.themeModeHint": "Follow the system, or pin light/dark.",
    "\u65E0": "None",
    "\u9009\u62E9\u56FE\u7247": "Pick an image\u2026",
    "input.feel.keyOpacity": "Key opacity",
    "input.feel.kbHeight": "Keyboard height",
    "input.feel.kbHeightHint": "Portrait keyboard height; dragging on the keyboard stays equivalent.",
    "input.feel.kbHeightReset": "Reset",
    "input.feel.keyOpacityHint": "How transparent the keycaps sit over the background image; labels stay solid.",
    "input.symbols.title": "Symbols",
    "input.symbols.paired": "Auto-pair brackets",
    "input.symbols.pairedHint": "Insert the closing bracket or quote and place the cursor between the pair. Press Backspace immediately to remove both.",
    "input.symbols.choose": "Choose symbols to pair",
    "input.symbols.chooseHint": "Pick the brackets and quotes to auto-pair, grouped by Chinese / English.",
    "input.pairs.cn": "Chinese (full-width)",
    "input.pairs.en": "English (half-width)",
    "input.pairs.hint": "Checked symbols get their closing half automatically, with the cursor between. Backspace right away removes the pair. The master switch is on the previous page.",
    "input.feel.keyBubble": "Key bubble",
    "input.appearance.keyShadow": "Key shadows",
    "input.appearance.pinyinLowercase": "Lowercase Pinyin key labels",
    "input.appearance.pinyinLowercaseHint": "Applies to full Pinyin and double Pinyin.",
    "input.feel.cnEnComposingGuard": "Block language switch while composing",
    "input.feel.cnEnComposingGuardHint": "Prevents fast typing from grazing the C/EN key and wrecking the composition (off by default).",
    "input.feel.preeditScrub": "Space swipe moves pinyin caret",
    "input.feel.preeditScrubHint": "While composing, swipe the space key sideways to move the caret inside the pinyin string for quick edits; with no composition it still moves the text caret. On by default; turn it off from this row. Pinyin & double-pinyin only for now (#103).",
    "input.feel.bottomSymSplit": "Split bottom symbols/digits key",
    "input.feel.bottomSymSplitHint": "Splits symbols and numbers into two keys. Enabling this turns off Tap 123 for numbers.",
    "search.clear": "Clear search",
    "voice.first": "Voice-first mode",
    "voice.firstHint": "Open text fields with just a floating microphone and a keyboard icon. Tap to start and tap again to stop, or hold to talk and release to finish.",
    "voice.firstGuide": "Drag the microphone to move or dock it. Tap the keyboard icon to type, then the green microphone on the toolbar to return.",
    "voice.readyHaptic": "Vibrate when voice is ready",
    "voice.readyHapticHint": "A short buzz once the speech model finishes loading and listening starts; re-entering with the model already loaded does not buzz (off by default).",
    "input.feel.keyBubbleHint": "Enlarge the pressed character above the keycap while held, so mis-presses are obvious (off by default).",
    "entry.appearance.title": "Appearance",
    "entry.appearance.subtitle": "Color mode \xB7 Background \xB7 Opacity",
    "entry.skin.title": "Skin",
    "entry.skin.subtitle": "Tint \xB7 Saturation \xB7 Background",
    "page.skin": "Skin",
    "input.appearance.title": "Appearance",
    "input.appearance.preview": "Preview",
    "input.appearance.previewHint": "The keyboard no longer pops up automatically here (use the Skin page for live colors); tap this box to summon it and try typing.",
    "input.appearance.previewPlaceholder": "Type here to try it",
    "input.appearance.badge": "Theme",
    "input.feel.bgImageHint": "Covers the whole keyboard (toolbar to bottom padding), compressed to 720px wide and stored locally.",
    "input.feel.bgImageHintDark": "Each theme uses its own image when you switch.",
    "\u81EA\u5B9A\u4E49": "Custom",
    "\u5149\u6807\u63A7\u5236": "Cursor",
    "\u81EA\u5B9A\u4E49\u56FE\u7247": "Custom image",
    "\u5DE6\u624B": "Left hand",
    "\u53F3\u624B": "Right hand",
    "\u5173": "Off",
    "\u7A7A\u767D": "Blank",
    "input.feel.hold": "Long-press trigger",
    "input.feel.holdHint": "How long a press waits before popup selection, caps lock, or the mode menu opens.",
    "input.feel.flickSwap": "Swap flick directions",
    "input.feel.flickSwapHint": "By default flick up gives the digit/symbol and flick down uppercases; enabling swaps them (the keycap hint moves below).",
    "input.feel.doubleShiftLock": "Double-tap Shift to enable Caps Lock",
    "input.feel.doubleShiftLockHint": "Two Shift taps within 300 ms lock caps (same as long-press lock); turn off to fall back to single taps.",
    "input.feel.scrub": "Cursor speed",
    "input.feel.scrubHint": "Distance the caret moves per drag step.",
    "input.feel.snap": "Swipe selection range",
    "input.feel.snapHint": "How far the finger may drift during popup swipe before the pick cancels: loose = forgiving, tight = early cancel.",
    "input.feel.keySoundVolume": "Key volume",
    "input.feel.keySoundVolumeHint": "Shared by the beep, system keypress and custom sounds.",
    "input.feel.keyHapticStrength": "Haptic strength",
    "input.feel.keyHapticStrengthHint": "Approximated by duration when the motor lacks amplitude control.",
    "input.feel.hapticLight": "Light",
    "input.feel.hapticMedium": "Medium",
    "input.feel.hapticStrong": "Strong",
    "input.feel.keySound": "Key sound",
    "input.feel.keySoundHint": "A soft click on each key press; follows system volume, silent in mute mode.",
    "input.feel.keySoundStyle": "Key sound style",
    "input.feel.keySoundStyleHint": "Sounds beyond the default beep;",
    "input.feel.kssDefault": "Default beep",
    "input.feel.kssKeypress": "System keypress tone",
    "input.feel.kssCustom": "Custom sound",
    "input.feel.keySoundFile": "Custom sound file",
    "input.feel.keySoundFileHint": "Pick a short audio (ogg/mp3/wav) within 2MB; clear to fall back to the default.",
    "input.feel.keySoundPick": "Choose file",
    "input.feel.keySoundClear": "Clear",
    "feel.keySound.current": "Current: ",
    "feel.keySound.none": "none",
    "input.feel.keyHaptic": "Key vibration",
    "diag.title": "Diagnostics",
    "diag.badge": "Debug",
    "diag.toggle": "Record engine diagnostic events",
    "diag.toggleHint": "Enable before reproducing issues like raw letters landing directly. Records engine/editor events only (package, inputType, degrade reason) \u2014 never any typed content.",
    "diag.copy": "Export diagnostics",
    "diag.on": "Recording. Reproduce the issue, then come back and export the diagnostics.",
    "diag.exported": "Diagnostics file created \u2014 pick WeChat / email etc. in the share sheet.",
    "diag.off": "Diagnostics recording is off.",
    "input.feel.keyHapticHint": "A light tap on each key press; strength follows the device tuning. No vibration while the system haptics master switch is off.",
    "input.feel.snapLoose": "Loose",
    "input.feel.snapStandard": "Standard",
    "input.feel.snapTight": "Tight",
    "error.INVALID_FEEL_OPTION": "Invalid feel option; the previous value was kept.",
    "error.EMPTY_SOURCE": "Enter an update source (metainfo.json) first.",
    "error.EMPTY_URL": "Enter a keyboard package URL first.",
    "error.INVALID_SOURCE": "The update source URL is invalid.",
    "error.NO_RELEASE": "No release is currently available.",
    "error.NO_INSTALLABLE_ASSET": "The release has no installable keyboard package.",
    "error.AMBIGUOUS_ASSET": "The release has ambiguous keyboard packages.",
    "error.INVALID_ASSET_URL": "The release asset URL is invalid.",
    "error.RATE_LIMITED": "GitHub rate limited the request. Try again later.",
    "error.NETWORK_ERROR": "The network request failed.",
    "error.BAD_RESPONSE": "The update source returned an unrecognized response.",
    "error.INTERNAL_ERROR": "Update failed. Try again later.",
    "error.URL_NOT_HTTPS": "The update URL must use HTTPS.",
    "error.URL_USER_INFO": "The update URL cannot contain a username or password.",
    "error.TIMEOUT": "The network request timed out.",
    "error.TLS_ERROR": "The secure connection failed.",
    "error.REDIRECT_LIMIT": "Too many redirects.",
    "error.REDIRECT_NOT_HTTPS": "Redirect URLs must use HTTPS.",
    "error.DOWNLOAD_TOO_LARGE": "The downloaded file is too large.",
    "error.ZIP_TOO_LARGE": "The keyboard package is too large.",
    "error.NOT_ZIP": "The keyboard package has an invalid format.",
    "error.SIGNATURE_MISSING": "The keyboard package has no signature.",
    "error.SIGNATURE_BAD": "Keyboard package signature verification failed.",
    "error.PAYLOAD_HASH": "Keyboard file verification failed.",
    "error.VERSION_MISMATCH": "Keyboard version information is inconsistent.",
    "error.COMPAT_MIN_NATIVE_API": "This Feelime version does not support the package.",
    "error.COMPAT_CAPABILITIES": "The package requires unavailable capabilities.",
    "error.FRAGMENT_PIN_MISMATCH": "The keyboard package fingerprint does not match.",
    "error.IO_ERROR": "A local file operation failed.",
    "error.ENTRY_LIMIT": "The keyboard package contains too many files.",
    "error.DUPLICATE_ENTRY": "The keyboard package contains a duplicate file.",
    "error.PATH_TRAVERSAL": "The keyboard package contains an unsafe path.",
    "error.PATH_ABSOLUTE": "The keyboard package contains an absolute path.",
    "error.PATH_BACKSLASH": "The keyboard package contains an unsafe path format.",
    "error.PATH_NUL": "The keyboard package path contains an invalid character.",
    "error.SYMLINK_OR_SPECIAL": "The keyboard package contains an unsupported special file.",
    "error.UNICODE_CONFLICT": "The keyboard package contains conflicting filenames.",
    "error.UNKNOWN_ENTRY": "The keyboard package contains an unknown file.",
    "error.ENVELOPE_MISSING": "The keyboard package is missing verification metadata.",
    "error.MANIFEST_INVALID_JSON": "The keyboard package manifest is invalid.",
    "error.MANIFEST_UNKNOWN_KEY": "The keyboard package manifest has an unknown field.",
    "error.MANIFEST_MISSING_KEY": "The keyboard package manifest is missing a required field.",
    "error.MANIFEST_LISTS_ENVELOPE": "The keyboard package manifest structure is invalid.",
    "error.MANIFEST_PAYLOAD_ALLOWLIST": "The keyboard package contains disallowed content.",
    "error.KEY_UNKNOWN": "The keyboard package signing key is unknown.",
    "error.PAYLOAD_LENGTH": "Keyboard file size verification failed.",
    "error.INFLATED_TOO_LARGE": "The unpacked keyboard package is too large.",
    "error.HOTWORDS_TRUNCATED": "Saved, but {count} hotword lines exceeded the limit (up to {max} lines, {chars} characters each).",
    "error.NO_NETWORK": "No network connection is available.",
    "error.STALE_CONFIRMATION": "The download confirmation expired; tap Download again.",
    "error.MODEL_DOWNLOAD_FAILED": "Model download failed. Try again later.",
    "error.MODEL_IMPORT_FAILED": "Model import failed. Check that this is an official model archive and try again.",
    "error.MODEL_IMPORT_BUSY": "The model is already being processed.",
    "error.MODEL_NETWORK_CHANGED": "The network changed and the download paused. Confirm and try again.",
    "error.INVALID_MODEL_SOURCE": "A custom source needs an HTTPS repository URL and its matching tar.bz2 archive URL."
  }
};
Object.assign(I18N.zh, {
  "ck.common.title": "\u5E38\u7528\u952E\u76D8",
  "ck.common.hint": "\u5206\u522B\u5B9A\u5236\u4E2D\u3001En\uFF0C\u9009\u62E9\u4F18\u5148\u5C55\u793A",
  "ck.common.preferred": "\u4F18\u5148\u5C55\u793A",
  "ck.common.auto": "\u968F\u8BED\u8A00\uFF08\u5F53\u524D\uFF09",
  "ck.common.edit": "\u7F16\u8F91\u952E\u76D8",
  "ck.common.reset": "\u6062\u590D\u672C\u9875\u9ED8\u8BA4",
  "ck.common.deleteRowTitle": "\u5220\u9664\u884C",
  "ck.common.deleteRow": "\u5220\u884C",
  "ck.common.deleteRowAria": "\u5220\u9664\u7B2C {n} \u884C",
  "ck.common.deleteRowConfirm": "\u5220\u9664\u7B2C {n} \u884C\u53CA\u5176\u4E2D\u7684 {count} \u4E2A\u6309\u952E\uFF1F",
  "ck.common.addRow": "\uFF0B \u6DFB\u52A0\u4E00\u884C",
  "ck.common.limit": "\u6700\u591A 12 \u884C\u3001240 \u4E2A\u952E"
});
Object.assign(I18N.en, {
  "ck.common.title": "Common keyboard",
  "ck.common.hint": "Customize Chinese and English, choose which opens first",
  "ck.common.preferred": "Show first",
  "ck.common.auto": "Follow current language",
  "ck.common.edit": "Edit keyboard",
  "ck.common.reset": "Reset this keyboard",
  "ck.common.deleteRowTitle": "Delete row",
  "ck.common.deleteRow": "Delete row",
  "ck.common.deleteRowAria": "Delete row {n}",
  "ck.common.deleteRowConfirm": "Delete row {n} and its {count} keys?",
  "ck.common.addRow": "+ Add row",
  "ck.common.limit": "Up to 12 rows and 240 keys"
});
Object.assign(I18N.zh, {
  "experience.disabledSplit": "\u5DF2\u81EA\u52A8\u5173\u95ED\u300C\u5E95\u884C\u7B26\u53F7/\u6570\u5B57\u5206\u952E\u300D\u3002",
  "experience.disabledFirst": "\u5DF2\u81EA\u52A8\u5173\u95ED\u300C123 \u5355\u51FB\u8FDB\u6570\u5B57\u952E\u76D8\u300D\u3002",
  "experience.correctionLimit": "\u6700\u591A\u7EA0\u6B63\u6309\u952E\u6570",
  "experience.correctionLimitHint": "\u6BCF\u6B21\u8F93\u5165\u6700\u591A\u6539\u51E0\u4E2A\u952E\u3002\u8C03\u4F4E\u53EF\u51CF\u5C11\u8BEF\u7EA0\u548C\u8BA1\u7B97\u91CF\u3002",
  "experience.adjacent": "\u90BB\u952E\u7EA0\u9519",
  "experience.adjacentHint": "\u82F1\u6587\u3001\u5168\u62FC\u548C\u53CC\u62FC\u8F93\u5165\u65F6\uFF0C\u7528\u865A\u7EBF\u6807\u51FA\u53EF\u80FD\u60F3\u9009\u7684\u8BCD\u3002\u628A\u63E1\u8F83\u9AD8\u65F6\u6392\u5728\u9996\u4F4D\uFF0C\u957F\u6309\u53EF\u67E5\u770B\u539F\u56E0\u3002",
  "experience.autoNumpad": "\u81EA\u52A8\u5207\u6362\u6570\u5B57\u952E\u76D8",
  "experience.autoNumpadHint": "\u586B\u5199\u6570\u5B57\u6216\u7535\u8BDD\u65F6\u663E\u793A\u4E5D\u5BAB\u683C\uFF0C\u79BB\u5F00\u540E\u6062\u590D\u539F\u952E\u76D8",
  "release.testing": "\u6B63\u5728\u6D4B\u901F\uFF0C\u6700\u591A\u4F7F\u7528 1 MiB \u6D41\u91CF",
  "release.unavailable": "\u6D4B\u901F\u672A\u6210\u529F\uFF0C\u53EF\u624B\u52A8\u5207\u6362\u7EBF\u8DEF",
  "release.route": "\u4E0B\u8F7D\u7EBF\u8DEF",
  "release.auto": "\u81EA\u52A8\u9009\u62E9",
  "release.install": "\u4E0B\u8F7D\u5E76\u5B89\u88C5\u66F4\u65B0",
  "release.more": "\u66F4\u591A\u4E0B\u8F7D\u9009\u9879",
  "release.warning": "\u7CBE\u7B80\u7248\u4E0D\u542B\u5185\u7F6E\u8BED\u97F3\u6A21\u578B\u3002\u6362\u7528\u7CBE\u7B80\u7248\u540E\uFF0C\u53EF\u80FD\u9700\u8981\u91CD\u65B0\u4E0B\u8F7D\u8BED\u97F3\u6A21\u578B\u3002",
  "release.failed": "\u4E0B\u8F7D\u6216\u5B89\u88C5\u672A\u5B8C\u6210\uFF0C\u8BF7\u91CD\u8BD5\u6216\u590D\u5236\u94FE\u63A5\u624B\u52A8\u4E0B\u8F7D\u3002",
  "release.confirm": "\u8BF7\u5728\u7CFB\u7EDF\u5B89\u88C5\u754C\u9762\u786E\u8BA4\u3002",
  "release.progress": "\u6B63\u5728\u4E0B\u8F7D\u66F4\u65B0",
  "release.copy": "\u590D\u5236\u94FE\u63A5",
  "experience.numberFirst": "123 \u5355\u51FB\u8FDB\u6570\u5B57\u952E\u76D8",
  "experience.numberFirstHint": "\u5355\u51FB\u6253\u5F00\u6570\u5B57\u952E\u76D8\uFF0C\u957F\u6309\u6253\u5F00\u7B26\u53F7\u3002\u5F00\u542F\u4F1A\u81EA\u52A8\u5173\u95ED\u300C\u5E95\u884C\u7B26\u53F7/\u6570\u5B57\u5206\u952E\u300D\u3002",
  "experience.inkPinyin": "\u624B\u5199\u5019\u9009\u663E\u793A\u62FC\u97F3",
  "experience.inkPinyinHint": "\u5019\u9009\u4E0B\u65B9\u663E\u793A\u8BFB\u97F3\uFF0C\u591A\u97F3\u5B57\u5E76\u5217\u663E\u793A\uFF0C\u5E2E\u52A9\u8BA4\u8BC6\u4E0D\u4F1A\u8BFB\u7684\u5B57\u3002",
  "experience.clipboardTitle": "\u526A\u8D34\u677F",
  "experience.clipboardBackground": "\u540E\u53F0\u8BB0\u5F55\u526A\u8D34\u677F",
  "experience.clipboardBackgroundHint": "\u952E\u76D8\u6536\u8D77\u65F6\u4E5F\u8BB0\u5F55\u590D\u5236\u7684\u6587\u5B57\u3002\u6807\u4E3A\u654F\u611F\u7684\u5185\u5BB9\u4E0D\u4F1A\u4FDD\u5B58\uFF0C\u672A\u6807\u8BB0\u7684\u5BC6\u7801\u7B49\u9690\u79C1\u5185\u5BB9\u53EF\u80FD\u88AB\u8BB0\u5F55\u3002",
  "experience.panelSmallIcons": "\u526A\u8D34\u677F\u4F7F\u7528\u5C0F\u56FE\u6807",
  "experience.panelSeparators": "\u526A\u8D34\u677F\u548C\u5E38\u7528\u8BED\u663E\u793A\u5206\u5272\u7EBF",
  "experience.clipboardSuggestion": "\u9876\u680F\u663E\u793A\u65B0\u590D\u5236\u5185\u5BB9",
  "experience.clipboardSuggestionHint": "\u590D\u5236\u540E\u7B2C\u4E00\u6B21\u5524\u8D77\u952E\u76D8\u53EF\u4E00\u952E\u7C98\u8D34\uFF0C\u518D\u6B21\u5524\u8D77\u4E0D\u91CD\u590D\u63D0\u793A\u3002",
  "experience.clipboardMaxItems": "\u6700\u591A\u4FDD\u7559\u6761\u6570",
  "experience.clipboardBudgetMiB": "\u603B\u6587\u672C\u5BB9\u91CF",
  "experience.clipboardBudgetHint": "\u8FBE\u5230\u6761\u6570\u6216\u603B\u5BB9\u91CF\u4E0A\u9650\u65F6\uFF0C\u5220\u9664\u6700\u65E7\u8BB0\u5F55\uFF1B\u5355\u6B21\u53EF\u5B8C\u6574\u7C98\u8D34\u6700\u591A 10 \u4E07\u5B57\u7B26\u3002",
  "experience.hapticAmplitude": "\u632F\u52A8\u5F3A\u5EA6",
  "experience.hwTools": "Ctrl + \u6570\u5B57\u6253\u5F00\u5DE5\u5177",
  "experience.hwToolsHint": "\u6309\u4F4F Ctrl \u67E5\u770B\u5DE5\u5177\u680F\u7F16\u53F7\uFF0C\u6309\u5BF9\u5E94\u6570\u5B57\u6253\u5F00\u5DE5\u5177\u3002",
  "experience.hwVoice": "Ctrl + Alt \u8BED\u97F3\u8F93\u5165",
  "experience.hwVoiceHint": "\u77ED\u6309\u5207\u6362\u5F00\u59CB\u548C\u7ED3\u675F\uFF0C\u957F\u6309\u8BF4\u8BDD\uFF0C\u677E\u5F00\u7ED3\u675F\u3002\u8BF7\u7528\u5DE6 Alt\uFF0C\u907F\u514D\u8BEF\u89E6 AltGr\u3002",
  "experience.systemKeyHaptic": "\u4F7F\u7528\u7CFB\u7EDF\u952E\u76D8\u632F\u52A8",
  "experience.systemKeyHapticHint": "\u4EA4\u7ED9\u7CFB\u7EDF\u63A7\u5236\u6309\u952E\u89E6\u611F\uFF0C\u5F3A\u5EA6\u548C\u65F6\u957F\u8BBE\u7F6E\u4E0D\u751F\u6548\u3002",
  "experience.hapticDuration": "\u632F\u52A8\u65F6\u957F",
  "experience.hapticHint": "\u53EF\u5206\u522B\u8C03\u8282\u5F3A\u5F31\u548C\u957F\u77ED\uFF1B\u9A6C\u8FBE\u4E0D\u652F\u6301\u5F3A\u5EA6\u8C03\u8282\u65F6\uFF0C\u4EC5\u65F6\u957F\u751F\u6548\u3002",
  "experience.cursorFeedback": "\u79FB\u52A8\u5149\u6807\u65F6\u53CD\u9988",
  "experience.cursorFeedbackHint": "\u6BCF\u79FB\u52A8\u4E00\u6B65\u53D1\u51FA\u58F0\u97F3\u6216\u632F\u52A8\uFF0C\u9075\u5FAA\u6309\u952E\u58F0\u97F3\u548C\u6309\u952E\u632F\u52A8\u5F00\u5173\u3002",
  "experience.clipboardClearHaptic": "\u6E05\u7A7A\u526A\u8D34\u677F\u540E\u632F\u52A8",
  "experience.clipboardClearHapticHint": "\u786E\u8BA4\u6E05\u7A7A\u540E\u53CD\u9988\u4E00\u6B21\uFF0C\u9700\u8981\u5F00\u542F\u6309\u952E\u632F\u52A8\u3002",
  "experience.extraSyms": "\u989D\u5916\u957F\u6309\u7B26\u53F7",
  "experience.extraSymsHint": "\u7528\u7A7A\u683C\u5206\u9694\uFF0C\u6700\u591A 8 \u4E2A\uFF0C\u6BCF\u4E2A 1\u20133 \u4E2A\u5B57\u7B26\uFF1B\u539F\u6709\u5DE6\u53F3\u7B26\u53F7\u4FDD\u7559\u3002",
  "experience.extraSymsError": "\u989D\u5916\u7B26\u53F7\u6700\u591A 8 \u4E2A\uFF0C\u6BCF\u4E2A 1\u20133 \u4E2A\u5B57\u7B26",
  "experience.sepHint": "\u70B9\u300C\u5206\u8BCD\u300D\u53EF\u5B9A\u5236\u952E\u9762\u548C\u70B9\u51FB\u52A8\u4F5C\uFF1B\u9000\u683C\u3001123\u3001\u4E2D\u82F1\u4E0E\u56DE\u8F66\u4FDD\u6301\u56FA\u5B9A\u3002",
  "experience.sepReset": "\u6062\u590D\u5206\u8BCD\u9ED8\u8BA4",
  "experience.symbols": "\u7B26\u53F7\u9762\u677F",
  "experience.numpad": "\u6570\u5B57\u952E\u76D8",
  "experience.voice": "\u8BED\u97F3\u8F93\u5165",
  "experience.splitHint": "\u5F00\u542F\u540E\u62C6\u6210\u7B26\u53F7\u4E0E\u6570\u5B57\u4E24\u4E2A\u952E\uFF0C\u5E76\u81EA\u52A8\u5173\u95ED\u300C123 \u5355\u51FB\u8FDB\u6570\u5B57\u952E\u76D8\u300D\u3002",
  "experience.clipPaste": "\u7C98\u8D34\u65B0\u590D\u5236\u5185\u5BB9"
});
Object.assign(I18N.en, {
  "experience.disabledSplit": "Split symbols/digits keys turned off automatically.",
  "experience.disabledFirst": "Tap 123 for numbers turned off automatically.",
  "experience.correctionLimit": "Maximum corrected keys",
  "experience.correctionLimitHint": "Per input sequence. Lower the limit to reduce unwanted suggestions and processing.",
  "experience.adjacent": "Neighbor key correction",
  "experience.adjacentHint": "Underline likely corrections in English, Pinyin and Double Pinyin. Strong matches rank first. Hold a suggestion for details.",
  "experience.autoNumpad": "Switch to number pad automatically",
  "experience.autoNumpadHint": "Use the number pad for numbers and phone numbers, then return to your keyboard.",
  "release.testing": "Testing sources (up to 1 MiB)",
  "release.unavailable": "No result. Choose a source manually.",
  "release.route": "Download source",
  "release.auto": "Automatic",
  "release.install": "Download and install update",
  "release.more": "More download options",
  "release.warning": "The thin build excludes bundled speech models. Switching to it may require downloading models again.",
  "release.failed": "Could not complete the update. Retry or copy the link to download manually.",
  "release.confirm": "Confirm in the system installer.",
  "release.progress": "Downloading update",
  "release.copy": "Copy link",
  "experience.numberFirst": "Tap 123 for numbers",
  "experience.numberFirstHint": "Tap opens numbers; hold opens symbols. Enabling this turns off the split symbols/digits keys.",
  "experience.inkPinyin": "Show pinyin on handwriting candidates",
  "experience.inkPinyinHint": "Shows available pronunciations beneath each candidate, including multiple readings.",
  "experience.clipboardTitle": "Clipboard",
  "experience.clipboardBackground": "Save clipboard history in the background",
  "experience.clipboardBackgroundHint": "Save copied text while the keyboard is hidden. Clips marked sensitive are excluded. Unmarked passwords and other private text may be saved.",
  "experience.panelSmallIcons": "Use small clipboard icons",
  "experience.panelSeparators": "Show dividers in Clipboard and Saved phrases",
  "experience.clipboardSuggestion": "Suggest newly copied text",
  "experience.clipboardSuggestionHint": "Offers one-tap paste on the first keyboard opening after a copy; does not repeat on reopening.",
  "experience.clipboardMaxItems": "Maximum entries",
  "experience.clipboardBudgetMiB": "Total text capacity",
  "experience.clipboardBudgetHint": "Oldest entries are removed at either limit. Paste up to 100,000 characters at once.",
  "experience.hapticAmplitude": "Vibration strength",
  "experience.hwTools": "Ctrl + number for tools",
  "experience.hwToolsHint": "Hold Ctrl to show toolbar numbers, then press a number.",
  "experience.hwVoice": "Ctrl + Alt for dictation",
  "experience.hwVoiceHint": "Tap to start or stop. Hold to talk and release to finish. Use left Alt to avoid AltGr.",
  "experience.systemKeyHaptic": "System keyboard haptics",
  "experience.systemKeyHapticHint": "Use system key feedback instead of custom strength and duration.",
  "experience.hapticDuration": "Vibration duration",
  "experience.hapticHint": "Adjust strength and duration independently. Motors without amplitude control use duration only.",
  "experience.cursorFeedback": "Feedback while moving the cursor",
  "experience.cursorFeedbackHint": "Each step follows the key sound and vibration switches.",
  "experience.clipboardClearHaptic": "Vibrate after clearing clipboard",
  "experience.clipboardClearHapticHint": "One vibration after confirmation, when key vibration is enabled.",
  "experience.extraSyms": "Additional hold symbols",
  "experience.extraSymsHint": "Separate with spaces: up to 8 symbols of 1\u20133 characters each. The left and right symbols stay available.",
  "experience.extraSymsError": "Use up to 8 symbols, each 1\u20133 characters",
  "experience.sepHint": "Tap Split to customize its label and action. Backspace, 123, language and Enter stay fixed.",
  "experience.sepReset": "Restore default Split key",
  "experience.symbols": "Symbols",
  "experience.numpad": "Number pad",
  "experience.voice": "Voice input",
  "experience.splitHint": "Splits symbols and numbers into two keys. Enabling this turns off Tap 123 for numbers.",
  "experience.clipPaste": "Paste newly copied text"
});
Object.assign(I18N.zh, {
  "voice.asr.engine.label": "\u6A21\u578B",
  "voice.asr.choice.xasr": "X-ASR 2026\uFF08\u66F4\u51C6\u786E\uFF0C\u9002\u5408\u65B0\u8BBE\u5907\uFF09",
  "voice.asr.choice.tinyasr": "TinyASR\uFF08\u66F4\u5C0F\uFF0C\u9002\u5408\u5165\u95E8\u8BBE\u5907\uFF0C\u652F\u6301\u591A\u8BED\u8A00\uFF09",
  "voice.asr.engine.default": "\u6807\u51C6\u7248",
  "voice.asr.engine.xasr": "X-ASR 2026",
  "voice.asr.engine.hintDefault": "\u4F7F\u7528\u6807\u51C6\u7248\uFF0C\u6A21\u578B\u5360\u7528\u8F83\u5C0F\u3002",
  "voice.asr.engine.hintXasr": "\u652F\u6301\u4E2D\u82F1\u6DF7\u8BF4\uFF0C\u81EA\u5E26\u6807\u70B9\u3002",
  "voice.asr.engine.hintMissing": "\u8BF7\u4E0B\u8F7D\u5F53\u524D\u8BC6\u522B\u6A21\u5F0F\u9700\u8981\u7684 X-ASR \u6A21\u578B\u3002",
  "voice.asr.engine.hintLoadFailed": "X-ASR \u52A0\u8F7D\u5931\u8D25\uFF0C\u8BF7\u68C0\u67E5\u6A21\u578B\u6216\u5207\u6362\u5230\u5DF2\u5B89\u88C5\u7684\u6807\u51C6\u7248\u3002",
  "voice.asr.mode.label": "\u8BC6\u522B\u6A21\u5F0F",
  "voice.asr.mode.auto": "\u81EA\u52A8\u9009\u62E9",
  "voice.asr.mode.twoPass": "\u6D41\u5F0F\uFF0B\u6574\u53E5",
  "voice.asr.mode.streamingOnly": "\u4EC5\u6D41\u5F0F",
  "voice.asr.mode.finalOnly": "\u4EC5\u6574\u53E5",
  "voice.mode.streaming_only": "\u5B9E\u65F6\u51FA\u5B57\uFF0C\u5185\u5B58\u5360\u7528\u4F4E\uFF0C\u957F\u53E5\u51C6\u786E\u7387\u7565\u4F4E\u3002",
  "voice.mode.two_pass": "\u8FB9\u8BF4\u8FB9\u9884\u89C8\uFF0C\u6700\u7EC8\u7ED3\u679C\u7531\u6574\u53E5\u6A21\u578B\u751F\u6210\u3002\u9700\u4E0B\u8F7D\u6D41\u5F0F\u6A21\u578B\uFF0C\u5360\u7528\u66F4\u591A\u5185\u5B58\u3002",
  "voice.mode.final_only": "\u9ED8\u8BA4\u4F18\u5148\u4FDD\u8BC1\u8BC6\u522B\u51C6\u786E\u5EA6\uFF0C\u505C\u987F\u6216\u677E\u624B\u540E\u51FA\u5B57\u3002\u9700\u8981\u5B9E\u65F6\u9884\u89C8\u65F6\uFF0C\u9009\u62E9\u300C\u6D41\u5F0F\uFF0B\u6574\u53E5\u300D\u5E76\u4E0B\u8F7D\u6D41\u5F0F\u6A21\u578B\u3002",
  "voice.asr.title": "\u8BC6\u522B\u9009\u9879",
  "voice.readyHaptic": "\u8BED\u97F3\u5C31\u7EEA\u65F6\u9707\u52A8",
  "voice.asr.numItn": "\u6570\u5B57\u81EA\u52A8\u8F6C\u6362",
  "voice.asr.numItnHint": "\u4F8B\u5982\uFF1A\u4E09\u4E2A \u2192 3\u4E2A",
  "voice.asr.numItnForceAll": "\u5F3A\u5236\u5168\u90E8\u8F6C\u4E3A\u963F\u62C9\u4F2F\u6570\u5B57",
  "voice.asr.numItnForceAllHint": "\u8DF3\u8FC7\u8BED\u5883\u5224\u65AD\uFF0C\u6240\u6709\u4E2D\u6587\u6570\u5B57\u5747\u76F4\u63A5\u8F6C\u6362",
  "voice.asr.stripHint": "\u95EE\u53F7\u548C\u53F9\u53F7\u4FDD\u7559",
  "voice.asr.idleUnload": "\u7A7A\u95F2\u65F6\u91CA\u653E\u6A21\u578B",
  "voice.asr.idleUnloadHint": "5 \u5206\u949F\u540E\u91CA\u653E\uFF0C\u518D\u6B21\u4F7F\u7528\u9700\u91CD\u65B0\u52A0\u8F7D",
  "voice.asr.echoCancellation": "\u56DE\u58F0\u6D88\u9664\u4E0E\u964D\u566A",
  "voice.asr.echoCancellationHint": "\u5916\u653E\u97F3\u89C6\u9891\u65F6\u51CF\u5C11\u4E32\u97F3\u5E72\u6270\uFF1B\u90E8\u5206\u673A\u578B\u53EF\u80FD\u5F71\u54CD\u6536\u97F3",
  "voice.hotwords.title": "\u70ED\u8BCD",
  "voice.hotwords.enable": "\u542F\u7528\u70ED\u8BCD",
  "voice.hotwords.subtitle": "\u4F18\u5148\u8BC6\u522B\u4EBA\u540D\u3001\u4EA7\u54C1\u540D\u7B49\u4E13\u6709\u8BCD",
  "voice.hotwords.word": "\u8BCD\u8BED",
  "voice.hotwords.weight": "\u6743\u91CD",
  "voice.hotwords.default": "\u9ED8\u8BA4",
  "voice.hotwords.add": "\uFF0B \u6DFB\u52A0\u70ED\u8BCD",
  "voice.hotwords.remove": "\u5220\u9664\u70ED\u8BCD",
  "voice.hotwords.help": "\u70ED\u8BCD\u4E0E\u6743\u91CD\u8BF4\u660E",
  "voice.hotwords.explain": "\u6743\u91CD\u7559\u7A7A\u4F7F\u7528\u9ED8\u8BA4\u529B\u5EA6\u3002\u8303\u56F4 1\uFF5E20\uFF0C\u6700\u591A\u4E00\u4F4D\u5C0F\u6570\uFF1B\u8FC7\u9AD8\u53EF\u80FD\u8BEF\u8BC6\u522B\u5176\u4ED6\u8BCD\u3002\u6570\u5B57\u70ED\u8BCD\u8BF7\u5199\u6210\u6C49\u5B57\u8BFB\u97F3\uFF0C\u6700\u591A\u53EF\u6DFB\u52A0 50 \u4E2A\u70ED\u8BCD\u3002",
  "voice.privacy": "\u8BED\u97F3\u5728\u8BBE\u5907\u4E0A\u8BC6\u522B\uFF0C\u4E0D\u4E0A\u4F20\u5F55\u97F3",
  "voice.downloadSource.auto": "\u81EA\u52A8\u63A2\u6D4B",
  "voice.downloadSource.choose": "\u4E0B\u8F7D\u6765\u6E90",
  "voice.downloadSource.intro": "\u53EA\u5F71\u54CD\u4E0B\u8F7D\u901F\u5EA6\uFF0C\u4E0D\u5F71\u54CD\u8BC6\u522B\u6548\u679C\u3002\u66F4\u6362\u6765\u6E90\u4F1A\u6682\u505C\u5F53\u524D\u4E0B\u8F7D\uFF0C\u8FDB\u5EA6\u4FDD\u7559\u3002",
  "voice.downloadSource.probeHint": "\u6D4B\u901F\u4F1A\u8BFB\u53D6\u5C11\u91CF\u6A21\u578B\u6570\u636E\u3002\u81EA\u52A8\u63A2\u6D4B\u4F1A\u5728\u4E0B\u8F7D\u524D\u9009\u62E9\u6700\u5FEB\u7684\u6765\u6E90\u3002",
  "voice.downloadSource.active": "\u6B63\u5728\u4F7F\u7528 {source} \u4E0B\u8F7D \xB7 \u66F4\u6362\u6765\u6E90",
  "voice.downloadSource.probing": "\u6B63\u5728\u6D4B\u901F\uFF0C\u9009\u62E9\u66F4\u5FEB\u7684\u4E0B\u8F7D\u6E90\u2026",
  "voice.model.manage": "\u7BA1\u7406\u6A21\u578B",
  "voice.model.ready": "\u6A21\u578B\u5DF2\u5C31\u7EEA",
  "input.quickSwitch.title": "\u5FEB\u6377\u5207\u6362",
  "input.quickSwitch.policy": "\u5207\u6362\u65B9\u5F0F",
  "input.quickSwitch.policyHint": "\u5207\u6362\u952E\u6216 Ctrl\uFF0B\u7A7A\u683C\u3002",
  "input.quickSwitch.fixed": "\u56FA\u5B9A\u4E24\u4E2A\u952E\u76D8",
  "input.quickSwitch.follow": "\u5F53\u524D\u952E\u76D8 \u2194 \u82F1\u6587",
  "input.keyboards.title": "\u83DC\u5355\u4E2D\u7684\u952E\u76D8",
  "input.keyboards.enable": "\u9009\u62E9\u5E38\u7528\u7684\u952E\u76D8",
  "input.keyboards.hint": "\u5F00\u542F\u540E\u663E\u793A\u5728\u5207\u6362\u83DC\u5355\uFF0C\u62D6\u52A8\u53F3\u4FA7\u628A\u624B\u8C03\u6574\u987A\u5E8F\u3002",
  "input.keyboards.pairA": "\u7B2C\u4E00\u4E2A\u952E\u76D8",
  "input.keyboards.pairB": "\u7B2C\u4E8C\u4E2A\u952E\u76D8",
  "input.keyboards.pairHint": "\u9009\u62E9\u6700\u5E38\u7528\u7684\u4E24\u4E2A\uFF0C\u70B9\u51FB\u5207\u6362\u952E\u6765\u56DE\u5207\u6362\u3002",
  "input.keyboards.manage": "\u952E\u76D8\u9009\u62E9\u4E0E\u5FEB\u6377\u5207\u6362",
  "input.keyboards.manageHint": "\u9009\u62E9\u5E38\u7528\u952E\u76D8\uFF0C\u8C03\u6574\u83DC\u5355\u987A\u5E8F",
  "input.keyboards.minimum": "\u8BF7\u81F3\u5C11\u4FDD\u7559\u4E00\u4E2A\u952E\u76D8\u3002",
  "input.hwkb.formHint": "\u9009\u62E9\u8FDE\u63A5\u5916\u63A5\u952E\u76D8\u65F6\u7684\u663E\u793A\u65B9\u5F0F\u3002",
  "input.custom.note": "\u66F4\u6539\u5728\u952E\u76D8\u4E0B\u6B21\u8F7D\u5165\u65F6\u751F\u6548\u3002",
  "input.ink.delayHint": "\u6839\u636E\u81EA\u5DF1\u7684\u4E66\u5199\u901F\u5EA6\u9009\u62E9\u3002",
  "input.double.hint": "\u5207\u6362\u5230\u53CC\u62FC\u952E\u76D8\u540E\u4F7F\u7528\u6240\u9009\u65B9\u6848\u3002",
  "input.feel.cnEnComposingGuardHint": "\u7EC4\u8BCD\u65F6\u907F\u514D\u8BEF\u5207\u6362\u3002",
  "entry.voice.subtitle": "\u8BC6\u522B\u6A21\u5F0F \xB7 \u70ED\u8BCD",
  "hero.tag": "\u8F93\u5165\u6CD5\u8BBE\u7F6E"
});
Object.assign(I18N.en, {
  "voice.asr.engine.label": "Model",
  "voice.asr.choice.xasr": "X-ASR 2026 (more accurate, for newer devices)",
  "voice.asr.choice.tinyasr": "TinyASR (smaller, multilingual, for entry-level devices)",
  "voice.asr.engine.default": "Standard",
  "voice.asr.engine.xasr": "X-ASR 2026",
  "voice.asr.engine.hintDefault": "Standard recognition with smaller models.",
  "voice.asr.engine.hintXasr": "Chinese and English with built-in punctuation.",
  "voice.asr.engine.hintMissing": "Download the X-ASR models for this mode.",
  "voice.asr.engine.hintLoadFailed": "X-ASR could not load. Check the model or switch to an installed Standard model.",
  "voice.asr.mode.label": "Recognition mode",
  "voice.asr.mode.auto": "Automatic",
  "voice.asr.mode.twoPass": "Streaming + sentence",
  "voice.asr.mode.streamingOnly": "Streaming only",
  "voice.asr.mode.finalOnly": "Sentence only",
  "voice.mode.streaming_only": "Live text, lower memory use; less accurate for long sentences.",
  "voice.mode.two_pass": "Live preview with sentence recognition for the final text. Requires the streaming model and more memory.",
  "voice.mode.final_only": "For accuracy, text appears on pause or release. For live preview, select Streaming + sentence and download the streaming model.",
  "voice.asr.title": "Recognition options",
  "voice.readyHaptic": "Vibrate when ready",
  "voice.asr.numItn": "Convert numbers",
  "voice.asr.numItnHint": "For example: three items \u2192 3 items",
  "voice.asr.numItnForceAll": "Force all to digits",
  "voice.asr.numItnForceAllHint": "Convert every Chinese number without context filtering",
  "voice.asr.stripHint": "Keep question and exclamation marks",
  "voice.asr.idleUnload": "Release idle models",
  "voice.asr.idleUnloadHint": "After 5 minutes; the next recording reloads them",
  "voice.asr.echoCancellation": "Echo cancellation",
  "voice.asr.echoCancellationHint": "Reduces speaker bleed during playback; may vary by device",
  "voice.hotwords.title": "Hotwords",
  "voice.hotwords.enable": "Use hotwords",
  "voice.hotwords.subtitle": "Prefer names, products and specialist terms",
  "voice.hotwords.word": "Word or phrase",
  "voice.hotwords.weight": "Weight",
  "voice.hotwords.default": "Default",
  "voice.hotwords.add": "+ Add hotword",
  "voice.hotwords.remove": "Delete hotword",
  "voice.hotwords.help": "About hotwords and weights",
  "voice.hotwords.explain": "Leave the weight empty for the default. Use 1\u201320, with at most one decimal place. Higher weights may bias unrelated words. Write numeric hotwords as spoken words. Up to 50 hotwords.",
  "voice.privacy": "Speech is recognized on your device; recordings are not uploaded",
  "voice.downloadSource.auto": "Automatic",
  "voice.downloadSource.choose": "Download source",
  "voice.downloadSource.intro": "Only affects downloads, not recognition. Changing sources pauses the download and keeps its progress.",
  "voice.downloadSource.probeHint": "Speed tests read a small model sample. Automatic tests before downloading and chooses the fastest source.",
  "voice.downloadSource.active": "Downloading via {source} \xB7 Change source",
  "voice.downloadSource.probing": "Testing sources before downloading\u2026",
  "voice.model.manage": "Manage models",
  "voice.model.ready": "Models ready",
  "input.quickSwitch.title": "Quick switch",
  "input.quickSwitch.policy": "Switch behavior",
  "input.quickSwitch.policyHint": "Use the keyboard switch key or Ctrl+Space.",
  "input.quickSwitch.fixed": "Fixed pair",
  "input.quickSwitch.follow": "Current \u2194 English",
  "input.keyboards.title": "Keyboards in the menu",
  "input.keyboards.enable": "Choose your keyboards",
  "input.keyboards.hint": "Enable a keyboard to show it in the switch menu. Drag the handle to reorder.",
  "input.keyboards.pairA": "First keyboard",
  "input.keyboards.pairB": "Second keyboard",
  "input.keyboards.pairHint": "Choose the two keyboards you use most.",
  "input.keyboards.manage": "Keyboards & quick switch",
  "input.keyboards.manageHint": "Choose keyboards and arrange the menu",
  "input.keyboards.minimum": "Keep at least one keyboard enabled.",
  "input.hwkb.formHint": "Choose what appears when a physical keyboard is connected.",
  "input.custom.note": "Changes apply when the keyboard next loads.",
  "input.ink.delayHint": "Choose a delay that matches your writing speed.",
  "input.double.hint": "Used when the double-Pinyin keyboard is active.",
  "entry.voice.subtitle": "Recognition mode \xB7 Hotwords",
  "hero.tag": "Input method settings"
});
const PAGES = ["home", "appearance", "skin", "input", "pairs", "fuzzy", "landscape", "keyboards", "kbagent", "dict", "domaindicts", "phrases", "userwords", "voice", "modelsources", "engine", "update", "backup", "about", "customkeys", "ckcommon", "cksymbol", "ckcategories", "cklang", "ckt9strip", "ckstrokestrip", "ckinkstrip", "cknumpadstrip", "licenses", "test"];
const ERROR_KEYS = new Set(Object.keys(I18N.zh).filter((key) => key.startsWith("error.")));
const progressPercent = {};
const progressMember = {};
function browserLocale() {
  const value = typeof navigator !== "undefined" && navigator.language || window.navigator && window.navigator.language || "zh-CN";
  return String(value).toLowerCase().startsWith("zh") ? "zh" : "en";
}
__name(browserLocale, "browserLocale");
function normalizeChoice(value) {
  return ["auto", "zh", "en"].includes(value) ? value : "auto";
}
__name(normalizeChoice, "normalizeChoice");
function normalizeLocale(value) {
  return ["zh", "en"].includes(value) ? value : null;
}
__name(normalizeLocale, "normalizeLocale");
function format(template, values = {}) {
  return String(template).replace(/\{(\w+)\}/g, (_all, name) => values[name] === void 0 ? `{${name}}` : String(values[name]));
}
__name(format, "format");
function t(key, values) {
  var _a, _b;
  const dictionary = I18N[uiLocale] || I18N.zh;
  const template = (_b = (_a = dictionary[key]) != null ? _a : I18N.zh[key]) != null ? _b : key;
  return format(template, values);
}
__name(t, "t");
function call(action, ...args) {
  try {
    if (typeof BRIDGE[action] === "function") return BRIDGE[action](...args, token);
  } catch (error) {
    console.warn("bridge call failed", action, error);
  }
}
__name(call, "call");
function setTheme(theme) {
  if (theme === "light" || theme === "dark") document.documentElement.className = `theme-${theme}`;
}
__name(setTheme, "setTheme");
function applyAppIcon(dataUri) {
  if (!dataUri) return;
  const mark = $("heroLogo");
  if (!mark || mark.dataset.appIcon === "1") return;
  const img = document.createElement("img");
  img.src = dataUri;
  img.alt = "";
  mark.textContent = "";
  mark.append(img);
  mark.dataset.appIcon = "1";
}
__name(applyAppIcon, "applyAppIcon");
function applyLocale() {
  document.documentElement.lang = uiLocale === "zh" ? "zh-CN" : "en";
  document.title = t("title");
  document.querySelectorAll("[data-i18n]").forEach((node) => {
    node.textContent = t(node.dataset.i18n);
  });
  document.querySelectorAll("[data-i18n-aria]").forEach((node) => {
    node.setAttribute("aria-label", t(node.dataset.i18nAria));
  });
  document.querySelectorAll("[data-i18n-placeholder]").forEach((node) => {
    node.setAttribute("placeholder", t(node.dataset.i18nPlaceholder));
  });
  const language = $("uiLanguage");
  if (language) language.value = uiChoice;
  if (lastState) renderDoublePinyin(lastState);
  if (pendingModelConsent) {
    $("modelConsentMessage").textContent = t("model.consent.message", {
      name: pendingModelConsent.name,
      bytes: mb(pendingModelConsent.bytes)
    });
  }
  if (lastModelError) setNote("modelNote", eventText(lastModelError, "error.MODEL_DOWNLOAD_FAILED"));
}
__name(applyLocale, "applyLocale");
function adoptLocale(state) {
  const choice = normalizeChoice(state && state.uiLanguage);
  if (state && state.uiLanguage !== void 0) uiChoice = choice;
  const resolved = normalizeLocale(state && state.uiLocale);
  const next = resolved || (uiChoice === "auto" ? browserLocale() : uiChoice);
  const changed = next !== uiLocale;
  uiLocale = next;
  if (changed || state && state.uiLanguage !== void 0) applyLocale();
}
__name(adoptLocale, "adoptLocale");
function setUiLanguage(choice) {
  uiChoice = normalizeChoice(choice);
  uiLocale = uiChoice === "auto" ? browserLocale() : uiChoice;
  applyLocale();
  call("setUiLanguage", uiChoice);
}
__name(setUiLanguage, "setUiLanguage");
function mb(bytes) {
  return `${(Number(bytes || 0) / 1048576).toFixed(1)} MB`;
}
__name(mb, "mb");
function modelTitle(model) {
  const key = {
    "streaming-zipformer-bilingual-zh-en": "model.title.streaming",
    "paraformer-zh-small": "model.title.final",
    "offline-punct-zh-en": "model.title.punctuation",
    "online-punct-en": "model.title.punctuation"
    // Legacy model ID.
  }[String(model && model.id || "")];
  return key ? t(key) : String(model && (model.title || model.id) || "");
}
__name(modelTitle, "modelTitle");
function activeKeyboardVersion(state) {
  return state.update && state.update.activeVersion || state.keyboardVersion || "?";
}
__name(activeKeyboardVersion, "activeKeyboardVersion");
function statusSpan(text, className) {
  const span = document.createElement("span");
  span.className = className || "";
  span.textContent = text;
  return span;
}
__name(statusSpan, "statusSpan");
function setNote(id, text) {
  const node = $(id);
  if (node) node.textContent = text;
}
__name(setNote, "setNote");
function eventText(event, fallbackKey, values) {
  const code = String(event && (event.code || event.errorCode) || "");
  const key = code ? `error.${code}` : "";
  if (key && ERROR_KEYS.has(key)) {
    const translated = t(key, values || event);
    const detail = String(event && (event.detail || event.errorDetail) || "").trim();
    return detail ? `${translated} ${detail}` : translated;
  }
  if (event && event.message) return String(event.message);
  if (event && (event.detail || event.errorDetail)) return String(event.detail || event.errorDetail);
  return t(fallbackKey, values);
}
__name(eventText, "eventText");
window.FeelimeSettings = {
  // #51 定制按键 setting 型的纯函数出口（自动化/表单回填测试用）。
  ckTapFromDraft,
  ckTapParse,
  /** 系统 BACK 键入口（2026-10-04 用户裁定）：编辑态/脏态时壳侧转进
   *  这里，页面弹框问用户——放弃编辑（退出编辑态，改动保留为脏）/继
   *  继续编辑；脏态复用既有离开确认。普通翻页壳侧自理（onSubPage 逐
   *  级返回），不经此路。 */
  backPressed() {
    var _a;
    if (dismissSettingsOverlay()) return;
    const openWebdav = document.querySelector(
      "#webdavBackupModal:not([hidden]), #webdavRestoreModal:not([hidden])"
    );
    if (openWebdav) {
      openWebdav.hidden = true;
      return;
    }
    if (typeof ckEditMode === "undefined" || !["customkeys", "ckcommon"].includes(currentPage)) return;
    const openModal = [...document.querySelectorAll(".ck-modal")].find((el) => !el.hidden);
    if (openModal && openModal.id !== "ckBackModal" && openModal.id !== "ckLeaveModal") {
      openModal.hidden = true;
      return;
    }
    if (ckEditMode) {
      document.getElementById("ckBackModal").hidden = false;
      return;
    }
    if (typeof ckDirty !== "undefined" && ckDirty) {
      const back = document.querySelector('.page[data-page="' + currentPage + '"] .page-back');
      ckLeaveTarget = ((_a = back == null ? void 0 : back.dataset) == null ? void 0 : _a.back) || "input";
      document.getElementById("ckLeaveModal").hidden = false;
    }
  },
  onBridgeHello(payload) {
    payload = payload || {};
    token = payload.token || "";
    reportImeGestureSupport();
    resyncImeFocusReport();
    if (payload.theme) setTheme(payload.theme);
    applyAppIcon(payload.appIcon);
    if (payload.uiLanguage !== void 0) uiChoice = normalizeChoice(payload.uiLanguage);
    const helloLocale = normalizeLocale(payload.uiLocale);
    uiLocale = helloLocale || (uiChoice === "auto" ? browserLocale() : uiChoice);
    applyLocale();
    call("ready");
    call("reportSettingsOverlay", !!settingsOverlay);
    if (!webdavFormInit) {
      webdavFormInit = true;
      webdavFillConfig();
    }
    if (currentPage === "kbagent") {
      agentRefreshProvider(false);
      if (!agentDraft) agentRefreshList();
    }
  },
  onEvent(event) {
    if (!event || !event.type) return;
    switch (event.type) {
      case "appUpdate": {
        const n = event.progress;
        for (const id of ["installRelease", "btnDlThin", "btnDlFull"]) $(id).disabled = n >= 0 && n < 100;
        setNote("aboutNote", n < 0 ? t("release.failed") : n === 100 ? t("release.confirm") : t("release.progress") + " " + n + "%");
        break;
      }
      case "releaseSpeed":
        if (event.requestId === String(releaseCheck) && routeRates[event.kind] && Object.prototype.hasOwnProperty.call(routePrefixes, event.route)) {
          routeRates[event.kind][event.route] = Number(event.speed) || 0;
          renderReleaseRates();
        }
        break;
      case "state":
        lastState = event.state || {};
        if (lastState.theme) setTheme(lastState.theme);
        adoptLocale(lastState);
        render(lastState);
        break;
      case "modelProgress":
        if ((transfer == null ? void 0 : transfer.id) === event.id) {
          transfer.progress = event;
          updateTransfer();
        }
        if (event.id === "mozc") break;
        renderProgress(event);
        break;
      case "modelDownloadEnded":
        if (event.id === (transfer == null ? void 0 : transfer.id)) endTransfer();
        break;
      case "modelDownloadConfirmation":
        if (transferVisible()) closeKbConfirm(false);
        renderModelConsent(event);
        break;
      case "modelDownloadError":
        if (event.id === (transfer == null ? void 0 : transfer.id)) {
          const failed = transfer;
          const visible = transferVisible();
          endTransfer();
          if (visible) showDownload(failed.model, event.message || eventText(event, "error.MODEL_DOWNLOAD_FAILED"), event.partialBytes);
        }
        if (event.id === "mozc") {
          lastState.japanesePartialBytes = event.partialBytes || 0;
          break;
        }
        lastModelError = event;
        if (!pendingModelConsent || pendingModelConsent.id === String(event.id || "")) hideModelConsent();
        setNote("modelNote", eventText(event, "error.MODEL_DOWNLOAD_FAILED"));
        break;
      case "modelDownloadSource":
        if ((transfer == null ? void 0 : transfer.id) === event.id) {
          transfer.active = event.source;
          updateTransfer();
        }
        if (event.id === "mozc") break;
        $("activeModelSource").hidden = false;
        $("activeModelSource").textContent = event.source === "auto" ? t("voice.downloadSource.probing") : t("voice.downloadSource.active", { source: t("voice.downloadSource." + event.source) });
        break;
      case "modelImportStatus":
        renderImportStatus(event);
        break;
      case "modelSourceError":
        setNote("modelNote", eventText(event, "error.INVALID_MODEL_SOURCE"));
        break;
      case "customError":
        setNote("customNote", eventText(event, "error.INVALID_CUSTOM_JSON"));
        break;
      case "customPhrasesError":
        setNote("phrasesNote", eventText(event, "error.BAD_PHRASES_PAYLOAD"));
        break;
      case "bgImageError":
        setNote("bgImageNote", eventText(event, "error.BAD_BG_IMAGE"));
        $("bgImageNote").hidden = false;
        break;
      case "keySoundError":
        setNote("feelNote", eventText(event, "error.KEY_SOUND_FILE"));
        break;
      case "userWordsError":
        setNote("userWordsNote", eventText(event, "error.BAD_PHRASES_PAYLOAD"));
        break;
      case "keyboardsError":
        setNote("keyboardsNote", eventText(event, "error.BAD_KEYBOARD_SELECTION"));
        break;
      case "keyboardAddonProgress":
        setNote("kbAddonNote", event.percent != null ? String(event.percent) + "%" : t("input.keyboards.installing"));
        break;
      case "keyboardAddonInstalled":
        setNote("kbAddonNote", t("input.keyboards.installed"));
        if (agentDraft && event.id === "addon:" + agentDraft.packageId) {
          const installedVersion = Number(event.versionCode) || 0;
          agentInstalled = {
            versionCode: installedVersion || agentDraft.exportVersion,
            versionName: event.versionName || "",
            current: !installedVersion || installedVersion === Number(agentDraft.exportVersion)
          };
          if (agentInstalled.current) {
            setNote("kbAgentPreviewNote", t("input.agent.installed"));
          }
          agentRenderHeader();
          agentRefreshList();
        }
        break;
      case "keyboardAddonRestored": {
        const count = Number(event.count) || 0;
        setNote("kbAddonNote", count > 0 ? t("input.keyboards.restoredCount", { count }) : t("input.keyboards.restoredNone"));
        break;
      }
      case "keyboardAddonDeleted":
        setNote("keyboardsNote", t("input.keyboards.removed"));
        break;
      case "keyboardAddonError":
        setNote("kbAddonNote", (event.code ? event.code + " " : "") + (event.message || t("input.keyboards.installFailed")));
        break;
      case "agentDeepSeekSetup":
        agentGuideSetupResult(event);
        break;
      case "agentProviderSaved":
        agentHideAlert();
        if (event.id) agentEditingProviderId = event.id;
        agentRefreshProvider(true);
        setNote("agentProviderNote", t("input.agent.saved"));
        break;
      case "agentProviderDeleted":
        agentEditingProviderId = "";
        agentProviderDirty = false;
        agentRefreshProvider(true);
        setNote("agentProviderNote", event.deleted ? t("input.agent.providerDeleted") : t("input.agent.modelRequired"));
        break;
      case "agentModelChanged":
        if (agentProvider) {
          agentProvider.id = event.providerId || agentProvider.id;
          agentProvider.name = event.providerName || agentProvider.name;
          agentProvider.model = event.model || agentProvider.model;
          if (Array.isArray(event.models)) agentProvider.models = event.models;
        }
        {
          const hit = agentProviders.find((item) => item.id === event.providerId);
          if (hit) {
            hit.model = event.model || hit.model;
            if (Array.isArray(event.models)) hit.models = event.models;
          }
        }
        agentRenderModelSelect();
        agentRenderModelPick();
        break;
      case "agentProviderTested":
        if (agentProviderTest && event.requestId && event.requestId !== agentProviderTest) break;
        agentProviderTest = null;
        if ($("agentProviderTest")) $("agentProviderTest").disabled = false;
        agentTestResult = event.ok ? t("input.agent.testOk", {
          model: event.model || "",
          ms: Number(event.latencyMs) || 0
        }) : t("input.agent.testFailed", {
          code: agentErrorText(event.code || "ERROR")
        });
        if (event.ok) agentHideAlert();
        else agentShowAlert(t("input.agent.alertTestFailed", {
          error: agentErrorText(event.code || "ERROR")
        }));
        agentRenderProviderStatus();
        break;
      case "agentError": {
        const note = agentTab === "chat" ? "kbAgentNote" : "agentProviderNote";
        const text = agentErrorText(event.code || "ERROR");
        setNote(note, text + (event.message ? " " + event.message : ""));
        agentShowAlert(text);
        break;
      }
      case "keyboardAgentReply":
        agentHandleReply(event);
        break;
      case "keyboardAgentError":
        agentHandleError(event);
        break;
      case "keyboardAgentProgress":
        agentHandleProgress(event);
        break;
      case "keyboardAgentStopped": {
        const rid = String(event.requestId || "");
        if (agentPending && rid && rid === agentPending.requestId) {
          agentPending = null;
          agentSetBusy(false);
        }
        if (event.committed) {
          agentSentInteractions = null;
          setNote("kbAgentNote", t("input.agent.alreadyCommitted"));
        } else if (agentSentInteractions) {
          agentInteractions = agentSentInteractions.concat(agentInteractions).slice(-32);
          agentSentInteractions = null;
          agentRenderInteractions();
          setNote("kbAgentNote", t("input.agent.stopped"));
        } else {
          setNote("kbAgentNote", t("input.agent.stopped"));
        }
        break;
      }
      case "keyboardAgentCompacted":
        if (agentDraft && event.draftId && event.draftId !== agentDraft.draftId) break;
        if (event.session && Array.isArray(event.session.messages)) {
          agentSession = event.session;
          agentRenderLog();
        }
        setNote("kbAgentNote", Number(event.removed) > 0 ? t("input.agent.compacted", { count: Number(event.removed) }) : t("input.agent.compactNothing"));
        break;
      case "keyboardDraftCreated":
        agentRefreshList();
        break;
      case "keyboardDraftDeleted":
        delete agentInputByDraft[event.draftId];
        if (agentDraft && event.draftId === agentDraft.draftId) {
          if (agentPending) {
            const rid = agentPending.requestId;
            if (typeof BRIDGE.stopKeyboardAgentTurn === "function") {
              BRIDGE.stopKeyboardAgentTurn(rid, token);
            }
            agentCancelledIds.add(rid);
            agentPending = null;
            agentSentInteractions = null;
            agentSetBusy(false);
          }
          agentDraft = null;
          agentSession = null;
          agentInstalled = null;
          agentShowPicker();
        } else {
          agentRefreshList();
        }
        break;
      case "keyboardDraftExportCancelled":
        if (agentDraft && event.draftId && event.draftId !== agentDraft.draftId) break;
        setNote("kbAgentPreviewNote", "");
        break;
      case "keyboardDraftChanged":
        if (event.draft) {
          if (agentDraft && event.draft.draftId === agentDraft.draftId) {
            agentDraft = event.draft;
            agentRenderHeader();
            agentRenderPreview();
          }
          agentRefreshList();
        }
        break;
      case "keyboardDraftExported":
        if (agentDraft && event.draftId && event.draftId !== agentDraft.draftId) break;
        setNote("kbAgentPreviewNote", t("input.agent.exported", {
          name: event.fileName || ""
        }));
        break;
      case "keyboardAddonOverwrite":
        showKbConfirm(
          t("input.keyboards.overwriteConfirm", {
            name: event.name || event.id || "",
            oldVersion: event.oldVersion || "",
            newVersion: event.newVersion || ""
          }),
          () => call("confirmKeyboardAddonOverwrite", true),
          t("input.keyboards.overwrite"),
          () => call("confirmKeyboardAddonOverwrite", false)
        );
        break;
      case "keyboardAddonSignature":
        showKbConfirm(
          (event.message || "") + "\n" + t("input.keyboards.signatureWarning"),
          () => call("confirmKeyboardAddonInstall", true),
          t("input.keyboards.install"),
          () => call("confirmKeyboardAddonInstall", false)
        );
        break;
      case "dictImported":
        setNote("dictImportNote", event.message || "");
        break;
      case "dictBaseProgress":
        onDictBaseProgress(event);
        break;
      case "dictBaseDone":
      case "dictBaseError":
        setNote("dictBaseNote", event.message || "");
        $("dictBaseBuilding").hidden = true;
        setDictBar("dictBaseProgressBar", null);
        dictBasePending = null;
        break;
      case "flypyDone":
      case "flypyError":
        setNote("flypyNote", event.message || "");
        $("flypyBuilding").hidden = true;
        setDictBar("flypyBuildingBar", null);
        break;
      case "dpSchemeError":
        setNote("dpNote", eventText(event, "error.INVALID_DP_SCHEME"));
        break;
      case "accelBenchmarkStart":
        accelBenchRunning = true;
        renderAccel(lastState);
        break;
      case "accelBenchmarkDone":
        accelBenchRunning = false;
        setNote("accelBenchNote", t("accel.bench.doneNote"));
        renderAccel(lastState);
        break;
      case "contextRerankProgress":
        contextRerankLivePct = Number(event.progress || 0);
        contextRerankLiveSrc = String(event.source || "");
        renderContextRerank(lastState);
        break;
      case "contextRerankDone":
        contextRerankLivePct = -1;
        contextRerankLiveSrc = "";
        renderContextRerank(lastState);
        break;
      case "contextRerankSpeedStart":
        contextRerankSpeedBusy = true;
        renderContextRerank(lastState);
        break;
      case "contextRerankSpeedDone":
        contextRerankSpeedBusy = false;
        renderContextRerank(lastState);
        break;
      case "domainDictProgress":
        if (event.id) domainDictLivePct[event.id] = Number(event.progress || 0);
        renderDomainDicts(lastState);
        break;
      case "domainDictDone":
        if (event.id) delete domainDictLivePct[event.id];
        renderDomainDicts(lastState);
        break;
      case "bottomPadError":
      case "candidateFontError":
      case "keycapFontError":
      case "preeditFontError":
      case "feelOptionsError":
      case "fuzzyPinyinError":
        setNote("feelNote", eventText(event, "error.INVALID_FEEL_OPTION"));
        break;
      case "fontImportStatus":
        if (!event.ok && event.code === "CONFIRM_LARGE") {
          const mb2 = Number(event.bytes) > 0 ? (Number(event.bytes) / 1048576).toFixed(1) : "20+";
          $("fontConsentMessage").textContent = t("fontLarge.message", { mb: mb2 });
          $("fontConsent").hidden = false;
          userFontNoteHold = null;
          break;
        }
        $("fontConsent").hidden = true;
        userFontNoteHold = event.ok ? t("input.feel.userFontImported", { name: event.name || "?" }) : t(["IO_ERROR", "TOO_LARGE", "BAD_MAGIC", "BAD_FONT"].includes(event.code) ? `error.font.${event.code}` : "error.font.IO_ERROR");
        $("userFontNote").textContent = userFontNoteHold;
        break;
      case "asrNote":
        if (typeof event.submittedHotwords === "string" && event.submittedHotwords !== asrHotwordsSubmitted) break;
        if (typeof event.hotwords === "string" && asrHotwordsSubmitted !== null && $("hotwords").value === asrHotwordsSubmitted) {
          $("hotwords").value = event.hotwords;
          asrHotwordsDirty = false;
          asrHotwordsSubmitted = null;
        }
        setNote("asrNote", eventText(event, "note.saved", {
          count: event.count,
          max: event.max || event.maxLines,
          chars: event.chars || event.maxChars
        }));
        break;
      case "updateError":
        if (event.confirmable && event.confirmId) {
          pendingKbSigId = String(event.confirmId);
          $("kbSigConsent").hidden = false;
        } else if (pendingKbSigId) {
          pendingKbSigId = "";
          $("kbSigConsent").hidden = true;
        }
        setNote("updateStatus", eventText(event, "error.INTERNAL_ERROR"));
        break;
      case "backupStatus":
        renderBackupStatus(event);
        break;
      case "webdavStatus":
        renderWebdavStatus(event);
        break;
      case "webdavList":
        renderWebdavList(event);
        break;
      default:
        break;
    }
  },
  showPage,
  focusSetting,
  webdavFillConfig
};
let currentPage = "home";
const pageScrolls = {};
function showPage(name) {
  var _a;
  dismissSettingsOverlay(false);
  if (typeof closeKbConfirm === "function") {
    const kbModal = $("kbConfirmModal");
    if (kbModal && !kbModal.hidden) closeKbConfirm(false);
  }
  if (typeof cancelSettingsRowDrag === "function") cancelSettingsRowDrag();
  if (name === "accel") name = "engine";
  if (!PAGES.includes(name)) return;
  const CK_FAMILY = ["customkeys", "ckcommon", "cksymbol", "cklang", "ckt9strip", "ckstrokestrip", "ckinkstrip", "cknumpadstrip"];
  if (typeof ckDirty !== "undefined" && CK_FAMILY.includes(currentPage) && !CK_FAMILY.includes(name) && ckDirty) {
    ckLeaveTarget = name;
    document.getElementById("ckLeaveModal").hidden = false;
    return;
  }
  const wasPreview = currentPage === "skin";
  const wasCustomkeys = currentPage === "customkeys";
  if (typeof ckRows !== "undefined" && ckRows && name !== "ckcommon") ckSelectRows("custom");
  if (wasCustomkeys && name !== "customkeys" && typeof ckEditMode !== "undefined" && ckEditMode) {
    ckEditMode = false;
    document.body.classList.remove("ck-editing");
    if (typeof ckEndDragSession === "function") ckEndDragSession();
    if (typeof ckReportState === "function") ckReportState();
  }
  if (typeof window.scrollTo === "function") pageScrolls[currentPage] = window.scrollY;
  if (typeof ckEditMode !== "undefined" && ckEditMode) {
    ckEndDragSession();
    ckExitEditMode();
  }
  currentPage = name;
  document.querySelectorAll("[data-page]").forEach((node) => {
    node.hidden = node.dataset.page !== name;
  });
  if (typeof window.scrollTo === "function") {
    const memo = pageScrolls[name];
    if (typeof memo === "number" && memo > 0) window.scrollTo(0, memo);
    else window.scrollTo(0, 0);
  }
  if (["ckcommon", "cksymbol", "cklang", "ckt9strip", "ckstrokestrip", "ckinkstrip", "cknumpadstrip"].includes(name)) {
    if (!ckRows) ckLoad();
    const bar = document.getElementById("ckSaveBar");
    const pageEl = document.querySelector('[data-page="' + name + '"]');
    if (bar && pageEl && bar.parentElement !== pageEl) pageEl.append(bar);
  }
  if (name === "ckcommon" || name === "cksymbol") {
    if (!ckRows) ckLoad();
    ckSelectRows(name === "ckcommon" ? $("ckCommonVariant").value || "zh" : "custom");
    const main = document.querySelector('[data-page="' + name + '"] main');
    main.insertBefore($("ckRowsCard"), name === "cksymbol" ? main.querySelector(".ck-json-fold") : null);
    if (name === "ckcommon") {
      main.append($("ckCommonAddRow").parentElement);
      $("ckCommonPreferred").value = ckCommonKeys.preferred || "auto";
      $("ckCommonVariant").value = ckRowsTarget;
      refreshSettingsSelects();
    }
    requestAnimationFrame(() => ckRenderRows());
  }
  if (name === "cklang") renderLangKb(ckLangCurrent);
  if (name === "kbagent") agentShowTab(call("getAgentLastTab") || agentTab, false);
  if (name === "ckcategories") {
    $("ckCategoryEditor").hidden = true;
    renderSymbolCategorySettings();
  }
  if (CK_STRIP_PAGES[name]) renderStripPage(CK_STRIP_PAGES[name]);
  if (name === "customkeys" && !wasCustomkeys && typeof refreshLangCounts === "function") {
    refreshLangCounts();
  }
  const isPreviewPage = name === "skin";
  if (isPreviewPage && !wasPreview) call("previewKeyboard", true);
  if (!isPreviewPage && wasPreview) call("previewKeyboard", false);
  const back = document.querySelector(`.page[data-page="${name}"] .page-back`);
  call("reportPage", name, ((_a = back == null ? void 0 : back.dataset) == null ? void 0 : _a.back) || "home");
  if (name === "customkeys" && !wasCustomkeys && typeof ckEnter === "function") {
    ckEnter();
  }
  if (name === "cksymbol" && typeof ckEnter === "function") {
    if (!ckRows) ckLoad();
    if (typeof ckSyncJsonView === "function") ckSyncJsonView();
    requestAnimationFrame(() => {
      if (currentPage === "cksymbol") ckRenderRows();
    });
  }
}
__name(showPage, "showPage");
let themeHueShown = 160, themeSatShown = 100;
let keyHueShown = 160, keySatShown = 100;
let keyHueFollow = true, keySatFollow = true, keyLFollow = true;
let themeLShown = 0, keyLShown = 0;
const FEEL_BASE = { theme: { s: 100, l: 50 }, key: { s: 100, l: 50 } };
function hslToHex(h, s, l) {
  s = Math.max(0, Math.min(100, s)) / 100;
  l = Math.max(0, Math.min(100, l)) / 100;
  const c = (1 - Math.abs(2 * l - 1)) * s;
  const hp = (h % 360 + 360) % 360 / 60;
  const x = c * (1 - Math.abs(hp % 2 - 1));
  let r = 0, g = 0, b = 0;
  if (hp < 1) [r, g, b] = [c, x, 0];
  else if (hp < 2) [r, g, b] = [x, c, 0];
  else if (hp < 3) [r, g, b] = [0, c, x];
  else if (hp < 4) [r, g, b] = [0, x, c];
  else if (hp < 5) [r, g, b] = [x, 0, c];
  else [r, g, b] = [c, 0, x];
  const m = l - c / 2;
  const ch = /* @__PURE__ */ __name((v) => Math.round((v + m) * 255).toString(16).padStart(2, "0"), "ch");
  return ("#" + ch(r) + ch(g) + ch(b)).toUpperCase();
}
__name(hslToHex, "hslToHex");
function hexToHsl(str) {
  const m = /^\s*#?([0-9a-fA-F]{6})\s*$/.exec(String(str || ""));
  if (!m) return null;
  const n = parseInt(m[1], 16);
  const r = (n >> 16 & 255) / 255, g = (n >> 8 & 255) / 255, b = (n & 255) / 255;
  const max = Math.max(r, g, b), min = Math.min(r, g, b);
  const l = (max + min) / 2;
  let h = 0, s = 0;
  if (max !== min) {
    const d = max - min;
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h *= 60;
  }
  return { h: Math.round(h), s: Math.round(s * 100), l: Math.round(l * 100) };
}
__name(hexToHsl, "hexToHsl");
function feelInkOn(bgHex) {
  const channel = /* @__PURE__ */ __name((v) => {
    v /= 255;
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  }, "channel");
  const lum = /* @__PURE__ */ __name((hex) => {
    const n = parseInt(hex.slice(1), 16);
    return 0.2126 * channel(n >> 16 & 255) + 0.7152 * channel(n >> 8 & 255) + 0.0722 * channel(n & 255);
  }, "lum");
  const L = lum(bgHex);
  const better = /* @__PURE__ */ __name((ink) => (Math.max(L, ink) + 0.05) / (Math.min(L, ink) + 0.05), "better");
  return better(lum("#1a1a1a")) >= better(lum("#ffffff")) ? "#1a1a1a" : "#fff";
}
__name(feelInkOn, "feelInkOn");
function hexEditing() {
  const a = document.activeElement;
  return !!a && (a.id === "themeHex" || a.id === "keyHex");
}
__name(hexEditing, "hexEditing");
let themeHexConfirmed = "", keyHexConfirmed = "";
function feelHexOf(group) {
  if (group === "theme") {
    return hslToHex(
      themeHueShown,
      FEEL_BASE.theme.s * themeSatShown / 100,
      FEEL_BASE.theme.l + themeLShown
    );
  }
  const kh = keyHueFollow ? themeHueShown : keyHueShown;
  const ks = keySatFollow ? themeSatShown : keySatShown;
  return hslToHex(kh, FEEL_BASE.key.s * ks / 100, FEEL_BASE.key.l + keyLShown);
}
__name(feelHexOf, "feelHexOf");
function refreshHexBoxes(force) {
  [["themeHex", "themeHexSwatch", "theme"], ["keyHex", "keyHexSwatch", "key"]].forEach(([inputId, swId, group]) => {
    const input = document.getElementById(inputId);
    if (!input || !force && document.activeElement === input) return;
    const hex = feelHexOf(group);
    input.value = hex;
    if (group === "theme") themeHexConfirmed = hex;
    else keyHexConfirmed = hex;
    const sw = document.getElementById(swId);
    if (sw) sw.style.background = hex;
  });
}
__name(refreshHexBoxes, "refreshHexBoxes");
function feelApplyHex(group, hex) {
  const hsl = hexToHsl(hex);
  if (!hsl) return false;
  const satPct = Math.max(0, Math.min(100, hsl.s));
  const lOff = Math.max(-50, Math.min(50, hsl.l - 50));
  if (group === "theme") {
    themeHueShown = hsl.h;
    themeSatShown = satPct;
    themeLShown = lOff;
    const hueEl = $("themeHue"), satEl = $("themeSat");
    if (hueEl) {
      hueEl.value = String(hsl.h);
      hueEl.style.setProperty("--thumb-hue", String(hsl.h));
    }
    if (satEl) satEl.value = String(satPct);
  } else {
    keyHueFollow = false;
    keySatFollow = false;
    keyHueShown = hsl.h;
    keySatShown = satPct;
    keyLShown = lOff;
    const hueEl = $("keyHue"), satEl = $("keySat");
    if (hueEl) {
      hueEl.value = String(hsl.h);
      hueEl.style.setProperty("--thumb-hue", String(hsl.h));
    }
    if (satEl) satEl.value = String(satPct);
  }
  updateThemePreview();
  return true;
}
__name(feelApplyHex, "feelApplyHex");
function bindHexBox(group) {
  const input = document.getElementById(group === "theme" ? "themeHex" : "keyHex");
  if (!input) return;
  input.oninput = () => {
    const raw = String(input.value || "");
    const applied = feelApplyHex(group, raw);
    const sw = document.getElementById(group === "theme" ? "themeHexSwatch" : "keyHexSwatch");
    if (sw && applied) sw.style.background = raw.trim().replace(/^#?/, "#");
  };
  input.onchange = () => {
    if (!feelApplyHex(group, input.value)) {
      feelApplyHex(group, group === "theme" ? themeHexConfirmed : keyHexConfirmed);
      refreshHexBoxes(true);
      return;
    }
    if (group === "theme") {
      call("setThemeHue", themeHueShown);
      call("setThemeSat", themeSatShown);
      call("setThemeL", themeLShown);
    } else {
      call("setKeyHue", keyHueShown);
      call("setKeySat", keySatShown);
      call("setKeyL", keyLShown);
    }
    refreshHexBoxes(true);
  };
}
__name(bindHexBox, "bindHexBox");
let pvKeyAlpha = 1;
let pvBgLightImg = "none", pvBgDarkImg = "none";
function updateThemePreview() {
  const pv = $("themePreview");
  if (!pv) return;
  pv.style.setProperty("--pv-hue", String(Math.round(themeHueShown)));
  pv.style.setProperty("--pv-sat", String(themeSatShown / 100));
  const kh = keyHueFollow ? themeHueShown : keyHueShown;
  const ks = keySatFollow ? themeSatShown : keySatShown;
  pv.style.setProperty("--pv-key-hue", String(Math.round(kh)));
  pv.style.setProperty("--pv-key-sat", String(ks / 100));
  pv.style.setProperty("--pv-key-alpha", String(pvKeyAlpha));
  pv.style.setProperty("--pv-bg-img-light", pvBgLightImg);
  pv.style.setProperty("--pv-bg-img-dark", pvBgDarkImg);
  pv.style.setProperty("--pv-bg-lt", themeLShown / 50);
  const kl = keyLFollow ? themeLShown : keyLShown;
  pv.style.setProperty("--pv-key-lt", kl / 50);
  refreshHexBoxes();
}
__name(updateThemePreview, "updateThemePreview");
function render(state) {
  state = state || {};
  renderIme(state);
  renderPairs(state);
  renderDoublePinyin(state);
  renderFeel(state);
  renderLandscape(state);
  renderVoice(state);
  renderAccel(state);
  renderContextRerank(state);
  renderDomainDicts(state);
  renderAsr(state);
  renderCustom(state);
  renderExperience(state);
  renderKeyboards(state);
  renderCustomPhrases(state);
  renderUserWords(state);
  renderDictBase(state);
  renderFlypy(state);
  renderUpdate(state);
  renderAbout(state);
  refreshSettingsSelects();
}
__name(render, "render");
function renderLandscape(state) {
  const safe = $("landscapeSafeArea");
  if (safe && document.activeElement !== safe) safe.checked = state.landscapeSafeArea !== 0;
  const hwkb = $("hwkbForm");
  if (hwkb && document.activeElement !== hwkb) hwkb.value = state.hwkbForm || "candidates";
  const qsp = $("quickSwitchPolicy");
  if (qsp && document.activeElement !== qsp) qsp.value = state.quickSwitchPolicy || "fixed";
  document.querySelectorAll(".quick-pair-row").forEach((row) => {
    row.hidden = state.quickSwitchPolicy === "follow";
  });
  const ceil = $("landscapeCeil");
  const ceilOut = $("landscapeCeilOut");
  const ceilVal = Number(state.landscapeCeil);
  if (ceil && Number.isFinite(ceilVal) && ceilVal >= 40 && ceilVal <= 100 && document.activeElement !== ceil) ceil.value = String(ceilVal);
  if (ceilOut) ceilOut.textContent = Math.round(Number(ceil && ceil.value)) + "%";
  for (const id of ["landscapeOpacity", "floatingOpacity", "voiceButtonOpacity"]) {
    const slider = $(id);
    const value = Number(state[id]);
    if (slider && value >= 10 && value <= 100 && document.activeElement !== slider)
      slider.value = String(value);
    if (slider && $(id + "Out")) $(id + "Out").textContent = slider.value + "%";
  }
}
__name(renderLandscape, "renderLandscape");
function renderFeel(state) {
  var _a, _b, _c, _d, _e, _f, _g, _h, _i, _j, _k, _l, _m, _n, _o, _p, _q, _r, _s;
  const setSelect = /* @__PURE__ */ __name((id, value, allowed) => {
    const node = $(id);
    if (!node) return;
    const text = String(value);
    if (allowed.includes(text) && document.activeElement !== node) node.value = text;
  }, "setSelect");
  setSelect("bottomPadPortrait", (_a = state.bottomPadPortrait) != null ? _a : 0, ["0", "12", "24", "36", "48"]);
  setSelect("bottomPadLandscape", (_b = state.bottomPadLandscape) != null ? _b : 0, ["0", "12", "24", "36", "48"]);
  {
    const cand = $("candidateFont");
    const candVal = Number((_c = state.candidateFont) != null ? _c : 100);
    if (Number.isFinite(candVal) && candVal >= 80 && candVal <= 150 && document.activeElement !== cand) {
      cand.value = String(candVal);
    }
    const shown = parseInt(cand.value, 10);
    $("candidateFontOut").textContent = `${Number.isFinite(shown) ? shown : 100}%`;
  }
  {
    const kc = $("keycapFont");
    const kcVal = Number((_d = state.keycapFont) != null ? _d : 100);
    if (Number.isFinite(kcVal) && kcVal >= 50 && kcVal <= 150 && document.activeElement !== kc) {
      kc.value = String(kcVal);
    }
    const shown = parseInt(kc.value, 10);
    $("keycapFontOut").textContent = `${Number.isFinite(shown) ? shown : 100}%`;
  }
  {
    const font = state.userFont || {};
    $("btnClearFont").hidden = !font.digest;
    $("userFontNote").textContent = userFontNoteHold !== null ? userFontNoteHold : font.digest ? t("input.feel.userFontActive", { name: font.name || "?" }) : "";
  }
  setSelect("preeditFont", (_e = state.preeditFont) != null ? _e : 0, ["0", "1", "2"]);
  setSelect("oneHand", (_f = state.oneHand) != null ? _f : 0, ["0", "1", "2"]);
  setSelect("oneHandPad", (_g = state.oneHandPad) != null ? _g : 0, ["0", "15", "25", "35"]);
  setSelect("sideContent", (_h = state.sideContent) != null ? _h : 0, ["0", "1"]);
  const themeSel = $("themeMode");
  if (themeSel) {
    const mode = state.themeMode || "auto";
    themeSel.value = ["auto", "light", "dark"].includes(mode) ? mode : "auto";
  }
  const swatches = $("themePresetSwatches");
  const tl = Number(state.themeL);
  if (Number.isFinite(tl) && tl >= -50 && tl <= 50) themeLShown = Math.round(tl);
  const klv = Number(state.keyL);
  if (Number.isFinite(klv) && (klv === -1 || klv >= -50 && klv <= 50)) {
    keyLFollow = klv === -1;
    keyLShown = keyLFollow ? Number.isFinite(tl) ? Math.round(tl) : 0 : Math.round(klv);
  }
  bindHexBox("theme");
  bindHexBox("key");
  const keyFollow = $("keyFollow");
  if (keyFollow) {
    if (document.activeElement !== keyFollow) keyFollow.checked = keyHueFollow && keySatFollow;
    keyFollow.onchange = () => {
      if (keyFollow.checked) {
        call("setKeyHue", -1);
        call("setKeySat", -1);
        call("setKeyL", -1);
      } else {
        call("setKeyHue", keyHueFollow ? themeHueShown : keyHueShown);
        call("setKeySat", keySatFollow ? themeSatShown : keySatShown);
        call("setKeyL", keyLShown);
      }
    };
  }
  const hueInput = $("themeHue");
  const hue = Number(state.themeHue);
  const hasCustomHue = Number.isFinite(hue) && hue >= 0 && hue <= 360;
  if (swatches) {
    const current = !hasCustomHue && THEME_PRESET_LIST.includes(state.themePreset) ? state.themePreset : "";
    swatches.textContent = "";
    THEME_PRESET_LIST.forEach((id) => {
      const dot = document.createElement("button");
      dot.type = "button";
      dot.className = "preset-swatch" + (id === current ? " active" : "");
      dot.dataset.preset = id;
      dot.style.setProperty("--sw", THEME_PRESET_COLORS[id] || "#23c890");
      dot.setAttribute("aria-label", t("preset." + id));
      dot.setAttribute("aria-pressed", id === current ? "true" : "false");
      dot.addEventListener("click", () => call("setThemePreset", id));
      swatches.append(dot);
    });
  }
  if (hueInput) {
    if (document.activeElement !== hueInput && !hexEditing()) {
      themeHueShown = hasCustomHue ? Math.round(hue) : PRESET_HUE[THEME_PRESET_LIST.includes(state.themePreset) ? state.themePreset : "classic"] || 160;
      hueInput.value = String(themeHueShown);
      hueInput.style.setProperty("--thumb-hue", String(themeHueShown));
    }
    hueInput.classList.toggle("customized", hasCustomHue);
    hueInput.oninput = () => {
      hueInput.style.setProperty("--thumb-hue", hueInput.value);
      const v = Number(hueInput.value);
      if (Number.isFinite(v)) {
        themeHueShown = Math.max(0, Math.min(360, Math.round(v)));
        updateThemePreview();
      }
    };
    hueInput.onchange = () => {
      const v = Math.round(Number(hueInput.value));
      if (Number.isFinite(v) && v >= 0 && v <= 360) call("setThemeHue", v);
    };
  }
  const satInput = $("themeSat");
  if (satInput) {
    const sat = Number(state.themeSat);
    if (document.activeElement !== satInput && !hexEditing()) {
      themeSatShown = Number.isFinite(sat) && sat >= 0 && sat <= 100 ? Math.round(sat) : 100;
      satInput.value = String(themeSatShown);
    }
    satInput.oninput = () => {
      const v = Number(satInput.value);
      if (Number.isFinite(v)) {
        themeSatShown = Math.max(0, Math.min(100, Math.round(v)));
        updateThemePreview();
      }
    };
    satInput.onchange = () => {
      const v = Math.round(Number(satInput.value));
      if (Number.isFinite(v) && v >= 0 && v <= 100) call("setThemeSat", v);
    };
  }
  const keyHueInput = $("keyHue");
  if (keyHueInput) {
    const kv = Number(state.keyHue);
    const hasKeyHue = Number.isFinite(kv) && kv >= 0 && kv <= 360;
    if (document.activeElement !== keyHueInput) keyHueFollow = !hasKeyHue;
    if (document.activeElement !== keyHueInput && !hexEditing()) {
      keyHueShown = hasKeyHue ? Math.round(kv) : themeHueShown;
      keyHueInput.value = String(keyHueShown);
      keyHueInput.style.setProperty("--thumb-hue", String(keyHueShown));
    }
    keyHueInput.classList.toggle("customized", hasKeyHue);
    keyHueInput.oninput = () => {
      keyHueFollow = false;
      keyHueInput.style.setProperty("--thumb-hue", keyHueInput.value);
      const v = Number(keyHueInput.value);
      if (Number.isFinite(v)) {
        keyHueShown = Math.max(0, Math.min(360, Math.round(v)));
        updateThemePreview();
      }
    };
    keyHueInput.onchange = () => {
      const v = Math.round(Number(keyHueInput.value));
      if (Number.isFinite(v) && v >= 0 && v <= 360) call("setKeyHue", v);
    };
    const keySwatches = $("keyHueSwatches");
    if (keySwatches) {
      keySwatches.textContent = "";
      THEME_PRESET_LIST.forEach((id) => {
        const dot = document.createElement("button");
        dot.type = "button";
        const active = hasKeyHue && Math.round(kv) === PRESET_HUE[id];
        dot.className = "preset-swatch" + (active ? " active" : "");
        dot.style.setProperty("--sw", THEME_PRESET_COLORS[id] || "#23c890");
        dot.setAttribute("aria-label", t("preset." + id));
        dot.setAttribute("aria-pressed", active ? "true" : "false");
        dot.addEventListener("click", () => call("setKeyHue", PRESET_HUE[id]));
        keySwatches.append(dot);
      });
    }
  }
  const keySatInput = $("keySat");
  if (keySatInput) {
    const ks = Number(state.keySat);
    const hasKeySat = Number.isFinite(ks) && ks >= 0 && ks <= 100;
    if (document.activeElement !== keySatInput) keySatFollow = !hasKeySat;
    if (document.activeElement !== keySatInput && !hexEditing()) {
      keySatShown = hasKeySat ? Math.round(ks) : themeSatShown;
      keySatInput.value = String(keySatShown);
    }
    rangeOut("keySat", keySatShown + "%");
    keySatInput.oninput = () => {
      keySatFollow = false;
      const v = Number(keySatInput.value);
      if (Number.isFinite(v)) {
        keySatShown = Math.max(0, Math.min(100, Math.round(v)));
        rangeOut("keySat", keySatShown + "%");
        updateThemePreview();
      }
    };
    keySatInput.onchange = () => {
      const v = Math.round(Number(keySatInput.value));
      if (Number.isFinite(v) && v >= 0 && v <= 100) call("setKeySat", v);
    };
  }
  const opacity = $("keyOpacity");
  if (opacity) {
    const opPct = Math.max(5, Math.min(100, Number((_i = state.keyOpacity) != null ? _i : 100)));
    pvKeyAlpha = opPct / 100;
    opacity.value = String(opPct);
    rangeOut("keyOpacity", opPct + "%");
  }
  const toastMsInput = $("toastMs");
  if (toastMsInput) {
    const ms = Math.max(300, Math.min(1e4, Number((_j = state.toastMs) != null ? _j : 1600)));
    toastMsInput.value = String(ms);
    rangeOut("toastMs", ms + " ms");
  }
  const pvBg = /* @__PURE__ */ __name((imgKey, srcKey) => state[srcKey] && state[srcKey] !== "none" && state[imgKey] ? `url("${state[imgKey].startsWith("https://feelime.local/keyboard/background/") ? state[imgKey] : "data:image/jpeg;base64," + state[imgKey]}")` : "none", "pvBg");
  pvBgLightImg = pvBg("bgImageLight", "bgImageLightSource");
  pvBgDarkImg = pvBg("bgImageDark", "bgImageDarkSource");
  updateThemePreview();
  const bubble = $("keyBubble");
  if (bubble) bubble.checked = state.keyBubble === true;
  const shadow = $("keyShadow");
  if (shadow) {
    shadow.disabled = typeof state.keyShadow !== "boolean";
    shadow.checked = state.keyShadow !== false;
  }
  const pinyinLowercase = $("pinyinLowercase");
  pinyinLowercase.disabled = typeof state.pinyinLowercase !== "boolean";
  pinyinLowercase.checked = state.pinyinLowercase === true;
  $("pairedSymbols").checked = state.pairedSymbols === true;
  const guard = $("cnEnComposingGuard");
  if (guard) guard.checked = state.cnEnComposingGuard === true;
  const scrub = $("preeditScrub");
  if (scrub) scrub.checked = state.preeditScrub === true;
  const symSplit = $("bottomSymSplit");
  if (symSplit) symSplit.checked = state.bottomSymSplit === true;
  const vrh = $("voiceReadyHaptic");
  if (vrh) vrh.checked = state.voiceReadyHaptic === true;
  const lingerSel = $("bubbleLinger");
  if (lingerSel && document.activeElement !== lingerSel) {
    lingerSel.value = String((_k = state.bubbleLinger) != null ? _k : 400);
  }
  const kbHeight = $("kbHeight");
  if (kbHeight) {
    const min = Number((_l = state.kbHeightMin) != null ? _l : 226);
    const max = Number((_m = state.kbHeightMax) != null ? _m : 400);
    kbHeight.min = String(min);
    kbHeight.max = String(max);
    kbHeight.step = "5";
    const saved = Number((_n = state.kbHeightPortrait) != null ? _n : 0);
    kbHeight.value = String(saved >= min ? saved : 272);
    kbHeight.dataset.default = "272";
    rangeOut("kbHeight", kbHeight.value + " px");
  }
  [["bgImageLight", "bgImageLightSource"], ["bgImageDark", "bgImageDarkSource"]].forEach(([id, key]) => {
    const sel = $(id);
    if (!sel) return;
    const src = state[key] || "none";
    let opt = sel.querySelector('option[value="custom"]');
    if (src === "custom" && !opt) {
      opt = document.createElement("option");
      opt.value = "custom";
      opt.textContent = t("\u81EA\u5B9A\u4E49");
      sel.append(opt);
    }
    if (opt && src !== "custom") opt.remove();
    sel.value = src === "custom" ? "custom" : src;
  });
  setSelect("holdMs", (_o = state.holdMs) != null ? _o : 350, ["200", "300", "350", "450", "600"]);
  setSelect("scrubSpeed", (_p = state.scrubSpeed) != null ? _p : 3, ["1", "2", "3", "4", "5"]);
  const flickSwap = $("flickSwap");
  if (flickSwap) flickSwap.checked = state.flickSwap === true;
  const doubleShiftLock = $("doubleShiftLock");
  if (doubleShiftLock) doubleShiftLock.checked = state.doubleShiftLock === true;
  setSelect("popupSnap", (_q = state.popupSnap) != null ? _q : 1, ["0", "1", "2"]);
  const setToggle = /* @__PURE__ */ __name((id, value) => {
    const node = $(id);
    if (node && document.activeElement !== node) node.checked = !!value;
  }, "setToggle");
  setToggle("keySound", state.keySound);
  const vol = $("keySoundVolume");
  if (vol && document.activeElement !== vol) vol.value = String((_r = state.keySoundVolume) != null ? _r : 60);
  if (vol) rangeOut("keySoundVolume", vol.value + "%");
  setSelect("keyHapticStrength", String((_s = state.keyHapticStrength) != null ? _s : 1), ["0", "1", "2"]);
  {
    const style = state.keySoundStyle || "default";
    const sel = $("keySoundStyle");
    if (sel && document.activeElement !== sel) sel.value = style;
    const name = $("keySoundName");
    if (name) name.textContent = state.keySoundName ? t("feel.keySound.current") + state.keySoundName : t("feel.keySound.none");
    const fileRow = $("keySoundFileRow");
    if (fileRow) fileRow.hidden = !(style === "custom" || state.keySoundName);
  }
  setToggle("keyHaptic", state.keyHaptic);
  setToggle("preeditBold", state.preeditBold);
}
__name(renderFeel, "renderFeel");
const PAIR_GROUPS = {
  cn: [
    ["\uFF08", "\uFF09"],
    ["\u3010", "\u3011"],
    ["\uFF3B", "\uFF3D"],
    ["\uFF5B", "\uFF5D"],
    ["\u300A", "\u300B"],
    ["\u300C", "\u300D"],
    ["\u300E", "\u300F"],
    ["\u201C", "\u201D"],
    ["\u2018", "\u2019"]
  ],
  en: [["(", ")"], ["[", "]"], ["{", "}"], ['"', '"'], ["'", "'"]]
};
function pairBoxes(group) {
  return Array.from(document.querySelectorAll(
    `input[data-pair-group="${group}"]`
  ));
}
__name(pairBoxes, "pairBoxes");
function pairsSelectedCsv(group) {
  return pairBoxes(group).filter((box) => box.checked).map((box) => box.value).join("");
}
__name(pairsSelectedCsv, "pairsSelectedCsv");
function renderPairPickers() {
  for (const [group, items] of Object.entries(PAIR_GROUPS)) {
    const grid = document.getElementById(group === "cn" ? "pairsCnGrid" : "pairsEnGrid");
    if (!grid) continue;
    grid.replaceChildren(...items.map(([open, close]) => {
      const label = document.createElement("label");
      label.className = "pair-cell";
      const box = document.createElement("input");
      box.type = "checkbox";
      box.value = open;
      box.dataset.pairGroup = group;
      box.addEventListener("change", () => {
        call("setPairedSymbolGroup", group, pairsSelectedCsv(group));
      });
      const glyph = document.createElement("span");
      glyph.textContent = open + " " + close;
      label.append(box, glyph);
      return label;
    }));
  }
}
__name(renderPairPickers, "renderPairPickers");
function renderPairs(state) {
  for (const group of Object.keys(PAIR_GROUPS)) {
    const csv = state[group === "cn" ? "pairedCn" : "pairedEn"];
    const picked = typeof csv === "string" ? new Set(Array.from(csv)) : null;
    for (const box of pairBoxes(group)) {
      box.checked = picked ? picked.has(box.value) : true;
    }
  }
}
__name(renderPairs, "renderPairs");
renderPairPickers();
function renderDoublePinyin(state) {
  $("sec-pinyin-engine").hidden = !state.pinyinEngine || state.feelimeOnly;
  $("pinyinEngine").value = state.pinyinEngine || "feelime";
  const select = $("dpScheme");
  if (!select) return;
  const known = window.FeelimeDp && window.FeelimeDp.schemes || ["ziranma", "flypy", "sogou"];
  const scheme = known.includes(state.dpScheme) ? state.dpScheme : "ziranma";
  if (document.activeElement !== select) select.value = scheme;
  const mask = Number(state.fuzzyPinyinMask) || 0;
  document.querySelectorAll("input[data-fuzzy-bit]").forEach((box) => {
    if (document.activeElement === box) return;
    box.checked = (mask & Number(box.dataset.fuzzyBit)) !== 0;
  });
  if (document.activeElement !== $("associationOn")) {
    $("associationOn").checked = !!state.associationOn;
  }
  if (document.activeElement !== $("backspaceAssocOn")) {
    $("backspaceAssocOn").checked = !!state.backspaceAssocOn;
  }
  if (document.activeElement !== $("wxSlashOn")) {
    $("wxSlashOn").checked = !!state.wxSlashOn;
  }
  if (document.activeElement !== $("dynamicDateTimeOn")) {
    $("dynamicDateTimeOn").checked = state.dynamicDateTimeOn !== false;
  }
  $("dpNote").textContent = t(`input.double.note.${select.value}`);
  renderDpKeymap(select.value);
}
__name(renderDoublePinyin, "renderDoublePinyin");
function renderDpKeymap(scheme) {
  const host = $("dpKeymap");
  if (!host) return;
  host.replaceChildren();
  const data = window.FeelimeDp || {};
  const rows = data.maps && data.maps[scheme];
  if (!Array.isArray(rows)) return;
  const caption = document.createElement("div");
  caption.className = "hint block";
  caption.textContent = t("input.double.mapCaption");
  host.append(caption);
  rows.forEach((cells) => {
    const row = document.createElement("div");
    row.className = "kmap-row";
    cells.forEach(([key, first, second, initial]) => {
      const cell = document.createElement("div");
      cell.className = "kmap-key";
      const cap = document.createElement("b");
      cap.textContent = key === ";" ? ";" : key.toUpperCase();
      cell.append(cap);
      [first, second].forEach((final) => {
        if (!final) return;
        const fin = document.createElement("span");
        fin.textContent = final;
        cell.append(fin);
      });
      if (initial) {
        const ini = document.createElement("i");
        ini.textContent = initial;
        cell.append(ini);
      }
      row.append(cell);
    });
    host.append(row);
  });
}
__name(renderDpKeymap, "renderDpKeymap");
function renderIme(state) {
  const ime = state.ime || {};
  const details = $("imeDetails");
  if (details && typeof ime.enabled === "boolean" && typeof ime.isDefault === "boolean") {
    const ready = String(ime.enabled && ime.isDefault);
    if (details.dataset.ready !== ready) details.open = ready !== "true";
    details.dataset.ready = ready;
  }
  if ($("imeOverviewStatus")) $("imeOverviewStatus").textContent = ime.enabled && ime.isDefault ? uiLocale === "en" ? "Ready" : "\u5DF2\u5C31\u7EEA" : uiLocale === "en" ? "Setup needed" : "\u9700\u8981\u8BBE\u7F6E";
  setLed("imeEnabledRow", !!ime.enabled);
  setLed("imeDefaultRow", !!ime.isDefault);
  $("btnEnableIme").hidden = !!ime.enabled;
  $("btnPickIme").hidden = !!ime.isDefault;
}
__name(renderIme, "renderIme");
function setLed(rowId, ok) {
  const row = $(rowId);
  if (!row) return;
  const led = row.querySelector("[data-led]");
  if (led) led.className = `led ${ok ? "ok" : "warn"}`;
}
__name(setLed, "setLed");
function renderVoice(state) {
  var _a;
  $("voiceFirst").checked = state.voiceFirst === true;
  $("voiceFirst").disabled = typeof state.voiceFirst !== "boolean";
  $("voiceFirstGuide").hidden = !state.voiceFirst;
  renderSpaceHold(state);
  const source = state.modelDownloadSource || {};
  if (document.activeElement !== $("modelDownloadCustom")) {
    $("modelDownloadCustom").value = source.customBase || "";
  }
  renderModelSourceRows(source, state.modelSourceSpeed || {}, ((_a = state.asr) == null ? void 0 : _a.engine) === "xasr");
  $("modelSourceCustomBox").hidden = source.mode !== "custom";
  const mic = state.mic || {};
  setLed("micRow", !!mic.granted);
  $("btnMic").hidden = !!mic.granted;
  $("micRow").hidden = !!mic.granted;
  const host = $("modelRows");
  const models = Array.isArray(state.models) ? state.models : [];
  const existing = new Map([...host.querySelectorAll(".model")].map((node) => [node.dataset.id, node]));
  const current = /* @__PURE__ */ new Set();
  const modelBusy = models.some((model) => model.state === "downloading" || model.state === "importing");
  $("asrEngine").disabled = modelBusy;
  $("asrMode").disabled = modelBusy;
  $("tinyLanguage").disabled = modelBusy;
  $("tinySource").disabled = modelBusy;
  const tiny = state.asr && state.asr.engine === "tinyasr";
  $("btnOpenModelSources").hidden = !!tiny;
  models.forEach((model) => {
    current.add(model.id);
    let node = existing.get(model.id);
    if (!node) {
      node = buildModelRow(model);
      host.append(node);
    }
    updateModelRow(node, model);
    const selectedSet = state.asr && state.asr.engine === "xasr" ? "xasr-set" : "default-set";
    node.hidden = tiny ? !model.id.startsWith("tinyasr-") : model.id.startsWith("tinyasr-") || models.some((x) => x.id === selectedSet) && model.id !== selectedSet;
  });
  existing.forEach((node, id) => {
    if (!current.has(id)) node.remove();
  });
  const sourceKey = source.active || "";
  const sourceLabel = sourceKey ? t("voice.downloadSource." + sourceKey) : "";
  $("activeModelSource").hidden = !sourceKey || (transfer == null ? void 0 : transfer.id) === "mozc";
  $("activeModelSource").textContent = sourceKey === "auto" ? t("voice.downloadSource.probing") : t("voice.downloadSource.active", { source: sourceLabel });
  $("modelSourceSummary").textContent = t("voice.downloadSource." + (source.mode || "auto"));
}
__name(renderVoice, "renderVoice");
function renderModelSourceRows(source, speed, xasr) {
  const host = $("modelSourceRows");
  if (!host) return;
  const mode = ["auto", "modelscope", "gitee", "github", "ghproxy", "custom"].includes(source.mode) ? source.mode : "auto";
  const entries = Object.entries(speed).filter(([key]) => key !== "running");
  const values = entries.filter(([key]) => key !== "custom").map(([, value]) => value).filter((value) => value > 0);
  const fastest = values.length ? Math.min(...values) : null;
  const button = $("btnSpeedTest");
  if (button) {
    button.disabled = !!speed.running;
    button.textContent = speed.running ? t("voice.downloadSource.testing") : t("voice.downloadSource.speedTest");
  }
  host.querySelectorAll(".source-row").forEach((node) => node.remove());
  [
    ["auto", "voice.downloadSource.auto"],
    ...xasr ? [["modelscope", "voice.downloadSource.modelscope"]] : [],
    ["gitee", "voice.downloadSource.gitee"],
    ["github", "voice.downloadSource.github"],
    ["ghproxy", "voice.downloadSource.ghproxy"],
    ["custom", "voice.downloadSource.custom"]
  ].forEach(([value, labelKey]) => {
    const row = document.createElement("button");
    row.type = "button";
    row.className = `source-row${mode === value ? " active" : ""}`;
    row.setAttribute("role", "radio");
    row.setAttribute("aria-checked", mode === value ? "true" : "false");
    const label = document.createElement("span");
    label.className = "source-row-label";
    const dot = document.createElement("i");
    dot.className = "source-dot";
    dot.setAttribute("aria-hidden", "true");
    label.append(dot);
    const labelText = document.createElement("span");
    labelText.textContent = t(labelKey);
    label.append(labelText);
    if (fastest !== null && speed[value] === fastest && value !== "custom") {
      const badge = document.createElement("em");
      badge.className = "source-fastest";
      badge.textContent = t("voice.downloadSource.fastest");
      label.append(badge);
    }
    row.append(label);
    if (Object.prototype.hasOwnProperty.call(speed, value)) {
      const result = document.createElement("span");
      result.className = speed[value] > 0 ? "source-ms" : "source-fail";
      result.textContent = speed[value] > 0 ? `${(250 / speed[value]).toFixed(1)} MB/s` : t("voice.downloadSource.unavailable");
      row.append(result);
    }
    row.addEventListener("click", () => {
      if (value === "custom") {
        $("modelSourceCustomBox").hidden = false;
        $("modelDownloadCustom").focus();
        return;
      }
      call("setModelDownloadSource", value, $("modelDownloadCustom").value || "");
      setNote("modelNote", t("note.saved"));
    });
    host.append(row);
  });
}
__name(renderModelSourceRows, "renderModelSourceRows");
function buildModelRow(model) {
  const node = document.createElement("div");
  node.className = "model";
  node.dataset.id = model.id;
  node.innerHTML = `
        <div class="model-head">
            <span class="model-name"></span>
            <span class="model-size"></span>
        </div>
        <p class="model-status"></p>
        <div class="progress" hidden><i></i></div>
        <div class="model-actions"></div>`;
  node.querySelector(".model-name").textContent = modelTitle(model);
  node.querySelector(".model-size").textContent = mb(model.sizeBytes);
  const actions = node.querySelector(".model-actions");
  const button = /* @__PURE__ */ __name((kind, className, textKey) => {
    const buttonNode = document.createElement("button");
    buttonNode.type = "button";
    buttonNode.className = `btn small ${className}`.trim();
    buttonNode.textContent = t(textKey);
    buttonNode.setAttribute("aria-label", `${t(textKey)}: ${modelTitle(model)}`);
    buttonNode.dataset.action = kind;
    if (kind === "download") buttonNode.addEventListener("click", () => {
      lastModelError = null;
      setNote("modelNote", "");
      if ((transfer == null ? void 0 : transfer.id) === model.id) showTransfer();
      else showDownload((lastState.models || []).find((m) => m.id === model.id) || model);
    });
    if (kind === "cancel") buttonNode.addEventListener("click", () => call("cancelModelDownload"));
    if (kind === "remove") buttonNode.addEventListener("click", () => call("deleteModel", model.id));
    if (kind === "import") buttonNode.addEventListener("click", () => {
      lastModelError = null;
      setNote("modelNote", "");
      const membersBox = node.querySelector(".model-members");
      if (membersBox) membersBox.hidden = !membersBox.hidden;
      else call("openModelDocument", model.id);
    });
    return buttonNode;
  }, "button");
  actions.append(
    button("download", "primary", "model.download"),
    button("cancel", "", "model.cancel"),
    button("remove", "link", "model.remove"),
    button("import", "", "model.import")
  );
  const management = document.createElement("details");
  management.className = "model-management";
  const summary = document.createElement("summary");
  summary.className = "settings-disclosure";
  summary.innerHTML = '<span class="model-management-label"></span><svg class="settings-chevron" viewBox="0 0 20 20" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m5 8 5 5 5-5"/></svg>';
  summary.querySelector(".model-management-label").textContent = t("voice.model.manage");
  management.append(summary);
  const managementActions = document.createElement("div");
  managementActions.className = "model-management-actions";
  managementActions.append(actions.querySelector('[data-action="remove"]'), actions.querySelector('[data-action="import"]'));
  management.append(managementActions);
  node.append(management);
  if (Array.isArray(model.members)) {
    const membersBox = document.createElement("div");
    membersBox.className = "model-members";
    membersBox.hidden = true;
    management.append(membersBox);
  }
  return node;
}
__name(buildModelRow, "buildModelRow");
function updateModelRow(node, model) {
  const status = node.querySelector(".model-status");
  const bar = node.querySelector(".progress");
  const download = node.querySelector('[data-action="download"]');
  const cancel = node.querySelector('[data-action="cancel"]');
  const remove = node.querySelector('[data-action="remove"]');
  const importer = node.querySelector('[data-action="import"]');
  const members = Array.isArray(model.members) ? model.members : null;
  node.querySelector(".model-name").textContent = modelTitle(model);
  const hasArchive = (model.downloadBytes > model.sizeBytes || model.id.startsWith("tinyasr-")) && model.state !== "built_in" && model.state !== "installed";
  node.querySelector(".model-size").textContent = hasArchive ? t(model.id.startsWith("tinyasr-") ? "voice.tiny.size" : "model.transferSize", { download: mb(model.downloadBytes), installed: mb(model.sizeBytes) }) : mb(model.sizeBytes);
  node.querySelectorAll("[data-action]").forEach((button) => {
    const key = {
      download: model.state === "broken" ? "model.redownload" : "model.download",
      cancel: "model.cancel",
      remove: "model.remove",
      import: members ? "model.importOne" : "model.import"
    }[button.dataset.action];
    if (key) {
      button.textContent = t(key);
      button.setAttribute("aria-label", `${t(key)}: ${modelTitle(model)}`);
    }
  });
  status.className = "model-status";
  bar.hidden = true;
  cancel.hidden = true;
  remove.hidden = true;
  importer.hidden = model.importable === false;
  download.hidden = true;
  switch (model.state) {
    case "built_in":
      if (model.errorCode) {
        status.textContent = modelErrorText(model);
        status.classList.add("bad");
        download.textContent = t("model.redownload");
        download.hidden = false;
      } else {
        status.textContent = t("model.builtIn");
        status.classList.add("ok");
      }
      break;
    case "installed":
      if (model.errorCode) {
        status.textContent = modelErrorText(model);
        status.classList.add("bad");
        download.textContent = t("model.redownload");
        download.hidden = false;
        remove.hidden = false;
      } else {
        status.textContent = t("model.installed");
        status.classList.add("ok");
        remove.hidden = false;
      }
      break;
    case "downloading":
      status.textContent = downloadingText(model.id, lastPercentFor(model.id));
      status.classList.add("warn");
      bar.hidden = false;
      bar.firstElementChild.style.width = `${lastPercentFor(model.id)}%`;
      cancel.hidden = false;
      download.hidden = false;
      importer.hidden = true;
      break;
    case "importing":
      status.textContent = t("model.importing");
      status.classList.add("warn");
      bar.hidden = false;
      cancel.hidden = false;
      importer.hidden = true;
      break;
    case "broken":
      status.textContent = model.errorCode ? modelErrorText(model) : t("model.broken");
      status.classList.add("bad");
      download.textContent = t("model.redownload");
      download.hidden = false;
      break;
    case "partial":
      if (model.errorCode) {
        status.textContent = modelErrorText(model);
        status.classList.add("bad");
      } else {
        status.textContent = t("model.partial", { ready: model.ready, total: members ? members.length : 0 });
        status.classList.add("warn");
      }
      download.hidden = false;
      remove.hidden = !(members || []).some((member) => member.state === "installed");
      break;
    default:
      if (model.errorCode) {
        status.textContent = modelErrorText(model);
        status.classList.add("bad");
        download.textContent = t("model.redownload");
      } else {
        status.textContent = t("model.missing", { size: mb(model.downloadBytes || model.sizeBytes) });
        download.textContent = t("model.download");
      }
      download.hidden = false;
      break;
  }
  if (members) renderModelMembers(node, model);
  node.dataset.ready = String(model.state === "installed" || model.state === "built_in");
  const management = node.querySelector(".model-management");
  if (management) {
    management.hidden = remove.hidden && importer.hidden;
    management.querySelector(".model-management-label").textContent = t("voice.model.manage");
  }
  node.querySelector(".model-actions").hidden = download.hidden && cancel.hidden;
  if (model.state === "downloading") {
    download.textContent = uiLocale === "en" ? "Progress / Source" : "\u8FDB\u5EA6\u4E0E\u6362\u6E90";
    download.setAttribute("aria-label", download.textContent);
  } else if (!download.hidden && model.partialBytes) {
    download.textContent = (uiLocale === "en" ? "Resume" : "\u7EE7\u7EED\u4E0B\u8F7D") + " \xB7 " + mb(model.partialBytes);
    download.setAttribute("aria-label", download.textContent);
  } else if (!download.hidden && !model.errorCode) download.textContent = t("model.download") + " \xB7 " + mb(model.downloadBytes || model.sizeBytes);
}
__name(updateModelRow, "updateModelRow");
function renderModelMembers(node, model) {
  const box = node.querySelector(".model-members");
  if (!box) return;
  box.textContent = "";
  const busy = model.state === "downloading" || model.state === "importing";
  (model.members || []).forEach((member) => {
    const row = document.createElement("div");
    row.className = "model-member";
    row.dataset.memberId = member.id;
    const name = document.createElement("span");
    name.className = "model-member-name";
    name.textContent = modelTitle(member);
    const status = document.createElement("span");
    status.className = `model-status ${memberStateClass(member)}`;
    status.textContent = memberStatusText(member);
    row.append(name, status);
    if (member.importable !== false && !busy) {
      const importer = document.createElement("button");
      importer.type = "button";
      importer.className = "btn small";
      importer.dataset.action = "import";
      importer.textContent = t("model.import");
      importer.setAttribute("aria-label", `${t("model.import")}: ${modelTitle(member)}`);
      importer.addEventListener("click", () => {
        lastModelError = null;
        setNote("modelNote", "");
        call("openModelDocument", member.id);
      });
      row.append(importer);
    }
    box.append(row);
  });
}
__name(renderModelMembers, "renderModelMembers");
function modelErrorText(model) {
  const message = eventText(model, "error.MODEL_DOWNLOAD_FAILED");
  const member = model.errorMember && (model.members || []).find((item) => item.id === model.errorMember);
  return member ? t("model.memberError", { name: modelTitle(member), message }) : message;
}
__name(modelErrorText, "modelErrorText");
function memberStatusText(member) {
  if (member.errorCode) return eventText(member, "error.MODEL_DOWNLOAD_FAILED");
  switch (member.state) {
    case "built_in":
      return t("model.builtIn");
    case "installed":
      return t("model.installed");
    // 整套的进度事件只带整套 id，成员自己的百分比页面不知道。
    case "downloading":
      return t("model.memberDownloading");
    case "importing":
      return t("model.importing");
    case "broken":
      return t("model.broken");
    default:
      return t("model.missing", { size: mb(member.downloadBytes || member.sizeBytes) });
  }
}
__name(memberStatusText, "memberStatusText");
function memberStateClass(member) {
  if (member.errorCode || member.state === "broken") return "bad";
  if (member.state === "downloading" || member.state === "importing") return "warn";
  return member.state === "built_in" || member.state === "installed" ? "ok" : "";
}
__name(memberStateClass, "memberStateClass");
function lastPercentFor(id) {
  var _a;
  return (_a = progressPercent[id]) != null ? _a : 0;
}
__name(lastPercentFor, "lastPercentFor");
function downloadingText(id, percent) {
  const member = progressMember[id];
  return t("model.downloading", { percent }) + (member ? ` \xB7 ${member}` : "");
}
__name(downloadingText, "downloadingText");
function renderProgress(event) {
  const percent = Math.max(0, Math.min(100, Number(event.percent) || 0));
  progressPercent[event.id] = percent;
  progressMember[event.id] = String(event.member || "");
  const node = document.querySelector(`.model[data-id="${event.id}"]`);
  if (!node) return;
  const bar = node.querySelector(".progress");
  const status = node.querySelector(".model-status");
  bar.hidden = false;
  bar.firstElementChild.style.width = `${percent}%`;
  status.textContent = t("model.downloadingBytes", {
    percent,
    done: mb(event.doneBytes),
    total: mb(event.totalBytes)
  }) + (event.member ? ` \xB7 ${event.member}` : "");
}
__name(renderProgress, "renderProgress");
function renderImportStatus(event) {
  const node = document.querySelector(`.model[data-id="${event.id}"]`) || document.querySelector(`.model-member[data-member-id="${event.id}"]`);
  if (!node) return;
  const status = node.querySelector(".model-status");
  const labels = {
    reading: "model.importing",
    validating: "model.importValidating",
    installing: "model.importInstalling"
  };
  status.textContent = t(labels[event.status] || "model.importing");
  status.className = "model-status warn";
}
__name(renderImportStatus, "renderImportStatus");
function renderModelConsent(event) {
  lastModelError = null;
  pendingModelConsent = {
    id: String(event.id || ""),
    name: String(event.name || event.id || ""),
    bytes: Number(event.bytes || 0)
  };
  const consent = $("modelConsent");
  consent.hidden = false;
  $("modelConsentMessage").textContent = t("model.consent.message", {
    name: pendingModelConsent.name,
    bytes: mb(pendingModelConsent.bytes)
  });
  setNote("modelNote", "");
}
__name(renderModelConsent, "renderModelConsent");
function hideModelConsent() {
  pendingModelConsent = null;
  const consent = $("modelConsent");
  if (consent) consent.hidden = true;
}
__name(hideModelConsent, "hideModelConsent");
let asrHotwordsDirty = false;
function clockLabel(epochMs) {
  const at = new Date(Number(epochMs));
  if (!epochMs || Number.isNaN(at.getTime())) return "";
  const now = /* @__PURE__ */ new Date();
  const sameDay = at.getFullYear() === now.getFullYear() && at.getMonth() === now.getMonth() && at.getDate() === now.getDate();
  const time = at.toTimeString().slice(0, 5);
  return sameDay ? time : `${at.getMonth() + 1}/${at.getDate()} ${time}`;
}
__name(clockLabel, "clockLabel");
function renderAsr(state) {
  const asr = state.asr || {};
  const tiny = asr.engine === "tinyasr";
  const engine = tiny ? "tinyasr" : asr.engine === "xasr" ? "xasr" : "default";
  $("tinyOptions").hidden = !tiny;
  ["asrModeRow", "asrModeHint", "sec-hotwords", "numItnRow", "asrCompactSingleLettersRow"].forEach((id) => {
    $(id).hidden = tiny;
  });
  if (tiny) {
    const select = $("tinyLanguage");
    select.textContent = "";
    const names = typeof Intl !== "undefined" && typeof Intl.DisplayNames === "function" ? new Intl.DisplayNames([uiLocale], { type: "language" }) : null;
    for (const code of asr.tinyLanguages || []) {
      const option = document.createElement("option");
      option.value = code;
      const base = code.split(/[-_]/)[0];
      const label = names ? names.of(base) : base;
      option.textContent = label === code ? code : label + " \xB7 " + code;
      select.append(option);
    }
    select.value = asr.tinyLanguage;
    $("tinyStreaming").checked = asr.tinyStreaming === true;
    $("tinySource").value = asr.tinySource || "auto";
    $("tinyMs").textContent = t("voice.tiny.copy", { name: "ModelScope" });
    $("tinyHf").textContent = t("voice.tiny.copy", { name: "Hugging Face" });
  }
  $("asrEngine").value = engine;
  const xasrOff = engine === "xasr" && asr.engineReady !== true;
  const xasrFailed = engine === "xasr" && asr.engineReady === true && asr.engineLoadFailed === true;
  $("asrEngineHint").textContent = tiny ? t("voice.tiny.hint") : t(engine !== "xasr" ? "voice.asr.engine.hintDefault" : xasrOff ? "voice.asr.engine.hintMissing" : xasrFailed ? "voice.asr.engine.hintLoadFailed" : "voice.asr.engine.hintXasr");
  $("asrLastEngine").textContent = asr.lastEngine && Number(asr.lastEngineAt) > 0 ? t("voice.asr.lastEngine.used", {
    engine: asr.lastEngine === "tinyasr" ? "TinyASR" : t(asr.lastEngine === "xasr" ? "voice.asr.engine.xasr" : "voice.asr.engine.default"),
    time: clockLabel(asr.lastEngineAt) || "?"
  }) : t("voice.asr.lastEngine.never");
  const mode = asr.mode === "streaming_only" ? "streaming_only" : asr.mode === "two_pass" ? "two_pass" : "final_only";
  const selection = asr.modeSelection || (asr.mode ? mode : "auto");
  $("asrMode").value = ["two_pass", "streaming_only", "final_only"].includes(selection) ? selection : "auto";
  const autoOption = $("asrMode").querySelector('option[value="auto"]');
  if (autoOption) autoOption.textContent = t("voice.asr.mode.auto") + " \xB7 " + t("voice.asr.mode.finalOnly");
  $("asrModeHint").textContent = t("voice.mode." + mode);
  $("hotwordsEnabled").checked = asr.hotwordsEnabled !== false;
  $("hotwordsEditor").hidden = asr.hotwordsEnabled === false;
  $("asrIdleUnload").checked = asr.idleUnload === true;
  $("asrEchoCancellation").checked = asr.echoCancellation === true;
  const effectiveEngine = engine === "xasr" && !xasrOff && !xasrFailed ? "xasr" : "default";
  $("hotwordsSummaryLabel").textContent = t(mode === "final_only" && effectiveEngine === "default" ? "voice.asr.hotwordsFinalOnly" : "voice.hotwords.help");
  const field = $("hotwords");
  field.disabled = false;
  if (document.activeElement !== field && !asrHotwordsDirty) {
    field.value = asr.hotwords || "";
    if (!$("hotwordRows").contains(document.activeElement)) renderHotwordRows(field.value);
  }
  if (document.activeElement !== $("stripPeriod")) $("stripPeriod").checked = !!asr.stripPeriod;
  if (document.activeElement !== $("numItn")) $("numItn").checked = asr.itn === true;
  if (document.activeElement !== $("numItnForceAll")) $("numItnForceAll").checked = asr.itnForceAll === true;
  $("numItnForceAllRow").hidden = tiny || asr.itn !== true;
  if (document.activeElement !== $("asrCompactSingleLetters")) {
    $("asrCompactSingleLetters").checked = asr.compactSingleLetters === true;
  }
}
__name(renderAsr, "renderAsr");
const EXPERIENCE_BOOLS = [
  "hwTools",
  "hwVoice",
  "systemKeyHaptic",
  "adjacentCorrection",
  "autoNumpad",
  "numberFirst",
  "inkPinyin",
  "clipboardSuggestion",
  "cursorFeedback",
  "clipboardClearHaptic",
  "panelSmallIcons",
  "panelSeparators",
  "clipboardBackground"
];
const EXPERIENCE_NUMBERS = ["clipboardMaxItems", "clipboardBudgetMiB", "hapticAmplitude", "hapticDuration"];
$("correctionLimit").addEventListener("change", () => {
  call("setInputOption", "correctionLimit", $("correctionLimit").value);
});
function renderExperience(state) {
  $("correctionLimit").value = String(state.correctionLimit || 2);
  $("correctionLimit").disabled = state.adjacentCorrection === false;
  const defaults = { clipboardMaxItems: 200, clipboardBudgetMiB: 4, hapticAmplitude: 31, hapticDuration: 18 };
  EXPERIENCE_BOOLS.forEach((key) => {
    $(key).checked = state[key] === void 0 ? ["adjacentCorrection", "autoNumpad", "inkPinyin", "clipboardSuggestion", "clipboardBackground", "clipboardClearHaptic", "panelSeparators"].includes(key) : state[key] === true;
  });
  EXPERIENCE_NUMBERS.forEach((key) => {
    var _a;
    if (document.activeElement !== $(key)) $(key).value = String((_a = state[key]) != null ? _a : defaults[key]);
    const output = $(key + "Out");
    if (output) output.textContent = $(key).value + (key === "hapticAmplitude" ? "%" : " ms");
  });
  $("hapticAmplitude").disabled = !!state.systemKeyHaptic || state.keyHapticAmplitude === false;
  $("hapticDuration").disabled = !!state.systemKeyHaptic;
}
__name(renderExperience, "renderExperience");
EXPERIENCE_BOOLS.forEach((key) => $(key).addEventListener("change", () => {
  if (key === "adjacentCorrection") $("correctionLimit").disabled = !$(key).checked;
  if (key === "numberFirst" && $(key).checked) {
    if ($("bottomSymSplit").checked) setNote("bottomNumberModeNote", t("experience.disabledSplit"));
    $("bottomSymSplit").checked = false;
  }
  call("setInputOption", key, $(key).checked ? "1" : "0");
}));
EXPERIENCE_NUMBERS.forEach((key) => {
  $(key).addEventListener("input", () => {
    const output = $(key + "Out");
    if (output) output.textContent = $(key).value + (key === "hapticAmplitude" ? "%" : " ms");
  });
  $(key).addEventListener("change", () => call("setInputOption", key, $(key).value));
});
function renderCustom(state) {
  const custom = state.custom || {};
  $("customSummary").textContent = customSummary(custom.summary);
  const ckStatus = document.getElementById("ckStatus");
  if (ckStatus) ckStatus.textContent = customSummary(custom.summary);
  const symCard = document.getElementById("ckSymCard");
  if (symCard) symCard.hidden = false;
  if (document.activeElement !== $("customEnabled")) $("customEnabled").checked = !!custom.enabled;
  if (currentPage === "ckcategories") renderSymbolCategorySettings();
  if (document.activeElement !== $("customJson") && !$(`customJson`).value && !ckDirty) {
    $("customJson").value = custom.json || "";
  }
}
__name(renderCustom, "renderCustom");
function customSummary(summary) {
  const raw = String(summary || "");
  if (!raw || raw === "\u672A\u5B9A\u5236" || raw.toLowerCase() === "no custom keys") return t("custom.none");
  const count = raw.match(/(?:已定制\s*(\d+)|(?:custom keys?\s*)?(\d+)\s*custom keys?)/i);
  return count ? t("custom.count", { count: count[1] || count[2] }) : raw;
}
__name(customSummary, "customSummary");
let phraseItems = null;
let phraseEditing = -1;
function phraseState() {
  return { enabled: !!$("phrasesOn").checked, items: phraseItems };
}
__name(phraseState, "phraseState");
let searchIndex = null;
function buildSearchIndex() {
  const entries = [];
  document.querySelectorAll(".page").forEach((page) => {
    var _a;
    const pageName = page.dataset.page;
    if (pageName === "home") return;
    const pageTitle = ((_a = page.querySelector(".page-title")) == null ? void 0 : _a.textContent) || pageName;
    page.querySelectorAll("section.card").forEach((card) => {
      var _a2;
      const heading = card.querySelector(".section-heading h2");
      const title = ((_a2 = heading == null ? void 0 : heading.textContent) == null ? void 0 : _a2.trim()) || "";
      const cardKey = (heading == null ? void 0 : heading.id) || title;
      card.querySelectorAll(".row, label.row").forEach((row) => {
        var _a3, _b;
        const label = row.querySelector(".row-label span") || row.querySelector(".row-label");
        const labelText = ((_a3 = label == null ? void 0 : label.textContent) == null ? void 0 : _a3.trim()) || "";
        const hintParts = [];
        row.querySelectorAll("small").forEach((node) => hintParts.push(node.textContent));
        const keywords = [];
        row.querySelectorAll("[data-keywords]").forEach((node) => keywords.push(node.dataset.keywords));
        if (!labelText && !hintParts.length && !keywords.length) return;
        const control = row.querySelector("select[id], input[id], button[id]");
        const anchorId = control && control.id || ((_b = row.querySelector("[data-keywords][id]")) == null ? void 0 : _b.id) || row.id || (heading == null ? void 0 : heading.id) || "";
        entries.push({
          page: pageName,
          pageTitle,
          title: labelText || title,
          desc: hintParts.join(" ").replace(/\s+/g, " ").trim(),
          anchorId,
          anchorEl: row,
          cardKey,
          rowHit: true,
          text: [labelText, ...hintParts, ...keywords, title].filter(Boolean).join(" ").replace(/\s+/g, " ")
        });
      });
      const parts = [title];
      card.querySelectorAll(".row-label span, .row-label small").forEach((node) => {
        parts.push(node.textContent);
      });
      entries.push({
        page: pageName,
        pageTitle,
        title,
        desc: "",
        anchorId: (heading == null ? void 0 : heading.id) || "",
        anchorEl: heading || card,
        cardKey,
        rowHit: false,
        text: parts.filter(Boolean).join(" ").replace(/\s+/g, " ")
      });
    });
  });
  return entries;
}
__name(buildSearchIndex, "buildSearchIndex");
function flashAnchor(el) {
  if (!el) return;
  el.classList.remove("search-flash");
  void el.offsetWidth;
  el.classList.add("search-flash");
  setTimeout(() => el.classList.remove("search-flash"), 2100);
}
__name(flashAnchor, "flashAnchor");
function focusSetting(id) {
  const el = document.getElementById(id);
  if (!el) return false;
  const page = el.closest(".page");
  if (page && page.dataset.page) showPage(page.dataset.page);
  let ancestor = el.parentElement;
  while (ancestor) {
    if (ancestor.tagName === "DETAILS") ancestor.open = true;
    ancestor = ancestor.parentElement;
  }
  const row = el.closest(".row, label.row, section.card") || el;
  if (typeof row.scrollIntoView === "function") {
    row.scrollIntoView({ block: "center" });
  }
  flashAnchor(row);
  if (window.location) {
    lastAppliedHash = "#" + id;
    window.location.hash = lastAppliedHash;
  }
  return true;
}
__name(focusSetting, "focusSetting");
let lastAppliedHash = "";
function applyLocationHash() {
  const hash = window.location && window.location.hash || "";
  if (!hash || hash === lastAppliedHash) return;
  focusSetting(hash.slice(1));
}
__name(applyLocationHash, "applyLocationHash");
function runSettingsSearch(query) {
  $("clearSettingsSearch").hidden = !query;
  const box = $("searchResults");
  if (!box) return;
  const q = query.trim().toLowerCase();
  if (!q) {
    box.hidden = true;
    box.textContent = "";
    return;
  }
  if (!searchIndex) searchIndex = buildSearchIndex();
  const matched = searchIndex.filter((entry) => entry.text.toLowerCase().includes(q));
  matched.sort((a, b) => (b.title.toLowerCase().includes(q) ? 1 : 0) - (a.title.toLowerCase().includes(q) ? 1 : 0));
  const rowCards = new Set(matched.filter((e) => e.rowHit).map((e) => e.cardKey));
  const hits = matched.filter((e) => e.rowHit || !rowCards.has(e.cardKey)).slice(0, 12);
  box.textContent = "";
  if (!hits.length) {
    const empty = document.createElement("p");
    empty.className = "search-empty";
    empty.textContent = t("search.noResults");
    box.append(empty);
  } else {
    hits.forEach((entry) => {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "search-hit";
      const main = document.createElement("span");
      main.className = "search-hit-main";
      const label = document.createElement("span");
      label.textContent = entry.title || entry.pageTitle;
      main.append(label);
      if (entry.desc) {
        const desc = document.createElement("small");
        desc.className = "search-hit-desc";
        desc.textContent = entry.desc;
        main.append(desc);
      }
      const where = document.createElement("small");
      where.className = "search-hit-page";
      where.textContent = entry.pageTitle;
      button.append(main, where);
      button.addEventListener("click", () => {
        $("settingsSearch").value = "";
        $("clearSettingsSearch").hidden = true;
        box.hidden = true;
        if (entry.anchorId) {
          focusSetting(entry.anchorId);
        } else {
          showPage(entry.page);
          if (entry.anchorEl) {
            if (typeof entry.anchorEl.scrollIntoView === "function") {
              entry.anchorEl.scrollIntoView({ block: "center" });
            }
            flashAnchor(entry.anchorEl);
          }
        }
      });
      box.append(button);
    });
  }
  box.hidden = false;
}
__name(runSettingsSearch, "runSettingsSearch");
function decorateSettingsNavigation() {
  document.querySelectorAll(".page-head").forEach((head) => {
    const back = head.querySelector(".page-back");
    if (back) back.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m14 6-6 6 6 6M8 12h12"/></svg>';
  });
  const paths = {
    appearance: '<circle cx="12" cy="12" r="8"/><path d="M12 4v16M4 12h16"/>',
    input: '<rect x="3" y="5" width="18" height="14" rx="3"/><path d="M7 9h1m3 0h1m3 0h1M7 13h1m3 0h1m3 0h1m-8 3h8"/>',
    dict: '<path d="M4 4h7a3 3 0 0 1 3 3v13a4 4 0 0 0-4-2H4V4Zm10 3a3 3 0 0 1 3-3h3v14h-3a3 3 0 0 0-3 2"/>',
    voice: '<rect x="9" y="3" width="6" height="12" rx="3"/><path d="M5 10v2a7 7 0 0 0 14 0v-2M12 19v3"/>',
    update: '<path d="M12 16V3m-4 4 4-4 4 4M4 14v7h16v-7"/>',
    backup: '<path d="M4 7h16v13H4V7Zm3-3h10v3M9 12h6"/>',
    test: '<path d="m5 17 11-11 3 3L8 20H4v-4"/>',
    about: '<circle cx="12" cy="12" r="9"/><path d="M12 11v6m0-10v1"/>'
  };
  document.querySelectorAll("#entries .entry").forEach((entry) => {
    if (entry.querySelector(".entry-icon")) return;
    const icon = document.createElement("span");
    icon.className = "entry-icon";
    icon.setAttribute("aria-hidden", "true");
    icon.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">' + (paths[entry.dataset.target] || paths.about) + "</svg>";
    entry.insertBefore(icon, entry.firstChild);
  });
}
__name(decorateSettingsNavigation, "decorateSettingsNavigation");
decorateSettingsNavigation();
$("clearSettingsSearch").addEventListener("click", () => {
  $("settingsSearch").value = "";
  runSettingsSearch("");
  $("settingsSearch").focus();
});
$("settingsSearch").addEventListener("input", (event) => runSettingsSearch(event.target.value));
const kbAddonInstallBtn = $("kbAddonInstall");
if (kbAddonInstallBtn) {
  kbAddonInstallBtn.addEventListener("click", () => {
    const input = $("kbAddonUrl");
    const url = input ? input.value.trim() : "";
    if (!/^https:\/\//i.test(url)) {
      setNote("kbAddonNote", t("input.keyboards.installUrlHint"));
      return;
    }
    setNote("kbAddonNote", t("input.keyboards.installing"));
    call("installKeyboardAddonFromUrl", url);
  });
}
const kbAddonFileBtn = $("kbAddonFile");
if (kbAddonFileBtn) {
  kbAddonFileBtn.addEventListener("click", () => {
    setNote("kbAddonNote", t("input.keyboards.chooseFile"));
    call("openKeyboardAddonDocument");
  });
}
const AGENT_CATEGORIES = [
  { mode: "direct", labelKey: "input.agent.categoryDirect" },
  { mode: "pinyin", labelKey: "input.agent.categoryPinyin" },
  { mode: "double-pinyin", labelKey: "input.agent.categoryDouble" }
];
const AGENT_TEMPLATES = [
  {
    kind: "blank",
    mode: "direct",
    labelKey: "input.agent.templateBlank",
    hintKey: "input.agent.templateBlankHint",
    name: "\u65B0\u952E\u76D8"
  },
  {
    kind: "qwerty",
    mode: "direct",
    labelKey: "input.agent.templateQwerty",
    hintKey: "input.agent.templateQwertyHint",
    name: "26 \u952E\u76F4\u51FA"
  },
  {
    kind: "pinyin26",
    mode: "pinyin",
    labelKey: "input.agent.templatePinyin26",
    hintKey: "input.agent.templatePinyin26Hint",
    name: "26 \u952E\u5168\u62FC"
  },
  {
    kind: "pinyin14",
    mode: "pinyin",
    labelKey: "input.agent.templatePinyin14",
    hintKey: "input.agent.templatePinyin14Hint",
    name: "14 \u952E\u5168\u62FC"
  },
  {
    kind: "t9",
    mode: "pinyin",
    labelKey: "input.agent.templateT9",
    hintKey: "input.agent.templateT9Hint",
    name: "\u4E5D\u5BAB\u683C\u5168\u62FC"
  },
  {
    kind: "dp26",
    mode: "double-pinyin",
    labelKey: "input.agent.templateDp26",
    hintKey: "input.agent.templateDp26Hint",
    name: "26 \u952E\u53CC\u62FC"
  },
  {
    kind: "dp14",
    mode: "double-pinyin",
    labelKey: "input.agent.templateDp14",
    hintKey: "input.agent.templateDp14Hint",
    name: "14 \u952E\u53CC\u62FC"
  }
];
function agentTemplatesFor(mode) {
  return AGENT_TEMPLATES.filter((item) => item.mode === mode);
}
__name(agentTemplatesFor, "agentTemplatesFor");
const AGENT_DEFAULT_CONTEXT = 262144;
const AGENT_DEFAULT_MAX_OUTPUT = 128e3;
const AGENT_PROVIDER_PRESETS = [
  // 与 podic 的 providerPresets.ts 同步；当前只有地址、协议和模型名，
  // 没有模型额度预设，因此使用统一默认额度。
  {
    id: "openai",
    label: "OpenAI",
    baseUrl: "https://api.openai.com/v1",
    models: ["gpt-6.1-sol", "gpt-6-sol"]
  },
  {
    id: "anthropic",
    label: "Anthropic Claude",
    protocol: "anthropic",
    baseUrl: "https://api.anthropic.com",
    models: ["claude-sonnet-5-5", "claude-haiku-5-5"]
  },
  {
    id: "gemini",
    label: "Google Gemini",
    baseUrl: "https://generativelanguage.googleapis.com/v1beta/openai",
    models: ["gemini-3.8-flash", "gemini-flash-latest"]
  },
  {
    id: "grok",
    label: "xAI Grok",
    baseUrl: "https://api.x.ai/v1",
    models: ["grok-4.7", "grok-4.6"]
  },
  {
    id: "mistral",
    label: "Mistral",
    baseUrl: "https://api.mistral.ai/v1",
    models: ["mistral-large-latest"]
  },
  {
    id: "groq",
    label: "Groq",
    baseUrl: "https://api.groq.com/openai/v1",
    models: ["llama-3.3-70b-versatile"]
  },
  {
    id: "openrouter",
    label: "OpenRouter",
    baseUrl: "https://openrouter.ai/api/v1",
    models: ["openai/gpt-6.1-sol", "anthropic/claude-sonnet-5-5"]
  },
  {
    id: "perplexity",
    label: "Perplexity",
    baseUrl: "https://api.perplexity.ai",
    models: ["sonar-pro"]
  },
  {
    id: "together",
    label: "Together",
    baseUrl: "https://api.together.xyz/v1",
    models: ["meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8"]
  },
  {
    id: "fireworks",
    label: "Fireworks",
    baseUrl: "https://api.fireworks.ai/inference/v1",
    models: ["accounts/fireworks/models/kimi-k2-instruct"]
  },
  {
    id: "deepseek",
    label: "DeepSeek",
    baseUrl: "https://api.deepseek.com",
    models: ["deepseek-flash", "deepseek-v4-pro"]
  },
  {
    id: "zhipu",
    label: "\u667A\u8C31\uFF08bigmodel.cn\uFF09",
    baseUrl: "https://open.bigmodel.cn/api/paas/v4",
    models: ["glm-5.3-flashx", "glm-5.3-flash"]
  },
  {
    id: "zhipu-coding",
    label: "\u667A\u8C31 Coding Plan\uFF08bigmodel.cn\uFF09",
    baseUrl: "https://open.bigmodel.cn/api/coding/paas/v4",
    models: ["glm-5.3-flash", "glm-5.3-highspeed"]
  },
  {
    id: "zai",
    label: "z.ai\uFF08API \u6309\u91CF\uFF09",
    baseUrl: "https://api.z.ai/api/paas/v4",
    models: ["glm-5.3-flashx", "glm-5.3-flash"]
  },
  {
    id: "zai-coding",
    label: "z.ai\uFF08Coding Plan\uFF09",
    baseUrl: "https://api.z.ai/api/coding/paas/v4",
    models: ["glm-5.3-flash", "glm-5.3-highspeed"]
  },
  {
    id: "kimi",
    label: "Kimi\uFF08Moonshot\uFF09",
    baseUrl: "https://api.moonshot.cn/v1",
    models: ["kimi-k3", "kimi-k2.7-code-highspeed"]
  },
  {
    id: "kimi-coding",
    label: "Kimi Coding\uFF08kimi.com\uFF09",
    baseUrl: "https://api.kimi.com/coding/v1",
    models: ["kimi-for-coding", "k3-256k"]
  },
  {
    id: "minimax",
    label: "MiniMax",
    protocol: "anthropic",
    baseUrl: "https://api.minimax.cn/anthropic/v1",
    models: ["MiniMax-M3", "MiniMax-M2.7-highspeed"]
  },
  {
    id: "dashscope",
    label: "\u963F\u91CC\u4E91\u767E\u70BC",
    baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/v1",
    models: ["qwen3.8-flash", "qwen3.7-plus"]
  },
  {
    id: "dashscope-coding",
    label: "\u963F\u91CC\u4E91\u767E\u70BC\uFF08Coding Plan\uFF09",
    baseUrl: "https://coding.dashscope.aliyuncs.com/v1",
    models: ["qwen3.7-plus", "qwen3.6-plus"]
  },
  {
    id: "tencent-tokenhub",
    label: "\u817E\u8BAF\u4E91 TokenHub",
    baseUrl: "https://tokenhub.tencentmaas.com/v1",
    models: ["hy4-preview", "hy3"]
  },
  {
    id: "tencent-coding",
    label: "\u817E\u8BAF\u4E91 Coding Plan",
    baseUrl: "https://api.lkeap.cloud.tencent.com/coding/v3",
    models: ["tc-code-latest", "hunyuan-turbos"]
  },
  {
    id: "volc",
    label: "\u5B57\u8282\u706B\u5C71\u65B9\u821F",
    baseUrl: "https://ark.cn-beijing.volces.com/api/v3",
    models: ["doubao-seed-1-6", "deepseek-v3-1-terminus"]
  },
  {
    id: "volc-coding",
    label: "\u5B57\u8282\u706B\u5C71\u65B9\u821F\uFF08Coding Plan\uFF09",
    baseUrl: "https://ark.cn-beijing.volces.com/api/coding/v3",
    models: ["doubao-seed-code-1-6", "klm-r-11b"]
  },
  {
    id: "mimo",
    label: "\u5C0F\u7C73 MiMo",
    baseUrl: "https://api.xiaomimimo.com/v1",
    models: ["mimo-v2.6-pro", "mimo-v2.6-flash"]
  },
  {
    id: "mimo-token",
    label: "\u5C0F\u7C73 MiMo\uFF08Token Plan\uFF09",
    baseUrl: "https://token-plan-cn.xiaomimimo.com/v1",
    models: ["mimo-v2.6-pro", "mimo-v2.6-flash"]
  },
  {
    id: "siliconflow",
    label: "SiliconFlow \u7845\u57FA\u6D41\u52A8",
    baseUrl: "https://api.siliconflow.cn/v1",
    models: ["zai-org/GLM-5.2", "deepseek-ai/DeepSeek-V4-Pro"]
  },
  {
    id: "stepfun",
    label: "\u9636\u8DC3\u661F\u8FB0 StepFun",
    baseUrl: "https://api.stepfun.com/v1",
    models: ["step-5-preview", "step-3.7-flash"]
  },
  {
    id: "sensenova",
    label: "\u8BAF\u98DE\u661F\u706B SenseNova",
    baseUrl: "https://token.sensenova.cn/v1",
    models: ["sensenova-6.8-flash-lite", "deepseek-v4-pro"]
  },
  {
    id: "modelscope",
    label: "\u9B54\u642D ModelScope",
    baseUrl: "https://api-inference.modelscope.cn/v1",
    models: ["ZhipuAI/GLM-4.6", "Qwen/Qwen3-Coder-30B-A3B-Instruct"]
  }
];
const AGENT_TAB_IDS = ["agentTabGuide", "agentTabChat", "agentTabProvider"];
let agentTab = "guide";
let agentGuideTesting = false;
let agentProvider = null;
let agentApprovedTransfer = null;
let agentProviders = [];
let agentEditingProviderId = "";
let agentKeyPreview = "";
let agentProviderModels = [];
let agentProviderProtocol = "openai";
let agentProviderPreset = null;
let agentProviderDirty = false;
let agentProviderTest = null;
let agentTestResult = "";
let agentDraftList = [];
let agentDraft = null;
let agentSession = null;
let agentInstalled = null;
let agentPending = null;
let agentClock = null;
let agentCancelledIds = /* @__PURE__ */ new Set();
let agentInteractions = [];
let agentSentInteractions = null;
let agentCreateKind = "blank";
let agentCreateMode = "direct";
let agentCreateFace = null;
let agentFace = null;
let agentInputByDraft = {};
let agentKeyTypedOrigin = "";
let agentRenameTarget = null;
let agentTemplateLayouts = {};
let agentAutoScroll = true;
let agentFailures = {};
let agentRevisions = [];
function agentParseJson(text) {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch (_error) {
    return null;
  }
}
__name(agentParseJson, "agentParseJson");
function agentLocalized(name) {
  if (!name) return "";
  return uiLocale === "en" ? name.en || name.zh || "" : name.zh || name.en || "";
}
__name(agentLocalized, "agentLocalized");
function agentFormatTokens(value) {
  const n = Number(value) || 0;
  if (n >= 1e9) return (n / 1e9).toFixed(1).replace(/\.0$/, "") + "B";
  if (n >= 1e6) return (n / 1e6).toFixed(1).replace(/\.0$/, "") + "M";
  if (n >= 1e3) return (n / 1e3).toFixed(1).replace(/\.0$/, "") + "k";
  return String(n);
}
__name(agentFormatTokens, "agentFormatTokens");
function agentFormatDuration(ms) {
  const value = Number(ms) || 0;
  if (!value) return "";
  if (value < 1e3) return t("input.agent.ms", { n: value });
  return t("input.agent.seconds", { n: (value / 1e3).toFixed(1) });
}
__name(agentFormatDuration, "agentFormatDuration");
function agentFormatTime(at) {
  if (!at) return "";
  try {
    return new Date(at).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  } catch (_error) {
    return "";
  }
}
__name(agentFormatTime, "agentFormatTime");
function agentFormatStamp(at) {
  if (!at) return "";
  try {
    return new Date(at).toLocaleString();
  } catch (_error) {
    return "";
  }
}
__name(agentFormatStamp, "agentFormatStamp");
function agentHostOf(url) {
  try {
    return new URL(url).host;
  } catch (_error) {
    return String(url || "").replace(/^https?:\/\//, "").split("/")[0];
  }
}
__name(agentHostOf, "agentHostOf");
function agentBaseUrlWithScheme(value) {
  const text = String(value || "").trim();
  return !text || text.includes("://") || text.startsWith("/") ? text : "https://" + text;
}
__name(agentBaseUrlWithScheme, "agentBaseUrlWithScheme");
function agentOriginOf(url) {
  const text = agentBaseUrlWithScheme(url);
  if (!text) return "";
  const match = /^(https?):\/\/([^/:?#\s]+)(?::(\d+))?/i.exec(text);
  if (!match) return "";
  const scheme = match[1].toLowerCase();
  const port = match[3] || (scheme === "https" ? "443" : "80");
  return scheme + "://" + match[2].toLowerCase() + ":" + port;
}
__name(agentOriginOf, "agentOriginOf");
function agentRememberInput() {
  if (!agentDraft) return;
  const input = $("kbAgentInput");
  if (input) agentInputByDraft[agentDraft.draftId] = input.value;
}
__name(agentRememberInput, "agentRememberInput");
function agentRestoreInput() {
  const input = $("kbAgentInput");
  if (!input) return;
  input.value = agentDraft ? agentInputByDraft[agentDraft.draftId] || "" : "";
}
__name(agentRestoreInput, "agentRestoreInput");
function agentNearBottom() {
  if (typeof window === "undefined" || typeof document === "undefined") return true;
  const log = $("kbAgentLog");
  if (log && Number(log.scrollHeight) > Number(log.clientHeight) + 1) {
    return Number(log.scrollTop) + Number(log.clientHeight) >= Number(log.scrollHeight) - 32;
  }
  const root = document.documentElement;
  if (!root) return true;
  const height = Number(root.scrollHeight) || 0;
  if (!height) return true;
  const y = Number(window.scrollY) || 0;
  const view = Number(window.innerHeight) || 0;
  return y + view >= height - 120;
}
__name(agentNearBottom, "agentNearBottom");
function agentScrollToLatest(force) {
  if (!force && !agentAutoScroll) return;
  const log = $("kbAgentLog");
  if (log) {
    log.scrollTop = log.scrollHeight;
    return;
  }
  if (typeof window !== "undefined" && typeof window.scrollTo === "function") {
    window.scrollTo(0, document.documentElement && document.documentElement.scrollHeight || 0);
  }
}
__name(agentScrollToLatest, "agentScrollToLatest");
function agentJumpToPreview() {
  const card = $("kbAgentPreviewCard");
  if (!card) return;
  if ("open" in card) card.open = true;
  if (typeof card.scrollIntoView === "function") {
    card.scrollIntoView({ block: "start", behavior: "smooth" });
  }
}
__name(agentJumpToPreview, "agentJumpToPreview");
function agentShowTab(tab, remember = true) {
  agentTab = ["chat", "provider", "guide"].includes(tab) ? tab : "guide";
  AGENT_TAB_IDS.forEach((id) => {
    const node = $(id);
    if (!node) return;
    const active = node.dataset.agentTab === agentTab;
    node.classList.toggle("active", active);
    node.setAttribute("aria-selected", active ? "true" : "false");
    const panel = $(node.getAttribute("aria-controls"));
    if (panel) panel.hidden = !active;
  });
  if (remember) {
    call("setAgentLastTab", agentTab);
    window.scrollTo(0, 0);
  }
  if (agentTab === "provider") agentRefreshProvider(false);
}
__name(agentShowTab, "agentShowTab");
function agentOpenPage() {
  showPage("kbagent");
  if (agentTab !== "provider") agentRefreshProvider(false);
  agentShowPicker();
}
__name(agentOpenPage, "agentOpenPage");
function agentShowPicker() {
  agentRememberInput();
  agentCancelRename();
  const picker = $("kbAgentPicker");
  const create = $("kbAgentCreate");
  const chat = $("kbAgentChatView");
  if (picker) picker.hidden = false;
  if (create) create.hidden = true;
  if (chat) chat.hidden = true;
  agentDestroyCreateFace();
  agentDestroyPreview();
  agentRefreshList();
}
__name(agentShowPicker, "agentShowPicker");
function agentShowCreate() {
  if (agentPending) {
    setNote("kbAgentListNote", t("input.agent.stopFirst"));
    return;
  }
  const picker = $("kbAgentPicker");
  const create = $("kbAgentCreate");
  const chat = $("kbAgentChatView");
  if (picker) picker.hidden = true;
  if (chat) chat.hidden = true;
  if (create) create.hidden = false;
  agentCreateKind = "blank";
  agentCreateMode = "direct";
  agentRenderCategories();
  agentRenderTemplates();
  agentSelectTemplate("blank");
  const copy = $("kbAgentCopyCurrent");
  if (copy) copy.hidden = !agentDraft;
}
__name(agentShowCreate, "agentShowCreate");
function agentShowChat() {
  const picker = $("kbAgentPicker");
  const create = $("kbAgentCreate");
  const chat = $("kbAgentChatView");
  if (picker) picker.hidden = true;
  if (create) create.hidden = true;
  if (chat) chat.hidden = false;
  agentDestroyCreateFace();
}
__name(agentShowChat, "agentShowChat");
function agentRefreshList() {
  const host = $("kbAgentDraftList");
  if (!host) return;
  const raw = typeof BRIDGE.listKeyboardDrafts === "function" ? BRIDGE.listKeyboardDrafts(token) : "";
  const parsed = agentParseJson(raw);
  agentDraftList = Array.isArray(parsed) ? parsed : [];
  host.replaceChildren();
  if (!agentDraftList.length) {
    const empty = document.createElement("p");
    empty.className = "hint";
    empty.textContent = t("input.agent.noDrafts");
    host.append(empty);
    return;
  }
  agentDraftList.forEach((item) => {
    const row = document.createElement("div");
    row.className = "agent-draft-row";
    const main = document.createElement("button");
    main.type = "button";
    main.className = "agent-draft-main";
    const name = document.createElement("span");
    name.className = "agent-draft-name";
    name.textContent = agentLocalized(item.name) || t("input.agent.untitled");
    const meta = document.createElement("small");
    const bits = [t("input.agent.rev", { rev: item.rev || 1 })];
    const at = agentFormatTime(item.updatedAt);
    if (at) bits.push(t("input.agent.updatedAt", { time: at }));
    bits.push(item.installed && item.installed.current ? t("input.agent.installedBadge") : t("input.agent.notInstalledBadge"));
    meta.textContent = bits.join(" \xB7 ");
    main.append(name, meta);
    main.addEventListener("click", () => agentOpenDraft(item.draftId));
    const actions = document.createElement("div");
    actions.className = "agent-draft-actions";
    const copy = document.createElement("button");
    copy.type = "button";
    copy.className = "btn small";
    copy.textContent = t("input.agent.duplicate");
    copy.addEventListener("click", () => agentCopyDraft(item));
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "btn small danger agent-draft-remove";
    remove.textContent = t("input.keyboards.remove");
    remove.addEventListener("click", () => {
      showKbConfirm(
        t("input.agent.deleteDraftConfirm", {
          name: agentLocalized(item.name) || t("input.agent.untitled")
        }),
        () => call("deleteKeyboardDraftById", JSON.stringify({ draftId: item.draftId })),
        t("input.keyboards.remove")
      );
    });
    actions.append(copy, remove);
    row.append(main, actions);
    host.append(row);
  });
}
__name(agentRefreshList, "agentRefreshList");
function agentCopyDraft(item) {
  const name = (agentLocalized(item.name) || t("input.agent.untitled")) + " " + t("input.agent.copySuffix");
  agentCreateDraft({
    kind: "copy",
    source: "copy",
    parentId: item.draftId,
    name
  }, "kbAgentListNote");
}
__name(agentCopyDraft, "agentCopyDraft");
function agentOpenDraft(draftId) {
  if (agentPending) {
    setNote("kbAgentListNote", t("input.agent.stopFirst"));
    return;
  }
  if (agentDraft && agentDraft.draftId !== draftId) {
    agentRememberInput();
    agentCancelRename();
    const trial = $("kbAgentTrial");
    if (trial) trial.value = "";
    agentTrialHistory = [];
    agentTrialRedo = [];
    agentTrialDeletedPrefix = null;
  }
  const raw = typeof BRIDGE.openKeyboardDraftById === "function" ? BRIDGE.openKeyboardDraftById(draftId, token) : "";
  const data = agentParseJson(raw);
  if (!data || !data.draft) {
    setNote("kbAgentListNote", t("input.agent.openFailed"));
    agentRefreshList();
    return;
  }
  agentDraft = data.draft;
  agentSession = data.session || { summary: "", messages: [], totals: {} };
  agentInstalled = data.installed || null;
  agentInteractions = [];
  agentSentInteractions = null;
  agentRenderInteractions();
  agentRestoreInput();
  agentCancelRename();
  agentResetRevisions();
  agentShowChat();
  agentRenderHeader();
  agentRenderLog();
  agentRenderPreview();
  agentRenderModelSelect();
  agentSetBusy(false);
  agentShowStatus("");
  setNote("kbAgentNote", "");
}
__name(agentOpenDraft, "agentOpenDraft");
function agentRenderCategories() {
  const host = $("kbAgentCategories");
  if (!host) return;
  host.replaceChildren();
  AGENT_CATEGORIES.forEach((category) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "agent-category" + (category.mode === agentCreateMode ? " active" : "");
    button.dataset.mode = category.mode;
    button.textContent = t(category.labelKey);
    button.addEventListener("click", () => agentSelectCategory(category.mode));
    host.append(button);
  });
}
__name(agentRenderCategories, "agentRenderCategories");
function agentSelectCategory(mode) {
  agentCreateMode = mode;
  const items = agentTemplatesFor(mode);
  const name = $("kbAgentNewName");
  const wasDefault = !name || !name.value.trim() || AGENT_TEMPLATES.some((item) => item.name === name.value.trim());
  if (!items.some((item) => item.kind === agentCreateKind)) {
    agentCreateKind = items[0].kind;
  }
  if (wasDefault && name) {
    const item = items.find((entry) => entry.kind === agentCreateKind) || items[0];
    name.value = item.name;
  }
  agentRenderCategories();
  agentRenderTemplates();
  agentSelectTemplate(agentCreateKind);
}
__name(agentSelectCategory, "agentSelectCategory");
function agentRenderTemplates() {
  const host = $("kbAgentTemplates");
  if (!host) return;
  host.replaceChildren();
  agentTemplatesFor(agentCreateMode).forEach((item) => {
    const card = document.createElement("button");
    card.type = "button";
    card.className = "agent-template" + (item.kind === agentCreateKind ? " active" : "");
    card.dataset.kind = item.kind;
    const title = document.createElement("span");
    title.className = "agent-template-title";
    title.textContent = t(item.labelKey);
    const hint = document.createElement("small");
    hint.textContent = t(item.hintKey);
    card.append(title, hint);
    card.addEventListener("click", () => agentSelectTemplate(item.kind));
    host.append(card);
  });
}
__name(agentRenderTemplates, "agentRenderTemplates");
function agentSelectTemplate(kind) {
  agentCreateKind = kind;
  document.querySelectorAll(".agent-template").forEach((node) => {
    node.classList.toggle("active", node.dataset.kind === kind);
  });
  const item = AGENT_TEMPLATES.find((x) => x.kind === kind) || AGENT_TEMPLATES[0];
  const name = $("kbAgentNewName");
  if (name && !name.value.trim()) name.value = item.name;
  agentRenderTemplatePreview(kind);
}
__name(agentSelectTemplate, "agentSelectTemplate");
function agentRenderTemplatePreview(kind) {
  const host = $("kbAgentTemplatePreview");
  if (!host) return;
  agentDestroyCreateFace();
  host.hidden = kind === "blank";
  if (host.hidden) return;
  const raw = typeof BRIDGE.getKeyboardTemplate === "function" ? BRIDGE.getKeyboardTemplate(kind, token) : "";
  const data = agentParseJson(raw);
  const rows = data && data.layout && data.layout.rows;
  if (!Array.isArray(rows)) return;
  agentTemplateLayouts[kind] = rows;
  const item = AGENT_TEMPLATES.find((x) => x.kind === kind);
  const engine = item && item.mode !== "direct";
  if (engine) {
    agentCreateFace = agentMountEngineFace(host, data.layout, {
      inputMode: kind === "t9" ? "t9" : item.mode,
      onRecord: /* @__PURE__ */ __name(() => {
      }, "onRecord")
    });
    return;
  }
  if (!window.FeelimeDirectLayout) return;
  agentCreateFace = window.FeelimeDirectLayout.mount(host, rows, {
    holdMs: Number(lastState && lastState.holdMs) || 350,
    onRecord: /* @__PURE__ */ __name(() => {
    }, "onRecord")
  }, () => ({ status: "unbound" }));
}
__name(agentRenderTemplatePreview, "agentRenderTemplatePreview");
function agentDestroyCreateFace() {
  if (agentCreateFace) {
    agentCreateFace.destroy();
    agentCreateFace = null;
  }
  const host = $("kbAgentTemplatePreview");
  if (host) host.replaceChildren();
}
__name(agentDestroyCreateFace, "agentDestroyCreateFace");
function agentCreateDraft(payload, noteId) {
  if (typeof BRIDGE.createKeyboardDraft !== "function") return;
  if (agentPending) {
    if (noteId) setNote(noteId, t("input.agent.stopFirst"));
    return;
  }
  agentRememberInput();
  agentCancelRename();
  const raw = BRIDGE.createKeyboardDraft(JSON.stringify(payload), token);
  const data = agentParseJson(raw);
  if (!data || !data.draft) {
    if (noteId) setNote(noteId, t("input.agent.createFailed"));
    return;
  }
  agentDraft = data.draft;
  agentSession = data.session || { summary: "", messages: [], totals: {} };
  agentInstalled = data.installed || null;
  agentInteractions = [];
  agentSentInteractions = null;
  agentRenderInteractions();
  agentRestoreInput();
  agentCancelRename();
  const trial = $("kbAgentTrial");
  if (trial) trial.value = "";
  agentResetRevisions();
  agentShowChat();
  agentRenderHeader();
  agentRenderLog();
  agentRenderPreview();
  agentRenderModelSelect();
  setNote("kbAgentNote", t("input.agent.created", {
    name: agentLocalized(agentDraft.name) || t("input.agent.untitled")
  }));
  agentRefreshList();
}
__name(agentCreateDraft, "agentCreateDraft");
function agentCreateFromTemplate() {
  const name = $("kbAgentNewName") ? $("kbAgentNewName").value.trim() : "";
  const short = $("kbAgentNewShort") ? $("kbAgentNewShort").value.trim() : "";
  agentCreateDraft({
    kind: agentCreateKind,
    source: agentCreateKind,
    name,
    short
  }, "kbAgentCreateNote");
}
__name(agentCreateFromTemplate, "agentCreateFromTemplate");
function agentCopyCurrent() {
  if (!agentDraft) return;
  const name = (agentLocalized(agentDraft.name) || t("input.agent.untitled")) + " " + t("input.agent.copySuffix");
  agentCreateDraft({
    kind: "copy",
    source: "copy",
    parentId: agentDraft.draftId,
    name,
    short: agentLocalized(agentDraft.short) || ""
  }, "kbAgentCreateNote");
}
__name(agentCopyCurrent, "agentCopyCurrent");
function agentRenderHeader() {
  if (!agentDraft) return;
  if ($("kbAgentKbName")) {
    $("kbAgentKbName").textContent = agentLocalized(agentDraft.name) || t("input.agent.untitled");
  }
  const short = agentLocalized(agentDraft.short);
  if ($("kbAgentShortBadge")) {
    $("kbAgentShortBadge").textContent = short;
    $("kbAgentShortBadge").hidden = !short;
  }
  if ($("kbAgentRevBadge")) {
    $("kbAgentRevBadge").textContent = t("input.agent.rev", { rev: agentDraft.rev || 1 });
  }
  if ($("kbAgentInstallBadge")) {
    $("kbAgentInstallBadge").textContent = agentInstalled && agentInstalled.current ? t("input.agent.installedBadge") : t("input.agent.notInstalledBadge");
  }
}
__name(agentRenderHeader, "agentRenderHeader");
function agentMessageNode(message) {
  const row = document.createElement("div");
  row.className = "agent-msg-row agent-" + (message.role === "user" ? "user" : "assistant");
  const bubble = document.createElement("div");
  bubble.className = "agent-msg agent-" + (message.role === "user" ? "user" : "assistant");
  bubble.textContent = message.text || "";
  row.append(bubble);
  if (message.role === "user") {
    const at2 = agentFormatTime(message.at);
    if (at2) {
      const meta = document.createElement("div");
      meta.className = "agent-meta";
      meta.textContent = at2;
      row.append(meta);
    }
    return row;
  }
  const bits = [];
  const at = agentFormatTime(message.at);
  if (at) bits.push(at);
  const duration = agentFormatDuration(message.durationMs);
  if (duration) bits.push(duration);
  if (message.toolCount > 0) {
    bits.push(t("input.agent.toolCount", { count: message.toolCount }));
  }
  const usage = message.usage || {};
  if (usage.reportedCalls > 0) {
    bits.push(t("input.agent.usage", {
      input: agentFormatTokens(usage.input),
      output: agentFormatTokens(usage.output)
    }));
  }
  if (usage.missingCalls > 0) {
    bits.push(t("input.agent.usageMissing", { count: usage.missingCalls }));
  }
  if (bits.length) {
    const meta = document.createElement("div");
    meta.className = "agent-meta";
    meta.textContent = bits.join(" \xB7 ");
    row.append(meta);
  }
  return row;
}
__name(agentMessageNode, "agentMessageNode");
function agentFailureFooter(failure) {
  const foot = document.createElement("div");
  foot.className = "agent-fail";
  const text = document.createElement("span");
  text.className = "agent-fail-text";
  text.textContent = t("input.agent.failed", { reason: failure.reason || "" });
  const retry = document.createElement("button");
  retry.type = "button";
  retry.className = "agent-retry";
  retry.title = t("input.agent.retry");
  retry.setAttribute("aria-label", t("input.agent.retry"));
  retry.textContent = "\u21BB";
  retry.addEventListener("click", () => agentRetryFailed(failure.draftId));
  foot.append(text, retry);
  return foot;
}
__name(agentFailureFooter, "agentFailureFooter");
function agentFailureRow(failure) {
  const row = document.createElement("div");
  row.className = "agent-msg-row agent-user";
  const bubble = document.createElement("div");
  bubble.className = "agent-msg agent-user";
  bubble.textContent = failure.text || "";
  row.append(bubble);
  const at = agentFormatTime(failure.at);
  if (at) {
    const meta = document.createElement("div");
    meta.className = "agent-meta";
    meta.textContent = at;
    row.append(meta);
  }
  row.append(agentFailureFooter(failure));
  return row;
}
__name(agentFailureRow, "agentFailureRow");
function agentRenderLog() {
  const log = $("kbAgentLog");
  if (!log) return;
  log.replaceChildren();
  if (agentSession && agentSession.summary) {
    const details = document.createElement("details");
    details.className = "agent-summary";
    const summary = document.createElement("summary");
    summary.textContent = t("input.agent.summary", {
      count: Number(agentSession.compacted) || 0
    });
    const body = document.createElement("div");
    body.className = "agent-summary-body";
    body.textContent = agentSession.summary;
    details.append(summary, body);
    log.append(details);
  }
  const messages = agentSession && Array.isArray(agentSession.messages) ? agentSession.messages : [];
  let lastUserNode = null;
  messages.forEach((item) => {
    if (item && (item.role === "user" || item.role === "assistant") && item.text) {
      const node = agentMessageNode(item);
      if (item.role === "user") lastUserNode = node;
      log.append(node);
    }
  });
  const storedFailure = messages[messages.length - 1];
  if (agentDraft && !agentPending && storedFailure && storedFailure.role === "user" && storedFailure.requestId && storedFailure.failureCode && !agentFailures[agentDraft.draftId]) {
    agentFailures[agentDraft.draftId] = {
      draftId: agentDraft.draftId,
      requestId: storedFailure.requestId,
      text: storedFailure.text,
      reason: agentErrorText(storedFailure.failureCode),
      at: storedFailure.at
    };
  }
  const failure = agentDraft ? agentFailures[agentDraft.draftId] : null;
  if (failure) {
    const last = messages[messages.length - 1];
    const inSession = last && last.role === "user" && last.text === failure.text;
    if (inSession && lastUserNode) {
      lastUserNode.append(agentFailureFooter(failure));
    } else {
      log.append(agentFailureRow(failure));
    }
  }
  agentScrollToLatest(false);
}
__name(agentRenderLog, "agentRenderLog");
function agentAppendMessage(role, text, extra) {
  const log = $("kbAgentLog");
  if (!log) return;
  const message = Object.assign({
    role,
    text,
    at: Date.now(),
    durationMs: 0,
    toolCount: 0,
    usage: null
  }, extra || {});
  log.append(agentMessageNode(message));
  agentScrollToLatest(false);
}
__name(agentAppendMessage, "agentAppendMessage");
function agentPickerFill(buttonId, labelId, menuId, items, current, onPick) {
  const button = $(buttonId);
  const menu = $(menuId);
  const label = $(labelId);
  if (!button || !menu) return;
  const value = current || (items[0] ? items[0].value : "");
  const chosen = items.find((item) => item.value === value);
  if (label) label.textContent = chosen ? chosen.label : items[0] ? items[0].label : "";
  button.disabled = !items.length;
  menu.replaceChildren();
  items.forEach((item) => {
    const option = document.createElement("button");
    option.type = "button";
    option.className = "agent-menu-item" + (item.value === value ? " active" : "");
    option.setAttribute("role", "option");
    option.setAttribute("aria-selected", item.value === value ? "true" : "false");
    option.textContent = item.label;
    option.addEventListener("click", () => {
      menu.hidden = true;
      button.setAttribute("aria-expanded", "false");
      onPick(item.value);
    });
    menu.append(option);
  });
}
__name(agentPickerFill, "agentPickerFill");
function agentPickerToggle(buttonId, menuId) {
  const button = $(buttonId);
  const menu = $(menuId);
  if (!button || !menu || button.disabled) return;
  const open = menu.hidden;
  document.querySelectorAll(".agent-menu").forEach((node) => {
    node.hidden = true;
  });
  document.querySelectorAll(".agent-pick").forEach((node) => node.setAttribute("aria-expanded", "false"));
  menu.hidden = !open;
  button.setAttribute("aria-expanded", open ? "true" : "false");
}
__name(agentPickerToggle, "agentPickerToggle");
function agentRenderModelSelect() {
  const providers = agentProviders.length ? agentProviders : agentProvider ? [agentProvider] : [];
  const items = [];
  providers.forEach((provider) => {
    const models = Array.isArray(provider.models) ? provider.models.slice() : [];
    if (provider.model && !models.includes(provider.model)) models.unshift(provider.model);
    models.forEach((model) => {
      items.push({
        value: JSON.stringify({ providerId: provider.id, model }),
        label: "[" + (provider.name || provider.id) + "/" + model + "]"
      });
    });
  });
  const active = agentProvider || {};
  const currentValue = active.model ? JSON.stringify({ providerId: active.id || "", model: active.model }) : items[0] ? items[0].value : "";
  agentPickerFill(
    "kbAgentModelSelectButton",
    "",
    "kbAgentModelSelectMenu",
    items,
    currentValue,
    (value) => {
      if (!value || typeof BRIDGE.setAgentModel !== "function") return;
      const picked = agentParseJson(value);
      if (!picked || !picked.model) return;
      BRIDGE.setAgentModel(JSON.stringify({
        providerId: picked.providerId || "",
        model: picked.model
      }), token);
    }
  );
  const button = $("kbAgentModelSelectButton");
  if (button && active.model) {
    const label = "[" + (active.name || active.id || "") + "/" + active.model + "]";
    button.title = label;
    button.setAttribute("aria-label", label);
  }
}
__name(agentRenderModelSelect, "agentRenderModelSelect");
function agentErrorText(code) {
  const key = "input.agent.err." + code;
  const text = t(key);
  return text === key ? code : text;
}
__name(agentErrorText, "agentErrorText");
function agentShowAlert(text) {
  const box = $("kbAgentAlert");
  if (!box) return;
  box.textContent = text;
  box.hidden = false;
  if (box.scrollIntoView) box.scrollIntoView({ block: "nearest" });
}
__name(agentShowAlert, "agentShowAlert");
function agentHideAlert() {
  const box = $("kbAgentAlert");
  if (box) box.hidden = true;
}
__name(agentHideAlert, "agentHideAlert");
function agentSetBusy(busy) {
  if ($("kbAgentSend")) {
    $("kbAgentSend").disabled = busy;
    $("kbAgentSend").hidden = busy;
  }
  if ($("kbAgentCancel")) $("kbAgentCancel").hidden = !busy;
  if (busy) agentStartClock();
  else {
    agentStopClock();
    agentShowStatus("");
  }
}
__name(agentSetBusy, "agentSetBusy");
function agentStartClock() {
  agentStopClock();
  if (!agentPending) return;
  agentPending.startedAt = Date.now();
  const tick = /* @__PURE__ */ __name(() => {
    if (!agentPending) return;
    const seconds = ((Date.now() - agentPending.startedAt) / 1e3).toFixed(1);
    const label = agentPending.phaseText || t("input.agent.waiting");
    agentShowStatus(label + " \xB7 " + seconds + "s");
  }, "tick");
  tick();
  if (typeof setInterval === "function") agentClock = setInterval(tick, 500);
}
__name(agentStartClock, "agentStartClock");
function agentStopClock() {
  if (agentClock && typeof clearInterval === "function") clearInterval(agentClock);
  agentClock = null;
}
__name(agentStopClock, "agentStopClock");
function agentShowStatus(text) {
  const status = $("kbAgentToolStatus");
  if (!status) return;
  status.hidden = !text;
  status.textContent = text || "";
}
__name(agentShowStatus, "agentShowStatus");
function agentPhaseText(event) {
  const phase = event && event.phase;
  if (phase === "tool") {
    const name = event.name;
    const label = name === "get_layout" ? t("input.agent.toolRead") : name === "replace_layout" ? t("input.agent.toolReplace") : t("input.agent.toolApply");
    if (["get_layout", "list_skills", "read_skill", "get_template"].includes(event.name)) {
      return t("input.agent.phaseReading");
    }
    return t("input.agent.phaseTool", { tool: label });
  }
  if (phase === "repair") return t("input.agent.phaseRepair");
  return t("input.agent.phaseWaiting");
}
__name(agentPhaseText, "agentPhaseText");
function agentSend() {
  if (!agentDraft) {
    setNote("kbAgentNote", t("input.agent.noSelection"));
    agentShowAlert(t("input.agent.noSelection"));
    return;
  }
  if (agentPending) return;
  const input = $("kbAgentInput");
  const text = input ? input.value.trim() : "";
  if (!text) {
    setNote("kbAgentNote", t("input.agent.inputRequired"));
    agentShowAlert(t("input.agent.inputRequired"));
    return;
  }
  agentStartTurn(text, "");
}
__name(agentSend, "agentSend");
function agentStartTurn(text, retryOf) {
  var _a;
  if (!agentDraft || agentPending) return;
  if (!agentProvider || !agentProvider.endpoint || !agentProvider.model) {
    setNote("kbAgentNote", t("input.agent.noProvider"));
    agentShowAlert(t("input.agent.noProvider"));
    return;
  }
  if (!agentProvider.hasKey || agentProvider.credentialState === "missing" || agentProvider.credentialState === "rebindRequired") {
    const message = agentProvider.credentialState === "rebindRequired" ? t("input.agent.keyRebind") : t("input.agent.noKey");
    setNote("kbAgentNote", message);
    agentShowAlert(message);
    return;
  }
  const provider = agentProvider;
  const draft = agentDraft;
  const transferConfirmed = (agentApprovedTransfer == null ? void 0 : agentApprovedTransfer.id) === provider.id && (agentApprovedTransfer == null ? void 0 : agentApprovedTransfer.endpoint) === provider.endpoint;
  if (!provider.transferDisclosureAccepted && !transferConfirmed) {
    const message = t("input.agent.transferMessage", {
      provider: provider.name || provider.id,
      endpoint: provider.endpoint
    });
    const httpNotice = /^http:\/\//i.test(provider.endpoint) ? "\n" + t("input.agent.transferHttp") : "";
    (_a = document.activeElement) == null ? void 0 : _a.blur();
    showKbConfirm(message + httpNotice, () => {
      if (agentDraft !== draft || (agentProvider == null ? void 0 : agentProvider.id) !== provider.id || agentProvider.endpoint !== provider.endpoint) return;
      agentApprovedTransfer = provider;
      agentStartTurn(text, retryOf);
    }, t("input.agent.transferSend"), null, t("input.agent.transferTitle"));
    return;
  }
  const draftId = agentDraft.draftId;
  const requestId = "r" + Date.now() + "-" + Math.random().toString(36).slice(2, 8);
  agentSentInteractions = agentInteractions.slice();
  agentInteractions = [];
  agentRenderInteractions();
  agentPending = {
    requestId,
    draftId,
    baseRev: agentDraft.rev,
    phaseText: t("input.agent.phaseWaiting"),
    text
  };
  delete agentFailures[draftId];
  if (retryOf && agentSession && Array.isArray(agentSession.messages)) {
    const last = agentSession.messages[agentSession.messages.length - 1];
    if (last && last.role === "user" && last.requestId === retryOf) {
      agentSession.messages = agentSession.messages.slice(0, -1);
    }
  }
  const input = $("kbAgentInput");
  if (input && !retryOf) input.value = "";
  agentRenderLog();
  agentAppendMessage("user", text);
  agentSetBusy(true);
  agentShowStatus(t("input.agent.phaseWaiting"));
  if (typeof BRIDGE.sendKeyboardAgentTurn !== "function") return;
  const payload = {
    requestId,
    draftId,
    sessionId: agentSession ? agentSession.sessionId : "",
    baseRev: agentDraft.rev,
    model: provider.model,
    providerId: provider.id,
    endpoint: provider.endpoint,
    transferConfirmed,
    text,
    interactions: agentSentInteractions
  };
  if (retryOf) payload.retryOf = retryOf;
  BRIDGE.sendKeyboardAgentTurn(JSON.stringify(payload), token);
}
__name(agentStartTurn, "agentStartTurn");
function agentRetryFailed(draftId) {
  if (!agentDraft || agentDraft.draftId !== draftId || agentPending) return;
  const failure = agentFailures[draftId];
  if (!failure || !failure.text) return;
  agentStartTurn(failure.text, failure.requestId);
}
__name(agentRetryFailed, "agentRetryFailed");
function agentStop() {
  if (!agentPending) return;
  const requestId = agentPending.requestId;
  if (typeof BRIDGE.stopKeyboardAgentTurn === "function") {
    BRIDGE.stopKeyboardAgentTurn(requestId, token);
  }
  agentCancelledIds.add(requestId);
  agentPending = null;
  agentSetBusy(false);
}
__name(agentStop, "agentStop");
function agentRenderInteractions() {
  const box = $("kbAgentInteractions");
  if (!box) return;
  box.replaceChildren();
  if (!agentInteractions.length) {
    const empty = document.createElement("div");
    empty.className = "agent-interaction empty";
    empty.textContent = t("input.agent.interactionEmpty");
    box.append(empty);
  }
  const copy = $("kbAgentInteractionsCopy");
  const clear = $("kbAgentInteractionsClear");
  if (copy) copy.disabled = !agentInteractions.length;
  if (clear) clear.disabled = !agentInteractions.length;
  agentInteractions.slice(-6).forEach((item) => {
    const line = document.createElement("div");
    line.className = "agent-interaction";
    const effect = item.effect || {};
    const bits = [item.keyId + " \xB7 " + item.gesture];
    if (item.choiceId) bits.push(item.choiceId);
    bits.push(item.status || "");
    if (effect.inserted) bits.push("+" + effect.inserted);
    if (Number(effect.deletedCount) > 0) bits.push("-" + effect.deletedCount);
    line.textContent = bits.join(" ");
    box.append(line);
  });
}
__name(agentRenderInteractions, "agentRenderInteractions");
function agentRecord(item) {
  agentInteractions.push(item);
  if (agentInteractions.length > 32) agentInteractions = agentInteractions.slice(-32);
  agentRenderInteractions();
}
__name(agentRecord, "agentRecord");
let agentTrialClipboard = "";
let agentTrialHistory = [];
let agentTrialRedo = [];
let agentTrialDeletedPrefix = null;
function agentTrialFaceOptions(onRecord) {
  return {
    holdMs: Number(lastState && lastState.holdMs) || 350,
    scrubSpeed: Number(lastState && lastState.scrubSpeed) || 3,
    onRecord,
    imeSwitchLabels: /* @__PURE__ */ __name(() => {
      const current = agentDraft ? agentLocalized(agentDraft.short) : "En";
      const state = lastState && lastState.keyboards || {};
      let pair = [];
      try {
        pair = JSON.parse(state.quickPair || "[]");
      } catch (_) {
      }
      const target = pair.find((id) => id !== (agentDraft ? "addon:" + agentDraft.packageId : state.currentId)) || "direct";
      const item = (state.items || []).find((row) => row.id === target);
      return { main: current || "En", alt: item ? agentLocalized(item.short) : target === "direct" ? "En" : "\u62FC" };
    }, "imeSwitchLabels"),
    cursorGesture: /* @__PURE__ */ __name(() => ({ move: /* @__PURE__ */ __name((steps) => {
      const trial = $("kbAgentTrial");
      if (!trial) return;
      const points = Array.from(trial.value);
      const position = Array.from(trial.value.slice(0, trial.selectionStart)).length;
      const next = points.slice(0, Math.max(0, Math.min(points.length, position + steps))).join("").length;
      trial.setSelectionRange(next, next);
    }, "move") }), "cursorGesture"),
    deleteGesture: /* @__PURE__ */ __name(() => {
      const trial = $("kbAgentTrial");
      if (!trial) return null;
      const removed = [];
      let expected = trial.value;
      return {
        remove: /* @__PURE__ */ __name((count) => {
          for (let i = 0; i < count; i++) {
            const before = trial.value, start = trial.selectionStart, end = trial.selectionEnd;
            if (before !== expected) return;
            const from = start === end ? start - (Array.from(before.slice(0, start)).pop() || "").length : start;
            if (from === end) return;
            removed.push(before.slice(from, end));
            trial.setRangeText("", from, end, "end");
            expected = trial.value;
          }
        }, "remove"),
        restore: /* @__PURE__ */ __name(() => {
          if (!removed.length || trial.value !== expected) return false;
          trial.setRangeText(removed.pop(), trial.selectionStart, trial.selectionEnd, "end");
          expected = trial.value;
          return true;
        }, "restore")
      };
    }, "deleteGesture")
  };
}
__name(agentTrialFaceOptions, "agentTrialFaceOptions");
function agentTrialSink(action) {
  const trial = $("kbAgentTrial");
  if (!trial) return { status: "unbound" };
  const start = typeof trial.selectionStart === "number" ? trial.selectionStart : trial.value.length;
  const end = typeof trial.selectionEnd === "number" ? trial.selectionEnd : start;
  if (action.type === "sequence") {
    const mapped = [];
    for (const step of action.steps) {
      if (typeof step.text === "string") mapped.push({ type: "text", text: step.text });
      else if (step.edit) mapped.push({ type: "edit", name: step.edit });
      else if (step.combo && step.combo.length === 2 && step.combo[0] === "Ctrl" && { C: "copy", X: "cut", V: "paste", A: "selectAll", Z: "undo" }[step.combo[1]]) mapped.push({ type: "edit", name: { C: "copy", X: "cut", V: "paste", A: "selectAll", Z: "undo" }[step.combo[1]] });
      else return { status: "unbound" };
    }
    let result = { status: "applied" };
    mapped.forEach((item) => {
      result = agentTrialSink(item);
    });
    return result;
  }
  if (action.type === "edit" && ["undo", "redo"].includes(action.name)) {
    const from = action.name === "undo" ? agentTrialHistory : agentTrialRedo;
    const to = action.name === "undo" ? agentTrialRedo : agentTrialHistory;
    const state = from.pop();
    if (!state) return { status: "noChange" };
    to.push({ text: trial.value, start, end });
    trial.value = state.text;
    trial.setSelectionRange(state.start, state.end);
    return { status: "applied" };
  }
  if (action.type === "text" || action.type === "edit" && ["backspace", "enter", "cut", "paste", "clear", "deleteBeforeCursor"].includes(action.name)) {
    agentTrialHistory.push({ text: trial.value, start, end });
    if (agentTrialHistory.length > 40) agentTrialHistory.shift();
    agentTrialRedo = [];
  }
  if (action.type === "edit" && action.name === "deleteBeforeCursor") {
    agentTrialDeletedPrefix = { prefix: trial.value.slice(0, start), suffix: trial.value.slice(end), position: start };
    trial.setRangeText("", 0, end, "end");
    return { status: "applied" };
  }
  if (action.type === "edit" && action.name === "undoDeleteBeforeCursor") {
    const deleted = agentTrialDeletedPrefix;
    if (!deleted || trial.value !== deleted.suffix || start !== 0 || end !== 0) return { status: "noChange" };
    trial.value = deleted.prefix + deleted.suffix;
    trial.setSelectionRange(deleted.position, deleted.position);
    agentTrialDeletedPrefix = null;
    return { status: "applied" };
  }
  if (action.type === "edit" && ["copy", "cut", "paste", "selectAll", "clear", "cursorLeft", "cursorRight", "lineStart", "lineEnd"].includes(action.name)) {
    if (action.name === "copy" || action.name === "cut") agentTrialClipboard = trial.value.slice(start, end);
    if (action.name === "cut") trial.setRangeText("", start, end, "end");
    if (action.name === "paste") trial.setRangeText(agentTrialClipboard, start, end, "end");
    if (action.name === "selectAll") trial.setSelectionRange(0, trial.value.length);
    if (action.name === "clear") {
      trial.value = "";
      trial.setSelectionRange(0, 0);
    }
    if (action.name === "lineStart" || action.name === "lineEnd") {
      const next = action.name === "lineStart" ? start === 0 ? 0 : trial.value.lastIndexOf("\n", start - 1) + 1 : trial.value.indexOf("\n", end);
      trial.setSelectionRange(next < 0 ? trial.value.length : next, next < 0 ? trial.value.length : next);
    }
    if (action.name === "cursorLeft" || action.name === "cursorRight") {
      let next;
      if (action.name === "cursorLeft") {
        const prefix = trial.value.slice(0, start).replace(/\s+$/u, "");
        next = prefix.search(/[^\s]+$/u);
        if (next < 0) next = 0;
      } else {
        const rest = trial.value.slice(end), word = rest.match(/^\s*[^\s]+/u);
        next = end + (word ? word[0].length : rest.length);
      }
      trial.setSelectionRange(next, next);
    }
    return { status: "applied" };
  }
  if (action.type === "text") {
    const text = String(action.text || "");
    if (!text) return { status: "noChange" };
    trial.setRangeText(text, start, end, "end");
    return { status: "applied", effect: { inserted: text, deletedCount: 0 } };
  }
  if (action.type === "edit" && action.name === "backspace") {
    if (start === end && start > 0) {
      let from = start - 1;
      if (from > 0) {
        const prev = trial.value.charCodeAt(from);
        const before = trial.value.charCodeAt(from - 1);
        if (prev >= 56320 && prev <= 57343 && before >= 55296 && before <= 56319) from -= 1;
      }
      const pairText = trial.value.slice(from, start);
      trial.setRangeText("", from, start, "end");
      return {
        status: "applied",
        effect: { deletedCount: Array.from(pairText).length }
      };
    }
    const count = end - start;
    const removed = count > 0 ? trial.value.slice(start, end) : "";
    if (count > 0) trial.setRangeText("", start, end, "end");
    return {
      status: count > 0 ? "applied" : "noChange",
      effect: { deletedCount: Array.from(removed).length }
    };
  }
  if (action.type === "edit" && action.name === "enter") {
    trial.setRangeText("\n", start, end, "end");
    return { status: "applied" };
  }
  return { status: "unbound" };
}
__name(agentTrialSink, "agentTrialSink");
function agentDestroyPreview() {
  if (agentFace) {
    agentFace.destroy();
    agentFace = null;
  }
}
__name(agentDestroyPreview, "agentDestroyPreview");
const AGENT_T9_DIGITS = {
  abc: "2",
  def: "3",
  ghi: "4",
  jkl: "5",
  mno: "6",
  pqrs: "7",
  tuv: "8",
  wxyz: "9"
};
function agentMountT9Face(host, groups, opts) {
  host.replaceChildren();
  const face = document.createElement("div");
  face.className = "agent-t9-face";
  const trial = !!(opts && opts.trial);
  const renderer = window.FeelimeDirectLayout.mount(face, [], { ...trial ? agentTrialFaceOptions(opts.onRecord) : { onRecord: opts && opts.onRecord }, renderRows: false }, trial ? agentTrialSink : () => ({ status: "preview" }));
  face.style.display = "grid";
  face.style.gridTemplateColumns = "repeat(3,minmax(0,1fr))";
  const mk = /* @__PURE__ */ __name((digit, group, options) => {
    const key = renderer.createKey({ id: "t9_" + digit, label: group, altText: digit, tap: digit === "1" ? { type: "system", name: "symbols" } : { type: "text", text: digit }, ...options || {} });
    key.classList.add("agent-t9-key", "agent-engine-key");
    key.querySelector(".d2-label").classList.add("agent-engine-group");
    key.querySelector(".d2-alt").classList.add("agent-engine-alt");
    face.append(key);
  }, "mk");
  mk("1", "@#.");
  groups.slice(0, 8).forEach((group) => mk(AGENT_T9_DIGITS[group] || "", group.toUpperCase(), opts && opts.keyOptions && opts.keyOptions[group[0]]));
  host.append(face);
  return { destroy() {
    renderer.destroy();
    host.replaceChildren();
  } };
}
__name(agentMountT9Face, "agentMountT9Face");
function agentMountEngineFace(host, layout, opts) {
  host.replaceChildren();
  const face = document.createElement("div");
  face.className = "agent-engine-face";
  const alts = layout && layout.alts || {};
  const rows = Array.isArray(layout && layout.rows) ? layout.rows : [];
  const flat = rows.flatMap((row) => Array.isArray(row && row.keys) ? row.keys : []);
  if (opts && opts.inputMode === "t9") {
    return agentMountT9Face(host, flat.map(String), { ...opts, keyOptions: layout.keyOptions });
  }
  const trial = !!(opts && opts.trial);
  const actionFace = window.FeelimeDirectLayout ? window.FeelimeDirectLayout.mount(face, [], {
    ...trial ? agentTrialFaceOptions(opts && opts.onRecord) : { onRecord: opts && opts.onRecord },
    renderRows: false
  }, trial ? agentTrialSink : () => ({ status: "preview" })) : null;
  const send = /* @__PURE__ */ __name((group) => {
    const letter = group[0] || "";
    const record = {
      keyId: group,
      gesture: "tap",
      status: "applied",
      effect: { inserted: letter }
    };
    if (opts && typeof opts.onRecord === "function") opts.onRecord(record);
  }, "send");
  rows.forEach((row, rowIndex) => {
    const rowEl = document.createElement("div");
    rowEl.className = "agent-engine-row" + (row && row.indent ? " indent" : "") + (row && row.shift ? " shift" : "");
    const keys = Array.isArray(row && row.keys) ? row.keys : [];
    if (row && row.shift) {
      const ing = opts && opts.inputMode === "double-pinyin" && ["sogou", "ziguang"].includes(lastState && lastState.dpScheme);
      const key = actionFace.createKey({ id: "host_separator_" + rowIndex, label: ing ? "ing" : "\u5206\u8BCD", tap: { type: "text", text: ing ? ";" : "'" } });
      key.classList.add("agent-engine-key", "special");
      rowEl.append(key);
    }
    keys.forEach((entry) => {
      var _a, _b;
      if (entry && typeof entry === "object") {
        if (actionFace) {
          const key2 = actionFace.createKey(entry);
          key2.classList.add("agent-engine-key", "agent-engine-direct");
          rowEl.append(key2);
        }
        return;
      }
      const group = String(entry), options = layout && layout.keyOptions && layout.keyOptions[group[0]] || {};
      const altText = (_b = (_a = options.altText) != null ? _a : alts[group[0]]) != null ? _b : "";
      const upText = options.up ? options.up.type === "text" ? options.up.text : "" : altText;
      const alternatives = [upText, ...Array.from(group).flatMap((ch) => [ch.toUpperCase(), ch])].filter((v, i, all) => v && all.indexOf(v) === i);
      const key = actionFace.createKey({
        id: group[0],
        label: group.toUpperCase(),
        altText,
        tap: { type: "text", text: group[0] },
        ...options.inheritGestures !== false ? { hold: { type: "choices", items: alternatives.map((text, i) => ({ id: "choice_" + i, label: text, text })) } } : {},
        ...options
      });
      key.classList.add("agent-engine-key");
      key.querySelector(".d2-label").classList.add("agent-engine-group");
      key.querySelector(".d2-alt").classList.add("agent-engine-alt");
      rowEl.append(key);
    });
    if (row && row.backspace) {
      const key = actionFace.createKey({ id: "host_backspace_" + rowIndex, label: "\u9000\u683C", tap: { type: "edit", name: "backspace" } });
      key.classList.add("agent-engine-key", "special");
      rowEl.append(key);
    }
    face.append(rowEl);
  });
  host.append(face);
  return { destroy() {
    if (actionFace) actionFace.destroy();
    host.replaceChildren();
  } };
}
__name(agentMountEngineFace, "agentMountEngineFace");
function agentEngineSpecial(label) {
  const key = document.createElement("span");
  key.className = "agent-engine-key special";
  key.textContent = label;
  return key;
}
__name(agentEngineSpecial, "agentEngineSpecial");
function agentRenderPreview() {
  if (!agentDraft) return;
  if ($("kbAgentRev")) {
    $("kbAgentRev").textContent = t("input.agent.rev", { rev: agentDraft.rev || 1 });
  }
  agentDestroyPreview();
  const host = $("kbAgentPreview");
  if (!host) return;
  const layout = agentDraft.layout || {};
  const rows = layout.rows;
  if (!Array.isArray(rows)) return;
  if (agentDraft.inputMode === "pinyin" || agentDraft.inputMode === "double-pinyin" || layout.formatVersion === 1) {
    agentFace = agentMountEngineFace(host, layout, {
      inputMode: agentDraft.inputMode,
      trial: true,
      onRecord: agentRecord
    });
    setNote("kbAgentPreviewNote", t("input.agent.enginePreview"));
    return;
  }
  if (!window.FeelimeDirectLayout) return;
  agentFace = window.FeelimeDirectLayout.mount(
    host,
    rows,
    {
      ...agentTrialFaceOptions(agentRecord)
    },
    agentTrialSink
  );
  setNote("kbAgentPreviewNote", "");
}
__name(agentRenderPreview, "agentRenderPreview");
function agentBeginRename() {
  if (!agentDraft) return;
  const row = $("kbAgentRenameRow");
  const input = $("kbAgentNameInput");
  if (!row || !input) return;
  agentRenameTarget = { draftId: agentDraft.draftId, baseRev: agentDraft.rev };
  input.value = agentLocalized(agentDraft.name) || "";
  if ($("kbAgentShortInput")) {
    $("kbAgentShortInput").value = agentLocalized(agentDraft.short) || "";
  }
  row.hidden = false;
  input.focus();
}
__name(agentBeginRename, "agentBeginRename");
function agentCancelRename() {
  agentRenameTarget = null;
  const row = $("kbAgentRenameRow");
  if (row) row.hidden = true;
}
__name(agentCancelRename, "agentCancelRename");
function agentSaveRename() {
  if (!agentDraft) return;
  const target = agentRenameTarget || {
    draftId: agentDraft.draftId,
    baseRev: agentDraft.rev
  };
  const input = $("kbAgentNameInput");
  const name = input ? input.value.trim() : "";
  if (!name) return;
  if (typeof BRIDGE.renameKeyboardDraft !== "function") return;
  const raw = BRIDGE.renameKeyboardDraft(JSON.stringify({
    draftId: target.draftId,
    baseRev: target.baseRev,
    name,
    short: $("kbAgentShortInput") ? $("kbAgentShortInput").value.trim() : ""
  }), token);
  const draft = agentParseJson(raw);
  if (!draft) return;
  if (agentDraft && agentDraft.draftId === target.draftId) {
    agentDraft = draft;
    agentRenderHeader();
    agentRenderPreview();
  }
  agentCancelRename();
  setNote("kbAgentNote", t("input.agent.renamed", { name }));
  agentRefreshList();
}
__name(agentSaveRename, "agentSaveRename");
function agentRefreshProvider(force) {
  if (!token || typeof BRIDGE.getAgentProvider !== "function") return;
  if (!force && agentProviderDirty) return;
  const data = agentParseJson(BRIDGE.getAgentProvider(token));
  if (!data) return;
  if ((agentProvider == null ? void 0 : agentProvider.id) !== data.id || (agentProvider == null ? void 0 : agentProvider.endpoint) !== data.endpoint) agentApprovedTransfer = null;
  agentProvider = data;
  agentProviders = Array.isArray(data.providers) ? data.providers : [data];
  agentProviderDirty = false;
  const editing = agentEditingProviderId ? agentProviders.find((item) => item.id === agentEditingProviderId) : null;
  if (editing) {
    agentLoadProviderForm(editing);
  } else if (agentEditingProviderId) {
    agentEditingProviderId = data.id || "";
    agentLoadProviderForm(agentProviders.find((item) => item.id === data.id) || null);
  } else {
    agentEditingProviderId = data.id || "";
    agentLoadProviderForm(agentProviders.find((item) => item.id === data.id) || null);
  }
  agentRenderModelSelect();
}
__name(agentRefreshProvider, "agentRefreshProvider");
function agentLoadProviderForm(data) {
  if (!data) {
    agentNewProviderForm();
    return;
  }
  agentEditingProviderId = data.id || "";
  agentProviderPreset = null;
  agentProviderDirty = false;
  agentProviderProtocol = data.protocol === "anthropic" ? "anthropic" : "openai";
  agentProviderModels = Array.isArray(data.models) ? data.models.slice() : [];
  if (data.model && !agentProviderModels.includes(data.model)) {
    agentProviderModels.unshift(data.model);
  }
  agentKeyTypedOrigin = "";
  agentKeyPreview = data.keyPreview || "";
  if ($("agentProviderName")) $("agentProviderName").value = data.name || data.id || "";
  if ($("agentBaseUrl")) $("agentBaseUrl").value = data.baseUrl || "";
  if ($("agentModel")) $("agentModel").value = data.model || "";
  if ($("agentContext")) $("agentContext").value = Number(data.contextSize) || AGENT_DEFAULT_CONTEXT;
  if ($("agentMaxOutput")) $("agentMaxOutput").value = Number(data.maxOutput) || AGENT_DEFAULT_MAX_OUTPUT;
  if ($("agentApiKey")) $("agentApiKey").value = data.keyPreview || "";
  agentRenderKeyHint(data);
  agentRenderModelPick();
  agentRenderProviderPresets();
  agentRenderProtocolPicker();
  agentRenderProviderSelector();
  agentRenderProviderDelete(data);
  if ($("agentEndpoint")) {
    $("agentEndpoint").textContent = data.endpoint ? t("input.agent.endpoint", { url: data.endpoint }) : "";
  }
  agentRenderProviderStatus();
}
__name(agentLoadProviderForm, "agentLoadProviderForm");
function agentNewProviderForm() {
  agentProviderPreset = null;
  agentEditingProviderId = "";
  agentProviderProtocol = "openai";
  agentProviderModels = [""];
  agentKeyTypedOrigin = "";
  agentKeyPreview = "";
  agentProviderDirty = false;
  if ($("agentProviderName")) $("agentProviderName").value = "";
  if ($("agentBaseUrl")) $("agentBaseUrl").value = "";
  if ($("agentModel")) $("agentModel").value = "";
  if ($("agentContext")) $("agentContext").value = AGENT_DEFAULT_CONTEXT;
  if ($("agentMaxOutput")) $("agentMaxOutput").value = AGENT_DEFAULT_MAX_OUTPUT;
  if ($("agentApiKey")) $("agentApiKey").value = "";
  agentRenderKeyHint(null);
  agentRenderModelPick();
  agentRenderProviderPresets();
  agentRenderProtocolPicker();
  agentRenderProviderSelector();
  agentRenderProviderDelete(null);
  if ($("agentEndpoint")) $("agentEndpoint").textContent = "";
  agentRenderProviderStatus();
}
__name(agentNewProviderForm, "agentNewProviderForm");
function agentRenderProviderSelector() {
  const items = [{
    value: "",
    label: t("input.agent.newProvider")
  }].concat(agentProviders.map((item) => ({
    value: item.id,
    label: item.name || item.id
  })));
  const current = agentEditingProviderId || "";
  agentPickerFill(
    "agentProviderSelectButton",
    "agentProviderSelectLabel",
    "agentProviderSelectMenu",
    items,
    current,
    (value) => {
      if (!value) {
        agentNewProviderForm();
        return;
      }
      const found = agentProviders.find((item) => item.id === value);
      if (found) agentLoadProviderForm(found);
    }
  );
}
__name(agentRenderProviderSelector, "agentRenderProviderSelector");
function agentRenderProviderDelete(data) {
  if ($("agentProviderDelete")) $("agentProviderDelete").hidden = !(data && data.id);
}
__name(agentRenderProviderDelete, "agentRenderProviderDelete");
function agentRenderKeyHint(data) {
  if (!$("agentKeyHint")) return;
  const state = data && data.credentialState;
  const preview = data && data.keyPreview;
  $("agentKeyHint").textContent = state === "usable" ? preview ? t("input.agent.keySavedPreview", { preview }) : t("input.agent.keySaved") : state === "rebindRequired" ? t("input.agent.keyRebind") : t("input.agent.keyHint");
}
__name(agentRenderKeyHint, "agentRenderKeyHint");
function agentRenderModelPick() {
  const host = $("agentModelList");
  if (!host) return;
  host.replaceChildren();
  agentProviderModels.forEach((model, index) => {
    const row = document.createElement("div");
    row.className = "agent-model-item";
    const input = document.createElement("input");
    input.type = "text";
    input.autocomplete = "off";
    input.spellcheck = false;
    input.placeholder = "gpt-4o-mini";
    input.value = model;
    input.addEventListener("input", () => {
      agentProviderModels[index] = input.value;
      agentMarkDirty();
    });
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "btn small danger agent-model-remove";
    remove.textContent = "\xD7";
    remove.setAttribute("aria-label", t("input.agent.modelRemove"));
    remove.addEventListener("click", () => {
      const removed = agentProviderModels[index];
      agentProviderModels.splice(index, 1);
      if ($("agentModel") && $("agentModel").value.trim() === removed.trim()) {
        $("agentModel").value = agentProviderModels[0] || "";
      }
      agentRenderModelPick();
      agentMarkDirty();
    });
    row.append(input, remove);
    host.append(row);
  });
  if (!agentProviderModels.length) {
    const empty = document.createElement("p");
    empty.className = "hint";
    empty.textContent = t("input.agent.modelEmpty");
    host.append(empty);
  }
  if ($("agentModel")) {
    const values = agentProviderModels.map((item) => item.trim()).filter(Boolean);
    if (!values.includes($("agentModel").value.trim())) {
      $("agentModel").value = values[0] || "";
    }
  }
}
__name(agentRenderModelPick, "agentRenderModelPick");
function agentReadModelList() {
  const host = $("agentModelList");
  if (!host) return agentProviderModels.slice();
  return [...host.querySelectorAll("input")].map((input) => input.value.trim());
}
__name(agentReadModelList, "agentReadModelList");
function agentRenderProviderPresets() {
  const items = [{
    value: "",
    label: t("input.agent.presetCustom")
  }].concat(AGENT_PROVIDER_PRESETS.map((preset) => ({
    value: preset.id,
    label: preset.label
  })));
  const url = $("agentBaseUrl") ? $("agentBaseUrl").value.trim() : "";
  let matched = agentProviderPreset;
  if (matched === null) {
    matched = "";
    AGENT_PROVIDER_PRESETS.forEach((preset) => {
      if (url && preset.baseUrl === url) matched = preset.id;
    });
  }
  agentPickerFill(
    "agentPresetButton",
    "agentPresetLabel",
    "agentPresetMenu",
    items,
    matched,
    (value) => {
      agentProviderPreset = value;
      if (value) {
        agentApplyPreset(value);
      } else {
        if (!agentEditingProviderId && $("agentProviderName")) {
          $("agentProviderName").value = "";
        }
        agentRenderProviderPresets();
        agentMarkDirty();
      }
    }
  );
}
__name(agentRenderProviderPresets, "agentRenderProviderPresets");
function agentRenderProtocolPicker() {
  agentPickerFill(
    "agentProtocolButton",
    "agentProtocolLabel",
    "agentProtocolMenu",
    [
      { value: "openai", label: t("input.agent.protocolOpenai") },
      { value: "anthropic", label: t("input.agent.protocolAnthropic") }
    ],
    agentProviderProtocol,
    (value) => {
      agentProviderProtocol = value === "anthropic" ? "anthropic" : "openai";
      agentRenderProtocolPicker();
      agentMarkDirty();
    }
  );
}
__name(agentRenderProtocolPicker, "agentRenderProtocolPicker");
function agentApplyPreset(id) {
  const preset = AGENT_PROVIDER_PRESETS.find((item) => item.id === id);
  if (!preset) return;
  if ($("agentProviderName")) $("agentProviderName").value = preset.id;
  if ($("agentBaseUrl")) $("agentBaseUrl").value = preset.baseUrl;
  agentProviderProtocol = preset.protocol === "anthropic" ? "anthropic" : "openai";
  agentSyncKeyOrigin();
  agentProviderModels = preset.models.slice();
  if ($("agentContext")) $("agentContext").value = AGENT_DEFAULT_CONTEXT;
  if ($("agentMaxOutput")) $("agentMaxOutput").value = AGENT_DEFAULT_MAX_OUTPUT;
  if ($("agentModel") && !preset.models.includes($("agentModel").value)) {
    $("agentModel").value = preset.models[0] || "";
  }
  agentRenderModelPick();
  agentRenderProviderPresets();
  agentRenderProtocolPicker();
  agentMarkDirty();
}
__name(agentApplyPreset, "agentApplyPreset");
function agentSyncKeyOrigin() {
  const key = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
  if (!key) {
    agentKeyTypedOrigin = "";
    return;
  }
  const origin = agentOriginOf($("agentBaseUrl") ? $("agentBaseUrl").value : "");
  if (agentKeyTypedOrigin !== origin) {
    if ($("agentApiKey")) $("agentApiKey").value = "";
    agentKeyTypedOrigin = "";
    setNote("agentProviderNote", origin ? t("input.agent.keyRebind") : t("input.agent.keyNeedsUrl"));
  }
}
__name(agentSyncKeyOrigin, "agentSyncKeyOrigin");
function agentTypedKeyOriginOk() {
  const key = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
  if (!key || key === agentKeyPreview) return true;
  const origin = agentOriginOf($("agentBaseUrl") ? $("agentBaseUrl").value : "");
  return origin !== "" && agentKeyTypedOrigin !== "" && agentKeyTypedOrigin === origin;
}
__name(agentTypedKeyOriginOk, "agentTypedKeyOriginOk");
function agentMarkDirty() {
  agentProviderDirty = true;
  if (agentTestResult) {
    agentTestResult = "";
    agentRenderProviderStatus();
  }
}
__name(agentMarkDirty, "agentMarkDirty");
function agentProviderStatusText() {
  const current = agentProviders.find((item) => item.id === agentEditingProviderId) || agentProvider;
  if (!current || !current.baseUrl) return t("input.agent.statusUnconfigured");
  const state = current.credentialState;
  const host = agentHostOf(current.baseUrl);
  if (state === "usable") return t("input.agent.statusUsable", { host });
  if (state === "rebindRequired") return t("input.agent.statusRebind", { host });
  return t("input.agent.statusMissingKey", { host });
}
__name(agentProviderStatusText, "agentProviderStatusText");
function agentRenderProviderStatus() {
  const host = $("agentProviderStatus");
  if (!host) return;
  const bits = [agentProviderStatusText()];
  if (agentTestResult) bits.push(agentTestResult);
  host.textContent = bits.join(" ");
}
__name(agentRenderProviderStatus, "agentRenderProviderStatus");
function agentSaveProvider(keyMode, keyValue) {
  var _a;
  if (!token || typeof BRIDGE.saveAgentProvider !== "function") return;
  if (keyMode === "replace" && keyValue.includes("\u2022")) {
    setNote("agentProviderNote", t("input.agent.keyIncomplete"));
    agentShowAlert(t("input.agent.keyIncomplete"));
    return;
  }
  if (keyMode === "replace" && !agentTypedKeyOriginOk()) {
    setNote("agentProviderNote", t("input.agent.keyRebind"));
    agentShowAlert(t("input.agent.keyRebind"));
    return;
  }
  const name = $("agentProviderName") ? $("agentProviderName").value.trim() : "";
  if (!name) {
    setNote("agentProviderNote", t("input.agent.providerNameRequired"));
    agentShowAlert(t("input.agent.providerNameRequired"));
    return;
  }
  const models = agentReadModelList().filter(Boolean);
  const current = $("agentModel") ? $("agentModel").value.trim() : "";
  const model = models.includes(current) ? current : models[0] || "";
  if (!model) {
    setNote("agentProviderNote", t("input.agent.modelRequired"));
    agentShowAlert(t("input.agent.modelRequired"));
    return;
  }
  agentProviderModels = models.slice();
  if ($("agentModel")) $("agentModel").value = model;
  const fallback = agentProvider || {};
  const payload = {
    id: agentEditingProviderId || "",
    name,
    baseUrl: agentBaseUrlWithScheme((_a = $("agentBaseUrl")) == null ? void 0 : _a.value),
    model,
    models: models.slice(),
    contextSize: Number($("agentContext") ? $("agentContext").value : 0) || Number(fallback.contextSize) || AGENT_DEFAULT_CONTEXT,
    maxOutput: Number($("agentMaxOutput") ? $("agentMaxOutput").value : 0) || Number(fallback.maxOutput) || AGENT_DEFAULT_MAX_OUTPUT,
    keyMode,
    apiKey: keyValue || "",
    keyOrigin: keyMode === "replace" ? agentKeyTypedOrigin : "",
    protocol: agentProviderProtocol
  };
  BRIDGE.saveAgentProvider(JSON.stringify(payload), token);
}
__name(agentSaveProvider, "agentSaveProvider");
function agentTestProvider() {
  var _a;
  if (!token || typeof BRIDGE.testAgentProvider !== "function") return;
  const typedCheck = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
  if (typedCheck && typedCheck !== agentKeyPreview && typedCheck.includes("\u2022")) {
    setNote("agentProviderNote", t("input.agent.keyIncomplete"));
    agentShowAlert(t("input.agent.keyIncomplete"));
    return;
  }
  if (!agentTypedKeyOriginOk()) {
    setNote("agentProviderNote", t("input.agent.keyRebind"));
    agentShowAlert(t("input.agent.keyRebind"));
    return;
  }
  const requestId = "t" + Date.now() + "-" + Math.random().toString(36).slice(2, 8);
  agentProviderTest = requestId;
  agentTestResult = t("input.agent.testing");
  agentRenderProviderStatus();
  if ($("agentProviderTest")) $("agentProviderTest").disabled = true;
  const typed = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
  const models = agentReadModelList().filter(Boolean);
  const current = $("agentModel") ? $("agentModel").value.trim() : "";
  const model = models.includes(current) ? current : models[0] || "";
  if (!model) {
    agentTestResult = "";
    setNote("agentProviderNote", t("input.agent.modelRequired"));
    agentShowAlert(t("input.agent.modelRequired"));
    return;
  }
  agentProviderModels = models.slice();
  if ($("agentModel")) $("agentModel").value = model;
  const fallback = agentProvider || {};
  const keyChanged = typed !== "" && typed !== agentKeyPreview;
  BRIDGE.testAgentProvider(JSON.stringify({
    requestId,
    id: agentEditingProviderId || "",
    baseUrl: agentBaseUrlWithScheme((_a = $("agentBaseUrl")) == null ? void 0 : _a.value),
    model,
    contextSize: Number($("agentContext") ? $("agentContext").value : 0) || Number(fallback.contextSize) || AGENT_DEFAULT_CONTEXT,
    maxOutput: Number($("agentMaxOutput") ? $("agentMaxOutput").value : 0) || Number(fallback.maxOutput) || AGENT_DEFAULT_MAX_OUTPUT,
    keyMode: keyChanged ? "replace" : "keep",
    apiKey: keyChanged ? typed : "",
    keyOrigin: keyChanged ? agentKeyTypedOrigin : "",
    protocol: agentProviderProtocol
  }), token);
}
__name(agentTestProvider, "agentTestProvider");
function agentHandleReply(event) {
  const requestId = String(event.requestId || "");
  if (!agentDraft) {
    if (requestId) agentCancelledIds.delete(requestId);
    return;
  }
  const cancelled = requestId && agentCancelledIds.delete(requestId);
  if (event.draftId && event.draftId !== agentDraft.draftId) return;
  if (cancelled) {
    agentSentInteractions = null;
    const staleDraft = event.draft && Number(event.resultRev || 0) > 0 && Number(agentDraft.rev) > Number(event.resultRev);
    if (event.draft && !staleDraft) {
      agentDraft = event.draft;
      agentRenderHeader();
      agentRenderPreview();
    }
    if (event.session && Array.isArray(event.session.messages)) {
      agentSession = event.session;
      agentRenderLog();
    }
    return;
  }
  if (!agentPending || requestId !== agentPending.requestId) return;
  agentPending = null;
  agentSentInteractions = null;
  delete agentFailures[event.draftId || agentDraft.draftId];
  agentHideAlert();
  agentSetBusy(false);
  if (event.draft) {
    agentDraft = event.draft;
    agentRenderHeader();
    agentRenderPreview();
  }
  agentInstalled = event.installed || agentInstalled;
  if (event.sessionSaved === false) {
    if (event.session && Array.isArray(event.session.messages)) agentSession = event.session;
    if (event.reply) {
      agentAppendMessage("assistant", event.reply, {
        durationMs: Number(event.durationMs) || 0,
        usage: event.usage || null,
        toolCount: Array.isArray(event.tools) ? event.tools.length : 0
      });
    }
    setNote("kbAgentNote", t("input.agent.sessionUnsaved"));
  } else if (event.session && Array.isArray(event.session.messages)) {
    agentSession = event.session;
    agentRenderLog();
    setNote("kbAgentNote", t("input.agent.applied", {
      count: Number(event.applied) || 0
    }));
  } else if (event.reply) {
    agentAppendMessage("assistant", event.reply);
    setNote("kbAgentNote", t("input.agent.applied", {
      count: Number(event.applied) || 0
    }));
  }
  agentRenderHeader();
  agentRefreshList();
}
__name(agentHandleReply, "agentHandleReply");
function agentHandleError(event) {
  const requestId = String(event.requestId || "");
  const text = (event.code ? event.code + " " : "") + (event.message || "");
  if (!requestId) {
    if (!event.draftId || !agentDraft || event.draftId === agentDraft.draftId) {
      setNote("kbAgentPreviewNote", text);
      agentShowAlert(agentErrorText(event.code || "ERROR"));
    }
    return;
  }
  if (event.draftId && agentDraft && event.draftId !== agentDraft.draftId) return;
  if (agentCancelledIds.delete(requestId)) return;
  const friendly = agentErrorText(event.code || "ERROR");
  agentShowAlert(friendly);
  if (!agentPending || requestId !== agentPending.requestId) return;
  if (event.code === "PROVIDER_CHANGED" || event.code === "TRANSFER_NOT_CONFIRMED") {
    agentApprovedTransfer = null;
    agentRefreshProvider(true);
  }
  const failedDraftId = agentPending.draftId;
  const failedText = agentPending.text || "";
  agentPending = null;
  agentSetBusy(false);
  if (agentSentInteractions) {
    agentInteractions = agentSentInteractions.concat(agentInteractions).slice(-32);
    agentSentInteractions = null;
    agentRenderInteractions();
  }
  setNote("kbAgentNote", text);
  if (failedText) {
    const reason = friendly === (event.code || "ERROR") && event.message ? event.message : friendly;
    agentFailures[failedDraftId] = {
      draftId: failedDraftId,
      requestId,
      text: failedText,
      reason,
      at: Date.now()
    };
    agentRenderLog();
  }
}
__name(agentHandleError, "agentHandleError");
function agentHandleProgress(event) {
  const requestId = String(event.requestId || "");
  if (event.draftId && agentDraft && event.draftId !== agentDraft.draftId) return;
  if (!agentPending || requestId !== agentPending.requestId) return;
  const progress = event.event || {};
  const text = agentPhaseText(progress);
  agentPending.phaseText = text;
  agentShowStatus(text);
}
__name(agentHandleProgress, "agentHandleProgress");
function agentResetRevisions() {
  agentRevisions = [];
  const box = $("kbAgentRevisionList");
  if (box) {
    box.replaceChildren();
    box.hidden = true;
  }
}
__name(agentResetRevisions, "agentResetRevisions");
function agentRenderRevisions() {
  const box = $("kbAgentRevisionList");
  if (!box) return;
  box.replaceChildren();
  box.hidden = false;
  const hint = document.createElement("p");
  hint.className = "hint";
  hint.textContent = t("input.agent.historyHint");
  box.append(hint);
  if (!agentRevisions.length) {
    const empty = document.createElement("div");
    empty.className = "agent-meta";
    empty.textContent = t("input.agent.historyEmpty");
    box.append(empty);
    return;
  }
  agentRevisions.forEach((item) => {
    const row = document.createElement("div");
    row.className = "agent-revision" + (item.current ? " current" : "");
    const label = document.createElement("span");
    label.className = "agent-revision-label";
    const bits = [t("input.agent.rev", { rev: Number(item.rev) || 1 })];
    const at = agentFormatStamp(item.at);
    if (at) bits.push(at);
    const name = agentLocalized(item.name);
    if (name) bits.push(name);
    label.textContent = bits.join(" \xB7 ");
    row.append(label);
    if (item.current) {
      const badge = document.createElement("span");
      badge.className = "agent-meta";
      badge.textContent = t("input.agent.historyCurrent");
      row.append(badge);
    } else {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "btn small";
      button.textContent = t("input.agent.restore");
      button.addEventListener("click", () => agentConfirmRestore(item.rev));
      row.append(button);
    }
    box.append(row);
  });
}
__name(agentRenderRevisions, "agentRenderRevisions");
function agentToggleHistory() {
  const box = $("kbAgentRevisionList");
  if (!agentDraft || !box) return;
  if (!box.hidden) {
    box.hidden = true;
    return;
  }
  const raw = typeof BRIDGE.listKeyboardDraftRevisions === "function" ? BRIDGE.listKeyboardDraftRevisions(
    JSON.stringify({ draftId: agentDraft.draftId }),
    token
  ) : "";
  const parsed = agentParseJson(raw);
  agentRevisions = Array.isArray(parsed) ? parsed : [];
  agentRenderRevisions();
  agentScrollToLatest(false);
}
__name(agentToggleHistory, "agentToggleHistory");
function agentConfirmRestore(rev) {
  if (!agentDraft) return;
  showKbConfirm(t("input.agent.restoreConfirm", { rev }), () => {
    agentRestoreRevision(rev);
  });
}
__name(agentConfirmRestore, "agentConfirmRestore");
function agentRestoreRevision(targetRev) {
  if (!agentDraft || agentPending) return;
  const draftId = agentDraft.draftId;
  const raw = typeof BRIDGE.restoreKeyboardDraftRevision === "function" ? BRIDGE.restoreKeyboardDraftRevision(JSON.stringify({
    draftId,
    baseRev: agentDraft.rev,
    targetRev
  }), token) : "";
  const data = agentParseJson(raw);
  if (!data || !data.draft) {
    return;
  }
  agentDraft = data.draft;
  if (data.installed) agentInstalled = data.installed;
  if (data.session && Array.isArray(data.session.messages)) {
    agentSession = data.session;
  }
  delete agentFailures[draftId];
  const input = $("kbAgentInput");
  if (input) {
    input.value = data.removedUserText || "";
    agentInputByDraft[draftId] = input.value;
  }
  agentInteractions = [];
  agentSentInteractions = null;
  agentRenderInteractions();
  agentRenderHeader();
  agentRenderPreview();
  agentRenderLog();
  setNote("kbAgentNote", t("input.agent.restored", { rev: targetRev }));
  const reload = typeof BRIDGE.listKeyboardDraftRevisions === "function" ? BRIDGE.listKeyboardDraftRevisions(JSON.stringify({ draftId }), token) : "";
  const parsed = agentParseJson(reload);
  agentRevisions = Array.isArray(parsed) ? parsed : [];
  agentRenderRevisions();
  agentRefreshList();
}
__name(agentRestoreRevision, "agentRestoreRevision");
if ($("kbAgentAlert")) {
  $("kbAgentAlert").addEventListener("click", agentHideAlert);
}
if ($("kbAgentOpen")) {
  $("kbAgentOpen").addEventListener("click", agentOpenPage);
}
AGENT_TAB_IDS.forEach((id) => {
  const node = $(id);
  node == null ? void 0 : node.addEventListener("click", () => agentShowTab(node.dataset.agentTab));
});
if ($("kbAgentNew")) $("kbAgentNew").addEventListener("click", agentShowCreate);
if ($("kbAgentGuideSetup")) {
  $("kbAgentGuideSetup").addEventListener("submit", (event) => {
    event.preventDefault();
    if (!token || agentGuideTesting || typeof BRIDGE.quickSetupDeepSeek !== "function") return;
    const field = $("kbAgentGuideKey");
    const key = field.value.trim();
    if (!key || key.includes("\u2022")) {
      setNote("kbAgentGuideNote", t("input.agent.guideKeyRequired"));
      field.focus();
      return;
    }
    agentGuideTesting = true;
    field.blur();
    $("kbAgentGuideKey").disabled = true;
    $("kbAgentGuideConfirm").disabled = true;
    setNote("kbAgentGuideNote", t("input.agent.guideTesting"));
    call("quickSetupDeepSeek", key);
  });
  $("kbAgentGuideStart").addEventListener("click", () => agentShowTab("chat"));
  $("kbAgentGuideTemplate").addEventListener("click", () => {
    if (agentPending) {
      setNote("kbAgentGuideNote", t("input.agent.stopFirst"));
      return;
    }
    agentShowTab("chat");
    agentRememberInput();
    agentShowCreate();
    agentSelectCategory("double-pinyin");
    agentSelectTemplate("dp14");
    $("kbAgentNewName").value = t("input.agent.guideDraftName");
    $("kbAgentCreate").scrollIntoView({ block: "start" });
  });
  document.querySelectorAll("[data-guide-copy]").forEach((button) => {
    button.addEventListener("click", () => call("copyText", t(button.dataset.guideCopy)));
  });
}
function agentGuideSetupResult(event) {
  agentGuideTesting = false;
  $("kbAgentGuideKey").disabled = false;
  $("kbAgentGuideConfirm").disabled = false;
  if (event.ok) {
    $("kbAgentGuideKey").value = "";
    if (event.id) agentEditingProviderId = event.id;
    agentRefreshProvider(true);
    setNote("kbAgentGuideNote", t("input.agent.guideReady"));
    return;
  }
  const error = event.code === "AUTH" ? t("input.agent.guideAuth") : event.code === "HTTP_402" ? t("input.agent.guideBalance") : agentErrorText(event.code || "NETWORK");
  setNote("kbAgentGuideNote", t("input.agent.guideSetupFailed", { error }));
}
__name(agentGuideSetupResult, "agentGuideSetupResult");
if ($("kbAgentCreateClose")) $("kbAgentCreateClose").addEventListener("click", agentShowPicker);
if ($("kbAgentCreateGo")) $("kbAgentCreateGo").addEventListener("click", agentCreateFromTemplate);
if ($("kbAgentCopyCurrent")) $("kbAgentCopyCurrent").addEventListener("click", agentCopyCurrent);
if ($("kbAgentSwitch")) {
  $("kbAgentSwitch").addEventListener("click", () => {
    if (agentPending) {
      setNote("kbAgentNote", t("input.agent.stopFirst"));
      return;
    }
    agentShowPicker();
  });
}
if ($("kbAgentRename")) $("kbAgentRename").addEventListener("click", agentBeginRename);
if ($("kbAgentNameSave")) $("kbAgentNameSave").addEventListener("click", agentSaveRename);
if ($("kbAgentNameCancel")) $("kbAgentNameCancel").addEventListener("click", agentCancelRename);
if ($("kbAgentSend")) $("kbAgentSend").addEventListener("click", agentSend);
if ($("kbAgentCancel")) $("kbAgentCancel").addEventListener("click", agentStop);
if ($("kbAgentPreviewJump")) {
  $("kbAgentPreviewJump").addEventListener("click", agentJumpToPreview);
}
if ($("kbAgentInteractionsCopy")) {
  $("kbAgentInteractionsCopy").addEventListener("click", () => {
    if (!agentInteractions.length) return;
    call("copyText", JSON.stringify(agentInteractions, null, 2));
    setNote("kbAgentPreviewNote", t("input.agent.interactionCopied"));
  });
}
if ($("kbAgentInteractionsClear")) {
  $("kbAgentInteractionsClear").addEventListener("click", () => {
    agentInteractions = [];
    agentSentInteractions = null;
    agentRenderInteractions();
    setNote("kbAgentPreviewNote", t("input.agent.interactionCleared"));
  });
}
if ($("kbAgentCompact")) {
  $("kbAgentCompact").addEventListener("click", () => {
    if (!agentDraft || agentPending) return;
    setNote("kbAgentNote", t("input.agent.compacting"));
    call("compactKeyboardAgentSession", JSON.stringify({ draftId: agentDraft.draftId }));
  });
}
if ($("kbAgentUndo")) {
  $("kbAgentUndo").addEventListener("click", () => {
    if (!agentDraft) return;
    call("undoKeyboardDraftById", JSON.stringify({
      draftId: agentDraft.draftId,
      baseRev: agentDraft.rev
    }));
  });
}
if ($("kbAgentHistory")) {
  $("kbAgentHistory").addEventListener("click", agentToggleHistory);
}
if ($("kbAgentInstall")) {
  $("kbAgentInstall").addEventListener("click", () => {
    if (!agentDraft) return;
    setNote("kbAgentPreviewNote", t("input.agent.thinking"));
    call("installKeyboardDraftById", JSON.stringify({
      draftId: agentDraft.draftId,
      rev: agentDraft.rev
    }));
  });
}
if ($("kbAgentExport")) {
  $("kbAgentExport").addEventListener("click", () => {
    if (!agentDraft) return;
    setNote("kbAgentPreviewNote", t("input.agent.exporting"));
    call("exportKeyboardDraftById", JSON.stringify({
      draftId: agentDraft.draftId,
      rev: agentDraft.rev
    }));
  });
}
if ($("kbAgentInput")) {
  $("kbAgentInput").addEventListener("keydown", (event) => {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter" && !event.isComposing) {
      event.preventDefault();
      agentSend();
    }
  });
}
if ($("kbAgentJumpLatest")) {
  const jump = $("kbAgentJumpLatest").querySelector("button");
  if (jump) jump.addEventListener("click", () => {
    agentAutoScroll = true;
    agentScrollToLatest(true);
    $("kbAgentJumpLatest").hidden = true;
  });
}
function agentTrackScroll() {
  if (!$("kbAgentLog") || !agentDraft) return;
  const near = agentNearBottom();
  agentAutoScroll = near;
  if ($("kbAgentJumpLatest")) $("kbAgentJumpLatest").hidden = near;
}
__name(agentTrackScroll, "agentTrackScroll");
if ($("kbAgentLog")) $("kbAgentLog").addEventListener("scroll", agentTrackScroll, { passive: true });
if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
  window.addEventListener("scroll", agentTrackScroll, { passive: true });
}
if ($("agentProviderSave")) {
  $("agentProviderSave").addEventListener("click", () => {
    const typed = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
    const key = typed === agentKeyPreview ? "" : typed;
    agentSaveProvider(key ? "replace" : "keep", key);
  });
}
if ($("agentProviderSelectButton")) {
  $("agentProviderSelectButton").addEventListener("click", () => agentPickerToggle("agentProviderSelectButton", "agentProviderSelectMenu"));
}
if ($("agentProviderDelete")) {
  $("agentProviderDelete").addEventListener("click", () => {
    const id = agentEditingProviderId;
    if (!id) return;
    showKbConfirm(t("input.agent.deleteProviderConfirm"), () => {
      if (typeof BRIDGE.deleteAgentProvider === "function") {
        BRIDGE.deleteAgentProvider(id, token);
      }
    }, t("input.agent.deleteProvider"));
  });
}
if ($("agentKeyClear")) {
  $("agentKeyClear").addEventListener("click", () => {
    showKbConfirm(t("input.agent.clearKeyConfirm"), () => {
      agentSaveProvider("clear", "");
      if ($("agentApiKey")) $("agentApiKey").value = "";
    }, t("input.agent.clearKey"));
  });
}
if ($("agentProviderTest")) {
  $("agentProviderTest").addEventListener("click", agentTestProvider);
}
if ($("agentApiKey")) {
  $("agentApiKey").addEventListener("focus", () => {
    if ($("agentApiKey").value === agentKeyPreview) $("agentApiKey").select();
  });
}
if ($("agentPresetButton")) {
  $("agentPresetButton").addEventListener("click", () => agentPickerToggle("agentPresetButton", "agentPresetMenu"));
}
if ($("agentProtocolButton")) {
  $("agentProtocolButton").addEventListener("click", () => agentPickerToggle("agentProtocolButton", "agentProtocolMenu"));
}
if ($("agentModelPickButton")) {
  $("agentModelPickButton").addEventListener("click", () => agentPickerToggle("agentModelPickButton", "agentModelPickMenu"));
}
if ($("agentModelAdd")) {
  $("agentModelAdd").addEventListener("click", () => {
    agentProviderModels.push("");
    agentRenderModelPick();
    const inputs = document.querySelectorAll("#agentModelList input");
    const last = inputs[inputs.length - 1];
    if (last && last.focus) last.focus();
    agentMarkDirty();
  });
}
["agentBaseUrl", "agentContext", "agentMaxOutput", "agentApiKey", "agentProviderName"].forEach((id) => {
  const el = $(id);
  if (el) el.addEventListener("input", () => {
    agentMarkDirty();
    if (id === "agentBaseUrl") {
      agentProviderPreset = "";
      agentSyncKeyOrigin();
      agentRenderProviderPresets();
    }
    if (id === "agentApiKey") {
      const value = $("agentApiKey") ? $("agentApiKey").value.trim() : "";
      agentKeyTypedOrigin = value ? agentOriginOf($("agentBaseUrl") ? $("agentBaseUrl").value : "") : "";
    }
  });
});
if ($("kbAgentModelSelectButton")) {
  $("kbAgentModelSelectButton").addEventListener("click", () => agentPickerToggle("kbAgentModelSelectButton", "kbAgentModelSelectMenu"));
}
document.addEventListener("click", (event) => {
  const target = event.target;
  if (target && target.closest && target.closest(".agent-pick, .agent-menu")) return;
  document.querySelectorAll(".agent-menu").forEach((node) => {
    node.hidden = true;
  });
  document.querySelectorAll(".agent-pick").forEach((node) => node.setAttribute("aria-expanded", "false"));
});
let kbConfirmOkAction = null;
let kbConfirmCancelAction = null;
function showKbConfirm(message, onOk, okLabel, onCancel, title) {
  const modal = $("kbConfirmModal");
  if (!modal) return;
  $("kbConfirmTitle").textContent = title || t("input.keyboards.confirmTitle");
  modal.classList.toggle("transfer-confirm", !!title);
  $("kbConfirmOk").classList.toggle("danger", !title);
  $("kbConfirmOk").classList.toggle("primary", !!title);
  $("transferStatus").hidden = true;
  $("transferPause").hidden = true;
  $("transferSourceRow").hidden = true;
  $("transferProgress").hidden = true;
  $("kbConfirmOk").hidden = false;
  $("kbConfirmMessage").textContent = message;
  $("kbConfirmOk").textContent = okLabel || t("common.confirm");
  $("kbConfirmCancel").textContent = t("common.cancel");
  kbConfirmOkAction = onOk || null;
  kbConfirmCancelAction = onCancel || null;
  modal.hidden = false;
}
__name(showKbConfirm, "showKbConfirm");
function closeKbConfirm(runAction) {
  if (transferVisible() && runAction && $("transferSource").value === transfer.source) {
    openSettingsSelect($("transferSource"));
    return;
  }
  if ((settingsOverlay == null ? void 0 : settingsOverlay.select) === $("transferSource")) dismissSettingsOverlay(false);
  const action = runAction ? kbConfirmOkAction : kbConfirmCancelAction;
  kbConfirmOkAction = null;
  kbConfirmCancelAction = null;
  const modal = $("kbConfirmModal");
  if (modal) modal.hidden = true;
  if (action) action();
}
__name(closeKbConfirm, "closeKbConfirm");
$("kbConfirmOk").addEventListener("click", () => closeKbConfirm(true));
$("kbConfirmCancel").addEventListener("click", () => closeKbConfirm(false));
$("kbConfirmMask").addEventListener("click", () => closeKbConfirm(false));
const kbAddonRestoreBtn = $("kbAddonRestore");
if (kbAddonRestoreBtn) {
  kbAddonRestoreBtn.addEventListener("click", () => {
    setNote("kbAddonNote", t("input.keyboards.restoring"));
    call("restoreBundledKeyboards");
  });
}
function selectedMenuModes(state) {
  const raw = state.keyboards && state.keyboards.menuModes || "";
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length) return parsed.filter((x) => typeof x === "string");
  } catch (_) {
  }
  const base = DEFAULT_MENU_MODES.slice();
  keyboardCatalog(state).forEach((kb) => {
    if (kb.addon && !kb.unavailable && !base.includes(kb.id)) base.push(kb.id);
  });
  return base;
}
__name(selectedMenuModes, "selectedMenuModes");
function selectedQuickPair(state) {
  const raw = state.keyboards && state.keyboards.quickPair || "";
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length === 2) return parsed;
  } catch (_) {
  }
  return ["pinyin", "direct"];
}
__name(selectedQuickPair, "selectedQuickPair");
function keyboardCatalog(state) {
  const items = state && state.keyboards && Array.isArray(state.keyboards.items) ? state.keyboards.items.filter((k) => k && typeof k.id === "string") : [];
  if (items.length) return items;
  return KEYBOARD_MODES.map(([id, label]) => ({
    id,
    addon: false,
    mode: id,
    name: { zh: label, en: label },
    short: { zh: label, en: label },
    schemes: [],
    unavailable: ""
  }));
}
__name(keyboardCatalog, "keyboardCatalog");
function keyboardName(kb) {
  const name = kb.name || {};
  return (uiLocale === "en" ? name.en : name.zh) || kb.id;
}
__name(keyboardName, "keyboardName");
function keyboardDetail(kb) {
  if (!kb.addon) return "";
  const version = kb.versionName || (kb.versionCode ? "v" + kb.versionCode : "");
  const source = kb.source === "bundled" ? t("input.keyboards.sourceBundled") : t("input.keyboards.sourceExternal");
  const sig = kb.signature === "valid" ? t("input.keyboards.signed") : kb.signature === "invalid" ? t("input.keyboards.sigInvalid") : "";
  return [version, source, sig].filter(Boolean).join(" \xB7 ");
}
__name(keyboardDetail, "keyboardDetail");
function selectedModeOrder(state) {
  const raw = state.keyboards && state.keyboards.modeOrder || "";
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length) {
      const catalog = keyboardCatalog(state);
      const known = parsed.filter((id) => catalog.some((k) => k.id === id));
      catalog.forEach((k) => {
        if (!known.includes(k.id)) known.push(k.id);
      });
      return known;
    }
  } catch (_) {
  }
  return null;
}
__name(selectedModeOrder, "selectedModeOrder");
let kbRowDragActive = false;
let kbPendingState = null;
let transfer = null;
function transferVisible() {
  return !$("kbConfirmModal").hidden && !$("transferProgress").hidden;
}
__name(transferVisible, "transferVisible");
function endTransfer() {
  if (transferVisible()) closeKbConfirm(false);
  transfer = null;
}
__name(endTransfer, "endTransfer");
function sourcePicker(model, selected) {
  var _a;
  const picker = $("transferSource");
  picker.replaceChildren();
  const japanese = model.id === "mozc";
  const sources = ["auto", ...model.sources || []];
  if (japanese ? lastState.japaneseCustomAvailable : !model.id.startsWith("tinyasr-") && ((_a = lastState.modelDownloadSource) == null ? void 0 : _a.mode) === "custom") sources.push("custom");
  for (const key of sources) {
    const option = document.createElement("option");
    option.value = key;
    option.textContent = t("voice.downloadSource." + key);
    picker.append(option);
  }
  picker.value = sources.includes(selected) ? selected : "auto";
  $("transferSourceRow").hidden = false;
}
__name(sourcePicker, "sourcePicker");
function updateTransfer() {
  if (!transferVisible() || !transfer) return;
  const en = uiLocale === "en";
  const { progress, active } = transfer;
  const percent = Math.min(100, Math.max(0, Number(progress == null ? void 0 : progress.percent) || 0));
  $("transferProgressBar").style.width = percent + "%";
  $("kbConfirmMessage").textContent = percent === 100 ? en ? "Verifying\u2026" : "\u6B63\u5728\u6821\u9A8C\u2026" : (progress == null ? void 0 : progress.totalBytes) ? t("model.downloadingBytes", { percent, done: mb(progress.doneBytes), total: mb(progress.totalBytes) }) + (progress.member ? " \xB7 " + progress.member : "") : (en ? "Downloading\u2026 " : "\u4E0B\u8F7D\u4E2D ") + percent + "%";
  $("transferStatus").textContent = active === "auto" ? t("voice.downloadSource.probing") : active ? (en ? "Current source \xB7 " : "\u5F53\u524D\u6765\u6E90 \xB7 ") + t("voice.downloadSource." + active) : en ? "Connecting\u2026" : "\u6B63\u5728\u8FDE\u63A5\u2026";
}
__name(updateTransfer, "updateTransfer");
function showTransfer() {
  const en = uiLocale === "en";
  showKbConfirm("", () => {
    const source = $("transferSource").value;
    transfer.source = source;
    transfer.active = "";
    showTransfer();
    call("switchDownloadSource", transfer.id, source);
  }, en ? "Switch" : "\u66F4\u6362\u6E90", null, modelTitle(transfer.model));
  sourcePicker(transfer.model, transfer.source);
  $("transferProgress").hidden = false;
  $("transferStatus").hidden = false;
  $("transferPause").hidden = false;
  $("transferPause").textContent = en ? "Pause" : "\u6682\u505C";
  $("kbConfirmCancel").textContent = en ? "Background" : "\u540E\u53F0\u4E0B\u8F7D";
  updateTransfer();
}
__name(showTransfer, "showTransfer");
$("transferSource").addEventListener("change", () => {
  if (!transferVisible()) return;
  const en = uiLocale === "en";
  $("kbConfirmOk").textContent = $("transferSource").value === transfer.source ? en ? "Switch" : "\u66F4\u6362\u6E90" : en ? "Confirm" : "\u786E\u8BA4\u5207\u6362";
});
$("transferPause").addEventListener("click", () => {
  closeKbConfirm(false);
  call("cancelModelDownload");
});
function japaneseModel() {
  return {
    id: "mozc",
    title: uiLocale === "en" ? "Japanese dictionary" : "\u65E5\u8BED\u8BCD\u5E93",
    downloadBytes: 18 * 1024 * 1024,
    sources: lastState.japaneseSources || ["modelscope", "gitee", "github", "ghproxy"]
  };
}
__name(japaneseModel, "japaneseModel");
function showDownload(model, error, saved) {
  var _a, _b;
  if (transfer) {
    if (!pendingModelConsent) showTransfer();
    else $("modelConsent").scrollIntoView({ block: "center" });
    return;
  }
  const en = uiLocale === "en";
  const japanese = model.id === "mozc";
  saved = saved || model.partialBytes;
  const label = saved ? en ? "Resume" : "\u7EE7\u7EED\u4E0B\u8F7D" : error ? en ? "Retry" : "\u91CD\u8BD5" : t("model.download");
  const size = mb(model.downloadBytes || model.sizeBytes);
  const info = saved ? (en ? "Saved " : "\u5DF2\u4FDD\u7559 ") + mb(saved) + " / " + size : size;
  showKbConfirm(
    [error, info, japanese && (en ? "Mobile data charges may apply." : "\u4F7F\u7528\u79FB\u52A8\u7F51\u7EDC\u53EF\u80FD\u4EA7\u751F\u6D41\u91CF\u8D39\u7528\u3002")].filter(Boolean).join("\n"),
    () => {
      const source = $("transferSource").value;
      transfer = { model, id: model.id, source };
      showTransfer();
      if (japanese) call("downloadJapanese", source);
      else call("downloadModel", model.id, source);
    },
    label,
    null,
    modelTitle(model)
  );
  sourcePicker(model, japanese ? "auto" : model.id.startsWith("tinyasr-") ? (_a = lastState.asr) == null ? void 0 : _a.tinySource : (_b = lastState.modelDownloadSource) == null ? void 0 : _b.mode);
}
__name(showDownload, "showDownload");
let japanesePoll;
function renderKeyboards(state) {
  clearTimeout(japanesePoll);
  if ((transfer == null ? void 0 : transfer.id) === "mozc" && state.japaneseDictionary === "ready") endTransfer();
  if (kbRowDragActive) {
    kbPendingState = state;
    return;
  }
  const host = $("kbModeList");
  if (!host) return;
  const catalog = keyboardCatalog(state);
  const selected = selectedMenuModes(state);
  const currentId = state.keyboards && state.keyboards.currentId || "";
  host.textContent = "";
  const ordered = selectedModeOrder(state) || catalog.map((k) => k.id);
  ordered.forEach((id) => {
    const kb = catalog.find((k) => k.id === id);
    if (!kb) return;
    const row = document.createElement("div");
    row.className = "row switch-row keyboard-choice-row";
    const btns = document.createElement("span");
    btns.className = "kb-order-btns";
    const drag = document.createElement("button");
    drag.type = "button";
    drag.className = "btn small kb-drag";
    drag.innerHTML = '<svg viewBox="0 0 24 24" width="20" height="20" fill="currentColor" aria-hidden="true"><circle cx="9" cy="6" r="1.5"/><circle cx="15" cy="6" r="1.5"/><circle cx="9" cy="12" r="1.5"/><circle cx="15" cy="12" r="1.5"/><circle cx="9" cy="18" r="1.5"/><circle cx="15" cy="18" r="1.5"/></svg>';
    drag.setAttribute("aria-label", t("input.keyboards.drag"));
    drag.addEventListener("pointerdown", (e) => beginKbRowDrag(e, row, drag));
    btns.append(drag);
    const lab = document.createElement("label");
    lab.className = "kb-order-label";
    lab.htmlFor = "kbMode_" + id;
    const text = document.createElement("span");
    text.className = "row-label";
    const main = document.createElement("span");
    main.textContent = keyboardName(kb);
    text.append(main);
    const detail = keyboardDetail(kb);
    if (detail) {
      const small = document.createElement("small");
      small.textContent = detail;
      text.append(small);
    }
    if (kb.unavailable) {
      const small = document.createElement("small");
      small.className = "warn";
      small.textContent = t("input.keyboards.unavailable." + kb.unavailable) || t("input.keyboards.unavailable.default");
      text.append(small);
    }
    row.append(btns);
    let remove = null;
    if (kb.addon) {
      remove = document.createElement("button");
      remove.type = "button";
      remove.className = "btn small danger";
      remove.textContent = t("input.keyboards.remove");
      remove.addEventListener("click", () => {
        showKbConfirm(
          t("input.keyboards.removeConfirm", { name: keyboardName(kb) }),
          () => {
            call("deleteKeyboardAddon", kb.id.substring(kb.id.indexOf(":") + 1));
            setNote("keyboardsNote", t("input.keyboards.removed"));
          },
          t("input.keyboards.remove")
        );
      });
    }
    const box = document.createElement("input");
    box.type = "checkbox";
    box.id = "kbMode_" + id;
    box.className = "toggle";
    box.dataset.kbMode = id;
    box.checked = selected.includes(id) || id === currentId;
    box.disabled = id === currentId;
    box.addEventListener("change", () => saveKeyboardSelectionFromUi());
    const avatar = document.createElement("span");
    avatar.className = "keyboard-avatar";
    avatar.setAttribute("aria-hidden", "true");
    const short = kb.short || {};
    avatar.textContent = { direct: "En", pinyin: "\u62FC", "double-pinyin": "\u53CC", t9: "\u4E5D", stroke: "\u7B14", flypy: "\u5F62", handwriting: "\u624B", french: "Fr", russian: "\u0420\u0443", japanese: "\u3042" }[id] || kb.addon && (short[uiLocale === "en" ? "en" : "zh"] || short.zh || short.en) || Array.from(keyboardName(kb))[0] || "";
    const units = Array.from(avatar.textContent).reduce((width, char) => width + (/^[\x20-\x7e]$/.test(char) ? 0.9 : 1.15), 0);
    if (units > 2) avatar.style.fontSize = Math.min(14, 29 / units) + "px";
    lab.append(avatar, text);
    if (remove) lab.append(remove);
    lab.append(box);
    row.classList.toggle("enabled", box.checked);
    box.addEventListener("change", () => row.classList.toggle("enabled", box.checked));
    row.append(lab);
    const status = state.japaneseDictionary;
    if (id === "japanese" && status && status !== "ready") {
      const en = uiLocale === "en";
      const loading = status.startsWith("loading");
      box.disabled = true;
      box.hidden = true;
      const button = document.createElement("button");
      button.className = "btn small";
      button.disabled = false;
      button.textContent = loading ? status.slice(7) + "%" : status === "error" ? en ? "Retry" : "\u91CD\u8BD5" : en ? "Download" : "\u4E0B\u8F7D";
      const hint = document.createElement("small");
      hint.textContent = status === "error" ? en ? "Download failed. Check network and storage." : "\u4E0B\u8F7D\u5931\u8D25\uFF0C\u8BF7\u68C0\u67E5\u7F51\u7EDC\u548C\u5B58\u50A8\u7A7A\u95F4" : en ? "Japanese dictionary \xB7 18 MiB" : "\u65E5\u8BED\u8BCD\u5E93 \xB7 18 MiB";
      text.append(hint);
      if (!loading && state.japanesePartialBytes > 0) {
        button.textContent = en ? "Resume" : "\u7EE7\u7EED\u4E0B\u8F7D";
        hint.textContent = (en ? "Saved " : "\u5DF2\u4FDD\u7559 ") + mb(state.japanesePartialBytes);
      }
      button.addEventListener("click", () => {
        if (loading && (transfer == null ? void 0 : transfer.id) === "mozc") showTransfer();
        else showDownload(japaneseModel(), status === "error" && !state.japanesePartialBytes ? hint.textContent : "", state.japanesePartialBytes);
      });
      row.append(button);
      if (loading) {
        const poll = /* @__PURE__ */ __name(() => {
          const next = call("japaneseStatus");
          if (!next) return;
          if (!next.startsWith("loading")) {
            lastState.japaneseDictionary = next;
            renderKeyboards(lastState);
            return;
          }
          button.textContent = next.slice(7) + "%";
          japanesePoll = setTimeout(poll, 500);
        }, "poll");
        japanesePoll = setTimeout(poll, 500);
      }
    }
    host.append(row);
  });
  if ($("keyboardEnabledCount")) $("keyboardEnabledCount").textContent = String(selected.length);
  renderQuickPairSelects(state);
}
__name(renderKeyboards, "renderKeyboards");
function beginKbRowDrag(e, row, handle) {
  if (e.button !== 0 && e.pointerType === "mouse") return;
  e.preventDefault();
  const host = row.parentElement;
  if (!host) return;
  const pid = e.pointerId;
  kbRowDragActive = true;
  let startY = e.clientY;
  let moved = false;
  try {
    host.setPointerCapture(pid);
  } catch (_) {
  }
  const move = /* @__PURE__ */ __name((ev) => {
    if (ev.pointerId !== pid) return;
    if (!moved && Math.abs(ev.clientY - startY) < 6) return;
    moved = true;
    row.classList.add("dragging");
    const siblings = [...host.children].filter((r) => r !== row);
    let anchor = null;
    for (const sib of siblings) {
      const rc = sib.getBoundingClientRect();
      if (ev.clientY < rc.top + rc.height / 2) {
        anchor = sib;
        break;
      }
    }
    const inPlace = anchor ? row.nextSibling === anchor : host.lastElementChild === row;
    if (!inPlace) host.insertBefore(row, anchor);
  }, "move");
  const finish = /* @__PURE__ */ __name((ev) => {
    if (ev.pointerId !== pid && ev.type !== "lostpointercapture") return;
    try {
      host.releasePointerCapture(pid);
    } catch (_) {
    }
    host.removeEventListener("pointermove", move);
    host.removeEventListener("pointerup", finish);
    host.removeEventListener("pointercancel", finish);
    host.removeEventListener("lostpointercapture", finish);
    row.classList.remove("dragging");
    kbRowDragActive = false;
    const pending = kbPendingState;
    kbPendingState = null;
    if (moved) saveKeyboardSelectionFromUi();
    else if (pending) renderKeyboards(pending);
  }, "finish");
  host.addEventListener("pointermove", move);
  host.addEventListener("pointerup", finish);
  host.addEventListener("pointercancel", finish);
  host.addEventListener("lostpointercapture", finish);
}
__name(beginKbRowDrag, "beginKbRowDrag");
function renderQuickPairSelects(state) {
  const catalog = keyboardCatalog(state);
  const selected = selectedMenuModes(state);
  const pair = selectedQuickPair(state);
  const enabled = catalog.filter((k) => selected.includes(k.id));
  [$("quickPairA"), $("quickPairB")].forEach((sel, slot) => {
    if (!sel) return;
    sel.textContent = "";
    enabled.forEach((kb) => {
      const option = document.createElement("option");
      option.value = kb.id;
      option.textContent = keyboardName(kb);
      sel.append(option);
    });
    if (!enabled.some((kb) => kb.id === pair[slot])) {
      sel.value = enabled[0] ? enabled[0].id : "";
    } else {
      sel.value = pair[slot];
    }
    if (sel.dataset.bound !== "1") {
      sel.dataset.bound = "1";
      sel.addEventListener("change", () => saveKeyboardSelectionFromUi());
    }
  });
}
__name(renderQuickPairSelects, "renderQuickPairSelects");
function saveKeyboardSelectionFromUi() {
  const boxes = [...document.querySelectorAll("#kbModeList input[data-kb-mode]")];
  const order = boxes.map((box) => box.dataset.kbMode);
  const modes = boxes.filter((box) => box.checked).map((box) => box.dataset.kbMode);
  if (!modes.length) {
    setNote("keyboardsNote", t("input.keyboards.minimum"));
    renderKeyboards(lastState || {});
    return;
  }
  const pair = [$("quickPairA").value || modes[0], $("quickPairB").value || modes[0]].filter((id) => modes.includes(id));
  while (pair.length < 2) pair.push(modes.find((m) => !pair.includes(m)) || modes[0]);
  if ($("keyboardEnabledCount")) $("keyboardEnabledCount").textContent = String(modes.length);
  call("saveKeyboardSelection", JSON.stringify(modes), JSON.stringify(pair.slice(0, 2)), JSON.stringify(order));
  setNote("keyboardsNote", t("input.keyboards.saved"));
}
__name(saveKeyboardSelectionFromUi, "saveKeyboardSelectionFromUi");
function renderCustomPhrases(state) {
  const phrases = state.customPhrases;
  if (phrases) {
    const ranks = phrases.symbolRanks && typeof phrases.symbolRanks === "object" ? phrases.symbolRanks : {};
    phraseItems = (phrases.items || []).map((item) => ({
      text: String(item.text || ""),
      code: String(item.code || ""),
      rank: Number(ranks[item.text] || 0) || 0
    }));
    if (document.activeElement !== $("phrasesOn")) $("phrasesOn").checked = !!phrases.enabled;
    const freqSort = $("symbolFreqSort");
    if (freqSort && document.activeElement !== freqSort) {
      freqSort.checked = phrases.symbolFreqSort === true;
    }
    if (document.activeElement !== $("englishWordsOn")) $("englishWordsOn").checked = phrases.englishEnabled !== false;
    const posSel = $("englishPos");
    if (posSel) {
      const pos = [-1, 1, 3, 5].includes(Number(state.englishPos)) ? Number(state.englishPos) : -1;
      if (document.activeElement !== posSel) posSel.value = String(pos);
      if (!posSel.dataset.bound) {
        posSel.dataset.bound = "1";
        posSel.addEventListener("change", () => {
          const v = Number(posSel.value);
          if ([-1, 1, 3, 5].includes(v)) call("setEnglishPos", v);
        });
      }
    }
    renderPhraseList();
    const imported = phrases.importedCount || 0;
    const note = $("dictImportNote");
    if (note) {
      if (imported === 0 || !note.textContent) {
        note.textContent = imported ? t("input.phrases.importedCount", [imported]) : "";
      }
    }
    const clear = $("btnClearImportedDict");
    if (clear) clear.hidden = imported === 0;
    if (clearDictArmed) disarmClearDict();
  }
}
__name(renderCustomPhrases, "renderCustomPhrases");
function phraseStateReady() {
  if (phraseItems !== null) return true;
  setNote("phrasesNote", t("phrases.err.notReady"));
  return false;
}
__name(phraseStateReady, "phraseStateReady");
function renderPhraseList() {
  const list = $("phraseList");
  list.textContent = "";
  phraseItems.forEach((item, index) => {
    const row = document.createElement("li");
    row.className = "phrase-row";
    const label = document.createElement("button");
    label.type = "button";
    label.className = "phrase-edit";
    const text = document.createElement("span");
    text.className = "phrase-text";
    text.textContent = item.text;
    const code = document.createElement("code");
    code.textContent = item.code;
    label.append(text, code);
    if (item.rank >= 1 && item.rank <= 9) {
      const rank = document.createElement("code");
      rank.className = "phrase-rank";
      rank.textContent = "\uFF08\u5019\u9009#" + item.rank + "\uFF09";
      rank.setAttribute("aria-label", t("phrases.rank.aria", [item.rank]));
      label.append(rank);
    }
    label.addEventListener("click", () => startPhraseEdit(index));
    const del = document.createElement("button");
    del.type = "button";
    del.className = "phrase-del";
    del.textContent = "\u2715";
    del.setAttribute("aria-label", t("phrases.note.deleted"));
    del.addEventListener("click", () => {
      if (!phraseStateReady()) return;
      phraseItems.splice(index, 1);
      if (phraseEditing === index) resetPhraseForm();
      if (phraseEditing > index) phraseEditing -= 1;
      savePhrases();
      setNote("phrasesNote", t("phrases.note.deleted"));
    });
    row.append(label, del);
    list.append(row);
  });
  $("phraseEmpty").hidden = phraseItems.length > 0;
}
__name(renderPhraseList, "renderPhraseList");
function startPhraseEdit(index) {
  clearImeGestureSnapshots();
  phraseEditing = index;
  $("phraseText").value = phraseItems[index].text;
  $("phraseCode").value = phraseItems[index].code;
  $("phraseRank").value = phraseItems[index].rank >= 1 ? phraseItems[index].rank : "";
  $("btnSavePhrase").textContent = t("phrases.form.save");
  $("btnCancelPhraseEdit").hidden = false;
}
__name(startPhraseEdit, "startPhraseEdit");
function resetPhraseForm() {
  clearImeGestureSnapshots();
  phraseEditing = -1;
  $("phraseText").value = "";
  $("phraseCode").value = "";
  $("phraseRank").value = "";
  $("btnSavePhrase").textContent = t("phrases.form.add");
  $("btnCancelPhraseEdit").hidden = true;
}
__name(resetPhraseForm, "resetPhraseForm");
function savePhrases() {
  const payload = phraseItems.map((item) => ({
    text: item.text,
    code: item.code,
    rank: item.rank >= 1 && item.rank <= 9 ? item.rank : 0
  }));
  call("saveCustomPhrases", JSON.stringify(payload), phraseState().enabled);
}
__name(savePhrases, "savePhrases");
$("phrasesOn").addEventListener("change", (event) => {
  if (!phraseStateReady()) return;
  call(
    "saveCustomPhrases",
    JSON.stringify(phraseItems.map((item) => ({
      text: item.text,
      code: item.code,
      rank: item.rank >= 1 && item.rank <= 9 ? item.rank : 0
    }))),
    event.target.checked
  );
  setNote("phrasesNote", t("phrases.note.saved"));
});
$("symbolFreqSort").addEventListener("change", (event) => {
  call("setSymbolFreqSort", event.target.checked);
});
$("englishWordsOn").addEventListener("change", (event) => {
  call("setEnglishWords", event.target.checked);
});
$("btnManagePhrases").addEventListener("click", () => showPage("phrases"));
$("btnOpenLicenses").addEventListener("click", () => showPage("licenses"));
$("btnImportDict").addEventListener("click", () => call("openDictDocument"));
$("btnBaseDictPick").addEventListener("click", () => call("openBaseDictDocument"));
function dictCompileTargetName(id) {
  if (!id) return "";
  if (id === "luna_pinyin") return t("dict.base.part.main");
  if (id === "luna_pinyin_t9") return t("dict.base.part.t9");
  if (id === "flypy") return t("dict.base.part.flypy");
  if (id.includes("double_pinyin")) return t("dict.base.part.dp");
  if (id.startsWith("luna_pinyin_fuzzy")) return t("dict.base.part.fuzzy");
  return id;
}
__name(dictCompileTargetName, "dictCompileTargetName");
function dictEtaText(elapsedMs, percent, done) {
  if (!percent || percent >= 95 || !done) return "";
  const elapsed = elapsedMs || 0;
  if (percent < 8 || elapsed < 3e3) return "";
  const etaSec = Math.round(elapsed / percent * (100 - percent) / 1e3);
  if (etaSec < 5) return "";
  return etaSec >= 90 ? t("dict.base.etaMin", [Math.max(1, Math.round(etaSec / 60))]) : t("dict.base.etaSec", [etaSec]);
}
__name(dictEtaText, "dictEtaText");
function dictHasPercent(progress) {
  return !!(progress && typeof progress.percent === "number" && progress.total > 0);
}
__name(dictHasPercent, "dictHasPercent");
function dictBaseStageText(stage, elapsedMs, progress) {
  if (stage === "ACTIVATING") return t("dict.base.stageActivate");
  const seconds = Math.round((elapsedMs || 0) / 1e3);
  if (stage === "ANALYZING") {
    return `${t("dict.base.stageAnalyze")}\uFF08${t("dict.base.elapsed", [seconds])}\uFF09`;
  }
  if (stage === "COPYING") {
    if (dictHasPercent(progress)) {
      const frac = Math.min(100, Math.round(progress.done / progress.total * 100));
      const parts = [t("dict.base.readingPct", [
        frac,
        mb(progress.done),
        mb(progress.total)
      ])];
      const eta = dictEtaText(elapsedMs, progress.percent, progress.done);
      if (eta) parts.push(eta);
      return parts.join(" \xB7 ");
    }
    return t("dict.base.stageCopy");
  }
  if (dictHasPercent(progress)) {
    const target = dictCompileTargetName(progress.detail);
    const bits = [target ? t("dict.base.compilingStep", [progress.done, progress.total, target]) : progress.done >= progress.total ? t("dict.base.compilingFinalize", [progress.done, progress.total]) : t("dict.base.compilingCount", [progress.done, progress.total])];
    bits.push(t("dict.base.elapsed", [seconds]));
    bits.push(dictEtaText(elapsedMs, progress.percent, progress.done) || t("dict.base.canLeave"));
    return bits.join(" \xB7 ");
  }
  const label = t("dict.base.stageCompile");
  return `${label}\uFF08${t("dict.base.elapsed", [seconds])}\uFF09`;
}
__name(dictBaseStageText, "dictBaseStageText");
function setDictBar(barId, progress) {
  const bar = $(barId);
  if (!bar) return;
  const pct = dictHasPercent(progress) ? progress.percent : null;
  bar.hidden = pct == null;
  if (pct != null) bar.firstElementChild.style.width = `${pct}%`;
}
__name(setDictBar, "setDictBar");
let dictBasePending = null;
function dictBaseBuildingText(base) {
  const stage = dictBaseStageText(base.stage || "COMPILING", base.elapsedMs, base.progress);
  const target = base.building && (base.targetSlot || dictBasePending);
  if (!target) return stage;
  let label = null;
  if (target === "builtin") label = t("dict.base.builtin");
  else {
    const slot = (Array.isArray(base.slots) ? base.slots : []).find((s) => s && s.id === target);
    label = slot ? String(slot.name || slot.id) : null;
  }
  if (!label) return stage;
  const effective = base.mode === "custom" && base.name ? t("dict.base.custom", [base.name]) : t("dict.base.builtin");
  return t("dict.base.switching", [effective, label]) + stage;
}
__name(dictBaseBuildingText, "dictBaseBuildingText");
function onDictBaseProgress(event) {
  if (event.operation === "flypy") {
    $("flypyBuilding").hidden = false;
    $("flypyBuilding").textContent = dictBaseStageText(
      event.stage,
      event.elapsedMs,
      event.progress
    );
    setDictBar("flypyBuildingBar", event.progress);
    return;
  }
  const building = $("dictBaseBuilding");
  building.hidden = false;
  building.textContent = dictBaseBuildingText({
    ...lastState && lastState.baseDict,
    stage: event.stage,
    elapsedMs: event.elapsedMs,
    progress: event.progress,
    building: true
  });
  setDictBar("dictBaseProgressBar", event.progress);
}
__name(onDictBaseProgress, "onDictBaseProgress");
function renderDictBase(state) {
  const base = state.baseDict || {};
  const when = base.installedAt ? new Date(base.installedAt).toLocaleString() : "";
  const host = $("dictBaseSlots");
  if (host) {
    host.textContent = "";
    const building = !!base.building;
    const mkRow = /* @__PURE__ */ __name((value, label, note, delSlot) => {
      const row = document.createElement("label");
      row.className = "dict-slot";
      const radio = document.createElement("input");
      radio.type = "radio";
      radio.name = "dictBaseChoice";
      radio.value = value;
      radio.disabled = building;
      row.append(radio);
      const labelBox = document.createElement("span");
      labelBox.className = "slot-label";
      const main = document.createElement("span");
      main.textContent = label;
      labelBox.append(main);
      if (note) {
        const small = document.createElement("small");
        small.textContent = note;
        labelBox.append(small);
      }
      row.append(labelBox);
      if (delSlot) {
        const del = document.createElement("button");
        del.type = "button";
        del.className = "slot-del";
        del.textContent = t("dict.slot.delete");
        del.disabled = building;
        del.addEventListener("click", (event) => {
          event.preventDefault();
          event.stopPropagation();
          call("deleteBaseDictSlot", delSlot);
        });
        row.append(del);
      }
      radio.addEventListener("change", () => {
        setNote("dictBaseNote", "");
        dictBasePending = radio.value;
        if (radio.value === "builtin") call("clearBaseDict");
        else call("activateBaseDictSlot", radio.value);
      });
      host.append(row);
    }, "mkRow");
    const active = base.activeSlot || null;
    const slots = Array.isArray(base.slots) ? base.slots : [];
    mkRow(
      "builtin",
      t("dict.base.builtin"),
      t("dict.base.builtinNote")
    );
    slots.forEach((slot) => mkRow(
      slot.id,
      String(slot.name || slot.id),
      `${t("dict.base.entries", [slot.entries])}${slot.installedAt ? " \xB7 " + new Date(slot.installedAt).toLocaleString() : ""}`,
      slot.id
    ));
    const want = building && base.targetSlot || active || "builtin";
    host.querySelectorAll("input").forEach((input) => {
      if (input.type === "radio") input.checked = input.value === want;
    });
  }
  const current = $("dictBaseCurrent");
  if (current) current.textContent = base.mode === "custom" && base.name ? `${t("dict.base.custom", [base.name])} \xB7 ${when}` : t("dict.base.builtin");
  const warn = $("dictBaseNonPinyin");
  if (warn) warn.hidden = !(typeof base.nonPinyin === "number");
  const toned = $("dictBaseToned");
  if (toned) toned.hidden = !base.toned;
  const t9skip = $("dictBaseT9Skip");
  if (t9skip) t9skip.hidden = !base.t9Skipped;
  $("btnBaseDictPick").disabled = !!base.building;
  $("dictBaseBuilding").hidden = !base.building || base.operation === "flypy";
  setDictBar(
    "dictBaseProgressBar",
    base.building && base.operation !== "flypy" ? base.progress : null
  );
  if (base.building && base.operation !== "flypy") {
    $("dictBaseBuilding").textContent = dictBaseBuildingText(base);
  }
}
__name(renderDictBase, "renderDictBase");
$("btnFlypyPick").addEventListener("click", () => call("openFlypyDocument"));
$("btnFlypyRevert").addEventListener("click", () => call("clearFlypy"));
function renderFlypy(state) {
  const base = state.baseDict || {};
  const flypy = base.flypy || {};
  if (flypy.installed) {
    const box = document.querySelector('#kbModeList input[data-kb-mode="flypy"]');
    if (box && !box.checked) {
      box.checked = true;
      saveKeyboardSelectionFromUi();
    }
  }
  const current = $("flypyCurrent");
  const when = flypy.installedAt ? new Date(flypy.installedAt).toLocaleString() : "";
  current.textContent = flypy.installed && flypy.name ? `${t("flypy.custom", [flypy.name])} \xB7 ${when}` : t("flypy.none");
  $("btnFlypyRevert").hidden = !flypy.installed || !!base.building;
  $("btnFlypyPick").disabled = !!base.building;
  const building = $("flypyBuilding");
  building.hidden = !base.building || base.operation !== "flypy";
  setDictBar(
    "flypyBuildingBar",
    base.building && base.operation === "flypy" ? base.progress : null
  );
  if (base.building && base.operation === "flypy") {
    building.textContent = dictBaseStageText(base.stage || "COMPILING", base.elapsedMs, base.progress);
  }
}
__name(renderFlypy, "renderFlypy");
let clearDictArmed = null;
function disarmClearDict() {
  clearTimeout(clearDictArmed);
  clearDictArmed = null;
  const btn = $("btnClearImportedDict");
  btn.classList.remove("danger");
  btn.textContent = t("input.phrases.clearBtn");
}
__name(disarmClearDict, "disarmClearDict");
$("btnClearImportedDict").addEventListener("click", () => {
  if (clearDictArmed) {
    disarmClearDict();
    call("clearImportedDict");
    return;
  }
  const btn = $("btnClearImportedDict");
  btn.classList.add("danger");
  btn.textContent = t("input.phrases.confirmClear");
  clearDictArmed = setTimeout(disarmClearDict, 4e3);
});
$("btnCancelPhraseEdit").addEventListener("click", resetPhraseForm);
$("btnSavePhrase").addEventListener("click", () => {
  if (!phraseStateReady()) return;
  const text = $("phraseText").value.trim();
  const code = $("phraseCode").value.trim().toLowerCase();
  if (!text) {
    setNote("phrasesNote", t("phrases.form.text"));
    return;
  }
  if (!/^[a-z;]{1,16}$/.test(code)) {
    setNote("phrasesNote", t("phrases.form.code"));
    return;
  }
  if (phraseItems.some((item, index) => index !== phraseEditing && item.text === text && item.code === code)) {
    setNote("phrasesNote", t("phrases.err.duplicate"));
    return;
  }
  const rankInput = Number($("phraseRank").value);
  const rank = Number.isInteger(rankInput) && rankInput >= 1 && rankInput <= 9 ? rankInput : 0;
  if (phraseEditing >= 0) {
    phraseItems[phraseEditing] = { text, code, rank };
  } else {
    if (phraseItems.length >= 200) {
      setNote("phrasesNote", t("phrases.err.limit"));
      return;
    }
    phraseItems.push({ text, code, rank });
  }
  savePhrases();
  resetPhraseForm();
  setNote("phrasesNote", t("phrases.note.saved"));
});
let userWordItems = null;
let userWordEditing = -1;
function renderUserWords(state) {
  const words = state.userWords;
  if (!words) return;
  userWordItems = words.map((item) => ({
    text: String(item.text || ""),
    code: String(item.code || "")
  }));
  renderUserWordList();
  const count = $("userWordsCount");
  if (count) count.textContent = userWordItems.length ? t("userwords.count", [userWordItems.length]) : "";
}
__name(renderUserWords, "renderUserWords");
function userWordStateReady() {
  if (userWordItems !== null) return true;
  setNote("userWordsNote", t("userwords.err.notReady"));
  return false;
}
__name(userWordStateReady, "userWordStateReady");
function renderUserWordList() {
  const list = $("userWordList");
  list.textContent = "";
  userWordItems.forEach((item, index) => {
    const row = document.createElement("li");
    row.className = "phrase-row";
    const label = document.createElement("button");
    label.type = "button";
    label.className = "phrase-edit";
    const text = document.createElement("span");
    text.className = "phrase-text";
    text.textContent = item.text;
    const code = document.createElement("code");
    code.textContent = item.code;
    label.append(text, code);
    label.addEventListener("click", () => startUserWordEdit(index));
    const del = document.createElement("button");
    del.type = "button";
    del.className = "phrase-del";
    del.textContent = "\u2715";
    del.setAttribute("aria-label", t("userwords.note.deleted"));
    del.addEventListener("click", () => {
      if (!userWordStateReady()) return;
      userWordItems.splice(index, 1);
      if (userWordEditing === index) resetUserWordForm();
      if (userWordEditing > index) userWordEditing -= 1;
      saveUserWordsToBridge();
      setNote("userWordsNote", t("userwords.note.deleted"));
    });
    row.append(label, del);
    list.append(row);
  });
  $("userWordEmpty").hidden = userWordItems.length > 0;
}
__name(renderUserWordList, "renderUserWordList");
function startUserWordEdit(index) {
  clearImeGestureSnapshots();
  userWordEditing = index;
  $("userWordText").value = userWordItems[index].text;
  $("userWordCode").value = userWordItems[index].code;
  $("btnSaveUserWord").textContent = t("userwords.form.save");
  $("btnCancelUserWordEdit").hidden = false;
}
__name(startUserWordEdit, "startUserWordEdit");
function resetUserWordForm() {
  clearImeGestureSnapshots();
  userWordEditing = -1;
  $("userWordText").value = "";
  $("userWordCode").value = "";
  $("btnSaveUserWord").textContent = t("userwords.form.add");
  $("btnCancelUserWordEdit").hidden = true;
}
__name(resetUserWordForm, "resetUserWordForm");
function saveUserWordsToBridge() {
  const payload = userWordItems.map((item) => ({ text: item.text, code: item.code }));
  call("saveUserWords", JSON.stringify(payload));
  const count = $("userWordsCount");
  if (count) count.textContent = userWordItems.length ? t("userwords.count", [userWordItems.length]) : "";
}
__name(saveUserWordsToBridge, "saveUserWordsToBridge");
$("btnManageUserWords").addEventListener("click", () => showPage("userwords"));
$("btnCancelUserWordEdit").addEventListener("click", resetUserWordForm);
$("btnSaveUserWord").addEventListener("click", () => {
  if (!userWordStateReady()) return;
  const text = $("userWordText").value.trim();
  const code = $("userWordCode").value.trim().toLowerCase();
  if (!text) {
    setNote("userWordsNote", t("userwords.form.textErr"));
    return;
  }
  if (code && !/^[a-z;]{1,48}$/.test(code)) {
    setNote("userWordsNote", t("userwords.form.codeErr"));
    return;
  }
  if (userWordEditing >= 0) {
    userWordItems[userWordEditing] = { text, code };
  } else {
    if (code && userWordItems.some((item) => item.code === code)) {
      setNote("userWordsNote", t("userwords.err.duplicate"));
      return;
    }
    if (userWordItems.length >= 200) {
      setNote("userWordsNote", t("userwords.err.limit"));
      return;
    }
    userWordItems.push({ text, code });
  }
  saveUserWordsToBridge();
  resetUserWordForm();
  setNote("userWordsNote", t("userwords.note.saved"));
});
function updateStateLabel(value) {
  const key = `update.states.${String(value || "").toUpperCase()}`;
  return I18N[uiLocale][key] || I18N.zh[key] || String(value || "");
}
__name(updateStateLabel, "updateStateLabel");
function renderUpdate(state) {
  const update = state.update || {};
  if (document.activeElement !== $("updateSource")) $("updateSource").value = update.source || "";
  if (document.activeElement !== $("updateUrl")) $("updateUrl").value = update.url || "";
  if (document.activeElement !== $("autoUpdateCheck")) {
    $("autoUpdateCheck").checked = !!update.autoCheck;
  }
  const source = update.activeSource === "built_in" ? t("update.sourceBuiltIn") : t("update.sourceHot");
  const sourceStatus = update.sourceMode === "disabled" ? t("update.sourceDisabled") : update.sourceMode === "custom" ? t("update.sourceCustom") : t("update.sourceDefault");
  const lines = [
    `${source}`,
    t("update.sourceStatus", { value: sourceStatus }),
    t("update.version", { value: update.activeVersion || "?" }),
    update.activeContentHash ? t("update.hash", { value: update.activeContentHash.slice(0, 16) }) : "",
    t("update.state", { value: updateStateLabel(update.state) })
  ].filter(Boolean);
  const errorCode = String(update.lastErrorCode || "");
  const errorDetail = String(update.lastErrorDetail || "");
  if (errorCode) {
    const translated = eventText({ code: errorCode, detail: errorDetail }, "error.INTERNAL_ERROR");
    lines.push(t("update.lastError", { value: translated }));
  } else if ((update.lastError || "").trim()) {
    lines.push(t("update.lastError", { value: update.lastError.trim() }));
  }
  if (update.lastSuccessAt) lines.push(t("update.lastSuccess", { value: update.lastSuccessAt }));
  $("updateStatus").textContent = lines.join("\n");
  const confirmedBad = update.activeSource === "hot" && !update.activeSigned && !!update.activeSignatureConfirmed;
  $("updateDanger").hidden = !confirmedBad && !(update.activeSource === "hot" && !update.activeSigned);
  $("updateDanger").textContent = t(confirmedBad ? "update.sigConfirmed" : "update.unsigned");
}
__name(renderUpdate, "renderUpdate");
function aboutRows(state, opts = {}) {
  const device = state.device || {};
  const release = device.release || "?";
  const sdk = device.sdkInt === void 0 ? "?" : device.sdkInt;
  const rows = [
    [t("about.appVersion"), `v${state.appVersion || "?"}`],
    [t("about.activeKeyboard"), `v${activeKeyboardVersion(state)}`],
    [t("about.builtInKeyboard"), `v${state.keyboardVersion || "?"}`],
    [t("about.device"), `${device.manufacturer || ""} ${device.model || ""}`.trim() || "?"],
    [t("about.android"), t("about.androidValue", { release, sdk })]
  ];
  if (state.inputStats && !opts.forCopy) {
    rows.push([
      t("about.inputStats"),
      t("about.inputStatsValue", {
        today: state.inputStats.today || 0,
        total: state.inputStats.total || 0
      })
    ]);
  }
  return rows;
}
__name(aboutRows, "aboutRows");
function renderAbout(state) {
  $("btnAppStore").hidden = !state.playDistribution;
  $("btnAboutCheckUpdate").hidden = false;
  const checkKey = state.playDistribution ? "action.checkUpdatePlay" : "action.checkUpdate";
  $("btnAboutCheckUpdate").dataset.i18n = checkKey;
  $("btnAboutCheckUpdate").textContent = t(checkKey);
  if (state.playDistribution) {
    $("releaseOptions").hidden = true;
    $("btnDlThin").hidden = true;
    $("btnDlFull").hidden = true;
  }
  setToggleSafe("diagnosticsOn", state.diagnosticsOn);
  const host = $("aboutRows");
  host.replaceChildren();
  aboutRows(state).forEach(([label, value]) => {
    const row = document.createElement("div");
    row.className = "row";
    const name = document.createElement("span");
    name.className = "row-label";
    name.textContent = label;
    const val = document.createElement("span");
    val.className = "row-value";
    val.textContent = value;
    row.append(name, val);
    host.append(row);
  });
  if ($("noticesText").textContent !== (state.notices || "")) {
    $("noticesText").textContent = state.notices || "";
  }
}
__name(renderAbout, "renderAbout");
function setToggleSafe(id, value) {
  const node = $(id);
  if (node && document.activeElement !== node) node.checked = !!value;
}
__name(setToggleSafe, "setToggleSafe");
$("btnEnableIme").addEventListener("click", () => call("enableIme"));
$("btnPickIme").addEventListener("click", () => call("pickIme"));
$("btnAddShortcut").addEventListener("click", () => call("addImeShortcut"));
$("btnAddTile").addEventListener("click", () => call("addImeTile"));
$("btnMic").addEventListener("click", () => call("requestMic"));
$("uiLanguage").addEventListener("change", (event) => setUiLanguage(event.target.value));
$("pinyinEngine").addEventListener("change", (event) => call("setPinyinEngine", event.target.value));
$("dpScheme").addEventListener("change", (event) => call("setDoublePinyinScheme", event.target.value));
(() => {
  const ta = $("testInput");
  if (!ta) return;
  const fit = /* @__PURE__ */ __name(() => {
    ta.style.height = "auto";
    ta.style.height = Math.max(96, ta.scrollHeight + 2) + "px";
  }, "fit");
  ta.addEventListener("input", fit);
  fit();
})();
function submitFeelOptions() {
  call(
    "setFeelOptions",
    parseInt($("scrubSpeed").value, 10),
    parseInt($("holdMs").value, 10),
    parseInt($("popupSnap").value, 10)
  );
}
__name(submitFeelOptions, "submitFeelOptions");
$("bottomPadPortrait").addEventListener("change", (event) => call("setBottomPadPortrait", parseInt(event.target.value, 10)));
$("landscapeSafeArea").addEventListener("change", (event) => call("setLandscapeSafeArea", event.target.checked));
const landscapeCeilInput = $("landscapeCeil");
landscapeCeilInput.addEventListener("input", () => {
  $("landscapeCeilOut").textContent = landscapeCeilInput.value + "%";
});
landscapeCeilInput.addEventListener("change", () => call("setLandscapeCeil", parseInt(landscapeCeilInput.value, 10)));
for (const [id, action] of [["landscapeOpacity", "setLandscapeOpacity"], ["floatingOpacity", "setFloatingOpacity"], ["voiceButtonOpacity", "setVoiceButtonOpacity"]]) {
  const slider = $(id);
  slider.addEventListener("input", () => {
    $(id + "Out").textContent = slider.value + "%";
  });
  slider.addEventListener("change", () => call(action, parseInt(slider.value, 10)));
}
$("bottomPadLandscape").addEventListener("change", (event) => call("setBottomPadLandscape", parseInt(event.target.value, 10)));
$("candidateFont").addEventListener("input", (event) => {
  $("candidateFontOut").textContent = `${parseInt(event.target.value, 10)}%`;
});
$("candidateFont").addEventListener("change", (event) => call("setCandidateFont", parseInt(event.target.value, 10)));
$("toastMs").addEventListener("input", (event) => {
  rangeOut("toastMs", `${parseInt(event.target.value, 10)} ms`);
});
$("toastMs").addEventListener("change", (event) => call("setToastMs", parseInt(event.target.value, 10)));
$("keycapFont").addEventListener("input", (event) => {
  $("keycapFontOut").textContent = `${parseInt(event.target.value, 10)}%`;
});
$("keycapFont").addEventListener("change", (event) => call("setKeycapFont", parseInt(event.target.value, 10)));
let userFontNoteHold = null;
$("btnImportFont").addEventListener("click", () => {
  userFontNoteHold = null;
  $("fontConsent").hidden = true;
  call("requestUserFontImport");
});
$("btnClearFont").addEventListener("click", () => {
  userFontNoteHold = null;
  $("fontConsent").hidden = true;
  call("clearUserFont");
});
$("preeditFont").addEventListener("change", (event) => call("setPreeditFont", parseInt(event.target.value, 10)));
$("preeditBold").addEventListener("change", (event) => call("setPreeditBold", event.target.checked));
$("oneHand").addEventListener("change", (event) => call("setOneHandMode", parseInt(event.target.value, 10)));
$("oneHandPad").addEventListener("change", (event) => call("setOneHandPad", parseInt(event.target.value, 10)));
$("sideContent").addEventListener("change", (event) => call("setSideContent", parseInt(event.target.value, 10)));
$("themeMode").addEventListener("change", (event) => call("setThemeMode", event.target.value));
let keyOpacityDirty = false;
$("keyOpacity").addEventListener("input", (event) => {
  keyOpacityDirty = true;
  const v = parseInt(event.target.value, 10);
  if (Number.isFinite(v)) {
    pvKeyAlpha = Math.max(0, Math.min(1, v / 100));
    rangeOut("keyOpacity", v + "%");
    updateThemePreview();
  }
});
$("keyOpacity").addEventListener("change", (event) => {
  if (!keyOpacityDirty) return;
  keyOpacityDirty = false;
  call("setKeyOpacity", parseInt(event.target.value, 10));
});
$("keyBubble").addEventListener("change", (event) => call("setKeyBubble", event.target.checked));
$("keyShadow").addEventListener("change", (event) => call("setKeyShadow", event.target.checked));
$("pinyinLowercase").addEventListener("change", (event) => call("setPinyinLowercase", event.target.checked));
$("pairedSymbols").addEventListener("change", (event) => call("setPairedSymbols", event.target.checked));
$("btnOpenPairs").addEventListener("click", () => showPage("pairs"));
$("cnEnComposingGuard").addEventListener("change", (event) => call("setCnEnComposingGuard", event.target.checked));
$("preeditScrub").addEventListener("change", (event) => call("setPreeditScrub", event.target.checked));
$("bottomSymSplit").addEventListener("change", (event) => {
  if (event.target.checked) {
    if ($("numberFirst").checked) setNote("bottomNumberModeNote", t("experience.disabledFirst"));
    $("numberFirst").checked = false;
  }
  call("setBottomSymSplit", event.target.checked);
});
$("voiceReadyHaptic").addEventListener("change", (event) => call("setVoiceReadyHaptic", event.target.checked));
$("bubbleLinger").addEventListener("change", (event) => {
  call("setBubbleLinger", parseInt(event.target.value, 10) || 0);
});
let kbHeightDirty = false;
$("kbHeight").addEventListener("input", (event) => {
  kbHeightDirty = true;
  rangeOut("kbHeight", event.target.value + " px");
});
$("kbHeight").addEventListener("change", (event) => {
  if (!kbHeightDirty) return;
  kbHeightDirty = false;
  call("setKbHeight", parseInt(event.target.value, 10));
});
$("kbHeightReset").addEventListener("click", () => {
  const slider = $("kbHeight");
  slider.value = slider.dataset.default || "272";
  rangeOut("kbHeight", slider.value + " px");
  call("setKbHeight", 0);
});
const bgPickGeneration = { light: 0, dark: 0 };
[["bgImageLight", "light"], ["bgImageDark", "dark"]].forEach(([id, variant]) => {
  const sel = $(id);
  sel.dataset.prev = "none";
  sel.addEventListener("change", () => {
    const v = sel.value;
    bgPickGeneration[variant] += 1;
    if (v === "none") {
      call("clearBgImage", variant);
      sel.dataset.prev = "none";
    } else if (v === "builtin") {
      call("setBuiltinBgImage", variant);
      sel.dataset.prev = "builtin";
    } else if (v === "custom") {
      sel.value = sel.dataset.prev;
    } else if (v === "pick") {
      sel.value = sel.dataset.prev;
      pickBgImage(variant);
    }
  });
});
function markBgCustom(variant) {
  const sel = $("bgImage" + (variant === "light" ? "Light" : "Dark"));
  let opt = sel.querySelector('option[value="custom"]');
  if (!opt) {
    opt = document.createElement("option");
    opt.value = "custom";
    opt.textContent = t("\u81EA\u5B9A\u4E49");
    sel.append(opt);
  }
  sel.value = "custom";
  sel.dataset.prev = "custom";
}
__name(markBgCustom, "markBgCustom");
function pickBgImage(variant) {
  const generation = ++bgPickGeneration[variant];
  const input = document.createElement("input");
  input.type = "file";
  input.accept = "image/*";
  input.addEventListener("change", () => {
    const file = input.files && input.files[0];
    if (!file) return;
    $("bgImageNote").hidden = true;
    if (file.size > 16 * 1024 * 1024) {
      setNote("bgImageNote", t("error.BAD_BG_IMAGE"));
      $("bgImageNote").hidden = false;
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      if (generation !== bgPickGeneration[variant]) return;
      call("importBgImage", variant, String(reader.result).split(",")[1] || "");
    };
    reader.readAsDataURL(file);
  });
  input.click();
}
__name(pickBgImage, "pickBgImage");
$("holdMs").addEventListener("change", submitFeelOptions);
$("scrubSpeed").addEventListener("change", submitFeelOptions);
$("flickSwap").addEventListener("change", (event) => call("setFlickSwap", event.target.checked));
$("doubleShiftLock").addEventListener("change", (event) => call("setDoubleShiftLock", event.target.checked));
$("popupSnap").addEventListener("change", submitFeelOptions);
$("btnOpenModelSources").addEventListener("click", () => showPage("modelsources"));
$("activeModelSource").addEventListener("click", () => transfer ? showTransfer() : showPage("modelsources"));
$("spaceHoldEdit").addEventListener("click", openSpaceHoldEditor);
$("btnSpeedTest").addEventListener("click", () => {
  setNote("modelNote", "");
  call("testModelDownloadSpeed");
});
$("btnSaveCustomSource").addEventListener("click", () => {
  call("setModelDownloadSource", "custom", $("modelDownloadCustom").value || "");
  setNote("modelNote", t("note.saved"));
});
$("modelConsentCancel").addEventListener("click", () => {
  if (!pendingModelConsent) return;
  const id = pendingModelConsent.id;
  hideModelConsent();
  if ((transfer == null ? void 0 : transfer.id) === id) endTransfer();
  call("confirmModelDownload", id, false);
});
$("modelConsentConfirm").addEventListener("click", () => {
  if (!pendingModelConsent) return;
  const id = pendingModelConsent.id;
  hideModelConsent();
  if ((transfer == null ? void 0 : transfer.id) === id) showTransfer();
  call("confirmModelDownload", id, true);
});
let asrHotwordsSubmitted = null;
$("tinyStreaming").addEventListener("change", (event) => call("setTinyStreaming", event.target.checked));
for (const id of ["tinyLanguage", "tinySource"]) {
  $(id).addEventListener("change", () => call("setTinyAsr", $("tinyLanguage").value, $("tinySource").value));
}
for (const [id, source] of [["tinyMs", "modelscope"], ["tinyHf", "huggingface"]]) {
  $(id).addEventListener("click", () => {
    const pack = lastState.models.find((model) => model.id.startsWith("tinyasr-"));
    if (pack && pack.links) call("copyText", pack.links[source]);
  });
}
$("asrEngine").addEventListener("change", (event) => call("setAsrEngine", event.target.value));
$("asrMode").addEventListener("change", (event) => call("setAsrRecognitionMode", event.target.value));
$("hotwordsEnabled").addEventListener("change", (event) => call("setAsrHotwordsEnabled", event.target.checked));
$("asrIdleUnload").addEventListener("change", (event) => call("setAsrIdleUnload", event.target.checked));
$("voiceFirst").addEventListener("change", (event) => call("setVoiceFirst", event.target.checked));
$("asrEchoCancellation").addEventListener("change", (event) => call("setAsrEchoCancellation", event.target.checked));
$("hotwords").addEventListener("input", () => {
  asrHotwordsDirty = true;
});
$("stripPeriod").addEventListener("change", (event) => call("setAsrToggles", event.target.checked, $("numItn").checked));
$("numItn").addEventListener("change", (event) => {
  $("numItnForceAllRow").hidden = !event.target.checked;
  call("setAsrToggles", $("stripPeriod").checked, event.target.checked);
});
$("numItnForceAll").addEventListener("change", (event) => call("setAsrItnForceAll", event.target.checked));
$("asrCompactSingleLetters").addEventListener("change", (event) => call("setAsrCompactSingleLetters", event.target.checked));
let hotwordSaveTimer;
function syncHotwordRows(save) {
  const rows = [...$("hotwordRows").querySelectorAll(".hotword-edit-row")];
  $("hotwords").value = rows.map((row) => {
    const word = row.querySelector(".hotword-word").value.trim();
    const weight = row.querySelector(".hotword-weight").value.trim();
    return word ? word + (weight ? ":" + weight : "") : "";
  }).join("\n");
  asrHotwordsDirty = true;
  if (save) {
    clearTimeout(hotwordSaveTimer);
    const invalid = rows.findIndex((row) => {
      const word = row.querySelector(".hotword-word").value.trim();
      const input = row.querySelector(".hotword-weight");
      const weight = input.value.trim();
      return !word && weight || input.validity && input.validity.badInput || weight && (!/^\d+(\.\d)?$/.test(weight) || Number(weight) < 1 || Number(weight) > 20);
    });
    if (invalid >= 0) {
      setNote("asrNote", uiLocale === "en" ? `Check word and weight on row ${invalid + 1} (1\u201320).` : `\u8BF7\u68C0\u67E5\u7B2C ${invalid + 1} \u884C\u7684\u8BCD\u8BED\u548C\u6743\u91CD\uFF081\uFF5E20\uFF09\u3002`);
      return;
    }
    hotwordSaveTimer = setTimeout(() => $("btnSaveAsr").click(), 140);
  }
}
__name(syncHotwordRows, "syncHotwordRows");
function addHotwordRow(word, weight) {
  const host = $("hotwordRows");
  if (host.children.length >= 50) return;
  const row = document.createElement("div");
  row.className = "hotword-edit-row";
  const wordInput = document.createElement("input");
  wordInput.type = "text";
  wordInput.className = "hotword-word";
  wordInput.value = word || "";
  wordInput.placeholder = t("voice.hotwords.word");
  wordInput.setAttribute("aria-label", t("voice.hotwords.word"));
  wordInput.maxLength = 30;
  const weightInput = document.createElement("input");
  weightInput.type = "number";
  weightInput.className = "hotword-weight";
  weightInput.value = weight || "";
  weightInput.inputMode = "decimal";
  weightInput.min = "1";
  weightInput.max = "20";
  weightInput.step = "0.1";
  weightInput.placeholder = t("voice.hotwords.default");
  weightInput.setAttribute("aria-label", t("voice.hotwords.weight"));
  const remove = document.createElement("button");
  remove.type = "button";
  remove.className = "hotword-remove";
  remove.setAttribute("aria-label", t("voice.hotwords.remove"));
  remove.innerHTML = '<svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13M10 10v7m4-7v7"/></svg>';
  remove.addEventListener("click", () => {
    row.remove();
    if (!host.children.length) addHotwordRow("", "");
    $("btnAddHotword").disabled = host.children.length >= 50;
    syncHotwordRows(true);
  });
  [wordInput, weightInput].forEach((input) => {
    input.addEventListener("input", () => syncHotwordRows(false));
    input.addEventListener("blur", () => syncHotwordRows(true));
    input.addEventListener("keydown", (event) => {
      if (event.key === "Enter") {
        event.preventDefault();
        input.blur();
      }
    });
  });
  row.append(wordInput, weightInput, remove);
  host.append(row);
  $("btnAddHotword").disabled = host.children.length >= 50;
  return wordInput;
}
__name(addHotwordRow, "addHotwordRow");
function renderHotwordRows(raw) {
  $("hotwordRows").textContent = "";
  String(raw || "").split("\n").filter((x) => x.trim()).forEach((line) => {
    const parts = line.trim().replace(/：/g, ":").split(":");
    addHotwordRow(parts[0], parts[1] || "");
  });
  if (!$("hotwordRows").children.length) addHotwordRow("", "");
}
__name(renderHotwordRows, "renderHotwordRows");
$("btnAddHotword").addEventListener("click", () => {
  const input = addHotwordRow("", "");
  if (input) input.focus();
});
$("btnSaveAsr").addEventListener("click", () => {
  asrHotwordsSubmitted = $("hotwords").value;
  call("saveAsrSettings", $("stripPeriod").checked, $("numItn").checked, $("hotwords").value);
  setNote("asrNote", t("note.saved"));
});
$("btnSaveCustom").addEventListener("click", () => {
  if (!ckAbsorbJson()) {
    setNote("customNote", t("input.custom.badjson"));
    return;
  }
  ckSaveAll("customNote");
});
$("customEnabled").addEventListener("change", (event) => call("setCustomEnabled", event.target.checked));
$("btnCustomTemplate").addEventListener("click", () => {
  $("customJson").value = CK_TEMPLATE;
  ckMarkDirty(true);
  ckAbsorbJson();
});
$("btnCustomTemplateDev").addEventListener("click", () => {
  $("customJson").value = JSON.stringify({
    version: 1,
    rows: [
      [
        { t: "Esc", tap: "[esc]", note: "\u5355\u952E" },
        { t: ":w", tap: ":w[enter]", note: "\u6587\u672C+\u56DE\u8F66" },
        { t: "\u6574\u7406", tap: "[esc]ggVGD", note: "Vim \u5220\u9664\u5168\u6587" },
        { t: "\u4FDD\u5B58", tap: "[ctrl+s]", note: "\u7EC4\u5408\u952E" },
        { t: "F5", tap: "[f5]", note: "\u529F\u80FD\u952E" }
      ],
      [
        { t: "\u2190", tap: "[left]", note: "\u5149\u6807" },
        { t: "\u884C\u9996", tap: "[home]" },
        { t: "\u884C\u5C3E", tap: "[end]" },
        { t: "\u5220\u5B57", tap: "[bs]" },
        { t: "\u232B", tap: "[backspace]", note: "\u9000\u683C\uFF0C\u957F\u6309\u8FDE\u5220" }
      ],
      [
        { t: "\u90AE\u7BB1", tap: "me@example.com", note: "\u6574\u6BB5\u6587\u672C", align: "right" },
        { t: "\u2713", tap: "\u597D\u7684" },
        { t: "\u2192", tap: "\u2192 " },
        { t: "\uFFE5", tap: "\uFFE5" },
        { t: "\u7FFB\u8BD1", tap: "[open:https://fanyi.baidu.com]", note: "\u6253\u5F00\u5E94\u7528/\u7F51\u9875" }
      ]
    ]
  }, null, 2);
  ckMarkDirty(true);
  ckAbsorbJson();
});
$("btnCheckUpdate").addEventListener("click", () => call("checkUpdate", $("updateSource").value));
$("autoUpdateCheck").addEventListener("change", (event) => call("setAutoUpdateCheck", event.target.checked));
$("associationOn").addEventListener("change", (event) => call("setAssociation", event.target.checked));
$("backspaceAssocOn").addEventListener("change", (event) => call("setBackspaceAssoc", event.target.checked));
$("hwkbForm").addEventListener("change", (event) => call("setHwkbForm", event.target.value));
$("quickSwitchPolicy").addEventListener("change", (event) => call("setQuickSwitchPolicy", event.target.value));
$("wxSlashOn").addEventListener("change", (event) => call("setWxSlash", event.target.checked));
$("dynamicDateTimeOn").addEventListener("change", (event) => call("setDynamicDateTime", event.target.checked));
$("keySound").addEventListener("change", (event) => call("setKeySound", event.target.checked));
$("keySoundVolume").addEventListener("input", (event) => {
  rangeOut("keySoundVolume", event.target.value + "%");
  clearTimeout(keySoundVolumeTimer);
  keySoundVolumeTimer = setTimeout(
    () => call("setKeySoundVolume", Number(event.target.value)),
    250
  );
});
$("keyHapticStrength").addEventListener("change", (event) => call("setKeyHapticStrength", Number(event.target.value)));
$("keySoundStyle").addEventListener("change", (event) => {
  if (event.target.value === "custom") call("openKeySoundDocument");
  else call("setKeySoundStyle", event.target.value);
});
$("btnPickKeySound").addEventListener("click", () => call("openKeySoundDocument"));
$("btnClearKeySound").addEventListener("click", () => call("clearKeySoundFile"));
$("keyHaptic").addEventListener("change", (event) => call("setKeyHaptic", event.target.checked));
document.querySelectorAll("input[data-fuzzy-bit]").forEach((box) => {
  box.addEventListener("change", () => {
    let mask = 0;
    document.querySelectorAll("input[data-fuzzy-bit]").forEach((other) => {
      if (other.checked) mask |= Number(other.dataset.fuzzyBit);
    });
    call("setFuzzyPinyinMask", mask);
  });
});
$("btnInstallZip").addEventListener("click", () => call("installZip", $("updateUrl").value));
$("btnImportZip").addEventListener("click", () => call("openKeyboardDocument"));
$("btnRestore").addEventListener("click", () => call("restoreBuiltInKeyboard"));
$("btnExportBackup").addEventListener("click", () => call("exportUserdata"));
$("btnImportBackup").addEventListener("click", () => {
  $("backupConsent").hidden = false;
});
$("backupConsentCancel").addEventListener("click", () => {
  $("backupConsent").hidden = true;
});
$("backupConsentConfirm").addEventListener("click", () => {
  $("backupConsent").hidden = true;
  call("openBackupDocument");
});
let webdavCloudNames = null;
let webdavPickedName = "";
let webdavDupConfirmed = false;
let webdavFormInit = false;
function webdavFillConfig() {
  try {
    const raw = typeof BRIDGE.webdavGetConfig === "function" ? BRIDGE.webdavGetConfig(token) : "";
    const cfg = raw ? JSON.parse(raw) : {};
    $("webdavUrl").value = cfg.url || "";
    $("webdavDir").value = typeof cfg.subdir === "string" ? cfg.subdir : "feelime-backup";
    $("webdavUser").value = cfg.user || "";
    $("webdavPass").value = cfg.password || "";
    webdavSyncProviderSelection();
  } catch (error) {
  }
}
__name(webdavFillConfig, "webdavFillConfig");
const WEBDAV_PROVIDERS = {
  jg: {
    url: "https://dav.jianguoyun.com/dav/",
    ph: "https://dav.jianguoyun.com/dav/"
  },
  inf: { url: "", ph: "https://\u4F60\u7684\u8D26\u53F7.infini-cloud.net/dav/" },
  nc: { url: "", ph: "https://\u4F60\u7684\u670D\u52A1\u5668/remote.php/dav/files/\u7528\u6237\u540D/" },
  custom: { url: "", ph: "https://dav.example.com/dav/" }
};
function webdavSyncProviderSelection() {
  const value = $("webdavUrl").value.trim().replace(/\/+$/, "");
  const key = Object.keys(WEBDAV_PROVIDERS).find((k) => WEBDAV_PROVIDERS[k].url && WEBDAV_PROVIDERS[k].url.replace(/\/+$/, "") === value) || "custom";
  $("webdavProvider").value = key;
  $("webdavUrl").placeholder = (WEBDAV_PROVIDERS[key] || WEBDAV_PROVIDERS.custom).ph;
}
__name(webdavSyncProviderSelection, "webdavSyncProviderSelection");
function webdavWireProviders() {
  $("webdavProvider").addEventListener("change", () => {
    const p = WEBDAV_PROVIDERS[$("webdavProvider").value] || WEBDAV_PROVIDERS.custom;
    if (p.url) $("webdavUrl").value = p.url;
    $("webdavUrl").placeholder = p.ph;
    if (!p.url) $("webdavUrl").focus();
  });
  $("webdavUrl").addEventListener("input", webdavSyncProviderSelection);
}
__name(webdavWireProviders, "webdavWireProviders");
function webdavDisplayName(name) {
  const m = /^feelime-backup-(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})\.json$/.exec(name);
  return m ? `${m[1]}-${m[2]}-${m[3]} ${m[4]}:${m[5]}:${m[6]}` : name;
}
__name(webdavDisplayName, "webdavDisplayName");
function webdavMakeName() {
  const p = /* @__PURE__ */ __name((n) => String(n).padStart(2, "0"), "p");
  const d = /* @__PURE__ */ new Date();
  return "feelime-backup-" + d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate()) + "-" + p(d.getHours()) + p(d.getMinutes()) + p(d.getSeconds()) + ".json";
}
__name(webdavMakeName, "webdavMakeName");
function webdavNameValid(name) {
  return name.length > "feelime-backup-.json".length && name.length <= 128 && name.startsWith("feelime-backup-") && name.endsWith(".json") && !/[\s/+]/.test(name);
}
__name(webdavNameValid, "webdavNameValid");
function webdavCheckDup() {
  const name = $("webdavNameInput").value.trim();
  const warn = $("webdavDupWarn");
  const go = $("webdavBackupGo");
  if (!webdavNameValid(name)) {
    webdavDupConfirmed = false;
    warn.hidden = false;
    warn.textContent = t("webdav.backupModal.badName");
    go.disabled = true;
    go.textContent = t("webdav.backupModal.go");
    go.className = "btn primary";
    return;
  }
  const dup = webdavCloudNames !== null && webdavCloudNames.has(name);
  webdavDupConfirmed = dup;
  if (dup) {
    warn.hidden = false;
    warn.textContent = t("webdav.backupModal.dup");
    go.textContent = t("webdav.backupModal.dupBtn");
    go.className = "btn ck-btn-danger";
  } else {
    warn.hidden = webdavCloudNames !== null;
    warn.textContent = t("webdav.backupModal.unknownDup");
    go.textContent = t("webdav.backupModal.go");
    go.className = "btn primary";
  }
  go.disabled = false;
}
__name(webdavCheckDup, "webdavCheckDup");
function webdavOpenBackup() {
  $("webdavNameInput").value = webdavMakeName();
  $("webdavBackupGo").disabled = false;
  $("webdavBackupModal").hidden = false;
  setNote("webdavNote", "");
  call("webdavListBackups");
  webdavCheckDup();
}
__name(webdavOpenBackup, "webdavOpenBackup");
function webdavShowRestoreView(confirm) {
  $("webdavPickView").hidden = confirm;
  $("webdavFootPick").hidden = confirm;
  $("webdavConfirmView").hidden = !confirm;
  $("webdavFootConfirm").hidden = !confirm;
}
__name(webdavShowRestoreView, "webdavShowRestoreView");
function webdavOpenRestore() {
  webdavPickedName = "";
  $("webdavRestoreGo").disabled = true;
  $("webdavPickList").textContent = "";
  $("webdavPickHint").hidden = false;
  $("webdavPickHint").textContent = t("webdav.note.listing");
  webdavShowRestoreView(false);
  $("webdavRestoreModal").hidden = false;
  setNote("webdavNote", "");
  call("webdavListBackups");
}
__name(webdavOpenRestore, "webdavOpenRestore");
function renderWebdavList(event) {
  if (event.ok) {
    const items2 = Array.isArray(event.items) ? event.items : [];
    webdavCloudNames = new Set(items2.map((item) => String(item.name)));
  } else {
    webdavCloudNames = null;
    const mapped = t("webdav.err." + (event.code || "INTERNAL"));
    const message = mapped.startsWith("webdav.err.") ? t("webdav.err.GENERIC") + "\uFF08" + (event.code || "INTERNAL") + "\uFF09" : mapped;
    setNote("webdavNote", message);
    if (!$("webdavRestoreModal").hidden) {
      $("webdavPickHint").textContent = message;
      $("webdavPickHint").hidden = false;
    }
  }
  if (!$("webdavBackupModal").hidden) webdavCheckDup();
  if ($("webdavRestoreModal").hidden || !event.ok) return;
  const list = $("webdavPickList");
  list.textContent = "";
  const items = Array.isArray(event.items) ? event.items : [];
  $("webdavPickHint").hidden = items.length > 0;
  if (!items.length) {
    $("webdavPickHint").textContent = t("webdav.empty");
    return;
  }
  items.forEach((item) => {
    const name = String(item.name);
    const row = document.createElement("li");
    row.className = "webdav-pick-row";
    row.setAttribute("role", "option");
    row.setAttribute("aria-selected", "false");
    const time = document.createElement("span");
    time.className = "webdav-pick-time";
    time.textContent = webdavDisplayName(name);
    const size = document.createElement("span");
    size.className = "webdav-pick-size";
    size.textContent = item.size < 0 ? "" : t(
      "webdav.size.kb",
      [String(Math.max(1, Math.round(Number(item.size) / 1024)))]
    );
    row.append(time, size);
    row.addEventListener("click", () => {
      webdavPickedName = name;
      list.querySelectorAll(".webdav-pick-row").forEach((el) => el.setAttribute("aria-selected", String(el === row)));
      $("webdavRestoreGo").disabled = false;
    });
    list.append(row);
  });
}
__name(renderWebdavList, "renderWebdavList");
function renderWebdavStatus(event) {
  const op = event.op || "";
  if (event.ok) {
    if (op === "test" || op === "save") setNote("webdavNote", t("webdav.note.ok"));
    else if (op === "backup") {
      $("webdavBackupModal").hidden = true;
      $("webdavBackupGo").disabled = false;
      setNote("webdavNote", t("webdav.note.backupOk", [webdavDisplayName(event.name || "")]));
      call("webdavListBackups");
    } else if (op === "restore") {
      setNote("webdavNote", t("webdav.note.restoreOk", [webdavDisplayName(event.name || "")]));
    }
    return;
  }
  if (op === "backup" && event.code === "CONFLICT") {
    $("webdavBackupModal").hidden = false;
    $("webdavDupWarn").hidden = false;
    $("webdavDupWarn").textContent = t("webdav.backupModal.dup");
    const go = $("webdavBackupGo");
    go.disabled = false;
    go.textContent = t("webdav.backupModal.dupBtn");
    go.className = "btn ck-btn-danger";
    webdavDupConfirmed = true;
    setNote("webdavNote", "");
    return;
  }
  if (op === "backup") $("webdavBackupModal").hidden = true;
  const mapped = t("webdav.err." + (event.code || "INTERNAL"));
  const text = mapped.startsWith("webdav.err.") ? t("webdav.err.GENERIC") + "\uFF08" + (event.code || "INTERNAL") + "\uFF09" : mapped;
  setNote("webdavNote", text);
}
__name(renderWebdavStatus, "renderWebdavStatus");
webdavWireProviders();
$("btnWebdavSave").addEventListener("click", () => {
  webdavCloudNames = null;
  setNote("webdavNote", t("webdav.note.testing"));
  call("webdavSaveConfig", $("webdavUrl").value.trim(), $("webdavUser").value.trim(), $("webdavPass").value, $("webdavDir").value.trim());
});
$("btnWebdavBackup").addEventListener("click", webdavOpenBackup);
$("btnWebdavRestore").addEventListener("click", webdavOpenRestore);
$("webdavNameInput").addEventListener("input", webdavCheckDup);
$("webdavBackupX").addEventListener("click", () => {
  $("webdavBackupModal").hidden = true;
});
$("webdavBackupMask").addEventListener("click", () => {
  $("webdavBackupModal").hidden = true;
});
$("webdavBackupCancel").addEventListener("click", () => {
  $("webdavBackupModal").hidden = true;
});
$("webdavBackupGo").addEventListener("click", () => {
  const name = $("webdavNameInput").value.trim();
  if (!webdavNameValid(name)) return;
  const go = $("webdavBackupGo");
  go.disabled = true;
  go.textContent = t("webdav.backupModal.sending");
  setNote("webdavNote", t("webdav.note.backing"));
  call("webdavBackup", name, webdavDupConfirmed);
});
$("webdavRestoreX").addEventListener("click", () => {
  $("webdavRestoreModal").hidden = true;
});
$("webdavRestoreMask").addEventListener("click", () => {
  $("webdavRestoreModal").hidden = true;
});
$("webdavRestoreCancel").addEventListener("click", () => {
  $("webdavRestoreModal").hidden = true;
});
$("webdavRestoreGo").addEventListener("click", () => {
  if (!webdavPickedName) return;
  $("webdavConfirmName").textContent = webdavDisplayName(webdavPickedName);
  webdavShowRestoreView(true);
});
$("webdavRestoreBack").addEventListener("click", () => webdavShowRestoreView(false));
$("webdavRestoreConfirm").addEventListener("click", () => {
  if (!webdavPickedName) return;
  $("webdavRestoreModal").hidden = true;
  setNote("webdavNote", t("webdav.note.restoring"));
  call("webdavRestore", webdavPickedName);
  webdavPickedName = "";
});
let pendingKbSigId = "";
$("kbSigConsentCancel").addEventListener("click", () => {
  $("kbSigConsent").hidden = true;
  if (pendingKbSigId) call("dismissKeyboardInstall", pendingKbSigId);
  pendingKbSigId = "";
});
$("kbSigConsentConfirm").addEventListener("click", () => {
  $("kbSigConsent").hidden = true;
  if (pendingKbSigId) call("confirmKeyboardInstall", pendingKbSigId);
  pendingKbSigId = "";
});
$("fontConsentCancel").addEventListener("click", () => {
  $("fontConsent").hidden = true;
});
$("fontConsentConfirm").addEventListener("click", () => {
  $("fontConsent").hidden = true;
  call("confirmLargeFontImport");
});
function renderBackupStatus(event) {
  const exporting = event.direction === "export";
  if (event.ok) {
    setNote("backupNote", t(exporting ? "backup.done.export" : "backup.done.import"));
  } else {
    setNote("backupNote", t(exporting ? "backup.failed.export" : "backup.failed.import") + " " + t("backup.error." + String(event.code || "IO_ERROR")));
  }
}
__name(renderBackupStatus, "renderBackupStatus");
$("diagnosticsOn").addEventListener("change", (event) => {
  call("setDiagnostics", event.target.checked);
  setNote("diagNote", event.target.checked ? t("diag.on") : t("diag.off"));
});
$("btnExportDiagnostics").addEventListener("click", () => {
  if (!lastState || !lastState.diagnosticsOn) {
    setNote("diagNote", t("diag.off"));
    return;
  }
  call("exportDiagnostics");
  setNote("diagNote", t("diag.exported"));
});
$("btnAppStore").addEventListener("click", () => call("openAppStore"));
$("btnGithubRepo").addEventListener("click", () => call("openGithub", "repo"));
$("btnPrivacyPolicy").addEventListener("click", () => call("openPrivacyPolicy"));
$("btnCustomDocs").addEventListener("click", () => call("openDocs"));
const CK_KEYS = [
  ["esc", "Esc"],
  ["tab", "Tab"],
  ["enter", "Enter \u23CE"],
  ["space", "Space"],
  ["backspace", "\u9000\u683C \u232B"],
  ["del", "Del"],
  ["left", "\u2190"],
  ["up", "\u2191"],
  ["down", "\u2193"],
  ["right", "\u2192"],
  ["home", "Home"],
  ["end", "End"],
  ["pgup", "PgUp"],
  ["pgdn", "PgDn"]
].concat(Array.from({ length: 12 }, (_, i) => ["f" + (i + 1), "F" + (i + 1)])).concat(Array.from({ length: 26 }, (_, i) => [String.fromCharCode(97 + i), String.fromCharCode(65 + i)])).concat(Array.from({ length: 10 }, (_, i) => [String(i), String(i)]));
const CK_KEY_NAME = Object.fromEntries(CK_KEYS);
const CK_MODS = [["ctrl", "Ctrl"], ["alt", "Alt"], ["shift", "Shift"], ["win", "Win"]];
const CK_PANEL_TARGETS = [
  ["clipboard", "voice.hold.clipboard"],
  ["favorites", "voice.hold.favorites"],
  ["emoji", "voice.hold.emoji"],
  ["edit", "voice.hold.edit"],
  ["control", "voice.hold.control"],
  ["custom", "voice.hold.custom"],
  ["symbols", "experience.symbols"],
  ["numpad", "experience.numpad"],
  ["voice", "experience.voice"]
];
const CK_PANEL_RE = new RegExp("^\\[panel:(" + CK_PANEL_TARGETS.map(([value]) => value).join("|") + ")\\]$");
const CK_COLORS = ["blue", "green", "orange", "red", "purple"];
const CK_QUICK = [
  { t: "Esc", tap: "[esc]" },
  { t: "Tab", tap: "[tab]" },
  { t: "\u23CE", tap: "[enter]" },
  { t: "\u232B", tap: "[backspace]", note: "\u9000\u683C\uFF0C\u957F\u6309\u8FDE\u5220" },
  { t: "\u2190", tap: "[left]" },
  { t: "\u2192", tap: "[right]" },
  { t: "\u2191", tap: "[up]" },
  { t: "\u2193", tap: "[down]" },
  { t: "Home", tap: "[home]" },
  { t: "End", tap: "[end]" },
  { t: "F5", tap: "[f5]" },
  { t: "\u5B58", tap: "[ctrl+s]", color: "h210" },
  { t: "\u590D\u5236", tap: "[ctrl+c]" },
  { t: "\u7C98\u8D34", tap: "[ctrl+v]" },
  { t: "\u526A\u5207", tap: "[ctrl+x]" },
  { t: "\u5168\u9009", tap: "[ctrl+a]" },
  { t: "\u5206\u4EAB", tap: "[edit:share]", color: "purple", note: "\u628A\u9009\u4E2D\u7684\u6587\u5B57\u5206\u4EAB\u7ED9\u5176\u4ED6\u5E94\u7528" },
  { t: "\u64A4\u9500", tap: "[ctrl+z]" },
  { t: "\u90AE\u7BB1", tap: "me@example.com", span: 2 },
  { t: "\u7FFB\u8BD1", tap: "[open:https://fanyi.baidu.com]", note: "\u6253\u5F00\u767E\u5EA6\u7FFB\u8BD1\u7F51\u9875" },
  { t: "\u8C46\u5305", tap: "[open:doubao://]", note: "\u6253\u5F00\u8C46\u5305 App\uFF08\u9700\u5DF2\u5B89\u88C5\uFF09" },
  { t: "\u626B\u4E00\u626B", tap: "[open:alipays://platformapi/startapp?saId=10000007]", color: "blue", note: "\u6253\u5F00\u652F\u4ED8\u5B9D\u626B\u4E00\u626B\uFF08\u9700\u5DF2\u5B89\u88C5\uFF09" },
  { t: "\u6536\u4ED8\u6B3E", tap: "[open:alipays://platformapi/startapp?saId=20000056]", color: "green", note: "\u6253\u5F00\u652F\u4ED8\u5B9D\u6536\u4ED8\u6B3E\uFF08\u9700\u5DF2\u5B89\u88C5\uFF09" }
];
const CK_OPEN_PRESETS = [
  { label: "\u652F\u4ED8\u5B9D\u626B\u4E00\u626B", t: "\u626B\u4E00\u626B", uri: "alipays://platformapi/startapp?saId=10000007" },
  { label: "\u652F\u4ED8\u5B9D\u6536\u4ED8\u6B3E", t: "\u6536\u4ED8\u6B3E", uri: "alipays://platformapi/startapp?saId=20000056" },
  { label: "\u767E\u5EA6\u7FFB\u8BD1", t: "\u7FFB\u8BD1", uri: "https://fanyi.baidu.com" },
  { label: "\u8C37\u6B4C\u7FFB\u8BD1", t: "\u7FFB\u8BD1", uri: "https://translate.google.com" },
  { label: "\u8C46\u5305", t: "\u8C46\u5305", uri: "doubao://" },
  { label: "\u6709\u9053\u8BCD\u5178", t: "\u8BCD\u5178", uri: "youdaodict://" },
  { label: "\u767E\u5EA6\u641C\u7D22", t: "\u641C\u7D22", uri: "https://www.baidu.com/s?wd=" }
];
const CK_COMMON_DEFAULTS = {
  zh: [
    ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
    ["+", "-", "\u3001", "\uFF1B", "\uFF1A", "\uFF1F", "\uFF01", "\uFF5E", "\uFF08", "\uFF09"],
    ["\u201C", "\u201D", "\u2018", "\u2019", "\u300A", "\u300B", "\u3008", "\u3009", "$", "\xB7"],
    ["\u2026", "\u2014", "\uFFE5", "\u2103", "\u2109", "\xA7", "\u2116", "\uFF20", "\uFF03", "\uFF0A"],
    ["\uFF06", "\uFF05", "\uFF0B", "\uFF1D", "\uFF3C", "\uFF0F", "\uFF5C", "\uFF3B", "\uFF3D", "\uFF5B"],
    ["\uFF5D", "\u3014", "\u3015", "\u3016", "\u3017", "\u3010", "\u3011", "\uFF1C", "\uFF1E", "\u3005"],
    ["\u3007"]
  ],
  en: [
    ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
    ["-", "/", ":", ";", "(", ")", "|", "@", "+", "="],
    ["%", ",", "?", "!", '"', "'", "*", "\\", "$", "^"],
    ["&", "#", "\xB0", "\xB1", "\xD7", "\xF7", "\xB5", "\xA9", "\xAE", "\u2122"],
    ["\xA7", "\xB6", "\u2020", "\u2021", "\u2022", "\u2030", "\xA4", "\xAA", "\xBA", "\xA8"],
    ["\xA6", "`", "\u2013", "\u2014", "\u2039", "\u203A", "\xAB", "\xBB", "{", "}"],
    ["[", "]"]
  ]
};
let ckSymbolRows = null;
let ckCommonKeys = {};
let ckRowsTarget = "custom";
function ckCommonDefaults(variant) {
  return CK_COMMON_DEFAULTS[variant].map((row) => row.map((value) => ({ t: value, tap: value })));
}
__name(ckCommonDefaults, "ckCommonDefaults");
function ckStoreRows() {
  if (ckRowsTarget === "custom") ckSymbolRows = ckRows;
  else if (JSON.stringify(ckRows) === JSON.stringify(ckCommonDefaults(ckRowsTarget))) {
    delete ckCommonKeys[ckRowsTarget];
  } else ckCommonKeys[ckRowsTarget] = ckRows;
}
__name(ckStoreRows, "ckStoreRows");
function ckSelectRows(target) {
  if (target === ckRowsTarget) return;
  if (ckEditMode) {
    ckEndDragSession();
    ckExitEditMode();
  }
  ckCloseModal();
  $("ckDelCancel").click();
  ckStoreRows();
  ckRowsTarget = target;
  ckRows = target === "custom" ? ckSymbolRows : ckCommonKeys[target] || ckCommonDefaults(target);
}
__name(ckSelectRows, "ckSelectRows");
let ckRows = null;
let ckEditorTarget = "cell";
let spaceHoldRaw = "voice";
let spaceHoldTextRaw = "";
let ckSel = null;
let ckDraft = null;
let ckDirty = false;
let ckLangKeys = {};
let ckStrips = { t9: null, stroke: null, ink: null, numpad: null };
let ckLeaveTarget = null;
function ckReportState() {
  call("reportCkState", !!ckEditMode, !!ckDirty);
}
__name(ckReportState, "ckReportState");
function ckMarkDirty(dirty) {
  ckDirty = dirty;
  ckReportState();
  const bar = document.getElementById("ckSaveBar");
  if (!bar) return;
  document.getElementById("ckSave").classList.toggle("ck-save-dirty", dirty);
  document.getElementById("ckDirtyHint").hidden = !dirty;
}
__name(ckMarkDirty, "ckMarkDirty");
function ckOpenModal(isNew) {
  const modal = document.getElementById("ckModal");
  document.getElementById("ckModalTitle").textContent = ckEditorTarget === "space" ? t("ck.spaceTitle") : t(isNew ? "ck.newTitle" : "ck.edit.title");
  setNote("ckEditNote", "");
  modal.hidden = false;
}
__name(ckOpenModal, "ckOpenModal");
function ckCloseModal() {
  document.getElementById("ckModal").hidden = true;
  ckSel = null;
}
__name(ckCloseModal, "ckCloseModal");
function ckSettingAnchors() {
  const out = [];
  document.querySelectorAll("[data-page]").forEach((page) => {
    var _a;
    const pageName = page.dataset.page;
    const pageTitle = (((_a = page.querySelector("h2, .page-title")) == null ? void 0 : _a.textContent) || pageName).trim().slice(0, 10);
    page.querySelectorAll(".row, label.row").forEach((row) => {
      const control = row.querySelector("select[id], input[id]:not([type=hidden]), button[id], [id]");
      const id = control && control.id || row.id;
      if (!id) return;
      const labelEl = row.querySelector(".row-label span:not(small), .row-label");
      const labelText = labelEl && labelEl.childNodes && labelEl.childNodes[0] ? labelEl.childNodes[0].textContent : "";
      const label = (labelText || row.getAttribute("aria-label") || id).trim().slice(0, 16);
      if (!label) return;
      out.push([id, `${pageTitle} \xB7 ${label}`]);
    });
  });
  return out;
}
__name(ckSettingAnchors, "ckSettingAnchors");
function ckTapParse(tap) {
  const open = /^\[open:(.+)\]$/.exec(String(tap || "").trim());
  if (open) return { mode: "open", open: open[1].trim() };
  const setting = /^\[setting:([\w-]{1,64})\]$/.exec(String(tap || "").trim());
  if (setting) return { mode: "setting", setting: setting[1] };
  const panel = CK_PANEL_RE.exec(String(tap || "").trim().toLowerCase());
  if (panel) return { mode: "panel", panel: panel[1] };
  const edit = /^\[edit:(\w+)\]$/.exec(String(tap || "").trim());
  if (edit && CK_EDIT_OPS.some(([op]) => op === edit[1])) {
    return { mode: "op", op: edit[1] };
  }
  const m = /^\[([a-z0-9+]+)\]$/.exec(String(tap || "").trim().toLowerCase());
  if (m) {
    const parts = m[1].split("+");
    if (parts.length === 1 && CK_KEY_NAME[parts[0]]) {
      return { mode: "single", single: parts[0] };
    }
    const key = parts[parts.length - 1];
    const mods = parts.slice(0, -1);
    const modNames = ["ctrl", "alt", "shift", "win"];
    if (CK_KEY_NAME[key] && mods.every((x) => modNames.includes(x))) {
      return { mode: "combo", comboKey: key, mods: new Set(mods) };
    }
  }
  if (!String(tap || "").includes("[")) return { mode: "text", text: tap || "" };
  return { mode: "advanced", dsl: tap || "" };
}
__name(ckTapParse, "ckTapParse");
function ckTapFromDraft(d) {
  if (d.mode === "text") return d.text || "";
  if (d.mode === "open") {
    const uri = (d.open || "").trim();
    return uri ? "[open:" + uri + "]" : "";
  }
  if (d.mode === "setting") {
    const id = (d.setting || "").trim();
    return id ? "[setting:" + id + "]" : "";
  }
  if (d.mode === "panel") return "[panel:" + (d.panel || "clipboard") + "]";
  if (d.mode === "op") return "[edit:" + (d.op || "copy") + "]";
  if (d.mode === "single") return d.single ? "[" + d.single + "]" : "";
  if (d.mode === "combo") {
    const mods = CK_MODS.filter(([name]) => d.mods.has(name)).map(([name]) => name);
    return d.comboKey ? "[" + mods.concat(d.comboKey).join("+") + "]" : "";
  }
  return d.dsl || "";
}
__name(ckTapFromDraft, "ckTapFromDraft");
function ckLoad() {
  let rows = null;
  try {
    const parsed = JSON.parse($("customJson").value || "null");
    if (parsed && parsed.version === 1 && Array.isArray(parsed.rows)) rows = parsed.rows;
    ckCommonKeys = parsed && parsed.commonKeys ? JSON.parse(JSON.stringify(parsed.commonKeys)) : {};
    ckLangKeys = parsed && parsed.langKeys && typeof parsed.langKeys === "object" && !Array.isArray(parsed.langKeys) ? parsed.langKeys : {};
    ckStrips = {
      t9: parsed && Array.isArray(parsed.t9Strip) ? parsed.t9Strip.slice() : null,
      stroke: parsed && Array.isArray(parsed.strokeStrip) ? parsed.strokeStrip.slice() : null,
      ink: parsed && Array.isArray(parsed.inkStrip) ? parsed.inkStrip.slice() : null,
      numpad: parsed && Array.isArray(parsed.numpadStrip) ? parsed.numpadStrip.slice() : null
    };
  } catch (_) {
  }
  if (!rows) rows = JSON.parse(CK_TEMPLATE).rows;
  ckRows = [0, 1, 2].map((i) => Array.isArray(rows[i]) ? rows[i].slice() : []);
  ckSymbolRows = ckRows;
  ckRowsTarget = "custom";
  ckJsonProjected = $("customJson").value;
}
__name(ckLoad, "ckLoad");
const CK_TEMPLATE = JSON.stringify({
  version: 1,
  rows: [
    [
      { t: "\u8C22\u8C22", tap: "\u8C22\u8C22", note: "\u70B9\u51FB\u76F4\u63A5\u4E0A\u5C4F\uFF0C\u53EF\u6539\u6210\u81EA\u5DF1\u7684\u9AD8\u9891\u7528\u8BED" },
      { t: "\u597D\u7684", tap: "\u597D\u7684" },
      { t: "\u6536\u5230", tap: "\u6536\u5230" },
      { t: "\u8F9B\u82E6\u4E86", tap: "\u8F9B\u82E6\u4E86" },
      { t: "\u4E0D\u5BA2\u6C14", tap: "\u4E0D\u5BA2\u6C14" },
      { t: "\u6CA1\u95EE\u9898", tap: "\u6CA1\u95EE\u9898" }
    ],
    [
      { t: "\u64A4\u9500", tap: "[ctrl+z]" },
      { t: "\u590D\u5236", tap: "[ctrl+c]" },
      { t: "\u526A\u5207", tap: "[ctrl+x]" },
      { t: "\u7C98\u8D34", tap: "[ctrl+v]" },
      { t: "\u5168\u9009", tap: "[ctrl+a]" },
      { t: "\u4FDD\u5B58", tap: "[ctrl+s]" },
      { t: "\u6362\u884C", tap: "[enter]" }
    ],
    [
      { t: "\u626B\u4E00\u626B", tap: "[open:alipays://platformapi/startapp?saId=10000007]", color: "blue", note: "\u6253\u5F00\u652F\u4ED8\u5B9D\u626B\u4E00\u626B\uFF08\u9700\u5DF2\u5B89\u88C5\uFF09", align: "right" },
      { t: "\u6536\u4ED8\u6B3E", tap: "[open:alipays://platformapi/startapp?saId=20000056]", color: "green", note: "\u6253\u5F00\u652F\u4ED8\u5B9D\u6536\u4ED8\u6B3E\uFF08\u9700\u5DF2\u5B89\u88C5\uFF09" },
      { t: "\u7FFB\u8BD1", tap: "[open:https://fanyi.baidu.com]", note: "\u6253\u5F00\u767E\u5EA6\u7FFB\u8BD1\u7F51\u9875" },
      { t: "\u90AE\u7BB1", tap: "me@example.com", span: 2, note: "\u6539\u6210\u4F60\u81EA\u5DF1\u7684\u90AE\u7BB1" },
      { t: "\u232B", tap: "[backspace]", note: "\u9000\u683C\uFF0C\u957F\u6309\u8FDE\u5220" }
    ]
  ]
}, null, 2);
function ckEnter() {
  if (!ckRows) ckLoad();
  ckSel = null;
  ckEditMode = false;
  document.getElementById("ckEditBar").hidden = true;
  ckCloseModal();
  ckRenderRows();
}
__name(ckEnter, "ckEnter");
const CK_ALIGNS = ["left", "center", "right"];
function ckRowAlign(row) {
  const hit = (row || []).map((c) => c && c.align).find((a) => CK_ALIGNS.includes(a));
  return hit || "left";
}
__name(ckRowAlign, "ckRowAlign");
function ckSetRowAlign(r, align) {
  const row = ckRows[r] || [];
  row.forEach((c) => {
    delete c.align;
  });
  if (align !== "left" && row[0]) row[0].align = align;
}
__name(ckSetRowAlign, "ckSetRowAlign");
function ckKeepRowAlign(r, removed) {
  const row = ckRows[r] || [];
  if (!CK_ALIGNS.includes(removed && removed.align)) return;
  if (!row.some((c) => c !== removed && c.align === removed.align) && row.length > 1) {
    row.find((c) => c !== removed).align = removed.align;
  }
}
__name(ckKeepRowAlign, "ckKeepRowAlign");
function ckFitStrip(strip, minPct) {
  strip.style.fontSize = "";
  const avail = strip.clientWidth;
  if (!avail) return;
  strip.classList.add("ck-fitting");
  for (let round = 0; round < 3 && strip.scrollWidth > avail; round++) {
    const cur2 = parseInt(strip.style.fontSize, 10) || 100;
    const pct = Math.round(cur2 * avail / strip.scrollWidth);
    const clamped = Math.max(minPct, Math.min(pct, cur2));
    strip.style.fontSize = clamped + "%";
    if (clamped <= minPct) break;
  }
  let cur = parseInt(strip.style.fontSize, 10) || 100;
  while (strip.scrollWidth > avail && cur > minPct) {
    cur = Math.max(minPct, cur - 1);
    strip.style.fontSize = cur + "%";
  }
  strip.classList.remove("ck-fitting");
}
__name(ckFitStrip, "ckFitStrip");
function ckRenderRows(skipFit) {
  const host = $("ckRowList");
  const fontSizes = skipFit ? [...host.querySelectorAll(".ck-row-strip")].map((strip) => strip.style.fontSize) : [];
  host.textContent = "";
  const bar = document.getElementById("ckEditBar");
  if (bar) bar.hidden = !ckEditMode;
  const fitted = [];
  ckRows.forEach((row, r) => {
    const line = document.createElement("div");
    line.className = "ck-row-line";
    const head = document.createElement("div");
    head.className = "ck-row-head";
    const label = document.createElement("span");
    label.textContent = t("ck.row", { n: r + 1 });
    head.append(label);
    if (row.length) {
      const seg = document.createElement("div");
      seg.className = "ck-align";
      seg.setAttribute("aria-label", t("ck.align.aria"));
      const cur = ckRowAlign(row);
      for (const a of CK_ALIGNS) {
        const b = document.createElement("button");
        b.type = "button";
        b.className = "ck-align-btn" + (cur === a ? " on" : "");
        b.textContent = t("ck.align." + a);
        b.addEventListener("click", () => {
          ckSetRowAlign(r, a);
          ckRenderRows();
          ckMarkDirty(true);
        });
        seg.append(b);
      }
      head.append(seg);
    }
    const add = document.createElement("button");
    add.type = "button";
    add.className = "ck-chip ck-add-chip ck-head-add";
    add.textContent = t("ck.add");
    add.setAttribute("aria-label", t("ck.add.aria", { n: r + 1 }));
    add.addEventListener("click", () => ckOpenNew(r));
    head.append(add);
    if (ckRowsTarget !== "custom") {
      const remove = document.createElement("button");
      remove.type = "button";
      remove.className = "ck-chip ck-head-delete";
      remove.textContent = t("ck.common.deleteRow");
      remove.setAttribute("aria-label", t("ck.common.deleteRowAria", { n: r + 1 }));
      remove.addEventListener("click", () => ckConfirmDeleteRow(row));
      head.append(remove);
    }
    line.append(head);
    const strip = document.createElement("div");
    strip.className = "ck-chips ck-row-strip";
    if (skipFit) strip.style.fontSize = fontSizes[r] || "";
    const align = ckRowAlign(row);
    if (row.length && align !== "left") strip.dataset.align = align;
    if (!row.length) {
      const none = document.createElement("span");
      none.className = "ck-none";
      none.textContent = t("ck.none");
      strip.append(none);
    }
    strip.dataset.ckRow = String(r);
    row.forEach((cell, c) => {
      const held = ckDrag && ckDrag.cell === cell && ckDrag.chip;
      const chip = held || document.createElement("button");
      chip.type = "button";
      const hueM = /^h(\d{1,3})(?:s(\d{1,3}))?$/.exec(cell.color || "");
      const hexM = /^#[0-9a-fA-F]{6}$/.test(cell.color || "");
      const styled = hueM || hexM;
      chip.className = "ck-chip" + (!styled && cell.color ? " ck-" + cell.color : "");
      if (cell.span === 2 || cell.span === 3) chip.dataset.span = String(cell.span);
      if (styled) {
        if (hexM) {
          chip.style.background = cell.color;
          chip.style.borderColor = cell.color;
          chip.style.color = feelInkOn(cell.color);
        } else {
          const s = hueM[2] != null ? hueM[2] : 65;
          chip.style.background = "hsl(" + hueM[1] + ", " + s + "%, 45%)";
          chip.style.borderColor = "hsl(" + hueM[1] + ", " + s + "%, 35%)";
        }
        chip.style.color = "#fff";
      }
      chip.textContent = cell.tap === "[backspace]" || cell.tap === "[bs]" ? "\u232B" : cell.t;
      if (ckEditMode) {
        const x = document.createElement("span");
        x.className = "ck-x";
        x.textContent = "\xD7";
        x.addEventListener("click", (event) => {
          event.stopPropagation();
          ckConfirmDelete(cell);
        });
        chip.append(x);
      } else {
        if (!held) chip.addEventListener("click", () => {
          if (!ckEditMode) ckOpenChip(r, c);
        });
      }
      if (!held) ckBindChipTouch(chip);
      strip.append(chip);
    });
    line.append(strip);
    host.append(line);
    fitted.push(strip);
  });
  if (!skipFit) fitted.forEach((s) => ckFitStrip(s, 55));
  $("ckCommonAddRow").disabled = ckRows.length >= 12;
}
__name(ckRenderRows, "ckRenderRows");
let ckEditMode = false;
let ckPendingDelete = null;
let ckPendingDeleteRow = null;
function ckDeleteRow(row) {
  const index = ckRows.indexOf(row);
  if (index < 0) return;
  ckEndDragSession();
  ckRows.splice(index, 1);
  ckRenderRows();
  ckMarkDirty(true);
}
__name(ckDeleteRow, "ckDeleteRow");
function ckConfirmDeleteRow(row) {
  if (ckRowsTarget === "custom") return;
  if (!row.length) {
    ckDeleteRow(row);
    return;
  }
  ckPendingDelete = null;
  ckPendingDeleteRow = { rows: ckRows, row };
  $("ckDelTitle").dataset.i18n = "ck.common.deleteRowTitle";
  $("ckDelTitle").textContent = t("ck.common.deleteRowTitle");
  $("ckDelText").textContent = t("ck.common.deleteRowConfirm", {
    n: ckRows.indexOf(row) + 1,
    count: row.length
  });
  $("ckDelModal").hidden = false;
}
__name(ckConfirmDeleteRow, "ckConfirmDeleteRow");
function ckConfirmDelete(cell) {
  ckPendingDeleteRow = null;
  ckPendingDelete = cell;
  $("ckDelTitle").dataset.i18n = "ck.del.title";
  $("ckDelTitle").textContent = t("ck.del.title");
  const modal = document.getElementById("ckDelModal");
  const label = cell.t || (cell.tap === "[backspace]" || cell.tap === "[bs]" ? "\u232B" : "");
  document.getElementById("ckDelText").textContent = t("ck.del.confirm", { t: label });
  modal.hidden = false;
}
__name(ckConfirmDelete, "ckConfirmDelete");
let ckDrag = null;
let ckDragHandlers = null;
function ckUnbindDrag() {
  if (!ckDragHandlers) return;
  ckDragHandlers.target.removeEventListener("touchmove", ckDragHandlers.move);
  ckDragHandlers.target.removeEventListener("touchend", ckDragHandlers.end);
  ckDragHandlers.target.removeEventListener("touchcancel", ckDragHandlers.end);
  ckDragHandlers = null;
}
__name(ckUnbindDrag, "ckUnbindDrag");
function ckEndDragSession() {
  ckUnbindDrag();
  const dragging = document.querySelector(".ck-dragging");
  if (dragging) dragging.classList.remove("ck-dragging");
  if (ckDrag && ckDrag.ghost) {
    ckDrag.ghost.remove();
    ckDrag.ghost = null;
  }
  ckDrag = null;
}
__name(ckEndDragSession, "ckEndDragSession");
function ckEnterEditMode(firstChip) {
  ckEditMode = true;
  document.getElementById("ckEditBar").hidden = false;
  document.body.classList.add("ck-editing");
  let anchor = null;
  if (firstChip && firstChip.parentElement && firstChip.parentElement.dataset && firstChip.parentElement.dataset.ckRow != null) {
    anchor = {
      r: Number(firstChip.parentElement.dataset.ckRow),
      c: [...firstChip.parentElement.children].indexOf(firstChip)
    };
  }
  if (anchor && ckDrag) ckDrag.cell = ckRows[anchor.r][anchor.c];
  ckRenderRows();
  ckReportState();
  let chip = firstChip;
  if (anchor && ckRows[anchor.r] && ckRows[anchor.r][anchor.c] != null) {
    const st = [...document.querySelectorAll("#ckRowList .ck-chips[data-ck-row]")].find((s) => Number(s.dataset.ckRow) === anchor.r);
    chip = st && [...st.children][anchor.c] || chip;
  }
  if (chip) ckBindDrag(chip);
}
__name(ckEnterEditMode, "ckEnterEditMode");
function ckExitEditMode() {
  ckEditMode = false;
  document.getElementById("ckEditBar").hidden = true;
  document.body.classList.remove("ck-editing");
  ckRenderRows();
  ckReportState();
}
__name(ckExitEditMode, "ckExitEditMode");
function ckBindChipTouch(chip) {
  chip.addEventListener("contextmenu", (event) => event.preventDefault());
  chip.addEventListener("touchstart", (event) => {
    if (event.target && event.target.closest && event.target.closest(".ck-x")) return;
    if (!ckRows) return;
    if (ckDrag) ckEndDragSession();
    const t2 = event.touches[0];
    if (ckEditMode) {
      ckDrag = {
        timer: null,
        dragging: false,
        startX: t2.clientX,
        startY: t2.clientY,
        chip
      };
      ckBindDrag(chip);
      return;
    }
    ckDrag = {
      timer: null,
      dragging: false,
      startX: t2.clientX,
      startY: t2.clientY,
      chip
    };
    ckDrag.timer = setTimeout(() => {
      ckEnterEditMode(ckDrag.chip);
    }, 350);
  }, { passive: true });
  chip.addEventListener("touchmove", (event) => {
    if (!ckDrag) return;
    const t2 = event.touches[0];
    if (!ckDrag.dragging && !ckEditMode && Math.hypot(t2.clientX - ckDrag.startX, t2.clientY - ckDrag.startY) > 10) {
      clearTimeout(ckDrag.timer);
    }
  }, { passive: true });
  chip.addEventListener("touchend", () => {
    if (ckDrag && !ckDrag.dragging) clearTimeout(ckDrag.timer);
  }, { passive: true });
}
__name(ckBindChipTouch, "ckBindChipTouch");
function ckBindDrag(chip) {
  ckUnbindDrag();
  const strip = chip.parentElement;
  if (!strip) return;
  const fromR = Number(strip.dataset.ckRow);
  const fromC = [...strip.children].indexOf(chip);
  const cell = ckRows[fromR] && ckRows[fromR][fromC];
  if (!cell) return;
  let lastX = 0;
  let lastY = 0;
  let rafPending = false;
  const handlers = { target: null, move: null, end: null };
  if (!ckDrag) ckDrag = { timer: null, dragging: false, chip };
  ckDrag.cell = cell;
  ckDrag.chip = chip;
  if (!ckDrag.ghost) {
    const rect = chip.getBoundingClientRect();
    const fontSize = getComputedStyle(chip).fontSize;
    if (!Number.isFinite(ckDrag.startX) || !Number.isFinite(ckDrag.startY)) {
      ckDrag.startX = rect.left + rect.width / 2;
      ckDrag.startY = rect.top + rect.height / 2;
    }
    const ghost = document.createElement("div");
    ghost.className = "ck-ghost";
    ghost.textContent = cell.tap === "[backspace]" || cell.tap === "[bs]" ? "\u232B" : cell.t;
    const ghHue = /^h(\d{1,3})(?:s(\d{1,3}))?$/.exec(cell.color || "");
    const ghHex = /^#[0-9a-fA-F]{6}$/.test(cell.color || "");
    if (!ghHue && !ghHex && cell.color) ghost.classList.add("ck-" + cell.color);
    else if (ghHue || ghHex) {
      if (ghHex) {
        ghost.style.background = cell.color;
        ghost.style.borderColor = cell.color;
        ghost.style.color = feelInkOn(cell.color);
      } else {
        const s = ghHue[2] != null ? ghHue[2] : 65;
        ghost.style.background = "hsl(" + ghHue[1] + ", " + s + "%, 45%)";
        ghost.style.borderColor = "hsl(" + ghHue[1] + ", " + s + "%, 35%)";
      }
      ghost.style.color = "#fff";
    }
    if (cell.span === 2 || cell.span === 3) ghost.style.minWidth = rect.width + "px";
    ghost.style.width = rect.width + "px";
    ghost.style.height = rect.height + "px";
    ghost.style.fontSize = fontSize;
    ckDrag.ghost = ghost;
    ckDrag.grabX = ckDrag.startX - rect.left;
    ckDrag.grabY = ckDrag.startY - rect.top;
    document.body.append(ghost);
    ghost.style.left = ckDrag.startX - ckDrag.grabX + "px";
    ghost.style.top = ckDrag.startY - ckDrag.grabY + "px";
    ghost.style.transform = "translate(0px,0px) scale(1.06)";
  }
  chip.classList.add("ck-dragging");
  const onMove = /* @__PURE__ */ __name((event) => {
    if (!ckEditMode) {
      onEnd();
      return;
    }
    const t2 = event.touches[0];
    ckDrag.dragging = true;
    if (ckDrag.ghost) {
      const dx = t2.clientX - ckDrag.startX;
      const dy = t2.clientY - ckDrag.startY;
      ckDrag.ghost.style.transform = "translate(" + dx + "px," + dy + "px) scale(1.06)";
    }
    if (event.cancelable) event.preventDefault();
    lastX = t2.clientX;
    lastY = t2.clientY;
    if (!rafPending) {
      rafPending = true;
      requestAnimationFrame(() => {
        rafPending = false;
        if (ckDragHandlers !== handlers) return;
        reorder(lastX, lastY);
      });
    }
  }, "onMove");
  const reorder = /* @__PURE__ */ __name((x, y) => {
    const strips = [...document.querySelectorAll("#ckRowList .ck-chips[data-ck-row]")];
    let toR = fromR;
    for (const st of strips) {
      const rect = st.getBoundingClientRect();
      if (y >= rect.top && y <= rect.bottom) {
        toR = Number(st.dataset.ckRow);
        break;
      }
    }
    const target = strips.find((st) => Number(st.dataset.ckRow) === toR);
    if (!target) return;
    let toC = ckRows[toR].length;
    [...target.children].forEach((el, i) => {
      if (el === chip) return;
      const rect = el.getBoundingClientRect();
      if (x < rect.left + rect.width / 2) {
        toC = Math.min(toC, i);
      }
    });
    if (toR === fromR && toC > fromC) toC -= 1;
    if (toR === fromR && toC === fromC) return;
    ckKeepRowAlign(fromR, cell);
    ckRows[fromR].splice(fromC, 1);
    ckRows[toR].splice(toC, 0, cell);
    ckMarkDirty(true);
    ckRenderRows(true);
    const stripNow = [...document.querySelectorAll("#ckRowList .ck-chips[data-ck-row]")].find((st) => Number(st.dataset.ckRow) === toR);
    const chipNow = stripNow && [...stripNow.children][toC];
    if (chipNow) ckBindDrag(chipNow);
  }, "reorder");
  const onEnd = /* @__PURE__ */ __name(() => {
    ckEndDragSession();
    ckRenderRows();
  }, "onEnd");
  handlers.move = onMove;
  handlers.end = onEnd;
  handlers.target = ckDrag.chip;
  handlers.target.addEventListener("touchmove", onMove, { passive: false });
  handlers.target.addEventListener("touchend", onEnd, { passive: true });
  handlers.target.addEventListener("touchcancel", onEnd, { passive: true });
  ckDragHandlers = handlers;
}
__name(ckBindDrag, "ckBindDrag");
function ckOpenChip(r, c) {
  const cell = ckRows[r][c];
  ckEditorTarget = "cell";
  ckSel = { r, c, isNew: false };
  ckDraft = {
    t: cell.t,
    text: "",
    single: "esc",
    comboKey: "s",
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    setting: "",
    panel: "clipboard",
    dsl: "",
    ...ckTapParse(cell.tap),
    color: cell.color || "",
    note: cell.note || "",
    span: cell.span === 2 || cell.span === 3 ? cell.span : 0
  };
  ckBuildForm();
  ckOpenModal(false);
}
__name(ckOpenChip, "ckOpenChip");
function ckOpenNew(r) {
  if (ckRowsTarget !== "custom" && ckRows.reduce((sum, row) => sum + row.length, 0) >= 240) {
    setNote("ckSaveNote", t("ck.common.limit"));
    return;
  }
  ckEditorTarget = "cell";
  ckSel = { r, c: ckRows[r].length, isNew: true };
  ckDraft = {
    t: "",
    mode: "single",
    single: "esc",
    text: "",
    comboKey: "s",
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    open: "",
    setting: "",
    panel: "clipboard",
    dsl: "",
    color: "",
    note: "",
    span: 0
  };
  ckBuildForm();
  ckOpenModal(true);
}
__name(ckOpenNew, "ckOpenNew");
function ckLangSlotParse(tap) {
  if (tap === void 0 || tap === null) return { mode: "def" };
  if (tap === "") return { mode: "none" };
  const parsed = ckTapParse(tap);
  return { ...parsed, dsl: tap };
}
__name(ckLangSlotParse, "ckLangSlotParse");
function ckBuildLangKeyForm(body, d) {
  const isPunct = d.langKey === ".";
  const altUpLinked = /* @__PURE__ */ __name(() => d.up.mode === "text" && d.up.text === (d.alt || ""), "altUpLinked");
  const lock = document.createElement("div");
  lock.className = "ck-row2 ck-row2-bare";
  lock.innerHTML = '<div class="ck-lang-lock"><span class="ck-lang-k">' + (isPunct ? "\uFF0C" : d.langKey.toUpperCase()) + "</span><span>" + t(isPunct ? "ck.lang.lockPunct" : "ck.lang.lock").replace("{0}", d.langKey) + "</span></div>";
  body.append(lock);
  if (!isPunct) {
    const alt = document.createElement("input");
    alt.className = "ck-input";
    alt.value = d.alt || "";
    const defAlt = ckLangDefaultAlt(d.langLay, d.langKey);
    alt.placeholder = t("ck.lang.altPlaceholder").replace("{0}", defAlt);
    alt.maxLength = 3;
    alt.addEventListener("input", () => {
      const wasLinked = altUpLinked();
      d.alt = alt.value.trim();
      if (!wasLinked) return;
      d.up.text = d.alt;
      const upSec = body.querySelector(".ck-lang-sec");
      const upText = upSec && upSec.querySelector("input.ck-input");
      if (upText) upText.value = d.alt;
      const upCur = upSec && upSec.querySelector(".ck-lang-sec-cur");
      if (upCur) {
        upCur.textContent = d.alt;
        upCur.classList.add("set");
      }
    });
    body.append(ckField(t("ck.lang.alt"), alt));
    const altUp = document.createElement("input");
    altUp.type = "checkbox";
    altUp.className = "ck-check";
    altUp.checked = altUpLinked();
    altUp.addEventListener("change", () => {
      d.up = altUp.checked ? { mode: "text", text: d.alt || "" } : { mode: "def" };
      ckBuildForm();
    });
    body.append(ckField(t("ck.lang.altAsUp"), altUp, "ck-hint-option"));
  }
  for (const [slot, labelKey] of [["up", "ck.lang.slotUp"], ["down", "ck.lang.slotDown"]]) {
    const { sec, refreshCur } = ckLangSlotSection(d, slot, labelKey);
    body.append(sec);
    if (slot === "up" && !isPunct && d.up.mode === "text") {
      const upText = document.getElementById("ckText");
      if (upText) upText.addEventListener("input", () => {
        const cb = [...body.querySelectorAll("input")].find((el) => el.type === "checkbox");
        if (cb) cb.checked = altUpLinked();
        refreshCur();
      });
    }
  }
}
__name(ckBuildLangKeyForm, "ckBuildLangKeyForm");
function ckValidateLangSlots(d, slots) {
  for (const slot of slots) {
    const s = d[slot] || {};
    if (s.mode === "open") {
      const uri = (s.open || "").trim();
      const ok = /^(https?:\/\/|[a-z][a-z0-9+.\-]*:)/i.test(uri) && !/[\s\[\]]/.test(uri) && !/^(intent|javascript|file|content|about|data|android-app|blob):/i.test(uri);
      if (!ok) return t("ck.err.open");
    }
    if (s.mode === "setting") {
      const id = (s.setting || "").trim();
      if (!/^[\w-]{1,64}$/.test(id) || !document.getElementById(id)) {
        return t("ck.err.setting");
      }
    }
  }
  return null;
}
__name(ckValidateLangSlots, "ckValidateLangSlots");
function ckLangSlotDefText(d, slot) {
  if (d.langLay === "t9") {
    if (slot === "tap") return t("ck.lang.t9DefTap");
    if (d.langKey === "1") {
      return t(slot === "up" ? "ck.lang.t9Def1Up" : "ck.lang.t9Def1Down");
    }
    return t(slot === "up" ? "ck.lang.t9DefUp" : "ck.lang.t9DefDown").replace("{0}", d.langKey);
  }
  return t(slot === "up" ? "ck.lang.defUp" : "ck.lang.defDown").replace("{0}", d.langKey.toUpperCase());
}
__name(ckLangSlotDefText, "ckLangSlotDefText");
function ckLangSlotSection(d, slot, labelKey) {
  const sec = document.createElement("div");
  sec.className = "ck-lang-sec";
  const head = document.createElement("div");
  head.className = "ck-lang-sec-t";
  const title = document.createElement("span");
  title.textContent = t(labelKey);
  const cur = document.createElement("span");
  cur.className = "ck-lang-sec-cur";
  const defText = ckLangSlotDefText(d, slot);
  const refreshCur = /* @__PURE__ */ __name(() => {
    const m = d[slot].mode;
    cur.textContent = m === "none" ? t("ck.f.mode.none") : m === "def" ? defText : ckTapFromDraft(d[slot]);
    cur.classList.toggle("set", m !== "def");
  }, "refreshCur");
  head.append(title, cur);
  sec.append(head);
  const modeList = [
    ["def", "ck.f.mode.def"],
    ["none", "ck.f.mode.none"],
    ...CK_MODES
  ];
  const modeSel = document.createElement("select");
  modeSel.className = "ck-input";
  modeList.forEach(([value, labelKey2]) => {
    const opt = document.createElement("option");
    opt.value = value;
    opt.textContent = t(labelKey2);
    modeSel.append(opt);
  });
  modeSel.value = modeList.some(([v]) => v === d[slot].mode) ? d[slot].mode : "def";
  modeSel.addEventListener("change", () => {
    const m = modeSel.value;
    d[slot] = m === "def" ? { mode: "def" } : m === "none" ? { mode: "none" } : { mode: m, ...m === "op" ? { op: "copy" } : m === "panel" ? { panel: "clipboard" } : m === "single" ? { single: "esc" } : m === "combo" ? { comboKey: "s", mods: /* @__PURE__ */ new Set(["ctrl"]) } : m === "text" ? { text: "" } : m === "open" ? { open: "" } : m === "setting" ? { setting: "" } : m === "advanced" ? { dsl: "" } : {} };
    ckBuildForm();
  });
  sec.append(ckField(t("ck.f.kind"), modeSel));
  if (d[slot].mode !== "def" && d[slot].mode !== "none") {
    const holder = document.createElement("div");
    sec.append(holder);
    ckBuildAction(holder, d[slot]);
  }
  refreshCur();
  return { sec, refreshCur };
}
__name(ckLangSlotSection, "ckLangSlotSection");
function openLangKeyEditor(lay, key) {
  ckEditorTarget = "langkey";
  ckSel = null;
  const table = ckLangKeys[lay] = ckLangKeys[lay] || {};
  const cell = table[key] || {};
  ckDraft = {
    langLay: lay,
    langKey: key,
    alt: cell.alt || "",
    up: ckLangSlotParse(cell.up),
    down: ckLangSlotParse(cell.down),
    t: "",
    text: "",
    single: "esc",
    comboKey: "s",
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    open: "",
    setting: "",
    panel: "clipboard",
    dsl: "",
    color: "",
    note: "",
    span: 0
  };
  ckBuildForm();
  ckOpenModal(false);
  document.getElementById("ckModalTitle").textContent = t("ck.lang.editTitle").replace("{0}", key === "." ? "\uFF0C" : key.toUpperCase());
}
__name(openLangKeyEditor, "openLangKeyEditor");
function openSepKeyEditor(lay) {
  const cell = (ckLangKeys[lay] || {})["'"] || { t: t("ck.lang.shiftKey"), tap: "'" };
  ckEditorTarget = "cell";
  ckSel = { isNew: false, separator: lay };
  ckDraft = {
    t: cell.t,
    note: "",
    color: "",
    span: 0,
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    single: "esc",
    comboKey: "s",
    panel: "numpad",
    ...ckTapParse(cell.tap)
  };
  ckBuildForm();
  ckOpenModal(false);
  $("ckModalTitle").textContent = t("ck.lang.shiftKey");
}
__name(openSepKeyEditor, "openSepKeyEditor");
function openT9KeyEditor(key) {
  ckEditorTarget = "t9key";
  ckSel = null;
  const cell = (ckLangKeys.t9 || {})[key] || {};
  ckDraft = {
    langLay: "t9",
    langKey: key,
    syms: Array.isArray(cell.syms) && cell.syms.length === 2 ? cell.syms.slice() : null,
    extraSyms: Array.isArray(cell.extraSyms) ? cell.extraSyms.join(" ") : "",
    tap: ckLangSlotParse(cell.tap),
    up: ckLangSlotParse(cell.up),
    down: ckLangSlotParse(cell.down),
    t: "",
    text: "",
    single: "esc",
    comboKey: "s",
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    open: "",
    setting: "",
    panel: "clipboard",
    dsl: "",
    color: "",
    note: "",
    span: 0
  };
  ckBuildForm();
  ckOpenModal(false);
  document.getElementById("ckModalTitle").textContent = t("ck.lang.editTitle").replace("{0}", key);
}
__name(openT9KeyEditor, "openT9KeyEditor");
function ckBuildT9KeyForm(body, d) {
  if (d.langKey === "1") {
    const note = document.createElement("div");
    note.className = "ck-row2 ck-row2-bare";
    note.innerHTML = '<div class="ck-lang-lock"><span class="ck-lang-k">1</span><span>' + t("ck.lang.t9OneNote") + "</span></div>";
    body.append(note);
  } else {
    const def = LANG_KB.t9.keySymbols[d.langKey] || ["", ""];
    const cur = d.syms && d.syms.length === 2 ? d.syms : def;
    d.syms = cur.slice();
    const wrap = document.createElement("div");
    wrap.className = "ck-t9-form";
    for (const [idx, labelKey] of [[0, "ck.lang.t9SymL"], [1, "ck.lang.t9SymR"]]) {
      const field = document.createElement("label");
      field.className = "ck-t9-field";
      const cap = document.createElement("span");
      cap.textContent = t(labelKey);
      const input = document.createElement("input");
      input.type = "text";
      input.id = idx === 0 ? "ckT9SymL" : "ckT9SymR";
      input.maxLength = 3;
      input.value = cur[idx] || "";
      input.placeholder = def[idx] || "";
      input.addEventListener("input", () => {
        const l = document.getElementById("ckT9SymL");
        const r = document.getElementById("ckT9SymR");
        d.syms = [l ? l.value : "", r ? r.value : ""];
      });
      field.append(cap, input);
      wrap.append(field);
    }
    body.append(wrap);
    const extra = document.createElement("input");
    extra.id = "ckT9ExtraSyms";
    extra.type = "text";
    extra.value = d.extraSyms || "";
    extra.placeholder = t("experience.extraSymsHint");
    extra.addEventListener("input", () => {
      d.extraSyms = extra.value;
    });
    body.append(ckField(t("experience.extraSyms"), extra));
    const extraHint = document.createElement("p");
    extraHint.className = "hint";
    extraHint.textContent = t("experience.extraSymsHint");
    body.append(extraHint);
  }
  const slots = d.langKey === "1" ? [["tap", "ck.lang.slotTap"], ["up", "ck.lang.slotUp"], ["down", "ck.lang.slotDown"]] : [["up", "ck.lang.slotUp"], ["down", "ck.lang.slotDown"]];
  for (const [slot, labelKey] of slots) {
    body.append(ckLangSlotSection(d, slot, labelKey).sec);
  }
}
__name(ckBuildT9KeyForm, "ckBuildT9KeyForm");
function openSpaceHoldEditor() {
  ckEditorTarget = "space";
  ckSel = null;
  const parsed = spaceHoldRaw === "voice" || spaceHoldRaw === "none" ? { mode: spaceHoldRaw } : ckTapParse(spaceHoldRaw);
  ckDraft = {
    t: "",
    text: "",
    single: "esc",
    comboKey: "s",
    mods: /* @__PURE__ */ new Set(["ctrl"]),
    open: "",
    setting: "",
    panel: "clipboard",
    dsl: "",
    color: "",
    note: "",
    span: 0,
    spaceFace: spaceHoldTextRaw,
    ...parsed
  };
  ckBuildForm();
  ckOpenModal(true);
}
__name(openSpaceHoldEditor, "openSpaceHoldEditor");
function renderSpaceHold(state) {
  spaceHoldTextRaw = typeof state.spaceHoldText === "string" ? state.spaceHoldText : "";
  const raw = typeof state.spaceHoldTap === "string" && state.spaceHoldTap ? state.spaceHoldTap : state.voiceOnSpace === false ? "none" : "voice";
  spaceHoldRaw = raw === "voice" || raw === "none" ? raw : raw.startsWith("dsl:") ? raw.slice(4) : "voice";
  const el = document.getElementById("spaceHoldSummary");
  if (el) el.textContent = spaceHoldSummary(spaceHoldRaw);
}
__name(renderSpaceHold, "renderSpaceHold");
function spaceHoldSummary(raw) {
  if (raw === "voice") return t("voice.hold.voice");
  if (raw === "none") return t("voice.hold.none");
  const parsed = ckTapParse(raw);
  if (parsed.mode === "panel") {
    const labels = Object.fromEntries(CK_PANEL_TARGETS);
    return t(labels[parsed.panel] || "ck.f.mode.panel");
  }
  const keys = {
    text: "ck.f.mode.text",
    single: "ck.f.mode.single",
    combo: "ck.f.mode.combo",
    open: "ck.f.mode.open",
    setting: "ck.f.mode.setting",
    advanced: "ck.f.mode.advanced"
  };
  const key = keys[parsed.mode] || "ck.f.mode.advanced";
  const preview = [...String(raw)].length > 16 ? [...String(raw)].slice(0, 15).join("") + "\u2026" : String(raw);
  return t(key) + " \xB7 " + preview;
}
__name(spaceHoldSummary, "spaceHoldSummary");
function ckField(labelText, control, cls) {
  const wrap = document.createElement("label");
  wrap.className = "ck-row2" + (cls ? " " + cls : "");
  if (labelText != null) {
    const span = document.createElement("span");
    span.className = "ck-row2-label";
    span.textContent = labelText;
    wrap.append(span);
  } else {
    wrap.classList.add("ck-row2-bare");
  }
  control.classList.add("ck-row2-ctl");
  wrap.append(control);
  return wrap;
}
__name(ckField, "ckField");
function ckSegment(options, value, onPick) {
  const row = document.createElement("div");
  row.className = "ck-seg";
  options.forEach(([v, label, cls]) => {
    const b = document.createElement("button");
    b.type = "button";
    b.className = "ck-seg-btn" + (cls ? " " + cls : "") + (v === value ? " selected" : "");
    b.textContent = label;
    b.addEventListener("click", () => onPick(v));
    row.append(b);
  });
  return row;
}
__name(ckSegment, "ckSegment");
function ckBuildForm() {
  const body = $("ckEditBody");
  body.textContent = "";
  const d = ckDraft;
  if (ckSel && ckSel.isNew && ckEditorTarget === "cell") {
    const common = document.createElement("div");
    common.className = "ck-common";
    const toggle = document.createElement("button");
    toggle.type = "button";
    toggle.className = "ck-common-toggle";
    toggle.textContent = t("ck.common") + " \u25BE";
    const list = document.createElement("div");
    list.className = "ck-chips ck-common-list";
    list.hidden = true;
    CK_QUICK.forEach((item) => {
      const chip = document.createElement("button");
      chip.type = "button";
      chip.className = "ck-chip ck-common-chip" + (item.color ? " ck-" + item.color : "");
      chip.textContent = item.t;
      chip.title = item.note || item.tap;
      chip.addEventListener("click", () => {
        ckDraft.t = item.t;
        ckDraft.note = item.note || "";
        ckDraft.color = item.color || "";
        ckDraft.span = item.span === 2 || item.span === 3 ? item.span : 0;
        Object.assign(ckDraft, ckTapParse(item.tap));
        ckBuildForm();
      });
      list.append(chip);
    });
    toggle.addEventListener("click", () => {
      list.hidden = !list.hidden;
      toggle.textContent = t("ck.common") + (list.hidden ? " \u25BE" : " \u25B4");
    });
    common.append(toggle, list);
    body.append(common);
  }
  if (ckEditorTarget === "langkey") {
    ckBuildLangKeyForm(body, d);
    return;
  }
  if (ckEditorTarget === "t9key") {
    ckBuildT9KeyForm(body, d);
    return;
  }
  if (ckEditorTarget === "cell") {
    const tInput = document.createElement("input");
    tInput.id = "ckT";
    tInput.className = "ck-input";
    tInput.value = d.t;
    tInput.placeholder = t("ck.f.t.hint");
    tInput.addEventListener("input", () => {
      d.t = tInput.value;
    });
    body.append(ckField(t("ck.f.t"), tInput));
  }
  const modeList = ckEditorTarget === "space" ? [["voice", "voice.hold.voice"], ["none", "voice.hold.none"], ...CK_MODES] : CK_MODES;
  const modeSel = document.createElement("select");
  modeSel.id = "ckMode";
  modeSel.className = "ck-input";
  modeList.forEach(([value, labelKey]) => {
    const opt = document.createElement("option");
    opt.value = value;
    opt.textContent = t(labelKey);
    modeSel.append(opt);
  });
  modeSel.value = modeList.some(([value]) => value === d.mode) ? d.mode : modeList[0][0];
  modeSel.addEventListener("change", () => {
    d.mode = modeSel.value;
    ckBuildForm();
  });
  body.append(ckField(t("ck.f.kind"), modeSel));
  const holder = document.createElement("div");
  holder.id = "ckActionHolder";
  body.append(holder);
  ckBuildAction(holder);
  if (ckSel && ckSel.separator) {
    const separatorLay = ckSel.separator;
    const reset = document.createElement("button");
    reset.type = "button";
    reset.className = "btn";
    reset.textContent = t("experience.sepReset");
    reset.addEventListener("click", () => {
      delete (ckLangKeys[separatorLay] || {})["'"];
      ckCloseModal();
      renderLangKb(separatorLay);
      ckMarkDirty(true);
    });
    body.append(reset);
    return;
  }
  if (ckEditorTarget !== "cell") {
    const faceRow = document.createElement("div");
    faceRow.id = "ckSpaceFaceRow";
    const faceInput = document.createElement("input");
    faceInput.id = "ckSpaceFace";
    faceInput.className = "ck-input";
    faceInput.value = d.spaceFace || "";
    faceInput.placeholder = t("ck.space.faceHint");
    faceInput.maxLength = 16;
    faceInput.addEventListener("input", () => {
      d.spaceFace = faceInput.value;
    });
    faceRow.append(ckField(t("ck.space.face"), faceInput));
    body.append(faceRow);
    const faceVisible = /* @__PURE__ */ __name(() => {
      faceRow.style.display = d.mode === "voice" ? "none" : "";
    }, "faceVisible");
    faceVisible();
    modeSel.addEventListener("change", faceVisible);
    const noteSkip = document.createElement("p");
    noteSkip.className = "hint";
    noteSkip.textContent = t("ck.space.hint");
    body.append(noteSkip);
    return;
  }
  const HUE_RE = /^h\d{1,3}(?:s\d{1,3})?$/;
  const HEX_RE = /^#[0-9a-fA-F]{6}$/;
  const isCustomHue = HUE_RE.test(d.color || "");
  const isCustomHex = HEX_RE.test(d.color || "");
  const colorSeg = ckSegment(
    [
      ["", t("ck.color.default")],
      ["custom", t("ck.color.custom")],
      ["hex", t("ck.color.hex")]
    ],
    isCustomHex ? "hex" : isCustomHue ? "custom" : "",
    (v) => {
      if (v === "custom") {
        if (!HUE_RE.test(d.color || "")) d.color = "h210s65";
      } else if (v === "hex") {
        if (!HEX_RE.test(d.color || "")) d.color = "#FF8A00";
      } else d.color = "";
      ckBuildForm();
    }
  );
  body.append(ckField(t("ck.f.color"), colorSeg, "ck-row-color"));
  if (isCustomHex) {
    const hexWrap = document.createElement("div");
    hexWrap.className = "hex-wrap";
    const hexSwatch = document.createElement("span");
    hexSwatch.className = "hex-swatch";
    hexSwatch.style.background = d.color;
    const hexInput = document.createElement("input");
    hexInput.type = "text";
    hexInput.className = "hex-input";
    hexInput.value = d.color.toUpperCase();
    hexInput.maxLength = 7;
    hexInput.spellcheck = false;
    hexInput.addEventListener("input", () => {
      const v = hexInput.value.trim();
      if (HEX_RE.test(v)) {
        d.color = v.toUpperCase();
        hexSwatch.style.background = d.color;
      }
    });
    hexWrap.append(hexSwatch, hexInput);
    body.append(ckField(t("ck.color.hexLabel"), hexWrap, "ck-row-hexcolor"));
  }
  if (isCustomHue) {
    const parts = /^h(\d{1,3})(?:s(\d{1,3}))?$/.exec(d.color) || [null, "210", "65"];
    let hueVal = parseInt(parts[1], 10);
    let satVal = parts[2] != null ? parseInt(parts[2], 10) : 65;
    const encode = /* @__PURE__ */ __name(() => {
      d.color = "h" + hueVal + "s" + satVal;
    }, "encode");
    const hueWrap = document.createElement("div");
    hueWrap.className = "ck-hue";
    const hue = document.createElement("input");
    hue.type = "range";
    hue.className = "ck-hue-range";
    hue.min = "0";
    hue.max = "359";
    hue.value = String(hueVal);
    const satWrap = document.createElement("div");
    satWrap.className = "ck-hue";
    const sat = document.createElement("input");
    sat.type = "range";
    sat.className = "ck-sat-range";
    sat.min = "0";
    sat.max = "100";
    sat.value = String(satVal);
    const swatch = document.createElement("span");
    swatch.className = "ck-hue-swatch";
    const paint = /* @__PURE__ */ __name(() => {
      const css = "hsl(" + hueVal + ", " + satVal + "%, 45%)";
      swatch.style.background = css;
      hue.style.setProperty("--thumb-hue", String(hueVal));
      sat.style.background = "linear-gradient(90deg, hsl(" + hueVal + ", 0%, 45%), " + css + ")";
    }, "paint");
    paint();
    hue.addEventListener("input", () => {
      hueVal = parseInt(hue.value, 10) || 0;
      encode();
      paint();
    });
    sat.addEventListener("input", () => {
      satVal = parseInt(sat.value, 10) || 0;
      encode();
      paint();
    });
    hueWrap.append(hue, swatch);
    body.append(ckField(t("ck.color.hue"), hueWrap, "ck-row-hue"));
    satWrap.append(sat);
    body.append(ckField(t("ck.color.sat"), satWrap, "ck-row-hue"));
  }
  const noteInput = document.createElement("input");
  noteInput.id = "ckNote";
  noteInput.className = "ck-input";
  noteInput.value = d.note;
  noteInput.placeholder = t("ck.f.note.hint");
  noteInput.addEventListener("input", () => {
    d.note = noteInput.value;
  });
  body.append(ckField(t("ck.f.note"), noteInput));
}
__name(ckBuildForm, "ckBuildForm");
function ckBuildAction(holder, target) {
  holder.textContent = "";
  const d = target || ckDraft;
  if (d.mode === "op") {
    const sel = document.createElement("select");
    sel.className = "ck-input";
    CK_EDIT_OPS.forEach(([value, labelKey]) => {
      const opt = document.createElement("option");
      opt.value = value;
      opt.textContent = t(labelKey);
      sel.append(opt);
    });
    sel.value = CK_EDIT_OPS.some(([v]) => v === d.op) ? d.op : "copy";
    sel.addEventListener("change", () => {
      d.op = sel.value;
    });
    holder.append(ckField(t("ck.f.op"), sel));
  } else if (d.mode === "text") {
    const input = document.createElement("input");
    input.id = "ckText";
    input.className = "ck-input";
    input.value = d.text || "";
    input.placeholder = t("ck.f.text");
    input.addEventListener("input", () => {
      d.text = input.value;
    });
    holder.append(ckField(t("ck.f.mode.text"), input));
  } else if (d.mode === "single" || d.mode === "combo") {
    if (d.mode === "combo") {
      const row = document.createElement("div");
      row.className = "ck-seg";
      CK_MODS.forEach(([name, label]) => {
        const chip = document.createElement("button");
        chip.type = "button";
        chip.className = "ck-seg-btn" + (d.mods.has(name) ? " selected" : "");
        chip.textContent = label;
        chip.addEventListener("click", () => {
          d.mods.has(name) ? d.mods.delete(name) : d.mods.add(name);
          ckBuildAction(holder, d);
        });
        row.append(chip);
      });
      holder.append(ckField(t("ck.f.mods"), row));
    }
    const keySel = document.createElement("select");
    keySel.id = "ckKey";
    CK_KEYS.forEach(([value, label]) => {
      const opt = document.createElement("option");
      opt.value = value;
      opt.textContent = label;
      keySel.append(opt);
    });
    keySel.value = d.mode === "single" ? d.single || "esc" : d.comboKey || "s";
    keySel.addEventListener("change", () => {
      if (d.mode === "single") d.single = keySel.value;
      else d.comboKey = keySel.value;
    });
    holder.append(ckField(t("ck.f.key"), keySel));
  } else if (d.mode === "open") {
    const input = document.createElement("input");
    input.id = "ckOpenUri";
    input.className = "ck-input";
    input.value = d.open || "";
    input.placeholder = t("ck.f.open.placeholder");
    input.addEventListener("input", () => {
      d.open = input.value;
    });
    holder.append(ckField(t("ck.f.open.uri"), input));
    const presetSel = document.createElement("select");
    presetSel.id = "ckOpenPreset";
    const mkOpt = /* @__PURE__ */ __name((text, value) => {
      const opt = document.createElement("option");
      opt.textContent = text;
      opt.value = value;
      return opt;
    }, "mkOpt");
    presetSel.append(mkOpt(t("ck.f.open.presetPick"), ""));
    CK_OPEN_PRESETS.forEach((p) => presetSel.append(mkOpt(p.label, p.uri)));
    presetSel.value = CK_OPEN_PRESETS.some((p) => p.uri === (d.open || "")) ? d.open : "";
    presetSel.addEventListener("change", () => {
      if (!presetSel.value) return;
      d.open = presetSel.value;
      if (typeof d.t === "string" && !d.t.trim()) {
        d.t = (CK_OPEN_PRESETS.find((p) => p.uri === presetSel.value) || {}).t || "";
      }
      ckBuildForm();
    });
    holder.append(ckField(t("ck.f.open.presets"), presetSel));
    const hint = document.createElement("p");
    hint.className = "hint";
    hint.textContent = t("ck.f.open.hint");
    holder.append(hint);
  } else if (d.mode === "setting") {
    const sel = document.createElement("select");
    sel.id = "ckSettingPick";
    const anchors = ckSettingAnchors();
    const placeholder = document.createElement("option");
    placeholder.textContent = t("ck.f.setting.pick");
    placeholder.value = "";
    sel.append(placeholder);
    anchors.forEach(([id, label]) => {
      const opt = document.createElement("option");
      opt.textContent = label;
      opt.value = id;
      sel.append(opt);
    });
    sel.value = anchors.some(([id]) => id === d.setting) ? d.setting : "";
    sel.addEventListener("change", () => {
      d.setting = sel.value;
      if (typeof d.t === "string" && !d.t.trim()) {
        const found = anchors.find(([id]) => id === sel.value);
        if (found) d.t = found[1].slice(0, 6);
      }
    });
    holder.append(ckField(t("ck.f.setting.pick"), sel));
  } else if (d.mode === "panel") {
    const targets = CK_PANEL_TARGETS.map(([value, labelKey]) => [value, t(labelKey)]);
    const sel = document.createElement("select");
    sel.id = "ckPanelTarget";
    sel.className = "ck-input";
    targets.forEach(([value, label]) => {
      const opt = document.createElement("option");
      opt.textContent = label;
      opt.value = value;
      sel.append(opt);
    });
    sel.value = targets.some(([value]) => value === d.panel) ? d.panel : "clipboard";
    sel.addEventListener("change", () => {
      d.panel = sel.value;
      if (typeof d.t === "string" && !d.t.trim()) {
        const found = targets.find(([value]) => value === sel.value);
        if (found) d.t = found[1].slice(0, 6);
      }
    });
    holder.append(ckField(t("ck.f.panel.pick"), sel));
  } else {
    const labelWrap = document.createElement("span");
    labelWrap.className = "ck-dsl-label";
    const labelText = document.createElement("span");
    labelText.textContent = t("ck.f.mode.advanced");
    const help = document.createElement("button");
    help.type = "button";
    help.className = "ck-help";
    help.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M9.5 9a2.5 2.5 0 0 1 5 0c0 2-2.5 2-2.5 4m0 3h.01"/></svg>';
    help.setAttribute("aria-label", t("ck.help.aria"));
    const helpCard = document.createElement("div");
    helpCard.className = "ck-help-card";
    helpCard.hidden = true;
    helpCard.innerHTML = t("ck.help.dsl");
    help.addEventListener("click", () => {
      helpCard.hidden = !helpCard.hidden;
    });
    labelWrap.append(labelText, help);
    const input = document.createElement("input");
    input.id = "ckDsl";
    input.className = "ck-input";
    input.value = d.dsl || "";
    input.placeholder = t("ck.f.dsl");
    input.addEventListener("input", () => {
      d.dsl = input.value;
    });
    const row = ckField(null, input);
    row.prepend(labelWrap);
    labelWrap.classList.add("ck-row2-label");
    labelWrap.style.display = "inline-flex";
    labelWrap.style.gap = "6px";
    labelWrap.style.alignItems = "center";
    holder.append(row, helpCard);
  }
}
__name(ckBuildAction, "ckBuildAction");
$("ckApply").addEventListener("click", () => {
  const d = ckDraft;
  if (ckEditorTarget === "t9key") {
    const cell2 = {};
    if (d.langKey !== "1") {
      const l = (d.syms && d.syms[0] || "").trim();
      const r = (d.syms && d.syms[1] || "").trim();
      if (!l || !r || [...l].length > 3 || [...r].length > 3) {
        return setNote("ckEditNote", t("ck.err.t9Syms"));
      }
      cell2.syms = [l, r];
      const extra = (d.extraSyms || "").trim().split(/\s+/).filter(Boolean);
      if (extra.length > 8 || extra.some((v) => [...v].length > 3)) {
        return setNote("ckEditNote", t("experience.extraSymsError"));
      }
      if (extra.length) cell2.extraSyms = extra;
    }
    const slots = d.langKey === "1" ? ["tap", "up", "down"] : ["up", "down"];
    const slotErr = ckValidateLangSlots(d, slots);
    if (slotErr) return setNote("ckEditNote", slotErr);
    for (const slot of slots) {
      const m = d[slot] ? d[slot].mode : "def";
      if (m === "def") continue;
      const dsl = m === "none" ? "" : ckTapFromDraft(d[slot]);
      if (m !== "none" && !dsl) continue;
      cell2[slot] = dsl;
    }
    const table = ckLangKeys.t9 = ckLangKeys.t9 || {};
    if (Object.keys(cell2).length) table[d.langKey] = cell2;
    else delete table[d.langKey];
    if (!Object.keys(table).length) delete ckLangKeys.t9;
    ckMarkDirty(true);
    refreshLangCounts();
    renderLangKb("t9");
    ckCloseModal();
    return;
  }
  if (ckEditorTarget === "cell" && !d.t.trim()) return setNote("ckEditNote", t("ck.err.t"));
  if (d.mode === "open") {
    const uri = (d.open || "").trim();
    const ok = /^(https?:\/\/|[a-z][a-z0-9+.\-]*:)/i.test(uri) && !/[\s\[\]]/.test(uri) && !/^(intent|javascript|file|content|about|data|android-app|blob):/i.test(uri);
    if (!ok) return setNote("ckEditNote", t("ck.err.open"));
  }
  if (d.mode === "setting") {
    const id = (d.setting || "").trim();
    if (!/^[\w-]{1,64}$/.test(id) || !document.getElementById(id)) {
      return setNote("ckEditNote", t("ck.err.setting"));
    }
  }
  if (d.mode === "panel" && !CK_PANEL_TARGETS.some(([value]) => value === d.panel)) {
    return setNote("ckEditNote", t("ck.err.panel"));
  }
  const tap = ckEditorTarget === "langkey" ? " " : ckTapFromDraft(d);
  if (!tap) return setNote("ckEditNote", t("ck.err.tap"));
  if ([...tap].length > 128) return setNote("ckEditNote", t("ck.err.tapLong"));
  if (ckEditorTarget === "space") {
    const value = d.mode === "voice" ? "voice" : d.mode === "none" ? "none" : "dsl:" + tap;
    call("setSpaceHoldTap", value);
    const face = d.mode === "voice" ? "" : [...(d.spaceFace || "").trim()].slice(0, 8).join("");
    spaceHoldTextRaw = face;
    call("setSpaceHoldText", face);
    spaceHoldRaw = d.mode === "voice" || d.mode === "none" ? d.mode : tap;
    const el = document.getElementById("spaceHoldSummary");
    if (el) el.textContent = spaceHoldSummary(spaceHoldRaw);
    ckCloseModal();
    return;
  }
  if (ckEditorTarget === "langkey") {
    const lay = d.langLay, key = d.langKey;
    const slotErr = ckValidateLangSlots(d, ["up", "down"]);
    if (slotErr) return setNote("ckEditNote", slotErr);
    const table = ckLangKeys[lay] = ckLangKeys[lay] || {};
    const cell2 = {};
    if (d.alt) cell2.alt = [...d.alt].slice(0, 3).join("");
    for (const slot of ["up", "down"]) {
      const m = d[slot] ? d[slot].mode : "def";
      if (m === "def") continue;
      const dsl = m === "none" ? "" : ckTapFromDraft(d[slot]);
      if (m !== "none" && !dsl) continue;
      cell2[slot] = dsl;
    }
    if (Object.keys(cell2).length) table[key] = cell2;
    else delete table[key];
    if (!Object.keys(table).length) delete ckLangKeys[lay];
    ckCloseModal();
    renderLangKb(lay);
    refreshLangCounts();
    ckMarkDirty(true);
    return;
  }
  if (ckSel && ckSel.separator) {
    const lay = ckSel.separator;
    (ckLangKeys[lay] = ckLangKeys[lay] || {})["'"] = { t: d.t.trim(), tap };
    ckCloseModal();
    renderLangKb(lay);
    refreshLangCounts();
    ckMarkDirty(true);
    return;
  }
  const cell = { t: d.t.trim(), tap, note: d.note || "" };
  if (d.color) cell.color = d.color;
  if (d.span === 2 || d.span === 3) cell.span = d.span;
  const prev = ckSel.isNew ? null : ckRows[ckSel.r][ckSel.c];
  if (prev && CK_ALIGNS.includes(prev.align)) cell.align = prev.align;
  if (ckSel.isNew) ckRows[ckSel.r].push(cell);
  else ckRows[ckSel.r][ckSel.c] = cell;
  ckCloseModal();
  ckRenderRows();
  ckMarkDirty(true);
});
$("ckEditDone").addEventListener("click", () => ckExitEditMode());
$("ckBackGo").addEventListener("click", () => {
  document.getElementById("ckBackModal").hidden = true;
  if (ckEditMode) ckExitEditMode();
});
$("ckBackStay").addEventListener("click", () => {
  document.getElementById("ckBackModal").hidden = true;
});
$("ckBackModalMask").addEventListener("click", () => $("ckBackStay").click());
$("ckDelCancel").addEventListener("click", () => {
  ckPendingDeleteRow = null;
  ckPendingDelete = null;
  document.getElementById("ckDelModal").hidden = true;
});
$("ckDelGo").addEventListener("click", () => {
  document.getElementById("ckDelModal").hidden = true;
  const pendingRow = ckPendingDeleteRow;
  ckPendingDeleteRow = null;
  if (pendingRow) {
    if (pendingRow.rows === ckRows) ckDeleteRow(pendingRow.row);
    return;
  }
  const cell = ckPendingDelete;
  ckPendingDelete = null;
  if (!cell || !ckRows) return;
  for (let r = 0; r < ckRows.length; r++) {
    const c = ckRows[r].indexOf(cell);
    if (c < 0) continue;
    ckKeepRowAlign(r, cell);
    ckRows[r].splice(c, 1);
    ckRenderRows();
    ckMarkDirty(true);
    return;
  }
});
$("ckDelModalMask").addEventListener("click", () => $("ckDelCancel").click());
$("ckModalCancel").addEventListener("click", () => ckCloseModal());
$("ckModalMask").addEventListener("click", () => ckCloseModal());
let ckLangCurrent = "pinyin";
function ckLangDefaultAlt(lay, key) {
  const conf = LANG_KB[lay] || {};
  const alts = conf.alts || LANG_KB[conf.share] && LANG_KB[conf.share].alts || {};
  const v = alts[key];
  return v == null ? "" : String(Array.isArray(v) ? v[0] : v);
}
__name(ckLangDefaultAlt, "ckLangDefaultAlt");
function renderLangKb(lay) {
  ckLangCurrent = lay;
  const host = document.getElementById("cklangKb");
  if (!host) return;
  const conf = LANG_KB[lay];
  if (!conf) {
    host.textContent = "";
    return;
  }
  const title = document.getElementById("cklangTitle");
  if (title) title.textContent = t(conf.title);
  const table = ckLangKeys[lay] || {};
  host.textContent = "";
  const hintEl = document.querySelector('#cklangKb ~ p.hint, [data-page="cklang"] p.hint:nth-of-type(1)');
  const hint2El = document.querySelector('[data-page="cklang"] p.hint:nth-of-type(2)');
  if (conf.t9) {
    if (hintEl) hintEl.textContent = t("ck.lang.hintT9");
    if (hint2El) {
      hint2El.hidden = false;
      hint2El.textContent = t("ck.lang.hint2T9");
    }
    for (const rowKeys of conf.rows.map(String)) {
      const rowEl = document.createElement("div");
      rowEl.className = "ck-lang-row ck-t9-row";
      [...rowKeys].forEach((key) => rowEl.append(t9LangKeyEl(key, table[key])));
      host.append(rowEl);
    }
    return;
  }
  if (hintEl) hintEl.textContent = t(lay === "flypy" ? "ck.lang.hintShape" : "ck.lang.hint1");
  if (hint2El) {
    hint2El.hidden = lay === "flypy";
    hint2El.textContent = t(conf.leftKey === "shift" ? "ck.lang.hint2" : "experience.sepHint");
  }
  const rows = conf.rows.map(String);
  rows.forEach((rowKeys, idx) => {
    var _a;
    const rowEl = document.createElement("div");
    rowEl.className = "ck-lang-row" + (idx === 1 ? " ck-lang-indent" : "");
    if (idx === 2) {
      const shift = document.createElement(conf.leftKey === "shift" ? "span" : "button");
      shift.className = "ck-lang-key ck-lang-w15" + (conf.leftKey === "shift" ? " ck-lang-key-sp" : "");
      if (conf.leftKey !== "shift") {
        shift.type = "button";
        shift.addEventListener("click", () => openSepKeyEditor(lay));
      }
      shift.textContent = conf.leftKey === "shift" ? "\u21E7" : ((_a = table["'"]) == null ? void 0 : _a.t) || t("ck.lang.shiftKey");
      rowEl.append(shift);
    }
    [...rowKeys].forEach((key) => rowEl.append(ckLangKeyEl(lay, key, table[key])));
    if (idx === 2) {
      const bs = document.createElement("span");
      bs.className = "ck-lang-key ck-lang-key-sp ck-lang-w2";
      bs.textContent = "\u232B";
      rowEl.append(bs);
    }
    host.append(rowEl);
  });
  const bottom = document.createElement("div");
  bottom.className = "ck-lang-row";
  const locked = /* @__PURE__ */ __name((label, key) => {
    const el = document.createElement("span");
    el.className = "ck-lang-key ck-lang-key-sp" + (key || "");
    el.textContent = label;
    return el;
  }, "locked");
  bottom.append(locked("123", " ck-lang-w2"));
  bottom.append(ckLangKeyEl(lay, ".", table["."]));
  bottom.append(locked("\u2423", " ck-lang-w3"));
  bottom.append(locked(t("ck.lang.cnEn")));
  bottom.append(locked("\u23CE", " ck-lang-w2"));
  host.append(bottom);
}
__name(renderLangKb, "renderLangKb");
function ckLangKeyEl(lay, key, cell) {
  const el = document.createElement("button");
  el.type = "button";
  el.className = "ck-lang-key";
  const isPunct = key === ".";
  el.innerHTML = '<span class="ck-lang-sub"></span><span class="ck-lang-main"></span>';
  el.querySelector(".ck-lang-main").textContent = isPunct ? "\uFF0C" : lay === "flypy" ? key.toUpperCase() : key;
  const sub = cell && cell.alt != null ? cell.alt : isPunct ? "\u3002" : ckLangDefaultAlt(lay, key);
  el.querySelector(".ck-lang-sub").textContent = sub;
  if (cell && Object.keys(cell).length) el.classList.add("ck-lang-custom");
  el.setAttribute("aria-label", t(isPunct ? "ck.lang.editPunct" : "ck.lang.editKey").replace("{0}", isPunct ? "\uFF0C" : key.toUpperCase()));
  el.addEventListener("click", () => openLangKeyEditor(lay, key));
  return el;
}
__name(ckLangKeyEl, "ckLangKeyEl");
function t9LangKeyEl(key, cell) {
  const conf = LANG_KB.t9;
  const el = document.createElement("button");
  el.type = "button";
  el.className = "ck-lang-key ck-t9-key";
  if (key === "1") {
    el.innerHTML = '<span class="ck-t9-sup"></span><span class="ck-lang-main"></span>';
    el.querySelector(".ck-t9-sup").textContent = key;
    el.querySelector(".ck-lang-main").textContent = "@#.";
  } else {
    const syms = cell && Array.isArray(cell.syms) && cell.syms.length === 2 ? cell.syms : conf.keySymbols[key] || [];
    el.innerHTML = '<span class="ck-lang-sub"></span><span class="ck-t9-sup"></span><span class="ck-lang-main"></span>';
    el.querySelector(".ck-lang-sub").textContent = syms.join("");
    el.querySelector(".ck-t9-sup").textContent = key;
    el.querySelector(".ck-lang-main").textContent = (conf.alts[key] || "").toUpperCase();
  }
  if (cell && Object.keys(cell).length) el.classList.add("ck-lang-custom");
  el.setAttribute("aria-label", t("ck.lang.editKey").replace("{0}", key));
  el.addEventListener("click", () => openT9KeyEditor(key));
  return el;
}
__name(t9LangKeyEl, "t9LangKeyEl");
function refreshLangCounts() {
  for (const lay of Object.keys(LANG_KB)) {
    const el = document.getElementById("cklangCount-" + lay);
    if (!el) continue;
    const n = ckLangKeys[lay] ? Object.keys(ckLangKeys[lay]).length : 0;
    el.textContent = n ? t("ck.lang.count", { count: n }) : t("ck.lang.default");
  }
}
__name(refreshLangCounts, "refreshLangCounts");
document.querySelectorAll("[data-cklang]").forEach((row) => {
  row.addEventListener("click", () => {
    ckLangCurrent = row.dataset.cklang;
    showPage("cklang");
    renderLangKb(ckLangCurrent);
  });
});
const BUILT_IN_SYMBOL_TABS = [
  "common",
  "custom",
  "recent",
  "quote",
  "money",
  "math",
  "special",
  "boxdraw",
  "arrows",
  "num",
  "pinyin",
  "hira",
  "kata",
  "greek"
];
const SYMBOL_EDITOR_DEFAULTS = {
  money: [
    ["$", "\u20AC", "\xA3", "\xA5", "\u20A9", "\u20BD", "\u20B9", "\u20AB", "\u0E3F", "\xA2"],
    ["\xA4", "\u20B4", "\u20A6", "\u20B2", "\u20B1", "\uFDFC", "\u20AA", "\u20AD", "\u20AE", "\u20AF"],
    ["\u20BF", "\u20BA", "\u20BC", "\u20BE", "\u0192", "\u09F3", "\u20A1", "\u20B5", "\u20B8", "\u20A0"],
    ["\u20A2", "\u20A3", "\u20A4", "\u20A5", "\u20A7", "\u20A8", "\u20B3", "\uFF05", "\uFF04", "\uFF06"]
  ],
  math: [
    ["+", "-", "\xB1", "\xD7", "\xF7", "\u2260", "\u2248", "\u2264", "\u2265", "\u221E"],
    ["\u221A", "\xB0", "\u2211", "\u222B", "\u220F", "\u2208", "\u2209", "\u2282", "\u2283", "\u222A"],
    ["\u2229", "\u2205", "\u2032", "\u2033", "\u2030", "\u2295", "\u2297", "\u2299", "\u2235", "\u2234"],
    ["\u22A5", "\u2261", "\u2243", "\u2245", "\u221D", "\u2220", "\u2227", "\u2228", "\xAC", "\u2203"],
    ["\u2200", "\u2286", "\u2287", "\u2296", "\u2298", "\u2216", "\u2202", "\u2207", "\u2135", "\u2212"],
    ["\u220E", "\u2308", "\u2309", "\u230A", "\u230B", "\u2218", "\u2217", "\u22C5", "\u2213", "\u2237"]
  ],
  special: [
    ["\u2605", "\u2606", "\u2726", "\u2727", "\u2729", "\u2713", "\u2714", "\u2717", "\u2718", "\u2611"],
    ["\u2654", "\u2655", "\u2656", "\u2657", "\u2658", "\u2659", "\u265A", "\u265B", "\u265C", "\u265D"],
    ["\u265E", "\u265F", "\u2664", "\u2665", "\u2666", "\u2667", "\u2669", "\u266A", "\u266B"],
    ["\u25A1", "\u25A0", "\u25A2", "\u25A3", "\u25A4", "\u25A5", "\u25A6", "\u25A7", "\u25A8", "\u25A9"],
    ["\u25D0", "\u25D1", "\u25D2", "\u25D3", "\u25D5", "\u25C7", "\u25C6", "\u25C8", "\u25CB", "\u25CE"],
    ["\u25CF", "\u2610", "\u2612", "\u2661", "\u2662", "\u25B2", "\u25BC", "\u25C4", "\u25BA", "\u25AC"],
    ["\u25E2"]
  ],
  boxdraw: [
    ["\u2500", "\u2501", "\u2502", "\u2503", "\u2504", "\u2505", "\u2506", "\u2507", "\u2508", "\u2509"],
    ["\u250A", "\u250B", "\u2574", "\u2575", "\u2576", "\u2577", "\u2578", "\u2579", "\u257A", "\u257B"],
    ["\u250C", "\u250D", "\u250E", "\u250F", "\u2510", "\u2511", "\u2512", "\u2513", "\u2514", "\u2515"],
    ["\u2516", "\u2517", "\u2518", "\u2519", "\u251A", "\u251B", "\u251C", "\u251D", "\u251E", "\u251F"],
    ["\u2520", "\u2521", "\u2522", "\u2523", "\u2524", "\u2525", "\u2526", "\u2527", "\u2528", "\u2529"],
    ["\u252A", "\u252B", "\u252C", "\u252D", "\u252E", "\u252F", "\u2530", "\u2531", "\u2532", "\u2533"],
    ["\u2534", "\u2535", "\u2536", "\u2537", "\u2538", "\u2539", "\u253A", "\u253B", "\u253C", "\u253D"],
    ["\u253E", "\u253F", "\u2540", "\u2541", "\u2542", "\u2543", "\u2544", "\u2545", "\u2546", "\u2547"],
    ["\u2548", "\u2549", "\u254B", "\u256D", "\u256E", "\u256F", "\u2570", "\u2571", "\u2572"],
    ["\u2573", "\u257F", "\u2550", "\u2551", "\u2552", "\u2553", "\u2554", "\u2555", "\u2556", "\u2557"],
    ["\u2558", "\u2559", "\u255A", "\u255B", "\u255C", "\u255D", "\u255E", "\u255F", "\u2560", "\u2561"],
    ["\u2562", "\u2563", "\u2564", "\u2565", "\u2566", "\u2567", "\u2568", "\u2569", "\u256A", "\u256B"],
    ["\u256C"]
  ],
  arrows: [
    ["\u2190", "\u2191", "\u2192", "\u2193", "\u2194", "\u2195", "\u2196", "\u2197", "\u2198", "\u2199"],
    ["\u21E6", "\u21E8", "\u21E7", "\u21E9", "\u21A9", "\u21AA", "\u21B0", "\u21B1", "\u21B2", "\u21B3"]
  ],
  num: [
    ["\u2460", "\u2461", "\u2462", "\u2463", "\u2464", "\u2465", "\u2466", "\u2467", "\u2468", "\u2469"],
    ["\u246A", "\u246B", "\u246C", "\u246D", "\u246E", "\u246F", "\u2470", "\u2471", "\u2472", "\u2473"],
    ["\u2488", "\u2489", "\u248A", "\u248B", "\u248C", "\u248D", "\u248E", "\u248F", "\u2490", "\u2491"],
    ["\u2492", "\u2493", "\u2494", "\u2495", "\u2496", "\u2497", "\u2498", "\u2499", "\u249A", "\u249B"],
    ["\u2474", "\u2475", "\u2476", "\u2477", "\u2478", "\u2479", "\u247A", "\u247B", "\u247C", "\u247D"],
    ["\u247E", "\u247F", "\u2480", "\u2481", "\u2482", "\u2483", "\u2484", "\u2485", "\u2486", "\u2487"],
    ["\u2160", "\u2161", "\u2162", "\u2163", "\u2164", "\u2165", "\u2166", "\u2167", "\u2168", "\u2169"],
    ["\u216A", "\u216B", "\u2170", "\u2171", "\u2172", "\u2173", "\u2174", "\u2175", "\u2176", "\u2177"],
    ["\u2178", "\u2179", "\u217A", "\u217B", "\u3220", "\u3221", "\u3222", "\u3223", "\u3224", "\u3225"],
    ["\u3226", "\u3227", "\u3228", "\u3229", "\u3280", "\u3281", "\u3282", "\u3284", "\u3285", "\u3286"],
    ["\u3287", "\u3288", "\u3289", "\u24EA", "\u3251", "\u3252", "\u3253", "\u3254", "\u3255", "\u3256"],
    ["\u3257", "\u3258", "\u3259", "\u325A", "\u325B", "\u325C", "\u325D", "\u325E", "\u325F", "\u32B1"],
    ["\u32B2", "\u32B3", "\u32B4", "\u32B5", "\u32B6", "\u32B7", "\u32B9", "\u32BA", "\u32BB", "\u32BC"],
    ["\u32BD", "\u32BE", "\u32BF"],
    ["\u24EB", "\u24EC", "\u24ED", "\u24EE", "\u24EF", "\u24F0", "\u24F1"]
  ],
  pinyin: [
    ["\u0101", "\xE1", "\u01CE", "\xE0", "\u014D", "\xF3", "\u01D2", "\xF2", "\u0113", "\xE9"],
    ["\u011B", "\xE8", "\u012B", "\xED", "\u01D0", "\xEC", "\u016B", "\xFA", "\u01D4", "\xF9"],
    ["\u01D6", "\u01D8", "\u01DA", "\u01DC", "\xFC", "\xEA", "\u0144", "\u0148", "\u01F9"],
    ["\u0100", "\xC1", "\u01CD", "\xC0", "\u014C", "\xD3", "\u01D1", "\xD2", "\u0112", "\xC9"],
    ["\u011A", "\xC8", "\u012A", "\xCD", "\u01CF", "\xCC", "\u016A", "\xDA", "\u01D3", "\xD9"],
    ["\u01D5", "\u01D7", "\u01D9", "\u01DB", "\xDC", "\xCA", "\u0143", "\u0147", "\u01F8"],
    ["\xE0", "\xE2", "\xE4", "\xE9", "\xE8", "\xEA", "\xEB", "\xEE", "\xEF", "\xF4"],
    ["\xF9", "\xFB", "\xFC", "\xE7", "\u0153", "\xE6", "\xFF", "\xF8", "\xE5", "\xF1"],
    ["\xE3", "\xF5", "\xEC", "\xF2", "\xFD", "\u010D", "\u0161", "\u017E", "\xBF", "\xA1"],
    ["\u0159", "\u017A"]
  ],
  hira: [
    ["\u3042", "\u3044", "\u3046", "\u3048", "\u304A", "\u304B", "\u304D", "\u304F", "\u3051", "\u3053"],
    ["\u3055", "\u3057", "\u3059", "\u305B", "\u305D", "\u305F", "\u3061", "\u3064", "\u3066", "\u3068"],
    ["\u306A", "\u306B", "\u306C", "\u306D", "\u306E", "\u306F", "\u3072", "\u3075", "\u3078", "\u307B"],
    ["\u307E", "\u307F", "\u3080", "\u3081", "\u3082", "\u3084", "\u3086", "\u3088", "\u3089", "\u308A"],
    ["\u308B", "\u308C", "\u308D", "\u308F", "\u3092", "\u3093"],
    ["\u3063", "\u3041", "\u3043", "\u3045", "\u3047", "\u3049", "\u3083", "\u3085", "\u3087", "\u308E"],
    ["\u304C", "\u304E", "\u3050", "\u3052", "\u3054", "\u3056", "\u3058", "\u305A", "\u305C", "\u305E"],
    ["\u3060", "\u3062", "\u3065", "\u3067", "\u3069", "\u3070", "\u3073", "\u3076", "\u3079", "\u307C"],
    ["\u3071", "\u3074", "\u3077", "\u307A", "\u307D"],
    ["\u3090", "\u3091", "\u30FC", "\u309B", "\u309C", "\u309D", "\u309E", "\u30FB", "\u3006"]
  ],
  kata: [
    ["\u30A2", "\u30A4", "\u30A6", "\u30A8", "\u30AA", "\u30AB", "\u30AD", "\u30AF", "\u30B1", "\u30B3"],
    ["\u30B5", "\u30B7", "\u30B9", "\u30BB", "\u30BD", "\u30BF", "\u30C1", "\u30C4", "\u30C6", "\u30C8"],
    ["\u30CA", "\u30CB", "\u30CC", "\u30CD", "\u30CE", "\u30CF", "\u30D2", "\u30D5", "\u30D8", "\u30DB"],
    ["\u30DE", "\u30DF", "\u30E0", "\u30E1", "\u30E2", "\u30E4", "\u30E6", "\u30E8", "\u30E9", "\u30EA"],
    ["\u30EB", "\u30EC", "\u30ED", "\u30EF", "\u30F2", "\u30F3"],
    ["\u30C3", "\u30A1", "\u30A3", "\u30A5", "\u30A7", "\u30A9", "\u30E3", "\u30E5", "\u30E7", "\u30EE"],
    ["\u30AC", "\u30AE", "\u30B0", "\u30B2", "\u30B4", "\u30B6", "\u30B8", "\u30BA", "\u30BC", "\u30BE"],
    ["\u30C0", "\u30C2", "\u30C5", "\u30C7", "\u30C9", "\u30D0", "\u30D3", "\u30D6", "\u30D9", "\u30DC"],
    ["\u30F4"],
    ["\u30D1", "\u30D4", "\u30D7", "\u30DA", "\u30DD"],
    ["\u30F0", "\u30F1", "\u30FC", "\u309B", "\u309C", "\u30FD", "\u30FE", "\u30FB"]
  ],
  greek: [
    ["\u0391", "\u0392", "\u0393", "\u0394", "\u0395", "\u0396", "\u0397", "\u0398", "\u0399", "\u039A"],
    ["\u039B", "\u039C", "\u039D", "\u039E", "\u039F", "\u03A0", "\u03A1", "\u03A3", "\u03A4", "\u03A5"],
    ["\u03A6", "\u03A7", "\u03A8", "\u03A9", "\u03B1", "\u03B2", "\u03B3", "\u03B4", "\u03B5", "\u03B6"],
    ["\u03B7", "\u03B8", "\u03B9", "\u03BA", "\u03BB", "\u03BC", "\u03BD", "\u03BE", "\u03BF", "\u03C0"],
    ["\u03C1", "\u03C3", "\u03C2", "\u03C4", "\u03C5", "\u03C6", "\u03C7", "\u03C8", "\u03C9"],
    ["\u03AC", "\u03AD", "\u03AE", "\u03AF", "\u03CC", "\u03CD", "\u03CE", "\u03CA", "\u03CB", "\u0390"],
    ["\u03B0", "\u0386", "\u0388", "\u0389", "\u038A", "\u038C", "\u038F", "\u03D6", "\u03F1", "\u03F2"],
    ["\u03F4"]
  ],
  quote: {
    zh: [
      ["\u201C", "\u201D", "\u2018", "\u2019", "\u201E", "\u201F", "\xAB", "\xBB", "\u2039", "\u203A"],
      ["\u300C", "\u300D", "\u300E", "\u300F", "\u3010", "\u3011", "\u3016", "\u3017", "\u3014", "\u3015"],
      ["\u300A", "\u300B", "\u3008", "\u3009", "\uFF3B", "\uFF3D", "\uFF5B", "\uFF5D", "\uFF03", "\uFE41"]
    ],
    en: [
      ["[", "]", "{", "}", "(", ")", "<", ">", "'", '"'],
      ["`", "*", "/", "\\", "|", "~", "^", "&", "@", "#"],
      ["$", "%", "=", "+", "_", "\xAB", "\xBB", "\u2039", "\u203A", "\xA7"]
    ]
  }
};
function configuredSymbolTabs() {
  const rows = agentParseJson(call("getSymbolCategories")) || [];
  const builtIn = new Set(BUILT_IN_SYMBOL_TABS);
  const ordered = rows.filter((row) => builtIn.delete(row.id) || row.name);
  return [...ordered, ...[...builtIn].map((id) => ({ id }))];
}
__name(configuredSymbolTabs, "configuredSymbolTabs");
function saveSymbolTabs(rows) {
  if (call("saveSymbolCategories", JSON.stringify(rows)) !== true) {
    setNote("ckCategoryNote", t("ck.category.failed"));
    return false;
  }
  renderSymbolCategorySettings();
  setNote("ckCategoryNote", t("ck.category.saved"));
  return true;
}
__name(saveSymbolTabs, "saveSymbolTabs");
function renderSymbolCategorySettings() {
  var _a;
  const host = $("ckCategoryList");
  if ((settingsRowDrag == null ? void 0 : settingsRowDrag.host) === host) cancelSettingsRowDrag();
  const tabs = configuredSymbolTabs();
  host.replaceChildren();
  $("ckCategoryAdd").disabled = tabs.filter((tab) => tab.name).length >= 20;
  const initial = $("ckCategoryDefault");
  initial.replaceChildren();
  for (const tab of tabs) {
    const option = document.createElement("option");
    option.value = tab.id;
    const name = tab.name || t("ck.category." + tab.id);
    option.textContent = tab.hidden ? t("ck.category.hidden", { name }) : name;
    option.disabled = !!tab.hidden;
    initial.append(option);
  }
  initial.value = ((_a = tabs.find((tab) => tab.default)) == null ? void 0 : _a.id) || "common";
  refreshSettingsSelects();
  tabs.forEach((tab, index) => {
    const name = tab.name || t("ck.category." + tab.id);
    const row = document.createElement("div");
    row.className = "row ck-category-row";
    row.dataset.symbolCategory = tab.id;
    const title = document.createElement("div");
    title.className = "ck-category-name";
    const label = document.createElement("span");
    label.className = "row-label";
    label.textContent = name;
    title.append(label);
    row.append(title);
    const button = /* @__PURE__ */ __name((key, action, labelKey = key) => {
      const el = document.createElement("button");
      el.type = "button";
      el.className = "btn small";
      el.dataset.categoryAction = key;
      el.textContent = t("ck.category." + labelKey);
      el.setAttribute("aria-label", el.textContent + " " + name);
      el.addEventListener("click", action);
      row.append(el);
      return el;
    }, "button");
    if (tab.name || SYMBOL_EDITOR_DEFAULTS[tab.id]) {
      button("edit", () => editSymbolTab(tab));
    } else if (tab.id === "common" || tab.id === "custom") {
      button("edit", () => showPage(tab.id === "common" ? "ckcommon" : "cksymbol"));
    }
    const visibilityLabel = tab.name ? tab.hidden ? "show" : "hide" : tab.hidden ? "restoreToPanel" : "removeFromPanel";
    const visibility = button("visibility", () => {
      const next = tabs.slice();
      next[index] = { ...tab, hidden: !tab.hidden };
      saveSymbolTabs(next);
    }, visibilityLabel);
    visibility.title = visibility.getAttribute("aria-label");
    visibility.dataset.visible = String(!tab.hidden);
    const eye = tab.hidden ? '<path d="M2 2l20 20M10.6 10.7a2 2 0 0 0 2.7 2.7M6.6 6.6C3.7 8.2 2 12 2 12s3.6 6 10 6a10 10 0 0 0 4.3-.9M10 6.2a10 10 0 0 1 2-.2c6.4 0 10 6 10 6a13 13 0 0 1-2.4 2.9"/>' : '<path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6-10-6-10-6Z"/><circle cx="12" cy="12" r="2.5"/>';
    visibility.innerHTML = '<svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + eye + "</svg>";
    const handle = document.createElement("button");
    handle.type = "button";
    handle.className = "btn small kb-drag ck-category-handle";
    handle.dataset.categoryAction = "drag";
    handle.textContent = "\u2261";
    handle.setAttribute("aria-label", t("ck.category.drag", { name }));
    handle.addEventListener("pointerdown", (event) => {
      beginSettingsRowDrag(event, row, name, (ordered) => {
        const byId = new Map(tabs.map((item) => [item.id, item]));
        if (!saveSymbolTabs(ordered.map((item) => byId.get(item.dataset.symbolCategory)))) {
          renderSymbolCategorySettings();
        }
      }, document.scrollingElement || document.documentElement);
    });
    row.append(handle);
    host.append(row);
  });
}
__name(renderSymbolCategorySettings, "renderSymbolCategorySettings");
function editSymbolTab(tab) {
  var _a, _b, _c, _d;
  const form = $("ckCategoryEditor");
  const defaults = SYMBOL_EDITOR_DEFAULTS[tab == null ? void 0 : tab.id];
  const builtIn = !!defaults;
  const quotes = (tab == null ? void 0 : tab.id) === "quote";
  const name = $("ckCategoryName");
  const title = $("ckCategoryEditTitle");
  form.dataset.id = (tab == null ? void 0 : tab.id) || "";
  form.hidden = false;
  title.hidden = !builtIn;
  title.textContent = builtIn ? t("ck.category." + tab.id) : "";
  name.parentElement.hidden = builtIn;
  name.disabled = builtIn;
  name.value = (tab == null ? void 0 : tab.name) || "";
  const values = $("ckCategoryValues");
  const enValues = $("ckCategoryValuesEn");
  const label = $("ckCategoryValuesLabel");
  label.dataset.i18n = quotes ? "ck.category.valuesZh" : "ck.category.values";
  label.textContent = t(label.dataset.i18n);
  values.value = quotes ? formatSymbolValues(((_a = tab.variants) == null ? void 0 : _a.zh) || defaults.zh.flat(), (_b = tab.variantRowLengths) == null ? void 0 : _b.zh) : formatSymbolValues((tab == null ? void 0 : tab.values) || (defaults == null ? void 0 : defaults.flat()) || [], tab == null ? void 0 : tab.rowLengths);
  enValues.parentElement.hidden = !quotes;
  enValues.disabled = !quotes;
  enValues.value = quotes ? formatSymbolValues(((_c = tab.variants) == null ? void 0 : _c.en) || defaults.en.flat(), (_d = tab.variantRowLengths) == null ? void 0 : _d.en) : "";
  $("ckCategoryRestoreKeys").hidden = !(builtIn || (tab == null ? void 0 : tab.original));
  $("ckCategoryRestoreKeys").disabled = !((tab == null ? void 0 : tab.values) && builtIn || (tab == null ? void 0 : tab.variants) || (tab == null ? void 0 : tab.original));
  const deletable = !!(tab && tab.name && !builtIn && !BUILT_IN_SYMBOL_TABS.includes(tab.id));
  $("ckCategoryDelete").hidden = !deletable;
  $("ckCategoryDelete").disabled = !deletable;
  form.scrollIntoView({ block: "nearest" });
  if (!builtIn) name.focus();
}
__name(editSymbolTab, "editSymbolTab");
function formatSymbolValues(values, rowLengths) {
  if (!values.length) return "";
  const rows = [];
  let offset = 0;
  for (const length of rowLengths || Array(Math.ceil(values.length / 10)).fill(10)) {
    rows.push(values.slice(offset, offset + length).join(" "));
    offset += length;
  }
  return rows.join("\n");
}
__name(formatSymbolValues, "formatSymbolValues");
function readSymbolValues(input, limit) {
  const rows = input.value.split(/\r\n?|\n/u).map((line) => line.trim()).filter(Boolean).map((line) => line.split(/\s+/u));
  const values = rows.flat();
  return values.length && values.length <= limit && values.every((value) => value.length <= 24) && rows.every((row) => row.length <= 10) ? { values, rowLengths: rows.map((row) => row.length) } : null;
}
__name(readSymbolValues, "readSymbolValues");
$("ckCategoriesEntry").addEventListener("click", () => showPage("ckcategories"));
$("ckCategoryAdd").addEventListener("click", () => editSymbolTab(null));
$("ckCategoryCancel").addEventListener("click", () => {
  $("ckCategoryEditor").hidden = true;
});
$("ckCategoryRestore").addEventListener("click", () => {
  const tabs = configuredSymbolTabs();
  const defaults = BUILT_IN_SYMBOL_TABS.map((id) => {
    const { hidden, ...shown } = tabs.find((tab) => tab.id === id);
    return shown;
  });
  saveSymbolTabs([...defaults, ...tabs.filter((tab) => tab.name)]);
});
$("ckCategoryDefault").addEventListener("change", (event) => {
  const id = event.currentTarget.value;
  const tabs = configuredSymbolTabs().map((tab) => {
    const { default: initial, ...rest } = tab;
    return tab.id === id && id !== "common" ? { ...rest, default: true } : rest;
  });
  if (!saveSymbolTabs(tabs)) renderSymbolCategorySettings();
});
$("ckCategoryRestoreKeys").addEventListener("click", (event) => {
  const form = $("ckCategoryEditor");
  const id = form.dataset.id;
  const tab = configuredSymbolTabs().find((item) => item.id === id);
  if (!tab) return;
  const name = tab.name || t("ck.category." + id);
  confirmSettingsAction(t("ck.category.restoreConfirm", { name }), event.currentTarget, () => {
    const tabs = configuredSymbolTabs().map((item) => {
      if (item.id !== id) return item;
      const { values, rowLengths, variants, variantRowLengths, original, ...rest } = item;
      return { ...rest, ...original };
    });
    if (saveSymbolTabs(tabs)) editSymbolTab(tabs.find((item) => item.id === id));
  });
});
$("ckCategoryDelete").addEventListener("click", (event) => {
  const form = $("ckCategoryEditor");
  const id = form.dataset.id;
  const tab = configuredSymbolTabs().find((item) => item.id === id);
  if (!tab || !tab.name || SYMBOL_EDITOR_DEFAULTS[id] || BUILT_IN_SYMBOL_TABS.includes(id)) return;
  const name = tab.name;
  confirmSettingsAction(t("ck.category.deleteConfirm", { name }), event.currentTarget, () => {
    const tabs = configuredSymbolTabs().filter((item) => item.id !== id);
    if (saveSymbolTabs(tabs)) {
      form.hidden = true;
      form.dataset.id = "";
      setNote("ckCategoryNote", t("ck.category.deleted"));
    }
  }, {
    title: t("ck.category.deleteTitle"),
    confirmLabel: t("ck.category.delete"),
    destructive: true
  });
});
$("ckCategoryEditor").addEventListener("submit", (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const tabs = configuredSymbolTabs();
  const id = form.dataset.id;
  const index = tabs.findIndex((tab) => tab.id === id);
  const defaults = SYMBOL_EDITOR_DEFAULTS[id];
  const limit = defaults ? 200 : 100;
  const values = readSymbolValues($("ckCategoryValues"), limit);
  const quotes = id === "quote";
  const enValues = quotes ? readSymbolValues($("ckCategoryValuesEn"), limit) : null;
  if (!values || quotes && !enValues) {
    setNote("ckCategoryNote", t("ck.category.invalid", { limit }));
    return;
  }
  let changes;
  if (quotes) {
    changes = {
      variants: { zh: values.values, en: enValues.values },
      variantRowLengths: { zh: values.rowLengths, en: enValues.rowLengths }
    };
  } else if (defaults) {
    changes = values;
  } else {
    const name = $("ckCategoryName").value.trim();
    if (!name || name.length > 18) {
      setNote("ckCategoryNote", t("ck.category.nameRequired"));
      return;
    }
    changes = { name, ...values };
    const previous = tabs[index];
    if (previous && !previous.original && formatSymbolValues(previous.values, previous.rowLengths) !== formatSymbolValues(values.values, values.rowLengths)) {
      changes.original = { values: previous.values, rowLengths: previous.rowLengths };
    }
  }
  if (index >= 0) tabs[index] = { ...tabs[index], ...changes };
  else tabs.push({ id: "user-" + Date.now().toString(36), ...changes });
  if (saveSymbolTabs(tabs)) form.hidden = true;
});
$("ckCommonEntry").addEventListener("click", () => showPage("ckcommon"));
$("ckCommonVariant").addEventListener("change", () => {
  ckSelectRows($("ckCommonVariant").value);
  ckRenderRows();
});
$("ckCommonPreferred").addEventListener("change", () => {
  ckCommonKeys.preferred = $("ckCommonPreferred").value;
  ckMarkDirty(true);
});
$("ckCommonAddRow").addEventListener("click", () => {
  if (ckRows.length >= 12) return;
  ckRows.push([]);
  ckRenderRows();
  ckMarkDirty(true);
});
$("ckSymbolReset").addEventListener("click", (event) => {
  confirmSettingsAction(t("ck.category.clearCustomConfirm"), event.currentTarget, () => {
    ckCloseModal();
    if (ckEditMode) {
      ckEndDragSession();
      ckExitEditMode();
    }
    ckRows = [[], [], []];
    ckRenderRows();
    ckSyncJsonView();
    ckMarkDirty(true);
  });
});
$("ckCommonReset").addEventListener("click", () => {
  ckCloseModal();
  if (ckEditMode) {
    ckEndDragSession();
    ckExitEditMode();
  }
  delete ckCommonKeys[ckRowsTarget];
  ckRows = ckCommonDefaults(ckRowsTarget);
  ckRenderRows();
  ckMarkDirty(true);
});
document.getElementById("ckSymbolEntry").addEventListener("click", () => showPage("cksymbol"));
document.getElementById("ckT9StripEntry").addEventListener("click", () => showPage("ckt9strip"));
document.getElementById("ckStrokeStripEntry").addEventListener("click", () => showPage("ckstrokestrip"));
document.getElementById("ckInkStripEntry").addEventListener("click", () => showPage("ckinkstrip"));
document.getElementById("ckNumpadStripEntry").addEventListener("click", () => showPage("cknumpadstrip"));
const T9_STRIP_DEFAULT = [
  "\uFF0C",
  "\u3002",
  "\uFF1F",
  "\uFF01",
  "\uFF1B",
  "\uFF1A",
  "\u3001",
  "\u201C",
  "\u201D",
  "\uFF08",
  "\uFF09",
  "\u300A",
  "\u300B",
  "\u2026",
  "\xB7",
  "\u2014"
];
const INK_STRIP_DEFAULT = ["\uFF0C", "\u3002", "\uFF1F", "\uFF01", "\uFF1A", "\uFF1B", "\u3001", "\uFF5E", "\u2026\u2026", "\xB7", "\uFF03", "\uFF20"];
const NUM_PAD_STRIP_DEFAULT = [
  "@",
  "%",
  "-",
  "+",
  "/",
  "*",
  "(",
  ")",
  "#",
  "$",
  "&",
  "_",
  "=",
  "~",
  "^",
  ":",
  ";"
];
const T9_STRIP_MAX = 24;
const STRIP_KINDS = [
  {
    kind: "t9",
    page: "ckt9strip",
    field: "t9Strip",
    titleKey: "ck.t9.pageTitleT9",
    hintKey: "ck.t9.hintT9",
    def: T9_STRIP_DEFAULT
  },
  {
    kind: "stroke",
    page: "ckstrokestrip",
    field: "strokeStrip",
    titleKey: "ck.t9.pageTitleStroke",
    hintKey: "ck.t9.hintStroke",
    def: T9_STRIP_DEFAULT
  },
  {
    kind: "ink",
    page: "ckinkstrip",
    field: "inkStrip",
    titleKey: "ck.t9.pageTitleInk",
    hintKey: "ck.t9.hintInk",
    def: INK_STRIP_DEFAULT
  },
  {
    kind: "numpad",
    page: "cknumpadstrip",
    field: "numpadStrip",
    titleKey: "ck.t9.pageTitleNumpad",
    hintKey: "ck.t9.hintNumpad",
    def: NUM_PAD_STRIP_DEFAULT
  }
];
const CK_STRIP_PAGES = {};
STRIP_KINDS.forEach((cfg) => {
  CK_STRIP_PAGES[cfg.page] = cfg.kind;
});
const stripCfg = /* @__PURE__ */ __name((kind) => STRIP_KINDS.find((k) => k.kind === kind), "stripCfg");
function stripDraft(kind) {
  return ckStrips[kind] ? ckStrips[kind].slice() : stripCfg(kind).def.slice();
}
__name(stripDraft, "stripDraft");
function sameStrip(a, b) {
  return a.length === b.length && a.every((v, i) => v === b[i]);
}
__name(sameStrip, "sameStrip");
function stripSummaryText(kind) {
  const cur = ckStrips[kind];
  if (!cur) return t("ck.t9.defaultSummary");
  return sameStrip(cur, stripCfg(kind).def) ? t("ck.t9.sameAsDefault") : `${cur.length}`;
}
__name(stripSummaryText, "stripSummaryText");
function refreshStripSummary() {
  for (const cfg of STRIP_KINDS) {
    const el = document.getElementById(`ck${{ t9: "T9", stroke: "Stroke", ink: "Ink", numpad: "Numpad" }[cfg.kind]}StripSummary`);
    if (el) el.textContent = stripSummaryText(cfg.kind);
  }
}
__name(refreshStripSummary, "refreshStripSummary");
function updateStripControls(kind) {
  const count = document.getElementById(`ck${kind}Count`);
  if (count) count.textContent = `${stripDraft(kind).length} / ${T9_STRIP_MAX}`;
}
__name(updateStripControls, "updateStripControls");
function commitStrip(kind, next) {
  if (sameStrip(stripDraft(kind), next)) return false;
  ckStrips[kind] = next.slice();
  ckMarkDirty(true);
  refreshStripSummary();
  updateStripControls(kind);
  return true;
}
__name(commitStrip, "commitStrip");
function renderStripList(kind) {
  const host = document.getElementById(`ck${kind}List`);
  if (!host) return;
  const cur = stripDraft(kind);
  host.replaceChildren();
  cur.forEach((sym, i) => {
    const row = document.createElement("div");
    row.className = "row ck-strip-row";
    row.dataset.stripValue = sym;
    const handle = document.createElement("button");
    handle.type = "button";
    handle.className = "btn small kb-drag ck-strip-handle";
    handle.textContent = "\u2261";
    handle.setAttribute("aria-label", t("ck.t9.drag"));
    handle.addEventListener("pointerdown", (event) => {
      beginSettingsRowDrag(event, row, sym, (ordered) => {
        commitStrip(kind, ordered.map((item) => item.dataset.stripValue));
      });
    });
    row.append(handle);
    const label = document.createElement("span");
    label.className = "row-label";
    const big = document.createElement("span");
    big.className = "strip-glyph";
    big.textContent = sym;
    label.append(big);
    row.append(label);
    const del = document.createElement("button");
    del.type = "button";
    del.className = "btn";
    del.textContent = "\u2715";
    del.setAttribute("aria-label", t("ck.t9.remove"));
    del.addEventListener("click", () => removeStripRow(kind, row));
    if (cur.length <= 1) {
      del.disabled = true;
      del.setAttribute("title", t("ck.t9.lastOne"));
    }
    row.append(del);
    host.append(row);
  });
  updateStripControls(kind);
}
__name(renderStripList, "renderStripList");
function renderStripPage(kind) {
  renderStripList(kind);
  refreshStripSummary();
}
__name(renderStripPage, "renderStripPage");
function removeStripRow(kind, row) {
  if (settingsRowDrag) return;
  const host = row.parentElement;
  const index = Array.from(host.children).indexOf(row);
  const next = stripDraft(kind);
  if (index < 0 || next.length <= 1) return;
  next.splice(index, 1);
  if (commitStrip(kind, next)) renderStripList(kind);
}
__name(removeStripRow, "removeStripRow");
for (const cfg of STRIP_KINDS) {
  const kind = cfg.kind;
  const addBtn = document.getElementById(`ck${kind}AddBtn`);
  const input = document.getElementById(`ck${kind}AddInput`);
  if (addBtn) addBtn.addEventListener("click", () => {
    const v = (input.value || "").trim();
    if (!v) return;
    const d = stripDraft(kind);
    if (d.length >= T9_STRIP_MAX) {
      setNote("ckSaveNote", t("ck.t9.limitHint"));
      return;
    }
    d.push(v);
    input.value = "";
    if (commitStrip(kind, d)) renderStripList(kind);
    input.focus();
  });
  if (input) input.addEventListener("keydown", (ev) => {
    if (ev.key !== "Enter" || ev.isComposing) return;
    addBtn.click();
  });
  const reset = document.getElementById(`ck${kind === "t9" ? "t9" : kind}Reset`);
  if (reset) reset.addEventListener("click", () => {
    const cur = stripDraft(kind);
    if (sameStrip(cur, cfg.def)) {
      setNote("ckSaveNote", t("ck.t9.sameAsDefault"));
      return;
    }
    confirmSettingsAction(t("ck.t9.resetConfirm"), reset, () => {
      if (commitStrip(kind, cfg.def.slice())) renderStripList(kind);
      setNote("ckSaveNote", t("ck.lang.resetDone"));
    });
  });
}
let settingsRowDrag = null;
function beginSettingsRowDrag(e, row, label, onDrop, scroller = row.closest("main") || document.body) {
  if (settingsRowDrag || e.isPrimary === false) return;
  if (e.pointerType === "mouse" && e.button !== 0) return;
  e.preventDefault();
  const host = row.parentElement;
  if (!host) return;
  const s = settingsRowDrag = {
    row,
    host,
    scroller,
    label,
    onDrop,
    pid: e.pointerId,
    startY: e.clientY,
    y: e.clientY,
    x: e.clientX,
    originalRows: Array.from(host.children),
    active: false,
    done: false,
    ghost: null,
    raf: 0,
    lastT: null
  };
  const move = /* @__PURE__ */ __name((ev) => {
    if (ev.pointerId === s.pid) moveSettingsRowDrag(s, ev);
  }, "move");
  const finish = /* @__PURE__ */ __name((ev) => {
    if (ev.pointerId !== s.pid && ev.type !== "lostpointercapture") return;
    finishSettingsRowDrag(s, ev.type === "pointerup");
  }, "finish");
  s.unbind = () => {
    host.removeEventListener("pointermove", move);
    host.removeEventListener("pointerup", finish);
    host.removeEventListener("pointercancel", finish);
    host.removeEventListener("lostpointercapture", finish);
  };
  host.addEventListener("pointermove", move);
  host.addEventListener("pointerup", finish);
  host.addEventListener("pointercancel", finish);
  host.addEventListener("lostpointercapture", finish);
  try {
    host.setPointerCapture(s.pid);
  } catch (_) {
    finishSettingsRowDrag(s, false);
  }
}
__name(beginSettingsRowDrag, "beginSettingsRowDrag");
function moveSettingsRowDrag(s, ev) {
  if (s.done) return;
  s.y = ev.clientY;
  s.x = ev.clientX;
  if (!s.active && Math.abs(s.y - s.startY) < 6) return;
  if (!s.active) {
    s.active = true;
    s.row.classList.add("dragging");
    s.ghost = document.createElement("div");
    s.ghost.className = "ck-strip-ghost";
    s.ghost.textContent = s.label;
    document.body.append(s.ghost);
    const rc = s.row.getBoundingClientRect();
    s.ghostOffX = s.x - rc.left;
    s.ghostOffY = s.y - rc.top;
    startSettingsRowAutoScroll(s);
  }
  placeSettingsRow(s);
  updateSettingsRowGhost(s);
}
__name(moveSettingsRowDrag, "moveSettingsRowDrag");
function placeSettingsRow(s) {
  const siblings = Array.from(s.host.children).filter((n) => n !== s.row);
  let anchor = null;
  for (const sib of siblings) {
    const rc = sib.getBoundingClientRect();
    if (s.y < rc.top + rc.height / 2) {
      anchor = sib;
      break;
    }
  }
  const inPlace = anchor ? s.row.nextElementSibling === anchor : s.host.lastElementChild === s.row;
  if (!inPlace) s.host.insertBefore(s.row, anchor);
}
__name(placeSettingsRow, "placeSettingsRow");
function updateSettingsRowGhost(s) {
  if (!s.ghost) return;
  s.ghost.style.left = s.x - s.ghostOffX + "px";
  s.ghost.style.top = s.y - s.ghostOffY + "px";
}
__name(updateSettingsRowGhost, "updateSettingsRowGhost");
function startSettingsRowAutoScroll(s) {
  const EDGE = 40, SPEED = 480;
  const tick = /* @__PURE__ */ __name((now) => {
    if (s.done || !Number.isFinite(now)) return;
    const dt = s.lastT === null ? 0 : Math.min(32, now - s.lastT);
    s.lastT = now;
    const rc = s.scroller === document.scrollingElement || s.scroller === document.documentElement ? { top: 0, bottom: window.innerHeight } : s.scroller.getBoundingClientRect();
    let dy = 0;
    if (s.y < rc.top + EDGE) dy = -SPEED * dt / 1e3;
    else if (s.y > rc.bottom - EDGE) dy = SPEED * dt / 1e3;
    if (dy) {
      s.scroller.scrollTop += dy;
      placeSettingsRow(s);
    }
    s.raf = requestAnimationFrame(tick);
  }, "tick");
  s.raf = requestAnimationFrame(tick);
}
__name(startSettingsRowAutoScroll, "startSettingsRowAutoScroll");
function finishSettingsRowDrag(s, accept) {
  if (!s || s.done) return;
  s.done = true;
  if (typeof cancelAnimationFrame === "function") cancelAnimationFrame(s.raf);
  s.unbind();
  try {
    s.host.releasePointerCapture(s.pid);
  } catch (_) {
  }
  const next = Array.from(s.host.children);
  if (!accept) {
    s.originalRows.forEach((r) => s.host.append(r));
  }
  s.row.classList.remove("dragging");
  if (s.ghost) {
    s.ghost.remove();
    s.ghost = null;
  }
  settingsRowDrag = null;
  if (accept && s.active && next.some((row, index) => row !== s.originalRows[index])) {
    s.onDrop(next);
  }
}
__name(finishSettingsRowDrag, "finishSettingsRowDrag");
function cancelSettingsRowDrag() {
  if (settingsRowDrag) finishSettingsRowDrag(settingsRowDrag, false);
}
__name(cancelSettingsRowDrag, "cancelSettingsRowDrag");
document.addEventListener("visibilitychange", cancelSettingsRowDrag);
window.addEventListener("resize", cancelSettingsRowDrag);
document.getElementById("cklangReset").addEventListener("click", () => {
  delete ckLangKeys[ckLangCurrent];
  renderLangKb(ckLangCurrent);
  refreshLangCounts();
  ckMarkDirty(true);
  setNote("ckSaveNote", t("ck.lang.resetDone"));
});
function ckPackJson() {
  ckStoreRows();
  const pack = { version: 1, rows: ckSymbolRows || [] };
  if (ckCommonKeys.zh || ckCommonKeys.en || ckCommonKeys.preferred && ckCommonKeys.preferred !== "auto") {
    pack.commonKeys = ckCommonKeys;
  }
  if (Object.keys(ckLangKeys).length) pack.langKeys = ckLangKeys;
  if (ckStrips.t9) pack.t9Strip = ckStrips.t9.slice();
  if (ckStrips.stroke) pack.strokeStrip = ckStrips.stroke.slice();
  if (ckStrips.ink) pack.inkStrip = ckStrips.ink.slice();
  if (ckStrips.numpad) pack.numpadStrip = ckStrips.numpad.slice();
  return pack;
}
__name(ckPackJson, "ckPackJson");
let ckJsonProjected = "";
function ckSyncJsonView() {
  const ta = $("customJson");
  if (document.activeElement === ta) return;
  if (ta.value !== ckJsonProjected) {
    ckAbsorbJson();
    return;
  }
  ta.value = ckJsonProjected = JSON.stringify(ckPackJson(), null, 2);
}
__name(ckSyncJsonView, "ckSyncJsonView");
function ckAbsorbJson() {
  try {
    const parsed = JSON.parse($("customJson").value || "null");
    if (!parsed || parsed.version !== 1 || !Array.isArray(parsed.rows)) return false;
    ckRows = [0, 1, 2].map((i) => Array.isArray(parsed.rows[i]) ? parsed.rows[i].slice() : []);
    ckSymbolRows = ckRows;
    ckRowsTarget = "custom";
    ckCommonKeys = parsed.commonKeys ? JSON.parse(JSON.stringify(parsed.commonKeys)) : {};
    ckLangKeys = parsed.langKeys && typeof parsed.langKeys === "object" && !Array.isArray(parsed.langKeys) ? parsed.langKeys : {};
    if (currentPage === "cksymbol") ckRenderRows();
    return true;
  } catch (_) {
    return false;
  }
}
__name(ckAbsorbJson, "ckAbsorbJson");
let ckJsonAbsorbTimer = null;
$("customJson").addEventListener("input", () => {
  ckMarkDirty(true);
  clearTimeout(ckJsonAbsorbTimer);
  ckJsonAbsorbTimer = setTimeout(ckAbsorbJson, 250);
});
function ckSaveAll(noteId) {
  const json = JSON.stringify(ckPackJson(), null, 2);
  call("saveCustom", json, $("customEnabled").checked);
  $("customJson").value = ckJsonProjected = json;
  ckMarkDirty(false);
  setNote(noteId, t("ck.note.saved"));
}
__name(ckSaveAll, "ckSaveAll");
$("ckSave").addEventListener("click", () => ckSaveAll("ckSaveNote"));
$("btnOpenCustomKeys").addEventListener("click", () => showPage("customkeys"));
$("btnOpenFuzzy").addEventListener("click", () => showPage("fuzzy"));
$("btnOpenKeyboards").addEventListener("click", () => showPage("keyboards"));
$("ckLeaveStay").addEventListener("click", () => {
  ckLeaveTarget = null;
  document.getElementById("ckLeaveModal").hidden = true;
});
$("ckLeaveGo").addEventListener("click", () => {
  document.getElementById("ckLeaveModal").hidden = true;
  ckMarkDirty(false);
  const target = ckLeaveTarget;
  ckLeaveTarget = null;
  if (target) showPage(target);
});
$("btnGithubIssues").addEventListener("click", () => call("openGithub", "issues"));
$("btnFeishuGroup").addEventListener("click", () => call("openFeishuGroup"));
let latestReleaseAssets = null;
let releaseCheck = 0;
const routePrefixes = { direct: "", ghproxy: "https://gh-proxy.com/", proxyNet: "https://ghproxy.net/", fast: "https://ghfast.top/" };
let routeRates = {};
function releaseRoute(kind) {
  const manual = $("releaseRoute").value;
  if (manual && manual !== "auto") return manual;
  const rates = routeRates[kind] || {};
  return Object.keys(rates).reduce((best, key) => rates[key] > (rates[best] || 0) ? key : best, "direct");
}
__name(releaseRoute, "releaseRoute");
function renderReleaseRates() {
  const lines = Object.keys(routeRates).map((kind) => {
    const route = releaseRoute(kind);
    const speed = routeRates[kind][route];
    const source = route === "direct" ? "GitHub" : new URL(routePrefixes[route]).host;
    const label = t(kind === "thin" ? "action.dlThin" : "action.dlFull");
    if (speed) return label + " \xB7 " + source + " \xB7 " + (speed >= 1048576 ? (speed / 1048576).toFixed(1) + " MiB/s" : Math.ceil(speed / 1024) + " KiB/s");
    return Object.keys(routeRates[kind]).length < Object.keys(routePrefixes).length ? t("release.testing") : label + " \xB7 " + t("release.unavailable");
  });
  $("releaseSpeed").textContent = Array.from(new Set(lines)).join(" / ");
}
__name(renderReleaseRates, "renderReleaseRates");
$("releaseRoute").addEventListener("change", renderReleaseRates);
function newerVersion(latest, current) {
  const norm = /* @__PURE__ */ __name((s) => String(s || "").replace(/^v/, "").split(".").map((n) => parseInt(n, 10) || 0), "norm");
  const a = norm(latest), b = norm(current);
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const d = (a[i] || 0) - (b[i] || 0);
    if (d) return d > 0;
  }
  return false;
}
__name(newerVersion, "newerVersion");
async function checkGithubUpdate() {
  const check = ++releaseCheck;
  routeRates = {};
  $("releaseOptions").hidden = true;
  $("copyDlThin").hidden = $("copyDlFull").hidden = true;
  $("btnDlThin").hidden = true;
  $("btnDlFull").hidden = true;
  latestReleaseAssets = null;
  setNote("aboutNote", t("update.checking"));
  const current = lastState && lastState.appVersion || "?";
  const endpoints = [
    "https://gh-proxy.com/https://api.github.com/repos/feelime/feelime/releases/latest",
    "https://api.github.com/repos/feelime/feelime/releases/latest"
  ];
  for (const url of endpoints) {
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 8e3);
      const res = await fetch(url, { signal: ctrl.signal });
      clearTimeout(timer);
      if (!res.ok) continue;
      const rel = await res.json();
      if (check !== releaseCheck) return;
      const tag = String(rel.tag_name || "").replace(/^v/, "");
      if (!tag) continue;
      if (!newerVersion(tag, current)) {
        setNote("aboutNote", t("update.upToDate", [tag]));
        return;
      }
      setNote("aboutNote", t("update.available", [tag, current]));
      latestReleaseAssets = {};
      (rel.assets || []).forEach((asset) => {
        const m = /-(thin|full)\.apk$/.exec(asset.name || "");
        if (!m || !/^\d+\.\d+\.\d+$/.test(tag)) return;
        const expected = "https://github.com/feelime/feelime/releases/download/v" + tag + "/feelime-v" + tag + "-" + m[1] + ".apk";
        if (asset.browser_download_url === expected) latestReleaseAssets[m[1]] = expected;
      });
      const preferred = lastState.fullModels ? "full" : "thin";
      $("installRelease").hidden = !lastState.inAppUpdate || !latestReleaseAssets[preferred];
      $("moreReleases").open = $("installRelease").hidden;
      $("thinWarning").hidden = !lastState.fullModels;
      for (const [kind, asset] of Object.entries(latestReleaseAssets)) {
        const suffix = kind === "thin" ? "Thin" : "Full";
        $("releaseOptions").hidden = false;
        $("btnDl" + suffix).hidden = $("copyDl" + suffix).hidden = false;
        routeRates[kind] = {};
        call("probeRelease", kind, asset, String(check));
      }
      renderReleaseRates();
      return;
    } catch (_) {
    }
  }
  setNote("aboutNote", t("update.failed"));
}
__name(checkGithubUpdate, "checkGithubUpdate");
$("btnAboutCheckUpdate").addEventListener("click", () => {
  if (lastState && lastState.playDistribution) {
    call("openAppStore");
    return;
  }
  checkGithubUpdate();
});
$("installRelease").addEventListener("click", () => downloadRelease(lastState.fullModels ? "full" : "thin", false));
function downloadRelease(kind, copy) {
  const raw = latestReleaseAssets && latestReleaseAssets[kind];
  if (!raw || (lastState == null ? void 0 : lastState.playDistribution)) return;
  const url = routePrefixes[releaseRoute(kind)] + raw;
  if (copy) {
    call("copyText", url);
    setNote("aboutNote", t("note.copied"));
  } else call("openReleaseDownload", url);
}
__name(downloadRelease, "downloadRelease");
for (const kind of ["thin", "full"]) {
  const suffix = kind === "thin" ? "Thin" : "Full";
  $("btnDl" + suffix).addEventListener("click", () => downloadRelease(kind, false));
  $("copyDl" + suffix).addEventListener("click", () => downloadRelease(kind, true));
}
$("btnCopyAbout").addEventListener("click", () => {
  if (!lastState) return;
  call("copyText", aboutRows(lastState, { forCopy: true }).map(([label, value]) => `${label}: ${value}`).join("\n"));
  setNote("aboutNote", t("note.copied"));
});
document.querySelectorAll("[data-target]").forEach((entry) => {
  entry.addEventListener("click", () => showPage(entry.dataset.target));
});
window.addEventListener("hashchange", applyLocationHash);
const settingsSelects = /* @__PURE__ */ new Map();
let settingsSelectSerial = 0;
let settingsOverlay = null;
const settingsOverlayHost = $("settingsOverlay");
const settingsDialog = $("settingsDialog");
const settingsChoices = $("settingsChoices");
const settingsFilter = $("settingsChoiceFilter");
function dismissSettingsOverlay(restoreFocus = true) {
  if (!settingsOverlay) return false;
  const previous = settingsOverlay;
  settingsOverlay = null;
  settingsOverlayHost.hidden = true;
  document.documentElement.classList.remove("settings-overlay-open");
  previous.trigger.setAttribute("aria-expanded", "false");
  call("reportSettingsOverlay", false);
  if (restoreFocus && previous.trigger.isConnected && !previous.trigger.disabled) previous.trigger.focus();
  if (restoreFocus && previous.restorePreview && currentPage === "skin") call("previewKeyboard", true);
  return true;
}
__name(dismissSettingsOverlay, "dismissSettingsOverlay");
function prepareSettingsOverlay(kind, trigger, title) {
  dismissSettingsOverlay(false);
  if (document.activeElement && document.activeElement.blur) document.activeElement.blur();
  settingsOverlay = { kind, trigger };
  settingsOverlayHost.hidden = false;
  document.documentElement.classList.add("settings-overlay-open");
  settingsOverlayHost.className = "settings-overlay " + kind + "-overlay";
  settingsDialog.style.top = "";
  settingsDialog.style.left = "";
  settingsDialog.setAttribute("role", kind === "help" ? "tooltip" : "dialog");
  settingsDialog.setAttribute("aria-modal", kind === "help" ? "false" : "true");
  $("settingsDialogTitle").textContent = title;
  $("settingsDialogClose").setAttribute("aria-label", uiLocale === "en" ? "Close" : "\u5173\u95ED");
  $("settingsDialogText").hidden = kind === "select";
  $("settingsChoiceFilter").hidden = true;
  settingsChoices.hidden = kind !== "select";
  $("settingsConfirmActions").hidden = kind !== "confirm";
  trigger.setAttribute("aria-expanded", "true");
  call("reportSettingsOverlay", true);
}
__name(prepareSettingsOverlay, "prepareSettingsOverlay");
function settingsChoiceTitle(select) {
  const row = select.closest(".row");
  const label = row && row.querySelector(".row-label");
  const heading = label && (label.querySelector("[data-i18n]") || label.querySelector("span") || label);
  return select.getAttribute("aria-label") || heading && heading.textContent || (uiLocale === "en" ? "Choose an option" : "\u9009\u62E9\u9009\u9879");
}
__name(settingsChoiceTitle, "settingsChoiceTitle");
function settingsImeBottom() {
  const style = getComputedStyle(document.documentElement);
  return style.getPropertyValue ? parseFloat(style.getPropertyValue("--app-ime-bottom")) || 0 : 0;
}
__name(settingsImeBottom, "settingsImeBottom");
function resumeSettingsSelectAfterIme() {
  if (!settingsOverlay || settingsOverlay.kind !== "select-pending" || settingsImeBottom() > 0) return;
  const previous = settingsOverlay;
  showSettingsSelect(previous.select, previous.restorePreview);
}
__name(resumeSettingsSelectAfterIme, "resumeSettingsSelectAfterIme");
function openSettingsSelect(select) {
  if (select.disabled) return;
  const control = settingsSelects.get(select);
  if (!control) return;
  if (document.activeElement && document.activeElement.blur) document.activeElement.blur();
  if (settingsImeBottom() > 0) {
    dismissSettingsOverlay(false);
    settingsOverlay = { kind: "select-pending", trigger: control.button, select, restorePreview: currentPage === "skin" };
    control.button.setAttribute("aria-expanded", "true");
    call("reportSettingsOverlay", true);
    call("previewKeyboard", false);
    return;
  }
  showSettingsSelect(select, false);
}
__name(openSettingsSelect, "openSettingsSelect");
function showSettingsSelect(select, restorePreview) {
  const control = settingsSelects.get(select);
  if (!control || select.disabled || select.hidden || !select.isConnected) {
    dismissSettingsOverlay();
    return;
  }
  prepareSettingsOverlay("select", control.button, settingsChoiceTitle(select));
  settingsOverlay.select = select;
  settingsOverlay.restorePreview = restorePreview;
  settingsFilter.value = "";
  settingsFilter.placeholder = uiLocale === "en" ? "Find an option" : "\u641C\u7D22\u9009\u9879";
  settingsFilter.setAttribute("aria-label", settingsFilter.placeholder);
  settingsFilter.hidden = select.querySelectorAll("option").length < 9;
  renderSettingsChoices();
  const selected = settingsChoices.querySelector('[aria-selected="true"]') || settingsChoices.querySelector("button:not([disabled])");
  if (selected) {
    selected.focus();
    if (selected.scrollIntoView) selected.scrollIntoView({ block: "nearest" });
  } else $("settingsDialogClose").focus();
}
__name(showSettingsSelect, "showSettingsSelect");
function renderSettingsChoices() {
  if (!settingsOverlay || settingsOverlay.kind !== "select") return;
  const select = settingsOverlay.select;
  settingsChoices.textContent = "";
  const filter = settingsFilter.value.trim().toLocaleLowerCase();
  let previousGroup = null;
  [...select.querySelectorAll("option")].forEach((option) => {
    if (option.hidden) return;
    const text = option.label || option.textContent;
    const group = option.parentElement && option.parentElement.tagName === "OPTGROUP" ? option.parentElement : null;
    if (filter && !(text + " " + (group ? group.label : "")).toLocaleLowerCase().includes(filter)) return;
    if (group && group !== previousGroup) {
      const heading = document.createElement("div");
      heading.className = "settings-option-group";
      heading.textContent = group.label;
      settingsChoices.append(heading);
    }
    previousGroup = group;
    const button = document.createElement("button");
    button.type = "button";
    button.className = "settings-option";
    button.dataset.value = option.value;
    button.setAttribute("role", "option");
    button.setAttribute("aria-selected", String(option.value === select.value));
    button.disabled = option.disabled || !!(group && group.disabled);
    const label = document.createElement("span");
    label.textContent = text;
    const tick = document.createElement("span");
    tick.className = "settings-option-check";
    tick.setAttribute("aria-hidden", "true");
    tick.textContent = option.value === select.value ? "\u2713" : "";
    button.append(label, tick);
    button.addEventListener("click", () => {
      if (select.disabled || button.disabled || !select.isConnected) {
        dismissSettingsOverlay();
        return;
      }
      const changed = select.value !== option.value;
      select.value = option.value;
      dismissSettingsOverlay();
      if (changed) select.dispatchEvent(new Event("change", { bubbles: true }));
      refreshSettingsSelects();
    });
    settingsChoices.append(button);
  });
  if (!settingsChoices.children.length) {
    const empty = document.createElement("p");
    empty.className = "hint";
    empty.textContent = uiLocale === "en" ? "No matching options" : "\u6CA1\u6709\u5339\u914D\u7684\u9009\u9879";
    settingsChoices.append(empty);
  }
}
__name(renderSettingsChoices, "renderSettingsChoices");
function refreshSettingsSelects() {
  document.querySelectorAll('input[type="range"]').forEach((input) => {
    const min = Number(input.min || 0), max = Number(input.max || 100);
    const percent = max > min ? Math.max(0, Math.min(100, (Number(input.value) - min) * 100 / (max - min))) : 0;
    input.style.setProperty("--range-progress", percent + "%");
  });
  document.querySelectorAll(".help-icon").forEach((button) => {
    button.setAttribute("aria-label", button.__settingsHelpTitle.textContent + (uiLocale === "en" ? " help" : "\u8BF4\u660E"));
  });
  [...settingsSelects].forEach(([select]) => {
    if (!select.isConnected) settingsSelects.delete(select);
  });
  document.querySelectorAll("select").forEach((select) => {
    if (settingsSelects.has(select)) return;
    const wrapper = document.createElement("span");
    wrapper.className = "select-control" + (select.classList.contains("ck-input") ? " select-control-wide" : "") + (select.classList.contains("ck-row2-ctl") ? " ck-row2-ctl" : "");
    const button = document.createElement("button");
    button.type = "button";
    button.className = "select-trigger";
    button.id = (select.id || "settingsSelect" + ++settingsSelectSerial) + "Control";
    button.setAttribute("role", "combobox");
    button.setAttribute("aria-haspopup", "listbox");
    button.setAttribute("aria-controls", "settingsChoices");
    button.setAttribute("aria-expanded", "false");
    const label = document.createElement("span");
    label.className = "select-value";
    const arrow = document.createElement("span");
    arrow.className = "select-arrow";
    arrow.setAttribute("aria-hidden", "true");
    arrow.innerHTML = '<svg viewBox="0 0 20 20" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m5 8 5 5 5-5"/></svg>';
    button.append(label, arrow);
    const parent = select.parentNode;
    parent.insertBefore(wrapper, select);
    wrapper.append(select, button);
    select.classList.add("custom-select-source");
    select.tabIndex = -1;
    select.setAttribute("aria-hidden", "true");
    select.dataset.customControlId = button.id;
    button.addEventListener("click", () => openSettingsSelect(select));
    button.addEventListener("keydown", (event) => {
      if (["ArrowDown", "ArrowUp"].includes(event.key)) {
        event.preventDefault();
        openSettingsSelect(select);
      }
    });
    select.addEventListener("change", refreshSettingsSelects);
    settingsSelects.set(select, { wrapper, button, label });
    document.querySelectorAll("label[for]").forEach((item) => {
      if (item.htmlFor === select.id && select.id) item.htmlFor = button.id;
    });
  });
  settingsSelects.forEach((control, select) => {
    const option = [...select.querySelectorAll("option")].find((item) => item.value === select.value);
    const text = option ? option.label || option.textContent : "\u2014";
    if (control.label.textContent !== text) control.label.textContent = text;
    control.button.disabled = select.disabled;
    control.wrapper.hidden = select.hidden;
    control.button.setAttribute("aria-label", settingsChoiceTitle(select) + ": " + text);
  });
  if (settingsOverlay && settingsOverlay.select && (!settingsOverlay.select.isConnected || settingsOverlay.select.disabled || settingsOverlay.select.hidden)) dismissSettingsOverlay();
}
__name(refreshSettingsSelects, "refreshSettingsSelects");
function decorateSettingsHints() {
  const fullLine = ["releaseRoute", "autoNumpad", "uiLanguage", "toastMs", "kbHeight", "stripPeriod", "numItn", "numItnForceAll", "asrCompactSingleLetters", "asrIdleUnload", "asrEchoCancellation", "hotwordsEnabled", "quickSwitchPolicy"];
  document.querySelectorAll(".row-label small").forEach((copy) => {
    const label = copy.parentElement;
    const row = label.closest(".row");
    if (!row || label.dataset.hintDecorated) return;
    label.dataset.hintDecorated = "1";
    if (row.tagName === "BUTTON" || row.querySelector(".chev, .entry-chevron") || fullLine.some((id) => row.querySelector("#" + id))) {
      copy.classList.add("row-description");
      row.classList.add("row-with-description");
      row.append(copy);
      if (row.querySelector("#toastMs, #kbHeight")) row.classList.add("row-slider");
      return;
    }
    copy.hidden = true;
    const title = label.querySelector("span") || label;
    const help = document.createElement("button");
    help.type = "button";
    help.className = "help-icon";
    help.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M9.5 9a2.5 2.5 0 0 1 5 0c0 2-2.5 2-2.5 4m0 3h.01"/></svg>';
    help.__settingsHelpTitle = title;
    help.setAttribute("aria-expanded", "false");
    help.setAttribute("aria-label", (title.textContent || "") + (uiLocale === "en" ? " help" : "\u8BF4\u660E"));
    help.addEventListener("click", (event) => {
      event.preventDefault();
      event.stopPropagation();
      const heading = title === label ? label.firstChild.textContent : title.textContent.replace(/\?$/, "");
      prepareSettingsOverlay("help", help, heading);
      $("settingsDialogText").textContent = copy.textContent;
      const rect = help.getBoundingClientRect();
      const width = Math.min(340, window.innerWidth - 24);
      settingsDialog.style.left = Math.max(12, Math.min(rect.left, window.innerWidth - width - 12)) + "px";
      const height = settingsDialog.getBoundingClientRect().height;
      settingsDialog.style.top = Math.max(30, Math.min(rect.bottom + 8, window.innerHeight - height - 16)) + "px";
      $("settingsDialogClose").focus();
    });
    const head = document.createElement("span");
    head.className = "row-title-line";
    if (title !== label) {
      label.insertBefore(head, title);
      head.append(title, help);
    } else label.append(help);
  });
}
__name(decorateSettingsHints, "decorateSettingsHints");
function confirmSettingsAction(message, trigger, action, options = {}) {
  prepareSettingsOverlay("confirm", trigger, options.title || (uiLocale === "en" ? "Confirm reset" : "\u786E\u8BA4\u6062\u590D\u9ED8\u8BA4"));
  $("settingsDialogText").textContent = message;
  const confirm = $("settingsConfirmGo");
  confirm.textContent = options.confirmLabel || (uiLocale === "en" ? "Reset" : "\u6062\u590D\u9ED8\u8BA4");
  confirm.classList.toggle("danger", !!options.destructive);
  confirm.classList.toggle("primary", !options.destructive);
  $("settingsConfirmCancel").textContent = uiLocale === "en" ? "Cancel" : "\u53D6\u6D88";
  settingsOverlay.action = action;
  $("settingsConfirmCancel").focus();
}
__name(confirmSettingsAction, "confirmSettingsAction");
$("settingsDialogClose").addEventListener("click", () => dismissSettingsOverlay());
$("settingsOverlayMask").addEventListener("click", () => dismissSettingsOverlay());
$("settingsConfirmCancel").addEventListener("click", () => dismissSettingsOverlay());
$("settingsConfirmGo").addEventListener("click", () => {
  const action = settingsOverlay && settingsOverlay.action;
  dismissSettingsOverlay();
  if (action) action();
});
settingsFilter.addEventListener("input", renderSettingsChoices);
settingsOverlayHost.addEventListener("keydown", (event) => {
  if (event.key === "Escape") {
    event.preventDefault();
    dismissSettingsOverlay();
    return;
  }
  if (["ArrowDown", "ArrowUp", "Home", "End"].includes(event.key) && document.activeElement !== settingsFilter) {
    const options = [...settingsChoices.querySelectorAll("button:not([disabled])")];
    if (!options.length) return;
    event.preventDefault();
    const index = options.indexOf(document.activeElement);
    const next = event.key === "Home" ? 0 : event.key === "End" ? options.length - 1 : (index + (event.key === "ArrowUp" ? -1 : 1) + options.length) % options.length;
    options[next].focus();
  }
  if (event.key === "Tab") {
    const controls = [...settingsDialog.querySelectorAll("button,input")].filter((el) => !el.disabled && !el.hidden && el.getBoundingClientRect().height > 0);
    if (!controls.length) return;
    const first = controls[0], last = controls[controls.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }
});
document.addEventListener("input", (event) => {
  if (event.target && event.target.type === "range") {
    const input = event.target, min = Number(input.min || 0), max = Number(input.max || 100);
    input.style.setProperty("--range-progress", (max > min ? (Number(input.value) - min) * 100 / (max - min) : 0) + "%");
  }
});
decorateSettingsHints();
refreshSettingsSelects();
if (typeof MutationObserver === "function") {
  new MutationObserver(resumeSettingsSelectAfterIme).observe(document.documentElement, { attributes: true, attributeFilter: ["style"] });
  new MutationObserver((records) => {
    if (records.some((record) => record.target.tagName === "SELECT" || record.target.closest && record.target.closest("select") || [...record.addedNodes, ...record.removedNodes].some((node) => node.nodeType === 1 && (node.tagName === "SELECT" || node.querySelector("select"))))) refreshSettingsSelects();
  }).observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ["disabled", "hidden", "label", "selected"] });
}
applyLocationHash();
document.querySelectorAll("[data-back]").forEach((back) => {
  back.addEventListener("click", () => showPage(back.dataset.back || "home"));
});
applyLocale();
const FOCUS_SCROLL_INPUT_TYPES = /* @__PURE__ */ new Set([
  "text",
  "search",
  "url",
  "password",
  "number",
  "email",
  "tel"
]);
document.addEventListener("focusin", (event) => {
  const el = event.target;
  if (el && el.tagName === "INPUT") {
    if (!FOCUS_SCROLL_INPUT_TYPES.has(el.type) || el.readOnly) return;
  } else if (!el || el.tagName !== "TEXTAREA" || el.readOnly) {
    return;
  }
  if (typeof el.scrollIntoView !== "function") return;
  el.scrollIntoView({ block: "center", behavior: "instant" });
});
function imeEditableTarget(el) {
  if (!el) return false;
  if (el.tagName === "INPUT") {
    return FOCUS_SCROLL_INPUT_TYPES.has(el.type) && !el.readOnly;
  }
  return el.tagName === "TEXTAREA" && !el.readOnly;
}
__name(imeEditableTarget, "imeEditableTarget");
function imeGestureField(el) {
  return imeEditableTarget(el) && typeof el.setSelectionRange === "function" && el.selectionStart !== null && el.selectionStart !== void 0;
}
__name(imeGestureField, "imeGestureField");
function clearImeGestureSnapshots() {
  document.querySelectorAll("input, textarea").forEach((el) => {
    el.__imeDeleteSnapshot = null;
  });
}
__name(clearImeGestureSnapshots, "clearImeGestureSnapshots");
window.Feelime = window.Feelime || {};
let accelBenchRunning = false;
let accelLastTestedAt = 0;
function accelReasonText(reason) {
  if (!reason) return "";
  const key = "accel.reason." + reason;
  const localized = t(key);
  return localized === key ? reason : localized;
}
__name(accelReasonText, "accelReasonText");
function renderAccel(state) {
  state = state || {};
  const accel = state.inferenceAccel;
  if (!state.inferenceAccelRunning && accel && accel.testedAt && accel.testedAt !== accelLastTestedAt) {
    if (accelBenchRunning) {
      const note = $("accelBenchNote");
      if (note) note.textContent = t("accel.bench.doneNote");
    }
    accelBenchRunning = false;
    accelLastTestedAt = accel.testedAt;
  }
  const running = Boolean(state.inferenceAccelRunning) || accelBenchRunning;
  const entrySub = $("engineEntrySubtitle");
  if (entrySub) {
    const isFeelime = !state.pinyinEngine || state.pinyinEngine === "feelime";
    if (!isFeelime) {
      entrySub.textContent = t("engine.entry.rime");
    } else if (accel) {
      const effShort = t("accel.backendShort." + (accel.effectiveBackend || "cpu"));
      const effBench = (accel.benchmarks || []).find((b) => b.backend === accel.effectiveBackend && b.status === "ok");
      const msText = effBench && effBench.p50Ms > 0 ? ` (${effBench.p50Ms.toFixed(1)} ms)` : "";
      entrySub.textContent = t("engine.entry.feelime", { backend: effShort, ms: msText });
    }
  }
  const byBackend = {};
  (accel && accel.benchmarks || []).forEach((b) => {
    byBackend[b.backend] = b;
  });
  const npuSupported = byBackend.npu && byBackend.npu.status === "ok";
  const visibleBackends = npuSupported ? ["npu", "gpu", "cpu"] : ["gpu", "cpu"];
  const sel = $("accelModeSelect");
  if (sel && accel) {
    const option = sel.querySelector(".accel-npu-option");
    if (npuSupported) {
      const npu = option || document.createElement("option");
      npu.className = "accel-npu-option";
      npu.value = "npu";
      npu.textContent = t("accel.mode.npu");
      if (!option) sel.appendChild(npu);
    } else if (option) {
      option.remove();
    }
    if (document.activeElement !== sel) sel.value = accel.mode || "auto";
  }
  const badge = $("accelEffectiveBadge");
  const devEl = $("accelDeviceSummary");
  const effEl = $("accelEffectiveText");
  const testedEl = $("accelTestedAt");
  const fbEl = $("accelFallbackNote");
  if (accel) {
    if (badge) badge.textContent = t("accel.backendShort." + (accel.effectiveBackend || "cpu"));
    if (devEl) devEl.textContent = accel.deviceSummary || "\u2014";
    if (effEl) effEl.textContent = t("accel.backend." + (accel.effectiveBackend || "cpu"));
    if (testedEl) {
      if (!accel.testedAt) {
        testedEl.textContent = t("accel.summary.never");
      } else if (accel.cacheStale) {
        testedEl.textContent = t("accel.summary.stale");
      } else {
        try {
          testedEl.textContent = new Date(accel.testedAt).toLocaleString();
        } catch (_e) {
          testedEl.textContent = String(accel.testedAt);
        }
      }
    }
    if (fbEl) {
      if (accel.fallbackReason) {
        fbEl.hidden = false;
        fbEl.textContent = t("accel.summary.fallback", { reason: accelReasonText(accel.fallbackReason) });
      } else {
        fbEl.hidden = true;
        fbEl.textContent = "";
      }
    }
  }
  const btnRun = $("btnRunAccelBench");
  const noteEl = $("accelBenchNote");
  if (btnRun) {
    btnRun.disabled = running;
    btnRun.textContent = running ? t("accel.bench.running") : accel && accel.testedAt ? t("accel.bench.rerun") : t("accel.bench.run");
  }
  if (noteEl && running) {
    noteEl.textContent = t("accel.bench.runningNote");
  }
  const listEl = $("accelBenchList");
  if (listEl && accel) {
    listEl.textContent = "";
    visibleBackends.forEach((code) => {
      const item = byBackend[code] || { backend: code, status: "not_tested" };
      const row = document.createElement("div");
      row.className = "accel-bench-item" + (accel.effectiveBackend === code ? " is-selected" : "");
      const head = document.createElement("div");
      head.className = "accel-bench-head";
      const nameSpan = document.createElement("span");
      nameSpan.className = "accel-bench-name";
      nameSpan.textContent = t("accel.backend." + code);
      if (accel.recommendedBackend === code && item.status === "ok") {
        const rec = document.createElement("span");
        rec.className = "accel-pill ok";
        rec.textContent = t("accel.bench.recommended");
        nameSpan.appendChild(rec);
      }
      const statusPill = document.createElement("span");
      const st = item.status || "not_tested";
      const pillClass = st === "ok" ? "ok" : st === "crashed" || st === "accuracy_fail" || st === "error" ? "err" : "warn";
      statusPill.className = "accel-pill " + pillClass;
      statusPill.textContent = t("accel.status." + st);
      head.appendChild(nameSpan);
      head.appendChild(statusPill);
      row.appendChild(head);
      const metrics = document.createElement("div");
      metrics.className = "accel-bench-metrics";
      if (st === "ok") {
        metrics.textContent = code === "cpu" ? t("accel.bench.metricsCpu", {
          p50: Number(item.p50Ms || 0).toFixed(1),
          p95: Number(item.p95Ms || 0).toFixed(1),
          load: Number(item.loadMs || 0).toFixed(0)
        }) : t("accel.bench.metrics", {
          p50: Number(item.p50Ms || 0).toFixed(1),
          p95: Number(item.p95Ms || 0).toFixed(1),
          first: Number(item.firstRunMs || 0).toFixed(0),
          cos: Number(item.cosSim || 0).toFixed(4)
        });
      } else if (item.reason) {
        metrics.textContent = accelReasonText(item.reason);
      } else {
        metrics.textContent = t("accel.status." + st);
      }
      row.appendChild(metrics);
      listEl.appendChild(row);
    });
  }
  const blSec = $("sec-accel-blacklist");
  const blItems = $("accelBlacklistItems");
  if (blSec && blItems && accel) {
    const entries = Object.entries(accel.blacklist || {}).filter(([b]) => visibleBackends.includes(b));
    blSec.hidden = entries.length === 0;
    blItems.textContent = "";
    entries.forEach(([b, reason]) => {
      const r = document.createElement("div");
      r.className = "accel-blacklist-row";
      const k = document.createElement("strong");
      k.textContent = t("accel.backend." + b);
      const v = document.createElement("span");
      v.textContent = accelReasonText(reason);
      r.appendChild(k);
      r.appendChild(v);
      blItems.appendChild(r);
    });
  }
}
__name(renderAccel, "renderAccel");
if ($("accelModeSelect")) {
  $("accelModeSelect").addEventListener("change", (ev) => {
    call("setInferenceAccelMode", ev.target.value);
  });
}
if ($("btnRunAccelBench")) {
  $("btnRunAccelBench").addEventListener("click", () => {
    accelBenchRunning = true;
    renderAccel(lastState);
    call("runInferenceAccelBenchmark");
  });
}
if ($("btnResetAccelBlacklist")) {
  $("btnResetAccelBlacklist").addEventListener("click", () => {
    call("resetInferenceAccelBlacklist");
  });
}
let contextRerankLivePct = -1;
let contextRerankLiveSrc = "";
let contextRerankSpeedBusy = false;
const domainDictLivePct = {};
function contextSourceLabel(id) {
  if (id === "modelscope") return "ModelScope";
  if (id === "huggingface") return "Hugging Face";
  if (id === "ghproxy") return "gh-proxy";
  if (id === "github") return "GitHub";
  return id || "";
}
__name(contextSourceLabel, "contextSourceLabel");
function formatApproxSize(kb, bytes) {
  const b = Number(bytes || 0);
  if (b > 0) {
    return b >= 1048576 ? (b / 1048576).toFixed(1) + " MB" : Math.max(1, Math.round(b / 1024)) + " KB";
  }
  const k = Number(kb || 0);
  return k >= 1024 ? (k / 1024).toFixed(1) + " MB" : Math.max(1, Math.round(k)) + " KB";
}
__name(formatApproxSize, "formatApproxSize");
function isFeelimeEngineActive(state) {
  state = state || lastState || {};
  return !state.pinyinEngine || state.pinyinEngine === "feelime";
}
__name(isFeelimeEngineActive, "isFeelimeEngineActive");
function guideSwitchToFeelime(bannerId, buttonId) {
  const banner = $(bannerId);
  if (banner) {
    banner.hidden = false;
    banner.classList.add("is-highlight");
    if (typeof banner.scrollIntoView === "function") {
      banner.scrollIntoView({ behavior: "smooth", block: "nearest" });
    }
    setTimeout(() => banner.classList.remove("is-highlight"), 1200);
  }
  const btn = $(buttonId);
  if (btn && typeof btn.focus === "function") btn.focus();
}
__name(guideSwitchToFeelime, "guideSwitchToFeelime");
function renderContextRerank(state) {
  state = state || {};
  const cr = state.contextRerank;
  if (!cr) return;
  const feelimeActive = isFeelimeEngineActive(state);
  const downloading = Boolean(cr.downloading) || contextRerankLivePct >= 0;
  const pct = contextRerankLivePct >= 0 ? contextRerankLivePct : Number(cr.progress || 0);
  const installed = Boolean(cr.installed);
  const enabled = Boolean(cr.enabled);
  const card = $("sec-context-rerank");
  if (card) card.classList.toggle("is-engine-locked", !feelimeActive);
  const lockBanner = $("contextRerankRimeLock");
  if (lockBanner) lockBanner.hidden = feelimeActive;
  const badge = $("contextRerankBadge");
  if (badge) {
    if (!feelimeActive) badge.textContent = t("contextRerank.feelimeOnlyBadge");
    else if (downloading) badge.textContent = t("contextRerank.badgeDownloading");
    else if (!installed) badge.textContent = t("contextRerank.badgeNotInstalled");
    else badge.textContent = enabled ? t("contextRerank.badgeEnabled") : t("contextRerank.badgeDisabled");
  }
  const toggle = $("contextRerankOn");
  if (toggle) {
    toggle.checked = enabled;
    toggle.disabled = !feelimeActive || !installed || downloading;
  }
  const srcSel = $("contextRerankSource");
  if (srcSel && document.activeElement !== srcSel) {
    srcSel.value = cr.downloadSource || "auto";
    srcSel.disabled = !feelimeActive || downloading;
  }
  const speedBusy = Boolean(cr.speedTesting) || contextRerankSpeedBusy;
  const btnSpeed = $("btnTestContextSources");
  if (btnSpeed) {
    btnSpeed.disabled = !feelimeActive || speedBusy || downloading;
    btnSpeed.textContent = speedBusy ? t("contextRerank.testingSpeed") : t("contextRerank.testSpeed");
  }
  const speedsEl = $("contextRerankSourceSpeeds");
  if (speedsEl) {
    const speeds = cr.sourceSpeeds || {};
    const entries = Object.entries(speeds);
    if (entries.length > 0) {
      const valid = entries.filter(([, ms]) => Number(ms) > 0);
      const fastestId = valid.length ? valid.reduce((a, b) => Number(a[1]) <= Number(b[1]) ? a : b)[0] : "";
      speedsEl.hidden = false;
      speedsEl.textContent = entries.map(([id, ms]) => {
        const name = contextSourceLabel(id);
        const n = Number(ms);
        if (!(n > 0)) return `${name}: ${t("contextRerank.sourceUnreachable")}`;
        const tag = id === fastestId ? ` (${t("contextRerank.sourceFastest")})` : "";
        return `${name}: ${n} ms${tag}`;
      }).join(" \xB7 ");
    } else {
      speedsEl.hidden = true;
      speedsEl.textContent = "";
    }
  }
  const btnDl = $("btnContextRerankDownload");
  const activeSrc = contextRerankLiveSrc || cr.activeDownloadSource || "";
  if (btnDl) {
    btnDl.hidden = installed && Boolean(cr.gpuModelReady) && !downloading;
    btnDl.disabled = !feelimeActive || downloading;
    btnDl.textContent = downloading ? activeSrc ? t("contextRerank.downloadingFrom", { src: contextSourceLabel(activeSrc), pct }) : t("contextRerank.downloading", { pct }) : t(installed ? "contextRerank.downloadGpu" : "contextRerank.download");
  }
  const btnRm = $("btnContextRerankUninstall");
  if (btnRm) {
    btnRm.hidden = !installed || downloading || cr.bundled && !cr.gpuModelReady && !cr.downloaded;
    btnRm.textContent = t(cr.bundled && cr.gpuModelReady ? "contextRerank.removeGpu" : "contextRerank.uninstall");
    btnRm.disabled = !feelimeActive || downloading;
  }
  const bar = $("contextRerankBar");
  if (bar) {
    bar.hidden = !downloading;
    const inner = bar.querySelector("i");
    if (inner) inner.style.width = Math.max(0, Math.min(100, pct)) + "%";
  }
  const note = $("contextRerankNote");
  if (note) {
    if (cr.error) note.textContent = cr.error;
    else if (installed) note.textContent = t(cr.gpuModelReady ? "contextRerank.readyNote" : "contextRerank.cpuNote", { ver: cr.version || "v0.4.1" });
    else note.textContent = "";
  }
  const status = $("contextRerankStatus");
  if (status) {
    if (installed && feelimeActive && cr.activeBackend && Number(cr.lastLatencyMs || 0) > 0) {
      status.hidden = false;
      status.textContent = t("contextRerank.runtime", {
        backend: t("accel.backendShort." + cr.activeBackend),
        ms: Number(cr.lastLatencyMs).toFixed(1)
      });
    } else {
      status.hidden = true;
      status.textContent = "";
    }
  }
}
__name(renderContextRerank, "renderContextRerank");
function renderDomainDicts(state) {
  state = state || {};
  const dd = state.domainDicts;
  const feelimeActive = isFeelimeEngineActive(state) && (!dd || Boolean(dd.supported));
  const entryCard = $("sec-dict-domains-entry");
  if (entryCard) entryCard.classList.toggle("is-engine-locked", !feelimeActive);
  const entryLock = $("domainEntryRimeLock");
  if (entryLock) entryLock.hidden = feelimeActive;
  const entryBtn = $("btnOpenDomainDicts");
  if (entryBtn) entryBtn.setAttribute("aria-disabled", feelimeActive ? "false" : "true");
  const entrySub = $("domainDictsEntrySubtitle");
  if (entrySub && dd) {
    const enabledCount = (dd.items || []).filter((i) => i.enabled).length;
    entrySub.textContent = feelimeActive && enabledCount > 0 ? t("domainDict.entryActive", { count: enabledCount }) : t("domainDict.entryHint");
  }
  const pageCard = $("sec-dict-domains");
  if (pageCard) pageCard.classList.toggle("is-engine-locked", !feelimeActive);
  const pageLock = $("domainDictsRimeLock");
  if (pageLock) pageLock.hidden = feelimeActive;
  const list = $("domainDictList");
  if (!dd || !list) return;
  const isEn = String(state.uiLocale || "").toLowerCase().startsWith("en");
  list.textContent = "";
  (dd.items || []).forEach((item) => {
    const busy = Boolean(item.busy) || item.id in domainDictLivePct;
    const pct = item.id in domainDictLivePct ? domainDictLivePct[item.id] : Number(item.progress || 0);
    const card = document.createElement("div");
    card.className = "domain-dict-item" + (item.enabled && feelimeActive ? " is-enabled" : "");
    const head = document.createElement("div");
    head.className = "domain-dict-head";
    const label = document.createElement("label");
    label.className = "domain-dict-check";
    const box = document.createElement("input");
    box.type = "checkbox";
    box.checked = Boolean(item.enabled);
    box.disabled = !feelimeActive || busy;
    box.setAttribute("data-domain-id", item.id);
    box.addEventListener("change", (ev) => {
      if (!isFeelimeEngineActive(lastState)) {
        ev.target.checked = Boolean(item.enabled);
        guideSwitchToFeelime("domainDictsRimeLock", "btnDomainPageSwitchFeelime");
        return;
      }
      if (ev.target.checked && !item.installed) {
        domainDictLivePct[item.id] = 0;
        renderDomainDicts(lastState);
      }
      call("toggleDomainDict", item.id, Boolean(ev.target.checked));
    });
    const title = document.createElement("span");
    title.className = "domain-dict-title";
    title.textContent = isEn ? item.titleEn || item.id : item.titleZh || item.id;
    label.appendChild(box);
    label.appendChild(title);
    head.appendChild(label);
    if (item.installed && !busy && feelimeActive) {
      const del = document.createElement("button");
      del.type = "button";
      del.className = "btn small ghost-btn domain-dict-del";
      del.textContent = t("domainDict.delete");
      del.setAttribute("data-domain-del", item.id);
      del.addEventListener("click", () => {
        call("deleteDomainDict", item.id);
      });
      head.appendChild(del);
    }
    card.appendChild(head);
    const desc = document.createElement("div");
    desc.className = "domain-dict-desc";
    desc.textContent = isEn ? item.descEn || "" : item.descZh || "";
    card.appendChild(desc);
    const meta = document.createElement("div");
    meta.className = "domain-dict-meta";
    const sizeText = formatApproxSize(item.approxKb, item.fpyBytes);
    if (busy) {
      meta.textContent = t("domainDict.working", { pct });
    } else if (item.error) {
      meta.textContent = item.error;
    } else if (item.enabled) {
      meta.textContent = t("domainDict.enabled", { size: sizeText });
    } else if (item.installed) {
      meta.textContent = t("domainDict.installed", { size: sizeText });
    } else {
      meta.textContent = t("domainDict.notDownloaded", { size: sizeText });
    }
    card.appendChild(meta);
    list.appendChild(card);
  });
}
__name(renderDomainDicts, "renderDomainDicts");
if ($("contextRerankBody")) {
  $("contextRerankBody").addEventListener("click", (ev) => {
    if (!isFeelimeEngineActive(lastState)) {
      ev.preventDefault();
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
    }
  });
}
if ($("domainDictList")) {
  $("domainDictList").addEventListener("click", (ev) => {
    if (!isFeelimeEngineActive(lastState)) {
      ev.preventDefault();
      guideSwitchToFeelime("domainDictsRimeLock", "btnDomainPageSwitchFeelime");
    }
  });
}
if ($("btnOpenDomainDicts")) {
  $("btnOpenDomainDicts").addEventListener("click", () => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("domainEntryRimeLock", "btnDomainEntrySwitchFeelime");
      return;
    }
    showPage("domaindicts");
  });
}
["btnContextSwitchFeelime", "btnDomainEntrySwitchFeelime", "btnDomainPageSwitchFeelime"].forEach((id) => {
  if ($(id)) {
    $(id).addEventListener("click", () => {
      call("setPinyinEngine", "feelime");
    });
  }
});
if ($("contextRerankOn")) {
  $("contextRerankOn").addEventListener("change", (ev) => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
      return;
    }
    call("setContextRerankEnabled", Boolean(ev.target.checked));
  });
}
if ($("contextRerankSource")) {
  $("contextRerankSource").addEventListener("change", (ev) => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
      return;
    }
    call("setContextRerankSource", ev.target.value);
  });
}
if ($("btnTestContextSources")) {
  $("btnTestContextSources").addEventListener("click", () => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
      return;
    }
    contextRerankSpeedBusy = true;
    renderContextRerank(lastState);
    call("testContextRerankSources");
  });
}
if ($("btnContextRerankDownload")) {
  $("btnContextRerankDownload").addEventListener("click", () => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
      return;
    }
    contextRerankLivePct = 0;
    contextRerankLiveSrc = "";
    renderContextRerank(lastState);
    call("downloadContextRerankModel");
  });
}
if ($("btnContextRerankUninstall")) {
  $("btnContextRerankUninstall").addEventListener("click", () => {
    if (!isFeelimeEngineActive(lastState)) {
      guideSwitchToFeelime("contextRerankRimeLock", "btnContextSwitchFeelime");
      return;
    }
    call("uninstallContextRerankModel");
  });
}
window.Feelime.onImeGestureDeleteAll = function() {
  const el = document.activeElement;
  if (!imeGestureField(el)) return;
  const start = el.selectionStart;
  const end = el.selectionEnd;
  if (start !== end) return;
  if (start === 0) return;
  el.__imeDeleteSnapshot = el.value.slice(0, start);
  el.value = el.value.slice(start);
  el.setSelectionRange(0, 0);
  dispatchImeInput(el);
};
window.Feelime.onImeGestureRestore = function() {
  const el = document.activeElement;
  if (!imeGestureField(el)) return;
  const snap = el.__imeDeleteSnapshot;
  if (!snap) return;
  if (el.selectionStart !== 0 || el.selectionEnd !== 0) return;
  el.__imeDeleteSnapshot = null;
  el.value = snap + el.value;
  el.setSelectionRange(snap.length, snap.length);
  dispatchImeInput(el);
};
function dispatchImeInput(el) {
  if (typeof Event !== "function" || typeof el.dispatchEvent !== "function") return;
  const ev = new Event("input", { bubbles: true });
  ev.__imeGesture = true;
  el.dispatchEvent(ev);
}
__name(dispatchImeInput, "dispatchImeInput");
document.addEventListener("input", (event) => {
  if (event.__imeGesture) return;
  const el = event.target;
  if (el && el.__imeDeleteSnapshot != null) el.__imeDeleteSnapshot = null;
}, true);
document.addEventListener("focusin", (event) => {
  if (imeEditableTarget(event.target) && token) Native.imeInputFocused(true, token);
});
document.addEventListener("focusout", (event) => {
  if (imeEditableTarget(event.target) && token) Native.imeInputFocused(false, token);
});
function reportImeGestureSupport() {
  if (token) Native.imeGestureSupport(token);
}
__name(reportImeGestureSupport, "reportImeGestureSupport");
function resyncImeFocusReport() {
  if (!token) return;
  Native.imeInputFocused(imeEditableTarget(document.activeElement), token);
}
__name(resyncImeFocusReport, "resyncImeFocusReport");
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") resyncImeFocusReport();
});
window.addEventListener("pageshow", resyncImeFocusReport);
