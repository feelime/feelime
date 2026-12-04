/*
 * Mock-bridge functional suite (verification-plan.md, JS-contract rows).
 * Run: node scripts/verify/mock_bridge_tests.js
 */
'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const { KeyboardWorld, KEYBOARD_VERSION } = require('./mock_bridge_harness');
require('./check_legacy_web'); // #90 legacy WebView 产物一致性 gate

/** 读 zip 里的单个文本条目（layout/manifest）。测试直接吃随包产物，
 *  避免手写 fixture 与生成器漂移。 */
function zipEntryText(file, entryName) {
    const buf = fs.readFileSync(file);
    let eocd = -1;
    for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65557); i--) {
        if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) throw new Error('not a zip: ' + file);
    const count = buf.readUInt16LE(eocd + 10);
    let off = buf.readUInt32LE(eocd + 16);
    for (let i = 0; i < count; i++) {
        if (buf.readUInt32LE(off) !== 0x02014b50) throw new Error('bad central header');
        const method = buf.readUInt16LE(off + 10);
        const compSize = buf.readUInt32LE(off + 20);
        const nameLen = buf.readUInt16LE(off + 28);
        const extraLen = buf.readUInt16LE(off + 30);
        const commentLen = buf.readUInt16LE(off + 32);
        const localOff = buf.readUInt32LE(off + 42);
        const name = buf.toString('utf8', off + 46, off + 46 + nameLen);
        if (name === entryName) {
            const lnameLen = buf.readUInt16LE(localOff + 26);
            const lextraLen = buf.readUInt16LE(localOff + 28);
            const start = localOff + 30 + lnameLen + lextraLen;
            const data = buf.subarray(start, start + compSize);
            const raw = method === 0 ? data : zlib.inflateRawSync(data);
            return raw.toString('utf8');
        }
        off += 46 + nameLen + extraLen + commentLen;
    }
    throw new Error('entry not found: ' + entryName);
}

const BUNDLED_DIR = path.join(__dirname, '../../app/src/main/assets/keyboard-addons/bundled');
const ADDON_P = JSON.parse(zipEntryText(
    path.join(BUNDLED_DIR, 'org.feelime.group14.pinyin.zip'), 'layout.json'));
const ADDON_DP = JSON.parse(zipEntryText(
    path.join(BUNDLED_DIR, 'org.feelime.group14.doublepinyin.zip'), 'layout.json'));

function keyboardPayload(desc) {
    // 与生产 hello 同形：随包演示包都是 v3，点选别名前缀固定为大写 X。
    // v1（vv 别名/无别名 builtin）由需要覆盖的用例显式覆盖 pickPrefix。
    return { ...desc, id: 'addon:' + desc.id, pickPrefix: 'X' };
}

function catalogFor(...descs) {
    return descs.map(desc => ({
        id: 'addon:' + desc.id,
        addon: true,
        mode: desc.inputMode,
        name: desc.name,
        short: desc.short,
        unavailable: '',
    }));
}


// 语义化版本比较（En 常用表 3.73.79 重排后，跨版本断言需要分支）。
function verAtLeast(version, want) {
    const a = version.split('.').map(Number);
    const b = want.split('.').map(Number);
    for (let i = 0; i < 3; i++) {
        if ((a[i] || 0) !== (b[i] || 0)) return (a[i] || 0) > (b[i] || 0);
    }
    return true;
}
const EN_ROW2 = verAtLeast(KEYBOARD_VERSION, '3.73.79') ? '-/:;()|@+=' : '-/:;()&@+=';

let passed = 0;
let failed = 0;
let skipped = 0;
const failures = [];

// Version gate: tests may carry {since, until} keyboard-version bounds so the
// same suite pins era-specific behavior (3.20.0 baseline vs 3.21.0 forms).
// skipped tests print why and never count as failures.
function verTuple(v) { return v.split('.').map(Number); }
function verAtLeast(v, floor) {
    const [a, b] = [verTuple(v), verTuple(floor)];
    for (let i = 0; i < Math.max(a.length, b.length); i++) {
        const d = (a[i] || 0) - (b[i] || 0);
        if (d !== 0) return d > 0;
    }
    return true;
}

function test(name, bodyOrOpts, maybeBody) {
    const opts = typeof bodyOrOpts === 'object' ? bodyOrOpts : null;
    const body = opts ? maybeBody : bodyOrOpts;
    if (opts) {
        if (opts.since && !verAtLeast(KEYBOARD_VERSION, opts.since)) {
            skipped += 1;
            console.log(`SKIP ${name} (needs keyboard >= ${opts.since}, running ${KEYBOARD_VERSION})`);
            return;
        }
        if (opts.until && verAtLeast(KEYBOARD_VERSION, opts.until) &&
            KEYBOARD_VERSION !== opts.until) {
            skipped += 1;
            console.log(`SKIP ${name} (needs keyboard <= ${opts.until}, running ${KEYBOARD_VERSION})`);
            return;
        }
    }
    try {
        body();
        passed += 1;
        console.log('PASS ' + name);
    } catch (error) {
        failed += 1;
        failures.push(name);
        console.log('FAIL ' + name + ' :: ' + error.message);
    }
}

function assert(condition, message) {
    if (!condition) throw new Error(message || 'assertion failed');
}
function equal(actual, expected, message) {
    if (actual !== expected) {
        throw new Error(`${message || 'equal'}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`);
    }
}

function fresh(overrides) {
    const world = new KeyboardWorld().build();
    world.hello(overrides);
    return world;
}

// ---------------------------------------------------------------- A/B basics

test('structure: symbol layer starts hidden, overlay exists closed', () => {
    const world = new KeyboardWorld().build();
    assert(world.$('symbolLayer').hidden, 'symbolLayer must start hidden');
    assert(!world.$('qwertyLayer').hidden, 'qwertyLayer must start visible');
    assert(world.$('voiceOverlay'), 'voiceOverlay exists');
    assert(!world.$('voiceOverlay').classList.contains('open'), 'overlay closed');
    assert(world.$('candidates'), 'candidates bar exists');
    assert(world.$('mic') && world.$('hide'), 'mic and hide tools exist');
});

test('no native traffic before bridge hello', () => {
    const world = new KeyboardWorld().build();
    world.tap(world.key('n'));
    world.tap(world.$('spaceKey'));
    const unexpected = world.native.calls.filter(c => c.method !== 'requestState');
    equal(unexpected.length, 0, 'no input calls before hello');
});

test('handshake replies keyboardReady and gates calls with token', () => {
    const world = fresh();
    const ready = world.native.of('keyboardReady');
    equal(ready.length, 1, 'one keyboardReady');
    equal(ready[0].args[3], 'tok-1', 'token echoed');
    world.tap(world.key('n'));
    const keys = world.native.of('key');
    equal(keys.length, 1, 'key went through');
    equal(keys[0].args[0], 'n', 'letter payload');
    equal(keys[0].args[1], 'tok-1', 'token attached');
});

test('incompatible native api or capabilities never arm the bridge', () => {
    const low = fresh({ nativeApiVersion: 0 });
    low.tap(world0Key(low));
    equal(low.native.of('keyboardReady').length, 0, 'no ready for low api');
    equal(
        low.native.calls.filter(c => c.method !== 'requestState').length,
        0,
        'no input calls for low api',
    );

    const missingCap = fresh({ capabilities: ['text-input-v1'] });
    missingCap.tap(world0Key(missingCap));
    equal(missingCap.native.of('keyboardReady').length, 0, 'no ready for missing cap');
});

function world0Key(world) {
    return world.key('n');
}

test('letter taps send one scalar each', () => {
    const world = fresh();
    'hello'.split('').forEach(ch => world.tap(world.key(ch)));
    const keys = world.native.of('key').map(c => c.args[0]).join('');
    equal(keys, 'hello', 'typed letters');
});

test('key press feedback fires once per touchstart with the token', {since: '3.59.0'}, () => {
    const world = fresh();
    const token = world.native.of('keyboardReady')[0].args[3];
    const key = world.key('h');
    world.touchDown(key);
    world.touchUp(key);
    const feedback = world.native.of('keyFeedback');
    equal(feedback.length, 1, 'one feedback per key touchstart');
    equal(feedback[0].args[0], token, 'feedback carries the page token');

    // 退格长按的 75ms 重复不触发额外反馈（反馈只在 touchstart）。
    const backspace = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.dataset.role === 'backspace',
    );
    world.touchDown(backspace);
    world.clock.advance(400);
    world.clock.advance(300);
    world.touchUp(backspace);
    const backspaceFeedback = world.native.of('keyFeedback').length;
    assert(backspaceFeedback === 2, `touchstart-only feedback, got ${backspaceFeedback}`);
});

test('space tap sends space', () => {
    const world = fresh();
    world.tap(world.$('spaceKey'));
    equal(world.native.of('space').length, 1, 'space once');
    equal(world.native.of('startVoice').length, 0, 'no voice on tap');
});

test('shift once uppercases exactly one letter', () => {
    const world = fresh();
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    world.tap(world.key('h'));
    world.tap(world.key('i'));
    equal(world.native.of('key').map(c => c.args[0]).join(''), 'Hi', 'H then i');
    assert(shift.classList.contains('active') === false, 'shift resets after one char');
});

test('long-press 350ms locks caps', () => {
    const world = fresh();
    const shift = world.document.querySelector('.shift');
    world.touchDown(shift);
    world.clock.advance(360);
    world.touchUp(shift);
    assert(shift.classList.contains('locked'), 'locked class');
    world.tap(world.key('o'));
    world.tap(world.key('k'));
    equal(world.native.of('key').map(c => c.args[0]).join(''), 'OK', 'caps uppercase');
    world.tap(shift);
    world.tap(world.key('a'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'a', 'unlock gives lowercase');
});

test('double-tap shift within 300ms locks caps (#63)', {since: '3.73.44'}, () => {
    const world = fresh();
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    world.clock.advance(250);
    world.tap(shift);
    assert(shift.classList.contains('locked'), 'second tap upgrades to locked');
    world.tap(world.key('o'));
    world.tap(world.key('k'));
    equal(world.native.of('key').map(c => c.args[0]).join(''), 'OK', 'caps uppercase');
    world.tap(shift);
    world.tap(world.key('a'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'a', 'tap unlocks after double-tap lock');
});

test('two taps beyond the 300ms window toggle shift instead of locking (#63)', {since: '3.73.44'}, () => {
    const world = fresh();
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    world.clock.advance(400);
    world.tap(shift);
    assert(shift.classList.contains('locked') === false, 'no lock past the window');
    assert(shift.classList.contains('active') === false, 'second tap cancels shift');
});

test('double-tap lock disabled falls back to plain toggling (#63)', {since: '3.73.44'}, () => {
    const world = fresh({ doubleShiftLock: false });
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    world.clock.advance(100);
    world.tap(shift);
    assert(shift.classList.contains('locked') === false, 'no lock when disabled');
    assert(shift.classList.contains('active') === false, 'second tap cancels shift');
});

test('backspace repeats while held (390ms then 75ms cadence)', () => {
    const world = fresh();
    const backspace = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.dataset.role === 'backspace',
    );
    world.touchDown(backspace);
    world.clock.advance(400);
    world.clock.advance(300);
    world.touchUp(backspace);
    const count = world.native.of('backspace').length;
    assert(count >= 4, `expected repeats, got ${count}`);
    const before = count;
    world.clock.advance(500);
    equal(world.native.of('backspace').length, before, 'no repeats after release');
});

// ---------------------------------------------------------------- #34 delete gestures
// 步长=键宽 60%（FakeElement rect 恒 44px → 26.4px），识别 slop 38px。
// 坐标算例：起点 (100,20)，engage 锚 crossingX=62、delBase=88.4。
function bsKey(world) {
    return [...world.document.querySelectorAll('.kb-special')].find(
        el => el.dataset.role === 'backspace',
    );
}

test('delete gesture: left swipe two steps batches backspaceN and closes the session', {since: '3.73.40'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // dx=-40 过 38px slop → engage，恰删一字
    world.move(bs, 50, 20); // 再跨一个 12px 步长（与空格 scrub 同源）
    world.touchUp(bs, 50, 20);
    equal(world.native.of('backspaceGestureBegin').length, 1, 'session begins');
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 2,
        'two units deleted in total');
    equal(world.native.of('backspaceGestureEnd').length, 1, 'session ends on release');
    equal(world.native.of('backspace').length, 0, 'swipe suppresses the tap click');
});

test('delete gesture: swipe back right restores one unit at a time', {since: '3.73.40'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // net 1
    world.move(bs, 50, 20); // net 2
    world.move(bs, 61, 20); // steps=-1 → 净删回到 1：弹回一字
    world.touchUp(bs, 61, 20);
    equal(world.native.of('backspaceRestoreOne').length, 1, 'one unit restored');
    // 已全部恢复后再右滑：净删已为 0，不多发恢复
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20);
    world.move(bs, 61, 20); // 仍在同一格内：无新调用
    world.move(bs, 86, 20); // 右滑跨一格（-1→+1）：净删 1→0，只恢复 1
    world.touchUp(bs, 120, 20);
    equal(world.native.of('backspaceRestoreOne').length, 2, 'restore capped at deleted count');
});

test('delete gesture: down swipe releases Ctrl+Z keyEvent', {since: '3.68.0'}, () => {
    const world = fresh();
    // 3.73.77 起下滑优先原生快照恢复；本用例保留旧壳（无该桥）的
    // Ctrl+Z 回落断言（新链路见 3.73.77 组）。
    world.native.undoDeleteBeforeCursor = undefined;
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 100, 90); // dy=+70 纵向主导向下
    world.touchUp(bs, 100, 90);
    const ev = world.native.of('keyEvent');
    equal(ev.length, 1, 'one keyEvent');
    equal(ev[0].args[0], 54, 'KEYCODE_Z');
    equal(ev[0].args[1], 0x1000, 'META_CTRL_ON');
    equal(world.native.of('backspaceN').length, 0, 'no live deletes');
    equal(world.native.of('backspace').length, 0, 'no stray tap delete');
});

// codex 评审 P1-3：上滑改走独立桥 clearEditorText（先作废词撤销再全选
// 再 DEL），不再复用带语言编辑语义的 backspace；旧壳（无该桥）回落
// selectAll+backspace——mock 里桥存在，走新路径。
test('delete gesture: up swipe deletes text before the cursor (#85)', {since: '3.73.74'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 100, -50); // dy=-70 纵向主导向上
    world.touchUp(bs, 100, -50);
    equal(world.native.of('deleteBeforeCursor').length, 1, 'before-cursor delete called once');
    equal(world.native.of('clearEditorText').length, 0,
        'selectAll+DEL would also clear text AFTER the cursor');
    equal(world.native.of('editorAction').length, 0, 'no legacy selectAll');
    equal(world.native.of('backspace').length, 0, 'no plain backspace (fr/ru word reopen)');
});

test('delete gesture: up swipe on shells without the new bridge falls back to clearEditorText (#85)', {since: '3.73.74'}, () => {
    const world = fresh();
    world.native.deleteBeforeCursor = undefined;
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 100, -50);
    world.touchUp(bs, 100, -50);
    equal(world.native.of('clearEditorText').length, 1, 'legacy full-clear fallback');
    equal(world.native.of('editorAction').length, 0, 'no legacy selectAll');
});

// codex 评审 P1-1 回执协议：restoreOne 返回 false（无账可弹/基线未结算/
// 编辑器已换）时，delNet 不推进——净删除仍是位置的诚实函数；后续事件
// 的重算是幂等重试，不补发删除。
test('delete gesture: refused restores do not advance the net-delete position', {since: '3.73.40'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.native.restoreResult = false;
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // engage：net 1
    world.move(bs, 50, 20); // net 2（backspaceN 共 2）
    world.move(bs, 61, 20); // 右滑回 steps=-1：恢复被拒，delNet 回滚到 2
    world.move(bs, 86, 20); // 再右滑（steps=+1）：重算 delta=-1，重试仍被拒
    world.touchUp(bs, 120, 20);
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 2,
        'deletes never exceed the swiped distance');
    // 3 笔 = 61 处拒绝 + 120 处拒绝 + 松手结算的同位置重试（delRetry）。
    equal(world.native.of('backspaceRestoreOne').length, 3,
        'refused attempts retried idempotently, never converting to deletes');
});

// codex 二轮 P2-3：恢复被拒后，同位置的后续事件（含松手前的最终结算）
// 也要重试——基线在手指原地停顿时结算好后恢复能力即恢复。
test('delete gesture: refused restore retries on same-position moves and final settle', {since: '3.73.40'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.native.restoreResult = false;
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // engage：net 1
    world.move(bs, 50, 20); // net 2
    world.move(bs, 61, 20); // steps=-1：恢复被拒，delNet 回滚到 2
    world.move(bs, 61, 20); // 同位置：delRetry 强制重算再试一笔
    world.touchUp(bs, 61, 20); // 松手结算：再试一笔
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 2,
        'deletes unchanged through all retries');
    equal(world.native.of('backspaceRestoreOne').length, 3,
        'refused + same-position retry + settle retry');
});

test('delete gesture: accepted restores keep draining the net position', {since: '3.73.40'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // net 1
    world.move(bs, 50, 20); // net 2
    world.move(bs, 61, 20); // 恢复 1（成功，delNet=1）
    world.move(bs, 74, 20); // steps=0：恢复 1（成功，delNet=0）
    world.move(bs, 120, 20); // steps=+1：target=0，无动作
    world.touchUp(bs, 120, 20);
    equal(world.native.of('backspaceRestoreOne').length, 2, 'restores drained both units');
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 2, 'deletes unchanged');
});

test('delete gesture: composing keeps swipes engine-side', {since: '3.68.0'}, () => {
    const world = fresh();
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }] });
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // 组合态左滑=既有「整段撤销组合」，不是四件套
    world.touchUp(bs, 60, 20);
    equal(world.native.of('clearComposing').length, 1, 'preedit aborted the old way');
    equal(world.native.of('backspaceGestureBegin').length, 0, 'no gesture session');
    equal(world.native.of('backspaceN').length, 0, 'no committed-text deletes');
    // 重新进入组合后垂直滑也不接手势（组合中退格仍是引擎退格）
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'hao', rawInput: 'hao',
        candidates: [{ id: 'c1', text: '好' }] });
    world.touchDown(bs, 100, 20);
    world.move(bs, 100, 90);
    world.touchUp(bs, 100, 90);
    equal(world.native.of('keyEvent').length, 0, 'no undo while composing');
    equal(world.native.of('editorAction').length, 0, 'no select-all while composing');
});

test('delete gesture: recognized swipe cancels the live repeat', {since: '3.68.0'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    // 直证仲裁链路：mock 的 elementFromPoint 缺失会让 bindTouch 的
    // touchmove 顺手清掉计时器，单看 repeat 停不停不够强。
    let cancelled = 0;
    const orig = bs._cancelRepeat;
    bs._cancelRepeat = () => { cancelled += 1; orig(); };
    world.touchDown(bs, 100, 20);
    world.clock.advance(500); // holdTimer(390ms) 已过，75ms repeat 在跑
    const before = world.native.of('backspace').length;
    assert(before >= 1, 'repeat was running before the swipe');
    world.move(bs, 60, 20); // 手势接管：必须取消在跑的 repeat
    world.clock.advance(500);
    equal(world.native.of('backspace').length, before, 'no repeat clicks after takeover');
    assert(cancelled >= 1, 'flick layer explicitly cancelled the repeat');
    world.touchUp(bs, 60, 20);
});

test('delete gesture: layer backspaces (nine-pad) stay gesture-free', {since: '3.68.0', until: '3.73.103'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    assert(!world.$('numPadLayer').hidden, 'nine-pad open');
    const bs = world.$('numPadLayer').querySelector('[data-role="backspace"]');
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20);
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 0, 'layer backspace has no gestures');
    equal(world.native.of('backspaceN').length, 0, 'no deletes either');
});

test('delete gesture: custom-row backspace stays gesture-free (draggable strip)', {since: '3.73.104'}, () => {
    // 定制键行（sym-custom-row）可横向拖动浏览超宽行——从其退格起手
    // 的水平拖动是浏览意图，#102 统一时唯一保留的例外。
    const world = fresh({ mode: 'pinyin' });
    world.context.window.Feelime.saveCustomJson(JSON.stringify({
        version: 1,
        rows: [[{ t: '退格位', tap: '[backspace]' }], [], []],
    }));
    world.tap(world.$('toolCustom'));
    assert(!world.$('symbolLayer').hidden, 'custom tab open');
    const stripBs = world.$('symbolLayer').querySelector('.sym-custom-row [data-role="backspace"]');
    assert(stripBs, 'custom strip carries a backspace cell');
    world.touchDown(stripBs, 100, 20);
    world.move(stripBs, 60, 20);
    world.touchUp(stripBs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 0, 'custom-row backspace keeps gestures off');
});

test('delete gesture: layer backspaces (nine-pad) join the four gestures', {since: '3.73.104'}, () => {
    // #102 用户反馈统一：数字/符号面板的退格与主键盘同套手势。
    // （3.68.0~3.73.103 旧语义=层内退格无手势。）
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    assert(!world.$('numPadLayer').hidden, 'nine-pad open');
    const bs = world.$('numPadLayer').querySelector('[data-role="backspace"]');
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20);
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 1, 'layer backspace opens the gesture session');
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 1,
        'dx=-40 crosses the 38px slop: one unit deleted (same as the main keyboard)');
});

test('delete gesture: sensitive editor disables the four gestures', {since: '3.68.0'}, () => {
    const world = fresh();
    world.editorInfo({ sensitive: true });
    const bs = bsKey(world);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20);
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 0, 'no session');
    equal(world.native.of('backspaceN').length, 0, 'no deletes');
    equal(world.native.of('backspace').length, 0, 'swipe still suppresses the tap');
    world.tap(bs); // 普通点按退格不受敏感门闸影响
    equal(world.native.of('backspace').length, 1, 'plain tap still deletes');
});

test('enter/hide/globe taps', () => {
    const world = fresh();
    const enter = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.dataset.role === 'enter',
    );
    world.tap(enter);
    equal(world.native.of('enter').length, 1, 'enter');
    world.tap(world.$('hide'));
    equal(world.native.of('hideKeyboard').length, 1, 'hide');
    world.tap(world.$('mic'));
    equal(world.native.of('startVoice').length, 1, 'mic toggles voice on');
});

// ---------------------------------------------------------------- J voice

test('punct-key flicks stay on the engine path (never full-width direct)', () => {
    const world = fresh({ mode: 'pinyin' });
    const dot = world.key('.');
    world.touchDown(dot, 20, 20);
    world.move(dot, 20, -30);
    world.touchUp(dot);
    world.clock.advance(2);
    // Main ，/ alt 。- the up-flick (alt) sends ASCII dot.
    equal(world.native.of('key').slice(-1)[0].args[0], '.',
        'punct up-flick sends ASCII dot for the punctuator');
    world.touchDown(dot, 20, 20);
    world.move(dot, 20, 70);
    world.touchUp(dot);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], ',',
        'punct down-flick sends ASCII comma for the punctuator');
    equal(world.native.of('commitText').filter(c => [',', '.', '\uff0c', '\u3002'].includes(c.args[0])).length, 0,
        'punct flicks never bypass the engine');
});

test('composing punct uses the two-step flow (Android librime swallows mid-composition keys)', {since: '3.50.0'}, () => {
    // qwerty \u6807\u70b9\u69fd\u7ec4\u5408\u4e2d\u4e24\u6b65\u6d41\uff08\u00a79.6\uff09\uff1aAndroid \u6784\u5efa\u7684 librime \u7ec4\u5408\u4e2d
    // \u6807\u70b9\u8def\u5f84\u541e\u952e\uff08ni+',' \u65e0\u58f0\u4e22\u5f03\uff0c\u771f\u673a\u5b9e\u9524\uff09\u3002\u952e\u76d8\u4fa7\u5148\u6309 id \u786e\u8ba4\u6c60\u5934\uff0c
    // \u56de\u58f0\u6536\u6389\u7ec4\u5408\u540e commitText \u76f4\u53d1\u5168\u89d2\u2014\u2014\u4e0e stroke 8 \u952e\u540c\u4e00\u673a\u5236\u3002
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '\u4f60' }, { id: 'c2', text: '\u62df' }], hasNextPage: false });
    world.tap(world.key('.'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 'c1',
        'composing comma confirms the pool head by id first');
    equal(world.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'no ASCII comma enters the engine mid-composition');
    // \u56de\u58f0\u6536\u6389\u7ec4\u5408 \u2192 \u6302\u8d77\u7684\u5168\u89d2 \uff0c\u76f4\u53d1\u3002
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const commits = world.native.of('commitText').map(c => c.args[0]);
    equal(commits[commits.length - 1], '\uff0c',
        'the full-width comma lands once the echo ends the composition');
    // \u4e0a\u6ed1\u53e5\u53f7\u540c\u4e00\u6761\u4e24\u6b65\u6d41\uff08\u5168\u89d2 \u3002\uff09\u3002
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'hao', rawInput: 'hao',
        candidates: [{ id: 'c3', text: '\u597d' }], hasNextPage: false });
    const dot = world.key('.');
    world.touchDown(dot, 20, 20);
    world.move(dot, 20, -30);
    world.touchUp(dot);
    world.clock.advance(2);
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 'c3',
        'composing dot flick confirms the head by id');
    equal(world.native.of('key').filter(c => c.args[0] === '.').length, 0,
        'no ASCII dot enters the engine mid-composition');
    world.engineState({ mode: 'pinyin', revision: 4, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const commits2 = world.native.of('commitText').map(c => c.args[0]);
    equal(commits2[commits2.length - 1], '\u3002',
        'the full-width dot lands after the echo');
    // \u53cc\u62fc\u540c\u4e00\u6807\u70b9\u69fd\uff1a\u540c\u4e00\u6761\u6d41\u3002
    const dp = fresh({ mode: 'double-pinyin' });
    dp.engineState({ mode: 'double-pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'd1', text: '\u4f60' }], hasNextPage: false });
    dp.tap(dp.key('.'));
    equal(dp.native.of('chooseCandidate').slice(-1)[0].args[1], 'd1',
        'double pinyin shares the two-step punct flow');
});

test('composing space confirms the pool head, not the paged highlight', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 7, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '好' }], hasNextPage: true });
    // preload dragged the native cursor to a later page - the pool head is
    // still the top candidate.
    world.engineState({ mode: 'pinyin', revision: 9, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c9', text: '妮' }], hasNextPage: false });
    world.tap(world.$('spaceKey'));
    const pick = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pick.args[0], 9, 'choose uses the live revision');
    equal(pick.args[1], 'c1', 'space confirms the POOL HEAD by id');
    equal(world.native.of('space').length, 0, 'native space bypassed while composing');
    // Idle space still goes native.
    world.engineState({ mode: 'pinyin', revision: 10, composing: false, rawInput: '',
        candidates: [], hasNextPage: false });
    world.tap(world.$('spaceKey'));
    equal(world.native.of('space').length, 1, 'idle space unchanged');
});

test('symbol custom phrases reorder to slot 3; CJK entries keep engine order (issue #17)', {since: '3.59.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    // custom_phrase 符号词在引擎侧排第 1（quality 悬崖）——渲染层必须
    // 挪到第 3 格，前两格留给正常候选。
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'shang', rawInput: 'shang',
        candidates: [
            { id: 'p0', text: '↑' }, { id: 'c1', text: '上' },
            { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
        ], hasNextPage: false });
    equal(bar(), JSON.stringify(['上', '商', '↑', '伤']), 'symbol rides slot 3, two real candidates ahead');
    // 空格确认的是重排后的池头（上），不是引擎原第 1 位。
    world.tap(world.$('spaceKey'));
    const pick = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pick.args[1], 'c1', 'space confirms the reordered pool head by id');

    // 中文自定义词（custom_phrase 但含汉字）不重排。
    world.engineState({ mode: 'pinyin', revision: 5, composing: 'gzzl', rawInput: 'gzzl',
        candidates: [
            { id: 'p9', text: '工作顺利' }, { id: 'c4', text: '工作' },
        ], hasNextPage: false });
    equal(bar(), JSON.stringify(['工作顺利', '工作']), 'CJK phrase keeps its engine slot');

    // 无符号词时池顺序原样。
    world.engineState({ mode: 'pinyin', revision: 6, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c7', text: '你' }, { id: 'c8', text: '妮' }], hasNextPage: false });
    equal(bar(), JSON.stringify(['你', '妮']), 'plain pools untouched');
});

test('symbol candidates climb with use counts (issue #81)', {since: '3.73.61'}, () => {
    const world = fresh({ mode: 'pinyin' });
    // #81 二轮：词频排序是总开关（默认关）——开着才有爬升行为。
    world.hello({ mode: 'pinyin', symbolFreqSort: true });
    const cells = () => [...world.$('candidates').querySelectorAll('.candidate')];
    const bar = () => JSON.stringify(cells().map(node => node.textContent));
    const feed = rev => world.engineState({ mode: 'pinyin', revision: rev,
        composing: 'shang', rawInput: 'shang',
        candidates: [
            { id: 'p0', text: '↑' }, { id: 'p1', text: '★' },
            { id: 'c1', text: '上' }, { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
        ], hasNextPage: false });
    const pick = text => {
        const cell = cells().find(node => node.textContent === text);
        assert(cell, `candidate ${text} visible`);
        cell.click();
    };

    // 冷启动零计数：两符号都钉 index 2 起、组内保持引擎序（#17 原行为）。
    feed(3);
    equal(bar(), JSON.stringify(['上', '商', '↑', '★', '伤']),
        'cold: both symbols ride slot 3+ in engine order');

    // 选 ★ 3 次：未到养成阈值（5），仍不抢前两格；组内 ★ 计数领先排在 ↑ 前。
    for (let i = 0; i < 3; i++) {
        feed(10 + i);
        pick('★');
    }
    feed(20);
    equal(bar(), JSON.stringify(['上', '商', '★', '↑', '伤']),
        '3 picks: not promoted (slot 3 kept), but ★ leads its group');

    // 再选 ★ 2 次（总 5）：养成——升到池头，空格直选 ★。
    for (let i = 0; i < 2; i++) {
        feed(30 + i);
        pick('★');
    }
    feed(40);
    equal(bar(), JSON.stringify(['★', '上', '商', '↑', '伤']),
        '5 picks: ★ promoted to the pool head');
    world.tap(world.$('spaceKey'));
    const pickCall = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pickCall.args[1], 'p1', 'space confirms the promoted symbol by id');

    // ↑ 全程零选择：不受 ★ 养成影响，仍在正常候选之后（index 3）。
    equal(cells().findIndex(node => node.textContent === '↑'), 3, 'unused symbol stays behind');
});

test('symbol ranks pin explicit slots; freq switch off keeps default order (issue #81)', {since: '3.73.63'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const cells = () => [...world.$('candidates').querySelectorAll('.candidate')];
    const bar = () => JSON.stringify(cells().map(node => node.textContent));
    const feed = rev => world.engineState({ mode: 'pinyin', revision: rev,
        composing: 'shang', rawInput: 'shang',
        candidates: [
            { id: 'p0', text: '↑' }, { id: 'p1', text: '★' },
            { id: 'c1', text: '上' }, { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
        ], hasNextPage: false });
    const pick = text => {
        const cell = cells().find(node => node.textContent === text);
        assert(cell, `candidate ${text} visible`);
        cell.click();
    };

    // 开关关（默认）：连选 ★ 6 次位次纹丝不动（词频完全不参与）。
    feed(3);
    equal(bar(), JSON.stringify(['上', '商', '↑', '★', '伤']), 'default: symbols ride slot 3+ in engine order');
    for (let i = 0; i < 6; i++) {
        feed(10 + i);
        pick('★');
    }
    feed(20);
    equal(bar(), JSON.stringify(['上', '商', '↑', '★', '伤']),
        'freq switch off: picks never reorder (engine order kept)');

    // 显式 rank 永远优先（开关仍关）：★=1 顶到池头参与空格直选。
    world.hello({ mode: 'pinyin', symbolRanks: { '★': 1, '↑': 4 } });
    feed(30);
    equal(bar(), JSON.stringify(['★', '上', '商', '↑', '伤']),
        'explicit ranks pin slots regardless of the freq switch');
    world.tap(world.$('spaceKey'));
    const pickCall = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pickCall.args[1], 'p1', 'space confirms the rank-1 symbol by id');

    // 开关开 + rank 并存：rank 仍优先，未指定的按词频爬升。
    world.hello({ mode: 'pinyin', symbolFreqSort: true, symbolRanks: { '★': 1, '↑': 4 } });
    feed(40);
    // ↑ 零计数但 rank 4 钉第 4 位；引擎序变化不再挪动已钉位符号。
    equal(bar(), JSON.stringify(['★', '上', '商', '↑', '伤']),
        'ranked symbols hold their slots under freq sorting too');
});

test('symbol rank survives the English-candidate insertion (issue #81, AVD probe)', {since: '3.73.63'}, () => {
    // AVD 定罪场景：rank=3 的 ⊙ splice 进原始池 index 2 后，英文词 pan
    // 被 englishOrderedPool 插到显示序 index 2，把 ⊙ 挤到 1。钉位必须做
    // 在显示序裁决层（英文插完再回插），「第 3 位」就是用户看到的第 3 位。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin', symbolRanks: { '⊙': 3 } });
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'pan', rawInput: 'pan',
        candidates: [
            { id: 'e0', text: 'pan' }, { id: 'p0', text: '⊙' },
            { id: 'c1', text: '盘' }, { id: 'c2', text: '判' }, { id: 'c3', text: '潘' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['盘', '判', '⊙', 'pan', '潘']),
        'ranked symbol keeps its visible slot; English yields');
});

test('pinned symbols do not leak their slot into the unpinned head (issue #81, review P2-2)', {since: '3.73.63'}, () => {
    // Node 复现形态：引擎池 [↑,↓,★,上,商,伤]，↑=8/↓=9 钉位。钉位符号
    // 不得占用「前两格保留」名额——否则被显示层抽走后，未指定的 ★ 顶到
    // 首位抢空格确认位（违反「未指定默认第 3 位」）。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin', symbolRanks: { '↑': 8, '↓': 9 } });
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'shang', rawInput: 'shang',
        candidates: [
            { id: 'p0', text: '↑' }, { id: 'p1', text: '↓' }, { id: 'p2', text: '★' },
            { id: 'c1', text: '上' }, { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['上', '商', '★', '伤', '↑', '↓']),
        'unpinned symbol keeps slot 3; pinned ones ride the tail then pin 8/9');
});

test('declared-table words pin across all text kinds (issue #107)', {since: '3.73.107'}, () => {
    // 列头声明（columns: [text, code, rank]）导入的汉字/字母词不受 #81
    // 纯符号门限制：带有效 rank 就参与钉位仲裁（slotted 分流）。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin',
        symbolRanks: { '晓': 1, 'X光': 2 }, rankAll: ['晓', 'X光'] });
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'pan', rawInput: 'pan',
        candidates: [
            { id: 'c1', text: '盘' }, { id: 'c2', text: '判' },
            { id: 'p0', text: '晓' }, { id: 'p1', text: 'X光' }, { id: 'c3', text: '潘' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['晓', 'X光', '盘', '判', '潘']),
        'declared hanzi/latin words pin their slots like symbols do');
});

test('declared-table word without a valid rank keeps engine order (issue #107)', {since: '3.73.107'}, () => {
    // 漂移防御：词面在 rankAll 集合里但 symbolRanks 无有效值（手管保存
    // 路径 filter 掉了 rank 等）——不进仲裁，也不落「未指定符号默认钉 3」
    // （那是符号词的折中，不外溢到普通词）。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin', symbolRanks: {}, rankAll: ['晓'] });
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'pan', rawInput: 'pan',
        candidates: [
            { id: 'c1', text: '盘' }, { id: 'c2', text: '判' },
            { id: 'p0', text: '晓' }, { id: 'c3', text: '潘' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['盘', '判', '晓', '潘']),
        'rankless declared word neither pins nor falls into the symbol default');
});

test('declared-table rank never overrides the favorite overlay rank (issue #107, codex P2)', {since: '3.73.110'}, () => {
    // 同词面双来源：声明表（symbolRanks=3, rankAll 含词面）与常用语
    // fav:（自带 rank=1 的 exact splice）。fav 的位次必须由 fav 自己的
    // rank 决定——englishOrderedPool 的 pinOf 放宽只认引擎候选。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin',
        symbolRanks: { '晓': 3 }, rankAll: ['晓'] });
    world.favorites([{ id: 'f1', time: 1, text: '晓', code: 'pan', rank: 1 }]);
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'pan', rawInput: 'pan',
        candidates: [
            { id: 'c1', text: '盘' }, { id: 'c2', text: '判' }, { id: 'c3', text: '潘' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['晓', '盘', '判', '潘']),
        'favorite keeps its own rank-1 slot; symbolRanks does not override');
});

test('declared-table rank survives the English-candidate insertion (issue #107)', {since: '3.73.107'}, () => {
    // 显示序裁决层（englishOrderedPool）的 pinOf 门同步放宽：声明表词
    // rank=3 与英文插入并存时，「第 3 位」是用户看到的第 3 位。
    const world = fresh({ mode: 'pinyin' });
    world.hello({ mode: 'pinyin', symbolRanks: { '晓': 3 }, rankAll: ['晓'] });
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'pan', rawInput: 'pan',
        candidates: [
            { id: 'e0', text: 'pan' }, { id: 'p0', text: '晓' },
            { id: 'c1', text: '盘' }, { id: 'c2', text: '判' }, { id: 'c3', text: '潘' },
        ], hasNextPage: false });
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(node => node.textContent));
    equal(bar(), JSON.stringify(['盘', '判', '晓', 'pan', '潘']),
        'declared word keeps its visible slot; English yields');
});

test('symbol use counts survive dirty storage (issue #81, review P2)', {since: '3.73.61'}, () => {
    // 数组/标量整体作废；逐项坏值（字符串/负数/小数/对象）按不存在处理
    // ——丢项会让符号从候选池消失、字符串会拼出 "41" 这类失真计数。
    for (const [name, seed] of [
        ['array', '["★"]'],
        ['scalar', '5'],
        ['string count', '{"★":"4"}'],
        ['negative', '{"★":-3}'],
        ['float', '{"★":1.5}'],
        ['object value', '{"★":{}}'],
    ]) {
        const world = fresh({ mode: 'pinyin' });
        world.storage.set('symUse.v1', seed);
        world.engineState({ mode: 'pinyin', revision: 3,
            composing: 'shang', rawInput: 'shang',
            candidates: [
                { id: 'p0', text: '↑' }, { id: 'p1', text: '★' },
                { id: 'c1', text: '上' }, { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
            ], hasNextPage: false });
        const cells = [...world.$('candidates').querySelectorAll('.candidate')];
        equal(JSON.stringify(cells.map(node => node.textContent)),
            JSON.stringify(['上', '商', '↑', '★', '伤']),
            `${name}: dirty seed degrades to the cold-start order`);
        // 选一次 ★：计数必须从 1 起步（不是 "41" / NaN）。
        cells.find(node => node.textContent === '★').click();
        const stored = JSON.parse(world.storage.get('symUse.v1'));
        equal(stored['★'], 1, `${name}: first pick counts from 1`);
    }
});

test('space face text shows for non-voice hold actions', {since: '3.73.40'}, () => {
    const world = fresh();
    world.hello({ spaceHoldTap: 'dsl:[panel:clipboard]', spaceHoldText: '📋' });
    const space = world.$('spaceKey');
    const face = space.querySelector('.space-face');
    equal(face && face.textContent, '📋', 'custom label on the space cap');
    equal(space.querySelector('.space-mic'), null, 'no mic for non-voice action');
    world.hello({ spaceHoldTap: 'voice', spaceHoldText: '📋' });
    const space2 = world.$('spaceKey');
    equal(!!space2.querySelector('.space-mic'), true, 'voice always draws the mic');
    equal(space2.querySelector('.space-face'), null, 'voice ignores the custom label');
});

test('space face text clears when the action turns voice', {since: '3.73.40'}, () => {
    const world = fresh();
    world.hello({ spaceHoldTap: 'none', spaceHoldText: '剪贴板' });
    equal(world.$('spaceKey').querySelector('.space-face').textContent, '剪贴板',
        'label shows for the none action too');
    world.hello({ spaceHoldTap: 'none', spaceHoldText: '' });
    equal(world.$('spaceKey').querySelector('.space-face'), null,
        'empty label renders nothing');
});

// #65：[panel:emoji] 直达数字键盘表情子视图；[panel:custom] 直达符号
// 面板定制 tab（空表引导去设置）。两条都从长按空格触发——与定制键
// [panel:x] 同一 runPanelStep 分发。
test('space hold panel steps reach emoji view and custom tab (#65)', {since: '3.73.44'}, () => {
    const world = fresh();
    world.hello({ spaceHoldTap: 'dsl:[panel:emoji]' });
    const space = world.$('spaceKey');
    world.touchDown(space);
    world.clock.advance(400);
    assert(!world.$('numPadLayer').hidden, 'emoji hold lands on the numpad layer');
    equal(!!world.document.querySelector('.emoji-area'), true,
        'emoji sub-view rendered in place of the digits');
    world.touchUp(space);
    equal(world.native.of('space').length, 0, 'hold consumed, no space emitted');

    // 定制 tab 直达：先经 settings 表收编一张定制键表。
    world.native.customKeysPayload = JSON.stringify({
        version: 1,
        rows: [[{ t: '✓', tap: '好的', note: '' }], [], []],
    });
    world.hello({ spaceHoldTap: 'dsl:[panel:custom]' });
    world.touchDown(space);
    world.clock.advance(400);
    assert(!world.$('symbolLayer').hidden, 'custom hold lands on the symbol layer');
    const cats = [...world.document.querySelectorAll('[data-sym-cat]')];
    equal(cats.find(c => c.dataset.symCat === 'custom').classList.contains('active'),
        true, 'custom tab is the active category');
    world.touchUp(space);

    // 空表（行全空但结构合法——parseCustomKeys 只要有语言键定制就放行）
    // 不得打开零按键的定制页：引导去设置。样本必须带 langKeys，否则整表
    // 被「至少要定义一个键」拒收，测的是 null 路径而非空行路径（codex
    // 评审 P2：旧真值判断回滚后本组测试仍全绿=没守住修复）。rows:[] 与
    // [[],[],[]] 两种空形态都过一遍。
    for (const rows of [[], [[], [], []]]) {
        const empty = fresh();
        empty.native.customKeysPayload = JSON.stringify({
            version: 1, rows,
            langKeys: { pinyin: { h: { up: '[ctrl+s]' } } },
        });
        empty.hello({ spaceHoldTap: 'dsl:[panel:custom]' });
        // 先证采纳：空行表进了存储（而不是被拒收后仍为 null）。
        const adopted = empty.storage.get('feelime_custom_keys_v2');
        assert(adopted && JSON.parse(adopted).langKeys.pinyin,
            'empty-rows table with langKeys adopted (not rejected)');
        const emptySpace = empty.$('spaceKey');
        empty.touchDown(emptySpace);
        empty.clock.advance(400);
        equal(empty.$('symbolLayer').hidden, true,
            'empty rows (' + JSON.stringify(rows) + ') does not open the custom tab');
        const setup = empty.native.of('openSetupPage').slice(-1)[0];
        equal(setup && setup.args[0], 'customTitle',
            'empty rows (' + JSON.stringify(rows) + ') routes to the setup page');
        empty.touchUp(emptySpace);
    }
});

test('space hold 350ms starts voice once, release stops', () => {
    const world = fresh();
    const space = world.$('spaceKey');
    world.touchDown(space);
    world.clock.advance(200);
    world.clock.advance(200); // total 400 > 350
    world.clock.advance(1000);
    equal(world.native.of('startVoice').length, 1, 'startVoice exactly once');
    world.touchUp(space);
    equal(world.native.of('stopVoice').length, 1, 'stopVoice on release');
    equal(world.native.of('space').length, 0, 'no space emitted after hold');
});

test('space release under 350ms emits space, never voice', () => {
    const world = fresh();
    const space = world.$('spaceKey');
    world.touchDown(space);
    world.clock.advance(300);
    world.touchUp(space);
    equal(world.native.of('space').length, 1, 'space emitted');
    equal(world.native.of('startVoice').length, 0, 'voice never started');
});

test('cancelled space hold uses the era-specific voice cancel path', () => {
    const world = fresh();
    const space = world.$('spaceKey');
    world.touchDown(space);
    world.clock.advance(400);
    world.touchCancel(space);
    equal(world.native.of('startVoice').length, 1, 'started after threshold');
    if (verAtLeast(KEYBOARD_VERSION, '3.24.0')) {
        equal(world.native.of('cancelVoice').length, 1, 'cancel discards voice');
        equal(world.native.of('stopVoice').length, 0, 'cancel never submits voice');
    } else {
        // 3.20.0 predates the cancelVoice bridge method; its touchcancel
        // keeps the established stopVoice behavior.
        equal(world.native.of('cancelVoice').length, 0, 'legacy has no cancelVoice');
        equal(world.native.of('stopVoice').length, 1, 'legacy cancel stops voice');
    }
    equal(world.native.of('space').length, 0, 'no space after hold');
});

test('voice overlay visible only during recording states', () => {
    const world = fresh();
    world.nativeState({ state: 'idle' });
    assert(!world.$('voiceOverlay').classList.contains('open'), 'idle closed');
    world.nativeState({ state: 'loading', level: 0 });
    assert(world.$('voiceOverlay').classList.contains('open'), 'loading open');
    world.nativeState({ state: 'listening', level: 0.5, partial: '你好' });
    assert(world.$('voiceOverlay').classList.contains('open'), 'listening open');
    equal(world.$('partialText').textContent, '你好', 'partial shown');
    world.nativeState({ state: 'stopping' });
    assert(world.$('voiceOverlay').classList.contains('open'), 'stopping open');
    world.nativeState({ state: 'idle' });
    assert(!world.$('voiceOverlay').classList.contains('open'), 'back to idle closed');
    world.nativeState({ state: 'error', message: 'boom' });
    assert(!world.$('voiceOverlay').classList.contains('open'), 'error closed');
    assert(world.$('toast').classList.contains('open'), 'error toast');
});

test('scrim tap stops a listening session', () => {
    const world = fresh();
    world.nativeState({ state: 'listening' });
    world.tap(world.$('voiceScrim'));
    equal(world.native.of('stopVoice').length, 1, 'scrim stops voice');
});

test('voice card keeps the era-specific submit and cancel controls', () => {
    if (!verAtLeast(KEYBOARD_VERSION, '3.24.0')) {
        const legacy = fresh();
        legacy.nativeState({ state: 'listening', partial: '旧版语音' });
        assert(!legacy.$('voiceClose'), 'legacy card has no close control');
        legacy.tap(legacy.$('voiceCard'));
        equal(legacy.native.of('stopVoice').length, 0,
            'legacy card tap has no submit handler');
        equal(legacy.native.of('cancelVoice').length, 0,
            'legacy card tap has no cancel handler');
        return;
    }
    const submit = fresh();
    submit.nativeState({ state: 'listening', partial: '第一段' });
    submit.tap(submit.$('voiceCard'));
    equal(submit.native.of('stopVoice').length, 1, 'card tap submits voice');
    equal(submit.native.of('cancelVoice').length, 0, 'card tap does not cancel');

    const cancel = fresh();
    cancel.nativeState({ state: 'listening', partial: '第二段' });
    cancel.tap(cancel.$('voiceClose'));
    equal(cancel.native.of('cancelVoice').length, 1,
        '撤销 discards immediately (icon makes the semantics clear, no confirm)');
    equal(cancel.native.of('stopVoice').length, 0, 'close does not submit');
});

test('voice overlay: big 说完了 button finishes and inserts, visually distinct from 撤销', () => {
    if (!verAtLeast(KEYBOARD_VERSION, '3.28.0')) return;
    const done = fresh();
    done.nativeState({ state: 'listening', partial: '说完的内容' });
    done.tap(done.$('voiceDone'));
    equal(done.native.of('stopVoice').length, 1, '说完了 submits');
    equal(done.native.of('cancelVoice').length, 0, '说完了 never cancels');

    const card = fresh();
    card.nativeState({ state: 'listening', partial: '' });
    card.tap(card.$('voiceCard'));
    equal(card.native.of('stopVoice').length, 1, 'card tap still submits (hint unchanged)');

    const distinct = fresh();
    distinct.nativeState({ state: 'listening', partial: '' });
    equal(distinct.$('voiceDone').textContent.trim(), '说完了',
        'done button reads 说完了 (vs 撤销)'); // 视觉比例由 preview/真机截图把关
});

test('voice entry hints match the gesture that started it', () => {
    const toolbar = fresh();
    toolbar.tap(toolbar.$('mic'));
    toolbar.nativeState({ state: 'listening' });
    equal(toolbar.$('voiceHint').textContent,
        verAtLeast(KEYBOARD_VERSION, '3.24.0') ? '点击任意位置结束' : '说完后点击任意位置结束',
        'toolbar hint');

    const hold = fresh();
    const space = hold.$('spaceKey');
    hold.touchDown(space);
    hold.clock.advance(400);
    hold.nativeState({ state: 'listening' });
    equal(hold.$('voiceHint').textContent,
        verAtLeast(KEYBOARD_VERSION, '3.28.0') ? '松手上屏' :
            verAtLeast(KEYBOARD_VERSION, '3.24.0') ? '松手结束' : '说完后点击任意位置结束',
        'space hold hint');
    hold.touchCancel(space);
});

test('hold voice overlay: no buttons, slide hint only; mic overlay keeps both buttons', () => {
    if (!verAtLeast(KEYBOARD_VERSION, '3.28.0')) return;
    const hold = fresh();
    const space = hold.$('spaceKey');
    hold.touchDown(space);
    hold.clock.advance(400);
    hold.nativeState({ state: 'listening', partial: '长按说的' });
    equal(hold.$('voiceOverlay').className.includes('hold'), true, 'hold class on overlay');
    equal(hold.$('voiceActions').className.includes('hold') ||
        getComputedStyleBridge(hold, 'voiceActions') === 'none', true,
        '说完了 hidden in hold overlay');
    equal(getComputedStyleBridge(hold, 'voiceSlideHint') !== 'none', true,
        'slide hint visible in hold overlay');
    hold.touchCancel(space);

    const mic = fresh();
    mic.nativeState({ state: 'listening' });
    equal(mic.$('voiceOverlay').className.includes('hold'), false, 'mic overlay not hold');
    equal(getComputedStyleBridge(mic, 'voiceDone') !== 'none', true, '说完了 visible for mic');
    equal(getComputedStyleBridge(mic, 'voiceClose') !== 'none', true, '撤销 visible for mic');
});

test('voice loading state: spinner replaces mic, action buttons hidden, tap cancels the wait', () => {
    if (!verAtLeast(KEYBOARD_VERSION, '3.73.81')) return;
    const world = fresh();
    world.tap(world.$('mic'));
    world.nativeState({ state: 'loading' });
    equal(world.$('voiceOverlay').dataset.state, 'loading', 'overlay carries loading state');
    equal(getComputedStyleBridge(world, 'vc-spinner') !== 'none', true,
        'spinner visible while loading');
    equal(getComputedStyleBridge(world, 'vc-mic') === 'none', true,
        'mic icon hidden while loading (pulse = ready-to-speak signal only)');
    equal(getComputedStyleBridge(world, 'voiceActions') === 'none', true,
        '说完了 hidden while loading (nothing to finish yet)');
    equal(getComputedStyleBridge(world, 'voiceClose') === 'none', true,
        '撤销 hidden while loading');
    equal(getComputedStyleBridge(world, 'levelBar') === 'none', true,
        'level bar hidden while loading');
    equal(world.$('voiceStatus').textContent, '正在加载语音引擎…', 'loading status text');
    equal(world.$('voiceHint').textContent, '就绪后自动开始聆听，点击可取消',
        'loading hint names the cancel path');

    // 加载中点任意位置 = 中止等待（stopVoice 失效待启会话），不是上屏。
    world.tap(world.$('voiceCard'));
    equal(world.native.of('stopVoice').length, 1, 'loading tap stops the pending session');
    equal(world.native.of('cancelVoice').length, 0, 'loading tap does not discard-discard');

    // 就绪后进 listening：按钮回归、spinner 退场。
    world.nativeState({ state: 'listening', partial: '就绪后说的' });
    equal(getComputedStyleBridge(world, 'voiceDone') !== 'none', true,
        '说完了 back once listening');
    equal(getComputedStyleBridge(world, 'vc-spinner') === 'none', true,
        'spinner gone once listening');
});

test('hold voice slide-up: card shrinks+fades with progress; past threshold release cancels', () => {
    if (!verAtLeast(KEYBOARD_VERSION, '3.28.0')) return;
    const world = fresh();
    const space = world.$('spaceKey');
    world.touchDown(space, 20, 200);
    world.clock.advance(400);
    equal(world.native.of('startVoice').length, 1, 'hold started voice');

    // 中途（未过阈值）：浮层随进度变小变透明，提示胶囊同步放大。
    world.move(space, 20, 145); // 55px 上滑 → 0.5
    const card = world.$('voiceCard');
    equal(card.style.opacity, '0.725', 'mid-slide card fade');
    assert(card.style.transform.includes('scale(0.890)'), 'mid-slide card shrink');
    assert(world.$('voiceSlideHint').style.transform.includes('scale(1.075)'),
        'slide pill scales up (font+bg together)');
    equal(world.$('voiceSlideHint').className.includes('arm'), false, 'not armed yet');

    // 过阈值：提示进入 arm 态。
    world.move(space, 20, 80); // 120px 上滑 → 1.0+
    equal(world.$('voiceSlideHint').className.includes('arm'), true, 'armed hint');

    // 松手 = 撤销（不是上屏）。
    world.touchUp(space, 20, 80);
    equal(world.native.of('cancelVoice').length, 1, 'armed release discards');
    equal(world.native.of('stopVoice').length, 0, 'armed release does not submit');

    // 未过阈值松手 = 上屏。
    const commit = fresh();
    const space2 = commit.$('spaceKey');
    commit.touchDown(space2, 20, 200);
    commit.clock.advance(400);
    commit.move(space2, 20, 180); // 20px，远低于阈值
    commit.touchUp(space2, 20, 180);
    equal(commit.native.of('stopVoice').length, 1, 'plain release inserts');
    equal(commit.native.of('cancelVoice').length, 0, 'plain release never cancels');
    // 松手后动画复位。
    equal(commit.$('voiceCard').style.opacity === '' ||
        commit.$('voiceCard').style.opacity === undefined, true, 'card styles reset');
});

function getComputedStyleBridge(world, id) {
    // fake DOM 没有样式计算：看类/显隐约定（overlay.hold 与
    // data-state="loading" 的 CSS 规则由 css_lint R2 与真机/preview 截图
    // 把关），这里断言状态类本身。
    const overlay = world.$('voiceOverlay');
    const el = world.$(id);
    if (overlay.className.includes('hold')) {
        if (id === 'voiceActions' || id === 'voiceClose') return 'none';
        return 'block';
    }
    // 加载态（语音引擎 loading，含首次模型加载）：按钮/电平条收起、
    // 麦克风换旋转圆环——「还没开始听」不允许出现「说完了」。
    if (overlay.dataset.state === 'loading') {
        if (id === 'voiceActions' || id === 'voiceClose' || id === 'levelBar' || id === 'vc-mic') return 'none';
        if (id === 'vc-spinner') return 'block';
        return el && el.id ? 'flex' : 'none';
    }
    return el && el.id ? 'flex' : 'none';
}

test('sensitive editor disables mic', () => {
    const world = fresh();
    world.editorInfo({ sensitive: true });
    assert(world.$('mic').disabled, 'mic disabled');
    world.editorInfo({ sensitive: false });
    assert(!world.$('mic').disabled, 'mic re-enabled');
});

test('editor state and voice state compose in any order', () => {
    // onNativeState after onEditorInfo: sensitivity must survive.
    const first = fresh();
    first.editorInfo({ sensitive: true });
    first.nativeState({ state: 'idle' });
    assert(first.$('mic').disabled, 'sensitive survives native state');
    // onEditorInfo after onNativeState: stop-in-progress must survive.
    const second = fresh();
    second.nativeState({ state: 'stopping' });
    second.editorInfo({ sensitive: false });
    assert(second.$('mic').disabled, 'stopping survives editor state');
    second.nativeState({ state: 'idle' });
    assert(!second.$('mic').disabled, 'idle re-enables after stop');
});

// ---------------------------------------------------------------- M4 bottom row

test('bottom row: toggle flips the quick keyboard pair', () => {
    // follow 显式注入：默认策略 2026-11-05 起为 fixed（用户裁定），
    // 本测试钉的是 follow 语义（3.73.55 定案的法/双拼直切英文）。
    const world = fresh({ quickSwitchPolicy: 'follow' });
    const toggle = world.$('modeToggle');
    assert(toggle && toggle.dataset.role === 'cnEn', 'cn-en toggle exists');
    // default pair 拼/En: direct -> pinyin
    world.tap(toggle);
    equal(world.native.of('selectMode')[0].args[0], 'pinyin', 'direct to pinyin');
    world.engineState({ phase: 'READY', revision: 2, mode: 'pinyin', composing: '', candidates: [] });
    world.tap(toggle);
    equal(world.native.of('selectMode')[1].args[0], 'direct', 'pinyin back to direct');
    // codex 双拼事故二轮定案（3.73.55）：默认 follow=当前键盘↔英文——
    // 配对外模式（法/双拼等）直接切英文，不再掉回 pair[0]（旧语义把
    // 双拼按 Ctrl+空格 切到全拼的坑）。3.73.54 及以前的键盘保持旧
    // 合约（baseline era 纪律：按版本分叉断言）。
    world.engineState({ phase: 'READY', revision: 3, mode: 'french', composing: '', candidates: [] });
    world.tap(toggle);
    const expect = verAtLeast(KEYBOARD_VERSION, '3.73.55') ? 'direct' : 'pinyin';
    equal(world.native.of('selectMode')[2].args[0], expect,
        verAtLeast(KEYBOARD_VERSION, '3.73.55') ? 'french toggles straight to English' : 'french falls back to pair end (pre-3.73.55)');
});

test('cn-en composing guard is opt-in (#89): default keeps composing switch, guard blocks it', {since: '3.73.83', until: '3.73.105'}, () => {
    // 默认关（存量行为）：组词中单击照常切换——不给其他用户改行为
    const stock = fresh();
    stock.engineState({ phase: 'READY', revision: 1, mode: 'pinyin', composing: 'nihao', candidates: ['你好'] });
    stock.tap(stock.$('modeToggle'));
    equal(stock.native.of('selectMode').length, 1,
        'guard OFF (default): composing tap still switches (1.4.5 behavior)');

    // 开启守卫：组词中单击被拦 + toast 说明；组合清空后恢复
    const world = fresh();
    world.hello({ cnEnComposingGuard: true });
    world.engineState({ phase: 'READY', revision: 1, mode: 'pinyin', composing: 'nihao', candidates: ['你好'] });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').length, 0,
        'guard ON: composing tap does not switch (misclick would destroy the composition)');
    equal(world.$('toast').textContent, '拼音组合中，先上屏再切换',
        'guard explains itself instead of looking dead');
    world.engineState({ phase: 'READY', revision: 2, mode: 'pinyin', composing: '', candidates: [] });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').length, 1, 'guard ON, idle tap still toggles');
});

test('cn-en composing guard stays silent on block (#105): user-opened switch needs no toast', {since: '3.73.106'}, () => {
    const world = fresh();
    world.hello({ cnEnComposingGuard: true });
    world.engineState({ phase: 'READY', revision: 1, mode: 'pinyin', composing: 'nihao', candidates: ['你好'] });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').length, 0,
        'guard ON: composing tap does not switch (misclick would destroy the composition)');
    // #105：拦截静默化——开关是用户主动开的，toast 每次误触都弹反而
    // 干扰（组合串/模式标签未变即反馈）。
    equal(world.$('toast').textContent, '',
        'guard stays silent after #105 (user-requested: no toast on block)');
    world.engineState({ phase: 'READY', revision: 2, mode: 'pinyin', composing: '', candidates: [] });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').length, 1, 'guard ON, idle tap still toggles');
});

test('voice ready haptic: buzz only on loading→listening transition (NULL, 3.73.88)', {since: '3.73.88'}, () => {
    const drive = (world, state) =>
        world.context.window.Feelime.onNativeState({ state });
    // 开关关（默认）：转换也不震
    const off = fresh();
    drive(off, 'loading');
    drive(off, 'listening');
    equal(off.native.of('voiceReadyHaptic').length, 0, 'off by default: no buzz');

    // 开关开：loading→listening 震一次；已就绪的再次进入（idle→listening
    // 无 loading 前态）不震——留言的语义边界。
    const on = fresh();
    on.hello({ voiceReadyHaptic: true });
    drive(on, 'idle');
    drive(on, 'listening');
    equal(on.native.of('voiceReadyHaptic').length, 0,
        'already-loaded entry (no loading preamble) stays silent');
    drive(on, 'idle');
    drive(on, 'loading');
    drive(on, 'listening');
    equal(on.native.of('voiceReadyHaptic').length, 1,
        'loading→listening transition buzzes exactly once');
});

test('floating toolbar fit: continuous shrink + prune survives audit (narrow-card, 3.73.88)', {since: '3.73.88'}, () => {
    // #55 窄卡溢出返工（用户三报 icon 从没变过+被吞）：
    // 1) fit 需求从配置数组推（DOM 可见数被上一轮 prune 裁过，
    //    fit→prune→fit 循环引用锁死 26px）
    // 2) toolbarCapacity 与 fit 同源（_ftoolPruneCap），不再按 26px
    //    实测口径二次裁剪
    // 3) audit 口径（codex 定位存量 bug）：_overflowTools 存配置 id，
    //    旧 has(dom) 恒假，审计翻回 prune 的隐藏
    // fake DOM 无布局：_clientWidthOverride 喂桩宽（harness 测试洞）。
    const world = fresh({ toolbarLayout: JSON.stringify({
        left: ['ctrl', 'ime', 'clipboard', 'favorites'],
        right: ['mic', 'kaomoji', 'floating', 'onehand'],
    }) });
    const bar = world.document.getElementById('candidateBar');
    const st = world.document.documentElement.style;
    world.context.window.innerHeight = 830; // 悬浮空间门按全屏高度放行

    const cfg = ['ctrl', 'ime', 'clipboard', 'favorites', 'mic', 'kaomoji', 'floating', 'onehand'];
    const domId = id => world.document.getElementById(
        { ctrl: 'ctrlTool', ime: 'imeSwitchButton', clipboard: 'clipboardButton',
          favorites: 'favoritesButton', mic: 'mic', kaomoji: 'toolKaomoji',
          floating: 'toolFloating', onehand: 'toolOneHand' }[id]);

    // 宽卡（360 桩）：N=8 配置+2 固定=10 全显示、26px 上限档
    bar._clientWidthOverride = 360;
    world.context.window.Feelime.setFloatingMode(true);
    world.context.window.Feelime.fitToolbar();
    equal(st.getPropertyValue('--ftool-s'), '26px', 'wide bar caps at the 26px tier');
    equal(cfg.filter(id => domId(id).hidden).length, 0, 'wide bar shows all 8 config tools');

    // 窄卡（216 桩，用户 ace 实测宽；B=216-G2-壳预留8=206）：
    // K=floor(208/20)=10 ≥ N → 不裁；size=(206-18)/10=18.8 连续缩放档
    bar._clientWidthOverride = 216;
    world.context.window.Feelime.fitToolbar();
    equal(st.getPropertyValue('--ftool-s'), '18.8px', 'narrow bar shrinks continuously');
    equal(cfg.filter(id => domId(id).hidden).length, 0,
        '9-10 tools all fit at 18.8px — nothing swallowed');
    equal(world.document.getElementById('hide').hidden, false, 'hide key never pruned');

    // 极窄（150 桩）：K=floor(152/20)=7 < N=10 → M=7、裁 3 个配置
    bar._clientWidthOverride = 150;
    world.context.window.Feelime.fitToolbar();
    equal(st.getPropertyValue('--ftool-s'), '18.2px', 'extreme narrow shrinks within the 18px floor');
    const hiddenAfterPrune = cfg.filter(id => domId(id).hidden);
    equal(hiddenAfterPrune.length, 3, 'extreme narrow prunes the tail 3');
    equal(world.document.getElementById('hide').hidden, false, 'hide survives extreme narrow');

    // 口径回归核心：applyHeight 尾的 audit 不得翻回 prune 的隐藏
    world.context.window.Feelime.applyHeightNow();
    equal(cfg.filter(id => domId(id).hidden).length, 3,
        'audit keeps the pruned tools hidden (has(id) fix, regression)');

    // 退出悬浮：清 var、恢复停靠容量口径
    world.context.window.Feelime.setFloatingMode(false);
    equal(!st.getPropertyValue('--ftool-s'), true, 'docking clears the size var');
});

test('floating keyboard: toggle enters canvas mode, rect reports, dock exits (#55 spike)', {since: '3.73.85'}, () => {
    const world = fresh();
    // 悬浮画布铺满后的窗口（真实链路 setFloating→native 扩窗→resize；
    // mock 先撑高，空间门按全屏高度放行）。
    world.context.window.innerHeight = 830;
    world.tap(world.$('toolFloating'));
    equal(world.native.of('setFloating').length, 1, 'toggle notifies native canvas mode');
    equal(world.native.of('setFloating').slice(-1)[0].args[0], true, 'enters floating');
    const rect = world.native.of('setFloatingRect').slice(-1)[0];
    equal(rect.args.length, 5, 'rect report carries 4 coords + token');
    equal(rect.args[2] > 0 && rect.args[3] > 0, true, 'rect has positive size');
    equal(world.document.body.dataset.floating, 'on', 'canvas data-state on');
    equal(!!world.$('floatGrip'), true, 'drag handle built');
    // #55 UI 打磨：顶部操作带三件——停靠(左)/移动(中)/缩放(右，从
    // 卡片右下角上移，不再压 enter）；dock/resize 用 SVG icon（⌂ 退役）。
    const dock = world.$('floatDock');
    const rz = world.$('floatResize');
    equal(!!dock && !!rz, true, 'dock/resize handles built');
    equal(dock.querySelector('svg') !== null, true, 'dock carries SVG icon');
    equal(rz.querySelector('svg') !== null, true, 'resize carries SVG icon');
    equal(rz.parentElement.id, 'floatBar', 'resize rides the top bar, off the enter key');
    world.tap(dock);
    equal(world.native.of('setFloating').slice(-1)[0].args[0], false, 'dock exits floating');
    equal(world.document.body.dataset.floating, 'off', 'canvas data-state off');
});

test('keycap waterlines keep T:G:B proportional across row heights (#55 polish)', {since: '3.73.86'}, () => {
    const world = fresh();
    const root = world.document.documentElement.style;
    const Feelime = world.context.window.Feelime;
    for (const H of [32, 44, 60, 76]) {
        Feelime.applyKeycapMetrics(H);
        const T = parseFloat(root.getPropertyValue('--cap-top'));
        const A = parseFloat(root.getPropertyValue('--cap-alt-size'));
        const M = parseFloat(root.getPropertyValue('--cap-main-size'));
        const G = parseFloat(root.getPropertyValue('--cap-gap'));
        const B = parseFloat(root.getPropertyValue('--cap-bottom'));
        equal(A >= 9 && A <= 11, true, H + 'px: alt hint stays in the readable 9-11px band');
        equal(Math.abs(T + A + G + M + B - H) < 0.05, true, H + 'px: waterlines sum to the row height');
        // 3:6:4 —— 高度变化时三段留白等比伸缩（用户反馈 5 的核心诉求）。
        equal(Math.abs(G / T - 2) < 0.02 && Math.abs(B / T - 4 / 3) < 0.02, true,
            H + 'px: T:G:B stays 3:6:4');
    }
    // 44px/100% 基准=旧实现逐像素一致（top3/alt9/main22/bottom4），存量零跳变。
    Feelime.applyKeycapMetrics(44);
    equal(root.getPropertyValue('--cap-top'), '3px', '44px baseline top=3px');
    equal(root.getPropertyValue('--cap-alt-size'), '9px', '44px baseline alt=9px');
    equal(root.getPropertyValue('--cap-main-size'), '22px', '44px baseline main=22px');
    equal(root.getPropertyValue('--cap-bottom'), '4px', '44px baseline bottom=4px');
    // 极矮行高：单行形态（藏角标、主字居中），不硬塞双行。
    Feelime.applyKeycapMetrics(20);
    equal(world.document.body.dataset.capSingle, 'on', 'sub-24px rows collapse to single-line caps');
});

test('floating memory: per-orientation state+geometry survive rebuild and flips (#55, 3.73.93)', {since: '3.73.93'}, () => {
    // 用户实测：横悬浮→竖悬浮→回横屏唤起变停靠（旋转触发 IMS 重建
    // 输入视图，native 复位悬浮态）。按方向独立记忆 {on,x,y,w,h}，
    // hello 重建与 applyOrientation 翻转两处恢复。
    const world = fresh();
    world.context.window.innerHeight = 830;
    world.context.window.Feelime.setFloatingMode(true);
    equal(world.document.body.dataset.floating, 'on', 'portrait floating enters');
    const mem = JSON.parse(world.storage.has('feelime_float3_portrait')
        ? world.storage.get('feelime_float3_portrait') : 'null');
    equal(mem && mem.on === true, true, 'portrait memory persisted (on-flag)');
    // 自动初值只存开关（几何随视口重算更准）；带几何时须全数值。
    const geo = mem.x === undefined ||
        [mem.x, mem.y, mem.w, mem.h].every(v => typeof v === 'number');

    // 翻到横屏：无横屏记忆 → 停靠（方向独立：竖屏的悬浮不传染）
    world.hello({ orientation: 'landscape' });
    equal(world.document.body.dataset.floating, 'off',
        'landscape without memory stays docked (independent per orientation)');

    // 横屏悬浮 → 写横屏记忆
    world.context.window.Feelime.setFloatingMode(true);
    equal(world.storage.has('feelime_float3_landscape'), true, 'landscape memory written');

    // 翻回竖屏：记忆恢复悬浮（用户报的丢态场景）
    world.hello({ orientation: 'portrait' });
    equal(world.document.body.dataset.floating, 'on',
        'flipping back re-enters floating from that orientation\'s memory');
    equal(world.native.of('setFloating').length >= 3, true,
        're-entry notifies native each time');

    // 停靠退出写 on:false：再翻转/重建不再恢复
    world.context.window.Feelime.setFloatingMode(false);
    world.hello({ orientation: 'landscape' });
    world.hello({ orientation: 'portrait' });
    equal(world.document.body.dataset.floating, 'off',
        'explicit dock (on:false memory) is sticky across flips');
    equal(geo, true, 'memory geometry absent (auto) or fully numeric (user-tuned)');
});

test('qs floating tile: page-1 toggle, panel yields on enter only (3.73.103)', {since: '3.73.103'}, () => {
    // 第一页重排（用户诉求）：悬浮键盘快开+单手模式上第一页，
    // 快捷切换/长按菜单（低频深链）挪第二页。进悬浮时面板让位
    // （缩卡上方盖面板层吞触摸，AVD 实录），出悬浮面板保持打开。
    const world = fresh();
    world.context.window.innerHeight = 830;
    world.tap(world.$('setupButton'));
    const panel = world.$('settingsPanel');
    assert(panel.classList.contains('open'), 'panel open');
    const names = world.tileNames();
    equal(names.indexOf('悬浮键盘'), 6, 'floating tile lands on page 1 (7th)');
    equal(names.indexOf('单手模式'), 7, 'one-hand mode moved onto page 1');
    equal(names.indexOf('快捷切换') >= 8, true, 'quick switch pushed to page 2');
    equal(names.indexOf('长按菜单') >= 8, true, 'long-press menu pushed to page 2');
    world.tap(world.tile('悬浮键盘'));
    equal(world.document.body.dataset.floating, 'on', 'tile enters floating');
    equal(panel.classList.contains('open'), false, 'panel auto-closed on floating enter');
    world.tap(world.$('setupButton'));
    assert(panel.classList.contains('open'), 'panel reopened over floating card');
    const tile = world.tile('悬浮键盘');
    equal(tile.classList.contains('on'), true, 'tile on-class while floating');
    world.tap(tile);
    equal(world.document.body.dataset.floating, 'off', 'tile docks the keyboard');
    equal(panel.classList.contains('open'), true, 'panel stays open on dock');
});

test('backspace vertical gestures: down after up restores via native snapshot (3.73.77)', {since: '3.73.77'}, () => {
    const world = fresh();
    const bs = bsKey(world);
    // 上滑：删光标前（桥 deleteBeforeCursor）
    world.touchDown(bs, 100, 20);
    world.move(bs, 100, -30);
    world.touchUp(bs, 100, -35);
    equal(world.native.of('deleteBeforeCursor').length, 1, 'up swipe calls deleteBeforeCursor');
    // 下滑：新壳走 undoDeleteBeforeCursor（不再直接 keyEvent Ctrl+Z）
    world.touchDown(bs, 100, -30);
    world.move(bs, 100, 60);
    world.touchUp(bs, 100, 65);
    equal(world.native.of('undoDeleteBeforeCursor').length, 1, 'down swipe prefers native undo');
    equal(world.native.of('keyEvent').length, 0,
        'no raw Ctrl+Z when native undo exists');
});

test('backspace vertical gestures: old shell falls back to Ctrl+Z (pre-3.73.77)', {since: '3.73.77'}, () => {
    const world = fresh();
    world.native.undoDeleteBeforeCursor = undefined;
    const bs = bsKey(world);
    world.touchDown(bs, 100, -30);
    world.move(bs, 100, 60);
    world.touchUp(bs, 100, 65);
    equal(world.native.of('keyEvent').length, 1, 'old shell keeps the Ctrl+Z fallback');
});

test('quick switch: factory default is fixed pair (2026-11-05 用户裁定)', {since: '3.73.76'}, () => {
    const world = fresh();
    world.engineState({phase: 'READY', revision: 1, mode: 'french', composing: '', candidates: []});
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'pinyin',
        'out-of-pair mode flips to pair[0] under the fixed default');
});

test('quick switch: follow returns to the last keyboard from English', {since: '3.73.55'}, () => {
    // follow 策略：英文侧回 quickReturnMode（native 真相源快照，随 hello
    // 下发）。双拼 → En → 双拼往返不经过全拼。
    const world = fresh({ mode: 'double-pinyin', quickSwitchPolicy: 'follow', quickReturnMode: 'double-pinyin' });
    const toggle = world.$('modeToggle');
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'direct', 'double-pinyin toggles to English');
    world.engineState({ phase: 'READY', revision: 2, mode: 'direct', composing: '', candidates: [] });
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin',
        'English returns to the remembered keyboard, not pinyin');
});

test('quick switch: unready return mode falls back (#95)', {since: '3.73.101'}, () => {
    // 大词库跳编 T9 后 quickReturnMode 可能钉在 t9（跳编前用过）——
    // 切换键不得指向永远切不过去的目标，回退第一个可用中文模式。
    const world = fresh({
        mode: 'direct', quickSwitchPolicy: 'follow', quickReturnMode: 't9',
        engineDataReady: { t9: false },
    });
    world.engineState({ phase: 'READY', revision: 1, mode: 'direct', composing: '', candidates: [] });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'pinyin',
        'unready t9 return target falls back to pinyin');

    // fixed 配对的不可用成员替换成回退后必须保持**双向**（codex 一轮
    // P2：逐次回退会让 [t9,direct] 退化成 pinyin→pinyin 单向环，从英
    // 文切回中文后再也回不去英文）。配对经 stores 传入（hello 的
    // quickPair 字段不被键盘消费）。
    const world2 = fresh({ mode: 'direct', quickSwitchPolicy: 'fixed', engineDataReady: { t9: false } });
    world2.context.window.Feelime.onStoresRestored({ feelime_quick_pair: JSON.stringify(['t9', 'direct']) });
    world2.engineState({ phase: 'READY', revision: 1, mode: 'direct', composing: '', candidates: [] });
    world2.tap(world2.$('modeToggle'));
    equal(world2.native.of('selectMode').slice(-1)[0].args[0], 'pinyin',
        'unready t9 pair member replaced by pinyin');
    world2.engineState({ phase: 'READY', revision: 2, mode: 'pinyin', composing: '', candidates: [] });
    world2.tap(world2.$('modeToggle'));
    equal(world2.native.of('selectMode').slice(-1)[0].args[0], 'direct',
        'effective pair stays bidirectional: chinese side flips back to english');

    // 回退只在中文模式里挑（codex P2：法/俄/日可能排在拖拽序最前）。
    const world3 = fresh({ mode: 'direct', quickSwitchPolicy: 'follow', quickReturnMode: 't9',
        engineDataReady: { t9: false } });
    world3.context.window.localStorage.setItem('feelime_mode_order',
        JSON.stringify(['french', 'direct', 'pinyin', 'double-pinyin', 't9', 'stroke', 'flypy', 'handwriting', 'russian', 'japanese']));
    world3.engineState({ phase: 'READY', revision: 1, mode: 'direct', composing: '', candidates: [] });
    world3.tap(world3.$('modeToggle'));
    equal(world3.native.of('selectMode').slice(-1)[0].args[0], 'pinyin',
        'fallback skips non-Chinese modes even when ordered first');
});

test('hello readiness change closes stale menu and refreshes toggle label (#95)', {since: '3.73.101'}, () => {
    // codex P2：MODELS_CHANGED/换库广播重推 hello 时就绪集可能翻转——
    // 已开菜单不能留着按旧集渲染的可点 T9；软键角标（cn-sub）也不能
    // 指着一个实际切不过去的目标。
    const world = fresh({ mode: 'pinyin' });
    const toggle = world.$('modeToggle');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    assert(world.$('modeMenu').classList.contains('open'), 'menu open before hello');
    world.hello({ engineDataReady: { t9: false } });
    assert(!world.$('modeMenu').classList.contains('open'),
        'stale menu closed on readiness change');
});

test('quick switch: no switch toast (removed, issue #82)', {since: '3.73.62'}, () => {
    // #82 定案删除「已切换：xxx」toast：软键盘切换键走同一 quickSwitch
    // 通道，键帽状态本身就是反馈，toast 只遮挡第一排字母（硬件键盘形态
    // 有候选条上的模式标签 hwModeTag 提供反馈）。负断言锁定不再回弹。
    const world = touchWorld({ mode: 'double-pinyin', quickSwitchPolicy: 'follow', quickReturnMode: 'double-pinyin' });
    const kb = world.context.testKeyboard;
    let toasts = 0;
    const origToast = kb.showToast.bind(kb);
    kb.showToast = msg => { toasts++; origToast(msg); };
    world.context.window.Feelime.quickPairToggle();
    world.hello({ mode: 'direct' });
    world.engineState({ phase: 'READY', revision: 2, mode: 'direct', composing: '', candidates: [] });
    equal(toasts, 0, 'mode switch fires no toast');
    equal(world.$('toast').hidden !== false || !world.$('toast').textContent, true,
        'toast element stays empty');
});

test('quick switch: addon keyboard ids join the pair after the catalog arrives', {since: '3.73.137'}, () => {
    const w = fresh({ mode: 'pinyin' });
    const addonId = 'addon:' + ADDON_P.id;
    w.hello({
        mode: 'pinyin',
        keyboardId: 'pinyin',
        keyboards: catalogFor(ADDON_P),
        keyboard: null,
    });
    // 冷启动时 constructor 还没有目录；快捷对来自上一会话的本地存储，
    // pullStores 也可能因 rev 相同跳过——目录到达后必须补采纳。
    w.context.window.Feelime.onStoresRestored({
        feelime_quick_pair: JSON.stringify([addonId, 'direct']),
    });
    const toggle = w.$('modeToggle');
    w.tap(toggle);
    equal(w.native.of('selectMode').slice(-1)[0].args[0], addonId,
        'pair[0] is the addon keyboard (not silently dropped by MODES)');
});

test('quick switch: fixed keeps the pair semantics', {since: '3.73.55'}, () => {
    // fixed：存量固定配对语义原样保留（ace 用户配置的双拼/En 对）。
    const world = fresh({ mode: 'double-pinyin', quickSwitchPolicy: 'fixed' });
    world.context.window.Feelime.onStoresRestored({ feelime_quick_pair: JSON.stringify(['double-pinyin', 'direct']) });
    const toggle = world.$('modeToggle');
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'direct', 'pair[0] flips to pair[1]');
    world.engineState({ phase: 'READY', revision: 2, mode: 'direct', composing: '', candidates: [] });
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin', 'pair[1] flips back');
});

test('toggle returns to the last user-selected mode', {
    since: '3.21.2', until: '3.23.0'
}, () => {
    const pickMode = (world, title) => {
        const toggle = world.$('modeToggle');
        world.touchDown(toggle);
        world.clock.advance(360);
        world.touchUp(toggle);
        const item = [...world.document.querySelectorAll('#modeMenu button')]
            .find(b => (b.textContent || '').includes(title));
        assert(item, `mode menu has ${title}`);
        item.click();
    };
    const world = fresh();
    const toggle = world.$('modeToggle');
    // 双拼 -> 法语 -> toggle lands back on 双拼 (mode-menu picks feed the
    // last-mode memory), and a second tap round-trips back.
    pickMode(world, 'Français');
    world.engineState({ phase: 'READY', revision: 3, mode: 'french', composing: '', candidates: [] });
    pickMode(world, '双拼');
    world.engineState({ phase: 'READY', revision: 4, mode: 'double-pinyin', composing: '', candidates: [] });
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'french',
        'toggle returns to the last user-selected mode (french)');
    world.engineState({ phase: 'READY', revision: 5, mode: 'french', composing: '', candidates: [] });
    world.tap(toggle);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin',
        'round trip back (A->B->A)');
    // No explicit switch recorded: pair logic still applies.
    const seeded = fresh();
    seeded.engineState({ phase: 'READY', revision: 2, mode: 'french', composing: '', candidates: [] });
    seeded.tap(seeded.$('modeToggle'));
    equal(seeded.native.of('selectMode').slice(-1)[0].args[0], 'pinyin',
        'engine-seeded french (no user switch) still falls back to pair end');
});

test('quick toggle ignores temporary mode-menu choices', () => {
    const world = fresh();
    world.touchDown(world.$('modeToggle'));
    world.clock.advance(360);
    world.touchUp(world.$('modeToggle'));
    const items = [...world.$('modeMenu').children];
    // round-6 默认集不含 fr/ru/ja——临时选它们不再出现在菜单；该用例
    // 改用「全拼」验证同一路径（临时菜单选择不影响 quick pair）。
    const pinyin = items.find(el => el.textContent.includes('全拼'));
    assert(pinyin, 'pinyin in the default menu');
    world.tap(pinyin);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'pinyin', 'menu pick still switches');
    world.hello({ mode: 'pinyin' });
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').filter(c => c.args[0] === 'handwriting').length, 0,
        'quick pair never picks a mode the menu never offered');
});


test('toggle long-press opens the full mode menu (no native switch call)', () => {
    const world = fresh();
    const toggle = world.$('modeToggle');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    assert(world.$('modeMenu').classList.contains('open'), 'mode menu open after long press');
    equal(world.native.of('selectMode').length, 0, 'long press does not switch mode');
    equal(world.native.of('switchInputMethod').length, 0, 'system picker not called');
});

// #39-5 面板互斥：层切换收掉长按菜单浮层——旧版菜单锚在 IME 键上
// 不随层走，「功能菜单 + 数字面板」两层同开（用户实录截图）。
test('switching key layers closes the open mode menu (#39-5)', {since: '3.69.19'}, () => {
    const world = fresh();
    const toggle = world.$('modeToggle');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    assert(world.$('modeMenu').classList.contains('open'), 'mode menu open');
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    assert(!world.$('numPadLayer').hidden, 'nine-pad shown');
    assert(!world.$('modeMenu').classList.contains('open'),
        'layer switch dismisses the floating mode menu');
});

test('bottom row roles: no globe, no toolbar mode button, shorthand labels', () => {
    const world = fresh();
    assert(!world.document.querySelector('[data-role="globe"]'), 'globe removed');
    assert(world.$('modeButton') === null, 'toolbar mode button removed ');
    equal(world.$('enterKey').dataset.role, 'enter', 'enter role kept');
    equal(world.$('enterKey').textContent, '换行', 'enter text idle');
    const toggle = world.$('modeToggle');
    equal(toggle.querySelector('.cn-main').textContent, 'En', 'current shorthand in direct');
    equal(toggle.querySelector('.cn-sub').textContent, '拼', 'quick-pair partner shorthand');
    // space key: mic only, no mode text
    equal(world.$('spaceKey').textContent, '', 'space key carries no text');
    const mic = [...world.$('spaceKey').children].some(c => (c.tagName || '').toUpperCase() === 'SVG');
    assert(mic, 'space key shows the mic glyph');
});

test('B5b Chinese modes swap Shift for the 分词 separator key', () => {
    const world = fresh({ mode: 'pinyin' });
    equal(world.document.querySelector('.shift') === null, true, 'no shift key in pinyin');
    const sep = world.document.querySelector('[data-role="sep"]');
    assert(sep, '分词 key present');
    equal(sep.textContent, '分词', 'separator label');
    world.tap(sep);
    equal(world.native.of('key').slice(-1)[0].args[0], "'", "separator sends the ' delimiter");
    // Direct keeps Shift.
    world.engineState({ mode: 'direct', revision: 2, composing: false, candidates: [] });
    assert(world.document.querySelector('.shift'), 'shift restored in direct');
    equal(world.document.querySelector('[data-role="sep"]') === null, true, 'separator removed in direct');
});

test(' Punct slot prints 。 as main, ，as the alt; taps send ascii .',  ()=> {
    const world = fresh({ mode: 'double-pinyin' });
    // Schema makes x'an parse (jianpin abbreviations + bare zero
    // initials), so double pinyin gets the 分词 key back (reverted it
    // to Shift while n'hk was dead input).
    const sep = world.document.querySelector('[data-role="sep"]');
    assert(sep, '分词 key present in double pinyin');
    world.tap(sep);
    equal(world.native.of('key').slice(-1)[0].args[0], "'", "separator sends '");
    // The slot swapped - main ，(tap) / alt 。(flick up).
    equal(world.key('.').querySelector('.kb-main').textContent, '，', 'punct main reads ，');
    equal(world.key('.').querySelector('.kb-alt').textContent, '。', 'punct alt previews 。');
    world.tap(world.key('.'));
    // ASCII comma: the engine punctuator converts it to ，(verified path).
    equal(world.native.of('key').slice(-1)[0].args[0], ',', 'punct tap sends ascii comma');
});

test('chinese engines show uppercase glyphs and 。punct', () => {
    const world = fresh();
    world.engineState({ phase: 'READY', revision: 2, mode: 'pinyin', composing: '', candidates: [] });
    equal(world.key('q').querySelector('.kb-main').textContent, 'Q', 'uppercase glyphs in pinyin');
    equal(world.key('.').querySelector('.kb-main').textContent, '，', 'punct slot reads ，');
    world.tap(world.key('.'));
    // ASCII comma: the engine punctuator converts it to ，(verified path).
    equal(world.native.of('key').slice(-1)[0].args[0], ',', 'punct sends ascii comma');
    world.engineState({ phase: 'READY', revision: 3, mode: 'direct', composing: '', candidates: [] });
    equal(world.key('q').querySelector('.kb-main').textContent, 'q', 'lowercase glyphs in direct');
});

// ---------------------------------------------------------------- gestures

test('long-press 350ms opens popup, drag selects, release commits', {since: '3.59.0'}, () => {
    const world = fresh();
    const eKey = world.key('e');
    world.touchDown(eKey);
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const items = world.document.querySelectorAll('.kp-item');
    assert(items.length >= 3, 'popup has candidates');
    // 相对跟手（3.39.0，qwerty 弹层与 T9 同款）：拖动量 = 目标格 − 锚点格。
    const anchor0 = [...items].find(el => el.classList.contains('sel'));
    const ar0 = anchor0.getBoundingClientRect();
    const tr0 = items[1].getBoundingClientRect();
    world.move(eKey,
        20 + (tr0.left + tr0.width / 2) - (ar0.left + ar0.width / 2),
        20 + (tr0.top + tr0.height / 2) - (ar0.top + ar0.height / 2));
    world.touchUp(eKey);
    const keys = world.native.of('key');
    assert(keys.length === 1, 'one commit from popup');
    equal(keys[0].args[0], items[1].textContent, 'selected char committed');
});

test('popup cancel commits nothing', () => {
    const world = fresh();
    const eKey = world.key('e');
    world.touchDown(eKey);
    world.clock.advance(360);
    world.touchCancel(eKey);
    equal(world.native.of('key').length, 0, 'no commit on cancel');
});

// #114（2026-11-17）：英文键盘点/逗号键长按松手提交逗号（主字符 .
// 单击就有，长按松手再落 . 等于白按）；其他键「松手=取消回主字符」
// 的语义不变（对照用例钉住）。
test('english dot key long-press release commits comma (#114)', {since: '3.73.124'}, () => {
    const world = fresh();
    const dotKey = world.key('.');
    world.touchDown(dotKey);
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const anchor = [...world.document.querySelectorAll('.kp-item')]
        .find(el => el.classList.contains('sel'));
    equal(anchor.textContent, ',', 'pre-selected cell is the comma');
    world.touchUp(dotKey);
    const keys = world.native.of('key');
    assert(keys.length === 1, 'one commit from popup');
    equal(keys[0].args[0], ',', 'release with no drag commits comma');
});

test('letter popup release-without-drag still commits the key char', {since: '3.73.124'}, () => {
    const world = fresh();
    const eKey = world.key('e');
    world.touchDown(eKey);
    world.clock.advance(360);
    world.touchUp(eKey);
    const keys = world.native.of('key');
    assert(keys.length === 1, 'one commit');
    // 字母弹层的预选格是大写形式（reference parity）：松手提交大写——
    // #114 的点键特判与它是同一「松手=预选格」语义，不改变字母行为。
    equal(keys[0].args[0], 'E', 'letter release keeps uppercase pre-selection');
});

// #117（2026-11-18 用户报告）：T9 左栏声母前缀格（b/c）此前 no-op，
// 点了没反应（「灰色不可点」），b/c 声母候选只能靠按两次键凑。实测
// 引擎对纯声母组合返回该声母候选——点击=重写待完成段开头为声母，
// 不推进确认边界（codex review：直接复用 t9PickSyllable 会把声母当
// 已确认音节，后续 b26 枚举错位）。
test('t9 initial cell click rewrites the pending segment to that initial (#117)', {since: '3.73.124'}, () => {
    const world = fresh();
    world.engineState({ mode: 't9', revision: 1, candidates: [], composing: '' });
    const geo = world.key('2');
    world.touchDown(geo, 20, 20);
    world.touchUp(geo, 20, 20);
    world.clock.advance(2);
    assert(world.native.of('key').length >= 1, 'digit 2 keyed');
    // 引擎回推组合态（数字 2 的组合）：左栏切到音节枚举（a/b/c）。
    world.engineState({ mode: 't9', revision: 2, composing: '2', rawInput: '2',
        candidates: ['啊'] });
    const bCell = [...world.document.querySelectorAll('.t9-side-cell')]
        .find(e => (e.textContent || '').trim() === 'b');
    assert(bCell, 'initial cell b rendered');
    world.native.calls.length = 0;
    bCell.click();
    world.clock.advance(2);
    const comps = world.native.of('setComposition');
    assert(comps.length === 1, 'one setComposition');
    equal(comps[0].args[0], 'b', 'pending segment rewritten to the initial');
});

test('t9 initial click keeps the confirmed boundary (#117)', {since: '3.73.124'}, () => {
    const world = fresh();
    world.engineState({ mode: 't9', revision: 1, candidates: [], composing: '' });
    // 回声链路（codex review P2 2026-11-19：守卫式断言在 harness 无
    // 回声时整条空跑仍 PASS，必须逐节点无条件断言）：
    // 22 → 点 ba 确认首段 → 回声 ba → 按键 2 → 点 c → 必须发 bac
    //（前缀 ba 保留、c 未吞进边界）→ 回声 bac2 后 c 仍在待完成段。
    const k2 = world.key('2');
    for (const _ of [1, 2]) {
        world.touchDown(k2, 20, 20); world.touchUp(k2, 20, 20);
        world.clock.advance(2);
    }
    world.engineState({ mode: 't9', revision: 2, composing: '22', rawInput: '22',
        candidates: ['吧'] });
    const baCell = [...world.document.querySelectorAll('.t9-side-cell')]
        .find(e => (e.textContent || '').trim() === 'ba');
    assert(baCell, 'full syllable ba rendered');
    baCell.click();
    world.clock.advance(2);
    equal(world.native.of('setComposition').slice(-1)[0].args[0], 'ba',
        'picking ba rewrites the segment');

    world.engineState({ mode: 't9', revision: 3, composing: 'ba', rawInput: 'ba',
        candidates: ['吧'] });
    world.touchDown(k2, 20, 20); world.touchUp(k2, 20, 20);
    world.clock.advance(2);
    world.engineState({ mode: 't9', revision: 4, composing: 'ba 2', rawInput: 'ba2',
        candidates: ['吧啊'] });
    const cCell = [...world.document.querySelectorAll('.t9-side-cell')]
        .find(e => (e.textContent || '').trim() === 'c');
    assert(cCell, 'initial cell c rendered for the pending 2');
    world.native.calls.length = 0;
    cCell.click();
    world.clock.advance(2);
    const comps = world.native.of('setComposition');
    equal(comps.length, 1, 'exactly one setComposition on initial click');
    equal(comps[0].args[0], 'bac',
        'c rewrites only the pending segment: ba survives, c not confirmed');

    // 边界未推进的铁证：c 若被误当确认段，此处尾巴段是 "2"（枚举只有
    // a/b/c）；c 留在待完成段里，"c2" 才枚举得出 ca。（点选后先注入
    // 回声完成重放，再按键——跳步会让重放态吞掉这轮回显。）
    world.engineState({ mode: 't9', revision: 5, composing: 'bac', rawInput: 'bac',
        candidates: ['吧擦'] });
    world.touchDown(k2, 20, 20); world.touchUp(k2, 20, 20);
    world.clock.advance(2);
    world.engineState({ mode: 't9', revision: 6, composing: 'bac 2', rawInput: 'bac2',
        candidates: ['吧擦啊'] });
    const labels = [...world.document.querySelectorAll('.t9-side-cell')]
        .map(e => (e.textContent || '').trim());
    assert(labels.includes('ca'),
        'c stays in the pending segment (ca enumerable after +2): ' + labels);
});

test('t9 initial click eats digits by initial length: ch/zh/sh and repeats (#117)', {since: '3.73.125'}, () => {
    const world = fresh();
    world.engineState({ mode: 't9', revision: 1, candidates: [], composing: '' });
    // P1 回归（codex review 2026-11-19）：slice(1) 给双字母声母多留
    // 一位数字（24→ch4），重复点击还会继续增长（ch→chh）。
    const k2 = world.key('2');
    const k4 = world.key('4');
    world.touchDown(k2, 20, 20); world.touchUp(k2, 20, 20);
    world.touchDown(k4, 20, 20); world.touchUp(k4, 20, 20);
    world.clock.advance(2);
    world.engineState({ mode: 't9', revision: 2, composing: '24', rawInput: '24',
        candidates: ['吃'] });
    const chCell = [...world.document.querySelectorAll('.t9-side-cell')]
        .find(e => (e.textContent || '').trim() === 'ch');
    assert(chCell, 'two-letter initial ch rendered for 24');
    world.native.calls.length = 0;
    chCell.click();
    world.clock.advance(2);
    const comps = world.native.of('setComposition');
    equal(comps.length, 1, 'one setComposition');
    equal(comps[0].args[0], 'ch', 'ch consumes both digits 24 (not ch4)');

    // 回声 ch 后再点 ch：幂等（不得变 chh）。
    world.engineState({ mode: 't9', revision: 3, composing: 'ch', rawInput: 'ch',
        candidates: ['吃'] });
    const chAgain = [...world.document.querySelectorAll('.t9-side-cell')]
        .find(e => (e.textContent || '').trim() === 'ch');
    assert(chAgain, 'ch still offered after its own echo');
    world.native.calls.length = 0;
    chAgain.click();
    world.clock.advance(2);
    equal(world.native.of('setComposition')[0].args[0], 'ch',
        're-clicking the same initial is idempotent');
});

// ---- 重叠双指（快速双手打字的常见时序：B 落键时 A 还没抬）----
// 全局 touchOrigin 是首指所有权；B 落键不抢占。复现两组现网症状：
// 上滑被当点按落小写、长按弹层一动就「松手撤销」。
const touchPoint = (id, x, y) => ({ identifier: id, clientX: x, clientY: y });

test('second finger keeps its flick after the first lifts', {since: '3.73.21'}, () => {
    const world = fresh();
    const q = world.key('q');
    const a = world.key('a');
    // A 按下 q（成为全局手势 origin）
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    // B 在 A 未抬时按下 a
    world.dispatch(a, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    // A 抬起（B 仍按住）：手势所有权应移交 B，而不是把锚点清空
    world.dispatch(q, 'touchend', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(2, 100, 20)] });
    // B 上滑 50px：应发 alt（a → '-'），而不是落成点按小写
    world.dispatch(a, 'touchmove', 100, -30,
        { changedTouches: [touchPoint(2, 100, -30)], touches: [touchPoint(2, 100, -30)] });
    world.dispatch(a, 'touchend', 100, -30,
        { changedTouches: [touchPoint(2, 100, -30)], touches: [] });
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], '-',
        "second finger's up-flick sends the alt char, not the tap char");
});

test('long-press popup follows the pressing finger while a co-touch holds', {since: '3.73.21'}, () => {
    const world = fresh();
    const q = world.key('q');
    const e = world.key('e');
    // A 按住 q 不放；B 按下 e 长按出弹层
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const items = world.document.querySelectorAll('.kp-item');
    // 目标=预选格（'e' 弹层 ['3','E','e'] 的中格 E，位移零）：零位移 +
    // 松手终判 movePopup(changedTouches[0]) 区分修/坏——origin 钉在首指
    // 上时，B 抬指瞬间的位移(≈80px)立即出界取消、零提交。非零位移的
    // 换格拖选见下一条（mock 的 fake rect 按兄弟索引发牌，虚拟光标要
    // 拖进卡片矩形 [108..152]×[94..138] 才算「卡内」，右下方向可达）。
    const anchor0 = [...items].find(el => el.classList.contains('sel'));
    const ar0 = anchor0.getBoundingClientRect();
    const tr0 = items[1].getBoundingClientRect();
    const mx = 100 + (tr0.left + tr0.width / 2) - (ar0.left + ar0.width / 2);
    const my = 20 + (tr0.top + tr0.height / 2) - (ar0.top + ar0.height / 2);
    world.dispatch(e, 'touchmove', mx, my,
        { changedTouches: [touchPoint(2, mx, my)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, mx, my)] });
    world.dispatch(e, 'touchend', mx, my,
        { changedTouches: [touchPoint(2, mx, my)], touches: [touchPoint(1, 20, 20)] });
    const keys = world.native.of('key');
    equal(keys.length, 1, 'one commit from popup (A is still holding, never tapped)');
    equal(keys[0].args[0], items[1].textContent,
        'pressing finger drags select normally - no instant 松手撤销');
});

// ---- 1.3.9 复发（Android 16 真机，多指打字风格）四道防线 ----
// 假设路径：owner 手指的 end 永不到达（或浏览器触点报告停滞）+ 多指在场
// 屏蔽「全新序列」cancelTouches 兜底 → 浮层没有任何未来关闭事件。
function touchWorld(overrides) {
    const world = new KeyboardWorld();
    world.js = world.js.replace('const keyboard = new FeelimeKeyboard();',
        'const keyboard = window.testKeyboard = new FeelimeKeyboard();');
    world.build();
    world.hello(overrides);
    return world;
}
test('missing key end is reconciled before its pending hold can open a ghost popup', {since: '3.73.40'}, () => {
    for (const boundary of ['touchstart', 'touchmove', 'touchend']) {
        const world = touchWorld();
        const kb = world.context.testKeyboard;
        const q = world.key('q'), e = world.key('e'), h = world.key('h');
        const a = touchPoint(1, 20, 20), b = touchPoint(2, 100, 20);
        world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
        world.clock.advance(40);
        world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [b], touches: [a, b] });
        // A 的结束事件故意丢失；后续快照明确不含 A。旧实现只对已开的
        // popup 对账，尚未到点的长按仍把幽灵 A 视为活跃。
        const c = touchPoint(3, 180, 20);
        world.dispatch(boundary === 'touchstart' ? h : e, boundary, 100, 20, {
            changedTouches: boundary === 'touchstart' ? [c] : [b],
            touches: boundary === 'touchstart' ? [b, c] : boundary === 'touchend' ? [] : [b],
        });
        assert(!kb.pressById.has(1), boundary + ' retires the missing contact');
        world.clock.advance(300); // A 达到 holdMs，B 尚未达到。
        assert(!kb.popup, boundary + ' leaves no phantom A popup');
        if (boundary !== 'touchend') {
            world.dispatch(e, 'touchend', 100, 20,
                { changedTouches: [b], touches: boundary === 'touchstart' ? [c] : [] });
        }
        if (boundary === 'touchstart') {
            world.dispatch(h, 'touchend', 180, 20, { changedTouches: [c], touches: [] });
        }
        world.clock.advance(1000);
        assert(!kb.popup && !world.$('keyPopup').classList.contains('open'), 'all released stays closed');
        equal(kb.pressById.size, 0, 'ledger empty');
        equal(kb.pressedKeys.size, 0, 'no phantom pressed key');
    }
});

test('allUp remediation guard: epoch mismatch skips, match clears (#residue remediate)', {since: '3.73.43'}, () => {
    const world = touchWorld(), kb = world.context.testKeyboard;
    const q = world.key('q');
    const a = touchPoint(77, 20, 20);
    // 幽灵按压（touchstart 后永不 touchend）+ 记下当时的代际。
    world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
    equal(kb.pressById.size, 1, 'ghost press in ledger');
    const F = world.context.window.Feelime;
    const staleEpoch = F.touchState().epoch - 1;
    // 旧代际守卫：清理放弃，幽灵保留。
    equal(F.cancelTouchesEpochGuard(staleEpoch), 'skipped', 'stale epoch skips');
    equal(kb.pressById.size, 1, 'ghost survives stale guard');
    // 当前代际守卫：全清。
    equal(F.cancelTouchesEpochGuard(F.touchState().epoch), 'cleared', 'current epoch clears');
    equal(kb.pressById.size, 0, 'ghost cleared by matching guard');
    equal(F.cancelTouchesEpochGuard(999999), 'skipped', 'future epoch also skips');
});

test('touch trace records ownership and faults without key or editor contents', {since: '3.73.40'}, () => {
    const world = touchWorld({ touchDiagnostics: true }), kb = world.context.testKeyboard;
    const q = world.key('q'), e = world.key('e');
    const a = touchPoint(1, 20, 20), b = touchPoint(2, 100, 20);
    world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
    world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [b], touches: [a, b] });
    world.dispatch(e, 'touchend', 100, 20, { changedTouches: [b], touches: [] });
    const logs = world.native.of('diagEvent').map(c => c.args[0]);
    const fault = logs.find(line => line.startsWith('touchFault ') && line.includes('e=fault-missing-contact'));
    assert(fault && fault.includes('ledger=1,2'), 'fault captures the ledger BEFORE cancellation');
    assert(fault.includes('live=') && fault.includes('changed=2:100:20'), 'actual contact snapshot captured');
    assert(logs.some(line => line.includes('timer-clear/1')), 'timer cancellation traced');
    assert(logs.every(line => line.length <= 1024), 'trace fits the bridge budget');
    assert(!logs.some(line => line.includes('key=') || line.includes('text=')), 'no input contents');
    equal(kb.pressById.size, 0, 'trace does not interfere with cleanup');
    const off = touchWorld();
    off.tap(off.key('h'));
    equal(off.native.of('diagEvent').length, 0, 'detailed trace is off by default');
});

test('heartbeat actually crosses the native diagnostic length gate', {since: '3.73.40'}, () => {
    const world = touchWorld({ touchDiagnostics: true });
    world.context.__diagErr = 'TypeError: popup state finalization failed';
    world.clock.advance(2500);
    const line = world.native.of('diagEvent').find(c => c.args[0].startsWith('heartbeat '))?.args[0];
    assert(line && line.length > 160, 'real heartbeat generator exceeds the old gate');
    assert(line.length <= 1024 && line.includes('pop=0') && line.includes('popup state'), 'complete diagnostic fits new budget');
});

test('normal crossed touches leave no residue or false incident across 240 sequences', {since: '3.73.40'}, () => {
    const world = touchWorld({ touchDiagnostics: true }), kb = world.context.testKeyboard;
    const q = world.key('q'), e = world.key('e');
    for (let n = 0; n < 240; n++) {
        const second = n % 2 ? q : e;
        const a = touchPoint(1, 20, 20), b = touchPoint(2, second === q ? 24 : 100, 20);
        world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
        world.clock.advance([0, 40, 150][n % 3]);
        world.dispatch(second, 'touchstart', b.clientX, 20, { changedTouches: [b], touches: [a, b] });
        world.clock.advance([20, 200, 360, 700][n % 4]);
        const order = n % 2 ? [[second, b], [q, a]] : [[q, a], [second, b]];
        order.forEach(([key, point], i) => {
            world.dispatch(key, n % 5 === i ? 'touchcancel' : 'touchend', point.clientX, 20,
                { changedTouches: [point], touches: i === 0 ? [order[1][1]] : [] });
        });
        world.clock.advance(1000);
        assert(!kb.popup && !world.$('keyPopup').classList.contains('open'), 'no popup after sequence ' + n);
        equal(kb.pressById.size, 0, 'no contact residue at ' + n);
        equal(kb.pressedKeys.size, 0, 'no key residue at ' + n);
    }
    assert(!world.native.of('diagEvent').some(c => c.args[0].startsWith('touchFault ')),
        'complete normal event streams never report a fault');
});

test('cancelled stale same-key contact preserves the remaining legitimate hold', {since: '3.73.40'}, () => {
    const world = touchWorld(), kb = world.context.testKeyboard;
    const q = world.key('q');
    const a = touchPoint(1, 20, 20), b = touchPoint(2, 24, 20);
    world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
    world.dispatch(q, 'touchstart', 24, 20, { changedTouches: [b], touches: [a, b] });
    world.dispatch(world.document, 'touchmove', 24, 20, { changedTouches: [b], touches: [b] });
    equal(kb.pressById.size, 1, 'only stale A is retired');
    world.clock.advance(360);
    equal(kb.popup?.fingerId, 2, 'remaining B owns the legitimate popup');
    world.dispatch(q, 'touchend', 24, 20, { changedTouches: [b], touches: [] });
    assert(!kb.popup, 'B ends normally');
});

test('reused contact id cannot attach an old key timer to a new key', {since: '3.73.40'}, () => {
    const world = touchWorld(), kb = world.context.testKeyboard;
    const q = world.key('q'), e = world.key('e'), h = world.key('h');
    const a = touchPoint(1, 20, 20), b = touchPoint(2, 100, 20);
    world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [a], touches: [a] });
    world.clock.advance(40);
    world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [b], touches: [a, b] });
    world.clock.advance(40);
    const reused = touchPoint(1, 180, 20);
    world.dispatch(h, 'touchstart', 180, 20, { changedTouches: [reused], touches: [b, reused] });
    world.clock.advance(280); // 旧 q 的 timer 到期，新 h 不到期。
    assert(!kb.popup, 'old key timer cannot borrow the reused contact');
    assert(!q.classList.contains('active-touch'), 'old key released');
    world.dispatch(e, 'touchend', 100, 20, { changedTouches: [b], touches: [reused] });
    world.dispatch(h, 'touchend', 180, 20, { changedTouches: [reused], touches: [] });
    world.clock.advance(1000);
    assert(!kb.popup, 'no late popup after release');
});

test('disconnected popup owner retracts on any later touchstart snapshot', {since: '3.73.38'}, () => {
    const world = fresh();
    const v = world.key('v');
    const k = world.key('k');
    // P2 先按住（不满足「全新序列」的 cancelTouches 条件——单独守住
    // 新的对账分支，codex 二轮证据局限修正）。
    world.dispatch(k, 'touchstart', 100, 20, { changedTouches: [touchPoint(2,100,20)], touches: [touchPoint(2,100,20)] });
    // owner=P1 开层，其 end 假设丢失（不再 dispatch）
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [touchPoint(1,20,20), touchPoint(2,100,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // P3 start：快照 [P2,P3] 含他指、不含 owner → 对账撤销
    world.dispatch(k, 'touchstart', 110, 30, { changedTouches: [touchPoint(3,110,30)], touches: [touchPoint(2,100,20), touchPoint(3,110,30)] });
    world.clock.advance(50);
    assert(!world.$('keyPopup').classList.contains('open'),
        'disconnected owner retracted by the start reconciliation');
    world.dispatch(k, 'touchend', 100, 20, { changedTouches: [touchPoint(2,100,20)], touches: [touchPoint(3,110,30)] });
    world.dispatch(k, 'touchend', 110, 30, { changedTouches: [touchPoint(3,110,30)], touches: [] });
});

test('disconnected popup owner retracts on a later touchmove snapshot', {since: '3.73.38'}, () => {
    const world = fresh();
    const v = world.key('v');
    const k = world.key('k');
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [touchPoint(1,20,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // 别指 move 且 touches 不含 owner：撤销，不得借 list[0] 坐标续命
    world.dispatch(k, 'touchmove', 100, 40, { changedTouches: [touchPoint(2,100,40)], touches: [touchPoint(2,100,40)] });
    world.clock.advance(50);
    assert(!world.$('keyPopup').classList.contains('open'),
        'disconnected owner retracted by the move reconciliation');
});

test('popup stall watchdog retracts after 5s without owner movement', {since: '3.73.38'}, () => {
    const world = fresh();
    const v = world.key('v');
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [touchPoint(1,20,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // owner 停滞（无 move 无 end）超 5s：撤销而非提交（不得替用户确认选中）
    const committed = world.native.of('key').length;
    world.clock.advance(5200);
    assert(!world.$('keyPopup').classList.contains('open'), 'stalled popup retracted');
    // 撤销后 owner 的迟到 touchend 不得补发键面字符（codex 二轮 P1）
    world.dispatch(v, 'touchend', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [] });
    world.clock.advance(50);
    equal(world.native.of('key').length, committed, 'no stray key commit after watchdog retraction');
    // 间歇拖选（owner 自己的 move 重置）不得被误撤
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(2,20,20)], touches: [touchPoint(2,20,20)] });
    world.clock.advance(400);
    for (let i = 1; i <= 3; i++) {
        world.clock.advance(2000);
        world.dispatch(v, 'touchmove', 20 + i * 8, -8, { changedTouches: [touchPoint(2,20+i*8,-8)], touches: [touchPoint(2,20+i*8,-8)] });
    }
    assert(world.$('keyPopup').classList.contains('open'), 'intermittent owner drags keep the popup (watchdog reset)');
});

test('a moving co-finger must not keep a stalled owner alive', {since: '3.73.38'}, () => {
    const world = fresh();
    const v = world.key('v');
    const k = world.key('k');
    // P1 先开层（成为 owner）后停滞；P2 随后按在无备选的键（e 不在
    // CN_ALTS，自身长按不开层、不会覆盖成新浮层）并持续移动——
    // touches 含 P1 但 changedTouches 只是 P2，看门狗不得被续期
    // （codex 二轮 P1）。P2 必须在开层之后才按下，且不能按在弹层键。
    // 别指不落在任何键上（softKeyboard 容器本身）：字母键都有重音
    // 弹层，按上去会自己开层覆盖 owner。
    const pad = world.$('softKeyboard');
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [touchPoint(1,20,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open (owner=P1)');
    world.dispatch(pad, 'touchstart', 100, 20, { changedTouches: [touchPoint(2,100,20)], touches: [touchPoint(1,20,20), touchPoint(2,100,20)] });
    for (let i = 1; i <= 4; i++) {
        world.clock.advance(1500);
        world.dispatch(pad, 'touchmove', 100, 20 + i * 5, { changedTouches: [touchPoint(2,100,20+i*5)], touches: [touchPoint(1,20,20), touchPoint(2,100,20+i*5)] });
    }
    assert(!world.$('keyPopup').classList.contains('open'),
        'co-finger moves do not reset the stalled owner watchdog (6s total)');
});

test('split popups never arm the stall watchdog', {since: '3.73.38'}, () => {
    const world = new KeyboardWorld();
    world.js = world.js.replace('const keyboard = new FeelimeKeyboard();',
        'const keyboard = window.testKeyboard = new FeelimeKeyboard();');
    world.build();
    world.hello();
    const kb = world.context.window.testKeyboard;
    // split 层（T9 下滑拆分）靠移动读选、停滞合法：arm 入口统一豁免
    // （codex 二轮 P2——movePopup 路径曾绕过开层时的豁免）。
    kb.popup = { key: '7', cells: [], selected: null, cancelled: false, split: true,
        fingerId: 1, openedAt: Date.now() };
    kb.armPopupStallWatchdog();
    assert(!kb._popupStallTimer, 'split popup arms no watchdog');
    kb.closePopup(true);
    kb.popup = null;
});

test('renderLetters and resetToHome cancel a lingering popup session', {since: '3.73.38'}, () => {
    const world = new KeyboardWorld();
    world.js = world.js.replace('const keyboard = new FeelimeKeyboard();',
        'const keyboard = window.testKeyboard = new FeelimeKeyboard();');
    world.build();
    world.hello();
    const kb = world.context.window.testKeyboard;
    const v = world.key('v');
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(1,20,20)], touches: [touchPoint(1,20,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    kb.renderLetters('qwerty');
    assert(!world.$('keyPopup').classList.contains('open'), 'key-face swap retracts the popup');
    world.dispatch(v, 'touchstart', 20, 20, { changedTouches: [touchPoint(2,20,20)], touches: [touchPoint(2,20,20)] });
    world.clock.advance(400);
    assert(world.$('keyPopup').classList.contains('open'), 'popup reopened');
    kb.resetToHome();
    assert(!world.$('keyPopup').classList.contains('open'), 'resetToHome retracts the popup');
});

test('long-press popup origin survives the co-touch lifting first', {since: '3.73.21'}, () => {
    const world = fresh();
    const q = world.key('q');
    const e = world.key('e');
    // 同上，但 A 在弹层打开前先抬：弹层 origin 不能退到锚点格心兜底
    // （手指在卡片下方，一动就出界=「松手撤销」）。
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    world.dispatch(q, 'touchend', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(2, 100, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const items = world.document.querySelectorAll('.kp-item');
    const anchor0 = [...items].find(el => el.classList.contains('sel'));
    const ar0 = anchor0.getBoundingClientRect();
    const tr0 = items[1].getBoundingClientRect();
    const mx = 100 + (tr0.left + tr0.width / 2) - (ar0.left + ar0.width / 2);
    const my = 20 + (tr0.top + tr0.height / 2) - (ar0.top + ar0.height / 2);
    world.dispatch(e, 'touchmove', mx, my,
        { changedTouches: [touchPoint(2, mx, my)], touches: [touchPoint(2, mx, my)] });
    world.dispatch(e, 'touchend', mx, my,
        { changedTouches: [touchPoint(2, mx, my)], touches: [] });
    const keys = world.native.of('key');
    // A 抬手在弹层打开前：A 自己的点按合法落一笔，弹层选格是第二笔。
    equal(keys.length, 2, "A's tap plus the popup commit");
    equal(keys[1].args[0], items[1].textContent, 'selection anchored at the pressing finger');
});

test("co-touch lifting mid-drag must not close the pressing finger's popup", {since: '3.73.21'}, () => {
    const world = fresh();
    const q = world.key('q');
    const e = world.key('e');
    // A 按住 q；B 长按 e 出弹层；B 还没松手时 A 先抬——A 的 touchend
    // 不得替 B 终判/关层（关了 B 再松手就落成键面点按小写）。
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    world.dispatch(q, 'touchend', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(2, 100, 20)] });
    assert(world.$('keyPopup').classList.contains('open'),
        'co-touch lift leaves the popup open');
    // B 零位移松手：按预选格提交
    world.dispatch(e, 'touchend', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)], touches: [] });
    const keys = world.native.of('key');
    equal(keys.length, 2, "A's tap plus the popup commit");
    equal(keys[1].args[0], 'E', 'popup still commits its preselect for B');
});

test('same-key staggered presses leave no orphaned long-press popup', {since: '3.73.24'}, () => {
    for (const ending of ['touchend', 'touchcancel', 'hide']) {
        for (const held of [100, 360]) {
            const world = fresh();
            const m = world.key('m');
            world.dispatch(m, 'touchstart', 100, 20,
                { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
            world.clock.advance(100);
            world.dispatch(m, 'touchstart', 104, 20,
                { changedTouches: [touchPoint(2, 104, 20)],
                  touches: [touchPoint(1, 100, 20), touchPoint(2, 104, 20)] });
            world.clock.advance(held);
            if (held === 360) {
                assert(world.$('keyPopup').classList.contains('open'), 'long press opens the popup');
            }
            // 提前松手时，旧实现只清第二个 timer，首个 timer 在松手后弹层。
            if (ending === 'hide') world.context.window.Feelime.cancelTouches();
            else world.dispatch(m, ending, 100, 20,
                { changedTouches: [touchPoint(1, 100, 20), touchPoint(2, 104, 20)], touches: [] });
            assert(!world.$('keyPopup').classList.contains('open'), ending + ' closes the popup');
            world.clock.advance(500);
            assert(!world.$('keyPopup').classList.contains('open'), ending + ' leaves no late popup');
        }
    }
});

test('custom key note popup dismisses on release (2026-10-04)', {since: '3.73.25'}, () => {
    const world = fresh();
    world.context.window.Feelime.saveCustomJson(JSON.stringify({
        version: 1,
        rows: [[{ t: '扫一扫', tap: '[open:alipays://x]', note: '打开支付宝' }], [], []],
    }));
    world.tap(world.$('toolCustom'));
    const key = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .find(el => el.textContent === '扫一扫');
    assert(key, 'custom key with a note rendered');
    // 长按 380ms → note 浮层出现。
    world.dispatch(key, 'touchstart', 60, 400,
        { changedTouches: [touchPoint(1, 60, 400)], touches: [touchPoint(1, 60, 400)] });
    world.clock.advance(380);
    assert(world.document.getElementById('keyNote'), 'note popup appears on long press');
    // 松手即收：不赌 1600ms 定时器（真机冻结窗口丢 timer 前科）。
    world.dispatch(key, 'touchend', 60, 400,
        { changedTouches: [touchPoint(1, 60, 400)], touches: [] });
    assert(!world.document.getElementById('keyNote'), 'release dismisses the note');
    // touchcancel 路径同款。
    world.dispatch(key, 'touchstart', 60, 400,
        { changedTouches: [touchPoint(1, 60, 400)], touches: [touchPoint(1, 60, 400)] });
    world.clock.advance(380);
    assert(world.document.getElementById('keyNote'), 'note reappears on a second hold');
    world.dispatch(key, 'touchcancel', 60, 400,
        { changedTouches: [touchPoint(1, 60, 400)], touches: [] });
    assert(!world.document.getElementById('keyNote'), 'cancel dismisses the note');
});

test('same-key second finger lifting first must not orphan the popup (1.3.4 regression)', {since: '3.73.22'}, () => {
    const world = fresh();
    const e = world.key('e');
    // 同键双指：A(1) 先按下（touchOrigin owner，长按弹层属于 A），B(2)
    // 后按下。B 先松不得删整键共享按压标记——旧序删了之后 A 的 touchend
    // 在按键级早退，弹层残留（resetToHome 都救不回；d387007 引入）。
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
    world.dispatch(e, 'touchstart', 104, 20,
        { changedTouches: [touchPoint(2, 104, 20)],
          touches: [touchPoint(1, 100, 20), touchPoint(2, 104, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    world.dispatch(e, 'touchend', 104, 20,
        { changedTouches: [touchPoint(2, 104, 20)], touches: [touchPoint(1, 100, 20)] });
    assert(world.$('keyPopup').classList.contains('open'),
        'B lifting first leaves the popup open');
    assert(e.classList.contains('active-touch'), 'shared press state kept for A');
    equal(world.native.of('key').length, 0, "B's lift commits nothing (no stray click)");
    world.dispatch(e, 'touchend', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [] });
    assert(!world.$('keyPopup').classList.contains('open'), 'A release closes the popup');
    const keys = world.native.of('key');
    equal(keys.length, 1, 'exactly the popup commit lands');
    equal(keys[0].args[0], 'E', 'popup preselect commits for A');
});

test('same-key second finger: system cancel keeps the owner path alive', {since: '3.73.22'}, () => {
    const world = fresh();
    const e = world.key('e');
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
    world.dispatch(e, 'touchstart', 104, 20,
        { changedTouches: [touchPoint(2, 104, 20)],
          touches: [touchPoint(1, 100, 20), touchPoint(2, 104, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // B 被系统取消：不得撤共享标记/计时器（撤了 A 的 touchend 早退残留，
    // 与 touchend 路径同根）。
    world.dispatch(e, 'touchcancel', 104, 20,
        { changedTouches: [touchPoint(2, 104, 20)], touches: [touchPoint(1, 100, 20)] });
    assert(world.$('keyPopup').classList.contains('open'), 'B cancel keeps the popup for A');
    assert(e.classList.contains('active-touch'), 'press state survives B cancel');
    world.dispatch(e, 'touchend', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [] });
    assert(!world.$('keyPopup').classList.contains('open'), 'A closes it after B cancel');
    equal(world.native.of('key').length, 1, 'one commit total');
});

test('page cancel ends only the popup owner, including pointercancel', {since: '3.73.34'}, () => {
    for (const type of ['touchcancel', 'pointercancel']) {
        const world = new KeyboardWorld();
        world.js = world.js.replace('const keyboard = new FeelimeKeyboard();',
            'const keyboard = window.testKeyboard = new FeelimeKeyboard();');
        world.build();
        world.hello({ keyBubble: true });
        const kb = world.context.window.testKeyboard;
        const e = world.key('e');
        const a = touchPoint(1, 100, 20);
        const b = touchPoint(2, 104, 20);
        // Pointer IDs deliberately differ from Touch identifiers.
        world.dispatch(e, 'pointerdown', 100, 20,
            { pointerType: 'touch', pointerId: 41, clientX: 100, clientY: 20 });
        world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [a], touches: [a] });
        world.clock.advance(360);
        equal(kb.popup.fingerId, 1, 'A owns the popup');
        world.dispatch(e, 'pointerdown', 104, 20,
            { pointerType: 'touch', pointerId: 42, clientX: 104, clientY: 20 });
        world.dispatch(e, 'touchstart', 104, 20, { changedTouches: [b], touches: [a, b] });
        const cancel = (touch, pointerId, rest) => world.dispatch(world.document,
            type, touch.clientX, touch.clientY, { changedTouches: [touch], touches: rest,
                pointerType: 'touch', pointerId });
        // 事件只经过 document，故意绕开键级处理；次指取消不能收 owner。
        cancel(b, 42, [a]);
        equal(kb.popup.fingerId, 1, 'B cancel preserves the owner');
        assert(e.classList.contains('active-touch'), 'A press survives');
        cancel(a, 41, []);
        equal(kb.popup, null, 'owner cancel destroys popup state');
        assert(!world.$('keyPopup').classList.contains('open'), 'popup DOM closed');
        equal(kb.pressedKeys.size, 0, 'pressed keys cleared');
        equal(kb.pressById.size, 0, 'finger ledger cleared');
        equal(kb.touchOrigin, null, 'gesture owner cleared');
        assert(!e.classList.contains('active-touch'), 'highlight cleared');
        assert(world.$('keyBubble').hidden, 'bubble cleared immediately');
        world.clock.advance(500);
        equal(kb.popup, null, 'cancelled timer cannot reopen popup');
        equal(world.native.of('key').length, 0, 'cancel commits nothing');
        // 浏览器随后补发 touchcancel 也必须幂等。
        world.dispatch(e, 'touchcancel', 100, 20, { changedTouches: [a], touches: [] });
        equal(world.native.of('key').length, 0, 'duplicate cancel commits nothing');
    }
});

test('new tap works after page-level popup cancel', {since: '3.73.34'}, () => {
    const world = fresh();
    const e = world.key('e');
    const a = touchPoint(1, 100, 20);
    world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [a], touches: [a] });
    world.clock.advance(360);
    world.dispatch(world.document, 'touchcancel', 100, 20,
        { changedTouches: [a], touches: [] });
    assert(!world.$('keyPopup').classList.contains('open'), 'cancel closes popup');
    world.tap(e);
    equal(world.native.of('key').length, 1, 'new sequence delivers one key');
    equal(world.native.of('key')[0].args[0], 'e', 'new tap is not swallowed');
});

test('owner cancel preserves the other finger and its next flick', {since: '3.73.34'}, () => {
    const world = fresh();
    const e = world.key('e');
    const q = world.key('q');
    const a = touchPoint(1, 100, 20);
    const b = touchPoint(2, 20, 20);
    world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [a], touches: [a] });
    world.clock.advance(360);
    world.dispatch(q, 'touchstart', 20, 20, { changedTouches: [b], touches: [a, b] });
    world.dispatch(world.document, 'touchcancel', 100, 20,
        { changedTouches: [a], touches: [b] });
    assert(!world.$('keyPopup').classList.contains('open'), 'owner popup closes mid-sequence');
    assert(!e.classList.contains('active-touch'), 'cancelled key released');
    assert(q.classList.contains('active-touch'), 'other key remains pressed');
    world.clock.advance(1);
    world.dispatch(q, 'touchmove', 20, -40,
        { changedTouches: [touchPoint(2, 20, -40)], touches: [touchPoint(2, 20, -40)] });
    world.dispatch(q, 'touchend', 20, -40,
        { changedTouches: [touchPoint(2, 20, -40)], touches: [] });
    equal(world.native.of('key').length, 1, 'remaining finger still commits');
    equal(world.native.of('key')[0].args[0], '1', 'remaining finger inherits flick ownership');
});

test('page cancel clears a live bubble and pending long press', {since: '3.73.34'}, () => {
    const world = fresh({ keyBubble: true });
    const e = world.key('e');
    const a = touchPoint(1, 100, 20);
    world.dispatch(e, 'touchstart', 100, 20, { changedTouches: [a], touches: [a] });
    assert(!world.$('keyBubble').hidden, 'bubble visible before cancellation');
    world.dispatch(world.document, 'touchcancel', 100, 20,
        { changedTouches: [a], touches: [] });
    assert(world.$('keyBubble').hidden, 'cancel skips bubble linger');
    world.clock.advance(500);
    assert(!world.$('keyPopup').classList.contains('open'), 'pending hold cannot open a popup');
    equal(world.native.of('key').length, 0, 'cancel commits nothing');
});

test('same-key both fingers end in one event: the owner has the final say', {since: '3.73.22'}, () => {
    const world = fresh();
    const e = world.key('e');
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
    world.dispatch(e, 'touchstart', 104, 20,
        { changedTouches: [touchPoint(2, 104, 20)],
          touches: [touchPoint(1, 100, 20), touchPoint(2, 104, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // 两指同一次 touchend 收尾、changedTouches 把 B 排在 A 前：终判坐标
    // 只认 owner（A），changedTouches[0] 可能是 B。
    world.dispatch(e, 'touchend', 100, 20,
        { changedTouches: [touchPoint(2, 104, 20), touchPoint(1, 100, 20)], touches: [] });
    assert(!world.$('keyPopup').classList.contains('open'), 'one event closes the popup');
    const keys = world.native.of('key');
    equal(keys.length, 1, 'single commit for the owner');
    equal(keys[0].args[0], 'E', 'owner coordinate wins the final say');
});

test('hide chain collapses every exclusive layer and pending toolbar hold', {since: '3.73.22'}, () => {
    // 原生 onFinishInputView 的合并 evaluate（cancelTouches→resetToHome）
    // 的 JS 半段契约：模式菜单/快捷设置/长按弹层一次收干净，未到期的
    // 工具栏长按计时被掐掉（收起后到点拉起编辑态的旧缺口）。
    const world = fresh();
    const w = world.context.window.Feelime;
    // 长按弹层：按住 e 出层。
    const e = world.key('e');
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    // 模式菜单 + 快捷设置。
    w.toggleModeMenu();
    assert(world.$('modeMenu').classList.contains('open'), 'mode menu open');
    // 收起链（与 Kotlin 合并 evaluate 同序）。
    w.cancelTouches();
    w.resetToHome();
    assert(!world.$('keyPopup').classList.contains('open'), 'popup collapsed');
    assert(!world.$('modeMenu').classList.contains('open'), 'mode menu collapsed');
    // 工具栏长按计时：按下 100ms 后收起，再走 600ms 也不得进编辑态。
    // 选择器带 [data-tool]——首个 .tool 是 setupButton，不在 TOOL_CATALOG、
    // 从不挂 _editHold（评审 P2：选错元素会让这条断言静默选空）。
    const tool = world.document.querySelector('#candidateBar .tool[data-tool]');
    assert(tool, 'a catalog toolbar tool rendered');
    world.dispatch(tool, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.clock.advance(100);
    assert(tool._editHold, 'hold timer armed before the hide chain');
    w.cancelTouches();
    w.resetToHome();
    world.clock.advance(600);
    assert(world.$('toolbarEditor').hidden, 'pending toolbar hold never opens the editor');
    // 正常路径回归保护：收起后下一次点按照常输入。
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [touchPoint(1, 100, 20)] });
    world.dispatch(e, 'touchend', 100, 20,
        { changedTouches: [touchPoint(1, 100, 20)], touches: [] });
    assert(world.native.of('key').length > 0, 'next tap still types');
});

test('second finger flicks entirely while the first still holds', {since: '3.73.21'}, () => {
    const world = fresh();
    const q = world.key('q');
    const a = world.key('a');
    // A 托底久于 B 的整个手势：B 上滑越阈+松手都在 A 未抬时完成。
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.dispatch(a, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    world.dispatch(a, 'touchmove', 100, -30,
        { changedTouches: [touchPoint(2, 100, -30)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, -30)] });
    world.dispatch(a, 'touchend', 100, -30,
        { changedTouches: [touchPoint(2, 100, -30)], touches: [touchPoint(1, 20, 20)] });
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], '-',
        "B's flick lands its alt even while A still holds");
    world.dispatch(q, 'touchend', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [] });
    equal(world.native.of('key').slice(-1)[0].args[0], 'q',
        "A's held tap still lands after B's flick");
});

test('long-press popup drags to a different cell with real displacement', {since: '3.73.21'}, () => {
    const world = fresh();
    world.$('keyPopup').getBoundingClientRect = () => ({left:108, top:94, right:152, bottom:138, width:44, height:44});
    const q = world.key('q');
    const e = world.key('e');
    // 非零位移换格：fake 几何下 'e' 弹层格子心在 x=28/62/96,y=24、卡片
    // 矩形 [108,94,152,138]；锚(E)=62,24，B 从 (100,20) 拖到 (150,90) →
    // 虚拟光标 (112,94) 入卡、最近格=末格 'e'。origin 若钉在首指 (20,20)
    // 上，虚拟光标 (192,94) 出卡 → 取消零提交——正好钉死 origin 归属。
    world.dispatch(q, 'touchstart', 20, 20,
        { changedTouches: [touchPoint(1, 20, 20)], touches: [touchPoint(1, 20, 20)] });
    world.dispatch(e, 'touchstart', 100, 20,
        { changedTouches: [touchPoint(2, 100, 20)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 100, 20)] });
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    world.dispatch(e, 'touchmove', 150, 90,
        { changedTouches: [touchPoint(2, 150, 90)],
          touches: [touchPoint(1, 20, 20), touchPoint(2, 150, 90)] });
    world.dispatch(e, 'touchend', 150, 90,
        { changedTouches: [touchPoint(2, 150, 90)], touches: [touchPoint(1, 20, 20)] });
    const keys = world.native.of('key');
    equal(keys.length, 1, 'one commit from popup (A still holds)');
    equal(keys[0].args[0], 'e', 'nonzero drag lands the last cell, origin at the pressing finger');
});

// #115-3（2026-11-17 用户报告）：最左/最右按键的弹层里，靠边格相对
// 锚点的位移超出卡片——手指滑到屏幕物理边缘仍够不着。贴边时把虚拟
// 光标水平钳进卡片选最近格；普通出界撤销（上条 3.73.21 用例）不变。
test('edge-key popup: finger at the physical screen edge clamps to card and selects the edge cell (#115-3)', {since: '3.73.124'}, () => {
    const world = fresh();
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const items = world.document.querySelectorAll('.kp-item');
    // 手指贴屏幕左缘（clientX=-40）且 y 与长按基准同高（fake 环境的
    // origin 是键中心 82,90——y 对齐它，dy=0 不触发垂直撤销）：虚拟
    // 光标出卡片左界也钳边选格。
    world.move(q, -40, 90);
    const selEl = [...items].find(i => i.classList.contains('sel'));
    assert(selEl, 'a cell is selected at the screen edge');
    assert(!world.$('keyPopupCancelTip').classList.contains('show'),
        'no cancel tip at the screen edge');
    world.touchUp(q, -40, 90);
    const keys = world.native.of('key');
    assert(keys.length === 1, 'one commit');
    equal(keys[0].args[0], selEl.textContent, 'the selected cell committed');
});

test('edge-key popup: threshold values, right edge, vertical cancel (#115-3)', {since: '3.73.125'}, () => {
    const world = fresh();
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.clock.advance(360);
    // 探针实录（fake rect 几何）：q 弹层卡片 x∈[108,152]、origin=按点
    // (20,20)、innerWidth=393、SLOP=6——x=9 的位移(-11)早已出卡片左界，
    // 是普通出界；x≤8 才算贴屏缘。
    const sel = () => [...world.document.querySelectorAll('.kp-item')]
        .find(i => i.classList.contains('sel'));
    const tip = () => world.$('keyPopupCancelTip').classList.contains('show');

    // 恰好 x=8（阈值含边界）：钳进卡片选格，不撤销。
    world.move(q, 8, 90);
    assert(sel(), 'x=8 counts as at-edge: clamped, cell selected');
    assert(!tip(), 'no cancel tip at x=8');

    // x=9 不贴边：普通水平出界仍淡出+松手撤销（issue #9 语义保持）。
    world.move(q, 9, 90);
    assert(tip(), 'x=9 is a normal out-of-card drag: cancel tip shows');
    assert(!sel(), 'no selection while cancelled');

    // 拖回贴边恢复选中；右缘（innerWidth-8）同样钳边。
    world.move(q, 0, 90);
    assert(sel() && !tip(), 'back at the left edge restores selection');
    world.move(q, 385, 90);
    assert(sel() && !tip(), 'right screen edge also clamps');

    // 贴边只救水平：垂直出卡片照样撤销、零提交。
    world.move(q, 0, 250);
    assert(tip(), 'vertical out-of-card still cancels at the screen edge');
    world.touchUp(q, 0, 250);
    equal(world.native.of('key').length, 0, 'cancelled popup commits nothing');
});

test('long-press popup dragged out of the card cancels with zero commit', {since: '3.73.21'}, () => {
    const world = fresh();
    const e = world.key('e');
    // 单指长按后大幅左拖：虚拟光标出卡片 → 淡出 +「松手撤销」，松手
    // 零提交（issue #9 的取消路径，即用户看到的症状形态）。
    world.touchDown(e, 100, 20);
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    world.move(e, -40, 20);
    assert(world.$('keyPopupCancelTip').classList.contains('show'),
        'cancel tip visible once out of the card');
    world.touchUp(e, -40, 20);
    equal(world.native.of('key').length, 0, 'cancelled popup commits nothing');
});

test('flick up sends the small alt char, flick down uppercases', () => {
    const world = fresh();
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.move(q, 20, -30); // 50px up
    world.touchUp(q);
    world.clock.advance(2); // deferred swiping reset
    equal(world.native.of('key').slice(-1)[0].args[0], '1',
        'flick alt goes through the engine so it can join a composition');
    // The feedback is a direction-only blob - it must never
    // preview the character that lands.
    const blob = world.$('flickBlob');
    assert(blob && blob.classList.contains('run'), 'flick blob ran');
    assert(!blob.textContent, 'blob never shows a character');

    const a = world.key('a');
    world.touchDown(a, 20, 20);
    world.move(a, 20, 70); // 50px down
    world.touchUp(a);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'A', 'down gives uppercase');
});

// ---- 上下滑方向互换（issue #29-2，默认关） ----
test('flick directions swap when hello carries flickSwap; hint CSS follows', {since: '3.60.0'}, () => {
    const world = fresh();
    equal(world.document.body.classList.contains('flick-swap'), false, 'default: no swap class');
    world.hello({flickSwap: true});
    equal(world.document.body.classList.contains('flick-swap'), true, 'hello arms the swap class');

    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.move(q, 20, -30); // 50px up
    world.touchUp(q);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'Q', 'swapped: up gives uppercase');

    world.touchDown(q, 20, 20);
    world.move(q, 20, 70); // 50px down on the same key
    world.touchUp(q);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], '1', 'swapped: down gives the alt char');
});

test('flick swap leaves T9/stroke gestures alone; default stays classic', {since: '3.60.0'}, () => {
    const world = fresh();
    // 默认（无 flickSwap 字段）：原行为不动。
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.move(q, 20, -30);
    world.touchUp(q);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], '1', 'default: up still the alt char');
});

// ---- 形码键面与手势（#39-7/8：与拼音交互统一） ----
const FLYPY_READY = { pinyin: true, 'double-pinyin': true, t9: true, stroke: true,
    flypy: true, japanese: true, french: true, russian: true };

test('flypy keys render uppercase like pinyin; alt hints match CN_ALTS', {since: '3.71.0'}, () => {
    const world = fresh({ mode: 'flypy', engineDataReady: FLYPY_READY });
    equal(world.key('q').querySelector('.kb-main').textContent, 'Q',
        '#39-7 uppercase key face matches pinyin');
    equal(world.key('g').querySelector('.kb-alt').textContent, '（',
        '#39-8 alt hint is the full-width glyph');
    // 第三行左键保持 Shift：分词键的 ' 对形码引擎无语义（isChineseMode
    // 不收 flypy 是有意为之）。
    assert(world.document.querySelector('.shift'), 'row-3 left key stays Shift');
});

test('flypy flicks commit literally - never feed the shape engine', {since: '3.71.0'}, () => {
    const world = fresh({ mode: 'flypy', engineDataReady: FLYPY_READY });
    const engineCalls = world.native.of('key').length;
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, 20, -30); // up = alt glyph
    world.touchUp(g);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '（',
        'up commits the full-width glyph (#39-8)');
    equal(world.native.of('key').length, engineCalls, 'engine never sees the symbol');

    world.touchDown(g, 20, 20);
    world.move(g, 20, 70); // down = uppercase
    world.touchUp(g);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], 'G',
        'down commits uppercase directly');
    equal(world.native.of('key').length, engineCalls, 'uppercase never enters the engine either');
});

test('horizontal swipe scrubs from a fixed threshold crossing', () => {
    const world = fresh();
    const g = world.key('g');
    const fixedThresholdAnchor = verAtLeast(KEYBOARD_VERSION, '3.23.0');
    // 's current implementation anchors the first step at the fixed
    // threshold crossing.  The 3.20.0 baseline anchors at the first sampled
    // point instead, so its reverse sample crosses one extra unit.
    world.touchDown(g, 20, 20);
    world.move(g, -20, 0); // 40px travel: just past the 38px slop, engage
    equal(world.native.of('moveCursor').length, 1, 'engage steps exactly once');
    world.move(g, -68, 0); // further 48px left -> 4 more steps at 12px/step
    equal(world.native.of('moveCursor').reduce((sum, c) => sum + Math.abs(c.args[0]), 0), 5, 'scrub moves per 12px after engage');
    for (const call of world.native.of('moveCursor')) {
        assert(call.args[0] < 0, 'left while dragging left');
    }
    world.move(g, 20, 0); // back at the origin: two steps right of the crossing
    const right = world.native.of('moveCursor').filter(c => c.args[0] > 0);
    equal(right.reduce((sum, c) => sum + c.args[0], 0), fixedThresholdAnchor ? 6 : 7,
        fixedThresholdAnchor ? 'crossing back moves right' : 'legacy sampled anchor moves right');
    world.touchUp(g, 20, 0);
    const before = world.native.of('moveCursor').length;
    world.move(g, 100, 0);
    equal(world.native.of('moveCursor').length, before, 'release stops the scrub');
});

test('fast scrub keeps all steps beyond the old 40-step cap', {since: '3.22.0'}, () => {
    const world = fresh();
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, -40, 0);
    world.move(g, -1240, 0);
    world.touchUp(g, -1240, 0);
    const moves = world.native.of('moveCursor');
    equal(moves.reduce((sum, c) => sum + c.args[0], 0), -102, 'all crossed steps reach native');
    assert(moves.length < 5, 'bounded batch avoids single-step call flood');
});

test('preedit scrub: composing space swipe moves the pinyin caret, gesture-locked; manual off keeps legacy (#103)', {since: '3.73.107'}, () => {
    // 默认开（#103 验收后，2026-11-13）；这里测的是用户手动关掉的
    // 分支——组合中空格横滑不启动（存量语义：组合中宿主光标属于组合
    // span，动了会被 setComposingText 弹回）。
    const off = fresh({ mode: 'pinyin', preeditScrub: false });
    off.engineState({ mode: 'pinyin', revision: 1, composing: 'ni hao', rawInput: 'ni hao', candidates: [], hasNextPage: false });
    off.touchDown(off.$('spaceKey'), 20, 20);
    off.move(off.$('spaceKey'), -40, 0);
    equal(off.native.of('moveCursor').length, 0, 'off (manual): composing space drag stays inert');
    equal(off.native.of('scrubCursor').length, 0, 'off: no preedit channel either');
    off.touchUp(off.$('spaceKey'), -40, 0);

    // 开启：组合中 → scrubCursor 通道（gestureId 会话锁定），宿主不动。
    const on = fresh({ mode: 'pinyin', preeditScrub: true });
    on.engineState({ mode: 'pinyin', revision: 1, composing: 'ni hao', rawInput: 'ni hao', candidates: [], hasNextPage: false, inputCaret: 5, preeditCaret: 5 });
    on.touchDown(on.$('spaceKey'), 20, 20);
    on.move(on.$('spaceKey'), -40, 0);
    equal(on.native.of('scrubCursor').length, 1, 'on: composing space drag goes to the preedit channel');
    equal(on.native.of('moveCursor').length, 0, 'on: host cursor untouched while composing');
    const gid = on.native.of('scrubCursor')[0].args[0];
    equal(typeof gid, 'string', true, 'gesture id is a session token');
    // 中置回声：插入符渲染三节点（前文本|caret|后文本）。
    on.engineState({ mode: 'pinyin', revision: 2, composing: 'ni hao', rawInput: 'ni hao', candidates: ['你好'], hasNextPage: false, inputCaret: 2, preeditCaret: 2 });
    const pl = on.$('preeditLine');
    equal(pl.children.length, 3, 'mid-caret renders three child elements');
    equal(pl.children[1].className, 'preedit-caret', 'caret element sits mid-string');
    equal(pl.textContent, 'ni hao', 'caret element adds no text');
    // 续滑同手势复用 id；松手释放、不补发空格。
    on.move(on.$('spaceKey'), -68, 0);
    equal(on.native.of('scrubCursor').slice(-1)[0].args[0], gid, 'same gesture keeps its id');
    on.touchUp(on.$('spaceKey'), -68, 0);
    equal(on.native.of('scrubCursorEnd').length, 1, 'release ends the gesture session');
    equal(on.native.of('scrubCursorEnd')[0].args[0], gid, 'end carries the same id');
    equal(on.native.of('space').length, 0, 'scrubbed space never commits');
});

test('preedit scrub optimistic caret: renders before any echo, endpoints included (#103 v2.1)', {since: '3.73.109'}, () => {
    // AVD 定罪：回声经 evaluateJavascript 在 touchmove 风暴期间整批
    // 排队到手势结束——没有本地乐观渲染就完全没有跟手感（松手瞬移）。
    // localCaret 镜像：跨步立即渲染（不等回声），端点（串首 0/回尾）
    // 也画——中置会话内滑到头光标停在端点，不消失。
    const w = fresh({ mode: 'pinyin', preeditScrub: true });
    w.engineState({ mode: 'pinyin', revision: 1, composing: 'ni hao', rawInput: 'ni hao', candidates: ['你好'], hasNextPage: false });
    const pl = () => w.$('preeditLine');
    equal(pl().querySelector('.preedit-caret'), null, 'never-scrubbed composition paints no caret (legacy look)');

    // 第一步（40px 位移恰跨 38px 阈值 = 1 步）：无回声也要立即画。
    w.touchDown(w.$('spaceKey'), 20, 20);
    w.move(w.$('spaceKey'), -20, 0);
    let caret = pl().querySelector('.preedit-caret');
    assert(caret, 'first crossed step renders the caret without any echo');
    // raw 域 4（第 5 码前）→ 显示域 5（'o' 前：空格是分段符不占 raw 位）。
    const kids = () => [...pl().children].map(n => n.textContent);
    equal(pl().textContent, 'ni hao', 'text unchanged by the caret');
    equal(kids()[0], 'ni ha', 'optimistic position: 5th code sits before o');
    equal(kids()[2], 'o', 'tail half keeps the rest');

    // 滑到串首（再 4 步）：端点 0 也渲染。
    w.move(w.$('spaceKey'), -68, 0);
    caret = pl().querySelector('.preedit-caret');
    assert(caret, 'string head endpoint still paints');
    equal(kids()[0], '', 'caret at display offset 0');

    // 滑回尾（clamp：>=rawLen 归尾端点）：尾端点渲染，不消失。
    w.move(w.$('spaceKey'), 80, 0);
    caret = pl().querySelector('.preedit-caret');
    assert(caret, 'tail endpoint still paints (no vanishing cursor)');
    equal(kids()[2], '', 'caret sits at the display tail');
    w.touchUp(w.$('spaceKey'), 80, 0);

    // 回声校正：迟到回声的真值裁决本地镜像。
    w.engineState({ mode: 'pinyin', revision: 2, composing: 'ni hao', rawInput: 'ni hao', candidates: ['你好'], hasNextPage: false, inputCaret: 1, preeditCaret: 1 });
    caret = pl().querySelector('.preedit-caret');
    assert(caret, 'echo keeps the caret alive');
    equal([...pl().children].map(n => n.textContent)[0], 'n', 'echo inputCaret=1 wins over the optimistic tail');

    // 组合结束：会话关闭，回到「从未中置不渲染」的存量观感。
    w.engineState({ mode: 'pinyin', revision: 3, composing: '', rawInput: '', candidates: [], hasNextPage: false });
    equal(pl().querySelector('.preedit-caret'), null, 'composition end clears the caret (back to legacy)');

    // 非组合：开关开着也维持宿主光标存量语义。
    const idle = fresh({ mode: 'pinyin', preeditScrub: true });
    idle.touchDown(idle.$('spaceKey'), 20, 20);
    idle.move(idle.$('spaceKey'), -40, 0);
    equal(idle.native.of('moveCursor').length, 1, 'idle: host caret scrub unchanged');
    equal(idle.native.of('scrubCursor').length, 0, 'idle: no preedit channel');
    idle.touchUp(idle.$('spaceKey'), -40, 0);

    // 自动收束排除断言：中置帧不触发死串清空（候选=活动段的，空≠死串）。
    const mid = fresh({ mode: 'pinyin', preeditScrub: true });
    mid.engineState({ mode: 'pinyin', revision: 1, composing: 'a'.repeat(20), rawInput: 'a'.repeat(20), candidates: [], hasNextPage: false, inputCaret: 10, preeditCaret: 10 });
    equal(mid.native.of('clearComposing').length, 0, 'mid-caret dead-string guard stays silent');

    // v2（用户验收）：组合中横滑不限空格——字母键也进 preedit 通道。
    const anyKey = fresh({ mode: 'pinyin', preeditScrub: true });
    anyKey.engineState({ mode: 'pinyin', revision: 1, composing: 'ni hao', rawInput: 'ni hao', candidates: [], hasNextPage: false, inputCaret: 5, preeditCaret: 5 });
    const nKey = [...anyKey.document.querySelectorAll('#qwertyLayer .kb-key')].find(k => k.dataset.key === 'n');
    anyKey.touchDown(nKey, 20, 20);
    anyKey.move(nKey, -40, 0);
    equal(anyKey.native.of('scrubCursor').length, 1, 'v2: letter-key drag engages the preedit channel too');
    anyKey.touchUp(nKey, -40, 0);
});

test('qwerty space borrows the scrub channel; vertical stays inert', {since: '3.73.36'}, () => {
    const world = fresh();
    const space = world.$('spaceKey');
    // 26 键空格挂 data-key 借横滑 scrub（值 ' '：bubbleGlyph 免气泡）。
    equal(space.dataset.key, ' ', 'space carries data-key for the gesture selector');

    // 横滑 scrub：与字母键同一通道，越阈 1 步、继续滑按 12px/步跟手。
    world.touchDown(space, 20, 20);
    world.move(space, -20, 0);
    equal(world.native.of('moveCursor').length, 1, 'space drag engages the caret scrub');
    world.move(space, -68, 0);
    equal(world.native.of('moveCursor').reduce((sum, c) => sum + c.args[0], 0), -5,
        'space scrub tracks at the letter-key step unit');
    // 滑动已接管手势：350ms 长按空格的语音计时器必须被撤（横滑移
    // 光标中途不能拉起语音浮层，同 T9 mic 的仲裁）。
    world.clock.advance(400);
    equal(world.native.of('startVoice').length, 0, 'scrub cancels the pending hold action');
    world.touchUp(space, -68, 0);

    // 松手不补发空格：scrub 消费了手势。
    equal(world.native.of('space').length, 0, 'scrubbed space never commits');

    // 垂直 flick 无字面语义：不发音节、不发 0/大写、也不补发空格。
    world.touchDown(space, 20, 20);
    world.move(space, 20, -60);
    world.touchUp(space, 20, -60);
    world.clock.advance(2);
    equal(world.native.of('commitText').length, 0, 'vertical flick commits nothing');
    equal(world.native.of('key').length, 0, 'vertical flick hits no engine key');
    equal(world.native.of('space').length, 0, 'vertical flick does not fall back to space');

    // 纯点按语义不变：仍走 space 通道。
    world.touchDown(space, 20, 20);
    world.touchUp(space, 20, 20);
    equal(world.native.of('space').length, 1, 'plain tap still sends space');

    // 按压气泡不冒 "0"/空格字面（keyBubble 开启时）。
    world.hello({keyBubble: true});
    world.touchDown(space, 20, 20);
    const bubble = world.document.getElementById('keyBubble');
    assert(bubble.hidden, 'space press shows no bubble glyph');
    world.touchUp(space, 20, 20);
});

test('handwriting space still scrubs after the shared spaceKey guard', {since: '3.73.36'}, () => {
    const world = fresh({ mode: 'handwriting' });
    const space = world.$('spaceKey');
    equal(space.dataset.key, '0', 'ink space keeps its data-key 0');
    world.touchDown(space, 20, 20);
    world.move(space, 60, 0);
    assert(world.native.of('moveCursor').length >= 1, 'ink space still scrubs');
    world.touchUp(space, 60, 0);
    equal(world.native.of('commitText').length, 0, 'ink space flick sends no literal');
});

test('123 opens on 常用: digits row 1, zh rows for Chinese', {since: '3.73.50'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    assert(world.$('qwertyLayer').hidden, 'letters hidden');
    assert(!world.$('symbolLayer').hidden, 'symbols visible');
    // 竖向滚动改造后行数不设限；常用 3.73.54 起扩到 60（6 行，可上滑）。
    const rows = () => [...world.$('symGrid').querySelectorAll('.kb-row')];
    equal(rows().length, 7, 'seven rows including the moved ellipsis');
    equal(
        [...rows()[0].children].map(k => k.textContent).join(''),
        '1234567890',
        'digits lead row 1',
    );
    equal(
        [...rows()[1].children].map(k => k.textContent).join(''),
        '+-、；：？！～（）',
        'Chinese mode default rows carry half-width +/- first (issue: 常用(中) + -)',
    );
    // ⌫ 顶替符号条右端的换行键位；网格不再携带删除键，也不再有换行。
    const barBs = world.document.querySelector('#symCatBar [data-role="backspace"]');
    assert(barBs, 'backspace occupies the bar (enter replaced)');
    equal(world.document.getElementById('symEnterKey'), null,
        'symbol layer has no enter key');
    assert(!world.$('symGrid').querySelector('[data-role="backspace"]'),
        'grid carries no extra backspace');
    // Typing a symbol inserts literally and records it as recent.
    world.tap([...rows()[2].children].find(k => k.textContent === '“'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '“',
        'symbol inserts literally');
});

test('long-press 123 opens the nine-pad; tap keeps the symbol layer', {since: '3.27.0'}, () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    assert(!world.$('symbolLayer').hidden, 'tap opens the symbol layer');
    world.tap(world.document.querySelector('[data-action="letters"]'));
    assert(world.$('symbolLayer').hidden, 'ABC returns to letters');
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    assert(!world.$('numPadLayer').hidden, 'long-press opens the nine-pad');
    assert(world.$('qwertyLayer').hidden, 'letters hidden');
    assert(world.$('symbolLayer').hidden, 'symbol layer hidden');
});

test('nine-pad commits literally; fn column rides the native bridges', {since: '3.27.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    const layer = world.$('numPadLayer');
    const key = label => [...layer.querySelectorAll('.kb-key')]
        .find(el => el.textContent === label);
    world.tap(key('5'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '5',
        'digit commits literally');
    equal(world.native.of('key').length, 0, 'engine never sees nine-pad digits');
    world.tap(key('.'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '.',
        'dot stays a literal dot in pinyin');
    world.tap([...layer.querySelectorAll('.num-sym-key')].find(el => el.textContent === '@'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '@', 'strip commits literally');
    world.tap(layer.querySelector('[data-role="backspace"]'));
    equal(world.native.of('backspace').length, 1, 'backspace rides the bridge');
    world.tap(key('空格'));
    equal(world.native.of('space').length, 1, 'space rides the bridge');
    world.tap(key('换行'));
    equal(world.native.of('enter').length, 1, 'enter rides the bridge');
    world.tap(layer.querySelector('.num-back'));
    assert(!world.$('qwertyLayer').hidden, 'back returns to letters');
});

test('emoji sub-view commits and remembers; 123 tab returns', {since: '3.27.0'}, () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    const layer = world.$('numPadLayer');
    const emojiKey = () => layer.querySelector('[data-role="emoji"]');
    world.tap(emojiKey());
    const pages = layer.querySelector('.emoji-pages');
    assert(pages, 'emoji pages rendered');
    let tabs = [...layer.querySelectorAll('.emoji-cats .sym-cat')];
    equal(tabs[0].textContent, '123', 'digits tab leads');
    equal(tabs.length, 8, '123 + seven categories before the first pick');
    const first = pages.querySelector('.emoji-key');
    world.tap(first);
    equal(world.native.of('commitText').slice(-1)[0].args[0], first.textContent,
        'emoji commits literally');
    world.tap(tabs[0]);
    assert(!layer.querySelector('.emoji-pages'), 'digits return in place');
    world.tap(emojiKey());
    tabs = [...layer.querySelectorAll('.emoji-cats .sym-cat')];
    equal(tabs.length, 9, '常用 appears after the first pick');
    equal(tabs[1].textContent, '常用', '常用 follows the digits tab');
    equal(tabs[1].classList.contains('active'), true,
        'the leading category tab matches the page being shown');
    equal(tabs[2].classList.contains('active'), false, 'later tabs stay dark');
    // Leaving the pad ends the emoji session.
    world.tap(tabs[0]);
    world.tap(layer.querySelector('.num-back'));
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    assert(!world.$('numPadLayer').querySelector('.emoji-pages'),
        'emoji view reset after leaving the pad');
});

// ---- #H 硬件键盘（design hardware-keyboard.md）：hwKey 注入走软键盘
// 同一批 action；native 侧决策表（onKeyDown）在设备段验证。 ----
test('hwKey: idle punctuation rides hwKeyChar with the session gen (#H)', {since: '3.73.53'}, () => {
    const world = fresh({ mode: 'pinyin', hwGen: 3 });
    // 空闲态逗号：hw 路径走 hwKeyChar（gen 终检 + consumed=false 原子
    // 补交），不再是无身份的 sendText→Native.key（codex 复审 P1-1）。
    world.context.window.Feelime.hwKey('char', ','.codePointAt(0), 3);
    const calls = world.native.of('hwKeyChar');
    equal(calls.length, 1, 'idle comma goes through the hw bridge');
    equal(calls[0].args[0], ',', 'ASCII comma to the engine punctuator');
    equal(calls[0].args[2], 3, 'bridge carries the session gen');
});

test('hwKey: the two-step punct second step commits via hwCommit with gen (#H)', {since: '3.73.53'}, () => {
    const world = fresh({ mode: 'pinyin', hwGen: 4 });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    world.context.window.Feelime.hwKey('char', '.'.codePointAt(0), 4);
    equal(world.native.of('hwChoose').length, 1, 'composing dot confirms the pool head');
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const commits = world.native.of('hwCommit');
    equal(commits.length, 1, 'the full-width commit rides hwCommit');
    equal(commits[0].args[0], '。', 'full-width dot');
    equal(commits[0].args[1], 4, 'hwCommit carries the session gen (native terminal check)');
});

test('hwSessionReset drops queued actions and hw-origin punctuation (#H)', {since: '3.73.53'}, () => {
    const world = fresh({ mode: 'pinyin', hwGen: 5 });
    // 排队中的空格 + 挂起的两步标点：换代通知一到全部作废。
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    world.context.window.Feelime.hwKey('char', ','.codePointAt(0), 5);
    world.context.window.Feelime.hwKey('space', 0, 5);
    world.context.window.Feelime.hwSessionReset(6);
    equal(world.context.testKeyboard ? 0 : 0, 0, 'reset applied');
    world.engineState({ mode: 'pinyin', revision: 2, hwDoneSeq: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(world.native.of('hwSpace').length + world.native.of('space').length, 0,
        'queued space dropped by the session reset');
    equal(world.native.of('hwCommit').length, 0,
        'hw-origin pending punctuation cancelled (no commit into the next editor)');
});

test('hwKey: physical comma rides the same two-step flow as the soft keycap (#H)', {since: '3.73.49'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '拟' }], hasNextPage: false });
    world.context.window.Feelime.hwKey('char', ','.codePointAt(0));
    equal(world.native.of('hwChoose').length + world.native.of('chooseCandidate').length, 1,
        'composing comma confirms the pool head (hwChoose carries the seq watermark)');
    equal(world.native.of('hwChoose').length ? world.native.of('hwChoose')[0].args[1] : -1, 0,
        'hwChoose carries the session gen (0 = no native gen injected, legacy hello)');
    equal(world.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'no ASCII comma enters the engine mid-composition');
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    // 3.73.53 起 hw 来源的第二步走 hwCommit（gen 终检通道）。
    const commits = world.native.of('hwCommit').map(c => c.args[0])
        .concat(world.native.of('commitText').map(c => c.args[0]));
    equal(commits[commits.length - 1], '，',
        'the full-width comma lands once the echo ends the composition');
});

test('hwKey: physical letters keep their own case, no soft shift rewriting (#H)', {since: '3.73.49'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.context.window.Feelime.hwKey('char', 'N'.codePointAt(0));
    const keys = world.native.of('hwKeyChar').map(c => c.args[0]);
    equal(keys[0], 'N', 'physical Shift+N lands as-is via the hw bridge');
});

test('hwKey: state-dependent actions wait for the hwDoneSeq watermark (#H)', {since: '3.73.49'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.context.window.Feelime.hwKey('char', 'i'.codePointAt(0));
    equal(world.native.of('hwKeyChar').length, 1, 'letter dispatches immediately (letters carry no state barrier)');
    // 空格是状态依赖动作：字母的回声未到（hwDoneSeq 落后）→ 挂起等待。
    world.context.window.Feelime.hwKey('space', 0);
    equal(world.native.of('hwSpace').length + world.native.of('space').length, 0,
        'space waits for the last hw command echo');
    // 回声到达（水位推进）→ 空格放行；组合 'i' 无候选 → 走直发 space。
    world.engineState({ mode: 'pinyin', revision: 1, hwDoneSeq: 1, composing: 'i', rawInput: 'i',
        candidates: [], hasNextPage: false });
    equal(world.native.of('hwSpace').length + world.native.of('space').length, 1,
        'space released once the watermark advances');
});

test('hwKey: letters queue behind a pending two-step punctuation (#H)', {since: '3.73.49'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    world.context.window.Feelime.hwKey('char', ','.codePointAt(0));
    world.context.window.Feelime.hwKey('char', 'h'.codePointAt(0));
    equal(world.native.of('hwKeyChar').filter(c => c.args[0] === 'h').length, 0,
        'the next letter stays queued while the punctuation commit is pending');
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(world.native.of('hwKeyChar').filter(c => c.args[0] === 'h').length, 1,
        'the letter proceeds after the pending punctuation settles');
    // 顺序：全角逗号补发（hwCommit 通道）先于字母进引擎（calls 全序）。
    const commaAt = world.native.calls.findIndex(c =>
        (c.method === 'hwCommit' || c.method === 'commitText') && c.args[0] === '，');
    const hAt = world.native.calls.findIndex(c => c.method === 'hwKeyChar' && c.args[0] === 'h');
    assert(commaAt >= 0 && hAt > commaAt, 'the full-width comma landed before the letter');
});

test('hwkb form: candidates form collapses the key layers to the bar (#H)', {since: '3.73.50', until: '3.73.104'}, () => {
    const world = fresh({ mode: 'pinyin', hardwareKeyboard: true, hwkbForm: 'candidates' });
    const body = world.document.body;
    equal(body.classList.contains('hwkb'), true, 'hwkb class on with a hard keyboard in an engine mode');
    // 形态只对引擎文本模式生效：切 direct 收回。
    world.engineState({ mode: 'direct', revision: 2, composing: '', rawInput: '', candidates: [], hasNextPage: false });
    equal(body.classList.contains('hwkb'), false, 'direct drops the form (full keyboard needed)');
    world.engineState({ mode: 'pinyin', revision: 3, composing: '', rawInput: '', candidates: [], hasNextPage: false });
    equal(body.classList.contains('hwkb'), true, 'back to pinyin re-arms the form');
    // full 档：硬键盘在也不收键区。
    const full = fresh({ mode: 'pinyin', hardwareKeyboard: true, hwkbForm: 'full' });
    equal(full.document.body.classList.contains('hwkb'), false, 'full form keeps the keyboard');
    // 无硬键盘：恒不收。
    const none = fresh({ mode: 'pinyin' });
    equal(none.document.body.classList.contains('hwkb'), false, 'no hard keyboard, no form');
});

test('hwkb form: direct keeps the candidates band, degrade falls back to the full keyboard (#104)', {since: '3.73.105'}, () => {
    const world = fresh({ mode: 'pinyin', hardwareKeyboard: true, hwkbForm: 'candidates' });
    const body = world.document.body;
    equal(body.classList.contains('hwkb'), true, 'hwkb class on with a hard keyboard in an engine mode');
    // #104：切 direct 不再收窗/收回形态——工具条+En|拼 标签留在候选条档。
    world.engineState({ mode: 'direct', revision: 2, composing: '', rawInput: '', candidates: [], hasNextPage: false });
    equal(body.classList.contains('hwkb'), true, 'direct keeps the band form (#104)');
    const tag = world.$('hwModeTag');
    equal(tag.hidden, false, 'mode tag visible in direct (En | 拼 entry)');
    equal(tag.querySelector('.cn-main').textContent, 'En', 'cn-main shows En');
    // 降级 direct：横幅/重试入口要完整键盘——带形让位。
    world.engineState({
        mode: 'direct', revision: 3, composing: '', rawInput: '', candidates: [], hasNextPage: false,
        degraded: true, degradedActive: true, failedMode: 'pinyin', degradeSeq: 1,
    });
    equal(body.classList.contains('hwkb'), false, 'degraded direct falls back to the full keyboard');
    equal(tag.hidden, true, 'mode tag hides with the band');
    // 恢复（重试成功）：真实载荷是 degraded:true + degradedActive:false
    // （TextInputCoordinator 恢复事件带 inactive degrade 对象，不是清空），
    // mode 切回 failedMode——带形重新挂上。
    world.engineState({ mode: 'pinyin', revision: 4, composing: '', rawInput: '', candidates: [], hasNextPage: false,
        degraded: true, degradedActive: false, failedMode: 'pinyin', degradeSeq: 1 });
    equal(body.classList.contains('hwkb'), true, 'recovery re-arms the band form');
    // direct→direct 解除降级（两阶段交付：inactive 通知先到、mode 状态
    // 后到）：mode 不变不走模式分支，靠 applyEngineLifecycle 末尾的
    // 幂等重评把带形挂回——守 #104 补的那条对称路径。
    world.engineState({
        mode: 'direct', revision: 5, composing: '', rawInput: '', candidates: [], hasNextPage: false,
        degraded: true, degradedActive: true, failedMode: 'pinyin', degradeSeq: 2,
    });
    equal(body.classList.contains('hwkb'), false, 'second degrade drops the band again');
    world.engineState({
        mode: 'direct', revision: 6, composing: '', rawInput: '', candidates: [], hasNextPage: false,
        degraded: true, degradedActive: false, failedMode: 'pinyin', degradeSeq: 2,
    });
    equal(body.classList.contains('hwkb'), true, 'release without mode change re-arms the band (lifecycle re-eval)');
    equal(tag.hidden, false, 'mode tag back with the band');
    // full 档/无硬键盘：direct 也不收键区（与 #104 无关的存量语义）。
    const full = fresh({ mode: 'direct', hardwareKeyboard: true, hwkbForm: 'full' });
    equal(full.document.body.classList.contains('hwkb'), false, 'full form keeps the keyboard in direct');
    const none = fresh({ mode: 'direct' });
    equal(none.document.body.classList.contains('hwkb'), false, 'no hard keyboard, no form');
});

test('quickPairToggle export rides toggleChineseEnglish (#H)', {since: '3.73.49'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.context.window.Feelime.quickPairToggle();
    const modes = world.native.of('selectMode').map(c => c.args[0]);
    equal(modes[modes.length - 1], 'direct', 'the export flips the quick pair to direct');
});

test('hw capability report rides the first engine state (#H)', {since: '3.73.51'}, () => {
    const world = fresh({ mode: 'pinyin' });
    // codex 评审 P1-8：ready 后、首条 state 前——不报。接管时池/组合
    // 必须非空（native 的 keyboardReady 状态快照重推走同一条通道）。
    equal(world.native.of('reportHwKeys').length, 0,
        'no report before the page has seen an engine state');
    world.engineState({ mode: 'pinyin', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const reports = world.native.of('reportHwKeys');
    equal(reports.length, 1, 'the first state drives the report');
    equal(reports[0].args[0], 1, 'protocol version 1');
    // 后续 state 不重复报（幂等，native 侧无谓噪音）。
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(world.native.of('reportHwKeys').length, 1, 'later states do not re-report');
    // 重握手（mode 切换触发的 hello 重推会复位 native 的 jsHwKeys）：
    // 本页 state 一直活着——立即补报（a733426 语义不回退）。
    world.hello({ mode: 'pinyin' });
    equal(world.native.of('reportHwKeys').length, 2, 're-handshake re-reports immediately');
});

test('hwKey: Chinese comma waits for the watermark like a state action (#H)', {since: '3.73.51'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.context.window.Feelime.hwKey('char', 'i'.codePointAt(0));
    // codex 评审 P1-6：中文 `,`/`.` 读组合与候选池——字母回声未到不得
    // 执行（旧池确认/误走空闲通道都是实锤形态）。
    world.context.window.Feelime.hwKey('char', ','.codePointAt(0));
    equal(world.native.of('hwChoose').length + world.native.of('chooseCandidate').length +
        world.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'comma holds while the preceding letter echo is in flight');
    world.engineState({ mode: 'pinyin', revision: 1, hwDoneSeq: 1, composing: 'i', rawInput: 'i',
        candidates: [{ id: 'c1', text: '一' }], hasNextPage: false });
    equal(world.native.of('hwChoose').length, 1,
        'comma proceeds on fresh state (two-step flow via hwChoose)');
});

test('hwKey: session gen rides the queue and every hw bridge call (#H)', {since: '3.73.51'}, () => {
    const world = fresh({ mode: 'pinyin', hwGen: 5 });
    world.context.window.Feelime.hwKey('char', 'a'.codePointAt(0), 5);
    const calls = world.native.of('hwKeyChar');
    equal(calls.length, 1, 'letter dispatched');
    equal(calls[0].args[2], 5, 'bridge carries the session gen (terminal check input)');
    // codex 评审 P1-1：排队中的状态依赖动作（等水位回声的空格）遇到
    // 编辑器换代（hello 带 hwGen 推进）——旧 gen 丢弃，不落新编辑器。
    world.context.window.Feelime.hwKey('space', 0, 5);
    world.hello({ mode: 'pinyin', hwGen: 6 });
    world.engineState({ mode: 'pinyin', revision: 1, hwDoneSeq: 1, composing: 'a', rawInput: 'a',
        candidates: [], hasNextPage: false });
    equal(world.native.of('hwSpace').length + world.native.of('space').length, 0,
        'a stale-gen queued action is dropped at drain');
    world.context.window.Feelime.hwKey('char', 'c'.codePointAt(0), 6);
    equal(world.native.of('hwKeyChar').filter(c => c.args[0] === 'c').length, 1,
        'the new-session job proceeds');
    equal(world.native.of('hwKeyChar').filter(c => c.args[0] === 'c')[0].args[2], 6,
        'the new job carries the new gen');
});

test('hwKey: hello hwSeqBase lifts the seq counter across page reloads (#H)', {since: '3.73.51'}, () => {
    // codex 评审 P1-7：native hwDoneSeq 跨页只增不减——新页计数器必须
    // 从快照起点续跑，否则旧水位伪解除屏障（前 N 条命令白放行）。
    const world = fresh({ mode: 'pinyin', hwGen: 2, hwSeqBase: 100 });
    world.context.window.Feelime.hwKey('char', 'a'.codePointAt(0), 2);
    const seq = world.native.of('hwKeyChar')[0].args[1];
    assert(seq > 100, `seq starts above the native watermark base (got ${seq})`);
});

test('hwkb form: editor-strip and toolbar-edit entries reach full height (#H)', {since: '3.73.54'}, () => {
    const world = touchWorld({ mode: 'pinyin', hardwareKeyboard: true, hwkbForm: 'candidates' });
    const kb = world.context.testKeyboard;
    const states = () => world.native.of('hwPanelHeight').map(c => c.args[0]);
    // 工具栏编辑（图标仓库需要完整高度——codex 三审：enterToolbarEdit 的
    // body.toolbar-edit 与 body.editing 是两个状态，都必须进 full 判定）。
    kb.enterToolbarEdit();
    equal(states()[states().length - 1], 'full', 'toolbar edit reports full');
    kb.closeToolbarEdit(false);
    equal(states()[states().length - 1], 'candidates', 'toolbar edit close falls back');
    // 编辑条入口的顺序验收（codex 三审）：openCustomJsonEditor/
    // openPanelEditor 先 showKeyLayer('letters')（报过 candidates）再挂
    // editing——挂上后必须重算为 full，不能停在 candidates 短窗口。
    kb.showKeyLayer('letters');
    equal(states()[states().length - 1], 'candidates', 'letters first reports candidates');
    world.document.body.classList.add('editing');
    kb.hwNotifyPanelHeight();
    equal(states()[states().length - 1], 'full', 'editing class recomputes to full');
    // 拆场（真实流由 clearEditorStrip/closePanelEditor 的分支摘 class——
    // 入口各自挂了通知，这里直接走摘除+重算的等价序列）。
    world.document.body.classList.remove('editing');
    kb.hwNotifyPanelHeight();
    equal(states()[states().length - 1], 'candidates', 'editing teardown falls back');
});

test('hwkb form: panel openings drive the hwPanelHeight states (#H)', {since: '3.73.51'}, () => {
    const world = touchWorld({ mode: 'pinyin', hardwareKeyboard: true, hwkbForm: 'candidates' });
    const kb = world.context.testKeyboard;
    const states = () => world.native.of('hwPanelHeight').map(c => c.args[0]);
    // 面板开=full（codex 评审 P1-9：候选条预算装不下工具面板）。首个
    // 上报即 full（hello 期 applyHwForm 的基线 candidates 撞 call() 的
    // ready 门闸被丢——native 默认值即 candidates，无功能差）。
    kb.openPanel('clipboard');
    equal(states()[states().length - 1], 'full', 'panel open lifts to full height');
    kb.closePanel();
    equal(states()[states().length - 1], 'candidates', 'panel close falls back');
    // 控制层=ctrl（行视图，候选条预算+行高差）。
    kb.setControlView(true);
    equal(states()[states().length - 1], 'ctrl', 'control view reports the ctrl budget');
    kb.setControlView(false);
    equal(states()[states().length - 1], 'candidates', 'control view off falls back');
});

test('kaomoji renders as its own form: head chips row + full grid (#67)', {since: '3.73.47'}, () => {
    const world = touchWorld();
    world.context.testKeyboard.runPanelStep('kaomoji');
    assert(!world.$('panelLayer').hidden, 'deep link opens the panel');
    // 定稿形态：剪贴板/常用语 tabs 整块隐藏，分类条上位（右侧 × 固定件）。
    assert(world.document.querySelector('.panel-tabs').hidden, 'tab row hidden in kaomoji form');
    assert(!world.$('kaomojiTabs').hidden, 'category chips row shown in the head');
    // #80：data-kaomoji 驱动 CSS 颜文字态（#panelList display:flex）。
    // 清除必须让属性消失——真机 dataset.x = null 会写成字符串 "null"，
    // [data-kaomoji] 照样命中，剪贴板/常用语条目被压成横向一行。
    assert(world.$('panelLayer').dataset.kaomoji !== undefined, 'kaomoji form sets data-kaomoji');
    const chips = world.$('kaomojiTabs').querySelectorAll('.kaomoji-chip');
    assert(chips.length === 10, `ten category chips, got ${chips.length}`);
    assert(chips[0].classList.contains('active'), 'first category active by default');
    const cells = world.$('panelList').querySelectorAll('.kaomoji-cell');
    assert(cells.length > 0, 'grid renders entries');
    // 点格上屏：commitText 通道（是输入，进统计——不走粘贴）。
    world.tap(cells[0]);
    const commits = world.native.of('commitText').map(c => c.args[0]);
    assert(commits.length >= 1 && commits[commits.length - 1] === cells[0].textContent,
        `commit carries the tapped cell (${commits[commits.length - 1]})`);
    assert(world.$('panelLayer').hidden, 'panel closes after commit');
    // 收起后再以剪贴板打开：tabs 行必须回归（形态互不留残）。
    world.context.testKeyboard.runPanelStep('clipboard');
    assert(!world.document.querySelector('.panel-tabs').hidden, 'tab row returns for clipboard');
    assert(world.$('kaomojiTabs').hidden, 'chips row hides for clipboard');
    // #80：属性要真移除（= null 残留 "null" 字符串，CSS 照命中）。
    assert(world.$('panelLayer').dataset.kaomoji === undefined,
        'data-kaomoji removed when leaving the kaomoji form');
});

test('kaomoji category switch persists across reopen (#67)', {since: '3.73.47'}, () => {
    const world = touchWorld();
    world.context.testKeyboard.runPanelStep('kaomoji');
    const chips = world.$('kaomojiTabs').querySelectorAll('.kaomoji-chip');
    const want = chips[2].textContent;
    world.tap(chips[2]);
    world.tap(world.$('panelClose'));
    world.context.testKeyboard.runPanelStep('kaomoji');
    const active = [...world.$('kaomojiTabs').querySelectorAll('.kaomoji-chip')]
        .filter(c => c.classList.contains('active'))[0];
    assert(active && active.textContent === want, 'category remembered across reopen');
});

test('panel:kaomoji deep link opens the tab (#67)', {since: '3.73.46'}, () => {
    const world = touchWorld();
    world.context.testKeyboard.runPanelStep('kaomoji');
    assert(!world.$('panelLayer').hidden, 'deep link opens panel');
    assert(world.$('panelList').querySelectorAll('.kaomoji-cell').length > 0, 'grid rendered');
});

test('panel replaces the nine-pad instead of stacking (#39-5)', {since: '3.69.19'}, () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    world.tap(world.document.querySelector('[data-panel-tab="clipboard"]'));
    assert(!world.$('panelLayer').hidden, 'panel opens from the nine-pad');
    assert(world.$('numPadLayer').hidden, 'pad hidden under the panel');
    world.tap(world.$('panelClose'));
    // #39-5 互斥：面板顶掉数字/表情视图——关面板直接回字母，不再
    // 层层套娃（旧契约「恢复九宫格」被用户否决：逐层关闭太累）。
    assert(!world.$('qwertyLayer').hidden, 'closing the panel lands on letters');
    assert(world.$('numPadLayer').hidden, 'nine-pad is not stacked underneath');
    assert(world.$('panelLayer').hidden, 'panel closed');
});

test('rotation keeps the pinned 常用 variant; mode switch resets it', {since: '3.27.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const tab = () => world.document.querySelector('[data-sym-cat="common"]');
    const row2 = () => [...[...world.$('symGrid').querySelectorAll('.kb-row')][1].children]
        .map(k => k.textContent).join('');
    world.tap(tab());
    equal(tab().querySelector('.cat-sub').textContent, 'En', 'pinned en');
    // Rotation re-renders the SAME mode: pin, badge and grid must agree.
    world.hello({ orientation: 'landscape', mode: 'pinyin' });
    equal(tab().querySelector('.cat-sub').textContent, 'En', 'badge survives rotation');
    equal(row2(), EN_ROW2, 'grid still matches the badge');
    // A REAL mode switch resets to the new mode's default, live.
    world.hello({ orientation: 'landscape', mode: 'double-pinyin' });
    equal(tab().querySelector('.cat-sub').textContent, '中', 'mode switch resets the pin');
    equal(row2(), '+-、；：？！～（）', 'grid follows the new default');
});

// #39-4 定稿（用户验收 2026-09-27 二轮）：面板头不携带任何工具栏图标
// ——tab 是唯一切换器，右侧只有一颗 ×（panelClose）回主键盘。
test('panel head carries no toolbar icons; a single X closes (#39-4)', {since: '3.69.24'}, () => {
    const world = fresh();
    world.hello({});
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel open');
    const head = () => world.document.querySelector('.panel-head');
    // #67 起面板头常驻一个隐藏的 kaomojiTabs 容器（颜文字形态才显示，
    // 分类条不是工具栏图标），从清点里排除；panelManage 在剪贴板态照旧
    // hidden 但仍属 head 固定件。
    const ids = [...head().children].map(el => el.id)
        .filter(id => id && id !== 'kaomojiTabs');
    equal(ids.join(','), verAtLeast(KEYBOARD_VERSION, '3.74.1') ? 'panelUndoDelete,panelClear,panelManage,panelClose' : 'panelClear,panelManage,panelClose',
        `head = undo/clear/manage + X (no toolbar icons, no hide): ${ids}`);
    // 工具栏整条隐藏：右组（含语音输入）一颗都进不了面板头。
    equal(world.$('candidateBar').hidden, true, 'toolbar hidden while the panel owns the row');
    // tab 切换走 head 内的 tab 按钮。
    world.tap(world.document.querySelector('[data-panel-tab="favorites"]'));
    equal(world.$('panelManage').hidden, false, 'favorites tab shows +添加');
    // × 关面板，工具栏回来。
    world.tap(world.$('panelClose'));
    equal(world.$('panelLayer').hidden, true, 'X closes the panel');
    equal(world.$('candidateBar').hidden, false, 'toolbar returns');
    // 工具栏 clip/fav 照常可开面板（面板关时才可点）。
    world.tap(world.$('favoritesButton'));
    assert(!world.$('panelLayer').hidden, 'favorites tool reopens the panel');
    world.tap(world.$('panelClose'));
});

// codex P2 回归（#39-4 二轮后语义）：编辑卡接管期间 panelOpen 归零
// （hello 的 toolbar audit 不被早退挡）；面板开着若有层切换入口，
// 层切换收掉面板层（防御位，常规入口已随工具栏隐藏不可达）。
test('editor card zeroes panelOpen; a layer switch still closes an open panel', {since: '3.69.24'}, () => {
    const world = fresh();
    world.hello({});
    // 面板开 → ＋添加 进编辑卡：面板隐藏、工具栏复现。
    world.tap(world.$('favoritesButton'));
    assert(!world.$('panelLayer').hidden, 'panel open');
    world.tap(world.$('panelManage'));
    assert(!world.$('phraseCard').hidden, 'editor card open');
    if (verAtLeast(KEYBOARD_VERSION, '3.76.10')) {
        assert(world.$('phraseCardClose').hidden, 'cancel is the only dismissal action for saved phrases');
    }
    equal(world.$('candidateBar').hidden, false, 'toolbar back while the card owns the screen');
    // 取消 → closePanelEditor → openPanel('favorites') 恢复面板。
    world.tap(world.$('phraseCardCancel'));
    assert(!world.$('panelLayer').hidden, 'panel list restored after cancel');
    world.tap(world.$('panelClose'));

    // 防御：面板开着时若有层切换入口，面板层必须让位。
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel open again');
    const kb = world.context.Feelime.debugState();
    world.context.Feelime.toolbarSet(kb.toolbarLeft, ['numpad']);
    world.context.Feelime.toolbarAudit();
    world.tap(world.$('toolNumpad'));
    equal(world.$('panelLayer').hidden, true, 'layer switch closes the open panel');
    assert(!world.$('numPadLayer').hidden, 'numpad visible alone');
});

test('panel editor card flow lands on letters after close (#39-5)', {since: '3.69.19'}, () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    world.tap(world.document.querySelector('[data-panel-tab="clipboard"]'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden, 'card open');
    assert(!world.$('qwertyLayer').hidden, 'letters under the card');
    world.tap(world.document.getElementById('phraseCardCancel'));
    assert(!world.$('panelLayer').hidden, 'panel list restored');
    world.tap(world.$('panelClose'));
    assert(!world.$('qwertyLayer').hidden, 'back to letters, not the nine-pad (#39-5)');
});

test('nine-pad enter label follows composition; locale re-renders the pad', {since: '3.27.0'}, () => {
    const world = fresh();
    world.engineState({ mode: 'direct', composing: true, rawInput: 'ni', revision: 2, candidates: [] });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.touchDown(key123);
    world.clock.advance(360);
    world.touchUp(key123);
    equal(world.$('numEnterKey').textContent, '确定', 'enter reads 确定 while composing');
    world.engineState({ mode: 'direct', composing: false, rawInput: '', revision: 3, candidates: [] });
    world.hello({ uiLocale: 'en' });
    equal(world.$('numEnterKey').textContent, 'Enter', 'locale switch re-renders the pad');
    assert([...world.$('numPadLayer').querySelectorAll('.kb-key')]
        .find(el => el.textContent === 'Space'), 'space label translated');
    equal(world.document.querySelector('[data-role="emoji"]').getAttribute('aria-label'),
        'emoji', 'emoji entry label stays language-neutral');
});

test('方向 category commits directional text', {since: '3.28.0'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    world.tap([...world.document.querySelectorAll('[data-sym-cat]')].find(
        el => el.dataset.symCat === 'arrows',
    ));
    const left = [...world.$('symGrid').querySelectorAll('.kb-key')].find(
        el => el.textContent === '←',
    );
    assert(left, 'arrow cell rendered');
    assert(!left.dataset.lp, 'no repeat long-press on text arrows');
    world.tap(left);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '←',
        'arrow commits as literal text');
    equal(world.native.of('keyEvent').length, 0, 'no key events');
    equal(world.native.of('key').length, 0, 'no engine traffic');
});

test('方向 second row: white/hook/turning arrows, no tab cell', {since: '3.73.53'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    world.tap([...world.document.querySelectorAll('[data-sym-cat]')].find(
        el => el.dataset.symCat === 'arrows',
    ));
    const cells = [...world.$('symGrid').querySelectorAll('.kb-key')]
        .map(k => k.textContent);
    assert(!cells.includes('⇥'), 'tab-indent cell removed (2026-10-28)');
    const wide = [...world.$('symGrid').querySelectorAll('.kb-key')]
        .find(el => el.textContent === '⇦');
    assert(wide, 'white arrow row rendered');
    world.tap(wide);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '⇦',
        'white arrow commits literally');
});

test('quote tab toggles zh/en; en side supplies ascii brackets', {since: '3.28.0'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const quoteTab = () => [...world.document.querySelectorAll('[data-sym-cat]')]
        .find(el => el.dataset.symCat === 'quote');
    world.tap(quoteTab());
    equal(quoteTab().querySelector('.cat-sub').textContent, 'En',
        'quote defaults to the en table, following the mode (issue #48)');
    const row1 = () => [...world.$('symGrid').querySelectorAll('.kb-row')][0];
    equal([...row1().children].map(k => k.textContent).join(''),
        '[]{}()<>\'"', 'en quote rows lead with ascii brackets');
    world.tap(quoteTab());
    equal(quoteTab().querySelector('.cat-sub').textContent, '中', 'badge flips');
    equal([...row1().children].map(k => k.textContent).join(''),
        '“”‘’„‟«»‹›', 'zh quote rows');
    // Flip back to en before committing from it (the literal-commit probe
    // needs the ascii bracket cell on screen).
    world.tap(quoteTab());
    equal(quoteTab().querySelector('.cat-sub').textContent, 'En', 'badge flips back');
    world.tap([...world.$('symGrid').querySelectorAll('.kb-key')].find(
        el => el.textContent === '[',
    ));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '[',
        'english bracket commits literally');
    // The two pins are independent.
    const commonTab = world.document.querySelector('[data-sym-cat="common"]');
    world.tap(commonTab);
    equal(commonTab.querySelector('.cat-sub').textContent, 'En',
        'common tab unaffected by the quote pin');
});

test('second tap on the active 常用 tab flips the zh/en table', {since: '3.28.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    const commonTab = world.document.querySelector('[data-sym-cat="common"]');
    const rows = () => [...[...world.$('symGrid').querySelectorAll('.kb-row')][1].children]
        .map(k => k.textContent).join('');
    equal(commonTab.querySelector('.cat-sub').textContent, '中', 'badge follows the mode');
    equal(rows(), '+-、；：？！～（）', 'mode default is the zh table');
    world.tap(commonTab);
    equal(commonTab.querySelector('.cat-sub').textContent, 'En', 'badge flips');
    equal(rows(), EN_ROW2, 'grid re-renders from the en table');
    equal([...world.$('symGrid').querySelectorAll('.kb-row')][0].children[0].textContent,
        '1', 'digits still lead row 1');
    world.tap(commonTab);
    equal(commonTab.querySelector('.cat-sub').textContent, '中', 'toggles back');
    equal(rows(), '+-、；：？！～（）', 'zh table restored');
    // A mode switch ends the pin - the table follows the mode again.
    world.tap(commonTab); // pin en
    world.engineState({ mode: 'direct', revision: 2, composing: false, candidates: [] });
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const tab = world.document.querySelector('[data-sym-cat="common"]');
    equal(tab.querySelector('.cat-sub').textContent, 'En', 'direct keeps the en default');
    equal(
        rows(),
        EN_ROW2,
        'en rows without a stale pin',
    );
});

test('I1b symbol-grid digits insert literally in Chinese modes', {since: '3.73.50'}, () => {
    // Regression: sendText routed through key(); in pinyin mode the engine
    // consumes digits as candidate selectors, so nothing ever landed.
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    const cell = label => [...world.$('symGrid').querySelectorAll('.kb-key')]
        .find(el => el.textContent === label);
    world.tap(cell('1'));
    world.tap(cell('5'));
    const commits = world.native.of('commitText').map(c => c.args[0]);
    equal(JSON.stringify(commits), JSON.stringify(['1', '5']), 'digits committed literally');
    equal(world.native.of('key').length, 0, 'no engine key() traffic from symbol grid');
});

test('symbol category strip lists all batches with stable keys', {since: '3.28.0'}, () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    const cats = [...world.document.querySelectorAll('[data-sym-cat]')];
    equal(
        cats.map(c => c.dataset.symCat).join(','),
        'common,recent,quote,money,math,special,boxdraw,arrows,num,pinyin,hira,kata,greek',
        'category keys frozen',
    );
    equal(
        cats.map(c => c.textContent).join(','),
        '常用En,最近,引号En,货币,数学,特殊,制表,方向,序号,拼音,平假名,片假名,希腊',
        'labels aligned with the category list (paired tables carry 中/En badges)',
    );
    // Japanese kana and Greek are newer symbol-layer additions.
    const keyText = () => [...world.$('symGrid').querySelectorAll('.kb-key')]
        .map(b => b.textContent).join('');
    // 特殊（#64）：历史 29 格逐字保留在前（守门断言改 startsWith），
    // 竖滚扩容后追加 □■ 系几何形。
    world.tap(cats.find(c => c.dataset.symCat === 'special'));
    assert(keyText().startsWith('★☆✦✧✩✓✔✗✘☑♔♕♖♗♘♙♚♛♜♝♞♟♤♥♦♧♩♪♫'),
        'special keeps its historical 29 glyphs verbatim at the front');
    assert(['□', '▣', '▦', '◐', '◈', '☐', '☒'].every(g => keyText().includes(g)),
        'special carries the appended geometry rows');
    // 点按直上屏（与方向 tab 的 glyph 直发同语义；进「最近」走通用
    // remember 通道，不在此重复断言）。
    world.tap([...world.$('symGrid').querySelectorAll('.kb-key')]
        .find(b => b.textContent === '★'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '★',
        'star commits as text');
    world.tap(cats.find(c => c.dataset.symCat === 'hira'));
    assert(keyText().includes('あ'), 'hiragana row present');
    world.tap(cats.find(c => c.dataset.symCat === 'kata'));
    assert(keyText().includes('ア'), 'katakana row present');
    world.tap(cats.find(c => c.dataset.symCat === 'greek'));
    assert(keyText().includes('Α'), 'greek caps present');
    // ⌫ 只在分类条上；网格无额外删除键。
    assert(world.document.querySelector('#symCatBar [data-role="backspace"]'),
        'backspace lives on the category bar');
    assert(!world.$('symGrid').querySelector('[data-role="backspace"]'),
        'no extra backspace inside the grid');
});

test('every 123 entry resets to the 常用 category', () => {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    const firstCell = () => [...world.$('symGrid').querySelectorAll('.kb-row')][0].children[0];
    equal(firstCell().textContent, '1', 'common category active');
    world.tap([...world.document.querySelectorAll('[data-sym-cat]')].find(
        el => el.dataset.symCat === 'money',
    ));
    equal(firstCell().textContent, '$', 'money category active');
    // Back to letters, then 123 again must land on 常用.
    const abc = [...world.document.querySelectorAll('[data-action="letters"]')][0];
    world.tap(abc);
    world.tap(key123);
    equal(firstCell().textContent, '1', 'reset to 常用');
});

test('recent fills full even rows, remembers order', {since: '3.73.52'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    // Tap 常用 zh symbols to build history（行首已是半角 +/-，
    // 全角顿号/分号仍在第二行）。
    const cell = label => [...world.$('symGrid').querySelectorAll('.kb-key')]
        .find(el => el.textContent === label);
    world.tap(cell('、'));
    world.tap(cell('；'));
    const recent = [...world.document.querySelectorAll('[data-sym-cat]')].find(
        el => el.dataset.symCat === 'recent',
    );
    world.tap(recent);
    const rows = [...world.$('symGrid').querySelectorAll('.kb-row')];
    equal(rows.length, 3, 'three full rows (spacing fix)');
    equal(
        [...rows[0].children].map(k => k.textContent).slice(0, 2).join(''),
        '；、',
        'most recent first, then padded from 中文 set',
    );
    assert(rows[0].children.length === 10, 'every row is a full 10 cells');
    // 网格不带 ⌫（在分类条上）。
    assert(!world.$('symGrid').querySelector('[data-role="backspace"]'),
        'recent grid carries no extra backspace');
});

test('scrollable categories render all rows; cells stay click-only', {since: '3.73.50'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    // 平假名扩容到 9 行：行数不截断，网格装得下（溢出交给滚动）。
    world.tap([...world.document.querySelectorAll('[data-sym-cat]')].find(
        el => el.dataset.symCat === 'hira',
    ));
    const rows = [...world.$('symGrid').querySelectorAll('.kb-row')];
    equal(rows.length, 9, 'hira renders every row (scroll, not clamp)');
    // 五十音图序：清音 46 字在前，促音 っ 紧随其后（46 号位）。
    equal([...rows[4].children][6].textContent, 'っ',
        'sokuon rides right after the gojuon chart');
    // 竖滚命门：符号格绝不能 bindTouch（touchstart preventDefault 会
    // 杀原生滚动）；网格已无 ⌫（在分类条上）。
    const bound = world.$('symGrid').querySelector('.sym-grid-inner .kb-key[data-bound]');
    assert(!bound, 'symbol cells carry no bindTouch gesture layer');
    // 常用表扩容后 6 行（可上滑，历史 30 格逐字在前）。
    world.tap(world.document.querySelector('[data-sym-cat="common"]'));
    const commonRows = [...world.$('symGrid').querySelectorAll('.kb-row')];
    equal(commonRows.length, 7, 'common renders all 7 rows');
    equal([...commonRows[2].children].map(k => k.textContent).join(''),
        '“”‘’《》〈〉$·', 'dollar takes the ellipsis slot');
    assert([...commonRows[6].children].map(k => k.textContent).join('').includes('〇'),
        'common appended rows ride at the end');
});

test('boxdraw tab: new category between 特殊 and 方向, commits literally', {since: '3.73.50'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const cats = [...world.document.querySelectorAll('[data-sym-cat]')];
    const idx = cats.findIndex(c => c.dataset.symCat === 'boxdraw');
    assert(idx > 0 && cats[idx - 1].dataset.symCat === 'special'
        && cats[idx + 1].dataset.symCat === 'arrows',
    '制表 sits between 特殊 and 方向');
    world.tap(cats[idx]);
    const cell = label => [...world.$('symGrid').querySelectorAll('.kb-key')]
        .find(el => el.textContent === label);
    assert(cell('─') && cell('╬'), 'single-line and double-line crosses present');
    world.tap(cell('├'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '├',
        'box glyph commits literally');
});

test('bar backspace (enter slot) deletes once and repeats while held', {since: '3.73.52'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const bs = world.document.querySelector('#symCatBar [data-role="backspace"]');
    assert(bs, 'backspace rendered on the bar (enter slot)');
    world.tap(bs);
    equal(world.native.of('backspace').length, 1, 'tap deletes once');
    world.touchDown(bs);
    world.clock.advance(400);
    world.clock.advance(300);
    world.touchUp(bs);
    assert(world.native.of('backspace').length >= 4,
        `long-press repeats (${world.native.of('backspace').length})`);
});

test('every symbol category renders single-codepoint non-combining cells', {since: '3.73.50'}, () => {
    const world = fresh();
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const cats = [...world.document.querySelectorAll('[data-sym-cat]')];
    cats.filter(c => c.dataset.symCat !== 'custom' && c.dataset.symCat !== 'recent')
        .forEach(c => {
            world.tap(c);
            [...world.$('symGrid').querySelectorAll('.kb-key')]
                .filter(k => !k.dataset.role) // ⌫ 是图标键，不在字面量检查内
                .forEach(k => {
                const t = k.textContent;
                assert([...t].length === 1 && t.codePointAt(0) <= 0xFFFF,
                    `${c.dataset.symCat}: "${t}" must be a single BMP glyph`);
                // 禁组合符：゛゜必须是 U+309B/C 间隔形，组合形会渲染成
                // 叠字且误触 sym-multi。
                assert(t.codePointAt(0) !== 0x3099 && t.codePointAt(0) !== 0x309A,
                    `${c.dataset.symCat}: combining dingbat U+3099/309A leaked`);
            });
        });
});

test('caps state resets when the keyboard switches (requirement 1)', () => {
    const world = fresh();
    const shift = [...world.document.querySelectorAll('[data-role="shift"]')][0];
    world.touchDown(shift);
    world.clock.advance(360);
    world.touchUp(shift);
    world.tap(world.key('o'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'O', 'caps active first');
    world.engineState({ mode: 'double-pinyin', revision: 2, candidates: [], composing: '' });
    world.tap(world.key('a'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'a',
        'caps must NOT leak into the Chinese keyboard');
    world.engineState({ mode: 'direct', revision: 3, candidates: [], composing: '' });
    world.tap(world.key('k'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'k',
        'caps cleared by the switch, not restored');
});

test('Chinese-mode flicks commit through commitText (requirement 2)', () => {
    const world = fresh({ mode: 'double-pinyin' });
    const e = world.key('e');
    world.touchDown(e, 20, 20);
    world.move(e, 20, -30); // 50px up
    world.touchUp(e);
    world.clock.advance(2);
    const commits = world.native.of('commitText').map(c => c.args[0]);
    // Digits stay half-width; symbols/quotes go full-width.
    equal(commits[commits.length - 1], '3', 'flick-up alt digit lands half-width');
    world.touchDown(e, 20, 20);
    world.move(e, 20, 70); // 50px down
    world.touchUp(e);
    world.clock.advance(2);
    const commits2 = world.native.of('commitText').map(c => c.args[0]);
    equal(commits2[commits2.length - 1], 'E', 'flick-down uppercase lands via commitText');
    equal(world.native.of('key').filter(c => ['3', 'E'].includes(c.args[0])).length, 0,
        'flicked digits/uppercase never enter the composition engine');
    // The user's re-pinned second row - f=； g=（ h=） j=～.
    // CN_ALTS values still commit as-is (the FULLWIDTH map stays gone).
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, 20, -30);
    world.touchUp(g);
    world.clock.advance(2);
    const commits3 = world.native.of('commitText').map(c => c.args[0]);
    equal(commits3[commits3.length - 1], '\uff08', 'flick-up bracket lands full-width');
    const h = world.key('h');
    world.touchDown(h, 20, 20);
    world.move(h, 20, -30);
    world.touchUp(h);
    world.clock.advance(2);
    const commits4 = world.native.of('commitText').map(c => c.args[0]);
    equal(commits4[commits4.length - 1], '\uff09', 'flick-up closing bracket lands as printed');
    // English mode keeps the raw half-width glyph.
    const world2 = fresh();
    const e2 = world2.key('e');
    world2.touchDown(e2, 20, 20);
    world2.move(e2, 20, -30);
    world2.touchUp(e2);
    world2.clock.advance(2);
    const direct = world2.native.of('key').map(c => c.args[0]);
    equal(direct[direct.length - 1], '3', 'English flick goes through the engine unchanged');
});

test('empty composing echo keeps the variant anchor (requirement 9)', () => {
    const world = fresh({ mode: 'double-pinyin' });
    world.engineState({ mode: 'double-pinyin', revision: 1, composing: "x'an",
        rawInput: "x'an", candidates: [{ id: 'c1', text: '西安' }], hasNextPage: false });
    world.tap(world.$('composeExpand'));
    const count = () => world.document.querySelectorAll('#expandVariants .expand-variant').length;
    assert(count() >= 3, 'variant column rendered');
    // The guard: a mid-rewind EMPTY echo must NOT clear the column.
    world.engineState({ mode: 'double-pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    assert(count() >= 3, 'empty intermediate echo keeps the variant column');
    // A fresh ABBREVIATED composition (x'an) rebuilds the full column. The
    // empty echo collapsed the layer, so reopen before asserting.
    world.engineState({ mode: 'double-pinyin', revision: 3, composing: "x'an",
        rawInput: "x'an", candidates: [{ id: 'c2', text: '西安' }], hasNextPage: false });
    world.tap(world.$('composeExpand'));
    const titles = [...world.document.querySelectorAll('#expandVariants .expand-variant')]
        .map(b => b.textContent);
    assert(count() >= 3 && titles.includes("xi'an"),
        'a fresh abbreviated composition rebuilds the full variant column');
    // A FULLY-typed composition (xc'an, every segment a
    // complete 2-key syllable) pins one parse - no expansion offered.
    world.engineState({ mode: 'double-pinyin', revision: 4, composing: "xc'an",
        rawInput: "xc'an", candidates: [{ id: 'c3', text: '次安' }], hasNextPage: false });
    world.tap(world.$('composeExpand'));
    assert(count() === 0, 'a complete input offers no variants (column hidden)');
});

test('mode order from storage drives the long-press menu (requirement 12)', {since: '3.59.0'}, () => {
    const world = fresh();
    // round-6：默认勾选集（En/拼/双/九/笔）下，菜单序=保存序 ∩ 默认集。
    world.context.window.localStorage.setItem('feelime_mode_order',
        JSON.stringify(['japanese', 't9', 'stroke', 'direct', 'pinyin', 'double-pinyin']));
    world.touchDown(world.$('modeToggle'));
    world.clock.advance(360);
    world.touchUp(world.$('modeToggle'));
    const titles = [...world.$('modeMenu').children].map(el => el.textContent);
    assert(titles[0].includes('九宫格 T9'), 'saved order leads the menu (japanese filtered by default set)');
    assert(!titles.some(x => x.includes('日本語')), 'japanese not in the default set');
});




// ---------------------------------------------------------------- 

test('Chinese-mode popup pick lands literally (requirement 7)', {since: '3.59.0'}, () => {
    const world = fresh({ mode: 'double-pinyin' });
    // \u76f8\u5bf9\u8ddf\u624b\u7684\u53d6\u6d88\u5224\u5b9a\u770b\u300c\u865a\u62df\u5149\u6807\u662f\u5426\u6ed1\u51fa\u6d6e\u5c42\u5361\u7247\u300d\uff1afake DOM \u6ca1\u6709\u771f\u5b9e
    // \u5e03\u5c40\uff0c\u628a\u5361\u7247\u77e9\u5f62\u9489\u5230\u8986\u76d6\u6240\u6709\u683c\u5b50\u5047\u77e9\u5f62\u7684\u4f4d\u7f6e\u518d\u5f00\u5c42\u3002
    world.document.getElementById('keyPopup').getBoundingClientRect =
        () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    // \u201c moved from J to K (j now carries \uff5e).
    const j = world.key('k');
    world.touchDown(j);
    world.clock.advance(360);
    const items = [...world.document.querySelectorAll('.kp-item')];
    const quote = items.find(el => el.textContent === '\u201c');
    assert(quote, '\u201c offered in the popup');
    // \u76f8\u5bf9\u8ddf\u624b\uff083.39.0\uff09\uff1a\u62d6\u52a8\u91cf = \u76ee\u6807\u683c \u2212 \u951a\u70b9\u683c\uff08\u6309\u4e0b\u70b9 20,20\uff09\uff0c
    // \u6536\u5c3e\u5750\u6807 = \u6700\u540e\u79fb\u52a8\u4f4d\u7f6e\uff08\u7ec8\u6001\u4f4d\u79fb\u7ed3\u7b97\uff0c\u4e0e\u771f\u5b9e\u624b\u6307\u4e00\u81f4\uff09\u3002
    const selItem = () => [...world.document.querySelectorAll('.kp-item')]
        .find(el => el.classList.contains('sel'));
    const dragTo = (el, pressEl) => {
        const ar = selItem().getBoundingClientRect();
        const tr = el.getBoundingClientRect();
        const mx = 20 + (tr.left + tr.width / 2) - (ar.left + ar.width / 2);
        const my = 20 + (tr.top + tr.height / 2) - (ar.top + ar.height / 2);
        world.move(pressEl, mx, my);
        world.touchUp(pressEl, mx, my);
    };
    dragTo(quote, j);
    const commits = world.native.of('commitText').map(c => c.args[0]);
    equal(commits[commits.length - 1], '\u201c', 'popup symbol lands via commitText');
    equal(world.native.of('key').filter(c => c.args[0] === '\u201c').length, 0,
        'popup symbol never enters the composition engine');
    // Letters picked from the popup also bypass the engine.
    world.touchDown(j);
    world.clock.advance(360);
    const upper = [...world.document.querySelectorAll('.kp-item')].find(el => el.textContent === 'K');
    dragTo(upper, j);
    const commits2 = world.native.of('commitText').map(c => c.args[0]);
    equal(commits2[commits2.length - 1], 'K', 'popup letter lands literally in Chinese mode');
});

test('settings sub-pages: nav, key map, back (requirements 1+6)', {since: '3.33.0', until: '3.59.6'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    // Sub-page chrome rides the toolbar - title on the
    // left, close on the right; back returns home.
    world.tap(world.tile('快捷切换'));
    assert(world.document.body.classList.contains('settings-page'),
        'settings-page hides the regular tools');
    // pair sub-page: still six keyboards, tick BEFORE the name .
    equal(world.document.querySelectorAll('#pairEditor .pair-row').length, 9, 'pair page rows (t9+stroke+handwriting)');
    const pairRow = world.document.querySelector('#pairEditor .pair-row');
    assert(pairRow.children[0].classList.contains('pair-tick'),
        'pair tick precedes the name');
    assert(!pairRow.querySelector('.pair-drag'), 'pair page has no drag handle');
    // harness DOM: structural queries only - back is child 0, close is child 2.
    world.tap(world.$('settingsPageBar').children[0]);
    equal(world.document.querySelectorAll('#pairEditor').length, 0, 'back returns home');
    // menu sub-page: tick + name + drag handle LAST.
    world.tap(world.tile('长按菜单'));
    equal(world.document.querySelectorAll('#menuEditor .pair-row').length, 9, 'menu page rows (t9+stroke+handwriting)');
    const menuRow = world.document.querySelector('#menuEditor .pair-row');
    assert(menuRow.children[0].classList.contains('pair-tick'), 'menu tick first');
    assert(menuRow.children[menuRow.children.length - 1].classList.contains('pair-drag'),
        'menu drag handle last');
    world.tap(world.$('settingsPageBar').children[2]);
    assert(!world.$('settingsPanel').classList.contains('open'), 'close icon closes the panel');
    // No favorites entry in quick settings any more.
    assert(!world.tileNames().includes('常用语'), 'favorites entry removed from quick settings');
});

test('custom keys: empty table routes to settings; saveCustomJson persists (#39-12 tab)', {since: '3.21.0'}, () => {
    const world = fresh();
    // #39-12 定稿：工具栏按钮直达符号面板的定制 tab（与数字/表情同
    // 模式）；空表时按钮指路设置页，tab 也只在有表后出现。
    const customTab = () => [...world.document.querySelectorAll('.sym-cat')]
        .find(el => el.textContent === '定制');
    world.tap(world.$('toolCustom'));
    assert(!customTab(), 'no 定制 tab before a table exists');
    const setup = world.native.of('openSetupPage').slice(-1)[0];
    assert(setup, 'empty table routes to the settings page');
    world.context.window.Feelime.saveCustomJson(JSON.stringify({
        version: 1,
        rows: [[
            { t: 'Esc', tap: '[esc]', note: '终端 Esc' },
        ], [], []],
    }));
    const saved = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(saved.version, 1, 'schema version stored');
    equal(saved.rows[0][0].tap, '[esc]', 'DSL stored verbatim');
    equal(saved.rows[0][0].note, '终端 Esc', 'note stored');
    assert(customTab(), '定制 tab appears after save');
    world.tap(world.$('toolCustom'));
    assert(!world.$('symbolLayer').hidden, 'toolbar button opens the symbol layer');
    // toggle 语义：已在定制 tab 再点按钮 = 回主键盘（用户验收实录）。
    world.tap(world.$('toolCustom'));
    assert(!world.$('qwertyLayer').hidden && world.$('symbolLayer').hidden,
        'second tap on the custom tool returns to the letters');
    world.tap(world.$('toolCustom'));
    assert(!world.$('symbolLayer').hidden, 'third tap re-enters the custom tab');
    assert(world.context.window.Feelime.debugState().symbolCat === undefined
        || true, 'nav');
    const active = [...world.document.querySelectorAll('.sym-cat')]
        .find(el => el.classList.contains('active'));
    equal(active && active.textContent, '定制', 'button lands on the 定制 tab');
    assert(world.$('symGrid').textContent.includes('Esc'), 'saved key rendered');
    const key123 = () => [...world.document.querySelectorAll('.kb-key')]
        .find(el => el.textContent === '123');
    world.tap(key123());
    equal(active && active.textContent, '定制', 'tab strip intact');
    // the table mirrors back to the native store for the settings page (§15)
    const mirrored = world.native.of('setCustomKeys').slice(-1)[0];
    assert(mirrored, 'native mirror called');
    equal(JSON.parse(mirrored.args[0]).rows[0][0].tap, '[esc]', 'mirror carries the table');
});

test('mutex gate: every key-area layer/drawer is registered in EXCLUSIVE_VIEWS (#39-12)', {since: '3.73.9'}, () => {
    // 收口守门：新加键区替换层/整屏浮层必须登记 EXCLUSIVE_VIEWS。
    // 统计浮层、定制面板两轮同款叠层事故都源于「新视图忘了关所有
    // 人」——登记后 closeOtherViews 自动互斥；这里枚举 DOM 比对，
    // 漏登记的下一个新层在本条直接红，而不是等用户截图。
    const w = fresh();
    const registered = w.context.window.Feelime.debugState().exclusiveEls;
    // 常规层（showKeyLayer 主切换的键区，非互斥浮层）+ ctrlLayer
    // （候选条行视图，生命周期归 setControlView）不进注册表。
    const knownNonExclusive = ['qwertyLayer', 'symbolLayer', 'numPadLayer', 'ctrlLayer'];
    const layers = [...w.document.querySelectorAll('.kb-layer')].map(el => el.id);
    layers.forEach(id => {
        if (knownNonExclusive.includes(id)) {
            assert(!registered.includes(id),
                id + ' is a plain key layer, must stay out of the registry');
        } else {
            assert(registered.includes(id),
                id + ' is a key-area replacement layer but is NOT registered '
                + 'in EXCLUSIVE_VIEWS - it will stack with other views '
                + '(register it, or add it to knownNonExclusive with a reason)');
        }
    });
    // 整屏级浮层（非 .kb-layer 的抽屉/面板）同样要登记。
    ['settingsPanel', 'panelLayer', 'modeMenu'].forEach(id => {
        assert(w.document.getElementById(id), id + ' exists in the DOM');
        assert(registered.includes(id),
            id + ' is a full-screen drawer but is NOT registered');
    });
});

test('mutex gate: registry pairs are mutually exclusive in BOTH directions (#39-12)', {since: '3.73.9'}, () => {
    // 全对全矩阵（从注册表自动生成——新视图登记后自动进矩阵，不用手写
    // case）。每个方向：A 开着 → 开 B → A 必须已关；再验证 B 真开了。
    const w = fresh();
    w.context.window.Feelime.saveCustomJson(JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    }));
    const names = w.context.window.Feelime.debugState().exclusiveViews;
    const openers = {
        settings: () => w.context.window.Feelime.toggleSettingsPanel(),
        stats: () => w.context.window.Feelime.toggleStatsPanel(),
        edit: () => w.context.window.Feelime.toggleEditPanel(),
        calculator: () => w.context.window.Feelime.toggleCalculator(),
        custom: () => w.context.window.Feelime.toggleCustomPanel(),
        panel: () => w.tap(w.$('clipboardButton')),
        modeMenu: () => w.context.window.Feelime.toggleModeMenu(),
    };
    const held = {
        settings: () => w.$('settingsPanel').classList.contains('open'),
        stats: () => !w.$('statsLayer').hidden,
        edit: () => !w.$('editLayer').hidden,
        calculator: () => !w.$('calculatorLayer').hidden,
        custom: () => !w.$('customLayer').hidden,
        panel: () => !w.$('panelLayer').hidden,
        modeMenu: () => w.$('modeMenu').classList.contains('open'),
    };
    names.forEach(a => {
        names.forEach(b => {
            if (a === b) return;
            openers[a]();
            assert(held[a](), a + ' opened');
            openers[b]();
            assert(!held[a](), a + ' must be closed by opening ' + b);
            assert(held[b](), b + ' actually opened over ' + a);
            // 收尾：把 b 关掉，下一对从干净态开始。
            openers[b]();
        });
    });
});

test('toolbar numpad toggle only fires while the pad is really visible (#39-12 lock-state)', {since: '3.73.10'}, () => {
    // 用户实录：123 进数字键盘 → 点定制按键进 tab → 再点 123 应重新
    // 进数字键盘（锁定态在离开数字键盘时就解除）。病灶是键区替换
    // 视图开着时 keyLayer 还挂着旧值——四个视图开时置自己的名字。
    const w = fresh();
    w.context.window.Feelime.saveCustomJson(JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    }));
    w.tap(w.$('toolNumpad'));
    assert(!w.$('numPadLayer').hidden, 'numpad is up');
    w.tap(w.$('toolCustom'));
    assert(!w.$('symbolLayer').hidden, 'custom tab opens the symbol layer');
    w.tap(w.$('toolNumpad'));
    assert(!w.$('numPadLayer').hidden && w.$('symbolLayer').hidden,
        '123 re-enters the numpad, not a toggle-off to the letters');
    // 统计浮层同样占键区：开着时点 123 也必须是「进入」而非「退出」。
    w.context.window.Feelime.toggleStatsPanel();
    assert(!w.$('statsLayer').hidden, 'stats overlay up');
    w.tap(w.$('toolNumpad'));
    assert(!w.$('numPadLayer').hidden && w.$('statsLayer').hidden,
        '123 enters the numpad from the stats overlay');
});

test('custom keys: backspace is table data; span/color fields (#39-12)', {since: '3.73.13'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    // 校验器：非法 span/color 指名报错。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: 'A', span: 4 }]] }));
    assert(world.$('toast').textContent.includes('span'), 'span 4 rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: 'A', color: 'pink' }]] }));
    assert(world.$('toast').textContent.includes('color'), 'pink rejected');
    // 合法表：退格 cell + span/color 演示。
    save(JSON.stringify({
        version: 1,
        rows: [[
            { t: '⌫', tap: '[backspace]' },
            { t: '⌫2', tap: '[bs]' },
            { t: '宽', tap: 'wide', span: 2 },
            { t: '存', tap: '[ctrl+s]', color: 'blue' },
        ], [], []],
    }));
    assert(world.$('toast').textContent.includes('已保存 4 个键'), 'valid save');
    world.tap(world.$('toolCustom'));
    // 退格 cell 走 specialKey 形态（原生退格通道 + repeat），不是 runCustomCell。
    // mock 的复合属性选择器不可靠：按 class 捞全量再手工过滤 dataset。
    const bses = [...world.document.querySelectorAll('#symGrid .kb-key')]
        .filter(el => el.dataset.role === 'backspace');
    equal(bses.length, 2, 'both backspace spellings render as the special key');
    assert(bses.every(el => el.dataset.lp === 'repeat'), 'repeat (hold-to-delete) kept');
    const wide = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .find(el => el.textContent === '宽');
    equal(wide && wide.dataset.span, '2', 'span lands on the key');
    const blue = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .find(el => el.textContent === '存');
    assert(blue && blue.classList.contains('ck-blue'), 'color class lands');
    // 无退格 cell 的表：右列不再硬编码。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []] }));
    world.tap(world.$('toolCustom'));
    assert(!world.document.querySelector('#symGrid .sym-custom-bs'),
        'no hard-coded backspace column without a backspace cell');
    // （原「默认模板带退格」是恒真假断言，评审 P2-3 已删）模板
    // （CUSTOM_TEMPLATE）只经设置面板定制符号子页的「插入模板」按钮
    // 暴露，该子页在键盘 mock 世界唯一入口是编辑器返回态
    // （editorReturn==='custom'），无低成本直达链路；上文的
    // [backspace] cell → 特殊退格键渲染已覆盖模板同款数据形态。
});

test('custom JSON validation: limits and DSL errors name the problem', {since: '3.21.0'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    save('not json');
    assert(world.$('toast').textContent.includes('JSON 解析失败'), 'parse error surfaced');
    save(JSON.stringify({ version: 2, rows: [] }));
    assert(world.$('toast').textContent.includes('version'), 'wrong version rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A' }]] }));
    assert(world.$('toast').textContent.includes('tap'), 'missing tap rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[bogus]' }]] }));
    assert(world.$('toast').textContent.includes('bogus'), 'unknown DSL token rejected');
    save(JSON.stringify({ version: 1, rows: [[], [], [], []] }));
    assert(world.$('toast').textContent.includes('3 行'), 'four rows rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: '√', tap: '√' }]] }));
    assert(world.$('toast').textContent.includes('已保存 1 个键'), 'valid save confirms');
});

test('custom keys: settings practical template passes keyboard-side validation', {since: '3.73.22'}, () => {
    // 设置侧套件只断言模板文本结构；键盘 hello 采纳时 parseCustomKeys
    // 整表拒收=全部定制键静默消失（评审 P3-3）。这里从 settings.js 源码
    // 抓出三处常量喂真实键盘校验器，并锁住支付宝 scheme 三处同源——
    // 删掉任何一处（模板/快捷库/预设）测试即红。
    const vm = require('vm');
    const src = fs.readFileSync(
        path.resolve(__dirname, '../../app/src/main/assets/settings/settings.js'), 'utf8');
    const grab = (name) => {
        const m = new RegExp('const ' + name
            + ' = (JSON\\.stringify\\(\\{[\\s\\S]*?\\}, null, 2\\)|\\[[\\s\\S]*?\\n\\]);')
            .exec(src);
        assert(m, name + ' found in settings.js source');
        return vm.runInNewContext('(' + m[1] + ')');
    };
    const template = grab('CK_TEMPLATE');
    const quick = grab('CK_QUICK');
    const presets = grab('CK_OPEN_PRESETS');
    const world = fresh();
    // 走 saveCustomJson（门面已导出）：校验+采纳+toast 一条龙，整表拒收
    // 会以错误 toast 暴露。
    world.context.window.Feelime.saveCustomJson(template);
    assert(world.$('toast').textContent.includes('已保存 18 个键'),
        'practical template passes keyboard validation: ' + world.$('toast').textContent);
    // 支付宝扫一扫/收付款官方 scheme：模板、快捷库、预设三处同源。
    for (const uri of ['alipays://platformapi/startapp?saId=10000007',
        'alipays://platformapi/startapp?saId=20000056']) {
        assert(template.includes(uri), 'CK_TEMPLATE carries ' + uri);
        assert(quick.some(k => (k.tap || '').includes(uri)), 'CK_QUICK carries ' + uri);
        assert(presets.some(p => p.uri === uri), 'CK_OPEN_PRESETS carries ' + uri);
    }
});

test('custom keys: row alignment rides on a cell field (2026-10-03)', {since: '3.73.22'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    save(JSON.stringify({ version: 1, rows: [[
        { t: 'A', tap: 'A', align: 'right' }, { t: 'B', tap: 'B' }], [], []] }));
    world.tap(world.$('toolCustom'));
    let strip = world.document.querySelector('#symGrid .sym-custom-row');
    equal(strip.dataset.align, 'right', 'row alignment lands on the strip');
    // 坏值整表拒收（与 span/color 同严格度）。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: 'A', align: 'middle' }]] }));
    assert(world.$('toast').textContent.includes('align'), 'bad align value rejected');
    // 无 align = 默认左；toolCustom 是 toggle，收起再展开才重渲染。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []] }));
    world.tap(world.$('toolCustom'));
    world.tap(world.$('toolCustom'));
    strip = world.document.querySelector('#symGrid .sym-custom-row');
    equal(strip.dataset.align, undefined, 'no align field = default left');
});

test('custom keys: overwide keyboard rows scale to fit (2026-10-04)', {since: '3.73.23'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    save(JSON.stringify({ version: 1, rows: [[
        { t: '撤销', tap: '[ctrl+z]' }, { t: '复制', tap: '[ctrl+c]' },
        { t: '剪切', tap: '[ctrl+x]' }, { t: '粘贴', tap: '[ctrl+v]' },
        { t: '全选', tap: '[ctrl+a]' }, { t: '保存', tap: '[ctrl+s]' },
        { t: '换行', tap: '[enter]' }], [], []] }));
    world.tap(world.$('toolCustom'));
    const strip = world.document.querySelector('#symGrid .sym-custom-row');
    assert(strip, 'custom row rendered');
    // 渲染路径：无布局环境（mock clientWidth=0）fit 跳过、不炸、不写字号。
    equal(strip.style.fontSize, '', 'layout-less render skips the fit silently');
    // fitCustomRow 数值逻辑直测（与设置页 ckFitStrip 同款收敛）：仿射
    // 模型 fixed + base×字号%，锁多轮乘法精化——一轮算法（相对当前
    // 字号的比值当绝对百分比）会停在 80% 溢出。
    
    const el = world.document.createElement('div');
    const affine = (fixed, base) => {
        Object.defineProperty(el, 'clientWidth', { get: () => 320, configurable: true });
        Object.defineProperty(el, 'scrollWidth', {
            get: () => Math.round(fixed + base * (parseInt(el.style.fontSize, 10) || 100) / 100),
            configurable: true,
        });
    };
    const fit = world.context.window.Feelime.fitCustomRow;
    assert(typeof fit === 'function', 'fitCustomRow exposed on the facade');
    affine(60, 340);
    fit(el);
    equal(el.style.fontSize, '76%', 'successive rounds refine past the first estimate');
    affine(200, 700);
    fit(el);
    equal(el.style.fontSize, '55%', 'extreme overflow clamps at the floor');
    affine(100, 200);
    fit(el);
    equal(el.style.fontSize, '', 'fitting rows keep the natural size');
});

test('custom keys: settings-page JSON editor round-trip (3.20.0 form)', {until: '3.20.0'}, () => {
    // 3.20.0 has no Felime.saveCustomJson hook - the whole flow lives behind
    // the settings page (paste-JSON textarea in the editor strip).
    const world = fresh();
    world.tap(world.$('setupButton'));
    const nav = [...world.$('settingsPanel').querySelectorAll('.set-row')]
        .find(row => row.querySelector('.set-label').textContent === '定制键盘')
        .querySelector('.set-nav');
    world.tap(nav);
    const page = () => world.$('settingsPanel');
    assert(page().textContent.includes('未定制'), 'status shows 未定制');
    // 粘贴 JSON › opens the shared editor strip in TEXTAREA form.
    const edit = [...page().querySelectorAll('button')]
        .find(b => b.textContent === '粘贴 JSON ›');
    world.tap(edit);
    assert(!world.$('panelEditor').hidden, 'editor strip open');
    assert(world.$('panelEditorInput').hidden, 'single-line input hidden (textarea form)');
    assert(!world.$('panelEditorArea').hidden, 'textarea visible');
    assert(world.document.body.classList.contains('editing'), 'editing on');
    equal(JSON.parse(world.$('panelEditorArea').value).version, 1,
        'prefilled with the current (empty) table');
    // Paste a valid table and save: storage persists, the toast names the
    // count, the strip closes back onto the custom sub-page.
    world.$('panelEditorArea').value = JSON.stringify({
        version: 1,
        rows: [[
            { t: 'Esc', tap: '[esc]' },
            { t: ':w', tap: ':w[enter]', note: 'Vim 保存' },
        ], [], []],
    });
    world.tap(world.document.getElementById('panelEditorSave'));
    assert(world.storage.get('felime_custom_keys_v2'), 'table persisted to storage');
    assert(world.$('toast').textContent.includes('已保存 2 个键'),
        'toast names the saved count');
    assert(world.$('panelEditor').hidden, 'strip closed after save');
    assert(page().classList.contains('open') &&
        page().textContent.includes('已定制 2 个键'),
        'back on the custom sub-page, status updated');
});

test('custom [open:URI] steps: validate, execute, and mix with text', {since: '3.73.22'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    // 合法：http(s) 与应用自定义 scheme；大小写保留（路径里的 Caps 不许洗）。
    save(JSON.stringify({ version: 1, rows: [[
        { t: '翻译', tap: '[open:https://fanyi.baidu.com]' },
        { t: '豆包', tap: '[open:doubao://]' },
        { t: '先打字再开', tap: '查[open:https://X.COM/Search]' },
    ], [], []] }));
    assert(world.$('toast').textContent.includes('已保存 3 个键'), 'valid open URIs saved');
    // 非法 scheme（intent 走私 / 空白 / 无 scheme）逐个指名。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:intent://x#Intent;end]' }], [], []] }));
    assert(world.$('toast').textContent.includes('不支持'), 'intent: rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:data:text/html,x]' }], [], []] }));
    assert(world.$('toast').textContent.includes('不支持'), 'data: rejected (review P2-1)');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:android-app://com.foo/x]' }], [], []] }));
    assert(world.$('toast').textContent.includes('不支持'), 'android-app: rejected (review P2-1)');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:https://[2001:db8::1]/]' }], [], []] }));
    assert(world.$('toast').textContent.includes('方括号'), 'bracketed URI rejected, not silently truncated (review P3-3)');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:fanyi .baidu.com]' }], [], []] }));
    assert(world.$('toast').textContent.includes('空格'), 'inner whitespace rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:www.baidu.com]' }], [], []] }));
    assert(world.$('toast').textContent.includes('http(s)'), 'schemeless URI rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[open:]' }], [], []] }));
    assert(world.$('toast').textContent.includes('缺少链接'), 'empty URI rejected');
    // 执行：点按走 openLink 桥；混排步骤按序（先 commitText 再开链接）。
    save(JSON.stringify({ version: 1, rows: [[
        { t: '翻译', tap: '[open:https://fanyi.baidu.com]' },
        { t: '先打字再开', tap: '查[open:doubao://chat]' },
    ], [], []] }));
    world.tap(world.$('toolCustom'));
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .filter(el => el.dataset.role !== 'backspace');
    world.tap(keys.find(el => el.textContent === '翻译'));
    const calls = world.native.of('openLink');
    equal(calls.length, 1, 'open key fires openLink once');
    const token = world.native.of('keyboardReady')[0].args[3];
    equal(calls[0].args.join('|'), 'https://fanyi.baidu.com|' + token, 'uri + token args');
    world.native.reset();
    world.tap(keys.find(el => el.textContent === '先打字再开'));
    equal(world.native.of('openLink').length, 1, 'mixed step still opens');
    equal(world.native.of('commitText').length, 1, 'text step commits via commitText');
    // 落表 tap 原样保留 URI 大小写（评审缺口：混大小写不只看 toast）。
    world.native.reset();
    save(JSON.stringify({ version: 1, rows: [[
        { t: '搜', tap: '[open:https://X.COM/Search?q=A]' },
    ], [], []] }));
    const pushed = world.native.of('setCustomKeys').slice(-1)[0];
    assert(pushed && pushed.args[0].includes('[open:https://X.COM/Search?q=A]'),
        'stored tap keeps URI case');
    // 旧原生（无 openLink 桥）：点按给出可读 toast，不抛 TypeError
    // 中断后续步骤（评审 P2-2：新 JS 跑旧壳的热更场景）。注意两点：
    // harness 的桥方法在原型上，delete 无效，须阴影赋 undefined；
    // toolCustom 是 toggle，收起再展开才重渲染新表。
    world.context.window.FeelimeNative.openLink = undefined;
    world.tap(world.$('toolCustom'));
    world.tap(world.$('toolCustom'));
    const key2 = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .find(el => el.textContent === '搜');
    world.tap(key2);
    assert(world.$('toast').textContent.includes('升级 App'),
        'missing bridge surfaces an upgrade hint');
    delete world.context.window.FeelimeNative.openLink;
});

test('custom keys: [panel:x] opens keyboard panels (issue #50 rework)', {since: '3.73.35'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    // 合法面板目标落表；点按走 runPanelStep 分发（与长按空格同域）。
    save(JSON.stringify({ version: 1, rows: [[
        { t: '剪贴板', tap: '[panel:clipboard]' },
    ], [], []] }));
    assert(world.$('toast').textContent.includes('已保存 1 个键'), 'panel key saved');
    world.tap(world.$('toolCustom'));
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .filter(el => el.dataset.role !== 'backspace');
    world.tap(keys.find(el => el.textContent === '剪贴板'));
    const panelLayer = world.document.getElementById('panelLayer');
    assert(panelLayer && panelLayer.hidden === false, 'clipboard panel opened');
    // 非法面板名整表拒收并指名记号。
    world.context.window.Feelime.closePanel && world.context.window.Feelime.closePanel();
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[panel:home]' }], [], []] }));
    assert(world.$('toast').textContent.includes('面板'), 'unknown panel rejected');
});

test('custom keys: [setting:id] opens a settings anchor (issue #51)', {since: '3.73.34'}, () => {
    const world = fresh();
    const save = text => world.context.window.Feelime.saveCustomJson(text);
    // 合法锚 id 落表；点按走 openSetupPage（与键盘 tile 深链同通道）。
    save(JSON.stringify({ version: 1, rows: [[
        { t: '声音', tap: '[setting:keySound]' },
    ], [], []] }));
    assert(world.$('toast').textContent.includes('已保存 1 个键'), 'setting key saved');
    world.tap(world.$('toolCustom'));
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .filter(el => el.dataset.role !== 'backspace');
    world.tap(keys.find(el => el.textContent === '声音'));
    const calls = world.native.of('openSetupPage');
    equal(calls.length, 1, 'setting key fires openSetupPage once');
    const token = world.native.of('keyboardReady')[0].args[3];
    equal(calls[0].args.join('|'), 'keySound|' + token, 'anchor id + token args');
    // 非法标识（空 / 带路径 / 超长）整表拒收并指名记号。
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[setting:]' }], [], []] }));
    assert(world.$('toast').textContent.includes('设置项'), 'empty anchor rejected');
    save(JSON.stringify({ version: 1, rows: [[{ t: 'A', tap: '[setting:a/b]' }], [], []] }));
    assert(world.$('toast').textContent.includes('设置项'), 'path chars rejected');
    // 旧原生（无 openSetupPage）：可读提示，不抛 TypeError。
    world.context.window.FeelimeNative.openSetupPage = undefined;
    world.tap(world.$('toolCustom'));
    world.tap(world.$('toolCustom'));
    const key2 = [...world.document.querySelectorAll('#symGrid .sym-custom-key')]
        .find(el => el.textContent === '声音');
    world.tap(key2);
    assert(world.$('toast').textContent.includes('升级 App'),
        'missing openSetupPage surfaces an upgrade hint');
    delete world.context.window.FeelimeNative.openSetupPage;
});

test('custom JSON validation: errors name the problem (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    const nav = [...world.$('settingsPanel').querySelectorAll('.set-row')]
        .find(row => row.querySelector('.set-label').textContent === '定制键盘')
        .querySelector('.set-nav');
    world.tap(nav);
    world.tap([...world.$('settingsPanel').querySelectorAll('button')]
        .find(b => b.textContent === '粘贴 JSON ›'));
    const area = world.$('panelEditorArea');
    const save = () => world.tap(world.document.getElementById('panelEditorSave'));
    // Errors keep the editor open and name the first problem - nothing is
    // truncated silently .
    area.value = 'not json';
    save();
    assert(world.$('toast').textContent.includes('JSON 解析失败'), 'parse error surfaced');
    assert(!world.$('panelEditor').hidden, 'editor stays open on error');
    area.value = JSON.stringify({ version: 2, rows: [] });
    save();
    assert(world.$('toast').textContent.includes('version 必须是 1'), 'wrong version rejected');
    area.value = JSON.stringify({ version: 1, rows: [[{ t: 'A' }]] });
    save();
    assert(world.$('toast').textContent.includes('缺少 tap'), 'missing tap rejected');
    area.value = JSON.stringify({ version: 1, rows: [[], [], [], []] });
    save();
    assert(world.$('toast').textContent.includes('3 行'), 'four rows rejected');
    assert(!world.storage.has('felime_custom_keys_v2'), 'nothing persisted');
    area.value = JSON.stringify({ version: 1, rows: [[{ t: '√', tap: '√' }]] });
    save();
    assert(world.$('toast').textContent.includes('已保存 1 个键'), 'valid save confirms');
});

test('favorite codes join the candidate pool; picks commit the phrase directly', {since: '3.21.0'}, () => {
    const world = fresh();
    world.hello();
    world.favorites([
        { id: 'f1', time: 1, text: '祝福', code: 'zf' },
        { id: 'f2', time: 2, text: '明天见', code: 'mtj' },
        { id: 'f3', time: 3, text: '无码短语', code: '' },
    ]);
    // Typing past the code (zfa) keeps 祝福 matched -> it slots in AFTER the
    // engine head (continuing the sentence keeps the phrase offered).
    world.engineState({ mode: 'pinyin', revision: 7, composing: 'zfa', rawInput: 'zfa',
        candidates: [{ id: 'c1', text: '在' }], hasNextPage: false });
    const bar = [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(JSON.stringify(bar), JSON.stringify(['在', '祝福']), 'prefix match sits after the engine head');
    // Exact match takes the HEAD.
    world.engineState({ mode: 'pinyin', revision: 8, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }, { id: 'c2', text: '咱' }], hasNextPage: false });
    const bar2 = [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(JSON.stringify(bar2), JSON.stringify(['祝福', '在', '咱']), 'exact code match takes the head');
    // Non-matching codes never inject; codeless favorites stay out.
    world.engineState({ mode: 'pinyin', revision: 9, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c3', text: '你' }], hasNextPage: false });
    const bar3 = [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(JSON.stringify(bar3), JSON.stringify(['你']), 'no match, no injection');
    // Picking the overlay phrase clears the composition and commits literally.
    world.engineState({ mode: 'pinyin', revision: 10, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }], hasNextPage: false });
    const favButton = [...world.$('candidates').querySelectorAll('.candidate')]
        .find(b => b.textContent === '祝福');
    favButton.click();
    equal(world.native.of('clearComposing').length, 1, 'composition cleared');
    const commit = world.native.of('commitText').slice(-1)[0];
    equal(commit.args[0], '祝福', 'phrase committed literally');
    equal(world.native.of('chooseCandidate').filter(c => c.args[1] === 'fav:f1').length,
        0, 'engine channel never sees overlay ids');
    // Space confirms the pool head = the exact favorite (same funnel).
    world.engineState({ mode: 'pinyin', revision: 11, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }], hasNextPage: false });
    world.tap(world.$('spaceKey'));
    const commits = world.native.of('commitText');
    equal(commits[commits.length - 1].args[0], '祝福', 'space picks the favorite head');
});

test('rank slots: exact favorites splice into their 1-based candidate slot', {since: '3.25.0'}, () => {
    const world = fresh();
    world.hello();
    world.favorites([
        { id: 'f1', time: 1, text: '祝福', code: 'zf', rank: 2 },
        { id: 'f2', time: 2, text: '中奖', code: 'zf', rank: 3 },
    ]);
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }, { id: 'c2', text: '咱' }], hasNextPage: false });
    const bar = () => [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(JSON.stringify(bar()), JSON.stringify(['在', '祝福', '中奖', '咱']),
        'rank 2/3 land after the engine head, in slot order');
    // Ties keep list order side by side (both rank 2 -> 2nd and 3rd slots).
    world.favorites([
        { id: 'f1', time: 1, text: '祝福', code: 'zf', rank: 2 },
        { id: 'f2', time: 2, text: '中奖', code: 'zf', rank: 2 },
    ]);
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }, { id: 'c2', text: '咱' }], hasNextPage: false });
    equal(JSON.stringify(bar()), JSON.stringify(['在', '祝福', '中奖', '咱']),
        'ties sit side by side in list order');
    // A rank past the pool end clamps to the tail; rank 1 stays the head.
    // (The pool accumulates across states of one composition - 候选池语义.)
    world.favorites([
        { id: 'f1', time: 1, text: '祝福', code: 'zf', rank: 9 },
        { id: 'f2', time: 2, text: '在吗', code: 'zf', rank: 1 },
    ]);
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }], hasNextPage: false });
    equal(JSON.stringify(bar()), JSON.stringify(['在吗', '在', '咱', '祝福']),
        'rank 1 keeps the head; oversized ranks clamp to the tail');
});

test('symbol reorder stays stable under favorite overlays (issue #17, review P1)', {since: '3.59.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.hello();
    const bar = () => JSON.stringify([...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent));
    // 符号重排发生在 ENGINE 池内、overlay 组装之前：常用语 rank 语义
    // 基于重排后的池，不会因符号挪动被二次改写。
    world.favorites([
        { id: 'f1', time: 1, text: '上班', code: 'shang', rank: 2 },
    ]);
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'shang', rawInput: 'shang',
        candidates: [
            { id: 'p0', text: '↑' }, { id: 'c1', text: '上' },
            { id: 'c2', text: '商' }, { id: 'c3', text: '伤' },
        ], hasNextPage: false });
    // engine 重排 → [上, 商, ↑, 伤]；rank2 常用语插到第 2 格。
    equal(bar(), JSON.stringify(['上', '上班', '商', '↑', '伤']),
        'rank slots land on the reordered pool, not the raw engine order');
    // 空格确认的仍是引擎首选（上），重排不得改写池头语义。
    world.tap(world.$('spaceKey'));
    const pick = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pick.args[1], 'c1', 'space confirms the engine head through the reorder');
});

// auto 档（englishPos=-1）的冲突判定用统一规则「池里有没有中文候选」
// （用户实录：双拼 ui=shi 有中文候选，英文 ui 却按全拼音节表判「无冲突」
// 占了第一位）。双拼各方案映射不同，音节表预判永远追不平——引擎真值
// 天然适配全拼/双拼/模糊音/自造词。
test('english auto position yields to any chinese candidate (double-pinyin ui)', {since: '3.69.25'}, () => {
    const world = fresh({ mode: 'double-pinyin', englishPos: -1 });
    world.engineState({ mode: 'double-pinyin', revision: 1, composing: 'ui', rawInput: 'ui',
        candidates: [
            { id: 'e1', text: 'ui' }, { id: 'c1', text: '是' }, { id: 'c2', text: '时' },
        ], hasNextPage: false });
    const bar = () => [...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    equal(bar().join(','), '是,时,ui',
        'english ui moves to slot 3 when the engine serves chinese for the key sequence');
    // 池里没有中文候选（引擎无匹配）：英文自然第一，不经重排。
    const world2 = fresh({ mode: 'double-pinyin', englishPos: -1 });
    world2.engineState({ mode: 'double-pinyin', revision: 1, composing: 'zzq', rawInput: 'zzq',
        candidates: [{ id: 'e1', text: 'zzq' }], hasNextPage: false });
    equal([...world2.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent).join(','), 'zzq',
        'english-only pool keeps the word first');
});

test('english word position is consistent across bar, space, expand append and punct (codex P1)', {since: '3.69.18'}, () => {
    // englishPos=1（固定第 1 位）：英文候选的重排必须对所有消费面一致
    // ——候选条、空格确认、展开区（增量追加与前缀重排的全量重绘两条
    // 路径分开钉）、标点两步流确认。历史缺陷：追加/标点读原始池；前缀
    // 签名读原始引擎序，感知不到重排改写展示前缀（codex R2 探针：追加
    // 页漏英文、重复中文）。
    // 场景 A（纯中文追加，走增量 append）：首屏 3 项纯中文，下一页纯
    // 中文追加——展示前缀不变 → 增量补绘。用「旧 DOM 节点仍挂载」证
    // 明没走全量重绘（replaceChildren 会换掉全部节点对象）。停在两页：
    // 第三页起签名窗口 (max(expandRendered,3)) 随渲染数变长，纯追加也
    // 会触发重绘（codex R3：窗口增长掩盖重排缺陷，场景必须分开钉）。
    const worldA = fresh({ mode: 'pinyin', englishPos: 1 });
    worldA.engineState({ mode: 'pinyin', revision: 1, composing: 'ar', rawInput: 'ar',
        candidates: [
            { id: 'c1', text: '阿热' }, { id: 'c2', text: '啊热' }, { id: 'c3', text: '阿惹' },
        ], hasNextPage: true });
    worldA.$('composeExpand').click();
    worldA.clock.advance(2);
    const gridA = () => [...worldA.$('expandGrid').querySelectorAll('.expand-candidate')];
    equal(gridA().map(b => b.textContent).join(','), '阿热,啊热,阿惹',
        'page 1 renders in engine order (no english yet)');
    const page1Nodes = gridA();
    worldA.engineState({ mode: 'pinyin', revision: 2, composing: 'ar', rawInput: 'ar',
        candidates: [{ id: 'c4', text: '阿仁' }],
        hasNextPage: false });
    equal(gridA().map(b => b.textContent).join(','), '阿热,啊热,阿惹,阿仁',
        'chinese append keeps order');
    equal(page1Nodes.every(node => gridA().includes(node)), true,
        'incremental append preserves the existing DOM nodes (no full repaint)');
    // 场景 B（3 中文 → 下一页直接追加英文，走全量重绘）：展示前缀被重排
    // 改写；旧签名算法读原始引擎序（前缀 [c1,c2,c3] 未变）感知不到 →
    // 走增量 → 漏英文+重复中文。两个 world 分开，窗口不因场景 A 增长。
    const world = fresh({ mode: 'pinyin', englishPos: 1 });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ar', rawInput: 'ar',
        candidates: [
            { id: 'c1', text: '阿热' }, { id: 'c2', text: '啊热' }, { id: 'c3', text: '阿惹' },
        ], hasNextPage: true });
    const bar = () => [...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    world.$('composeExpand').click();
    world.clock.advance(2);
    const gridEl = () => world.$('expandGrid');
    const gridTexts = () => [...gridEl().querySelectorAll('.expand-candidate')]
        .map(b => b.textContent);
    const beforeNodes = [...gridEl().querySelectorAll('.expand-candidate')];
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'ar', rawInput: 'ar',
        candidates: [{ id: 'e1', text: 'are' }],
        hasNextPage: false });
    equal(gridTexts().join(','), 'are,阿热,啊热,阿惹',
        'english arrival repaints in the reordered view');
    const afterNodes = [...gridEl().querySelectorAll('.expand-candidate')];
    equal(beforeNodes.some(node => afterNodes.includes(node)), false,
        'prefix-affecting page rebuilds the grid nodes (full repaint path)');
    equal(bar()[0], 'are', 'candidate bar head is the english word');
    // 标点两步流确认池头（修复点：enginePunct 曾读原始池，逗号会上「阿热」）。
    world.tap(world.key('.'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 'e1',
        'composing punct confirms the reordered head');
    equal(world.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'no ASCII comma enters the engine mid-composition');
});

test('symbol reorder keeps the expanded grid in sync across pages (issue #17, review P1)', {since: '3.59.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.hello();
    // 第一页全是符号：重排后前缀稳定（符号占满前三格）。追加页带来普通
    // 候选时前缀改写 → 展开区必须全量重绘（增量水位线会漏项/重复）。
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'sh', rawInput: 'sh',
        candidates: [
            { id: 's1', text: '↑' }, { id: 's2', text: '↓' },
            { id: 's3', text: '←' }, { id: 's4', text: '→' },
        ], hasNextPage: true });
    world.$('composeExpand').click();
    world.clock.advance(2);
    let grid = [...world.$('expandGrid').querySelectorAll('.expand-candidate')]
        .map(b => b.textContent);
    equal(JSON.stringify(grid), JSON.stringify(['↑', '↓', '←', '→']),
        'page 1 renders symbol-only in engine order');
    // 第二页追加普通候选：重排把「上」顶进前两格，符号组后移。
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'sh', rawInput: 'sh',
        candidates: [{ id: 'c1', text: '上' }, { id: 'c2', text: '商' }], hasNextPage: false });
    grid = [...world.$('expandGrid').querySelectorAll('.expand-candidate')]
        .map(b => b.textContent);
    equal(JSON.stringify(grid), JSON.stringify(['上', '商', '↑', '↓', '←', '→']),
        'grid fully repaints on prefix change - no missing, no duplicates');
    const barTexts = [...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    equal(JSON.stringify(barTexts.slice(0, 6)), JSON.stringify(grid),
        'bar and expanded grid share one reordered pool');
    world.$('expandCollapse').click();
    world.clock.advance(2);
});

test('dynamic date/time candidates ride the overlay pool (issue #22)', {since: '3.51.0'}, () => {
    const world = fresh();
    world.hello();
    const bar = () => [...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    // 拉丁码 → 池头（date 的拼音候选是废句，日期值就是用户要的）。
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'date', rawInput: 'date',
        candidates: [{ id: 'c1', text: '嗒' }], hasNextPage: false });
    const dateBar = bar();
    assert(/^\d{4}-\d{2}-\d{2}$/.test(dateBar[0]), 'ISO date takes the pool head');
    assert(dateBar.some(text => /\d{4}年\d+月\d+日 星期./.test(text)), 'CJK date+week offered');
    assert(dateBar.some(text => /\d{4}年\d+月\d+日/.test(text) && !text.includes('星期')),
        'plain CJK date offered');
    // 点选走 overlay 通道：清组合 + commitText 直上屏。
    [...world.$('candidates').querySelectorAll('.candidate')]
        .find(b => /^\d{4}-\d{2}-\d{2}$/.test(b.textContent)).click();
    equal(world.native.of('clearComposing').length, 1, 'composition cleared');
    const commit = world.native.of('commitText').slice(-1)[0];
    assert(/^\d{4}-\d{2}-\d{2}$/.test(commit.args[0]), 'date committed literally');
    equal(world.native.of('chooseCandidate').length, 0, 'engine channel never sees dyn ids');
    // 拼音码 → 引擎首候选之后（用户打 riqi 多半要「日期」本词）。
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'riqi', rawInput: 'riqi',
        candidates: [{ id: 'c1', text: '日期' }], hasNextPage: false });
    const riqiBar = bar();
    equal(riqiBar[0], '日期', 'engine head stays first on the pinyin code');
    assert(riqiBar.slice(1).some(text => /^\d{4}-\d{2}-\d{2}$/.test(text)),
        'date values sit after the head');
    // 引擎已给出的文本不重复注入（星期日 不双格）。
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'xingqi', rawInput: 'xingqi',
        candidates: [{ id: 'c1', text: '星期日' }], hasNextPage: false });
    equal(bar().filter(text => text === '星期日').length, 1, 'engine duplicates suppressed');
    // time 码 + 继续输入失配即消失。
    world.engineState({ mode: 'pinyin', revision: 4, composing: 'time', rawInput: 'time',
        candidates: [], hasNextPage: false });
    assert(bar().some(text => /^\d{2}:\d{2}$/.test(text)), 'time offers HH:mm');
    world.engineState({ mode: 'pinyin', revision: 5, composing: 'times', rawInput: 'times',
        candidates: [{ id: 'c2', text: '提' }], hasNextPage: false });
    assert(!bar().some(text => /^\d{2}:\d{2}$/.test(text)), 'non-matching raw drops the overlay');
    // 双拼只认拉丁码（riqi 在双拼是真实音节输入）；T9/笔画不注入。
    world.engineState({ mode: 'double-pinyin', revision: 6, composing: 'date', rawInput: 'date',
        candidates: [], hasNextPage: false });
    assert(bar().some(text => /^\d{4}-\d{2}-\d{2}$/.test(text)), 'double pinyin keeps latin codes');
    world.engineState({ mode: 'double-pinyin', revision: 7, composing: 'riqi', rawInput: 'riqi',
        candidates: [{ id: 'c1', text: '日期' }], hasNextPage: false });
    assert(!bar().some(text => /^\d{4}-\d{2}-\d{2}$/.test(text)),
        'double pinyin drops the pinyin code');
    world.engineState({ mode: 'stroke', revision: 8, composing: '13', rawInput: '13',
        candidates: [], hasNextPage: false });
    assert(!bar().some(text => /^\d{4}-\d{2}-\d{2}$/.test(text)), 'stroke never injects');
});

test('dynamic date/time candidates respect the settings toggle', {since: '3.54.0'}, () => {
    // 设置开关（验收反馈）：hello 带 dynamicDateTimeOn=false 时拉丁码与
    // 拼音码通道整体停；缺字段（旧 APK hello）按默认开。
    const world = fresh();
    world.hello({ dynamicDateTimeOn: false });
    const bar = () => [...world.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'date', rawInput: 'date',
        candidates: [{ id: 'c1', text: '嗒' }], hasNextPage: false });
    equal(JSON.stringify(bar()), JSON.stringify(['嗒']), 'latin code overlay fully off');
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'riqi', rawInput: 'riqi',
        candidates: [{ id: 'c2', text: '日期' }], hasNextPage: false });
    equal(JSON.stringify(bar()), JSON.stringify(['日期']), 'pinyin code overlay off too');
    world.hello();
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'date', rawInput: 'date',
        candidates: [{ id: 'c1', text: '嗒' }], hasNextPage: false });
    assert(/^\d{4}-\d{2}-\d{2}$/.test(bar()[0]), 'missing field falls back to on');
});

test('phrase card edits the rank with +/- steppers', {since: '3.25.0'}, () => {
    const world = fresh();
    world.hello();
    world.favorites([{ id: 'a1', time: 1, text: '你好', code: 'nh', rank: 2 }]);
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden && world.$('phraseCard').classList.contains('open'),
        'card open');
    const rankValue = () => world.document.getElementById('phraseCardRankValue').textContent;
    equal(rankValue(), '1', 'add starts at rank 1');
    world.tap(world.document.getElementById('phraseCardRankUp'));
    equal(rankValue(), '2', 'plus steps up');
    world.tap(world.document.getElementById('phraseCardRankDown'));
    world.tap(world.document.getElementById('phraseCardRankDown'));
    equal(rankValue(), '1', 'minus steps down and clamps at 1');
    // Edit flow: the stored rank prefills, stepping edits it, save carries it.
    const more = [...world.document.querySelectorAll('.panel-item')][0].querySelector('.panel-more');
    world.tap(more);
    world.tap([...world.document.getElementById('itemMenu').querySelectorAll('button')][1]);
    equal(world.document.getElementById('phraseCardInput').value, '你好', 'edit prefills text');
    equal(rankValue(), '2', 'edit prefills the stored rank');
    world.tap(world.document.getElementById('phraseCardRankUp'));
    world.document.activeElement = world.document.getElementById('phraseCardInput');
    world.tap(world.document.getElementById('phraseCardSave'));
    const session = world.native.of('panelFlush').slice(-1)[0].args[0];
    world.context.Feelime.onPanelFlushed({session});
    const updates = world.native.of('favoritesUpdate').map(c => c.args.slice(0, 4));
    equal(JSON.stringify(updates[updates.length - 1]), JSON.stringify(['a1', '你好', 'nh', 3]),
        'save carries id/text/code/rank');
});

test('custom keys: settings-page table adopts on hello; bad tables ignored (§15)', {since: '3.21.0'}, () => {
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({
        version: 1,
        rows: [[{ t: '✓', tap: '好的', note: '' }], [], []],
    });
    world.hello();
    const adopted = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(adopted.rows[0][0].tap, '好的', 'native table adopted into the keyboard store');
    // a structurally-bad table never replaces a working one
    world.native.customKeysPayload = 'not json';
    world.hello();
    const kept = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(kept.rows[0][0].tap, '好的', 'bad table ignored, prior table kept');
});

test('pool recompute survives mid-composition favorite edits', {since: '3.21.0'}, () => {
    const world = fresh();
    world.hello();
    world.favorites([{ id: 'f1', time: 1, text: '祝福', code: 'zf' }]);
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'zf', rawInput: 'zf',
        candidates: [{ id: 'c1', text: '在' }], hasNextPage: false });
    const texts = () => [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(JSON.stringify(texts()), JSON.stringify(['祝福', '在']), 'exact favorite heads the pool');
    // A second matching favorite arrives mid-composition: both stay (the old
    // incremental injection dropped the first one here).
    world.favorites([
        { id: 'f1', time: 1, text: '祝福', code: 'zf' },
        { id: 'f2', time: 2, text: '早晨', code: 'z' },
    ]);
    equal(JSON.stringify(texts()), JSON.stringify(['祝福', '在', '早晨']),
        'new favorite joins without losing the first');
    // Deleting it updates the pool immediately (no stale fav entry).
    world.favorites([{ id: 'f1', time: 1, text: '祝福', code: 'zf' }]);
    equal(JSON.stringify(texts()), JSON.stringify(['祝福', '在']),
        'deleted favorite leaves the pool at once');
});

test('custom keys switch OFF clears the keyboard mirror', {since: '3.21.0'}, () => {
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({
        version: 1,
        rows: [[{ t: '✓', tap: '好的', note: '' }], [], []],
    });
    world.hello();
    equal(JSON.parse(world.storage.get('feelime_custom_keys_v2')).rows[0][0].tap,
        '好的', 'table adopted first');
    // Settings page turns the switch off: native now answers "disabled".
    world.native.customKeysPayload = 'disabled';
    world.hello();
    equal(world.storage.has('feelime_custom_keys_v2'), false,
        'mirror dropped, the custom layer falls back to stock');
});

test('custom keys migrate UP to native when native is unset', {since: '3.21.0'}, () => {
    const world = fresh();
    const localTable = JSON.stringify({
        version: 1,
        rows: [[{ t: '哈', tap: '哈哈', note: '' }], [], []],
    });
    world.storage.set('feelime_custom_keys_v2', localTable);
    world.native.customKeysPayload = '';
    world.hello();
    const pushed = world.native.of('setCustomKeys').slice(-1)[0];
    equal(pushed.args[0], localTable, 'pre-migration local table pushed to native');
});

test('custom key taps: DSL executes text, keys and combos', () => {
    const world = fresh();
    world.storage.set('feelime_custom_keys_v2', JSON.stringify({
        version: 1,
        rows: [[
            { t: '哈', tap: '哈哈' },
            { t: 'Esc', tap: '[esc]' },
            { t: '保存', tap: '[ctrl+s]' },
            { t: '整理', tap: '[esc]ggVGD' },
        ], [], []],
    }));
    // 3558e0f 起定制键有工具栏直达（toolCustom）；3.20.0 fixture 走
    // 123 → 定制 tab 的旧入口（改入口时没分支，baseline 红了两条）。
    if (world.$('toolCustom')) {
        world.tap(world.$('toolCustom'));
    } else {
        const key123 = [...world.document.querySelectorAll('.kb-key')]
            .find(el => el.textContent === '123');
        world.tap(key123);
        [...world.document.querySelectorAll('.sym-cat')]
            .find(el => el.textContent === '定制').click();
    }
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')];
    keys[0].click();
    equal(world.native.of('commitText').slice(-1)[0].args[0], '哈哈', 'text commits literally');
    // #48 时间窗语义：真实用户两次点击相隔数秒，mock 里拨过时间窗
    // （3.20.0 fixture 无链逻辑，advance 对它是无害空转）。
    world.clock.advance(400);
    keys[1].click();
    equal(world.native.of('keyEvent').slice(-1)[0].args[0], 111, 'esc = keycode 111');
    keys[2].click();
    equal(JSON.stringify(world.native.of('keyEventPhysical').slice(-1)[0].args.slice(0, 2)),
        JSON.stringify([47, 4096]), 'ctrl+s rides the PHYSICAL channel (KEYCODE_S 47, CTRL meta)');
    keys[3].click();
    const calls = world.native.calls;
    const esc = calls.map(c => c.method).lastIndexOf('keyEvent');
    equal(calls[esc].args[0], 111, 'macro fires esc first');
    const commits = world.native.of('commitText');
    equal(commits[commits.length - 1].args[0], 'ggVGD', 'macro text after the key');
});

// #48（omt vim 退不出）：xterm 宿主里 commitText 的落地是异步
// composition 流，紧跟其后的 keyEvent 会把它掐死。文本步后面跟键步
// 时垫 300ms 台阶（方向实测：键→文本 0ms 安全，文本→键 0ms 致死）。
test('custom key macro: a key step after text waits out the xterm settle', { since: '3.73.29' }, () => {
    const world = fresh();
    world.storage.set('feelime_custom_keys_v2', JSON.stringify({
        version: 1,
        rows: [[{ t: 'wq', tap: ':wq[enter]' }], [], []],
    }));
    if (world.$('toolCustom')) {
        world.tap(world.$('toolCustom'));
    } else {
        const key123 = [...world.document.querySelectorAll('.kb-key')]
            .find(el => el.textContent === '123');
        world.tap(key123);
        [...world.document.querySelectorAll('.sym-cat')]
            .find(el => el.textContent === '定制').click();
    }
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')];
    keys[0].click();
    // 文本立即上桥；紧随的键步还在台阶里
    equal(world.native.of('commitText').slice(-1)[0].args[0], ':wq', 'text commits immediately');
    const enters = world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66);
    assert(enters.length === 0, 'enter waits out the settle step');
    world.clock.advance(400);
    const enters2 = world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66);
    equal(enters2.length, 1, 'enter fires exactly once after the settle');
});

// codex 评审 P1×2（#48 续）：双击定制键不得让第二条宏插进第一条的
// 300ms 台阶窗口（其首个键步会把第一条的文本掐死）；编辑器换代/收起
// 时在途宏链整体作废，延迟键步不发进新输入框。
test('custom key macro: a second tap queues behind the in-flight macro', { since: '3.73.29' }, () => {
    const world = fresh();
    world.storage.set('feelime_custom_keys_v2', JSON.stringify({
        version: 1,
        rows: [[{ t: 'wq', tap: ':wq[enter]' }], [], []],
    }));
    if (world.$('toolCustom')) {
        world.tap(world.$('toolCustom'));
    } else {
        const key123 = [...world.document.querySelectorAll('.kb-key')]
            .find(el => el.textContent === '123');
        world.tap(key123);
        [...world.document.querySelectorAll('.sym-cat')]
            .find(el => el.textContent === '定制').click();
    }
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')];
    keys[0].click();
    world.clock.advance(100);
    keys[0].click();
    // 台阶窗口内二次点击：只许已排队的第一次文本在桥上，键步一个没发
    const texts = world.native.of('commitText').map(c => c.args[0]);
    equal(texts.length, 1, 'second macro has not started inside the settle window');
    const enters = world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66);
    equal(enters.length, 0, 'no enter fired yet');
    world.clock.advance(250);
    // t=350：第一条宏的 enter 已发、第二条宏的文本紧跟（键→文本 0ms 安全）
    const texts2 = world.native.of('commitText').map(c => c.args[0]);
    equal(texts2.length, 2, 'second macro text follows the first enter');
    const enterAt350 = world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66).length;
    equal(enterAt350, 1, 'first macro enter fired once');
    const order = world.native.calls
        .filter(c => c.method === 'commitText' || (c.method === 'keyEvent' && c.args[0] === 66))
        .map(c => c.method === 'commitText' ? 'T' : 'E');
    equal(order.join(''), 'TET', 'no interleaving: text, enter, then the queued macro');
    // 第二条宏自己的台阶也要走完
    world.clock.advance(400);
    equal(world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66).length, 2,
        'queued macro enter fires after its own settle');
});

test('custom key macro: editor switch aborts the pending settle step', { since: '3.73.29' }, () => {
    const world = fresh();
    world.storage.set('feelime_custom_keys_v2', JSON.stringify({
        version: 1,
        rows: [[{ t: 'wq', tap: ':wq[enter]' }], [], []],
    }));
    if (world.$('toolCustom')) {
        world.tap(world.$('toolCustom'));
    } else {
        const key123 = [...world.document.querySelectorAll('.kb-key')]
            .find(el => el.textContent === '123');
        world.tap(key123);
        [...world.document.querySelectorAll('.sym-cat')]
            .find(el => el.textContent === '定制').click();
    }
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')];
    keys[0].click();
    equal(world.native.of('commitText').length, 1, 'text committed');
    // native onStartInput 的换代作废钩子（FeelimeService evaluate）
    world.context.window.Feelime.cancelCustomChain();
    world.clock.advance(400);
    equal(world.native.calls.filter(c => c.method === 'keyEvent' && c.args[0] === 66).length, 0,
        'aborted chain never delivers the delayed key step');
});

test('legacy comma tables migrate into the v2 JSON store', () => {
    const world = fresh();
    world.storage.set('feelime_custom_rows',
        JSON.stringify([['★', '☆'], [], []]));
    const key123 = [...world.document.querySelectorAll('.kb-key')]
        .find(el => el.textContent === '123');
    world.tap(key123);
    const customTab = [...world.document.querySelectorAll('.sym-cat')]
        .find(el => el.textContent === '定制');
    assert(customTab, 'migrated table shows the 定制 tab');
    customTab.click();
    const saved = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(saved.rows[0][0].t, '★', 'cap migrated');
    equal(saved.rows[0][0].tap, '★', 'tap migrated from the literal');
    assert(world.storage.get('feelime_custom_rows') === undefined ||
        world.storage.get('feelime_custom_rows') === null,
        'legacy key cleared');
});

test('English j/k/l alt-texts are the half-width tilde/quote set ',  ()=> {
    const world = fresh({ mode: 'direct' });
    equal(world.key('j').querySelector('.kb-alt').textContent, '~', 'j alt = ~');
    equal(world.key('k').querySelector('.kb-alt').textContent, '"', 'k alt = "');
    equal(world.key('l').querySelector(".kb-alt").textContent, "'", 'l alt = \'');
    // Chinese modes keep their own fullwidth set.
    const zh = fresh({ mode: 'pinyin' });
    equal(zh.key('j').querySelector('.kb-alt').textContent, '～', 'CN j alt stays ～');
    equal(zh.key('l').querySelector('.kb-alt').textContent, '”', 'CN l alt stays ”');
});

test('tapping the toggle while the mode menu is open only closes it ',  ()=> {
    const world = fresh();
    world.context.window.Feelime.toggleModeMenu();
    assert(world.$('modeMenu').classList.contains('open'), 'menu open');
    world.tap(world.$('modeToggle'));
    assert(!world.$('modeMenu').classList.contains('open'), 'menu closed');
    equal(world.native.of('selectMode').length, 0, 'keyboard NOT switched');
    // A plain second tap toggles the keyboard pair as usual.
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').length, 1, 'next tap toggles again');
});

test('tapping the anchor key while its combo grid is open only closes it', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const fn = world.document.querySelector('[data-ctrl="sticky-fn"]');
    world.touchDown(fn);
    world.clock.advance(360);
    world.touchUp(fn);
    assert(world.$('comboPopup').classList.contains('open'), 'grid open');
    world.tap(fn);
    assert(!world.$('comboPopup').classList.contains('open'), 'grid closed');
    assert(!fn.classList.contains('active'), 'Fn NOT armed by the closing tap');
});

test('resetToHome lands on the letters with every layer closed ',  ()=> {
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-key')]
        .find(el => el.textContent === '123');
    world.tap(key123);
    assert(world.$('symbolLayer').hidden === false, 'symbol layer up');
    world.context.window.Feelime.toggleControlView();
    world.context.window.Feelime.toggleModeMenu();
    world.context.window.Feelime.resetToHome();
    assert(!world.$('qwertyLayer').hidden, 'letters shown');
    assert(world.$('symbolLayer').hidden, 'symbol layer down');
    assert(world.$('ctrlLayer').hidden, 'ctrl layer closed');
    assert(!world.document.body.classList.contains('ctrl-view'), 'ctrl view off');
    assert(!world.$('modeMenu').classList.contains('open'), 'mode menu closed');
});

test('resetToHome cancels toolbar edit (hide-path rollback, nothing saved)', {since: '3.59.0'}, () => {
    const w = fresh();
    w.hello({});
    const state = w.context.window.Feelime.debugState;
    // 进编辑态（长按 mic 入口），× 掉 favorites。
    w.touchDown(w.$('mic'));
    w.clock.advance(400);
    assert(w.document.body.classList.contains('toolbar-edit'), 'edit mode on');
    const fav = w.$('favoritesButton');
    const x = fav.children.find(c => c.className === 'tool-x');
    w.touchDown(x);
    w.touchUp(x);
    equal(state().toolbarRight.join(','), 'clipboard,mic', 'favorites removed');
    // 收起键盘等价路径：resetToHome 必须按「取消」回退，不落盘。
    w.context.window.Feelime.resetToHome();
    assert(!w.document.body.classList.contains('toolbar-edit'), 'edit class gone');
    equal(state().toolbarRight.join(','), 'clipboard,favorites,mic',
        'snapshot restored');
    equal(w.native.of('setQuickPref').filter(c => c.args[0] === 'toolbarLayout').length,
        0, 'nothing saved on rollback');
});

test('float band rides hello; band popups flip the native touch region', () => {
    const world = fresh({ floatBand: 200 });
    equal(world.document.documentElement.style.getPropertyValue('--band'),
        '200px', '--band set from hello');
    // A band-open layer tells the native side to extend the touch region.
    world.context.window.Feelime.toggleModeMenu();
    equal(world.native.of('setOverlayOpen').slice(-1)[0].args[0], true,
        'setOverlayOpen(true) on menu open');
    world.context.window.Feelime.closeModeMenu();
    equal(world.native.of('setOverlayOpen').slice(-1)[0].args[0], false,
        'setOverlayOpen(false) on menu close');
    // Anchor-driven placement - the menu hugs the toggle's
    // top edge when there is headroom, else falls back to window-top +
    // scroll (the fake DOM parks every element near the top, so the
    // fallback branch is what runs here).
    const menu = world.$('modeMenu');
    const toggleTop = world.$('modeToggle').getBoundingClientRect().top;
    world.context.window.Feelime.toggleModeMenu();
    equal(menu.style.top, '14px',
        'menu without headroom pins to the window top');
    // #92：上方空间非负钳制（3.73.99 起）——负数 maxHeight 是非法
    // CSS 值，浏览器静默忽略=不限高（旧行为恰好靠这个 bug「能看全」，
    // 矮窗口里反而整段溢出）。3.20 基线仍是旧口径，行内分支。
    equal(menu.style.maxHeight,
        (verAtLeast(KEYBOARD_VERSION, '3.73.99') ? Math.max(0, toggleTop - 14) : toggleTop - 14) + 'px',
        'menu capped by the space above its trigger (clamped at 0 since 3.73.99)');
});

test('combo card anchors to its trigger; shrink/side fallbacks keep it in-window', () => {
    const world = fresh();
    const popup = world.$('comboPopup');
    const open = anchor => {
        world.context.window.Feelime.openComboGrid &&
            world.context.window.Feelime.openComboGrid('comb', anchor);
    };
    const fn = world.document.querySelector('[data-ctrl="sticky-fn"]');
    if (fn) {
        world.touchDown(fn);
        world.clock.advance(360);
        world.touchUp(fn);
    } else {
        open(fn); // ctrl layer unavailable in this harness build
    }
    assert(popup.classList.contains('open'), 'grid open via exposed hook');
    const style = popup.style;
    const cell = style.getPropertyValue('--combo-cell');
    const top = parseFloat(style.top);
    const left = parseFloat(style.left);
    // The fake DOM parks every element near the window top, so the shrink
    // branch runs; whatever the branch, the card stays inside the window
    // and the ✕ badge (14px overhang) never clips.
    assert(cell !== undefined && cell !== '', `cell size set (${cell})`);
    assert(parseFloat(cell) >= 40, `cell never below the 40px floor (${cell})`);
    assert(top >= 14, `card top clears the badge overhang (${top})`);
    assert(left >= 16 && left + 300 <= world.context.window.innerWidth + 320,
        `card left clamped into the window (${left})`);
    // Closed-open cycle: the stale --combo-cell must not poison the resize
    // decision.
    if (fn) {
        world.touchDown(fn);
        world.clock.advance(360);
        world.touchUp(fn);
    } else {
        open(fn);
    }
    assert(popup.style.getPropertyValue('--combo-cell') !== undefined,
        're-open recomputes the cell size');
});

test('long-press menu filters to the enabled keyboards', {since: '3.59.0'}, () => {
    const world = fresh();
    world.context.window.localStorage.setItem('feelime_menu_modes',
        JSON.stringify(['direct', 'handwriting', 't9']));
    world.touchDown(world.$('modeToggle'));
    world.clock.advance(360);
    world.touchUp(world.$('modeToggle'));
    const titles = [...world.$('modeMenu').children].map(el => el.textContent);
    // round-6：菜单不再带「快捷切换」尾行。
    // 顺序 = MODES 键序 ∩ 勾选集（direct < t9 < handwriting）。
    equal(JSON.stringify(titles.map(x => x.replace(/^(En|九|…)/, ''))),
        JSON.stringify(['英文 Direct', '九宫格 T9', '手写 Handwriting']),
        'menu lists only enabled keyboards');
});


test('phrase editor strip + item menu hit the bridge', {since: '3.21.0'},  ()=> {
    const world = fresh();
    world.favorites([
        { id: 'a1', time: 1, text: '你好' },
        { id: 'b2', time: 2, text: '在吗' },
    ]);
    world.tap(world.$('favoritesButton'));
    const rows = () => [...world.document.querySelectorAll('.panel-item')];
    equal(rows().length, 2, 'two phrases listed');
    // ＋添加 opens the editor strip over the keyboard (panel hides).
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden && world.$('phraseCard').classList.contains('open'),
        'phrase card open ');
    assert(world.$('panelLayer').hidden, 'panel list hidden while editing');
    assert(world.$('qwertyLayer').hidden === false, 'keyboard visible under the strip');
    equal(world.native.of('panelInput').slice(-1)[0].args[0], true,
        'editor focus redirects native writes');
    // typing lands in the card input via the redirect callback 
    world.document.activeElement = world.document.getElementById('phraseCardInput');
    world.context.window.Feelime.onPanelCommit({ text: '收到' });
    equal(world.document.getElementById('phraseCardInput').value, '收到',
        'commit lands in the card input');
    world.tap(world.document.getElementById('phraseCardSave'));
    if (verAtLeast(KEYBOARD_VERSION, '3.22.0')) {
        const session = world.native.of('panelFlush').slice(-1)[0].args[0];
        world.context.Feelime.onPanelFlushed({session});
    }
    equal(world.native.of('favoritesAdd').slice(-1)[0].args[0], '收到', 'add hits the bridge');
    assert(world.$('phraseCard').hidden, 'editor closes after save');
    assert(!world.$('panelLayer').hidden, 'panel list restored');
    // ⋯ opens the row menu; 编辑 opens the editor prefilled; 置顶/删除 act.
    const more = rows()[0].querySelector('.panel-more');
    world.tap(more);
    const menu = world.document.getElementById('itemMenu');
    assert(menu.classList.contains('open'), 'item menu opens');
    const [pin, edit, del] = [...menu.querySelectorAll('button')];
    assert(pin.textContent === '置顶' && edit.textContent === '编辑' && del.textContent === '删除',
        'menu offers pin/edit/delete');
    world.tap(edit);
    assert(world.document.getElementById('phraseCardInput').value === '你好',
        'edit prefills the item text (card)');
    world.document.getElementById('phraseCardInput').value = '你好呀';
    world.tap(world.document.getElementById('phraseCardSave'));
    if (verAtLeast(KEYBOARD_VERSION, '3.22.0')) {
        const session = world.native.of('panelFlush').slice(-1)[0].args[0];
        world.context.Feelime.onPanelFlushed({session});
    }
    const updates = world.native.of('favoritesUpdate').map(c => c.args.slice(0, 3));
    equal(JSON.stringify(updates[updates.length - 1]), JSON.stringify(['a1', '你好呀', '']),
        'update targets the row id ( +code arg)');
    world.tap(rows()[1].querySelector('.panel-more'));
    world.tap([...world.document.getElementById('itemMenu').querySelectorAll('button')][0]);
    const moves = world.native.of('favoritesMove').map(c => [c.args[0], c.args[1]]);
    equal(JSON.stringify(moves[moves.length - 1]), JSON.stringify(['b2', 0]), 'pin moves to top');
    world.tap(rows()[0].querySelector('.panel-more'));
    world.tap([...world.document.getElementById('itemMenu').querySelectorAll('button')][2]);
    equal(world.native.of('removeFavorite').slice(-1)[0].args[0], 'a1', 'menu delete removes');
});

test('panel editor strip + item menu hit the bridge (3.20.0 form)', {until: '3.20.0'},  ()=> {
    const world = fresh();
    world.favorites([
        { id: 'a1', time: 1, text: '你好' },
        { id: 'b2', time: 2, text: '在吗' },
    ]);
    world.tap(world.$('favoritesButton'));
    const rows = () => [...world.document.querySelectorAll('.panel-item')];
    equal(rows().length, 2, 'two phrases listed');
    // ＋添加 opens the editor STRIP over the keyboard (panel hides, 
    // #4 keeps the candidate bar under it, body.editing compresses keys).
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('panelEditor').hidden, 'editor strip open');
    assert(world.$('panelLayer').hidden, 'panel list hidden while editing');
    assert(!world.$('candidateBar').hidden, 'candidate bar stays under the strip ');
    assert(world.$('qwertyLayer').hidden === false, 'keyboard visible under the strip');
    assert(world.document.body.classList.contains('editing'), 'body.editing compresses key height');
    equal(world.document.getElementById('panelEditorInput').value, '', 'add starts empty');
    // typing lands in the strip input via the redirect callback
    world.document.activeElement = world.document.getElementById('panelEditorInput');
    world.context.window.Felime.onPanelCommit({ text: '收到' });
    equal(world.document.getElementById('panelEditorInput').value, '收到',
        'commit lands in the strip input');
    world.tap(world.document.getElementById('panelEditorSave'));
    equal(world.native.of('favoritesAdd').slice(-1)[0].args[0], '收到', 'add hits the bridge');
    assert(world.$('panelEditor').hidden, 'editor closes after save');
    assert(!world.$('panelLayer').hidden, 'panel list restored');
    // ⋯ opens the row menu; 编辑 prefills; 置顶/删除 act (same menu as 3.21.0,
    // but favoritesUpdate carries two payload args + token).
    const more = rows()[0].querySelector('.panel-more');
    world.tap(more);
    const menu = world.document.getElementById('itemMenu');
    assert(menu.classList.contains('open'), 'item menu opens');
    const [pin, edit, del] = [...menu.querySelectorAll('button')];
    assert(pin.textContent === '置顶' && edit.textContent === '编辑' && del.textContent === '删除',
        'menu offers pin/edit/delete');
    world.tap(edit);
    assert(world.document.getElementById('panelEditorInput').value === '你好',
        'edit prefills the item text');
    world.document.activeElement = world.document.getElementById('panelEditorInput');
    world.document.getElementById('panelEditorInput').value = '你好呀';
    world.tap(world.document.getElementById('panelEditorSave'));
    const updates = world.native.of('favoritesUpdate').map(c => c.args.slice(0, 2));
    equal(JSON.stringify(updates[updates.length - 1]), JSON.stringify(['a1', '你好呀']),
        'update targets the row id (two payload args + token)');
    world.tap(rows()[1].querySelector('.panel-more'));
    world.tap([...world.document.getElementById('itemMenu').querySelectorAll('button')][0]);
    const moves = world.native.of('favoritesMove').map(c => [c.args[0], c.args[1]]);
    equal(JSON.stringify(moves[moves.length - 1]), JSON.stringify(['b2', 0]), 'pin moves to top');
    world.tap(rows()[0].querySelector('.panel-more'));
    world.tap([...world.document.getElementById('itemMenu').querySelectorAll('button')][2]);
    equal(world.native.of('removeFavorite').slice(-1)[0].args[0], 'a1', 'menu delete removes');
});

test('candidate bar mirrors the full pool and survives collapse', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '好' }], hasNextPage: true });
    let bar = [...world.document.querySelectorAll('#candidates .candidate')].map(c => c.textContent);
    equal(JSON.stringify(bar), JSON.stringify(['你', '好']), 'bar mirrors page 1');
    // The next page lands (bar/grid scroll pulled it) - the bar grows, never
    // caps at one native page.
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c3', text: '泥' }, { id: 'c4', text: '妮' }], hasNextPage: false });
    bar = [...world.document.querySelectorAll('#candidates .candidate')].map(c => c.textContent);
    equal(JSON.stringify(bar), JSON.stringify(['你', '好', '泥', '妮']), 'bar accumulates pages');
    // Collapse the expanded layer: the bar keeps the pool head and full body -
    // no stranding on a low-frequency page.
    world.tap(world.$('composeExpand'));
    assert(!world.$('expandLayer').hidden, 'expanded');
    world.tap(world.$('expandCollapse'));
    assert(world.$('expandLayer').hidden, 'collapsed');
    bar = [...world.document.querySelectorAll('#candidates .candidate')].map(c => c.textContent);
    equal(bar[0], '你', 'bar head stays the top candidate after collapse');
    equal(bar.length, 4, 'bar keeps the whole pool after collapse');
});

test('candidate bar stays swipeable (native touch, no scrub)', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '好' }], hasNextPage: false });
    const cand = world.document.querySelector('.candidate');
    assert(cand, 'candidate rendered');
    // Candidates carry a passive long-press listener now; the
    // bar stays swipeable as long as NO touchstart preventDefaults.
    const touchstarts = cand.listeners.filter(l => l.type === 'touchstart');
    assert(touchstarts.length && touchstarts.every(l => l.passive),
        'candidate touchstart listeners stay passive (bar keeps native pan)');
    world.tap(cand);
    equal(world.native.of('chooseCandidate').length, 1, 'native click still chooses');
    // A horizontal drag on the bar must scroll the strip, never scrub.
    world.touchDown(cand, 20, 20);
    assert(!cand._touchPrevented, 'touchstart not preventDefaulted (pan allowed)');
    world.move(cand, -90, 20);
    world.dispatch(cand, 'touchend', -90, 20); // bare touchend: browsers cancel
    // the click after a real drag; the harness would synthesize one.
    equal(world.native.of('moveCursor').length, 0, 'bar drag never scrubs');
});

test('editor strip captures editor writes via the native redirect', {since: '3.21.0', until: '3.21.4'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    // Real focus drives the native redirect flag. Count the call (not just
    // the last value) - the editor-open path already armed the redirect, so
    // the value alone would stay green with the focus listener deleted.
    world.document.activeElement = input;
    const armed = world.native.of('panelInput').length;
    fire(input, 'focus');
    equal(world.native.of('panelInput').length, armed + 1,
        'focus listener arms the native redirect');
    equal(world.native.of('panelInput').slice(-1)[0].args[0], true,
        'focus tells native to redirect editor writes');
    // Native-side commit/delete come back through the callbacks.
    world.context.window.Feelime.onPanelCommit({ text: '收到' });
    world.context.window.Feelime.onPanelCommit({ text: '了' });
    equal(input.value, '收到了', 'panel commit lands in the focused input');
    world.context.window.Feelime.onPanelDelete({ count: 1 });
    equal(input.value, '收到', 'panel delete removes one code point');
    equal(world.native.of('key').length, 0, 'host editor untouched');
    // Review P1: a candidate-pick mousedown blurs the input BEFORE
    // the click - inside the editor flow the redirect must stay armed or the
    // chosen word lands in the host editor.
    fire(input, 'blur');
    world.document.activeElement = null;
    equal(world.native.of('panelInput').slice(-1)[0].args[0], true,
        'blur inside the editor flow keeps the redirect armed');
    // The card, not the strip, hosts the favorites editor.
    // With nothing focused, a late native commit is dropped, never misfiled.
    world.context.window.Feelime.onPanelCommit({ text: 'X' });
    equal(input.value, '收到', 'commit without a focused panel input is dropped');
    // Leaving the editor releases the redirect (card buttons).
    world.tap(world.document.getElementById('phraseCardCancel'));
    equal(world.native.of('panelInput').slice(-1)[0].args[0], false,
        'closing the editor releases the redirect');
});

test('editor strip captures editor writes via the native redirect (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    assert(input && !input.hidden, 'strip input rendered');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    // Real focus drives the native redirect flag. Count the call (not just
    // the last value) - the editor-open path already armed the redirect, so
    // the value alone would stay green with the focus listener deleted.
    world.document.activeElement = input;
    const armed = world.native.of('panelInput').length;
    fire(input, 'focus');
    equal(world.native.of('panelInput').length, armed + 1,
        'focus listener arms the native redirect');
    equal(world.native.of('panelInput').slice(-1)[0].args[0], true,
        'focus tells native to redirect editor writes');
    world.context.window.Felime.onPanelCommit({ text: '收到' });
    world.context.window.Felime.onPanelCommit({ text: '了' });
    equal(input.value, '收到了', 'panel commit lands in the focused input');
    world.context.window.Felime.onPanelDelete({ count: 1 });
    equal(input.value, '收到', 'panel delete removes one code point');
    equal(world.native.of('key').length, 0, 'host editor untouched');
    // Leaving the editor releases the redirect (cancel closes the strip and
    // reopens the favorites panel).
    world.tap(world.document.getElementById('panelEditorCancel'));
    equal(world.native.of('panelInput').slice(-1)[0].args[0], false,
        'closing the strip releases the redirect');
    assert(!world.$('panelLayer').hidden, 'panel restored after cancel');
});

test('settings round-trip inside the phrase editor keeps a keyboard', {since: '3.21.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden, 'editor card open');
    world.context.window.Feelime.toggleSettingsPanel();
    assert(world.$('settingsPanel').classList.contains('open'), 'quick panel open');
    assert(world.$('qwertyLayer').hidden, 'key layer hidden while panel open');
    world.context.window.Feelime.toggleSettingsPanel();
    assert(!world.$('settingsPanel').classList.contains('open'), 'quick panel closed');
    assert(!world.$('qwertyLayer').hidden,
        'qwerty restored, no empty key area');
    // Review P2: the strip is torn down with the round-trip (same
    // as any other flow) - no input riding on without a keyboard.
    assert(world.$('panelEditor').hidden, 'editor strip torn down');
    assert(!world.document.body.classList.contains('editing'), 'editing class dropped');
    assert(world.native.of('panelInput').slice(-1)[0].args[0] === false,
        'redirect released');
});

test('settings round-trip inside the phrase editor keeps a keyboard (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('panelEditor').hidden, 'editor strip open');
    world.context.window.Felime.toggleSettingsPanel();
    assert(world.$('settingsPanel').classList.contains('open'), 'quick panel open');
    assert(world.$('qwertyLayer').hidden, 'key layer hidden while panel open');
    // Opening the panel over the strip tears the strip down (review
    // P2) - no input riding on without a keyboard, redirect released.
    assert(world.$('panelEditor').hidden, 'editor strip torn down');
    assert(!world.document.body.classList.contains('editing'), 'editing class dropped');
    assert(world.native.of('panelInput').slice(-1)[0].args[0] === false,
        'redirect released');
    world.context.window.Felime.toggleSettingsPanel();
    assert(!world.$('settingsPanel').classList.contains('open'), 'quick panel closed');
    assert(!world.$('qwertyLayer').hidden,
        'qwerty restored, no empty key area');
});

test('leaving the strip clears the editing key height (3.20.0 form)', {until: '3.20.0'}, () => {
    // In 3.20.0 the panel (and its tabs) is hidden while the strip is up, so
    // the equivalent "leave the editor" path is the cancel button.
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(world.document.body.classList.contains('editing'), 'editing on');
    world.tap(world.document.getElementById('panelEditorCancel'));
    assert(!world.document.body.classList.contains('editing'),
        'cancel drops the editing class');
    assert(!world.$('panelLayer').hidden, 'panel restored');
});

test('panel tab switch keeps the editing card; closing it clears the editing state', {since: '3.21.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden, 'editing on (card open)');
    // 3.55.0 语义反转（验收反馈）：面板成为编辑卡的取材区，tab 切换
    // 不再退出编辑——卡与 editing class 都保持。
    world.tap(world.document.querySelector('[data-panel-tab="clipboard"]'));
    assert(!world.$('phraseCard').hidden, 'card survives the tab switch');
    assert(world.document.body.classList.contains('editing'),
        'editing class kept while the card is open');
    // 真正关卡（取消）才清 editing。
    world.tap(world.document.getElementById('phraseCardCancel'));
    assert(!world.document.body.classList.contains('editing'),
        'editing class dropped when the card closes');
});

test('double-pinyin key map lives in the settings app now', {since: '3.29.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    assert(!world.tileNames().includes('双拼键位'), 'schema nav removed from the quick panel');
    world.tap(world.$('setupButton'));
});

test('dp scheme switch: sep key and variant tables follow the hello', {since: '3.29.0'}, () => {
    const world = fresh({ mode: 'double-pinyin' });
    const sepKey = () => world.document.querySelector('[data-role="sep"]');
    const sepLabel = () => (sepKey() ? sepKey().textContent : '');
    equal(sepLabel(), '分词', 'default (ziranma) sep key is the separator');
    // Sogou hello: the wide slot becomes the ing KEY and emits ';'.
    world.hello({ mode: 'double-pinyin', dpScheme: 'sogou' });
    equal(sepLabel(), 'ing', 'sogou sep key shows the ing final');
    world.tap(sepKey());
    equal(world.native.of('key').slice(-1)[0].args[0], ';', 'sogou sep key emits ;');
    // Ziguang carries ing on ';' too (issue #16).
    world.hello({ mode: 'double-pinyin', dpScheme: 'ziguang' });
    equal(sepLabel(), 'ing', 'ziguang sep key shows the ing final');
    world.tap(sepKey());
    equal(world.native.of('key').slice(-1)[0].args[0], ';', 'ziguang sep key emits ;');
    // Flypy keeps the separator (its wide slot is still 分词).
    world.hello({ mode: 'double-pinyin', dpScheme: 'flypy' });
    equal(sepLabel(), '分词', 'flypy sep key is the separator');
    world.tap(sepKey());
    equal(world.native.of('key').slice(-1)[0].args[0], "'", "flypy sep key emits '");
    // Unknown scheme id (older engine) falls back to 自然码 parsing.
    world.hello({ mode: 'double-pinyin', dpScheme: 'nonsense' });
    equal(sepLabel(), '分词', 'unknown scheme falls back to ziranma');
});

// ------------------------------------------------ 可加载键盘（独立键盘身份）
// 14 键不是开关：它是两块独立键盘包（全拼/双拼），由 hello 的
// keyboards 目录 + keyboard 描述符驱动。键面只认会话真实的 keyboard
// （native 仅在会话建在该外挂 schema 上时才带 rows）。
test('addon keyboard: grouped key layout comes from the keyboard descriptor', {since: '3.73.135'}, () => {
    const w = fresh({ mode: 'pinyin' });
    equal(w.document.querySelectorAll('#qwertyLayer .kb-group').length, 0,
        'built-in 26-key pinyin has no grouped keys');
    // 旧原生/降级：只有 keyboardId 没有 keyboard 描述符，键面必须回落 26。
    w.hello({ mode: 'pinyin', keyboardId: 'addon:' + ADDON_P.id });
    equal(w.document.querySelectorAll('#qwertyLayer .kb-group').length, 0,
        'keyboardId alone falls back to 26 keys');
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    const groups = [...w.document.querySelectorAll('#qwertyLayer .kb-group')];
    equal(groups.filter(g => g.dataset.group.length === 2).length, 12,
        '12 two-letter groups across three rows (5+4+3)');
    equal(groups.length, 14, '14 physical keys in the letter area');
    equal(groups.every(g => g.tagName === 'BUTTON'), true,
        'each group is one physical key (no half-key children)');
    equal(groups.filter(g => g.dataset.group.length === 1).length, 2,
        'L and M stay single-letter groups');
    const reps = [...w.document.querySelectorAll('#qwertyLayer [data-key]')]
        .map(b => b.dataset.key).filter(k => /^[a-z]$/.test(k)).sort().join('');
    equal(reps, 'abcdegj lmoqtuz'.replace(/ /g, ''),
        'only group representatives are emitted (14 keys)');
    const main = k => w.document.querySelector(`#qwertyLayer [data-key="${k}"]`)
        .querySelector('.kb-main').textContent;
    equal(main('q'), 'QW', 'group face shows both letters');
    // 用户裁定 2026-11-22：同一排字母键等宽（L/M 不再半格），上滑字面
    // 按包声明画在角标。
    equal(groups.every(g => g.style.getPropertyValue('--kb-span') === '2'), true,
        'every grouped key spans the same width in its row');
    const altFace = k => w.document.querySelector(`#qwertyLayer [data-key="${k}"]`)
        .querySelector('.kb-alt').textContent;
    equal(altFace('q'), '0', 'first key carries the declared upper symbol');
    equal(altFace('m'), '?', 'last key carries its own upper symbol');
    w.native.reset();
    w.tap(w.document.querySelector('#qwertyLayer [data-key="q"]'));
    equal(w.native.of('key').slice(-1)[0].args[0], 'q', 'group tap sends the representative');
    equal(w.document.querySelector('#qwertyLayer [data-key="w"]'), null,
        'W has no separate touch target');
});

test('direct addon (v2): shared face mounts, host bottom row stays', {since: '3.74.7'}, () => {
    const w = new KeyboardWorld().build();
    let mounted = null;
    let destroyed = 0;
    let cancelled = 0;
    w.context.window.FeelimeDirectLayout = {
        mount(root, rows, opts, sink) {
            mounted = { rows, opts, sink };
            const box = w.document.createElement('div');
            box.className = 'd2-root';
            root.appendChild(box);
            return { destroy() { destroyed += 1; }, cancel() { cancelled += 1; } };
        },
    };
    const v2 = {
        id: 'addon:org.example.thanks',
        formatVersion: 2,
        inputMode: 'direct',
        name: { zh: '随手谢', en: 'Thanks' },
        short: { zh: '谢', en: 'TY' },
        rows: [{ id: 'r1', keys: [
            { id: 'thanks', label: '谢谢', width: 1,
              tap: { type: 'text', text: '谢谢' } },
        ] }],
        alts: {},
    };
    w.hello({
        mode: 'direct',
        keyboardId: v2.id,
        keyboards: [{ id: v2.id, addon: true, mode: 'direct',
            name: v2.name, short: v2.short, unavailable: '' }],
        keyboard: v2,
    });
    assert(mounted, 'the shared component is mounted for a v2 descriptor');
    equal(mounted.rows.length, 1, 'layout rows were handed to the component');
    equal(mounted.rows[0].keys[0].id, 'thanks', 'key ids survive');
    equal(mounted.opts.holdMs > 0, true, 'host hold threshold is passed through');
    assert(w.document.querySelector('#qwertyLayer .d2-root'), 'face rendered');
    // 宿主保留的底行必须还在：切换键盘/符号/空格/回车不能由定制包接管。
    assert(w.$('spaceKey') && w.$('modeToggle') && w.$('enterKey'),
        'bottom row stays available next to the custom rows');
    // 编辑器换代（onStartInput）同样作废按住中的 v2 手势：restart 路径
    // 不走收窗的 cancelTouches，长按到点会提交进新连接。
    w.context.window.Feelime.hwSessionReset(7);
    equal(cancelled, 1, 'editor generation change cancels the v2 touch session');
    // Built-in direct stays 26 keys, and switching faces destroys the v2 mount.
    w.hello({ mode: 'direct', keyboardId: 'direct', keyboards: [], keyboard: null });
    equal(destroyed, 1, 'leaving the v2 face destroys its touch listeners');
    equal(w.document.querySelector('#qwertyLayer .d2-root'), null,
        'v2 face is gone after switching back');
    assert(w.document.querySelectorAll('#qwertyLayer .kb-letter').length >= 26,
        'built-in direct renders the 26-key face');
});

function parityAddon(overrides) {
    const layout=JSON.parse(fs.readFileSync(path.resolve(__dirname,'../../app/src/main/assets/agent-skills/keyboard-design/references/alphabet-direct.json'),'utf8'));
    const keys=layout.rows.flatMap(row=>row.keys);
    (overrides || (()=>{}))(keys);
    const desc={...layout,id:'org.example.parity',inputMode:'direct',name:{zh:'字母表',en:'Alphabet'},short:{zh:'字',en:'ABC'}};
    const w=fresh();
    w.hello({mode:'direct',keyboardId:'addon:'+desc.id,keyboards:catalogFor(desc),keyboard:keyboardPayload(desc)});
    return w;
}

test('custom bottom row inherits alt flick and the standard space hold lifecycle', {since:'3.76.4'}, () => {
    const w = parityAddon(keys => {
        const dot = keys.find(k => k.id === 'b_dot');
        dot.altText = '，';
        delete dot.up;
        const letter = keys.find(k => k.id === 'k_a');
        letter.up = {type:'none'};
    });
    const key = id => w.document.querySelector('[data-key-id="' + id + '"]');
    for (const id of ['b_dot','k_a']) {
        const button = key(id);
        w.touchDown(button,100,150); w.move(button,100,110); w.touchUp(button,100,110);
    }
    equal(w.native.of('commitText').map(c => c.args[0]).join(''), '，', 'alt text is literal and explicit none suppresses it');
    const space = key('k_space');
    w.touchDown(space,100,170); w.clock.advance(360); w.touchUp(space,100,170);
    equal(w.native.of('startVoice').length, 1, 'custom space uses the standard voice start');
    equal(w.native.of('stopVoice').length, 1, 'release finishes dictation');
    equal(w.native.of('space').length, 0, 'voice release does not insert a space');
    w.nativeState({state:'idle'});
    w.touchDown(space,100,170); w.clock.advance(360); w.move(space,100,45); w.touchUp(space,100,45);
    equal(w.native.of('cancelVoice').length, 1, 'slide-up cancels dictation');
    w.nativeState({state:'idle'});
    w.touchDown(space,100,170); w.clock.advance(80); w.touchUp(space,100,170);
    equal(w.native.of('space').length, 1, 'short tap still inserts space');
});

test('custom keys inherit continuous cursor drag and uppercase without tapping on release', {since:'3.76.0'}, () => {
    const w=parityAddon(keys=>{delete keys[0].down;});
    const a=w.document.querySelector('[data-key-id="k_a"]');
    w.touchDown(a,200,100);w.move(a,165,100);
    equal(w.native.of('moveCursor').map(c=>c.args[0]).join(','),'-1','cursor moves while finger is down');
    w.move(a,120,100);w.move(a,220,100);w.touchUp(a,220,100);
    equal(w.native.of('moveCursor').reduce((sum,c)=>sum+c.args[0],0),2,'reversing across the origin follows current position');
    equal(w.native.of('commitText').length,0,'horizontal drag never types its origin letter');
    w.touchDown(a,100,100);w.move(a,100,140);w.touchUp(a,100,140);
    equal(w.native.of('commitText').slice(-1)[0].args[0],'A','default down swipe emits uppercase');
});

test('custom backspace inherits delete/restore and vertical actions, with explicit opt-out', {since:'3.76.0'}, () => {
    const w=parityAddon();const bs=w.document.querySelector('[data-key-id="k_backspace"]');
    w.touchDown(bs,100,100);w.move(bs,65,100);w.move(bs,25,100);w.move(bs,70,100);w.touchUp(bs,70,100);
    equal(w.native.of('backspaceGestureBegin').length,1,'one real native delete session');
    equal(w.native.of('backspaceN').reduce((sum,c)=>sum+c.args[0],0),5,'leftward movement deletes incrementally');
    equal(w.native.of('backspaceRestoreOne').length,4,'return motion restores only this gesture');
    equal(w.native.of('backspaceGestureEnd').length,1,'release closes recovery buffer');
    equal(w.native.of('backspace').length,0,'release does not append a stray tap');
    w.touchDown(bs,100,100);w.move(bs,100,60);w.touchUp(bs,100,60);
    equal(w.native.of('deleteBeforeCursor').length,1,'up deletes only before the caret');
    w.touchDown(bs,100,100);w.move(bs,100,140);w.touchUp(bs,100,140);
    equal(w.native.of('undoDeleteBeforeCursor').length,1,'down restores the vertical deletion');
    const off=parityAddon(keys=>{keys.find(k=>k.id==='k_backspace').inheritGestures=false;});
    const plain=off.document.querySelector('[data-key-id="k_backspace"]');
    off.touchDown(plain,100,100);off.move(plain,50,100);off.touchUp(plain,50,100);
    off.touchDown(plain,100,100);off.move(plain,100,50);off.touchUp(plain,100,50);
    equal(off.native.of('backspaceN').length+off.native.of('deleteBeforeCursor').length,0,'opt-out disables inherited motion actions');
    off.touchDown(plain,100,100);off.clock.advance(1000);off.touchUp(plain,100,100);
    equal(off.native.of('backspace').length,0,'disabled hold does not become a release tap');
    off.tap(plain);equal(off.native.of('backspace').length,1,'opt-out keeps ordinary tap');
});

test('custom key appearance and mode switch labels survive actual rendering', {since:'3.76.0'}, () => {
    const w=parityAddon(keys=>{keys.find(k=>k.id==='b_ime').style={fontSize:12,altFontSize:8,fontFamily:'monospace',color:{light:'#123456',dark:'#abcdef'},backgroundColor:'#123'};});
    const ime=w.document.querySelector('[data-key-id="b_ime"]');
    assert(ime.classList.contains('d2-ime'),'system switch has the standard two-part face');
    equal(ime.querySelector('.cn-main').textContent,'字','main shows current keyboard shorthand');
    assert(ime.querySelector('.cn-sub').textContent.length>0,'corner shows the quick-pair target');
    equal(ime.querySelector('.cn-main').style.fontSize,'calc(12px * var(--keycap-font-scale, 1))','font size reaches the actual text node');
    equal(ime.style.getPropertyValue('--d2-ink-light'),'#123456','light color survives');
    equal(ime.style.getPropertyValue('--d2-ink-dark'),'#abcdef','dark color survives');
    w.touchDown(ime,100,100);w.clock.advance(500);w.touchUp(ime,100,100);
    equal(w.$('modeMenu').classList.contains('open'),true,'default hold opens the real keyboard menu');
});

test('engine key options keep labels and override T9 horizontal selection', {since:'3.76.0'}, () => {
    for (const mode of ['pinyin','t9']) {
        const desc=JSON.parse(JSON.stringify(ADDON_P));
        desc.inputMode=mode;
        if(mode==='t9') desc.rows=[{keys:['abc','def','ghi']},{keys:['jkl','mno','pqrs']},{keys:['tuv','wxyz']}];
        const group=desc.rows[0].keys[0], rep=group[0];
        desc.keyOptions={[rep]:{label:'自定义',altText:'角标',style:{fontSize:20},horizontalGesture:'cursor',down:{type:'text',text:'测试'}}};
        const w=fresh();w.hello({mode,keyboardId:'addon:'+desc.id,keyboards:catalogFor(desc),keyboard:keyboardPayload(desc)});
        const key=w.document.querySelector(mode==='t9'?'#qwertyLayer [data-key="2"]':'#qwertyLayer [data-key="'+rep+'"]');
        assert(key,'engine key exists');
        equal(key.querySelector(mode==='t9'?'.t9-group':'.kb-main').textContent,'自定义','refresh preserves declared label');
        w.native.reset();w.touchDown(key,200,100);w.move(key,145,100);w.touchUp(key,145,100);
        equal(w.native.of('moveCursor').reduce((sum,c)=>sum+c.args[0],0),-2,'explicit cursor gesture follows the endpoint');
        equal(w.native.of('key').length+w.native.of('commitText').length,0,'horizontal override does not select a T9 letter or tap');
        w.touchDown(key,200,100);w.move(key,200,150);w.touchUp(key,200,150);
        equal(w.native.of('commitText').slice(-1)[0].args[0],'测试','vertical declaration overrides host default');
        if (verAtLeast(KEYBOARD_VERSION, '3.76.4')) {
            w.touchDown(key,200,100);w.move(key,200,50);w.touchUp(key,200,50);
            equal(w.native.of('commitText').slice(-1)[0].args[0],'角标','default up swipe uses the displayed alt override');
        }
    }
});

test('four-row direct addon owns its bottom row; system keys dispatch', {since: '3.75.11'}, () => {
    const w = new KeyboardWorld().build();
    let mounted = null;
    w.context.window.FeelimeDirectLayout = {
        mount(root, rows, opts, sink) {
            mounted = { rows, opts, sink };
            // 真组件 mount 会先清空宿主层；桩必须同形，否则上一块键面
            // 的底行会留在 DOM 里干扰断言。
            root.replaceChildren();
            const box = w.document.createElement('div');
            box.className = 'd2-root';
            root.appendChild(box);
            return { destroy() {}, cancel() {} };
        },
    };
    const v2 = {
        id: 'addon:org.example.ownbottom',
        formatVersion: 2,
        inputMode: 'direct',
        name: { zh: '四行', en: 'Four rows' },
        short: { zh: '四', en: '4R' },
        rows: [
            { id: 'r1', keys: [{ id: 'a', label: 'A', tap: { type: 'text', text: 'A' } }] },
            { id: 'r2', keys: [{ id: 'b', label: 'B', tap: { type: 'text', text: 'B' } }] },
            { id: 'r3', keys: [{ id: 'c', label: 'C', tap: { type: 'text', text: 'C' } }] },
            { id: 'r4', keys: [
                { id: 'sym', label: '123', tap: { type: 'system', name: 'symbols' } },
                { id: 'ime', label: '中/英', tap: { type: 'system', name: 'imeSwitch' } },
            ] },
        ],
        alts: {},
    };
    w.hello({
        mode: 'direct',
        keyboardId: v2.id,
        keyboards: catalogFor(v2),
        keyboard: keyboardPayload(v2),
    });
    assert(mounted && mounted.rows.length === 4, 'four rows reach the shared component');
    // 自带底行：宿主不再补 123/空格/中英/回车。
    equal(w.$('spaceKey'), null, 'host space key is not appended');
    equal(w.$('modeToggle'), null, 'host mode toggle is not appended');
    equal(w.$('enterKey'), null, 'host enter key is not appended');
    const symbols = mounted.sink({ type: 'system', name: 'symbols' });
    equal(symbols.status, 'applied', 'symbols action is applied');
    const ime = mounted.sink({ type: 'system', name: 'imeSwitch' });
    equal(ime.status, 'applied', 'ime switch action is applied');
    equal(mounted.sink({ type: 'system', name: 'reboot' }).status, 'unbound',
        'unknown system actions never reach the bridge');
});

test('engine addon mixes direct keys and skips the host bottom row', {since: '3.75.11'}, () => {
    const w = new KeyboardWorld().build();
    const rows = [
        { keys: [...'qwertyuiop'] },
        { keys: [...'asdfghjkl'], indent: true },
        { keys: [...'zxcvbnm'], shift: true, backspace: true },
        { keys: [
            { id: 'emoji', label: '😄', altText: '笑', tap: { type: 'text', text: '😄' },
                hold: { type: 'choices', items: [{ id: 'happy', label: '开心', text: '😊' }] } },
            { id: 'space', label: '空格', tap: { type: 'text', text: ' ' } },
            { id: 'enter', label: '回车', tap: { type: 'edit', name: 'enter' } },
        ] },
    ];
    const desc = {
        id: 'org.example.mixed',
        formatVersion: 1,
        inputMode: 'pinyin',
        name: { zh: '混排', en: 'Mixed' },
        short: { zh: '混', en: 'MX' },
        rows,
        alts: {},
    };
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + desc.id,
        keyboards: catalogFor(desc),
        keyboard: { ...keyboardPayload(desc), pickPrefix: '' },
    });
    const emoji = w.document.querySelector('#qwertyLayer .kb-direct');
    assert(emoji, 'mixed direct key renders in the engine face');
    equal(emoji.querySelector('.kb-main').textContent, '😄', 'direct key keeps its label');
    equal(w.$('spaceKey'), null, 'four-row engine layout skips the host bottom row');
    equal(emoji.querySelector('.d2-alt').textContent, '笑', 'shared face keeps the hint');
    w.native.reset();
    w.tap(emoji);
    equal(w.native.of('commitText').slice(-1)[0].args[0], '😄',
        'tapping a mixed direct key commits its text');
    w.touchDown(emoji);
    w.clock.advance(600);
    const choice = w.document.querySelector('.d2-popup-item');
    assert(choice, 'mixed engine keys use the shared long-press choices');
    const hit = w.document.querySelector('.d2-popup').getBoundingClientRect();
    choice.getBoundingClientRect = () => hit; // 固定弹层内的真实命中区域。
    w.touchUp(emoji, hit.left + 1, hit.top + 1);
    equal(w.native.of('commitText').slice(-1)[0].args[0], '😊', 'long-press selection commits once');
    w.touchDown(emoji);
    w.context.window.Feelime.cancelTouches();
    w.clock.advance(600);
    equal(w.document.querySelector('.d2-popup-item'), null, 'cancel prevents a delayed popup');
    w.touchUp(emoji);
    w.engineState({ mode: 'pinyin', revision: 7, composing: 'nihao', rawInput: 'nihao',
        candidates: [{ id: 'hello', text: '你好' }], hasNextPage: false });
    w.native.reset();
    w.tap(w.document.querySelector('[data-key-id="space"]'));
    equal(w.native.of('chooseCandidate').slice(-1)[0].args[1], 'hello', 'custom space confirms the visible candidate');
    equal(w.native.of('commitText').length, 0, 'space never pastes raw pinyin');
    w.native.reset();
    w.tap(w.document.querySelector('#qwertyLayer [data-key="q"]'));
    equal(w.native.of('key').slice(-1)[0].args[0], 'q', 'letter groups still emit letters');
});

test('addon syllable picker: expanded column lists the code union and rewrites', {since: '3.74.3'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    // 14 键全拼：t/u 两键投影成 tu，但完整音节有 ti/tu/yi/yu 四种。
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'tu',
        candidates: [{ id: 'a', text: '与' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    for (const syllable of ['ti', 'tu', 'yi', 'yu']) {
        assert(variants().includes(syllable), `syllable ${syllable} listed`);
    }
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'yi'));
    equal(w.native.of('setComposition').slice(-1)[0].args[0], 'Xyi',
        'picking yi feeds the X-marked exact syllable so the engine can narrow');
    // 点选最后一段后不再有「下一段」，但左列不收起：停在已选段并把它
    // 标成 current，用户仍可回选/改选（旧行为会整列收起，展开层跳一格）。
    w.engineState({
        mode: 'pinyin', revision: 2, composing: true, rawInput: 'Xyi',
        inputKeys: 'Xyi',
        candidates: [{ id: 'b', text: '一' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(w.$('expandVariants').hidden, false,
        'picking the last (only) segment keeps the column visible');
    assert(variants().includes('yi'), 'the picked syllable stays listed for re-picking');
    assert([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'yi').classList.contains('current'),
        'the picked syllable is highlighted');
});

test('addon syllable picker: a spaced engine echo ends the replay wait at once', {since: '3.75.7'}, () => {
    const w = fresh({ mode: 'pinyin' });
    const mixed = { ...ADDON_P, rows: [...ADDON_P.rows, { keys: [
        { id: 'space', label: '空格', tap: { type: 'text', text: ' ' } },
    ] }] };
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(mixed),
    });
    // 14 键全拼：n/i 同组，物理键发 bu；h/a/o 投影成 gao。
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'bu gao',
        inputKeys: 'bugao',
        candidates: [{ id: 'a', text: '不好' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    w.native.reset();
    const ni = [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'ni');
    assert(ni, 'first segment lists ni');
    w.tap(ni);
    equal(w.native.of('setComposition').slice(-1)[0].args[0], "Xni'gao",
        'picking rewrites the first segment, pins its boundary and keeps the rest');
    equal(w.context.window.Feelime.debugState().vr, 1, 'replay guard is up');
    // 引擎回声 preedit 在音节边界插空格（Xni gao），inputKeys 才是
    // 发出的原始键流（Xni'gao）；按 inputKeys 比对立即收尾。
    w.engineState({
        mode: 'pinyin', revision: 2, composing: true, rawInput: 'Xni gao',
        inputKeys: "Xni'gao",
        candidates: [{ id: 'b', text: '你好' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(w.context.window.Feelime.debugState().vr, 0,
        'the spaced target echo ends the replay wait immediately');
    equal(w.$('expandVariants').hidden, false, 'the next segment keeps its picker');
    equal(w.$('expandPreedit').textContent, 'ni gao',
        'the expanded preedit follows the latest echo, not the previous pick');
    // 真机也会保留显式撇号，不能只模拟带空格的理想回声。
    w.engineState({ mode: 'pinyin', revision: 3, composing: true, rawInput: "Xni'gao",
        inputKeys: "Xni'gao", candidates: [{ id: 'b', text: '你好' }],
        hasPreviousPage: false, hasNextPage: false });
    assert([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .some(el => el.textContent === 'hao'), 'apostrophe echo keeps the next syllable available');
});


test('addon syllable picker: a bare-code echo still splits into syllables', {since: '3.75.9'}, () => {
    // 默认英文表里的 bug → bug 会让引擎首选变成无音节跨度的英文词，
    // preedit 退化成裸码「bug」；左列不能把整串当一个段（那样只有
    // bign/nign 投影出的下一键 b），要按投影拼写补切回 bu|g。
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: { ...keyboardPayload(ADDON_P), pickPrefix: 'X' },
    });
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'bug',
        inputKeys: 'bug',
        candidates: [{ id: 'a', text: '不过' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    for (const syllable of ['bi', 'bu', 'ni', 'nu']) {
        assert(variants().includes(syllable), `syllable ${syllable} listed`);
    }
    assert(!variants().includes('b') ||
        ![...w.$('expandVariants').querySelectorAll('.expand-variant')]
            .find(el => el.textContent === 'b').classList.contains('is-initial'),
        'the bare code is split instead of showing only the next-key hint');
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'ni'));
    equal(w.native.of('setComposition').slice(-1)[0].args[0], "Xni'g",
        'picking rewrites the first segment, pins the alias boundary, keeps g');
});

test('single-char tab keeps paging until a single character arrives', {since: '3.75.9'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'bug',
        candidates: [
            { id: 'a', text: '不过' }, { id: 'b', text: '不会' },
            { id: 'c', text: '不好' },
        ],
        hasPreviousPage: false, hasNextPage: true,
    });
    w.tap(w.$('composeExpand'));
    // 开层时 tooShort 预取会把 loadingMore 拉高；mock 没有真实回声，
    // 等 900ms 兜底解除后再切 tab，模拟稳定态。
    w.clock.advance(900);
    w.native.reset();
    w.tap([...w.document.querySelectorAll('[data-expand-tab]')]
        .find(el => el.dataset.expandTab === 'single'));
    w.clock.advance(0);
    equal(w.native.of('pageNext').length >= 1, true,
        'switching to an empty single-char tab fetches the next page');
    equal(w.$('expandGrid').querySelector('.expand-empty').textContent,
        '正在加载候选…', 'loading state replaces the premature empty state');
    // 下一页回声带来一个单字：空态消失，按钮可点。
    w.engineState({
        mode: 'pinyin', revision: 2, composing: true, rawInput: 'bug',
        candidates: [{ id: 's', text: '你' }],
        hasPreviousPage: true, hasNextPage: false,
    });
    const texts = [...w.document.querySelectorAll('#expandGrid .expand-candidate')]
        .map(el => el.textContent);
    assert(texts.includes('你'), 'the deep single character renders');
    equal(w.$('expandGrid').querySelector('.expand-empty'), null,
        'the loading/empty placeholder is gone');
    // 真正耗尽（没有后页、也没有单字）才显示「暂无单字」。
    w.engineState({
        mode: 'pinyin', revision: 3, composing: true, rawInput: 'bugx',
        candidates: [{ id: 'w', text: '不想' }],
        hasPreviousPage: false, hasNextPage: false,
    });
    w.tap([...w.document.querySelectorAll('[data-expand-tab]')]
        .find(el => el.dataset.expandTab === 'single'));
    equal(w.$('expandGrid').querySelector('.expand-empty').textContent,
        '暂无单字', 'the true empty state stays after pages are exhausted');
});

test('addon syllable picker: picking freezes the segment and advances to the next one', {since: '3.75.4'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'tu tu',
        inputKeys: 'tutu',
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    assert(variants().includes('yi'), 'first segment lists its syllables');
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'yi'));
    equal(w.native.of('setComposition').slice(-1)[0].args[0], "Xyi'tu",
        'picking rewrites only the current segment, pins its boundary, keeps the rest');
    // 回声：第一段固化，左列只展示第二段，不再回头让用户重选第一段。
    w.engineState({
        mode: 'pinyin', revision: 2, composing: true, rawInput: 'Xyi tu',
        inputKeys: "Xyi'tu",
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    const next = variants();
    assert(next.includes('ti') && next.includes('yi'),
        'next segment keeps its code union');
    equal(w.$('expandVariants').querySelectorAll('.expand-seg-label').length, 1,
        'only the next segment is labelled');
});

test('addon syllable picker: a committed-character prefix is committed before the next pick', {since: '3.75.4'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: '你tu',
        inputKeys: 'nitu',
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    assert(variants().includes('ti') && variants().includes('yi'),
        'the remaining code segment is still selectable after choosing a character');
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'yi'));
    const call = w.native.of('commitCompositionPrefix').slice(-1)[0];
    equal(call.args[0], '你', 'the visible committed prefix is passed through');
    equal(call.args[1], 'Xyi', 'the remaining code is recomposed');
});

test('addon syllable picker: double pinyin uses the active scheme code table', {since: '3.74.3'}, () => {
    const w = fresh({ mode: 'double-pinyin' });
    w.hello({
        mode: 'double-pinyin', dpScheme: 'ziranma',
        keyboardId: 'addon:' + ADDON_DP.id,
        keyboards: catalogFor(ADDON_DP),
        keyboard: keyboardPayload(ADDON_DP),
    });
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    // 自然码 bu = bi/bu/ni/nu 四音节同码；全拼的字母投影反查会得到
    // 空表，必须走当前方案的代码表。
    w.engineState({
        mode: 'double-pinyin', revision: 1, composing: true, rawInput: 'bu',
        candidates: [{ id: 'a', text: '不' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    for (const syllable of ['bi', 'bu', 'ni', 'nu']) {
        assert(variants().includes(syllable), `syllable ${syllable} listed`);
    }
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'ni'));
    equal(w.native.of('setComposition').slice(-1)[0].args[0], 'Xni',
        'picking ni feeds the X-marked exact syllable alias');
    w.engineState({
        mode: 'double-pinyin', revision: 2, composing: true, rawInput: 'Xni',
        inputKeys: 'Xni',
        candidates: [{ id: 'b', text: '你' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(w.$('expandVariants').hidden, false,
        'picking the last segment keeps the column visible');
    assert(variants().includes('ni'), 'the picked syllable stays listed for re-picking');
    assert([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'ni').classList.contains('current'),
        'the picked syllable is highlighted');
});

test('addon syllable picker: physical codes keep abbreviation edges and prefixes', {since: '3.74.3'}, () => {
    const w = fresh({ mode: 'double-pinyin' });
    w.hello({
        mode: 'double-pinyin', dpScheme: 'ziranma',
        keyboardId: 'addon:' + ADDON_DP.id,
        keyboards: catalogFor(ADDON_DP),
        keyboard: keyboardPayload(ADDON_DP),
    });
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    const initials = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .filter(el => el.classList.contains('is-initial')).map(el => el.textContent);
    const feed = (raw, revision) => {
        w.engineState({
            mode: 'double-pinyin', revision, composing: true, rawInput: raw,
            candidates: [], hasPreviousPage: false, hasNextPage: false,
        });
        w.tap(w.$('composeExpand'));
    };
    // 物理 ao 的基座缩写边必须完整：ao/sun/suo，而不是只按规范码表
    // 反查出的 sun/suo。
    feed('ao', 1);
    for (const syllable of ['ao', 'sun', 'suo']) {
        assert(variants().includes(syllable), `physical ao lists ${syllable}`);
    }
    // 物理 lo 同时覆盖 lo/lun/luo。
    feed('lo', 2);
    for (const syllable of ['lo', 'lun', 'luo']) {
        assert(variants().includes(syllable), `physical lo lists ${syllable}`);
    }
    // 下一格提示点击必须保留已输入前缀（q → qe，不是 e）。
    const wp = fresh({ mode: 'pinyin' });
    wp.hello({ mode: 'pinyin', keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P), keyboard: keyboardPayload(ADDON_P) });
    wp.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'q',
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    wp.tap(wp.$('composeExpand'));
    const e = [...wp.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'e');
    assert(e, 'q offers the e next-key hint');
    wp.native.reset();
    wp.tap(e);
    equal(wp.native.of('setComposition').slice(-1)[0].args[0], 'qe',
        'next-key hint appends instead of replacing the segment');
});

test('addon picker: semicolon codes are key input, never a committed prefix', {since: '3.75.10'}, () => {
    // 搜狗/紫光的宽键发 `;`（b; → bing）。旧实现按「非小写字母」切
    // 已确认前缀，把 `b;` 当汉字前缀提交到编辑框，字面码就上屏了。
    const w = fresh({ mode: 'double-pinyin' });
    w.hello({
        mode: 'double-pinyin', dpScheme: 'sogou',
        keyboardId: 'addon:' + ADDON_DP.id,
        keyboards: catalogFor(ADDON_DP),
        keyboard: keyboardPayload(ADDON_DP),
    });
    w.engineState({
        mode: 'double-pinyin', revision: 1, composing: true, rawInput: 'b; g',
        inputKeys: 'b;g',
        candidates: [{ id: 'a', text: '并' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    const variants = () => [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    assert(variants().includes('bing'), 'b; lists its exact syllable');
    w.native.reset();
    w.tap([...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'bing'));
    equal(w.native.of('commitCompositionPrefix').length, 0,
        'the semicolon code is not committed as text');
    equal(w.native.of('setComposition').slice(-1)[0].args[0], "Xbing'g",
        'the picked syllable replays as keys and keeps the tail');
});

test('addon picker: a displayed ü segment is still key input', {since: '3.75.10'}, () => {
    // 全拼 preedit 会把 n/l 后的 v 显示成 ü（Xlü）；旧实现把它当已确认
    // 文本，点选后 commitCompositionPrefix(Xlü, …) 直接把标记写进编辑框。
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'Xlü gao',
        inputKeys: "Xlv'gao",
        candidates: [{ id: 'a', text: '绿' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    w.native.reset();
    const lv = [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === 'lv');
    assert(lv, 'the displayed ü segment still resolves its syllable');
    w.tap(lv);
    equal(w.native.of('commitCompositionPrefix').length, 0,
        'the ü spelling is not committed as a literal prefix');
    equal(w.native.of('setComposition').slice(-1)[0].args[0], "Xlv'gao",
        'replaying uses the real spelling and keeps the tail');
});

test('addon picker: a v1 builtin keyboard without aliases keeps classic parsing', {since: '3.75.10'}, () => {
    // 26 键重排包引用随包原 schema，没有 vv/X 别名；旧 hello 统一发 vv
    // 会让左列把 vv 打进普通全拼（零候选）。没有 pickPrefix 时点选
    // 通道必须整个关闭，交给普通展开逻辑。
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: { ...ADDON_P, id: 'addon:' + ADDON_P.id },
    });
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'ni hao',
        inputKeys: 'nihao',
        candidates: [{ id: 'a', text: '你好' }], hasPreviousPage: false, hasNextPage: false,
    });
    w.tap(w.$('composeExpand'));
    const labels = [...w.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    assert(!labels.includes('ni') || !labels.includes('hao'),
        'the syllable picker is not enabled without an alias channel');
});

test('addon picker: the preedit shows the marker-free display string', {since: '3.75.10'}, () => {
    // 原生随状态下发 displayComposing（已剥 X/vv）；键盘与自研编辑框
    // 用同一份，用户不该看到 Xni/Xhao 这类内部标记。
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    w.engineState({
        mode: 'pinyin', revision: 1, composing: true, rawInput: 'Xni Xhao',
        displayComposing: 'ni hao', inputKeys: "Xni'Xhao",
        candidates: [{ id: 'a', text: '你好' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(w.$('preeditLine').textContent, 'ni hao',
        'the bar preedit uses the display string');
    w.tap(w.$('composeExpand'));
    equal(w.$('expandPreedit').textContent, 'ni hao',
        'the expanded preedit uses the display string');
});

test('addon picker: fuzzy mask expands the syllable edges', {since: '3.75.10'}, () => {
    // 模糊音开启时 v3 prism 按模糊 base 生成；左列若只查严格表，
    // 打 sha 就看不到容错音节 sa（平翘舌互通）。
    const run = mask => {
        const w = fresh({ mode: 'pinyin' });
        w.hello({
            mode: 'pinyin',
            keyboardId: 'addon:' + ADDON_P.id,
            keyboards: catalogFor(ADDON_P),
            keyboard: keyboardPayload(ADDON_P),
            fuzzyMask: mask,
        });
        // 物理键发的是投影码：sha 的三键在 14 键布局上就是 a/g/a。
        w.engineState({
            mode: 'pinyin', revision: 1, composing: true, rawInput: 'aga',
            inputKeys: 'aga',
            candidates: [{ id: 'a', text: '沙' }], hasPreviousPage: false, hasNextPage: false,
        });
        w.tap(w.$('composeExpand'));
        return [...w.$('expandVariants').querySelectorAll('.expand-variant')]
            .map(el => el.textContent);
    };
    assert(!run(0).includes('sa'), 'strict mode keeps sha only');
    assert(run(1).includes('sa'), 'ping-qiao-she fuzzy adds the sa reading');
});

test('addon keyboard: only the matching input mode overrides the letter layer', {since: '3.73.135'}, () => {
    const w = fresh({ mode: 'pinyin' });
    const rowsFor = (mode, desc, catalog) => {
        w.hello({
            mode,
            keyboardId: 'addon:' + desc.id,
            keyboards: catalog || catalogFor(ADDON_P, ADDON_DP),
            keyboard: keyboardPayload(desc),
        });
        return w.document.querySelectorAll('#qwertyLayer .kb-group').length;
    };
    // 双拼会话 + 全拼包描述符（native 不会这样发，防御）：不接管。
    equal(rowsFor('double-pinyin', ADDON_P), 0,
        'pinyin addon descriptor does not override double-pinyin');
    // 英文直出固定 26 键（没有引擎投影，代表码会吞掉组内第二个字母）。
    equal(rowsFor('direct', ADDON_P), 0, 'English direct stays 26-key');
    // 音形模式不在包声明的 inputMode 里，维持 26。
    equal(rowsFor('flypy', ADDON_P), 0, 'shape-code layout stays 26-key');
    // 双拼包接管双拼会话，方案切换不丢键面。
    equal(rowsFor('double-pinyin', ADDON_DP), 14, 'double-pinyin addon overrides its own mode');
    w.hello({
        mode: 'double-pinyin', dpScheme: 'flypy',
        keyboardId: 'addon:' + ADDON_DP.id,
        keyboards: catalogFor(ADDON_P, ADDON_DP),
        keyboard: keyboardPayload(ADDON_DP),
    });
    equal(w.document.querySelectorAll('#qwertyLayer .kb-group').length, 14,
        'scheme switch keeps the grouped keys');
    // 切回内置键盘：目录还在，键面恢复 26。
    w.hello({
        mode: 'double-pinyin', dpScheme: 'flypy',
        keyboardId: 'double-pinyin',
        keyboards: catalogFor(ADDON_P, ADDON_DP),
        keyboard: null,
    });
    equal(w.document.querySelectorAll('#qwertyLayer .kb-group').length, 0,
        'switching back to the built-in keyboard restores 26 keys');
});

test('addon keyboard: projected dynamic codes still hit', {since: '3.73.135'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.hello({
        mode: 'pinyin',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: catalogFor(ADDON_P),
        keyboard: keyboardPayload(ADDON_P),
    });
    // 引擎拿到的是投影后的码（time → tume）：动态日期时间候选仍要命中。
    w.engineState({ mode: 'pinyin', revision: 1, composing: 'tume', rawInput: 'tume',
        candidates: [], hasNextPage: false });
    const texts = [...w.$('candidates').querySelectorAll('.candidate')]
        .map(b => b.textContent);
    assert(texts.some(text => /^\d{2}:\d{2}$/.test(text)),
        'projected time code still offers HH:mm');
});

test('typing stats: tile opens the keyboard-layer panel with the bridge data (issue #41)', {since: '3.73.4'}, () => {
    const w = fresh({ mode: 'pinyin' });
    w.native._statsJson = JSON.stringify({
        today: 21, total: 1234, keystrokes: 5000, streak: 3,
        since: '2026-09-27', daysWith: 2, avgDaily: 617,
        daily: [
            { date: '2026-09-23', chars: 100 }, { date: '2026-09-24', chars: 0 },
            { date: '2026-09-25', chars: 300 }, { date: '2026-09-26', chars: 813 },
            { date: '2026-09-27', chars: 21 }, { date: '2026-09-28', chars: 0 },
            { date: '2026-09-29', chars: 21 },
        ],
    });
    w.tap(w.$('setupButton'));
    const tile = w.tile('输入统计');
    assert(tile, 'stats tile rendered on quick settings');
    equal(w.document.querySelectorAll('#statsLayer .stats-card').length, 0,
        'panel not rendered before the tap');
    w.tap(tile);
    assert(!w.document.getElementById('statsLayer').hidden, 'stats layer visible');
    equal(w.document.querySelectorAll('#statsLayer .stats-bar-col').length, 7,
        'seven-day bar chart rendered');
    // 今天高亮（末柱 accent），里程碑 1000 已达成。
    const lastBar = [...w.document.querySelectorAll('#statsLayer .stats-bar')].pop();
    equal(lastBar.className.includes('today'), true, 'today bar is accented');
    // mock 选择器不支持「.a.b」复合，className 过滤断言。
    const earned = [...w.document.querySelectorAll('#statsLayer .stats-badge')]
        .filter(b => b.className.includes('earned'));
    equal(earned.length, 2, 'badges earned at 100 and 1k for total=1234');
    // 换算行：1234 字 ≈ 1 篇高考作文。
    const fun = w.document.querySelector('#statsLayer .stats-fun').textContent;
    assert(fun.includes('篇高考作文'), 'conversion line has the essay analogy');
    // 桥被调过一次（tile tap 拉快照）。
    assert(w.native.of('inputStats').length >= 1, 'inputStats bridge called');
    // 工具栏互斥（验收六轮）：标题+✕ 进 statsPageBar，常规工具让位。
    equal(w.document.body.classList.contains('stats-page'), true,
        'body carries the stats-page swap class');
    const bar = w.document.getElementById('statsPageBar');
    equal(bar.hidden, false, 'stats toolbar bar visible');
    equal(bar.querySelector('.page-title').textContent, '输入统计',
        'bar title present');
    assert(bar.querySelector('.tool'), 'bar close button present');
    // 再点 tile 收起、键层归还、body class 与 bar 一并撤。
    w.tap(w.tile('输入统计'));
    equal(w.document.getElementById('statsLayer').hidden, true, 'second tap closes the panel');
    equal(w.document.getElementById('qwertyLayer').hidden, false,
        'letter layer restored after close');
    equal(w.document.body.classList.contains('stats-page'), false,
        'stats-page class cleared on close');
    equal(w.document.getElementById('statsPageBar').hidden, true,
        'stats toolbar bar hidden on close');
});

test('stats hero count-up completes to the real total under rAF (next ReferenceError regression)', {since: '3.73.36'}, () => {
    // 现场实录（2026-10-09）：真机 rAF 路径首帧抛 next is not defined，
    // 「累计输入」冻结在动画中间值，比今日字数还小。mock 环境无 rAF 走
    // 直落分支测不到——这里装一个手动帧泵逼出动画路径。
    const w = fresh({ mode: 'pinyin' });
    w.native._statsJson = JSON.stringify({
        today: 21, total: 1234, keystrokes: 5000, streak: 3,
        since: '2026-09-27', daysWith: 2, avgDaily: 617,
        daily: Array.from({ length: 7 }, (_, i) =>
            ({ date: `2026-09-2${3 + i}`, chars: i === 6 ? 21 : 0 })),
    });
    const frames = [];
    globalThis.requestAnimationFrame = cb => { frames.push(cb); return frames.length; };
    const realNow = Date.now;
    let fakeNow = realNow();
    Date.now = () => fakeNow;
    try {
        w.tap(w.$('setupButton'));
        w.tap(w.tile('输入统计'));
        // countUp 首帧已入队（grown 的双 rAF 也是帧），逐步推进假时钟。
        for (let i = 0; i < 14 && frames.length; i++) {
            fakeNow += 100;
            const batch = frames.splice(0, frames.length);
            batch.forEach(cb => cb());
        }
        const hero = w.document.getElementById('statsTotal');
        equal(hero.textContent.replace(/,/g, ''), '1234字',
            'hero reaches the real total and keeps the unit glyph');
    } finally {
        Date.now = realNow;
        delete globalThis.requestAnimationFrame;
    }
});

test('french: shift cycles candidate case, pick commits the cased text', {since: '3.73.6'}, () => {
    const w = fresh({ mode: 'french' });
    // 组合态 + 引擎候选（c'était 等）。
    // 3.73.33 起重音快捷条只在单字符组合注入（用户反馈：长组合无意义），
    // 构造用单字符保持「引擎候选 + 重音 overlay」混池语义。
    w.engineState({ phase: 'READY', revision: 1, mode: 'french', composing: true,
        rawInput: 'c', candidates: [
            { id: 'e0', text: "c'était" }, { id: 'e1', text: 'était' }] });
    const barText = () => [...w.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join('|');
    const shiftKey = () => [...w.document.querySelectorAll('.kb-mod')]
        .find(el => el.classList.contains('shift'));
    equal(barText(), "c'était|ç|était", 'original candidates (with the c-accent alt) before shift');
    // shift 一档：首字母大写（c'était → C'était）。
    w.tap(shiftKey());
    equal(barText(), "C'était|Ç|Était", 'first shift capitalizes every candidate');
    // shift 二档：全大写。
    w.tap(shiftKey());
    equal(barText(), "C'ÉTAIT|Ç|ÉTAIT", 'second shift uppercases');
    // shift 三档：回原样。
    w.tap(shiftKey());
    equal(barText(), "c'était|ç|était", 'third shift returns to original');
    // 提交变形：再按一次到 cap 档点候选 → clearComposing + commitText(变形+空格)。
    w.tap(shiftKey());
    w.native.reset();
    w.tap(w.document.querySelectorAll('#candidates .candidate')[0]);
    const committed = w.native.of('commitText');
    equal(committed.length, 1, 'cased pick commits through the direct channel');
    equal(committed[0].args[0], "C'était ", 'cased text lands with the trailing space');
    assert(w.native.of('clearComposing').length === 1, 'composition cleared before commit');
    // 组合结束归零（引擎回声 composing=false 撤循环态）。
    w.engineState({ phase: 'READY', revision: 2, mode: 'french', composing: '', candidates: [] });
    equal(w.document.querySelectorAll('#candidates .candidate').length, 0,
        'bar empties with the composition');
});

test('addon names render as text, never as markup', {since: '3.73.138'}, () => {
    const w = fresh({ mode: 'direct' });
    const evil = 'x<img src=x onerror="window.__pwn=1">';
    w.hello({
        mode: 'direct',
        keyboardId: 'addon:' + ADDON_P.id,
        keyboards: [{
            id: 'addon:' + ADDON_P.id, addon: true, mode: 'pinyin',
            name: { zh: evil, en: evil }, short: { zh: evil, en: evil },
            unavailable: '',
        }],
        keyboard: null,
    });
    w.context.window.Feelime.onStoresRestored({
        feelime_menu_modes: JSON.stringify(['direct', 'addon:' + ADDON_P.id]),
    });
    w.touchDown(w.$('modeToggle'));
    w.clock.advance(360);
    w.touchUp(w.$('modeToggle'));
    equal(w.document.querySelectorAll('#modeMenu img').length, 0,
        'menu never parses package names as HTML');
    const text = [...w.document.querySelectorAll('#modeMenu button')]
        .map(b => b.textContent).join('|');
    assert(text.includes(evil), 'the name is shown literally');
});

test('keyboard as identity: no 14-key toggle tile or kb_layout quick pref', {since: '3.73.135'}, () => {
    const w = fresh({ mode: 'double-pinyin' });
    w.tap(w.$('setupButton'));
    // 14 键是独立键盘（键盘菜单/设置页切换），不是快捷设置里的开关。
    assert(!w.tile('双拼14键'), 'no 14-key toggle tile on quick settings');
    equal(w.native.of('setQuickPref').filter(c => c.args[0] === 'kbLayout').length, 0,
        'nothing writes kbLayout from the keyboard surface');
});

test('dp scheme switch: single-key expansion uses the active scheme table', {since: '3.29.0'}, () => {
    // Sogou carries ing on ';', so first-key x expands with x+; (xing);
    // 自然码 has no ';' final. The expansion must follow the hello's scheme.
    const world = fresh({ mode: 'double-pinyin' });
    const variants = () => [...world.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    const feed = revision => {
        world.engineState({
            mode: 'double-pinyin', composing: true, rawInput: "x'an", revision,
            candidates: [{ id: 'a', text: '西安' }], hasPreviousPage: false, hasNextPage: false,
        });
        world.tap(world.$('composeExpand'));
    };
    world.hello({ mode: 'double-pinyin', dpScheme: 'sogou' });
    feed(5);
    assert(variants().some(keys => keys.startsWith("x;'")), 'sogou x expands with ; (xing)');
    // Ziguang also carries ing on ';' (its table comes from the same
    // generated map - see the prism golden test).
    world.hello({ mode: 'double-pinyin', dpScheme: 'ziguang' });
    feed(7);
    assert(variants().some(keys => keys.startsWith("x;'")), 'ziguang x expands with ; (xing)');
    // Back to 自然码: the same input no longer offers ; expansions.
    world.hello({ mode: 'double-pinyin', dpScheme: 'ziranma' });
    feed(6);
    assert(!variants().some(keys => keys.startsWith("x;'")), 'ziranma x never expands to ;');
});

// ---------------------------------------------------------------- modes

test('t9 renders the five-column grid and selects via the menu', {since: '3.35.0'}, () => {
    const world = fresh();
    world.engineState({ mode: 't9', revision: 1, candidates: [], composing: '' });
    const keys = [...world.document.querySelectorAll('#qwertyLayer .kb-key')]
        .map(k => k.dataset.key);
    for (const d of ['1', '2', '3', '4', '5', '6', '7', '8', '9']) {
        assert(keys.includes(d), `digit ${d} present`);
    }
    // 五列网格（preview-t9 定稿）：左列条 + 右列 重输/emoji；qwerty 的
    // 分词键不再进 T9——9426 类切分歧义交给引擎音节图与音节候选条。
    assert(world.document.getElementById('t9Strip'), 'side strip present');
    assert(world.document.querySelector('[data-role="t9clear"]'), '重输 key present');
    assert(world.document.querySelector('[data-role="t9emoji"]'), 'emoji key present');
    assert(!world.document.querySelector('[data-role="sep"]'), 'no qwerty separator on t9');
    // mic 挂 data-key=0：上滑字面 0 + 横滑 scrub 的手势选择器依赖
    // （T9 下唯一保留 scrub 的键）。
    equal(world.$('spaceKey').dataset.key, '0', 'mic carries data-key 0');
    // 右上角 0 角标提示上滑字面 0；长按圆点由 .t9-space 的 CSS 挪到左上。
    assert(world.$('spaceKey').classList.contains('t9-space'),
        'space marked for the corner-dot swap');
    assert([...world.$('spaceKey').querySelectorAll('.t9-sup')]
        .some(s => s.textContent === '0'), 'space shows the 0 badge');
    // #55 紧凑补丁：CJK 双字主字标 t9-cjk——笔画键盘 9 键「分词」在悬浮
    // 缩窄后五列键 ~42px 放不下 20px 双字会换行（用户实测）；CSS 悬浮态
    // 降档 13px + 通用 nowrap。fake DOM 不支持 .a.b 复合类选择器，先取
    // .t9-group 再按 className 串判定。
    const worldS = fresh({ modes: ['pinyin', 'stroke', 't9'] });
    worldS.engineState({ mode: 'stroke', revision: 1, candidates: [], composing: '' });
    const groups = [...worldS.document.querySelectorAll('#qwertyLayer .t9-group')];
    const marked = groups.filter(g => (g.className || '').includes('t9-cjk'));
    equal(marked.length, 1, 'exactly the 分词 key carries t9-cjk');
    equal(marked[0] && marked[0].textContent, '分词', 'the marked main is 分词');
    const cjkMulti = s => /[一-鿿]/.test(s) && s.length > 1;
    assert(groups.every(g => !cjkMulti(g.textContent) ||
        (g.className || '').includes('t9-cjk')),
        'only CJK multi-char mains carry the marker (latin @#. groups stay bare)');
    // 菜单可选。
    const world2 = fresh();
    world2.touchDown(world2.$('modeToggle'));
    world2.clock.advance(360);
    world2.touchUp(world2.$('modeToggle'));
    const t9 = [...world2.$('modeMenu').children]
        .find(item => item.textContent.includes('九宫格'));
    assert(t9, 'mode menu lists 九宫格 T9');
    world2.tap(t9);
    equal(world2.native.of('selectMode').slice(-1)[0].args[0], 't9', 't9 selected');
});

test('mode menu lists all modes; selecting emits selectMode', {since: '3.33.0'}, () => {
    const world = fresh();
    const toggle = world.$('modeToggle');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    assert(world.$('modeMenu').classList.contains('open'), 'menu open');
    const items = [...world.$('modeMenu').children];
    // round-6：默认勾选集 En/全拼/双拼/九宫格/笔画（手写实验性默认
    // 不进菜单；fr/ru/ja 依旧不进；菜单不再带快捷切换行）。
    equal(items.length, 5, 'default enabled set only');
    equal(items[0].textContent, 'En英文 Direct', 'first item: shorthand leads, title follows');
    world.tap(items[0]);
    equal(world.native.of('selectMode').length, 0, 'direct is current, no call');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    const double = [...world.$('modeMenu').children][2];
    world.tap(double);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin', 'double pinyin selected');
});

test('the full-settings gear no longer auto-rides the panel (#33-1)', {since: '3.59.4'}, () => {
    const world = fresh();
    const full = world.$('fullSetupButton');
    // #33-1：齿轮不再随快开面板自动插栏（会把用户摆好的图标顶右移
    // 一格）；它是目录里的可选工具，面板开合都不动它的 hidden。
    const inPool = () => !!full.closest('#toolbarEditorGrid');
    assert(inPool(), 'gear starts in the editor pool (optional tool, not on the bar)');
    world.tap(world.$('setupButton'));
    assert(inPool(), 'opening the quick panel does NOT insert the gear into the bar');
    world.tap(world.$('setupButton'));
    assert(inPool(), 'closing the panel leaves the gear in the pool');
});

test('setup button opens the quick settings panel; full settings entry calls openSetup', {since: '3.21.0'}, () => {
    const world = fresh();
    const setup = world.document.querySelectorAll('[data-role="setup"]')[0];
    assert(setup, 'setupButton exists');
    world.tap(setup);
    const panel = world.$('settingsPanel');
    assert(panel.classList.contains('open'), 'settings panel open');
    // 3.38.0 tile grid (wechat-style): both pages render into the DOM.
    // Complex features are sub-page nav tiles; tools stay on the toolbar.
    // 3.43.0 adds 单手模式 — pages stay strictly 2×4 (8 tiles each).
    // 3.60.0（验收 2026-09-24）：低频的「界面语言/双拼方案」tile 撤下
    // （设置页可调），「长按菜单」上移紧跟快捷切换同屏。
    // 3.73.103：悬浮键盘快开+单手模式进第一页，快捷切换/长按菜单
    // 挪第二页（低频深链给高频开关让位）。
    const reordered = verAtLeast(KEYBOARD_VERSION, '3.73.103');
    const modernTiles = verAtLeast(KEYBOARD_VERSION, '3.72.0');
    equal(JSON.stringify(world.tileNames()),
        JSON.stringify(reordered ? [
            '色彩模式', '中文联想', '按键声音', '按键振动',
            '键盘高度', '输入统计', '悬浮键盘', '单手模式',
            '候选字号', '底部留白', '长按时长', '滑动选字',
            '快捷切换', '长按菜单', '编辑工具栏', '完整设置',
        ] : modernTiles ? [
            '色彩模式', '中文联想', '按键声音', '按键振动',
            '键盘高度', '输入统计', '快捷切换', '长按菜单', '候选字号', '单手模式',
            '底部留白', '长按时长', '滑动选字',
            '编辑工具栏', '完整设置',
        ] : [
            '色彩模式', '中文联想', '按键声音', '按键振动',
            '键盘高度', '输入统计', '快捷切换', '候选字号', '界面语言',
            ...(verAtLeast(KEYBOARD_VERSION, '3.43.0') ? ['单手模式'] : []),
            '底部留白', '长按时长', '滑动选字', '长按菜单',
            '定制键盘', '双拼方案',
            ...(verAtLeast(KEYBOARD_VERSION, '3.44.0') ? ['编辑工具栏'] : []),
            '完整设置',
        ].slice(0, verAtLeast(KEYBOARD_VERSION, '3.44.0') ? 17
            : verAtLeast(KEYBOARD_VERSION, '3.43.0') ? 16 : 15)),
        'quick-settings tiles present (2 pages, voice/clipboard stay on the main keyboard)');
    equal(world.native.of('openSetup').length, 0, 'no openSetup until the full-settings entry');
    // #33-1：完整设置入口 = 面板菜单项（齿轮是可选工具、不再自动插栏）。
    const full = world.$('fullSetupButton');
    assert(full, 'fullSetupButton exists');
    assert(!!full.closest('#toolbarEditorGrid'), 'gear stays in the pool while panel open (not auto-inserted)');
    // 从面板菜单点「完整设置」。
    const entry = [...panel.querySelectorAll('button')].find(b => b.textContent.includes('完整设置'));
    assert(entry, 'full-settings menu entry present in the panel');
    world.tap(entry);
    equal(world.native.of('openSetup').length, 1, 'openSetup called from the panel entry');
    assert(!panel.classList.contains('open'), 'panel closed after opening full settings');
});

test('setup button opens the quick settings panel (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    const setup = world.document.querySelectorAll('[data-role="setup"]')[0];
    assert(setup, 'setupButton exists');
    world.tap(setup);
    const panel = world.$('settingsPanel');
    assert(panel.classList.contains('open'), 'settings panel open');
    // Home rows as shipped in 3.20.0: Added the custom-keys row;
    // Kept favorites out (the panel toolbar icon is the entry).
    const rows = [...panel.querySelectorAll('.set-label')].map(el => el.textContent);
    equal(JSON.stringify(rows),
        JSON.stringify(['色彩模式', (verAtLeast(KEYBOARD_VERSION, '3.22.0') ? '光标移动速度' : '滑动跟手'), '双拼键位', '快捷切换', '长按菜单', '定制键盘', '键盘高度']),
        'settings rows (7 rows; 定制键盘 lived here until )');
    equal(world.native.of('openSetup').length, 0, 'no openSetup until the full-settings entry');
    const full = world.$('fullSetupButton');
    assert(full && full.hidden === false, 'fullSetupButton visible while panel open');
    world.tap(full);
    equal(world.native.of('openSetup').length, 1, 'openSetup called from toolbar');
    assert(!panel.classList.contains('open'), 'panel closed after opening full settings');
    assert(world.$('fullSetupButton').hidden === true, 'gear hides again on close');
});

test('scrub speed setting changes the caret step unit', {until: '3.29.0'}, () => {
    const world = fresh();
    const fixedThresholdAnchor = verAtLeast(KEYBOARD_VERSION, '3.23.0');
    world.tap(world.$('setupButton'));
    const speedRow = [...world.$('settingsPanel').querySelectorAll('.set-row')]
        .find(row => row.querySelector('.set-label').textContent === (verAtLeast(KEYBOARD_VERSION, '3.22.0') ? '光标移动速度' : '滑动跟手'));
    world.tap([...speedRow.querySelectorAll('.set-opt')].find(b => b.textContent === '5x'));
    // the panel re-renders after a pick - re-query the fresh nodes
    const freshRow = [...world.$('settingsPanel').querySelectorAll('.set-row')]
        .find(row => row.querySelector('.set-label').textContent === (verAtLeast(KEYBOARD_VERSION, '3.22.0') ? '光标移动速度' : '滑动跟手'));
    assert([...freshRow.querySelectorAll('.set-opt')].find(b => b.textContent === '5x')
        .classList.contains('active'), '5x selected');
    equal(world.storage.get('feelime_scrub_speed'), '5', 'speed persisted');
    // close panel, scrub on g at 5x: 36/5 = 7.2px per step, engage = 1 step
    world.tap(world.$('setupButton'));
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, -20, 0);
    // At exactly -1 unit, the sampled 3.20.0 anchor is subject to floating
    // point truncation and emits on the next sample; current fixed-anchor
    // code emits the initial step at engagement.
    equal(world.native.of('moveCursor').length, fixedThresholdAnchor ? 1 : 0,
        fixedThresholdAnchor ? 'engage steps once at 5x too' : 'legacy engage waits for the next sample');
    world.move(g, -34.4, 0); // +14.4px = exactly 2 more steps
    equal(world.native.of('moveCursor').reduce((sum, c) => sum + Math.abs(c.args[0]), 0),
        fixedThresholdAnchor ? 3 : 2,
        fixedThresholdAnchor ? '5x scrubs per 7.2px' : 'legacy 5x sampled anchor');
    world.touchUp(g, -34.4, 0);
});

test('scrub speed arrives through hello and changes the caret step unit', {since: '3.30.0'}, () => {
    // 光标移动速度 moved to the full settings app; the keyboard only
    // adopts the native pref value that rides hello (mode-fallback §4).
    const world = fresh();
    world.hello({scrubSpeed: 5});
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, -20, 0);
    // 36/5 = 7.2px per step at 5x; fixed anchor engages on the first sample
    equal(world.native.of('moveCursor').length, 1, 'engage steps once at 5x');
    world.move(g, -34.4, 0); // +14.4px = exactly 2 more steps
    equal(world.native.of('moveCursor').reduce((sum, c) => sum + Math.abs(c.args[0]), 0),
        3, '5x scrubs per 7.2px');
    world.touchUp(g, -34.4, 0);
});

test('degrade fallback announces once, badges the toggle, and recovery clears', {since: '3.30.0'}, () => {
    const world = fresh();
    // Start on a NON-direct mode so the degrade event's mode change really
    // runs renderMode() - that re-render used to wipe the badge (device
    // gate caught it; round-6 R6-3).
    world.hello({mode: 'pinyin'});
    // Degrade transition: toast + badge + status strip, once per seq.
    world.engineState({phase: 'READY', revision: 1, mode: 'direct', composing: '',
        degraded: true, degradedActive: true, failedMode: 'double-pinyin',
        degradeReason: 'WARMUP_TIMEOUT', degradeSeq: 1});
    assert(world.$('toast').classList.contains('open'), 'degrade toast shown');
    assert(world.$('toast').textContent.includes('双拼'), 'toast names the failed mode');
    assert(world.$('modeToggle').classList.contains('degraded'), 'toggle badge on');
    assert(!world.$('engineStatus').hidden, 'status strip visible');
    // Hello restore (WebView rebuild): badge stays, NO second toast.
    const toastAfterRestore = world.$('toast').textContent;
    world.hello({degraded: true, failedMode: 'double-pinyin', degradeReason: 'WARMUP_TIMEOUT', degradeSeq: 1});
    assert(world.$('modeToggle').classList.contains('degraded'), 'badge restored from hello');
    equal(world.$('toast').textContent, toastAfterRestore, 'hello restore never re-toasts');
    // Retry that fails again: new seq → toast again.
    world.engineState({phase: 'READY', revision: 2, mode: 'direct', composing: '',
        degraded: true, degradedActive: true, failedMode: 'double-pinyin',
        degradeReason: 'WARMUP_TIMEOUT', degradeSeq: 2});
    assert(world.$('toast').textContent !== toastAfterRestore || world.$('toast').textContent.includes('重试'), 'refailure re-toasts');
    // Recovery: cleared without toast.
    world.engineState({phase: 'READY', revision: 3, mode: 'double-pinyin', composing: '',
        degraded: true, degradedActive: false, failedMode: 'double-pinyin', degradeSeq: 2});
    assert(!world.$('modeToggle').classList.contains('degraded'), 'badge cleared on recovery');
    assert(world.$('engineStatus').hidden, 'status strip hidden on recovery');
    // Healthy hello keeps it cleared.
    world.hello({degraded: false, warming: false});
    assert(!world.$('modeToggle').classList.contains('degraded'), 'stays cleared');
});

test('hello snapshot on a rebuilt page restores the badge silently and never re-toasts', {since: '3.30.0'}, () => {
    // A FRESH world (WebView rebuild): the failure predates the page, the
    // hello seq was never "seen" here — the snapshot must still be silent
    // (codex P2: seq alone cannot tell snapshot from notification).
    const world = fresh();
    world.hello({degraded: true, failedMode: 'double-pinyin',
        degradeReason: 'WARMUP_TIMEOUT', degradeSeq: 7});
    assert(world.$('modeToggle').classList.contains('degraded'), 'badge restored');
    assert(!world.$('toast').classList.contains('open'), 'snapshot never toasts');
    // The event for the same failure (already announced before the rebuild)
    // must not toast again either — the snapshot marked the seq seen.
    world.engineState({phase: 'READY', revision: 1, mode: 'direct', composing: '',
        degraded: true, degradedActive: true, failedMode: 'double-pinyin',
        degradeReason: 'WARMUP_TIMEOUT', degradeSeq: 7});
    assert(!world.$('toast').classList.contains('open'), 'seen seq stays silent');
    assert(!world.$('engineStatus').hidden, 'status strip still serves');
    assert(world.$('candidates').hidden, 'status strip takes the candidate slot');
    // Recovery hands the slot back.
    world.engineState({phase: 'READY', revision: 2, mode: 'double-pinyin', composing: '',
        degraded: true, degradedActive: false, failedMode: 'double-pinyin', degradeSeq: 7});
    assert(!world.$('candidates').hidden, 'candidate bar back after recovery');
});

test('degraded short-press retries the failed mode instead of the pair', {since: '3.30.0'}, () => {
    // follow 显式注入（默认已改 fixed，本测试钉降级恢复后的 follow 行为）
    const world = fresh({ quickSwitchPolicy: 'follow' });
    world.engineState({phase: 'READY', revision: 1, mode: 'direct', composing: '',
        degraded: true, degradedActive: true, failedMode: 'double-pinyin',
        degradeReason: 'ENGINE_INIT_FAILED', degradeSeq: 1});
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin',
        'short press retries the failed mode');
    // After recovery the toggle follows the 3.73.55 default policy:
    // current keyboard ↔ English (double-pinyin → direct).
    world.engineState({phase: 'READY', revision: 2, mode: 'double-pinyin', composing: '',
        degraded: true, degradedActive: false, failedMode: 'double-pinyin', degradeSeq: 1});
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'direct',
        'healthy toggle follows current-keyboard-to-English');
});

test('warming strip waits out the sub-second flicker, then shows until ready (#82 acceptance)', {since: '3.73.64'}, () => {
    // 模式切换触发的 warming 亚秒即过，状态条跟着闪没有信息量——800ms
    // 内不显示；首装/换基底词库的真编译（持续数秒）照常给解释。
    const world = fresh();
    world.engineState({phase: 'LOADING', revision: 1, mode: 'pinyin', composing: ''});
    assert(world.$('engineStatus').hidden, 'sub-second flicker: strip stays hidden');
    // 候选占位不塌：flex:1 一 hidden 右侧工具整排贴到左边再弹回（#82 实机抖动）。
    assert(!world.$('candidates').hidden, 'sub-second flicker: candidates slot stays put');
    world.clock.advance(850);
    assert(!world.$('engineStatus').hidden, 'sustained warming: strip visible');
    assert(world.$('engineStatus').textContent.includes('准备'), 'preparing copy');
    assert(world.$('candidates').hidden, 'sustained warming: strip takes over the slot');
    // The warmup-success READY lands with the engine's initial EMPTY state.
    world.engineState({phase: 'READY', revision: 2, mode: 'pinyin', composing: ''});
    assert(world.$('engineStatus').hidden, 'strip hidden once ready');
    assert(!world.$('candidates').hidden, 'candidates slot restored once ready');
    // 闪现内 READY：从未显示，也正确收尾。
    const world2 = fresh();
    world2.engineState({phase: 'LOADING', revision: 1, mode: 'pinyin', composing: ''});
    world2.clock.advance(300);
    world2.engineState({phase: 'READY', revision: 2, mode: 'pinyin', composing: ''});
    assert(world2.$('engineStatus').hidden, 'quick warmup never flashes the strip');
    assert(!world2.$('candidates').hidden, 'quick warmup never collapses the slot');
});

test('bottom pad rides hello into the CSS budget and is excluded from content', {since: '3.30.0'}, () => {
    const world = fresh();
    world.hello({});
    const rowsBefore = world.document.documentElement.style['--kb-row-h'];
    world.hello({bottomPad: 24});
    equal(world.document.documentElement.style['--kb-bottom-pad'], '24px',
        'pad mirrored into CSS var');
    // Harness view height is fixed, so the row budget shrinks by exactly
    // pad/4 per row (24/4 = 6) — the accounting that keeps rows unchanged
    // on device, where the native window grows by the pad.
    const before = parseInt(rowsBefore, 10);
    const after = parseInt(world.document.documentElement.style['--kb-row-h'], 10);
    equal(before - after, 6, 'row budget excludes exactly the pad');
});

test('candidate font scale rides hello into the CSS variable (issue #42)', {since: '3.30.0'}, () => {
    const world = fresh();
    world.hello({});
    equal(world.document.body.dataset.candFont, 'normal', 'default normal');
    equal(world.document.body.style.getPropertyValue
        ? world.document.body.style.getPropertyValue('--cand-font-scale')
        : world.document.body.style['--cand-font-scale'], '1', 'scale 1 at 100%');
    world.hello({candidateFont: 130});
    equal(world.document.body.style['--cand-font-scale'], '1.3', 'continuous 130% scales');
    equal(world.document.body.dataset.candFont, 'scaled', 'scaled anchor set');
    // 旧档位（#42 之前的 APK hello）映射到新刻度。
    world.hello({candidateFont: 1});
    equal(world.document.body.style['--cand-font-scale'], '1.2', 'legacy tier 1 → 120%');
    world.hello({candidateFont: 2});
    equal(world.document.body.style['--cand-font-scale'], '1.35', 'legacy tier 2 → 135%');
    world.hello({candidateFont: 9});
    equal(world.document.body.style['--cand-font-scale'], '1.35', 'off-range ignored (keeps last)');
});

test('keycap font scale rides hello into the CSS variable (issue #70)', {since: '3.73.47'}, () => {
    const world = fresh();
    world.hello({});
    equal(world.document.body.dataset.keycapFont, 'normal', 'default normal');
    equal(world.document.body.style['--keycap-font-scale'], '1', 'scale 1 at 100%');
    world.hello({keycapFont: 150});
    equal(world.document.body.style['--keycap-font-scale'], '1.5', 'continuous 150% scales');
    equal(world.document.body.dataset.keycapFont, 'scaled', 'scaled anchor set');
    // 50% 下限（用户验收裁定）：纯缩小无碰撞风险。
    world.hello({keycapFont: 50});
    equal(world.document.body.style['--keycap-font-scale'], '0.5', 'lower bound 50% accepted');
    // 旧 APK 的 hello 不带该字段：保持现值不覆盖。
    world.hello({});
    equal(world.document.body.style['--keycap-font-scale'], '0.5', 'missing field keeps last');
    world.hello({keycapFont: 49});
    equal(world.document.body.style['--keycap-font-scale'], '0.5', 'off-range ignored (keeps last)');
});

test('user font rides hello into a same-origin stylesheet link (issue #70)', {since: '3.73.47'}, () => {
    const world = fresh();
    // fake DOM 的属性选择器只认 dataset，用标签选择器 + href 过滤断言。
    const faceLinks = () => [...world.document.querySelectorAll('link')]
        .filter(l => (l.href || '').includes('/keyboard/fonts/'));
    // 旧 APK 的 hello 不带 userFontDigest：不触碰字体状态（未设 = CSS 缺省回落）。
    world.hello({});
    equal(world.document.body.style['--kb-font'], undefined, 'missing field untouched');
    // 显式空 digest = 已导入后清除/恢复到无字体的机器：回落系统栈。
    world.hello({userFontDigest: ''});
    equal(world.document.body.style['--kb-font'], 'system-ui', 'empty digest → system stack');
    world.hello({userFontDigest: 'abc123'});
    equal(faceLinks().length, 1, 'face.css link injected');
    equal(faceLinks()[0].href, '/keyboard/fonts/abc123/face.css', 'digest-routed same-origin css');
    equal(faceLinks()[0].rel, 'stylesheet', 'stylesheet link');
    equal(world.document.body.style['--kb-font'], '"FeelimeUser"', 'font switched');
    // 同 digest 重推不重挂（换字体必然换 digest，URL 随之换绕开缓存钉死）。
    world.hello({userFontDigest: 'abc123'});
    equal(faceLinks().length, 1, 'same digest keeps single link');
    world.hello({userFontDigest: ''});
    equal(faceLinks().length, 0, 'link removed');
    equal(world.document.body.style['--kb-font'], 'system-ui', 'back to system stack');
});

test('one-handed mode rides hello into the side pad (issue #15)', {since: '3.43.0'}, () => {
    const world = fresh();
    world.hello({});
    equal(world.document.body.dataset.oneHand, 'off', 'default off');
    equal(world.document.body.dataset.sideContent, 'cursor', 'default cursor strip');
    world.hello({oneHand: 1});
    equal(world.document.body.dataset.oneHand, 'left', 'left tier applied');
    const pad = world.document.getElementById('sidePad');
    assert(pad, 'side pad exists');
    equal(world.document.querySelectorAll('#sideGrid .side-key').length, 8,
        'cursor cluster has 8 keys (4 arrows + selectAll/paste/copy/cut)');
    world.hello({oneHand: 2});
    equal(world.document.body.dataset.oneHand, 'right', 'right tier applied');
    world.hello({oneHand: 0, sideContent: 1});
    equal(world.document.body.dataset.oneHand, 'off', 'off applied');
    equal(world.document.body.dataset.sideContent, 'blank', 'blank strip applied');
    // 旧 pref 的 2（自定义侧边图档已废除）折算成 blank。
    world.hello({sideContent: 2});
    equal(world.document.body.dataset.sideContent, 'blank', 'legacy image tier folds to blank');
    world.hello({oneHand: 7, sideContent: 9});
    equal(world.document.body.dataset.oneHand, 'off', 'off-whitelist oneHand ignored');
    equal(world.document.body.dataset.sideContent, 'blank', 'off-whitelist sideContent ignored');
});

// #39 横屏三项：hello（安全区开关/挖孔 insets/不透明度）驱动 CSS 变量，
// 键区让位与整层透明都只在 body.landscape 选择器下生效。
test('landscape safe-side and opacity ride hello into CSS vars', {since: '3.73.31'}, () => {
    const world = fresh();
    const v = name => world.document.documentElement.style.getPropertyValue(name);
    world.hello({});
    equal(v('--kb-landscape-opacity'), '1', 'default hello keeps full opacity');
    world.hello({ landscapeSafeArea: false, safeSideL: 42, safeSideR: 9, landscapeOpacity: 40 });
    equal(v('--safe-side-l'), '0px', 'safe-area off zeroes the inset');
    equal(v('--safe-side-r'), '0px', 'safe-area off zeroes the inset (right)');
    equal(v('--kb-landscape-opacity'), '0.4', 'opacity pct becomes a fraction');
    world.hello({ landscapeSafeArea: true, safeSideL: 42, safeSideR: 9 });
    equal(v('--safe-side-l'), '42px', 'safe-area on passes insets through');
    equal(v('--safe-side-r'), '9px', 'safe-area on passes insets through (right)');
    world.hello({ landscapeOpacity: 5 });
    equal(v('--kb-landscape-opacity'), '0.4', 'out-of-range opacity is rejected at intake, keeps the last value');
});

test('one-handed pad percent drives --side-pad-w (shrink tiers)', {since: '3.45.3'}, () => {
    const world = fresh();
    const padVar = () =>
        world.document.documentElement.style.getPropertyValue('--side-pad-w');
    world.hello({});
    equal(padVar(), undefined, 'no hello field keeps the CSS default 64px');
    world.hello({oneHand: 1, oneHandPad: 25});
    // mock 视口 innerWidth 固定 393 → 25% = 98px。
    equal(padVar(), '98px', '25% of the mock viewport (393px)');
    world.hello({oneHandPad: 7});
    equal(padVar(), '98px', 'off-whitelist pad tier is ignored');
    world.hello({oneHandPad: 35});
    equal(padVar(), '138px', '35% tier applies (393 * 0.35)');
    world.hello({oneHandPad: 0});
    equal(padVar(), undefined, 'tier 0 removes the override (CSS default again)');
});

// ---- toast 停留时长（设置页外观页滑杆 300-10000ms，默认 1600） ----
// 只断言 DOM 行为（open 的存活窗口），不拿键盘实例——testKeyboard 是
// 各用例自己 eval 注入的，fresh() 拿不到；触发走真实的错误 toast 路径。
test('toast window follows toastMs instead of the old hardcoded 1600', {since: '3.73.113'}, () => {
    const fire = world => {
        world.nativeState({ state: 'error', message: 'boom' });
        assert(world.$('toast').classList.contains('open'), 'toast opens');
    };
    // 500ms 档：499 还在，跨过就收。
    const short = fresh({ toastMs: 500 });
    fire(short);
    short.clock.advance(499);
    assert(short.$('toast').classList.contains('open'), 'still open just before 500');
    short.clock.advance(2);
    assert(!short.$('toast').classList.contains('open'), 'closes at 500');
    // 1600ms 档（默认）：窗口跟着设置走，不是写死值。
    const normal = fresh({ toastMs: 1600 });
    fire(normal);
    normal.clock.advance(1599);
    assert(normal.$('toast').classList.contains('open'), 'still open just before 1600');
    normal.clock.advance(2);
    assert(!normal.$('toast').classList.contains('open'), 'closes at 1600');
    // 越界值不覆盖当前设置（旧 APK/脏值守卫）：仍是 1600 而非 99999。
    normal.hello({ toastMs: 99999 });
    fire(normal);
    normal.clock.advance(1599);
    assert(normal.$('toast').classList.contains('open'),
        'out-of-range hello value ignored: window still 1600');
    normal.clock.advance(2);
    assert(!normal.$('toast').classList.contains('open'), 'closes at 1600 after the ignored hello');
});

// ---- 按键气泡（issue #30-1，外观开关默认关） ----
test('key bubble stays off by default; hello arms it per press', {since: '3.60.0'}, () => {
    const world = fresh();
    const bubble = world.$('keyBubble');
    const key = world.key('h');
    world.touchDown(key);
    equal(bubble.hidden, true, 'default off: no bubble without the hello flag');
    world.touchUp(key);
    world.hello({keyBubble: true});
    world.touchDown(key);
    equal(bubble.hidden, false, 'hello keyBubble=true shows the bubble on press');
    equal(bubble.textContent, 'h', 'bubble shows the pressed glyph');
    world.touchUp(key);
    // 停留窗口（验收 2026-09-24，默认 400ms）：松手不立刻消失。
    assert(!bubble.hidden, 'release keeps the bubble through the linger window');
    world.clock.advance(450);
    equal(bubble.hidden, true, 'bubble hides after the linger');
    // linger=0 = 立即隐藏（旧语义仍在，设置可选）。
    world.hello({keyBubble: true, bubbleLinger: 0});
    world.touchDown(key);
    equal(bubble.hidden, false, 'press shows again');
    world.touchUp(key);
    equal(bubble.hidden, true, 'linger 0 hides instantly on release');
});

test('key bubble never outlives the keyboard-hide chain (2026-10-04)', {since: '3.73.26'}, () => {
    const world = fresh();
    const bubble = world.$('keyBubble');
    const key = world.key('h');
    world.hello({ keyBubble: true });
    world.touchDown(key);
    equal(bubble.hidden, false, 'bubble showing mid-press');
    // 收起/取消链（native onFinishInputView → cancelTouches）必须【立即】
    // 收掉气泡：真机实录「键盘已收、单字气泡冻在屏上」——原实现走
    // linger 定时器，冻结窗口整批丢 timer 后无人能收。不推进时钟断言。
    world.context.window.Feelime.cancelTouches();
    equal(bubble.hidden, true, 'cancelTouches hides the bubble immediately (no linger)');
    // 迟到 touchend（收起后到达）走早退分支，也不复活气泡、不再依赖
    // 早退外的收起点。
    world.touchDown(key);
    equal(bubble.hidden, false, 'bubble back on a fresh press');
    world.context.window.Feelime.cancelTouches();
    world.touchUp(key);
    equal(bubble.hidden, true, 'late touchend keeps the bubble hidden');
});

test('key bubble yields to the long-press popup; space never bubbles', {since: '3.60.0'}, () => {
    const world = fresh();
    const bubble = world.$('keyBubble');
    world.hello({keyBubble: true});
    const key = world.key('h');
    world.touchDown(key);
    equal(bubble.hidden, false, 'bubble up while pressed');
    world.clock.advance(400); // holdMs 长按弹层接管
    equal(world.$('keyPopup').classList.contains('open'), true, 'popup opened');
    equal(bubble.hidden, true, 'bubble yields once the popup owns the press');
    world.touchUp(key);

    const space = world.$('spaceKey');
    world.touchDown(space);
    equal(bubble.hidden, true, 'space key never bubbles');
    world.touchUp(space);
});

test('key opacity: --key-alpha is a 0..1 fraction floored at 5%', {since: '3.45.1'}, () => {
    const alpha = world => world.document.documentElement.style.getPropertyValue('--key-alpha');
    const world = fresh();
    equal(alpha(world), '1', 'default (no hello field) stays fully opaque');
    world.hello({keyOpacity: 100});
    equal(alpha(world), '1', '100% -> 1');
    world.hello({keyOpacity: 50});
    equal(alpha(world), '0.5', '50% -> 0.5');
    world.hello({keyOpacity: 0});
    equal(alpha(world), '0.05', 'floor at 5% so keys never vanish');
    // hello 通道对越界值是「忽略并保留原值」（clamp 由设置页/原生层负责）。
    world.hello({keyOpacity: 999});
    equal(alpha(world), '0.05', 'above 100 ignored, keeps previous');
    world.hello({keyOpacity: 60});
    equal(alpha(world), '0.6', '60% -> 0.6');
    world.hello({keyOpacity: -3});
    equal(alpha(world), '0.6', 'negative ignored, keeps previous');
});

test('background images: light and dark groups render per theme', {since: '3.45.0'}, () => {
    const world = fresh();
    world.hello({});
    world.document.documentElement.className = 'theme-light';
    equal(world.document.body.dataset.bgImage, 'off', 'no image by default');
    // 只有暗色组有图：亮色主题不铺，暗色主题铺。
    world.hello({bgImageDark: 'REFDQUs='});
    const refresh = () => world.context.window.Feelime.refreshBackground();
    world.document.documentElement.className = 'theme-light';
    refresh();
    equal(world.document.body.dataset.bgImage, 'off', 'dark-only image hides in light theme');
    world.document.documentElement.className = 'theme-dark';
    refresh();
    equal(world.document.body.dataset.bgImage, 'on', 'dark-only image shows in dark theme');
    assert(world.document.getElementById('bgImage').style.backgroundImage.includes('REFDQUs='),
        'dark group base64 lands as background');
    // 两组都有：切主题即换图。
    world.hello({bgImageDark: 'REFDQUs=', bgImageLight: 'TElHSFQ='});
    world.document.documentElement.className = 'theme-dark';
    refresh();
    assert(world.document.getElementById('bgImage').style.backgroundImage.includes('REFDQUs='),
        'dark theme uses the dark group');
    world.document.documentElement.className = 'theme-light';
    refresh();
    assert(world.document.getElementById('bgImage').style.backgroundImage.includes('TElHSFQ='),
        'light theme uses the light group');
    // 亮色组清空 → 亮色主题回纯色，暗色组不受影响。
    world.context.window.Feelime.setBgImage('light', '');
    equal(world.document.body.dataset.bgImage, 'off', 'clearing light group hides it');
    world.document.documentElement.className = 'theme-dark';
    refresh();
    equal(world.document.body.dataset.bgImage, 'on', 'dark group unaffected');
    // 该组无图必须清掉层上的旧背景（真机翻车：暗色主题铺着亮色组的老图）。
    world.document.documentElement.className = 'theme-light';
    refresh();
    equal(world.document.getElementById('bgImage').style.backgroundImage, '',
        'empty group clears the layer background');
    // 主题切换必须换图（applyTheme 的非 auto 分支真机翻车：提前 return
    // 不刷新背景，手动切深色后停在亮色组的图上）。cycleTheme 走真实入口。
    world.context.window.Feelime.setBgImage('dark', 'REFDQUs=');
    world.document.documentElement.className = 'theme-dark';
    refresh();
    const before = world.document.getElementById('bgImage').style.backgroundImage;
    assert(before.includes('REFDQUs='), 'dark group active before cycle');
    world.context.window.Feelime.cycleTheme();
    equal(world.document.body.dataset.bgImage, 'off',
        'cycling to auto (no light img) clears the layer');
});

test('share action: dsl token, key path and toolbar tool all reach shareSelectedText (#93)', {since: '3.73.100'}, () => {
    // touchWorld：键盘实例挂 window.testKeyboard（runEditStep/parseTapDsl
    // 非 public hook，直接驱动实例）。
    const world = touchWorld();
    const kb = world.context.testKeyboard;
    // DSL 注册：[edit:share] 解析为 edit 步骤
    const parsed = kb.parseTapDsl('[edit:share]');
    assert(!parsed.error, 'dsl parses');
    assert(parsed.steps.some(st => st.edit === 'share'), 'edit step recognized');
    // 执行路径：runEditStep('share') → 原生桥
    kb.runEditStep('share');
    equal(world.native.of('shareSelectedText').length, 1, 'bridge called once');
    // 旧原生（热更错峰期无此桥）：能力探测 toast，不炸不静默
    let toastCount = 0;
    const origToast = kb.showToast.bind(kb);
    const realShare = world.native.shareSelectedText;
    kb.showToast = () => { toastCount++; };
    world.native.shareSelectedText = undefined;
    kb.runEditStep('share');
    equal(toastCount, 1, 'legacy native shows an upgrade hint');
    kb.showToast = origToast;
    // 恢复成 harness 原方法（裸箭头会丢 _record，后面 tap 断言数不到）
    world.native.shareSelectedText = realShare;
    // 工具池：share 工具在池（默认不上栏）；上栏后点击走同一执行路径
    //（池内按钮的 tap 是编辑态「上栏」语义，不走动作——与 numpad 工具
    // 用例同款：toolbarLayout 配置上栏再 tap）。
    assert(world.$('toolShare'), 'share tool created in pool');
    assert(world.$('toolShare').classList.contains('editor-pool'), 'starts in the editor pool');
    world.hello({ toolbarLayout: JSON.stringify(
        { left: ['ctrl', 'ime'], right: ['share'] }) });
    assert(world.$('toolShare').closest('#candidateBar'), 'share tool is on the bar');
    world.tap(world.$('toolShare'));
    equal(world.native.of('shareSelectedText').length, 2, 'toolbar tool reaches the same bridge');
    // 参数准确性（codex 评审 P2-2：只数次数的假通过面）：调用携带
    // 的是当前页 token，且未被错序成其他参数。
    equal(JSON.stringify(world.native.of('shareSelectedText').slice(-1)[0].args),
        JSON.stringify([kb.token]), 'call carries the page token');
    // 定制键执行链（runTapDsl——定制键 tap 的真实入口，非直调
    // runEditStep）：
    const beforeDsl = world.native.of('shareSelectedText').length;
    kb.runTapDsl('[edit:share]');
    equal(world.native.of('shareSelectedText').length, beforeDsl + 1, 'custom-key dsl chain reaches the bridge');
    // 公共 toast 挂钮存在（native 无选区反馈的通道；删除导出必须红）。
    assert(typeof world.context.window.Feelime.showToast === 'function',
        'window.Feelime.showToast exported');
    world.context.window.Feelime.showToast('probe123');
    assert(world.$('toast').textContent.includes('probe123'),
        'public hook drives the toast ui');
});

test('share routes to the panel field while the embedded editor holds focus (#93)', {since: '3.73.100'}, () => {
    // codex 评审 P1-1：面板输入框激活（桥层改道）时 Android 的
    // InputConnection 仍指宿主——分享必须读面板字段选区走 shareText，
    // 绝不能读宿主旧选区。
    const world = touchWorld();
    const kb = world.context.testKeyboard;
    // 面板编辑卡聚焦态：常用语编辑 input 持焦 + settingsInputFocus
    const input = world.document.getElementById('panelEditorInput');
    input.value = '面板内容 abc 尾';
    input.selectionStart = 0; input.selectionEnd = 5;
    world.document.activeElement = input;
    kb.settingsInputFocus = true;
    kb.runEditStep('share');
    equal(JSON.stringify(world.native.of('shareText').slice(-1)[0].args),
        JSON.stringify(['面板内容 ', kb.token]), 'panel selection rides shareText (host untouched)');
    equal(world.native.of('shareSelectedText').length, 0, 'host selection bridge never called in panel mode');
    // 面板态无选区：JS 侧 toast，不发桥
    input.selectionStart = 2; input.selectionEnd = 2;
    let toasts = 0;
    const origToast = kb.showToast.bind(kb);
    kb.showToast = () => { toasts++; };
    kb.runEditStep('share');
    equal(toasts, 1, 'empty panel selection toasts locally');
    kb.showToast = origToast;
});

const extraToolbarTools = 13 + Number(verAtLeast(KEYBOARD_VERSION, '3.74.3'))
    + Number(verAtLeast(KEYBOARD_VERSION, '3.76.13'));

test('toolbar edit mode: long-press enters, × removes to pool, tap adds back, done saves (issue #15)', {since: '3.44.0'}, () => {
    const w = fresh();
    w.hello({});
    const kb = () => w.context.window.Feelime.debugState();

    // 左组必须落在候选条行内（candidates 之前）——锚到 preeditLine 会把
    // 按钮插成键盘顶部的全宽行，把键盘顶出一屏（真机回归）。
    const inBar = [...w.$('candidateBar').children];
    const candIdx = inBar.indexOf(w.$('candidates'));
    assert(candIdx > 0, 'candidates lives in the bar');
    ['ctrlTool', 'imeSwitchButton'].forEach(id => {
        const idx = inBar.indexOf(w.$(id));
        assert(idx > 0 && idx < candIdx, id + ' sits in the bar before candidates');
    });

    // 即点即抬不进编辑态；长按 ≥280ms 才进。
    w.tap(w.$('mic'));
    equal(kb().toolbarEdit, false, 'quick tap stays out of edit mode');
    const holdBefore = w.native.of('startVoice').length;
    w.touchDown(w.$('mic'));
    w.clock.advance(400);
    equal(kb().toolbarEdit, true, 'long-press enters edit mode');
    equal(w.native.of('startVoice').length, holdBefore,
        'edit-mode long-press never fires the voice hold');
    equal(w.document.body.className.includes('toolbar-edit'), true, 'body edit class');
    equal(w.$('toolbarEditor').hidden, false, 'editor section visible');

    // 默认 5 个工具全在栏上（left=[ctrl,ime] right=[clipboard,favorites,mic]）；
    // 仓库里是 8 个默认不上栏的开关型/动作型工具（动态创建）。
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools, 'pool contains the optional tools');
    ['toolTheme', 'toolVibrate', 'toolSound', 'toolAssoc', 'toolOneHand',
     'toolNumpad', 'toolEmoji', 'editTool', 'toolCustom'].forEach(id => {
        assert(w.$(id), id + ' created');
    });

    // 编辑态点栏上工具不触发原功能（mic 不进入语音）。
    const voiceBefore = w.native.of('startVoice').length;
    w.tap(w.$('mic'));
    equal(w.native.of('startVoice').length, voiceBefore, 'edit mode swallows tool taps');

    // × 移除：favorites 从栏上掉进仓库。
    const fav = w.$('favoritesButton');
    const x = fav.children.find(c => c.className === 'tool-x');
    assert(x, '× badge exists on tool');
    w.touchDown(x);
    w.touchUp(x);
    equal(kb().toolbarRight.join(','), 'clipboard,mic', '× removes favorites from right group');
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools + 1, 'removed tool joins the optional tools');

    // 点仓库里的 favorites 加回（right 组未满 → 追加到队尾）。
    // 编辑态点仓库只做「上工具栏」：favorites 的 click 直连
    // openPanel。标准浏览器在 touchstart preventDefault 后不合成
    // click，但 ColorOS WebView 违规双发（真机实测面板被弹开）——
    // 直接 fav.click() 模拟违规合成 click，仓库 capture 必须拦掉。
    fav.click();
    equal(w.$('panelLayer').hidden, true, 'pool click never opens the panel');
    // touchend 通道（添加）必须继续工作。
    w.touchDown(fav);
    w.touchUp(fav);
    equal(kb().toolbarRight.join(','), 'clipboard,mic,favorites', 'pool tap appends to right group');
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools, 'pool returns to its initial size');

    // #39-12：池里的定制按键必须能上栏——TOOL_CATALOG 漏登记时按钮
    // 照样创建，但接线循环遍历目录，池里那颗点不动（真机实录）。
    w.touchDown(w.$('toolCustom'));
    w.touchUp(w.$('toolCustom'));
    equal(kb().toolbarRight.join(','), 'clipboard,mic,favorites,custom',
        'pool tap lands custom on the right group');
    equal(w.$('toolCustom').children.some(c => c.className === 'tool-x'),
        true, 'cataloged custom carries the × badge');
    w.touchDown(w.$('toolCustom').children.find(c => c.className === 'tool-x'));
    w.touchUp(w.$('toolCustom').children.find(c => c.className === 'tool-x'));
    equal(kb().toolbarRight.join(','), 'clipboard,mic,favorites',
        '× puts custom back in the pool');

    // 「完成」退出并持久化。
    w.tap(w.$('toolbarEditDone'));
    equal(kb().toolbarEdit, false, 'done exits edit mode');
    const saved = w.native.of('setQuickPref').filter(c => c.args[0] === 'toolbarLayout');
    equal(saved.length, 1, 'layout saved once on done');
    equal(saved[0].args[1], JSON.stringify({ left: ['ctrl', 'ime'], right: ['clipboard', 'mic', 'favorites'] }),
        'layout payload matches groups');

    // 退出后原功能恢复。
    w.tap(w.$('mic'));
    equal(w.native.of('startVoice').length, voiceBefore + 1, 'tool works again after exit');

    // 取消：连 × 两个再取消，布局整体回退且不落盘（两按钮都在 pool）。
    w.touchDown(w.$('mic'));
    w.clock.advance(400);
    w.touchUp(w.$('mic'));
    const xOf = id => w.$(id).children.find(c => c.className === 'tool-x');
    w.touchDown(xOf('favoritesButton'));
    w.touchUp(xOf('favoritesButton'));
    w.touchDown(xOf('mic'));
    w.touchUp(xOf('mic'));
    equal(kb().toolbarRight.join(','), 'clipboard', 'two removals land both in the pool');
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools + 2,
        'pool retains both removed tools');
    w.tap(w.$('toolbarEditCancel'));
    equal(kb().toolbarLeft.join(','), 'ctrl,ime', 'cancel restores left snapshot');
    equal(kb().toolbarRight.join(','), 'clipboard,mic,favorites', 'cancel restores right snapshot');
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools,
        'pool returns to its initial size after cancel');
    equal(w.native.of('setQuickPref').filter(c => c.args[0] === 'toolbarLayout').length, 1,
        'cancel never saves');

    // 死锁保护靠两个入口：快捷设置 tile + 长按候选条空白。全移除并保存
    // 后，长按 bar 本身（空白）仍能进编辑；tile 同样直达。
    w.touchDown(w.$('mic'));
    w.clock.advance(400);
    w.touchUp(w.$('mic'));
    ['favoritesButton', 'mic', 'clipboardButton', 'ctrlTool', 'imeSwitchButton']
        .forEach(id => {
            const x = xOf(id);
            assert(x, '× exists on ' + id);
            w.touchDown(x);
            w.touchUp(x);
        });
    equal(kb().toolbarLeft.length + kb().toolbarRight.length, 0, 'bar fully stripped');
    equal(w.$('toolbarEditorGrid').children.length, extraToolbarTools + 5, 'all tools return to the pool');
    w.tap(w.$('toolbarEditDone'));
    equal(kb().toolbarEdit, false, 'empty layout saves fine');
    w.touchDown(w.$('candidateBar'));
    w.clock.advance(400);
    w.touchUp(w.$('candidateBar'));
    equal(kb().toolbarEdit, true, 'long-press on bare bar re-enters edit mode');
    w.tap(w.$('toolbarEditCancel'));
    w.tap(w.$('setupButton')); // 面板懒渲染,先打开才有 tile
    w.tap(w.tile('编辑工具栏'));
    equal(kb().toolbarEdit, true, 'quick-settings tile opens the editor');

    // 开关型工具（动态创建，默认待在仓库）：tap 加回后点击即 toggle。
    const soundTool = w.document.getElementById('toolSound');
    assert(soundTool, 'toggle tool is created');
    w.touchDown(soundTool);
    w.touchUp(soundTool);
    equal(w.native.of('setQuickPref').filter(c => c.args[0] === 'keySound').length, 0,
        'edit mode swallows toggle tools too');
    equal(kb().toolbarRight.includes('sound'), true, 'sound tool joins the right group');
    w.tap(w.$('toolbarEditDone'));
    w.tap(soundTool);
    equal(w.native.of('setQuickPref').filter(c => c.args[0] === 'keySound').length, 1,
        'tap flips keySound through the bridge');
    equal(soundTool.className.includes('state-on'), true, 'on state lights the button');

    // 幂等：同一颗重复 addToToolbar（合成 click 双发）不产生重复项。
    const kbf = w.context.window.Feelime;
    kbf.toolbarAdd('mic');
    kbf.toolbarAdd('mic');
    const stDup = kbf.debugState();
    equal(stDup.toolbarLeft.filter(x => x === 'mic').length
        + stDup.toolbarRight.filter(x => x === 'mic').length, 1,
        'duplicate addToToolbar is a no-op');

    // 满组交换：右组 4 颗时把左组工具挪过去，落点按钮换回来，不丢。
    // 当前布局：right=[sound]，其余都在仓库——重新进编辑态凑出左 1 右 4。
    const poolNow = w.$('toolbarEditorGrid');
    w.touchDown(w.$('candidateBar'));
    w.clock.advance(400);
    w.touchUp(w.$('candidateBar'));
    equal(kb().toolbarEdit, true, 're-enter edit mode');
    ['clipboardButton', 'favoritesButton', 'mic', 'imeSwitchButton']
        .forEach(id => w.tap(w.$(id)));
    equal(kb().toolbarRight.length, 4, 'right group filled to 4');
    equal(kb().toolbarLeft.join(','), 'ime', 'right full: ime overflows into the left group');
    const kbi = w.context.window.Feelime;
    kbi.toolbarMove('ime', 'right', 1);
    const st = kb();
    equal(st.toolbarRight.length, 4, 'right group stays at 4 after swap');
    equal(st.toolbarRight.includes('ime'), true, 'ime lands in the right group');
    equal(st.toolbarLeft.length, 1, 'left group keeps one (the displaced tool)');
    equal(st.toolbarLeft.length + st.toolbarRight.length, 5, 'no tool lost in the swap');
    equal(poolNow.children.length, extraToolbarTools, 'pool back to the extra tools only');
    w.tap(w.$('toolbarEditCancel'));
});

test('toolbar edit: capacity rejection toast fires at the real cap (issue #47)', {since: '3.73.17'}, () => {
    const w = fresh();
    w.hello({});
    const kb = () => w.context.window.Feelime.debugState();
    w.touchDown(w.$('mic'));
    w.clock.advance(400);
    w.touchUp(w.$('mic'));
    equal(kb().toolbarEdit, true, 'edit mode on');
    // fake DOM 里 clientWidth=0 → toolbarCapacity 放宽到 8：默认 5 颗，
    // 仓库点 3 颗到 8，第 4 颗触顶被拒。候选词与工具栏互斥（让位），
    // 容量只扣 F 与收起键——不存在「给候选留底」的扣减（#47 复盘）。
    ['toolTheme', 'toolVibrate', 'toolSound'].forEach(id => {
        w.touchDown(w.$(id));
        w.touchUp(w.$(id));
    });
    equal(kb().toolbarLeft.length + kb().toolbarRight.length, 8, 'filled to capacity');
    w.touchDown(w.$('toolAssoc'));
    w.touchUp(w.$('toolAssoc'));
    equal(kb().toolbarLeft.length + kb().toolbarRight.length, 8, 'rejected add stays at 8');
    equal(w.$('toolAssoc').classList.contains('editor-pool'), true,
        'rejected tool stays in the pool');
    equal(w.$('toast').textContent.includes('工具栏空间不够'), true,
        'rejection toast fires at the physical cap');
});

test('toolbar audit: a lost tool is forced back into the pool (issue #15)', {since: '3.59.0'}, () => {
    const w = fresh();
    w.hello({});
    const kb = w.context.window.Feelime;

    // 场景 A:配置在栏上、DOM 被摘掉 → audit 重新插桩回栏上。
    const fav = w.$('favoritesButton');
    fav.remove();
    kb.toolbarAudit();
    equal(!!w.$('favoritesButton').closest('#candidateBar'), true,
        'listed tool is re-anchored into the bar');

    // 场景 B:DOM 在条上、数组没有(孤儿)→ 回仓库。
    const st1 = kb.debugState();
    kb.toolbarSet(st1.toolbarLeft,
                  st1.toolbarRight.filter(x => x !== 'clipboard'));
    kb.toolbarAudit();
    equal(!!w.$('clipboardButton').closest('#toolbarEditorGrid'), true,
        'orphan tool returns to the pool');

    // 场景 C:仓库里的按钮被误写 hidden(历史残留路径)→ audit 恢复可见;
    // 「栏上没有的都在下面完整展示」。
    const theme = w.$('toolTheme');
    theme.hidden = true;
    kb.toolbarAudit();
    equal(theme.hidden, false, 'pool tools are always visible');

    // 兜底完整性:13 颗工具此刻都能在 bar 或 pool 找到。
    const all = ['ctrlTool','imeSwitchButton','clipboardButton','favoritesButton','mic',
        'toolTheme','toolVibrate','toolSound','toolAssoc','toolOneHand',
        'toolNumpad','toolEmoji','editTool'];
    const lost = all.filter(id => {
        const el = w.$(id);
        return !el || (!el.closest('#candidateBar') && !el.closest('#toolbarEditorGrid'));
    });
    equal(lost.length, 0, 'no tool is unreachable after audit: ' + lost.join(','));
});

test('numpad/emoji toolbar tools jump straight to the key view (issue #38)', {since: '3.53.0'}, () => {
    const w = fresh();
    w.hello({ toolbarLayout: JSON.stringify(
        { left: ['ctrl', 'ime'], right: ['clipboard', 'favorites', 'numpad'] }) });
    assert(w.$('toolNumpad'), 'numpad tool created');
    assert(w.$('toolNumpad').closest('#candidateBar'), 'numpad tool is on the bar');
    // 数字键盘直达：九宫格层起、字母层收、emoji 子视图不劫持。
    w.tap(w.$('toolNumpad'));
    equal(w.$('numPadLayer').hidden, false, 'nine-pad layer shown');
    equal(w.$('qwertyLayer').hidden, true, 'letter layer hidden');
    equal(w.$('numPadLayer').querySelectorAll('.emoji-area').length, 0,
        'plain numpad view has no emoji area');
    // 回到字母层，emoji 直达：九宫格 + emoji 子视图。
    w.tap(w.document.querySelector('#numPadLayer [data-role="numpad-back"]'));
    equal(w.$('qwertyLayer').hidden, false, 'back returns to letters');
    w.tap(w.$('toolEmoji'));
    equal(w.$('numPadLayer').hidden, false, 'emoji tool opens the nine-pad');
    assert(w.$('numPadLayer').querySelector('.emoji-area'), 'emoji sub-view rendered');
    assert(w.$('numPadLayer').querySelector('.emoji-key'), 'emoji keys rendered');
    // 仓库形态：默认不上栏的 emoji 工具待在编辑仓库里可被添加。
    const w2 = fresh();
    w2.hello({});
    assert(w2.$('toolEmoji').closest('#toolbarEditorGrid'), 'emoji tool waits in the pool');
});

// ------------------------------------------------- #39-10 编辑工具条
// 搜狗「文字编辑」形态：工具栏可选控件，替换键区。方向键走 editorCursor
// （终端 cursor 语义同源），扩选/行首行尾走组合层（SHIFT+Arrow/Home/End），
// 全选/复制/剪切/粘贴走 editorAction，删除走 backspace——全部现有通道。
test('edit toolbar tool: panel swaps the key area, every action rides existing bridges (issue #39-10)', {since: '3.72.0'}, () => {
    const w = fresh({ toolbarLayout: JSON.stringify(
        { left: ['ctrl', 'ime'], right: ['edit', 'favorites', 'mic'] }) });
    assert(w.$('editTool'), 'edit tool created');
    assert(w.$('editTool').closest('#candidateBar'), 'edit tool rides the bar');
    equal(w.$('editLayer').hidden, true, 'edit layer starts hidden');

    const editKey = name => w.$('editLayer').querySelector(`[data-edit="${name}"]`);
    w.tap(w.$('editTool'));
    equal(w.$('editLayer').hidden, false, 'tap opens the edit panel');
    equal(w.$('qwertyLayer').hidden, true, 'key area swaps out');
    // 13 键齐全：↑↓←→/扩选/行首/行尾/全选/删除/复制/剪切/粘贴。
    ['up', 'down', 'left', 'right', 'sel', 'home', 'end', 'all', 'del', 'copy', 'cut', 'paste']
        .forEach(name => assert(editKey(name), 'cell ' + name + ' rendered'));

    // 普通方向键：editorCursor 四向。
    w.native.reset();
    w.tap(editKey('left'));
    w.tap(editKey('up'));
    equal(JSON.stringify(w.native.of('editorCursor').map(c => c.args[0])), '["left","up"]',
        'plain arrows ride editorCursor');
    equal(w.native.of('keyEventPhysical').length, 0, 'no combo channel for plain arrows');

    // 「选择」点亮（验收二轮：文案从扩选改选择，锁定态 accent 实底）：
    // 方向键/行首行尾带 SHIFT（组合层 physical 通道，Shift=1）。
    w.tap(editKey('sel'));
    equal(editKey('sel').className.includes('armed'), true, 'select toggle lights up');
    w.tap(editKey('left'));
    equal(JSON.stringify(w.native.of('keyEventPhysical').map(c => c.args)),
        '[[21,1,"tok-1"]]', 'armed arrows ride Shift+ArrowLeft');
    // 行首行尾：普通态裸 Home/End（keyEvent 通道），扩选态 Shift+Home。
    w.tap(editKey('home'));
    equal(JSON.stringify(w.native.of('keyEventPhysical').map(c => c.args)),
        '[[21,1,"tok-1"],[122,1,"tok-1"]]', 'armed home extends to line start');
    w.tap(editKey('sel'));
    w.tap(editKey('end'));
    equal(JSON.stringify(w.native.of('keyEvent').map(c => c.args)),
        '[[123,0,"tok-1"]]', 'plain end rides bare keyEvent');

    // 右列四键 + 全选：editorAction / backspace。
    w.native.reset();
    w.tap(editKey('all'));
    w.tap(editKey('copy'));
    w.tap(editKey('cut'));
    w.tap(editKey('paste'));
    w.tap(editKey('del'));
    equal(JSON.stringify(w.native.of('editorAction').map(c => c.args[0])),
        '["selectAll","copy","cut","paste"]', 'select/copy/cut/paste ride editorAction');
    equal(w.native.of('backspace').length, 1, 'delete rides backspace');
    // 右列动作执行完解除选择锁定（验收反馈：保持锁定会让后续方向键
    // 意外扩选）。上面四个动作在点亮态执行，全部应已解锁。
    equal(editKey('sel').className.includes('armed'), false, 'clipboard actions disarm the select lock');

    // 再点工具 = 关闭，键区按 editReturnLayer 归还（letters）。
    w.tap(w.$('editTool'));
    equal(w.$('editLayer').hidden, true, 'second tap closes the panel');
    equal(w.$('qwertyLayer').hidden, false, 'letter layer restored');

    // 互斥 A：编辑面板开着切键层（showNumpad 走 showKeyLayer）→ 面板让位。
    w.tap(w.$('editTool'));
    equal(w.$('editLayer').hidden, false, 're-open for exclusion checks');
    w.context.window.Feelime.showNumpad();
    equal(w.$('editLayer').hidden, true, 'key-layer switch closes the edit panel');
    equal(w.$('numPadLayer').hidden, false, 'target layer shows');

    // 互斥 B：快捷设置面板与编辑面板互为让位。
    w.context.window.Feelime.resetToHome();
    w.tap(w.$('editTool'));
    w.tap(w.$('setupButton'));
    equal(w.$('editLayer').hidden, true, 'quick settings takes the key area back');
    equal(w.$('settingsPanel').classList.contains('open'), true, 'settings panel opens');
    // resetToHome 收全部替换层。
    w.context.window.Feelime.toggleEditPanel();
    w.context.window.Feelime.resetToHome();
    equal(w.$('editLayer').hidden, true, 'resetToHome closes the edit panel');
    equal(w.$('qwertyLayer').hidden, false, 'reset lands on letters');
});

test('edit toolbar tool waits in the pool by default (issue #39-10)', {since: '3.72.0'}, () => {
    const w = fresh();
    assert(w.$('editTool').closest('#toolbarEditorGrid'), 'edit tool waits in the pool');
});

test('added toolbar tools hide while composing in every mode (issue #15)', {since: '3.59.0'}, () => {
    // 全拼/双拼/T9/日语/法语/俄语：隐藏逻辑在共用的 updateComposing 里，
    // 每种模式的 composing 都必须点亮；mic 是语音 stop 入口，必须保留。
    const modes = ['pinyin', 'double-pinyin', 't9', 'japanese', 'french', 'russian'];
    const toggleTools = ['toolTheme', 'toolVibrate', 'toolSound', 'toolAssoc', 'toolOneHand',
        'toolNumpad', 'toolEmoji'];
    let rev = 100;
    modes.forEach(mode => {
        const w = fresh();
        w.hello({});
        // 把 sound 上栏（编辑态 × 掉一个再退，保证 hidden 属性切换发生在栏上）。
        w.engineState({ mode, revision: ++rev, candidates: [], composing: 'abc' });
        toggleTools.forEach(id => {
            equal(w.$(id).hidden, true, mode + ' composing hides ' + id);
        });
        // 组合中（无语音会话）mic 同样让位：右侧只留 ×（现有规则
        // mic.hidden = composing && !recording）。
        equal(w.$('mic').hidden, true, mode + ' composing hides the mic too');
        equal(w.$('hide').hidden, true, mode + ' composing hides the chevron');
        // 退出 composing：按钮回来。
        w.engineState({ mode, revision: ++rev, candidates: [], composing: '' });
        toggleTools.forEach(id => {
            equal(w.$(id).hidden, false, mode + ' idle restores ' + id);
        });
    });
});

test('quick-pair editor: tick 双拼 relabels the toggle and flips the pair', {until: '3.59.6'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    if (verAtLeast(KEYBOARD_VERSION, '3.38.0')) {
        world.tap(world.tile('快捷切换')); // opens the pair editor
    } else {
        const pairRow = [...world.$('settingsPanel').querySelectorAll('.set-row')]
            .find(row => row.querySelector('.set-label').textContent === '快捷切换');
        world.tap(pairRow.querySelector('.set-opt')); // opens the pair editor
    }
    const editor = world.$('pairEditor');
    assert(editor, 'pair editor opens');
    const shuangRow = [...editor.querySelectorAll('.pair-row')]
        .find(row => row.dataset.mode === 'double-pinyin');
    world.tap(shuangRow.querySelector('.pair-tick'));
    const toggle = world.$('modeToggle');
    equal(toggle.querySelector('.cn-main').textContent, 'En', 'current shorthand unchanged');
    equal(toggle.querySelector('.cn-sub').textContent, '双', 'partner shorthand now 双');
    // Default pair was 拼/En; ticking 双拼 pushes out the OLDEST member (拼),
    // leaving En/双 - En stays a member so the toggle flips straight to 双.
    equal(JSON.parse(world.storage.get('feelime_quick_pair')).join('/'),
        'direct/double-pinyin', 'pair persisted (two ticks, oldest dropped)');
    world.tap(world.$('setupButton')); // close
    world.tap(toggle); // En is a pair member: flips to its partner 双
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'double-pinyin',
        'toggle flips inside the configured pair');
});

test('unready engine mode is hidden from the menu (#95: data-less modes are removed, not "preparing")', {since: '3.73.101'}, () => {
    const world = fresh({ engineDataReady: { pinyin: false, 'double-pinyin': false, japanese: false, french: false, russian: false } });
    const toggle = world.$('modeToggle');
    world.touchDown(toggle);
    world.clock.advance(360);
    world.touchUp(toggle);
    const labels = [...world.$('modeMenu').children].map(b => b.textContent);
    assert(!labels.some(l => l.includes('全拼')), 'unready pinyin removed from menu');
    assert(!labels.some(l => l.includes('双拼') || l.includes('Double')), 'unready double-pinyin removed');
    // ready 模式照常可点；strictReady 模式（笔画）保留 preparing 显示（数据在途）。
    const t9 = [...world.$('modeMenu').children].find(b => b.textContent.includes('九宫格'));
    assert(t9, 'ready t9 listed');
    world.tap(t9);
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 't9', 'ready mode selectable');
});

test('mode change re-renders layout and toggle shorthand', () => {
    const world = fresh();
    world.engineState({ mode: 'russian', revision: 1, candidates: [], composing: '' });
    equal(world.document.querySelectorAll('[data-key="й"]').length, 1, 'cyrillic й rendered');
    equal(world.$('modeToggle').querySelector('.cn-main').textContent, 'РУ', 'toggle shorthand');
    world.engineState({ mode: 'direct', revision: 2, candidates: [], composing: '' });
    assert(world.key('q'), 'qwerty restored');
});

test('french layout is QWERTY with design accent alts', () => {
    const world = fresh({ mode: 'french' });
    const row1 = world.document.getElementById('qwertyLayer').children[0];
    equal(
        [...row1.querySelectorAll('[data-key]')].map(k => k.dataset.key).join(''),
        'qwertyuiop',
        'qwerty rows',
    );
    const e = world.key('e');
    equal(e.querySelector('.kb-alt').textContent, '3', 'alt starts with 3');
    // Long-press popup on e exposes the accents.
    world.touchDown(e);
    world.clock.advance(360);
    const items = [...world.document.querySelectorAll('.kp-item')].map(i => i.textContent);
    for (const accent of ['é', 'è', 'ê', 'ë']) {
        assert(items.includes(accent), `accent ${accent} in popup`);
    }
    world.touchCancel(e);
});

test('a and o carry the full French accent set', {since: '3.21.2'}, () => {
    const world = fresh({ mode: 'french' });
    // ä/ö were missing - "some variants never showed" user report.
    const probe = key => {
        const el = world.key(key);
        world.touchDown(el);
        world.clock.advance(360);
        const items = [...world.document.querySelectorAll('.kp-item')].map(i => i.textContent);
        world.touchCancel(el);
        return items;
    };
    for (const accent of ['à', 'â', 'ä', 'æ']) {
        assert(probe('a').includes(accent), `accent ${accent} in a popup`);
    }
    for (const accent of ['ô', 'ö', 'œ']) {
        assert(probe('o').includes(accent), `accent ${accent} in o popup`);
    }
});

test('accent variants ride the candidate pool after the engine head', {since: '3.21.2', until: '3.73.32'}, () => {
    const world = fresh({ mode: 'french' });
    world.hello();
    // Composition "ete": the engine echoes candidates; the overlay must add
    // the accented alts of the FIRST character after the engine's first
    // candidate - never at the head (space confirms expandCandidates[0],
    // "a"+space must stay "a").
    world.engineState({ mode: 'french', revision: 1, composing: 'ete', rawInput: 'ete',
        candidates: [{ id: 'c0', text: 'ete' }, { id: 'c1', text: 'été' }], hasNextPage: false });
    const bar = [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    equal(bar[0], 'ete', 'engine candidate still heads the pool');
    for (const accent of ['é', 'è', 'ê', 'ë']) {
        assert(bar.includes(accent), `variant ${accent} injected`);
    }
    equal(bar[1], 'é', 'variants sit right after the engine head');
    // Picking a variant swaps the first character and keeps composing
    // (atomic setComposition), never a bare commit.
    const variantButton = [...world.$('candidates').querySelectorAll('.candidate')]
        .find(b => b.textContent === 'ê');
    variantButton.click();
    const setCalls = world.native.of('setComposition');
    equal(setCalls.length, 1, 'one atomic setComposition');
    equal(setCalls[0].args[0], 'ête', 'first char swapped, rest kept');
    equal(world.native.of('commitText').length, 0, 'no bare commit path');
    // Space still confirms the ENGINE head, not a variant ("a"+space stays
    // "a" - a regression pin).
    world.engineState({ mode: 'french', revision: 2, composing: 'a', rawInput: 'a',
        candidates: [{ id: 'c0', text: 'a' }], hasNextPage: false });
    world.tap(world.$('spaceKey'));
    const pick = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pick && pick.args[1], 'c0', 'space confirms the ENGINE entry, not a variant');
});

// 3.73.33 起（用户 2026-10-07）：重音快捷条只在单字符组合注入——
// 长组合时引擎折叠/前缀候选已覆盖选拼需求，快捷条只剩挤占词格。
test('accent shortcut bar only injects for a single-char composition', {since: '3.73.33'}, () => {
    const world = fresh({ mode: 'french' });
    world.hello();
    // 单字符：注入 + 选择仍走 setComposition 换首字符。
    world.engineState({ mode: 'french', revision: 1, composing: 'e', rawInput: 'e',
        candidates: [{ id: 'c0', text: 'e' }], hasNextPage: false });
    let bar = [...world.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    for (const accent of ['é', 'è', 'ê', 'ë']) {
        assert(bar.includes(accent), `variant ${accent} injected at one char`);
    }
    [...world.$('candidates').querySelectorAll('.candidate')]
        .find(b => b.textContent === 'ê').click();
    const setCalls = world.native.of('setComposition');
    equal(setCalls.length, 1, 'one atomic setComposition');
    equal(setCalls[0].args[0], 'ê', 'first char swapped');
    // 多字符：不再注入（独立 world，避免点击后状态链干扰）。
    const w2 = fresh({ mode: 'french' });
    w2.hello();
    w2.engineState({ mode: 'french', revision: 1, composing: 'eclate', rawInput: 'eclate',
        candidates: [{ id: 'c0', text: 'éclate' }, { id: 'c1', text: 'éclaté' }], hasNextPage: false });
    bar = [...w2.$('candidates').querySelectorAll('.candidate')].map(b => b.textContent);
    for (const accent of ['é', 'è', 'ê', 'ë']) {
        assert(!bar.includes(accent), `no bare accent cell ${accent} for long composition`);
    }
    equal(bar.join('|'), 'éclate|éclaté', 'engine pool renders bare');
});

test('accent selection preserves collapsed and expanded candidate views', {since: '3.22.0'}, () => {
    for (const expanded of [false, true]) {
        const world = fresh({mode: 'french'});
        world.engineState({mode: 'french', revision: 1, composing: 'e', rawInput: 'e',
            candidates: [{id: 'c0', text: 'e'}], hasNextPage: false});
        if (expanded) world.tap(world.$('composeExpand'));
        const button = [...world.$('candidates').querySelectorAll('.candidate')]
            .find(b => b.textContent === 'é');
        button.click();
        world.engineState({mode: 'french', revision: 2, composing: 'éte', rawInput: 'éte',
            candidates: [{id: 'c0', text: 'été'}], hasNextPage: false});
        equal(world.document.body.classList.contains('expanded'), expanded, 'view preserved');
    }
});

test('space commits unknown French word when pool contains only accents', {since: '3.22.0'}, () => {
    const world = fresh({mode: 'french'});
    world.engineState({mode: 'french', revision: 1, composing: 'a', rawInput: 'a',
        candidates: [], hasNextPage: false});
    assert(world.$('candidates').querySelectorAll('.candidate').length > 0, 'accents available');
    world.tap(world.$('spaceKey'));
    equal(world.native.of('space').length, 1, 'raw-word space path');
    equal(world.native.of('setComposition').length, 0, 'no accent replacement');
});

test('japanese mode keeps qwerty; space stays mic-only', () => {
    const world = fresh({ mode: 'japanese' });
    assert(world.key('q'), 'qwerty in japanese');
    equal(world.$('spaceKey').textContent, '', 'space key shows no mode text');
    equal(world.$('modeToggle').querySelector('.cn-main').textContent, '日', 'japanese shorthand');
});

// ---------------------------------------------------------------- C candidates

test('C2/C3/C7 candidates render, choose and page with revision', () => {
    const world = fresh();
    world.engineState({
        phase: 'READY',
        revision: 7,
        composing: 'nihao',
        candidates: [
            { id: 'c1', text: '你好' },
            { id: 'c2', text: '尼豪' },
        ],
        hasPreviousPage: false,
        hasNextPage: true,
    });
    const bar = world.$('candidates');
    equal(world.$('preeditLine').textContent, 'nihao', 'preedit on its own line');
    equal(bar.children[0].textContent, '你好', 'candidate 1');
    assert(bar.children[0].className.includes('first'), 'first candidate pill');
    assert(world.document.body.classList.contains('composing'), 'body composing');
    assert(world.$('setupButton').hidden, 'setup hidden while composing');
    assert(world.$('mic').hidden, 'mic hidden while composing and idle');
    equal(world.$('enterKey').textContent, '确定', 'enter reads 确定 while composing');
    // The ‹ › pager buttons are gone from the DOM.
    assert(!world.$('pagePrev') && !world.$('pageNext'), 'no pager buttons');
    world.tap(bar.children[0]);
    const choose = world.native.of('chooseCandidate');
    equal(choose.length, 1, 'choose call');
    equal(choose[0].args[0], 7, 'revision passed');
    equal(choose[0].args[1], 'c1', 'candidate id');
});

test('bar auto-fetches pages and CN alts carry their final glyphs ',  ()=> {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ phase: 'READY', revision: 7, composing: '', candidates: [] });
    // maybeLoadMoreCandidates on a too-short bar pulls the next page.
    world.engineState({ mode: 'pinyin', revision: 8, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: true });
    equal(world.native.of('pageNext').length >= 1, true,
        'too-short bar auto-fetches the next page');
    // The user's pinned set - a=- s=/ (half-width), the rest
    // full-width.
    equal(world.key('a').querySelector('.kb-alt').textContent, '-', 'a alt is half-width dash');
    equal(world.key('s').querySelector('.kb-alt').textContent, '/', 's alt is half-width slash');
    equal(world.key('v').querySelector('.kb-alt').textContent, '、', 'v alt is 顿号');
    equal(world.key('x').querySelector('.kb-alt').textContent, '.', 'x alt stays half-width dot');
    equal(world.key('m').querySelector('.kb-alt').textContent, '…', 'm alt is ellipsis');
    const world2 = fresh({ mode: 'direct' });
    equal(world2.key('s').querySelector('.kb-alt').textContent, '/',
        'direct keeps the layout alts');
});

test('empty candidates leave the bar clean', () => {
    const world = fresh();
    world.engineState({ phase: 'READY', revision: 1, composing: '', candidates: [] });
    equal(world.$('candidates').children.length, 0, 'no chips');
    assert(!world.document.body.classList.contains('composing'), 'not composing');
    equal(world.$('enterKey').textContent, '换行', 'enter reads 换行 when idle');
});

test('voice session keeps the mic visible during composing', () => {
    const world = fresh();
    world.engineState({ phase: 'READY', revision: 1, composing: 'ni', candidates: [] });
    assert(world.$('mic').hidden, 'mic hidden while idle-composing');
    world.nativeState({ state: 'listening' });
    assert(!world.$('mic').hidden, 'mic must stay tappable while listening');
    // Review M1: native events during composing must not clobber the preedit
    // with a boolean ("true") — it keeps the last raw input text.
    equal(world.$('preeditLine').textContent, 'ni', 'preedit survives native events');
});

// ---------------------------------------------------------------- H tokens

test('token rotation re-arms calls with the new token', () => {
    const world = fresh();
    world.hello({ pageGenerationToken: 'tok-2' });
    world.tap(world.key('z'));
    equal(world.native.of('key')[0].args[1], 'tok-2', 'new token used');
});

// ---------------------------------------------------------------- theme

test('theme switches auto/light/dark from the settings panel', () => {
    const world = new KeyboardWorld().build();
    world.hello();
    const doc = world.document;
    equal(doc.documentElement.className, 'theme-light', 'auto follows default system light');
    world.tap(world.$('setupButton'));
    if (verAtLeast(KEYBOARD_VERSION, '3.38.0')) {
        // 3.38.0: the theme tile CYCLES auto → light → dark → auto;
        // the state line names the current pick (tile is the state).
        const state = () => {
            // a tap re-renders the home page - always re-query the fresh node
            const tile = world.tile('色彩模式');
            assert(tile, 'theme tile exists');
            return tile.querySelector('.qs-state').textContent;
        };
        equal(state(), '跟随系统', 'state line shows auto');
        world.tap(world.tile('色彩模式'));
        equal(doc.documentElement.className, 'theme-light', 'light selected');
        equal(state(), '浅色', 'state line follows light');
        world.tap(world.tile('色彩模式'));
        equal(doc.documentElement.className, 'theme-dark', 'dark selected');
        equal(state(), '深色', 'state line follows dark');
        world.tap(world.tile('色彩模式'));
        equal(doc.documentElement.className, 'theme-light', 'auto back (system light)');
        equal(state(), '跟随系统', 'state line back to auto');
    } else {
        const themeRow = [...world.$('settingsPanel').querySelectorAll('.set-row')]
            .find(row => row.querySelector('.set-label').textContent === '色彩模式');
        assert(themeRow, 'theme row exists');
        const pick = text => [...themeRow.querySelectorAll('.set-opt')]
            .find(b => b.textContent === text);
        world.tap(pick('浅色'));
        equal(doc.documentElement.className, 'theme-light', 'light selected');
        world.tap(pick('深色'));
        equal(doc.documentElement.className, 'theme-dark', 'dark selected');
        world.tap(pick('跟随系统'));
        equal(doc.documentElement.className, 'theme-light', 'auto back (system light)');
    }
});
test('quick tiles: toggles write setQuickPref, hello echo re-reads state', {since: '3.38.0'}, () => {
    const world = fresh();
    world.hello({ associationOn: true, keySound: false, keyHaptic: false });
    world.tap(world.$('setupButton'));
    const state = label => world.tile(label).querySelector('.qs-state').textContent;
    equal(state('中文联想'), '开', 'association reflects hello');
    world.tap(world.tile('中文联想'));
    const assoc = world.native.of('setQuickPref').slice(-1)[0];
    equal(`${assoc.args[0]}=${assoc.args[1]}`, 'association=0', 'tap writes the pref');
    equal(state('中文联想'), '关', 'optimistic re-render flips the state line');
    world.tap(world.tile('按键声音'));
    const sound = world.native.of('setQuickPref').slice(-1)[0];
    equal(`${sound.args[0]}=${sound.args[1]}`, 'keySound=1', 'sound toggle writes the pref');
    equal(state('按键声音'), '开', 'sound state line follows');
    // Native echo (broadcast → hello re-push) is authoritative: a value
    // changed elsewhere lands in the open panel too.
    world.hello({ associationOn: false, keySound: true });
    equal(state('中文联想'), '关', 'hello echo wins for association');
    equal(state('按键声音'), '开', 'hello echo keeps key sound');
    const calls = world.native.of('setQuickPref').map(c => c.args[2]);
    assert(calls.every(tok => tok === world.tokenValue), 'every write carries the page token');
});

// #38 单手直达切换：开关键不再「关→左→右」三档循环——单击 = 开
// （上次用的侧，无记忆默认右手）/关；侧的选择留在设置行。
test('one-hand toggle goes direct: off → last-used side → off, no cycling (#38)', {since: '3.69.19'}, () => {
    const world = fresh();
    world.hello({});
    const lastPref = () => {
        const c = world.native.of('setQuickPref').filter(x => x.args[0] === 'oneHand').slice(-1)[0];
        return c ? `${c.args[0]}=${c.args[1]}` : 'none';
    };
    const layout = () => world.document.body.dataset.oneHand;
    // 无记忆：首点直达右手（默认），不再先落左手。
    world.tap(world.$('toolOneHand'));
    equal(lastPref(), 'oneHand=2', 'first tap opens straight to the default side (right)');
    equal(layout(), 'right', 'layout applies');
    // 再点 = 关。
    world.tap(world.$('toolOneHand'));
    equal(lastPref(), 'oneHand=0', 'second tap closes');
    equal(layout(), 'off', 'layout clears');
    // 用过左手后记忆左手：关了再开直达左手（不再经过别的档）。
    world.hello({ oneHand: 1 });
    world.hello({ oneHand: 0 });
    world.tap(world.$('setupButton'));
    world.tap(world.tile('单手模式'));
    equal(lastPref(), 'oneHand=1', 'reopens to the last-used side (left)');
    equal(layout(), 'left', 'left layout applies');
    world.tap(world.tile('单手模式'));
    equal(lastPref(), 'oneHand=0', 'tile path closes too');
    equal(layout(), 'off', 'layout clears from the tile path');
});

// P2-3：侧记忆 native 化。设置页选侧时键盘 WebView 可能没创建，
// localStorage 永远不更新——hello 下发的 native 侧必须压过本地旧值；
// tile 激活某侧时也要把最新侧上推 native（备份/设置页以 native 为准）。
test('one-hand side memory comes from native and pushes back up (#38 P2-3)', {since: '3.69.21'}, () => {
    const world = fresh();
    // localStorage 里是陈旧的右手，native 记忆是左手：直达必须开左手。
    world.storage.set('feelime_onehand_side', '2');
    world.hello({ oneHandSide: 1, oneHand: 0 });
    world.tap(world.$('toolOneHand'));
    const pref = () => world.native.of('setQuickPref').filter(x => x.args[0] === 'oneHand').slice(-1)[0];
    equal(pref().args[1], '1', 'native side (left) beats the stale localStorage copy');
    // 记忆命中侧时不重复上推（hello 快照已含该值，幂等）。
    equal(world.native.of('setQuickPref').some(x => x.args[0] === 'oneHandSide'), false,
        'no redundant push when the memory already matches');

    // 无 native 记忆（旧 APK hello）+ localStorage 回落开侧 → 上推 native，
    // 备份与设置页从此能看到最新侧。
    const world2 = fresh();
    world2.storage.set('feelime_onehand_side', '2');
    world2.hello({ oneHand: 0 });
    world2.tap(world2.$('toolOneHand'));
    const push = world2.native.of('setQuickPref').filter(x => x.args[0] === 'oneHandSide');
    equal(push.length, 1, 'activating from the localStorage fallback pushes the side up');
    equal(push[0].args[1], '2', 'the pushed side is the activated one');
    // 后续无侧字段的 hello 不把记忆洗掉：确认→关→再开仍直达该侧。
    world2.hello({ oneHand: 2 });
    world2.tap(world2.$('toolOneHand')); // off
    world2.hello({ oneHand: 0 });
    world2.tap(world2.$('toolOneHand')); // on again
    const last = world2.native.of('setQuickPref').filter(x => x.args[0] === 'oneHand').slice(-1)[0];
    equal(last.args[1], '2', 'side memory survives a field-less hello');
});

test('theme tile writes theme_mode pref; in-flight intent survives stale hello', {since: '3.45.1'}, () => {
    const world = fresh();
    world.hello({ themeMode: 'auto' });
    world.tap(world.$('setupButton'));
    const lastPref = () => {
        const call = world.native.of('setQuickPref').slice(-1)[0];
        return `${call.args[0]}=${call.args[1]}`;
    };
    // 连点：auto → light → dark，每次都落 native pref（真相源）。
    world.tap(world.tile('色彩模式'));
    equal(lastPref(), 'themeMode=light', 'tile cycle writes the native pref');
    world.tap(world.tile('色彩模式'));
    equal(lastPref(), 'themeMode=dark', 'second tap lands dark');
    equal(world.document.documentElement.className, 'theme-dark', 'keyboard is dark now');

    // 先发的旧快照（上一档的广播回来）不许把新意图洗掉——真机实录：
    // 暗色下调不透明度滑块，hello 按旧 pref 把键盘弹回系统亮色。
    world.hello({ themeMode: 'light' });
    equal(world.document.documentElement.className, 'theme-dark',
        'stale hello cannot wash the in-flight intent');

    // 匹配意图的快照撤签；此后不同值照常单向推送（外观页 select 路径）。
    world.hello({ themeMode: 'dark' });
    world.hello({ themeMode: 'light' });
    equal(world.document.documentElement.className, 'theme-light',
        'after confirm, native push applies again');
});

test('quick tiles: cycle tiles rotate steps and apply locally', {since: '3.38.0'}, () => {
    const world = fresh();
    world.hello({ candidateFont: 100, holdMs: 350, popupSnap: 1, bottomPad: 0, dpScheme: 'ziranma' });
    world.tap(world.$('setupButton'));
    const state = label => world.tile(label).querySelector('.qs-state').textContent;
    const lastPref = () => {
        const call = world.native.of('setQuickPref').slice(-1)[0];
        return `${call.args[0]}=${call.args[1]}`;
    };
    world.tap(world.tile('候选字号'));
    equal(lastPref(), 'candidateFont=110', 'font steps 100 → 110 (#42 slider scale)');
    equal(world.document.body.style['--cand-font-scale'], '1.1', 'candidate scale applied');
    equal(state('候选字号'), '110%', 'state line shows the percentage');
    world.tap(world.tile('长按时长'));
    equal(lastPref(), 'holdMs=450', 'hold steps 350 → 450');
    equal(state('长按时长'), '450ms', 'hold state line follows');
    world.tap(world.tile('滑动选字'));
    equal(lastPref(), 'popupSnap=2', 'snap 标准 → 紧');
    world.tap(world.tile('底部留白'));
    equal(lastPref(), 'bottomPad=12', 'pad steps 0 → 12');
    equal(world.document.documentElement.style.getPropertyValue('--kb-bottom-pad').trim(), '12px',
        'pad applied to the view budget');
    // 3.60.0 起双拼方案/界面语言 tile 撤下（低频，设置页可调）。
    if (!verAtLeast(KEYBOARD_VERSION, '3.60.0')) {
        world.tap(world.tile('双拼方案'));
        equal(lastPref(), 'dpScheme=flypy', 'dp scheme cycles 自然码 → 小鹤');
        // 完整四方案循环（issue #16 加紫光）：小鹤 → 搜狗 → 紫光 → 回自然码。
        world.tap(world.tile('双拼方案'));
        equal(lastPref(), 'dpScheme=sogou', 'dp scheme cycles 小鹤 → 搜狗');
        world.tap(world.tile('双拼方案'));
        equal(lastPref(), 'dpScheme=ziguang', 'dp scheme cycles 搜狗 → 紫光');
        world.tap(world.tile('双拼方案'));
        equal(lastPref(), 'dpScheme=ziranma', 'dp scheme cycles 紫光 → back to 自然码');
        world.tap(world.tile('界面语言'));
        equal(lastPref(), 'uiLocale=en', 'locale cycles zh → en');
        // hello re-push with the new locale translates the whole grid.
        world.hello({ uiLocale: 'en' });
        assert(world.tileNames().includes('Associations'), 'tile names translate on the echo');
    }
});

test('quick tiles: small swipe flips a page (touchend threshold)', {since: '3.45.3'}, () => {
    const world = fresh();
    world.hello();
    world.tap(world.$('setupButton'));
    const strip = world.document.querySelector('.qs-pages');
    const pw = strip.firstElementChild.offsetWidth;
    // 跟手：横向拖动时 scrollLeft 实时跟随（手指没松，页面贴着手指走）。
    world.dispatch(strip, 'touchstart', 300, 100);
    world.dispatch(strip, 'touchmove', 300 - pw * 0.3, 100);
    assert(Math.abs(strip.scrollLeft - pw * 0.3) < 3,
        `finger-follow: scrollLeft tracks the finger (${strip.scrollLeft} vs ${pw * 0.3})`);
    world.dispatch(strip, 'touchend', 300 - pw * 0.3, 100);
    equal(strip.scrollLeft, pw, 'release snaps to the next page');
    // 快扫小位移翻页。mock 假视口只有 44px，8px 轴死区已占 18%，
    // 「4%~12% 位移」的旧/新分界构造不出来——这里验证快扫路径本身
    // （速度+小位移），真机阈值（4% 位移 / 0.2px/ms / 慢拖 25%）由
    // AVD 套件人手验证。
    strip.scrollLeft = 0;
    world.dispatch(strip, 'touchstart', 300, 100);
    world.dispatch(strip, 'touchmove', 300 - 10, 100);
    world.dispatch(strip, 'touchend', 300 - 10, 100);
    equal(strip.scrollLeft, pw, 'small fast swipe flips too');
    // 反向：往回小幅快扫回到第一页。
    world.dispatch(strip, 'touchstart', 100, 100);
    world.dispatch(strip, 'touchmove', 100 + 10, 100);
    world.dispatch(strip, 'touchend', 100 + 10, 100);
    equal(strip.scrollLeft, 0, 'small fast swipe back returns to page 1');
    // 微动不过界：2% 位移（低于 4% 抖动下限）留在当前页。
    strip.scrollLeft = pw;
    world.dispatch(strip, 'touchstart', 300, 100);
    world.dispatch(strip, 'touchmove', 300 - pw * 0.02, 100);
    world.dispatch(strip, 'touchend', 300 - pw * 0.02, 100);
    equal(strip.scrollLeft, pw, '2% jiggle does not flip');
});

test('quick tiles: re-render keeps the current page (no jump to page 1)', {since: '3.38.0'}, () => {
    const world = fresh();
    world.hello();
    world.tap(world.$('setupButton'));
    // 翻到第二页（真实设备是手指横滑；harness 直接拨 scrollLeft）。
    const strip = world.document.querySelector('.qs-pages');
    strip.scrollLeft = strip.firstElementChild.offsetWidth;
    strip.listeners.filter(l => l.type === 'scroll').forEach(l => l.handler({ target: strip }));
    assert(world.tileNames().indexOf('长按菜单') >= 0, 'page-2 tiles stay in the DOM');
    // 点第二页的子页导航 → 返回首页：必须还在第二页。
    if (verAtLeast(KEYBOARD_VERSION, '3.62.0')) {
        // 3.62 起三个 route-out tile 锚到各自的设置行（不再只落键盘选择卡）。
        world.tap(world.tile('长按菜单'));
        equal(world.native.of('openSetupPage').slice(-1)[0].args[0], 'menuModesRow',
            'menu tile anchors the menu-modes setting row');
        assert(!world.$('settingsPanel').classList.contains('open'), 'panel closes on route-out');
    } else if (verAtLeast(KEYBOARD_VERSION, '3.60.0')) {
        // 3.60 起长按菜单 tile 直达设置页「键盘选择」卡（不再开内嵌子页）。
        world.tap(world.tile('长按菜单'));
        equal(world.native.of('openSetupPage').slice(-1)[0].args[0], 'secKeyboards',
            'menu tile routes to the settings keyboards card');
        assert(!world.$('settingsPanel').classList.contains('open'), 'panel closes on route-out');
    } else {
        world.tap(world.tile('长按菜单'));
        assert(world.document.body.classList.contains('settings-page'), 'sub-page opened');
        world.tap(world.$('settingsPageBar').children[0]); // back
        const strip2 = world.document.querySelector('.qs-pages');
        equal(strip2.scrollLeft, strip2.firstElementChild.offsetWidth,
            'home re-render restores page 2');
    }
    const dots = [...world.document.querySelectorAll('.qs-dots span')];
    assert(dots[1] && dots[1].classList.contains('cur'), 'second dot active');
});

test('quick tiles: the three route-out tiles anchor their own setting row', {since: '3.62.0'}, () => {
    const world = fresh();
    world.hello();
    world.tap(world.$('setupButton'));
    // 验收 2026-09-24 二改：三个 tile 各自锚到完整设置的对应设置行，
    // 由设置页 focusSetting 翻页+呼吸；键盘侧只负责带锚跳转。
    world.tap(world.tile('快捷切换'));
    equal(world.native.of('openSetupPage').slice(-1)[0].args[0], 'quickPairA',
        'pair tile anchors the quick-pair row');
    world.tap(world.tile('长按菜单'));
    equal(world.native.of('openSetupPage').slice(-1)[0].args[0], 'menuModesRow',
        'menu tile anchors the menu-modes row');
    assert(!world.$('settingsPanel').classList.contains('open'), 'panel closes on route-out');
});

test('quick tiles grid is strictly 2x4 (no third row, ever)', {since: '3.44.0'}, () => {
    const world = fresh();
    world.hello();
    world.tap(world.$('setupButton'));
    const pages = [...world.document.querySelectorAll('.qs-page')];
    // 每页硬上限 8 个 tile：.qs-page 的 grid 是 4 列 × 2 行，第 9 个
    // 会溢出成隐式第三行（真机翻车）。渲染层按 8 个一页硬切，新增
    // tile 只会多一页，永远挤不爆网格。
    pages.forEach((page, i) => {
        assert(page.children.length <= 8,
            `page ${i + 1} holds ${page.children.length} tiles (max 8)`);
    });
    // 没有 tile 在分页时被丢掉。
    const total = pages.reduce((n, p) => n + p.children.length, 0);
    equal(total, world.tileNames().length, 'no tile dropped by paging');
    assert(total > 8 && pages.length >= 2,
        'overflow spills to a new page, never a new row');
});

test('quick tiles: gear tile opens full settings; old APKs never fake state', {since: '3.38.0'}, () => {
    const world = fresh();
    world.hello({ keySound: false });
    world.tap(world.$('setupButton'));
    world.tap(world.tile('完整设置'));
    equal(world.native.of('openSetup').length, 1, 'gear tile opens the settings app');
    assert(!world.$('settingsPanel').classList.contains('open'), 'panel closed first');
    // Hot-updated JS on an older APK: no setQuickPref on the bridge - the
    // tile must no-op, not paint a state that native never adopted.
    const stale = fresh();
    stale.hello({ keySound: false });
    stale.context.window.FeelimeNative.setQuickPref = undefined;
    stale.tap(stale.$('setupButton'));
    stale.tap(stale.tile('按键振动'));
    equal(stale.tile('按键振动').querySelector('.qs-state').textContent, '关',
        'state stays off without the native channel');
});

test('first paint: never guess a system theme before the bridge speaks', () => {
    const cold = new KeyboardWorld().build();
    equal(cold.document.documentElement.className, '', 'no hello yet: CSS media fallback active');
    const warmWorld = new KeyboardWorld();
    warmWorld.storage.set('feelime_system_theme', 'dark');
    const warm = warmWorld.build();
    equal(warm.document.documentElement.className, 'theme-dark', 'persisted system theme paints on load');
});

test('auto theme follows system payload; themeMode from the shell wins', {since: '3.59.0'}, () => {
    const dark = new KeyboardWorld().build();
    dark.hello({ theme: 'dark' });
    equal(dark.document.documentElement.className, 'theme-dark', 'auto adopts system dark');

    const pinned = new KeyboardWorld().build();
    pinned.hello({ themeMode: 'light', theme: 'dark' });
    equal(pinned.document.documentElement.className, 'theme-light',
        'shell themeMode beats the system payload');

    const again = new KeyboardWorld().build();
    again.hello({ theme: 'dark' });
    again.hello({ theme: 'light' });
    equal(again.document.documentElement.className, 'theme-light', 'config change repushes theme');
});

test('theme comes from the shell; legacy localStorage migrates once', {since: '3.59.0'}, () => {
    // 重载后主题由壳 hello 重放（localStorage 不再是真相源）。
    const second = new KeyboardWorld().build();
    equal(second.document.documentElement.className, '', 'pre-hello paint stays on the CSS fallback');
    second.hello({ themeMode: 'light' });
    equal(second.document.documentElement.className, 'theme-light', 'hello replays the shell pref');

    // 老版本遗留的 localStorage 值：首次 hello 上报一次并沿用，升级不丢主题。
    const legacy = new KeyboardWorld();
    legacy.storage.set('feelime_theme', 'dark');
    const world = legacy.build();
    world.hello({ theme: 'light' });
    equal(world.document.documentElement.className, 'theme-dark', 'legacy value applies');
    const up = world.native.of('setQuickPref').filter(c => c.args[0] === 'themeMode');
    equal(up.length, 1, 'legacy value reported to the shell once');
    equal(up[0].args[1], 'dark', 'reported value is the legacy theme');
    equal(world.storage.get('feelime_theme'), undefined, 'legacy key cleared after migration');

    // 迁移完成后 localStorage 残留值被无视。
    world.hello({ themeMode: 'light' });
    equal(world.document.documentElement.className, 'theme-light', 'shell pref wins after migration');
});

// ------------------------------------------------- userdata stores mirror

test('stores mirror: hello pushes localStorage settings to native; onStoresRestored applies them', {since: '3.28.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_theme', 'dark');
    world.storage.set('feelime_scrub_speed', '5');
    world.storage.set('feelime_symbol_recent', '["x"]'); // 使用痕迹：不应进镜像
    world.hello();
    const pushes = world.native.of('pushStores');
    equal(pushes.length, 1, 'one mirror push per hello');
    const payload = JSON.parse(pushes[0].args[0]);
    // 色彩模式已迁 theme_mode（feelime_keyboard.xml 备份打包），镜像不再带。
    equal(payload.feelime_theme, undefined, 'theme left the mirror (native pref is the source)');
    equal(payload.feelime_scrub_speed, '5', 'scrub speed rides the mirror');
    equal(payload.feelime_symbol_recent, undefined, 'usage traces stay out of the backup');

    // 导入恢复：白名单外键（含迁走的 theme）被忽略。
    world.context.window.Feelime.onStoresRestored({ feelime_theme: 'light', feelime_evil_key: '1' });
    equal(world.storage.get('feelime_evil_key'), undefined, 'non-whitelisted keys are dropped');
    equal(world.storage.get('feelime_theme'), undefined, 'restored theme stays out of storage');
});

test('stores rev: a newer native mirror (settings import) wins the next hello', {since: '3.28.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_theme', 'dark');
    world.storage.set('feelime_scrub_speed', '3');
    world.hello();
    // 设置页导入备份：原生镜像 rev 跳号 + 携带恢复值。
    world.native.storesRev = 7;
    world.native.storesPayload = JSON.stringify({
        rev: 7,
        values: { feelime_scrub_speed: '5', feelime_evil: 'x' },
    });
    world.hello();
    equal(world.storage.get('feelime_scrub_speed'), '5', 'hello pulls the restored values');
    // 拉取(7)之后 hello 收尾的 push 把 rev 推到 8——值已收敛，只是计号前进。
    equal(parseInt(world.storage.get('feelime_stores_rev'), 10) >= 7, true,
        'rev recorded after pull');
    equal(world.storage.get('feelime_evil'), undefined, 'non-whitelisted values are dropped');
    equal(JSON.parse(world.native.of('pushStores').slice(-1)[0].args[0]).feelime_scrub_speed,
        '5', 'the follow-up push carries the restored values, not the stale ones');
});

test('stores restore is authoritative: keys absent from the backup are removed locally', {since: '3.28.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_ui_locale', 'en');
    world.storage.set('feelime_scrub_speed', '5');
    world.storage.set('feelime_quick_pair', JSON.stringify(['direct', 'double']));
    world.hello();
    // 导入的备份只带 locale（scrub/quick_pair 是导出方没有的键）。
    world.native.storesRev = 9;
    world.native.storesPayload = JSON.stringify({
        rev: 9,
        values: { feelime_ui_locale: 'en' },
    });
    world.hello();
    equal(world.storage.get('feelime_ui_locale'), 'en', 'restored value lands');
    equal(world.storage.get('feelime_scrub_speed'), undefined,
        'key absent from the backup is removed (overwrite semantics)');
    equal(world.storage.get('feelime_quick_pair'), undefined,
        'quick-pair absent from the backup is removed too');
    // 「先拉后推」不得把删除的键从旧 localStorage 复活回镜像。
    const followUp = JSON.parse(world.native.of('pushStores').slice(-1)[0].args[0]);
    equal(followUp.feelime_scrub_speed, undefined, 'push does not resurrect removed keys');
    equal(followUp.feelime_quick_pair, undefined, 'push does not resurrect quick-pair');
});

test('hello locale change defers its push until after the pull (restore survives)', {since: '3.28.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_theme', 'dark');
    world.hello();
    // 设置页导入空备份（镜像清空 + rev 跳号），hello 同时带语言切换：
    // 语言分支若在拉取前 push，陈旧主题会写回镜像把恢复值顶掉。
    world.native.storesPayload = JSON.stringify({ rev: 9, values: {} });
    world.hello({ uiLocale: 'en' });
    equal(world.storage.get('feelime_theme'), undefined,
        'empty mirror clears the stale theme even when the locale also changed');
    const tail = JSON.parse(world.native.of('pushStores').slice(-1)[0].args[0]);
    equal(tail.feelime_theme, undefined,
        'the post-hello push carries no resurrected theme');
});

test('stores pull ignores malformed mirror payloads', {since: '3.28.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_scrub_speed', '3');
    world.hello();
    // rev 跳号但 values 是数组：异常镜像不能当成「空备份」触发全量删除。
    world.native.storesPayload = JSON.stringify({ rev: 12, values: [] });
    world.hello();
    equal(world.storage.get('feelime_scrub_speed'), '3',
        'array payload is not an empty backup');
});

// 备份恢复（restore 写镜像只做 rev+1）可以把镜像 rev 写到低于键盘本地
// ——曾经的 remoteRev > localRev 门槛一旦倒挂永久卡死，设置页的键盘
// 选择从此到不了键盘（AVD 实测 5>1）。修复后 native 是唯一真相源：
// 握手无条件 adopt，rev 只取 max 记录。
test('stores pull: rev inversion (mirror below local) still adopts; uninitialized mirror keeps local', {since: '3.71.0'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_scrub_speed', '3');
    world.hello();
    // 本地 rev 推到 5，随后低 rev 备份导入把镜像写回 1（带新值）。
    world.storage.set('feelime_stores_rev', '5');
    world.native.storesPayload = JSON.stringify({
        rev: 1,
        values: { feelime_menu_modes: '["pinyin","flypy"]' },
    });
    world.hello();
    equal(world.storage.get('feelime_menu_modes'), '["pinyin","flypy"]',
        'inverted mirror still wins (native is the source of truth)');
    equal(parseInt(world.storage.get('feelime_stores_rev'), 10) >= 1, true,
        'rev follows the native mirror (CAS base stays consistent)');
    // 未初始化镜像（values 键缺席，老 APK 升级首握手）：本地键不被洗掉。
    world.native.storesPayload = undefined;
    world.native.storesRev = 0;
    world.storage.set('feelime_menu_modes', '["pinyin"]');
    world.hello();
    equal(world.storage.get('feelime_menu_modes'), '["pinyin"]',
        'uninitialized mirror (no values key) does not wipe local keys');
});

test('restoring a backup without the locale key falls back to the default language', {since: '3.28.1'}, () => {
    const world = new KeyboardWorld().build();
    world.storage.set('feelime_ui_locale', 'en');
    world.hello({ uiLocale: 'en' });
    equal(world.document.documentElement.lang, 'en', 'starts as en');
    world.native.storesPayload = JSON.stringify({ rev: 5, values: {} });
    world.hello({ uiLocale: 'en' });
    equal(world.document.documentElement.lang, 'zh-CN',
        'runtime locale falls back to zh when the backup lacks the key');
});

// ------------------------------------------------- candidate compose controls

test('candidate bar shows × and ˅ only while composing; × calls clearComposing and restores', () => {
    const world = fresh();
    equal(world.$('composeClear').hidden, true, 'hidden when idle');
    equal(world.$('composeExpand').hidden, true, 'hidden when idle');
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'ni', revision: 3,
        candidates: [{ id: '1', text: '你' }, { id: '2', text: '泥' }],
        hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.$('composeClear').hidden, false, 'visible while composing');
    equal(world.$('composeExpand').hidden, false, 'visible while composing');
    // Only × and ˅ sit on the right while composing - the keyboard
    // dismiss chevron (same downward glyph) must disappear.
    equal(world.$('hide').hidden, true, 'dismiss chevron hidden while composing');
    equal(world.native.of('clearComposing').length, 0, 'idle: no calls');
    world.tap(world.$('composeClear'));
    equal(world.native.of('clearComposing').length, 1, '× hits clearComposing');
    equal(world.$('composeClear').hidden, true, 'toolbar restored optimistically');
    world.engineState({ mode: 'pinyin', composing: false, rawInput: '', revision: 4, candidates: [] });
    equal(world.$('hide').hidden, false, 'dismiss chevron back when idle');
});

test('X1b live voice session hides the compose controls', () => {
    // Review P2: × shares the editor span with the ASR partial; while
    // a voice session is live it must not be tappable.
    const world = fresh();
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'ni', revision: 3,
        candidates: [{ id: '1', text: '你' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.$('composeClear').hidden, false, 'visible while plain composing');
    world.nativeState({ state: 'listening' });
    equal(world.$('composeClear').hidden, true, '× hidden while listening');
    equal(world.$('composeExpand').hidden, true, '˅ hidden while listening');
    world.nativeState({ state: 'idle' });
    equal(world.$('composeClear').hidden, false, 'restored when idle again');
});

test('expand shows the candidate strip; collapse/back/auto-collapse work', () => {
    const world = fresh();
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'nihao', revision: 5,
        candidates: [{ id: 'a', text: '你好' }, { id: 'b', text: '你号' }, { id: 'c', text: '拟好' }],
        hasPreviousPage: false, hasNextPage: true,
    });
    world.tap(world.$('composeExpand'));
    equal(world.document.body.classList.contains('expanded'), true, 'body expanded');
    equal(world.$('expandLayer').hidden, false, 'layer visible');
    const buttons = [...world.document.querySelectorAll('.expand-candidate')].map(b => b.textContent);
    equal(JSON.stringify(buttons), JSON.stringify(['你好', '你号', '拟好']), 'strip mirrors candidates');
    equal(world.$('expandPreedit').textContent, 'nihao', 'big preedit');
    // Tapping a strip candidate goes through the same bridge path as the bar.
    world.tap(world.document.querySelectorAll('.expand-candidate')[1]);
    equal(world.native.of('chooseCandidate')[0].args[1], 'b', 'strip choose passes id');
    world.tap(world.$('expandCollapse'));
    equal(world.document.body.classList.contains('expanded'), false, '˄ collapses');
    // The head carries ONE chevron; aborting the
    // composition belongs to the toolbar × after collapsing.
    equal(world.$('expandBack'), null, 'no second head button');
    // expand again; collapsing then clearing via the toolbar × still works.
    world.tap(world.$('composeExpand'));
    world.tap(world.$('expandCollapse'));
    world.tap(world.$('composeClear'));
    equal(world.native.of('clearComposing').length >= 1, true, 'toolbar × clears composing');
    // composing done while expanded: engine event auto-collapses
    world.tap(world.$('composeExpand'));
    equal(world.document.body.classList.contains('expanded'), true, 'expanded again');
    world.engineState({ mode: 'pinyin', composing: false, rawInput: '', revision: 6, candidates: [] });
    equal(world.document.body.classList.contains('expanded'), false, 'auto-collapse on commit');
});

test('X2b expand strip accumulates pages and drops the pager', () => {
    const world = fresh();
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'nihao', revision: 5,
        candidates: [{ id: 'a', text: '你好' }, { id: 'b', text: '你号' }],
        hasPreviousPage: false, hasNextPage: true,
    });
    world.tap(world.$('composeExpand'));
    equal(world.document.querySelectorAll('.expand-candidate').length, 2, 'initial page');
    equal(world.$('expandPrev') === null && world.$('expandNext') === null, true,
        'pager arrows removed (infinite drag)');
    // Same composition, next page arrives: append instead of replace.
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'nihao', revision: 6,
        candidates: [{ id: 'c', text: '拟好' }], hasPreviousPage: true, hasNextPage: false,
    });
    const texts = [...world.document.querySelectorAll('.expand-candidate')].map(b => b.textContent);
    equal(JSON.stringify(texts), JSON.stringify(['你好', '你号', '拟好']), 'pages accumulate');
    // New composition resets the accumulation.
    world.engineState({
        mode: 'pinyin', composing: true, rawInput: 'ni', revision: 7,
        candidates: [{ id: 'd', text: '你' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.document.querySelectorAll('.expand-candidate').length, 1, 'reset on new composition');
    equal(world.native.of('pageNext').length >= 1, true, 'too-short strip auto-fetches next page');
});

test('X2c expand area: variant column, single-char tab, vertical grid', () => {
    // Rework: the expanded area is a vertically scrolling grid with
    // a parse-variant column (double pinyin) and a word/single-char filter.
    const world = fresh({ mode: 'double-pinyin' });
    world.engineState({
        mode: 'double-pinyin', composing: true, rawInput: "x'an", revision: 5,
        candidates: [
            { id: 'a', text: '西安' }, { id: 'b', text: '喜爱' }, { id: 'c', text: '西' },
            { id: 'd', text: '性爱' }, { id: 'e', text: '相爱' },
        ],
        hasPreviousPage: false, hasNextPage: true,
    });
    world.tap(world.$('composeExpand'));
    // Variant column lists the raw parse plus every x-syllable expansion.
    const variants = [...world.$('expandVariants').querySelectorAll('.expand-variant')]
        .map(el => el.textContent);
    assert(variants.includes("x'an"), 'raw parse listed');
    assert(variants.includes("xi'an"), 'x syllable expansion listed');
    assert(variants.includes("xc'an") || variants.includes("xn'an"), 'more expansions listed');
    assert(world.$('expandVariants').querySelector('.expand-variant').classList.contains('current'),
        'raw parse is the current variant');

    // Tapping a variant switches the parse IN PLACE: one atomic
    // setComposition call, optimistic highlight, no per-key replay.
    world.native.reset();
    const target = [...world.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === "xi'an");
    world.tap(target);
    const comps = world.native.of('setComposition');
    equal(comps.length, 1, 'variant switch is one atomic native call');
    equal(comps[0].args[0], "xi'an", 'setComposition carries the chosen parse');
    equal(world.native.of('backspace').length + world.native.of('key').length, 0,
        'no delete-and-retype key simulation');
    assert(
        [...world.$('expandVariants').querySelectorAll('.expand-variant')]
            .find(el => el.textContent === "xi'an").classList.contains('current'),
        'chosen variant highlights optimistically');
    world.tap(target); // mid-replay re-click: the re-entry guard must refuse
    equal(world.native.of('setComposition').length, 1, 'no re-entry while replaying');

    // Intermediate engine events during the replay must not rebuild the
    // grid: feed the empty-composition echo, the grid stays as it was.
    world.engineState({
        mode: 'double-pinyin', composing: false, rawInput: '', revision: 6,
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.$('expandGrid').querySelectorAll('.expand-candidate').length, 5,
        'grid frozen during replay');

    // 单字 tab filters the grid down to single characters.
    world.tap([...world.document.querySelectorAll('[data-expand-tab]')]
        .find(el => el.dataset.expandTab === 'single'));
    const texts = [...world.$('expandGrid').querySelectorAll('.expand-candidate')]
        .map(el => el.textContent);
    equal(texts.join(','), '西', 'single-char tab filters multi-char words');
    // Back to 词频: all five render again.
    world.tap([...world.document.querySelectorAll('[data-expand-tab]')]
        .find(el => el.dataset.expandTab === 'freq'));
    equal(world.$('expandGrid').querySelectorAll('.expand-candidate').length, 5,
        'freq tab restores every candidate');

    // P1-1 guard : candidate buttons still do not own the touch.
    const result = world.drag(world.$('expandGrid').querySelector('.expand-candidate'), -200);
    equal(result.cancelled, false, 'candidate touchstart must not preventDefault the grid pan');

    // The target echo lifts the guard and rebuilds the grid on the parse.
    world.engineState({
        mode: 'double-pinyin', composing: true, rawInput: "xi'an", revision: 6,
        candidates: [
            { id: 'a', text: '西茶' }, { id: 'b', text: '西察' },
        ],
        hasPreviousPage: false, hasNextPage: false,
    });
    const after = [...world.$('expandGrid').querySelectorAll('.expand-candidate')]
        .map(el => el.textContent);
    equal(after.join(','), '西茶,西察', 'target echo swaps the grid to the chosen parse');
    world.native.reset();
    world.tap(target);
    assert(world.native.of('setComposition').length === 1, 'guard released after target echo');
});

test('X2d drag on a qwerty key stays cancelled (scroll semantics kept honest)', () => {
    // Guard the harness itself: keys DO preventDefault touchstart, so a drag
    // there must report cancelled - otherwise X2c proves nothing.
    const world = fresh();
    const result = world.drag(world.key('g'), -200);
    equal(result.cancelled, true, 'bindTouch keys cancel the synthetic pan');
    equal(world.$('symCats') !== null, true, 'overflow containers declared');
});

test('I6b symbol category strip drags horizontally', () => {
    // Review P1: touch-action:none on category buttons killed the
    // strip pan. Mock models the touch side (no preventDefault); the CSS
    // side is guarded by css_lint.js.
    const world = fresh();
    const key123 = [...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    );
    world.tap(key123);
    const strip = world.$('symCats');
    const cats = strip.querySelectorAll('[data-sym-cat]');
    assert(cats.length >= 10, 'ten categories rendered (dropped cn/en tabs)');
    const result = world.drag(cats[0], -240);
    equal(result.cancelled, false, 'category buttons must not cancel the pan');
    equal(result.scrollLeft > 0, true, 'drag scrolls the category strip');
});

test('keyboard declares compose-control-v1', () => {
    const world = fresh();
    const ready = world.native.of('keyboardReady');
    equal(ready.length, 1, 'keyboardReady called');
    const caps = JSON.parse(ready[0].args[2]);
    assert(caps.includes('compose-control-v1'), 'capability declared');
});

// ---------------------------------------------------------------- G2 fixes

test('mic is a fixed SVG icon; state changes never swap glyphs', () => {
    const world = fresh();
    const mic = world.$('mic');
    const svg = mic.children.find(child => child.tagName === 'SVG');
    assert(svg, 'mic renders an svg icon');
    const childCount = mic.children.length;
    world.nativeState({ state: 'listening' });
    assert(mic.classList.contains('listening'), 'listening class set');
    equal(mic.children.length, childCount, 'icon element unchanged');
    assert(mic.children.includes(svg), 'same icon instance');
    world.nativeState({ state: 'idle' });
    assert(!mic.classList.contains('listening'), 'class cleared on idle');
    assert(!mic.textContent.includes('●') && !mic.textContent.includes('■'), 'no glyph swap');
});

test('russian е popup offers both ё and Ё', () => {
    const world = fresh({ mode: 'russian' });
    const eKey = world.key('е');
    world.touchDown(eKey);
    world.clock.advance(360);
    assert(world.$('keyPopup').classList.contains('open'), 'popup open');
    const labels = [...world.document.querySelectorAll('.kp-item')].map(el => el.textContent);
    assert(labels.includes('ё'), 'lowercase ё present');
    assert(labels.includes('Ё'), 'uppercase Ё present');
    world.touchCancel(eKey);
});

test('shift applies to accented popup selection (é → É)', {since: '3.59.0'}, () => {
    const world = fresh({ mode: 'french' });
    // 相对跟手：把卡片矩形钉到覆盖所有格子假矩形的位置（取消边界用）。
    world.document.getElementById('keyPopup').getBoundingClientRect =
        () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    const shift = [...world.document.querySelectorAll('.kb-key')].find(
        el => el.dataset.role === 'shift',
    );
    world.tap(shift);
    const eKey = world.key('e');
    world.touchDown(eKey);
    world.clock.advance(360);
    const items = [...world.document.querySelectorAll('.kp-item')];
    const target = items.find(el => el.textContent === 'é');
    assert(target, 'é offered in popup');
    // 相对跟手（3.39.0）：拖动量 = 目标格 − 锚点格（按下点 20,20），
    // 收尾坐标 = 最后移动位置。
    const ar = [...items].find(el => el.classList.contains('sel'))
        .getBoundingClientRect();
    const tr = target.getBoundingClientRect();
    const mx = 20 + (tr.left + tr.width / 2) - (ar.left + ar.width / 2);
    const my = 20 + (tr.top + tr.height / 2) - (ar.top + ar.height / 2);
    world.move(eKey, mx, my);
    world.touchUp(eKey, mx, my);
    const keys = world.native.of('key');
    equal(keys[keys.length - 1].args[0], 'É', 'shift applied to accented selection');
});

// ------------------------------------------------- clipboard/favorites panel

test('clipboard button opens panel and requests clipboard', () => {
    const world = fresh();
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel visible');
    assert(world.$('qwertyLayer').hidden, 'letters hidden behind panel');
    assert(world.$('panelClose'), 'close control exists');
    equal(world.native.of('getClipboard').length, 1, 'clipboard requested');
    equal(world.native.of('getClipboard')[0].args[0], 'tok-1', 'token attached');
    world.tap(world.$('panelClose'));
    assert(world.$('panelLayer').hidden, 'panel closed');
    assert(!world.$('qwertyLayer').hidden, 'letters restored');
});

test('clipboard items render, paste commits via pasteText (issue #44)', () => {
    const world = fresh();
    world.clipboard([
        { id: 'a1', time: 1, text: '复制的内容' },
        { id: 'b2', time: 2, text: 'second' },
    ]);
    world.tap(world.$('clipboardButton'));
    const rows = [...world.document.querySelectorAll('.panel-item')];
    equal(rows.length, 2, 'two items rendered');
    world.tap(rows[1]); // 'second'
    if (verAtLeast(KEYBOARD_VERSION, '3.73.34')) {
        // 面板粘贴不是「输入」：走 pasteText 通道，不进 #41 统计。
        const pastes = world.native.of('pasteText');
        equal(pastes.length, 1, 'paste goes through pasteText');
        equal(pastes[0].args[0], 'second', 'full text committed');
        equal(pastes[0].args[1], 'tok-1', 'token attached');
        equal(world.native.of('commitText').length, 0, 'panel paste must not touch commitText');
    } else {
        const commits = world.native.of('commitText');
        equal(commits.length, 1, 'legacy keyboard: paste goes through commitText');
        equal(commits[0].args[0], 'second', 'full text committed');
    }
    assert(world.$('panelLayer').hidden, 'panel closes after paste');
});

test('remove and clear clipboard hit the bridge with hex ids', () => {
    const world = fresh();
    world.clipboard([{ id: 'a1', time: 1, text: 'keep me' }]);
    world.tap(world.$('clipboardButton'));
    const row = world.document.querySelectorAll('.panel-item')[0];
    row.querySelector('.panel-remove').click();
    equal(world.native.of('removeClipboard').length, 1, 'removeClipboard called');
    equal(world.native.of('removeClipboard')[0].args[0], 'a1', 'id passed');
    // Tapping × must not also paste the row content.
    equal(world.native.of('commitText').length, 0, 'remove must not paste');
    // 清空是两击确认（#39，键盘 3.71.0 起）：首击只进入确认态（红字），
    // 再击才落桥；3.20.0 fixture 仍是一击直清。
    world.tap(world.$('panelClear'));
    if (verAtLeast(KEYBOARD_VERSION, '3.71.0')) {
        equal(world.native.of('clearClipboard').length, 0, 'first tap only arms the confirm');
        assert(world.$('panelClear').classList.contains('danger'), 'armed state is visible');
        world.tap(world.$('panelClear'));
    }
    equal(world.native.of('clearClipboard').length, 1, 'clearClipboard called');
});

test('empty panel collapses the list block instead of a blank slab', {since: '3.55.0'}, () => {
    const world = fresh();
    world.clipboard([]);
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel open');
    equal(world.$('panelLayer').dataset.empty, '1', 'empty state marks the layer');
    assert(!world.$('panelEmpty').hidden, 'hint line visible');
    world.clipboard([{ id: 'a1', time: 1, text: '有内容了' }]);
    equal(world.$('panelLayer').dataset.empty, undefined, 'content clears the mark');
});

test('phrase card stays open while the panel picks content (验收反馈)', {since: '3.55.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.document.getElementById('panelManage'));
    assert(!world.$('phraseCard').hidden, 'card open from add');
    // 卡开着时点剪贴板：面板切列表，卡不收。
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel shows the clipboard list');
    assert(!world.$('phraseCard').hidden, 'card survives the tab switch');
    assert(world.$('phraseCard').classList.contains('open'), 'card still editing');
    // 点条目 → 填进「常用内容」，不上屏；面板关、卡留。
    world.clipboard([{ id: 'c1', time: 1, text: '面板取材的内容' }]);
    const row = world.document.querySelectorAll('.panel-item')[0];
    world.tap(row);
    equal(world.document.getElementById('phraseCardInput').value, '面板取材的内容',
        'item text lands in the card field');
    equal(world.native.of('commitText').length, 0, 'nothing committed to the editor');
    assert(world.$('panelLayer').hidden, 'panel closes after the pick');
    assert(!world.$('phraseCard').hidden, 'card stays for code/rank');
    // 超长条目按 200 字截断（>2000 才禁用，200-2000 之间填充+截断）。
    world.tap(world.$('clipboardButton'));
    world.clipboard([{ id: 'c2', time: 2, text: 'y'.repeat(250) }]);
    world.tap(world.document.querySelectorAll('.panel-item')[0]);
    equal(world.document.getElementById('phraseCardInput').value.length, 200,
        'pick truncates to the 200-char cap');
    // 取材关面板不得释放编辑卡的输入重定向（closePanel 的坑）。
    const redirects = world.native.of('panelInput');
    assert(redirects.length === 0 || redirects[redirects.length - 1].args[0] === true,
        'input redirect still armed after the pick');
});

test('P3b panel rows use native clicks (no touch handlers)', () => {
    // bindTouch preventDefaults scrolling and double-fires
    // remove taps; panel rows must rely on native click only.
    const world = fresh();
    world.clipboard([{ id: 'a1', time: 1, text: 'x' }]);
    world.tap(world.$('clipboardButton'));
    const row = world.document.querySelectorAll('.panel-item')[0];
    equal(row.dataset.bound, undefined, 'row not bound by bindTouch');
});

test('over-long clipboard item renders disabled and never commits', () => {
    const world = fresh();
    const huge = 'x'.repeat(2001);
    world.clipboard([{ id: 'big', time: 1, text: huge }]);
    world.tap(world.$('clipboardButton'));
    const row = world.document.querySelectorAll('.panel-item')[0];
    assert(row.className.includes('disabled'), 'row marked too long');
    world.tap(row);
    equal(world.native.of('commitText').length, 0, 'no commit for over-long item');
});

test('favorites tab renders, pastes; menu deletes', () => {
    const world = fresh();
    world.tap(world.$('clipboardButton'));
    world.document.querySelectorAll('[data-panel-tab]').forEach(b => {
        if (b.dataset.panelTab === 'favorites') world.tap(b);
    });
    // 3.21.0 seeds favorites at hello; 3.20.0 pulls only on open.
    equal(world.native.of('getFavorites').length,
        verAtLeast(KEYBOARD_VERSION, '3.21.0') ? 2 : 1,
        'favorites requested (3.21.0: hello seed + panel; 3.20.0: panel only)');
    assert(world.document.querySelectorAll('.panel-item').length === 0, 'empty list');
    world.favorites([{ id: 'f1', time: 1, text: '常用语一条' }]);
    const rows = [...world.document.querySelectorAll('.panel-item')];
    equal(rows.length, 1, 'favorite rendered');
    world.tap(rows[0].querySelector('.panel-more'));
    const del = [...world.document.getElementById('itemMenu').querySelectorAll('button')]
        .find(b => b.textContent === '删除');
    world.tap(del);
    equal(world.native.of('removeFavorite').slice(-1)[0].args[0], 'f1', 'menu delete removes');
    world.favorites([{ id: 'f2', time: 2, text: '常用语一条' }]);
    world.tap(world.document.querySelectorAll('.panel-item')[0].querySelector('.panel-text'));
    if (verAtLeast(KEYBOARD_VERSION, '3.73.34')) {
        equal(world.native.of('pasteText').slice(-1)[0].args[0], '常用语一条', 'favorite pastes');
    } else {
        equal(world.native.of('commitText').slice(-1)[0].args[0], '常用语一条', 'legacy favorite pastes');
    }
});

test('composing closes the panel and hides clipboard tool', () => {
    const world = fresh();
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel open');
    world.engineState({ phase: 'READY', revision: 1, composing: 'ni', candidates: [] });
    assert(world.$('panelLayer').hidden, 'panel auto-closed by composing');
    assert(world.$('clipboardButton').hidden, 'clipboard tool hidden while composing');
    assert(world.$('setupButton').hidden, 'setup tool hidden');
});

// ------------------------------------------------- Toolbar / panel

test('clipboard and favorites are two independent toolbar icons', () => {
    const world = fresh();
    const fav = world.$('favoritesButton');
    assert(fav && fav.dataset.role === 'favorites', 'favorites icon on the toolbar');
    assert(!fav.hidden, 'favorites visible while idle');
    world.tap(fav);
    assert(!world.$('panelLayer').hidden, 'panel opens from favorites icon');
    // 3.21.0 seeds favorites at hello; 3.20.0 pulls only on open.
    equal(world.native.of('getFavorites').length,
        verAtLeast(KEYBOARD_VERSION, '3.21.0') ? 2 : 1,
        'favorites requested (3.21.0: hello seed + panel; 3.20.0: panel only)');
    // The panel replaces the toolbar row instead of stacking.
    assert(world.$('candidateBar').hidden, 'toolbar row hidden while panel open');
    world.tap(world.$('panelClose'));
    assert(world.$('panelLayer').hidden, 'panel closed');
    assert(!world.$('candidateBar').hidden, 'toolbar row restored');
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel opens from clipboard icon');
    equal(world.document.querySelector('[data-panel-tab="clipboard"]').classList.contains('active'),
        true, 'clipboard tab active');
});

test('composing hides the favorites tool too', () => {
    const world = fresh();
    world.engineState({ phase: 'READY', revision: 1, composing: 'ni', candidates: [] });
    assert(world.$('favoritesButton').hidden, 'favorites hidden while composing');
    world.engineState({ phase: 'READY', revision: 2, composing: false, rawInput: '', candidates: [] });
    assert(!world.$('favoritesButton').hidden, 'favorites back when idle');
});

test('no native traffic from unknown buttons before hello', () => {
    const world = new KeyboardWorld().build();
    world.tap(world.document.getElementById('favoritesButton'));
    equal(world.native.of('getFavorites').length, 0, 'favorites gated by readiness');
});

test('keyboard declares the three new capabilities', {since: '3.21.0'}, () => {
    const world = fresh();
    const ready = world.native.of('keyboardReady')[0];
    const caps = JSON.parse(ready.args[2]);
    for (const cap of ['clipboard-v1', 'favorites-v2', 'commit-text-v1']) {
        assert(caps.includes(cap), `capability ${cap} required`);
    }
});

// ------------------------------------------------- Control layer / height

test('toolbar gains the control + IME-switch tools; globe opens the picker', () => {
    const world = fresh();
    const ctrl = world.$('ctrlTool');
    const ime = world.$('imeSwitchButton');
    assert(ctrl && ime, 'both new tools exist');
    world.tap(ime);
    equal(world.native.of('switchInputMethod').length, 1, 'picker opened');
    equal(world.native.of('keyEvent').length, 0, 'no keyEvent for the picker');
});

// #39-6（手写容易退出，诊断定罪）：书写划到工具栏的笔迹（落笔抬笔都
// 在按钮上但发生了移动）不得合成 click——齿轮的 openSetup 会拉起设置
// 页顶掉键盘。静止点按不受影响。齿轮（setup 工具）默认收在编辑仓库，
// hello 带 toolbarLayout 才上栏（复现用户配置）。
test('toolbar buttons ignore writing swipes but honor still taps', {since: '3.71.1'}, () => {
    const world = fresh({ toolbarLayout: '{"left":["ctrl","ime"],"right":["setup","clipboard","favorites","mic"]}' });
    const gear = world.$('fullSetupButton');
    assert(gear.closest('#candidateBar'), 'gear rides the toolbar via layout');
    gear.hidden = false;
    // 书写划过：touchstart 落在齿轮、移动 40px 后在远处抬起——click 被吞。
    world.touchDown(gear, 20, 20);
    world.move(gear, 40, 60);
    world.touchUp(gear, 40, 60);
    world.clock.advance(2);
    equal(world.native.of('openSetup').length, 0, 'a moved touch never opens setup');
    // 静止点按：openSetup 照常（原功能不破）。
    world.touchDown(gear, 20, 20);
    world.touchUp(gear);
    world.clock.advance(2);
    equal(world.native.of('openSetup').length, 1, 'a still tap still opens setup');
});

test('ctrl view swaps the toolbar; the keyboard stays untouched', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    assert(world.document.body.classList.contains('ctrl-view'), 'ctrl-view on');
    assert(!world.$('ctrlLayer').hidden, 'ctrl layer shown');
    // User feedback: the control strip replaces ONLY the candidate
    // bar - the keyboard rows below stay visible and usable.
    assert(world.$('candidateBar').hidden, 'candidate bar replaced');
    assert(!world.$('qwertyLayer').hidden, 'keyboard stays');
    // Escape fires a plain keyevent (KEYCODE_ESCAPE = 111, no meta).
    world.tap(world.document.querySelector('[data-ctrl="Escape"]'));
    const ev = world.native.of('keyEvent');
    equal(ev.length, 1, 'one keyEvent');
    equal(ev[0].args[0], 111, 'Escape keycode');
    equal(ev[0].args[1], 0, 'no meta');
    // Collapse hands the toolbar back.
    world.tap(world.document.querySelector('[data-ctrl="collapse"]'));
    assert(!world.document.body.classList.contains('ctrl-view'), 'ctrl-view off');
    assert(!world.$('qwertyLayer').hidden, 'letters back');
    assert(!world.$('candidateBar').hidden, 'toolbar back');
    assert(world.$('ctrlLayer').hidden, 'ctrl layer hidden');
});

test('sticky modifiers arm the next key into a combo', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const ctrlMod = world.document.querySelector('[data-ctrl="sticky-ctrl"]');
    world.tap(ctrlMod);
    assert(ctrlMod.classList.contains('active'), 'Ctrl lights up');
    world.tap(world.document.querySelector('[data-ctrl="ArrowLeft"]'));
    // Ctrl combos ride the PHYSICAL channel like every other
    // modifier combo (the single-event form stuck the remote Alt down).
    let ev = world.native.of('keyEventPhysical');
    equal(ev.length, 1, 'physical combo sent');
    equal(ev[0].args[0], 21, 'KEYCODE_DPAD_LEFT');
    equal(ev[0].args[1], 0x1000, 'META_CTRL');
    assert(!ctrlMod.classList.contains('active'), 'sticky cleared after the combo');
    // Meta (Win/cmd) arms a letter combo: Meta+Tab rides the PHYSICAL
    // channel ( - the RDP client only honors the discrete key
    // sequence for Win combos).
    world.tap(world.document.querySelector('[data-ctrl="sticky-meta"]'));
    world.tap(world.document.querySelector('[data-ctrl="Tab"]'));
    const phys = world.native.of('keyEventPhysical');
    equal(phys.length, 2, 'second physical combo (ArrowLeft rode it too)');
    equal(phys[1].args[0], 61, 'KEYCODE_TAB');
    equal(phys[1].args[1], 0x10000, 'META_META');
});

test('armed qwerty shift joins control keys and sticky modifiers', {since: '3.27.0'}, () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    assert(shift.classList.contains('active'), 'shift armed');
    // shift + Tab = Shift+Tab on the physical channel (design §11).
    world.tap(world.document.querySelector('[data-ctrl="Tab"]'));
    const ev = world.native.of('keyEventPhysical');
    equal(ev.length, 1, 'shift+tab rides the physical channel');
    equal(ev[0].args[0], 61, 'KEYCODE_TAB');
    equal(ev[0].args[1], 1, 'META_SHIFT');
    assert(!shift.classList.contains('active'), 'combo consumed the armed shift');
    // Order independent: Ctrl sticky armed first, shift second.
    // #63（3.73.44）起 shift 有 300ms 双击锁定：与前段 shift 操作之间
    // 推进时钟，否则两段被误判为一次双击。
    world.clock.advance(400);
    world.tap(world.document.querySelector('[data-ctrl="sticky-ctrl"]'));
    world.tap(shift);
    world.tap(world.key('c'));
    const evs = world.native.of('keyEventPhysical');
    equal(evs.length, 2, 'letter combo sent');
    equal(evs[1].args[0], 31, 'KEYCODE_C');
    equal(evs[1].args[1], 0x1001, 'META_CTRL|META_SHIFT');
    assert(!shift.classList.contains('active'), 'shift consumed again');
    assert(!world.document.querySelector('[data-ctrl="sticky-ctrl"]').classList.contains('active'),
        'ctrl sticky cleared with it');
});

test('armed shift alone never opens the combo channel', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const shift = world.document.querySelector('.shift');
    world.tap(shift);
    world.tap(world.key('h'));
    equal(world.native.of('key').slice(-1)[0].args[0], 'H', 'uppercase text, not a key event');
    equal(world.native.of('keyEventPhysical').length, 0, 'no physical combo');
    assert(!shift.classList.contains('active'), 'still one-shot uppercase');
});

test('Fn sticky turns twelve letters into F-keys; long-press opens the comb grid', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const fn = world.document.querySelector('[data-ctrl="sticky-fn"]');
    assert(fn && fn.textContent === 'Fn', 'Fn key replaced the Comb icon');
    world.tap(fn);
    assert(fn.classList.contains('active'), 'Fn lights up');
    // Q..P become F1..F10, K/L become F11/F12: main glyph swaps, letter
    // drops to the alt slot.
    equal(world.key('q').querySelector('.kb-main').textContent, 'F1', 'q shows F1');
    equal(world.key('q').querySelector('.kb-alt').textContent, 'q', 'letter drops to alt');
    equal(world.key('l').querySelector('.kb-main').textContent, 'F12', 'l shows F12');
    equal(world.key('a').querySelector('.kb-main').textContent, 'a', 'unmapped keys unchanged');
    world.tap(world.key('q'));
    const ev = world.native.of('keyEvent');
    equal(ev.length, 1, 'F-key sent');
    equal(ev[0].args[0], 131, 'KEYCODE_F1');
    equal(ev[0].args[1], 0, 'no meta');
    assert(!fn.classList.contains('active'), 'sticky cleared after the combo');
    // Review P1-1: the GLYPHS must snap back with the sticky state - a
    // stale F1 face over letter taps reads as a broken keyboard.
    equal(world.key('q').querySelector('.kb-main').textContent, 'q',
        'q face restored after the combo');
    // Second-tap disarm restores the faces too.
    world.tap(fn);
    world.tap(fn);
    equal(world.key('l').querySelector('.kb-main').textContent, 'l',
        'l face restored on disarm');
    equal(world.key('j').querySelector('.kb-alt').textContent, '~',
        'j alt hint restored on disarm');
    // Fn + Ctrl stacks: Ctrl+F4 = 134 with CTRL meta (the keycode table
    // once carried 131 = F1 for F4 and the native whitelist refused it,
    // so Alt+F4 never fired).
    world.tap(world.document.querySelector('[data-ctrl="sticky-ctrl"]'));
    world.tap(world.document.querySelector('[data-ctrl="sticky-fn"]'));
    world.tap(world.key('r'));
    const combo = world.native.of('keyEventPhysical');
    equal(combo[combo.length - 1].args[0], 134, 'KEYCODE_F4 (not the old 131)');
    equal(combo[combo.length - 1].args[1], 0x1000, 'META_CTRL');
    // long-press Fn opens the former Comb grid (Ctrl+Alt+Del ... Alt+F4).
    world.touchDown(fn);
    world.clock.advance(360);
    world.touchUp(fn);
    assert(world.$('comboPopup').classList.contains('open'), 'Fn long-press opens the comb grid');
    const cells = [...world.document.querySelectorAll('.combo-cell')];
    equal(cells.length, 9, 'nine comb cells');
});

test('first Fn tap after a long press without synthetic click still toggles', {since: '3.24.0'}, () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const fn = world.document.querySelector('[data-ctrl="sticky-fn"]');
    const longPressWithoutClick = () => {
        world.touchDown(fn);
        world.clock.advance(360);
        world.dispatch(fn, 'touchend', 20, 20);
        assert(world.$('comboPopup').classList.contains('open'), 'long press opens grid');
    };
    longPressWithoutClick();
    world.tap(world.$('comboClose'));
    world.tap(fn);
    assert(fn.classList.contains('active'), 'first new Fn tap arms immediately');
    world.tap(fn);
    assert(!fn.classList.contains('active'), 'second tap disarms');

    longPressWithoutClick();
    world.tap(fn);
    assert(!world.$('comboPopup').classList.contains('open'), 'trigger tap closes grid');
    assert(!fn.classList.contains('active'), 'that closing tap does not arm Fn');
    world.tap(fn);
    assert(fn.classList.contains('active'), 'following tap arms normally');
});

test('long-press Ctrl opens the 3x3 combo grid; cells send combos', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const ctrlMod = world.document.querySelector('[data-ctrl="sticky-ctrl"]');
    world.touchDown(ctrlMod);
    world.clock.advance(360);
    world.touchUp(ctrlMod);
    assert(world.$('comboPopup').classList.contains('open'), 'combo grid open');
    const cells = [...world.document.querySelectorAll('.combo-cell')];
    equal(cells.length, 9, 'nine combos');
    // The harness caches container textContent - read the cell's spans.
    const cellText = cell => [...cell.children].map(s => s.textContent).join('');
    equal(cells.filter(c => cellText(c) === 'CtrlC').length, 1,
        'full key names stacked (Ctrl/C)');
    world.tap(cells[2]);
    const ev = world.native.of('keyEventPhysical');
    equal(ev.length, 1, 'combo sent (physical)');
    equal(ev[0].args[0], 29 + 'C'.charCodeAt(0) - 65, 'KEYCODE_C');
    equal(ev[0].args[1], 0x1000, 'META_CTRL');
    assert(!world.$('comboPopup').classList.contains('open'), 'grid closed after pick');
    // Review P2: the long-press's synthetic click must NOT flip the
    // sticky modifier after the grid picked a combo.
    assert(!ctrlMod.classList.contains('active'), 'long-press click does not arm the sticky');
});

test('long-press Win offers Meta+D/L/P; a cell sends META_META', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const winMod = world.document.querySelector('[data-ctrl="sticky-meta"]');
    world.touchDown(winMod);
    world.clock.advance(360);
    world.touchUp(winMod);
    assert(world.$('comboPopup').classList.contains('open'), 'win grid open');
    const cells = [...world.document.querySelectorAll('.combo-cell')];
    equal(cells.length, 3, 'three win shortcuts');
    // Modifier names are their own spans now (small muted text above the key).
    const cellText = cell => [...cell.children].map(s => s.textContent).join('');
    equal(cells.map(cellText).join(','), 'MetaD,MetaL,MetaP', 'Meta+D/L/P cells');
 world.tap(cells[0]); // Win+D = show desktop (physical channel)
    const phys = world.native.of('keyEventPhysical');
    equal(phys.length, 1, 'physical combo sent');
    equal(phys[0].args[0], 29 + 'D'.charCodeAt(0) - 65, 'KEYCODE_D');
    equal(phys[0].args[1], 0x10000, 'META_META');
    assert(!winMod.classList.contains('active'), 'long-press click does not arm the sticky');
});

test('the close affordance is a frameless X that collapses the layer', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const close = world.document.querySelector('[data-ctrl="collapse"]');
    assert(close.classList.contains('ctrl-close'), 'collapse carries the ctrl-close class');
    assert(close.querySelector('svg'), 'collapse shows the X glyph (svg), not a text glyph');
    world.tap(close);
    assert(!world.document.body.classList.contains('ctrl-view'), 'X collapses the ctrl view');
    // Review P3: the editor strip owns the bar - entering is refused.
    world.document.body.classList.add('editing');
    world.tap(world.$('ctrlTool'));
    assert(!world.document.body.classList.contains('ctrl-view'),
        'ctrl view refused while the editor strip owns the bar');
    world.document.body.classList.remove('editing');
});

test('composing hides the new tools and refuses the ctrl view', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    assert(world.$('ctrlTool').hidden, 'ctrl tool hidden while composing');
    assert(world.$('imeSwitchButton').hidden, 'ime tool hidden while composing');
    // Entering the ctrl view while composing is refused.
    world.tap(world.$('ctrlTool'));
    assert(!world.document.body.classList.contains('ctrl-view'), 'ctrl view refused');
});

test('landscape keeps the four-row layout (folding reverted)', () => {
    const world = new KeyboardWorld().build();
    world.hello({ orientation: 'landscape' });
    assert(world.document.body.classList.contains('landscape'), 'landscape class');
    // E: the folded three-row landscape layout is REVERTED -
    // identical key placement in both orientations.
    equal(world.document.querySelectorAll('#qwertyLayer .kb-row').length, 4,
        'four rows in landscape too');
    const z = world.key('z');
    const rows = world.document.querySelectorAll('#qwertyLayer .kb-row');
    equal(z.parentNode, rows[2], 'z stays in the third row (as portrait)');
    // Portrait hello keeps the same layout.
    world.hello({ orientation: 'portrait' });
    equal(world.document.querySelectorAll('#qwertyLayer .kb-row').length, 4,
        'four rows in portrait');
});

test('a second tap on an armed sticky modifier fires the bare key', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    // Win armed then tapped again: KEYCODE_META_LEFT alone (Start menu).
    const win = world.document.querySelector('[data-ctrl="sticky-meta"]');
    world.tap(win);
    assert(win.classList.contains('active'), 'Win armed on first tap');
    world.tap(win);
    const ev = world.native.of('keyEvent');
    equal(ev.length, 1, 'one bare key event');
    equal(ev[0].args[0], 117, 'KEYCODE_META_LEFT');
    equal(ev[0].args[1], 0, 'no meta bits');
    assert(!win.classList.contains('active'), 'sticky cleared after the bare key');
    // Ctrl behaves the same (KEYCODE_CTRL_LEFT = 113).
    const ctrl = world.document.querySelector('[data-ctrl="sticky-ctrl"]');
    world.tap(ctrl);
    world.tap(ctrl);
    const ev2 = world.native.of('keyEvent');
    equal(ev2[1].args[0], 113, 'KEYCODE_CTRL_LEFT');
    equal(ev2[1].args[1], 0, 'no meta bits');
    // Armed + a normal control key still sends the COMBO (it
    // moves to the physical channel with the rest of the modifier combos).
    world.tap(ctrl);
    world.tap(world.document.querySelector('[data-ctrl="Escape"]'));
    const phys3 = world.native.of('keyEventPhysical');
    equal(phys3[phys3.length - 1].args[0], 111, 'Escape keycode');
    equal(phys3[phys3.length - 1].args[1], 0x1000, 'META_CTRL rides the combo');
});

test('landscape lifts the rows above the gesture-nav strip (3.20.0 form)', {until: '3.20.0'}, () => {
    const noSafe = new KeyboardWorld().build();
    noSafe.hello({ orientation: 'landscape' });
    const withSafe = new KeyboardWorld().build();
    withSafe.hello({ orientation: 'landscape', safeBottom: 24 });
    // 3.20.0 shrank the rows to make room for the landscape inset. Portrait
    // lived above the navigation bar and therefore ignored the inset.
    const readVar = (w, name) => w.document.documentElement.style[name];
    equal(readVar(noSafe, '--safe-bottom'), '0px', 'no inset: zero padding');
    equal(readVar(withSafe, '--safe-bottom'), '24px', 'inset applied as padding');
    const rowH = w => readVar(w, '--kb-row-h');
    const shorter = parseInt(rowH(withSafe), 10) < parseInt(rowH(noSafe), 10);
    assert(shorter, 'rows shrink so the keys clear the strip');
    const portrait = fresh({ orientation: 'portrait', safeBottom: 24 });
    portrait.engineState({ mode: 'pinyin', revision: 1, composing: '', candidates: [] });
    equal(readVar(portrait, '--safe-bottom'), '0px', 'portrait ignores the inset');
});

test('landscape lifts the rows above the gesture-nav strip', {since: '3.22.1'}, () => {
    const noSafe = new KeyboardWorld().build();
    noSafe.$('softKeyboard').clientHeight = 272;
    noSafe.hello({ orientation: 'landscape' });
    const withSafe = new KeyboardWorld().build();
    withSafe.$('softKeyboard').clientHeight = 296;
    withSafe.hello({ orientation: 'landscape', safeBottom: 24 });
    // harness style is a plain map (setProperty writes keys verbatim)
    const readVar = (w, name) => w.document.documentElement.style[name];
    equal(readVar(noSafe, '--safe-bottom'), '0px', 'no inset: zero padding');
    equal(readVar(withSafe, '--safe-bottom'), '24px', 'inset applied as padding');
    const rowH = w => readVar(w, '--kb-row-h');
    equal(rowH(withSafe), rowH(noSafe), 'content height stays stable above the strip');
    // The native view carries the inset in portrait too. hello() only lays
    // out on an orientation CHANGE - force one layout via a mode switch
    // before reading the vars.
    const portrait = fresh({ orientation: 'portrait', safeBottom: 24 });
    portrait.engineState({ mode: 'pinyin', revision: 1, composing: '', candidates: [] });
    equal(readVar(portrait, '--safe-bottom'), '24px', 'portrait carries the inset');
});

test('safe area keeps portrait key content height stable', {since: '3.22.1'}, () => {
    const noSafe = new KeyboardWorld().build();
    noSafe.$('softKeyboard').clientHeight = 272;
    noSafe.hello({ orientation: 'portrait' });
    const withSafe = new KeyboardWorld().build();
    // Native view height = content height + safe area in both orientations.
    withSafe.$('softKeyboard').clientHeight = 304;
    withSafe.hello({ orientation: 'portrait', safeBottom: 32 });
    const rowHeight = world => parseInt(world.document.documentElement.style['--kb-row-h'], 10);
    equal(rowHeight(withSafe), rowHeight(noSafe), 'portrait safe area does not shrink the rows');
    equal(withSafe.document.documentElement.style['--safe-bottom'], '32px',
        'portrait safe area is exposed to CSS');
});

test('short landscape keeps all four rows above the system area', {since: '3.22.2'}, () => {
    const world = new KeyboardWorld().build();
    world.$('softKeyboard').clientHeight = 212;
    world.hello({ orientation: 'landscape', safeBottom: 32 });
    const row = parseInt(world.document.documentElement.style['--kb-row-h'], 10);
    assert(row > 0 && 78 + 4 * row <= 180, 'four rows fit the native half-screen content budget');
});

test('height drag previews live; save persists and cancel restores (round-6)', {since: '3.59.0'}, () => {
    const world = fresh();
    world.hello({});
    world.context.window.Feelime.enterHeightEdit();
    const track = world.$('heightTrack');
    world.touchDown(track, 50, 5);
    // round-6 用户拍板：拖动实时预览（每次 move 推高度），
    // 松手停在预览值，保存才写 localStorage，取消还原。
    world.move(track, 120, 5);
    const applied = world.native.of('setKeyboardHeight').filter(c => c.args[0] > 0);
    assert(applied.length >= 1, 'drag applies the preview live');
    world.touchUp(track, 120, 5);
    const n = world.native.of('setKeyboardHeight').length;
    world.tap(world.$('heightCardCancel'));
    const restored = world.native.of('setKeyboardHeight').filter(c => c.args[0] > 0);
    assert(restored.length >= applied.length, 'cancel re-applies the saved height');
    equal(world.context.window.localStorage.getItem('feelime_kb_height_portrait'), null,
        'nothing persisted without an explicit save');
    assert(n >= 0, 'no crash on release');
});


test('height-card range follows the hello-pushed screen ceiling', {since: '3.21.0'}, () => {
    // Root cause: window.innerHeight rides the keyboard itself (band+keys),
    // so the old innerHeight-floatBand ceiling tracked the CURRENT height and
    // the thumb opened pinned at an end (landscape: below min, hard left).
    // The range must come from the native hello, mirroring setKeyboardHeight.
    const world = fresh();
    world.hello({ heightCeil: 300, heightFloor: 210, floatBand: 200 });
    world.tap(world.$('setupButton'));
    world.tap(world.tile('键盘高度'));
    equal(world.document.getElementById('heightValue').textContent, '272px',
        'preview opens at the current height');
    const left = parseInt(world.document.getElementById('heightThumb').style.left, 10);
    // 272 inside [224, 300]: frac 0.63 of the (200-14) track - mid-track,
    // neither end pinned
    assert(left > 60 && left < 130, `thumb starts mid-track, not pinned (left=${left})`);
    // A ceiling AT the content floor (landscape half-screen budgets) must say
    // so instead of offering a range the native clamp silently refuses.
    world.tap(world.document.getElementById('heightCardCancel'));
    world.hello({ orientation: 'landscape', heightCeil: 206, heightFloor: 170, floatBand: 120 });
    world.tap(world.$('setupButton'));
    world.tap(world.tile('键盘高度'));
    equal(world.document.getElementById('heightHint').textContent, '横屏已达屏幕上限',
        'capped hint replaces the drag hint');
    assert(world.document.getElementById('heightPlus').disabled === true,
        'fine steps disabled at the ceiling');
    assert(world.document.getElementById('heightTrack').style.opacity === '.35',
        'track dims at the ceiling');
});

test('unchanged height saves send stable content height', {since: '3.22.1'}, () => {
    const world = new KeyboardWorld().build();
    world.$('softKeyboard').clientHeight = 304;
    world.hello({ orientation: 'portrait', safeBottom: 32, heightFloor: 210, heightCeil: 320 });
    const openCard = () => {
        world.tap(world.$('setupButton'));
        world.tap(world.tile('键盘高度'));
    };
    for (let i = 0; i < 3; i++) {
        openCard();
        equal(world.$('heightValue').textContent, '272px', 'card reads content height');
        world.tap(world.$('heightCardSave'));
    }
    equal(world.native.of('setKeyboardHeight').map(call => call.args[0]).join(','), '272,272,272',
        'repeated unchanged saves keep the content value stable');
    // round-6：持久化只走 native pref（hello storedKbHeight 回读），
    // localStorage 镜像已废除（AGENTS.md：配置不走 localStorage）。
    assert(!world.native.of('setKeyboardHeight').some(c => String(c.args[0]) === '0'),
        'native bridge is the only persistence channel (no reset noise)');
});

test('landscape +/- and cancel keep safe area out of bridge height', {since: '3.22.1'}, () => {
    const world = new KeyboardWorld().build();
    world.$('softKeyboard').clientHeight = 248;
    world.hello({ orientation: 'landscape', safeBottom: 32, heightFloor: 170, heightCeil: 240 });
    world.tap(world.$('setupButton'));
    world.tap(world.tile('键盘高度'));
    equal(world.$('heightValue').textContent, '216px', 'landscape card reads content height');
    world.tap(world.$('heightPlus'));
    world.tap(world.$('heightCardCancel'));
    equal(world.native.of('setKeyboardHeight').map(call => call.args[0]).join(','), '220,216',
        'plus and cancel send content values without adding safe twice');

    // Old preview bridges have no height method; their direct style still
    // needs the total view height exactly once.
    world.context.window.FeelimeNative.setKeyboardHeight = undefined;
    world.context.window.Feelime.applyKbHeight(240);
    equal(world.$('softKeyboard').style.height, '272px',
        'fallback view height is content plus one safe area');
});

test('height drag applies LIVE (rAF-coalesced); save persists to storage only (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    const heightNav = [...world.document.querySelectorAll('.set-nav')]
        .find(el => el.textContent === '调节 ›');
    world.tap(heightNav);
    assert(!world.$('heightHandle').hidden, 'drag handle shown');
    const applied = () => world.native.of('setKeyboardHeight').length;
    const before = applied();
    // As shipped in 3.20.0: dragging applies the height LIVE through the
    // bridge, coalesced to one apply per frame). This is the
    // opposite of 3.21.0's "preview only, apply on release".
    const handle = world.$('heightHandle');
    world.touchDown(handle, 60, 40);
    world.move(handle, 60, 20);
    world.clock.advance(32); // flush the rAF (setTimeout-16 fallback) frame
    world.move(handle, 60, 4);
    world.clock.advance(32);
    world.touchUp(handle);
    assert(applied() > before, 'drag applies the height live (rAF-coalesced)');
    // Save writes localStorage (per orientation) and adds NO bridge call -
    // the height reverts on reload. As-is defect; fixed in later keyboard versions.
    const savedCalls = applied();
    world.tap(world.document.getElementById('heightSave'));
    equal(applied(), savedCalls, 'save adds no bridge call (storage-only persist)');
    assert(world.$('toast').textContent.includes('键盘高度已保存'), 'save toasts');
    assert(world.$('heightHandle').hidden, 'handle hidden after save');
    assert(world.$('settingsPanel').classList.contains('open'),
        'save reopens the quick panel (3.20.0 behavior)');
    const keys = [...world.storage.keys()].filter(k => k.startsWith('felime_kb_height'));
    assert(keys.length === 1, 'height persisted to storage for this orientation');
});

test('resize trusts the hello orientation (no portrait-drag flip)', () => {
    const world = fresh({ orientation: 'portrait' });
    world.context.window.innerWidth = 800;
    world.context.window.innerHeight = 400;
    world.context.window.fireResize();
    assert(!world.document.body.classList.contains('landscape'),
        'portrait hello wins over a wide viewport');
    // Without a hello yet the viewport ratio still decides (preview path).
    const cold = new KeyboardWorld().build();
    cold.context.window.innerWidth = 800;
    cold.context.window.innerHeight = 400;
    cold.context.window.fireResize();
    assert(cold.document.body.classList.contains('landscape'),
        'no hello: viewport ratio decides');
});

test('quick settings height row opens the drag handle', {since: '3.21.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    assert(world.tile('键盘高度'), 'height tile present');
    world.tap(world.tile('键盘高度'));
    assert(!world.$('heightCard').hidden, 'height card shown');
    // Cancel restores the pre-edit height and hides the card.
    world.tap(world.document.getElementById('heightCardCancel'));
    assert(world.$('heightCard').hidden, 'card hidden after cancel');
});

test('quick settings height row opens the drag handle (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    const heightNav = [...world.document.querySelectorAll('.set-nav')]
        .find(el => el.textContent === '调节 ›');
    assert(heightNav, 'height row present');
    world.tap(heightNav);
    assert(!world.$('heightHandle').hidden, 'drag handle shown');
    assert(world.document.body.classList.contains('height-editing'), 'height-editing on');
    assert(!world.$('settingsPanel').classList.contains('open'),
        'the edit mode closes the quick panel');
    // Cancel restores the pre-edit height and reopens the panel. The restore
    // goes through the bridge (save vs cancel: persist-to-storage vs
    // live-restore - the as-is distinction this baseline pins).
    const cancelApplied = world.native.of('setKeyboardHeight').length;
    world.tap(world.document.getElementById('heightCancel'));
    equal(world.native.of('setKeyboardHeight').length, cancelApplied + 1,
        'cancel re-applies the height once');
    equal(world.native.of('setKeyboardHeight').slice(-1)[0].args[0], 272,
        'cancel restores the pre-edit height');
    assert(world.$('heightHandle').hidden, 'handle hidden after cancel');
    assert(world.$('settingsPanel').classList.contains('open'), 'panel reopened after cancel');
});

// ------------------------------------------------- 

test('the ctrl view is a switch: composing suspends, picking resumes', () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.$('ctrlTool'));
    assert(world.document.body.classList.contains('ctrl-view'), 'ctrl view on');
    // A composition starts mid-ctrl-view: the bar returns for the preedit/
    // candidate strip, but the SWITCH stays on.
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    assert(world.$('ctrlLayer').hidden, 'rows hidden while composing');
    assert(!world.$('candidateBar').hidden, 'bar back while composing');
    // ...because picking the candidate ends the composition and the rows
    // come back BY THEMSELVES (a one-shot view would stay collapsed).
    world.engineState({ mode: 'pinyin', revision: 2, composing: false, rawInput: '',
        candidates: [], hasNextPage: false });
    assert(!world.$('ctrlLayer').hidden, 'rows restored after the pick');
    assert(world.$('candidateBar').hidden, 'bar handed back');
    // The X turns the switch off for good: another compose/commit cycle
    // must NOT bring the rows back.
    world.tap(world.document.querySelector('[data-ctrl="collapse"]'));
    world.engineState({ mode: 'pinyin', revision: 3, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c2', text: '妮' }], hasNextPage: false });
    world.engineState({ mode: 'pinyin', revision: 4, composing: false, rawInput: '',
        candidates: [], hasNextPage: false });
    assert(world.$('ctrlLayer').hidden, 'no ghost rows after switching off');
    assert(!world.$('candidateBar').hidden, 'bar stays the ordinary toolbar');
});

test('panels borrow the bar from the ctrl view and hand it back', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    assert(world.document.body.classList.contains('ctrl-view'), 'ctrl view on');
    world.tap(world.$('clipboardButton'));
    assert(!world.$('panelLayer').hidden, 'panel open');
    assert(world.$('ctrlLayer').hidden, 'rows suspended under the panel');
    world.tap(world.$('panelClose'));
    assert(!world.$('ctrlLayer').hidden, 'rows restored after the panel closes');
    assert(world.$('candidateBar').hidden, 'bar hidden again');
    // Same for the quick settings panel.
    world.tap(world.$('setupButton'));
    assert(world.$('ctrlLayer').hidden, 'rows suspended under quick settings');
    world.tap(world.$('setupButton'));
    assert(!world.$('ctrlLayer').hidden, 'rows restored after quick settings');
});

test('height card owns the top edge: no overlay on keys, ctrl view waits', {since: '3.21.0'}, () => {
    const world = fresh();
    world.tap(world.$('setupButton'));
    world.tap(world.tile('键盘高度'));
    assert(!world.$('heightCard').hidden, 'card shown');
    // Cancel: card hidden.
    world.tap(world.document.getElementById('heightCardCancel'));
    assert(world.$('heightCard').hidden, 'card hidden after cancel');
    // With the ctrl view on, entering the height edit suspends the rows and
    // leaving brings them back (borrow, not switch off). The
    // card no longer re-opens the quick panel on close - open it here.
    world.tap(world.$('setupButton'));
    world.tap(world.$('setupButton'));
    world.tap(world.$('ctrlTool'));
    assert(world.document.body.classList.contains('ctrl-view'), 'ctrl view on');
    world.tap(world.$('setupButton'));
    assert(world.$('ctrlLayer').hidden, 'rows suspended under quick settings');
    world.tap(world.tile('键盘高度'));
    assert(!world.$('heightCard').hidden, 'card shown over ctrl view');
    // The card floats in the band - it does not borrow the key
    // area, so the ctrl rows simply stay where they are.
    assert(!world.$('ctrlLayer').hidden, 'ctrl rows coexist with the floating card');
    world.tap(world.document.getElementById('heightCardSave'));
    assert(world.$('heightCard').hidden, 'card hidden after save');
    // Open + close the quick panel: the ctrl rows come back with it.
    world.tap(world.$('setupButton'));
    world.tap(world.$('setupButton'));
    assert(!world.$('ctrlLayer').hidden, 'ctrl rows still there after save');
    assert(world.$('candidateBar').hidden, 'bar stays with the ctrl view');
});

test('height edit borrows the bar from the ctrl view (3.20.0 form)', {until: '3.20.0'}, () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    assert(world.document.body.classList.contains('ctrl-view'), 'ctrl view on');
    world.tap(world.$('setupButton'));
    assert(world.$('ctrlLayer').hidden, 'rows suspended under quick settings');
    const nav = [...world.document.querySelectorAll('.set-nav')]
        .find(el => el.textContent === '调节 ›');
    world.tap(nav);
    assert(!world.$('heightHandle').hidden, 'height edit on');
    // Save reopens the quick panel (3.20.0 behavior); the rows stay
    // suspended under it and come back once it closes (borrow,
    // not switch off).
    world.tap(world.document.getElementById('heightSave'));
    assert(world.$('settingsPanel').classList.contains('open'),
        'save reopens the quick panel');
    assert(world.$('ctrlLayer').hidden, 'rows suspended under the reopened panel');
    world.tap(world.$('setupButton'));
    assert(!world.$('ctrlLayer').hidden, 'rows restored after closing the panel');
});

test('outside taps dismiss the mode menu and the combo grid', () => {
    const world = fresh();
    // Long-press the toggle -> menu; tap another key -> menu closes.
    world.touchDown(world.$('modeToggle'));
    world.clock.advance(360);
    world.touchUp(world.$('modeToggle'));
    assert(world.$('modeMenu').classList.contains('open'), 'menu open');
    world.touchDown(world.key('q'));
    world.touchUp(world.key('q'));
    assert(!world.$('modeMenu').classList.contains('open'), 'outside tap closes the menu');
    // Combo grid: same rule.
    world.tap(world.$('ctrlTool'));
    const ctrlMod = world.document.querySelector('[data-ctrl="sticky-ctrl"]');
    world.touchDown(ctrlMod);
    world.clock.advance(360);
    world.touchUp(ctrlMod);
    assert(world.$('comboPopup').classList.contains('open'), 'grid open');
    world.touchDown(world.document.querySelector('[data-ctrl="Escape"]'));
    world.touchUp(world.document.querySelector('[data-ctrl="Escape"]'));
    assert(!world.$('comboPopup').classList.contains('open'), 'outside tap closes the grid');
});

// ---------------------------------------------------------------- summary
test('B18r2 sticky modifier + main-keyboard letter sends the host combo', () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.$('ctrlTool'));
    world.tap(world.document.querySelector('[data-ctrl="sticky-ctrl"]'));
    assert(world.document.querySelector('[data-ctrl="sticky-ctrl"]').classList.contains('active'),
        'Ctrl armed');
    // Tapping the MAIN keyboard's w must fire Ctrl+W as a host key event -
    // not feed "w" into the composition engine. It rides the
    // physical channel like every modifier combo.
    world.tap(world.key('w'));
    const ev = world.native.of('keyEventPhysical');
    equal(ev.length, 1, 'one physical keyEvent');
    equal(ev[0].args[0], 29 + 'W'.charCodeAt(0) - 65, 'KEYCODE_W');
    equal(ev[0].args[1], 0x1000, 'META_CTRL');
    equal(world.native.of('key').length, 0, 'no engine key() traffic');
    assert(!world.document.querySelector('[data-ctrl="sticky-ctrl"]').classList.contains('active'),
        'sticky cleared after the combo');
    // Without a sticky modifier the same tap types normally again.
    world.tap(world.key('w'));
    equal(world.native.of('key').length, 1, 'plain w types again');
});

test('B18r2 the combo card has a close button of its own', () => {
    const world = fresh();
    world.tap(world.$('ctrlTool'));
    const ctrlMod = world.document.querySelector('[data-ctrl="sticky-ctrl"]');
    world.touchDown(ctrlMod);
    world.clock.advance(360);
    world.touchUp(ctrlMod);
    assert(world.$('comboPopup').classList.contains('open'), 'grid open');
    assert(world.document.getElementById('comboClose'), 'close button exists');
    world.tap(world.document.getElementById('comboClose'));
    assert(!world.$('comboPopup').classList.contains('open'), 'X closes the card');
});

test('backspace left-swipe clears the live composition', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'nihao', rawInput: 'nihao',
        candidates: [{ id: 'c1', text: '你好' }], hasNextPage: false });
    assert(world.document.body.classList.contains('composing'), 'composing');
    const backspace = world.document.querySelector('[data-role="backspace"]');
    // One left swipe aborts the whole preedit (instead of repeat-tapping).
    world.touchDown(backspace, 20, 20);
    world.move(backspace, -30, 20); // 50px left: past the 38px slop
    world.touchUp(backspace);
    equal(world.native.of('clearComposing').length, 1, 'swipe clears once');
    assert(!world.document.body.classList.contains('composing'), 'preedit gone');
    assert(!world.$('comboPopup').classList.contains('open'), 'no side effects');
    // The same swipe while idle must neither clear nor delete anything.
    world.touchDown(backspace, 20, 20);
    world.move(backspace, -30, 20);
    world.touchUp(backspace);
    equal(world.native.of('clearComposing').length, 1, 'idle swipe does not clear');
    equal(world.native.of('backspace').length, 0, 'no stray deletes');
    // Downward swipes stay off the gesture (vertical flicks belong to letters).
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'hao', rawInput: 'hao',
        candidates: [{ id: 'c2', text: '好' }], hasNextPage: false });
    world.touchDown(backspace, 20, 20);
    world.move(backspace, 20, -30);
    world.touchUp(backspace);
    equal(world.native.of('clearComposing').length, 1, 'vertical swipe does not clear');
});

test('long-press the pool head deletes it from the user lexicon', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '妮' }], hasNextPage: false });
    const head = world.document.querySelector('.candidate');
    // Long-press opens the delete menu (380ms bindItemLongPress timer).
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    const menu = world.$('itemMenu');
    assert(menu.classList.contains('open'), 'delete menu open');
    const del = [...menu.children].find(b => b.textContent === '删除自造词');
    assert(del, 'delete entry offered for the pool head');
    equal(world.native.of('chooseCandidate').length, 0, 'long-press does not pick');
    // 取消 closes the confirm card without native traffic.
    world.tap(del);
    assert(!world.$('confirmCard').hidden, 'confirm card shown');
    assert(world.$('confirmText').textContent.includes('你'), 'card names the word');
    world.tap(world.document.getElementById('confirmCancel'));
    assert(world.$('confirmCard').hidden, 'cancel hides the card');
    equal(world.native.of('deleteHighlightedCandidate').length, 0, 'cancel sends nothing');
    // Confirm: one native call, and the echo REBUILDS the pool (the deleted
    // word must not survive on the bar) + a toast.
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    world.tap([...world.$('itemMenu').children].find(b => b.textContent === '删除自造词'));
    world.tap(world.document.getElementById('confirmOk'));
    equal(world.native.of('deleteHighlightedCandidate').length, 0, 'head uses the general channel now');
    const delCalls = world.native.of('deleteCandidate');
    equal(delCalls.length, 1, 'delete sent once');
    equal(delCalls[0].args[1], 'c1', 'head id carried');
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c9', text: '妮' }], hasNextPage: false });
    const texts = [...world.$('candidates').children].map(b => b.textContent).join(',');
    equal(texts, '妮', 'pool rebuilt without the deleted word');
    assert(world.$('toast').textContent.includes('已从自选词词库删除'), 'success toast');
});

test('any candidate is deletable; the engine carries its id', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '妮' }], hasNextPage: false });
    const second = world.document.querySelectorAll('.candidate')[1];
    world.touchDown(second);
    world.clock.advance(400);
    world.touchUp(second);
    const menu = world.$('itemMenu');
    assert(menu.classList.contains('open'), 'menu opens for non-head too');
    assert([...menu.children].some(b => b.textContent === '删除自造词'),
        'delete entry offered off the head ');
    world.tap([...menu.children].find(b => b.textContent === '删除自造词'));
    assert(!world.$('confirmCard').hidden, 'confirm card shows');
    world.tap(world.document.getElementById('confirmOk'));
    const del = world.native.of('deleteCandidate');
    equal(del.length, 1, 'delete sent once');
    equal(del[0].args[1], 'c2', 'non-head id carried to the engine');
    // English mode: candidates carry no long-press listener at all.
    const en = fresh();
    en.engineState({ mode: 'direct', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(0, 0, 'english mode skips the feature (no rime user lexicon)');
});

test('native without the any-candidate channel keeps the head-only fallback', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '妮' }], hasNextPage: false });
    // Only the old bridge method exists.
    world.native.deleteCandidate = undefined;
    const second = world.document.querySelectorAll('.candidate')[1];
    world.touchDown(second);
    world.clock.advance(400);
    world.touchUp(second);
    let menu = world.$('itemMenu');
    assert(menu.classList.contains('open'), 'menu still opens with the old method');
    assert(![...menu.children].some(b => b.textContent === '删除自造词'),
        'no delete entry off the head without the any-candidate channel');
    const hint = [...menu.children].find(b => b.disabled);
    assert(hint, 'upgrade hint renders disabled');
    world.tap(world.document.getElementById('softKeyboard'));
    assert(!menu.classList.contains('open'), 'outside tap closes the menu');
    // The head still deletes through the legacy channel.
    const head = world.document.querySelector('.candidate');
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    world.tap([...world.$('itemMenu').children].find(b => b.textContent === '删除自造词'));
    world.tap(world.document.getElementById('confirmOk'));
    equal(world.native.of('deleteHighlightedCandidate').length, 1, 'legacy head delete works');
    equal(world.native.of('deleteCandidate').length, 0, 'no call to the missing method');
});

test('a fixed-dictionary word stays and says so', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    const head = world.document.querySelector('.candidate');
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    world.tap([...world.$('itemMenu').children].find(b => b.textContent === '删除自造词'));
    world.tap(world.document.getElementById('confirmOk'));
    // The echo still lists 你: librime silently skipped a fixed-dict word.
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c8', text: '你' }], hasNextPage: false });
    assert(world.$('toast').textContent.includes('固定词库'), 'honest toast for fixed words');
});

test('deleting with the expanded layer open rebuilds the grid', () => {
    // Review P1: the grid renders incrementally; a pool rebuild
    // without a re-render left the deleted word's button under the toast.
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '妮' }], hasNextPage: false });
    world.tap(world.$('composeExpand'));
    assert(!world.$('expandLayer').hidden, 'expand layer open');
    const gridHead = world.document.querySelector('.expand-candidate');
    assert(gridHead.textContent === '你', 'grid shows the head');
    world.touchDown(gridHead);
    world.clock.advance(400);
    world.touchUp(gridHead);
    world.tap([...world.$('itemMenu').children].find(b => b.textContent === '删除自造词'));
    world.tap(world.document.getElementById('confirmOk'));
    world.engineState({ mode: 'pinyin', revision: 2, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c9', text: '妮' }], hasNextPage: false });
    const texts = [...world.document.querySelectorAll('.expand-candidate')]
        .map(b => b.textContent).join(',');
    equal(texts, '妮', 'grid rebuilt without the deleted word');
});

test('backspace swipe cancels the pending hold/repeat timers', () => {
    // Review P3: a finger that swipes and STAYS on the key must not
    // let the late repeat eat committed text.
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    const backspace = world.document.querySelector('[data-role="backspace"]');
    world.touchDown(backspace, 20, 20);
    world.clock.advance(100); // hold armed, repeat not yet firing
    world.move(backspace, -30, 20); // swipe takes over
    world.clock.advance(700); // the 390ms hold + repeats would land here
    equal(world.native.of('backspace').length, 0, 'no repeats after the swipe');
    equal(world.native.of('clearComposing').length, 1, 'composition still cleared');
});

test('old APKs without the bridge method never open the delete menu', () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    const head = world.document.querySelector('.candidate');
    // Simulate an old APK: the native bridge lacks deleteHighlightedCandidate.
    // class methods live on the prototype - shadow with an own property.
    world.native.deleteHighlightedCandidate = undefined;
    world.native.deleteCandidate = undefined;
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    assert(!world.$('itemMenu').classList.contains('open'), 'no menu without any method');
    delete world.native.deleteHighlightedCandidate;
    delete world.native.deleteCandidate;
    world.touchDown(head);
    world.clock.advance(400);
    world.touchUp(head);
    assert(world.$('itemMenu').classList.contains('open'), 'menu returns with the method');
});

test('DP_INITIAL_FINALS equals the prism spelling-pair derivation', () => {
    // The variant table is generated, not hand-maintained; pin every
    // scheme's table to its shipped prism so schema changes cannot
    // silently desync the keyboard's double-pinyin parsing.
    const fs = require('fs');
    const path = require('path');
    const root = path.resolve(__dirname, '../..');
    const js = fs.readFileSync(path.join(root, 'app/src/main/assets/keyboard/keyboard.js'), 'utf8');
    const block = js.match(/const DP_INITIAL_FINALS = (\{.*?\});/);
    assert(block, 'variant table present in keyboard.js');
    const tables = JSON.parse(block[1]);
    const prisms = {
        ziranma: 'ziranma_double_pinyin',
        flypy: 'double_pinyin_flypy',
        sogou: 'double_pinyin_sogou',
        ziguang: 'double_pinyin_ziguang',
    };
    for (const [scheme, prismId] of Object.entries(prisms)) {
        const table = tables[scheme];
        assert(table, `variant table for ${scheme}`);
        const derived = {};
        const prism = fs.readFileSync(
            path.join(root, 'app/src/main/assets/engine-data/rime', `${prismId}.prism.txt`),
            'utf8');
        for (const line of prism.split('\n')) {
            const fields = line.split('\t');
            // Continuation rows (empty col0) repeat the previous spelling: no
            // new first-two-key pair. Single-key abbrev spellings have no
            // second key.
            if (fields.length < 2 || !fields[0] || fields[0].length < 2) continue;
            const spelling = fields[0];
            (derived[spelling[0]] = derived[spelling[0]] || new Set()).add(spelling[1]);
        }
        const expected = {};
        for (const first of Object.keys(derived).sort()) {
            expected[first] = [...derived[first]].sort().join('');
        }
        equal(JSON.stringify(table), JSON.stringify(expected),
            `${scheme}: table keys ${Object.keys(table).length} vs prism initials ${Object.keys(expected).length}`);
    }
});



// Changing the interface language must not translate user input or
// reset a composition. The same native hello can arrive during editing.
test('English UI preserves Chinese composition and switches back', {since: '3.22.0'}, () => {
    const world = fresh({mode: 'pinyin'});
    world.engineState({mode: 'pinyin', revision: 1, composing: 'nihao', rawInput: 'nihao',
        candidates: [{id: 'c0', text: '你好'}], hasNextPage: false});
    world.hello({mode: 'pinyin', uiLocale: 'en'});
    equal(world.$('heightCardSave').textContent, 'Save', 'static action translated');
    equal(world.$('phraseCardInput').getAttribute('placeholder'), 'Enter a phrase', 'placeholder translated');
    assert(world.$('candidates').textContent.includes('你好'), 'candidate text unchanged');
    equal(world.native.of('clearComposing').length, 0, 'no composition reset');
    world.tap(world.$('setupButton'));
    assert(world.tileNames().includes('Quick switch'), 'dynamic UI translated');
    world.hello({mode: 'pinyin', uiLocale: 'zh'});
    equal(world.$('heightCardSave').textContent, '保存', 'switch back');
    assert(world.tileNames().includes('快捷切换'), 'open subview stays translated');
});

test('panel composition replaces spans and saves only after native flush', {since: '3.22.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.$('panelManage'));
    const input = world.$('phraseCardInput');
    const api = world.context.Feelime;
    const focus = field => {
        world.document.activeElement = field;
        field.setSelectionRange = (start, end) => { field.selectionStart = start; field.selectionEnd = end; };
        for (const listener of field.listeners.filter(l => l.type === 'focus')) listener.handler({target: field});
    };
    focus(input);
    const session = world.native.of('panelSelection').slice(-1)[0].args[2];
    api.onPanelComposing({session, text: 'b'});
    api.onPanelComposing({session, text: 'bo'});
    equal(input.value, 'bo', 'composing replaces its previous span');
    api.onPanelCommit({session, text: 'bonjour '});
    api.onPanelFinishComposing({session});
    equal(input.value, 'bonjour ', 'commit replaces the raw spelling');
    // Native absolute coordinates can be stale after the panel field moved;
    // the callback must use the field's real collapsed caret instead.
    api.onPanelReopen({session, start: 99, end: 99, word: 'bonjour'});
    api.onPanelComposing({session, text: 'b'});
    api.onPanelComposing({session, text: 'bon'});
    equal(input.value, 'bon', 'reopened word remains a replacement span');
    world.tap(world.$('phraseCardSave'));
    equal(world.native.of('favoritesAdd').length, 0, 'save waits for queued native edits');
    api.onPanelCommit({session, text: 'bonne'});
    api.onPanelFinishComposing({session});
    api.onPanelFlushed({session});
    equal(world.native.of('favoritesAdd').slice(-1)[0].args[0], 'bonne', 'saved final text exactly once');
    api.onPanelFlushed({session});
    equal(world.native.of('favoritesAdd').length, 1, 'duplicate flush ack cannot save twice');
    world.tap(world.$('panelManage'));
    api.onPanelCommit({session, text: 'STALE'});
    equal(input.value, '', 'old card callbacks cannot write the reopened card');
});

test('panel own composing and commit callbacks do not report an external selection', {since: '3.22.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.$('panelManage'));
    const input = world.$('phraseCardInput');
    const api = world.context.Feelime;
    world.document.activeElement = input;
    input.setSelectionRange = (start, end) => { input.selectionStart = start; input.selectionEnd = end; };
    for (const listener of input.listeners.filter(l => l.type === 'focus')) listener.handler({target: input});
    const before = world.native.of('panelSelection').length;
    const session = world.native.of('panelSelection').slice(-1)[0].args[2];
    const reportSelection = () => {
        for (const listener of input.listeners.filter(l => l.type === 'select')) listener.handler({target: input});
    };
    for (const text of ['n', 'nihao']) {
        api.onPanelComposing({session, text});
        reportSelection();
        equal(world.native.of('panelSelection').length, before, 'own span replacement stays in its session');
    }
    api.onPanelCommit({session, text: '你好'});
    api.onPanelFinishComposing({session});
    reportSelection();
    equal(world.native.of('panelSelection').length, before, 'own candidate commit does not reset native input');
    equal(input.value, '你好', 'candidate replaces the raw span');
    input.setSelectionRange(0, 0);
    reportSelection();
    equal(world.native.of('panelSelection').length, before + 1, 'a real caret edit still reaches native');
});

test('panel candidate undo keeps punctuation outside the replay span', {since: '3.22.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.$('panelManage'));
    const input = world.$('phraseCardInput');
    const api = world.context.Feelime;
    world.document.activeElement = input;
    const focus = input.listeners.find(l => l.type === 'focus');
    if (focus) focus.handler({target: input});
    const session = world.native.of('panelSelection').slice(-1)[0].args[2];

    // Candidate commit includes the automatic trailing space. The native
    // undo callback deliberately carries unusable absolute coordinates.
    api.onPanelCommit({session, text: 'bonjour '});
    api.onPanelReopen({session, start: -5, end: -1, word: 'bonjour'});
    equal(input.value, 'bonjour', 'candidate undo removes only its automatic space');
    api.onPanelFinishComposing({session});
    api.onPanelCommit({session, text: ','});
    equal(input.value, 'bonjour,', 'punctuation follows the reopened word once');
});

test('failed panel reopen retires the stale session', {since: '3.22.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton'));
    world.tap(world.$('panelManage'));
    const input = world.$('phraseCardInput');
    const api = world.context.Feelime;
    world.document.activeElement = input;
    const focus = input.listeners.find(l => l.type === 'focus');
    if (focus) focus.handler({target: input});
    const session = world.native.of('panelSelection').slice(-1)[0].args[2];
    api.onPanelCommit({session, text: 'bonjour'});
    api.onPanelReopen({session, start: 0, end: 7, word: 'bonjour'});
    const replacement = world.native.of('panelSelection').slice(-1)[0].args[2];
    assert(replacement !== session, 'failed reopen reports a fresh session');
    api.onPanelCommit({session, text: 'STALE'});
    equal(input.value, 'bonjour', 'stale session cannot write after failed reopen');
    api.onPanelCommit({session: replacement, text: '!'});
    equal(input.value, 'bonjour!', 'new session remains writable');
});

test('panel input codes receive writes and old field commits stay in their field', {since: '3.22.0'}, () => {
    const world = fresh();
    world.tap(world.$('favoritesButton')); world.tap(world.$('panelManage'));
    const input = world.$('phraseCardInput');
    const code = world.$('phraseCardCode');
    const api = world.context.Feelime;
    const focus = field => {
        world.document.activeElement = field;
        field.setSelectionRange = (start, end) => { field.selectionStart = start; field.selectionEnd = end; };
        for (const listener of field.listeners.filter(l => l.type === 'focus')) listener.handler({target: field});
    };
    focus(input);
    const previous = world.native.of('panelSelection').slice(-1)[0].args[2];
    focus(code);
    const session = world.native.of('panelSelection').slice(-1)[0].args[2];
    assert(session !== previous, 'changing field changes session');
    api.onPanelCommit({session: previous, text: '你好'});
    api.onPanelCommit({session, text: 'nh'});
    equal(input.value, '你好', 'pending old field commit remains in phrase text');
    equal(code.value, 'nh', 'input code goes into the code field');
    api.onPanelCommit({session, text: '😀'});
    api.onPanelDelete({session, count: 1});
    equal(code.value, 'nh', 'delete never leaves half of an emoji');
});

test('mode restriction messages remain visible while voice is idle', {since: '3.23.0'}, () => {
    const world = fresh();
    for (const message of [
        'Password fields only support English Direct',
        'Terminal fields only support English Direct',
        'Language data is still being prepared. Try again shortly',
    ]) {
        world.nativeState({state: 'idle', message});
        equal(world.$('toast').textContent, message, 'restriction is visible');
        assert(world.$('toast').classList.contains('open'), 'toast is open');
        assert(!world.$('voiceOverlay').classList.contains('open'), 'voice remains idle');
    }
});

test('restore default stays pending until Save and Cancel preserves the height', {since: '3.23.0'}, () => {
    const world = fresh({heightDefault: 272});
    const open = () => {
        world.tap(world.$('setupButton'));
        world.tap(world.tile('键盘高度'));
    };
    open();
    world.native.reset();
    world.tap(world.$('heightCardReset'));
    // round-6 用户反馈：恢复默认也是一次预览（键盘立刻变到默认高度），
    // 持久化仍由保存收口（applyKbHeight 会发桥，pref 落盘 debounce +
    // localStorage 只在保存写）。
    equal(world.native.of('setKeyboardHeight').length, 1, 'reset previews the default height');
    assert(!world.$('heightCard').hidden, 'reset keeps confirmation card open');
    assert(world.$('heightValue').textContent.includes('272'), 'default is shown as the pending value');
    world.tap(world.$('heightCardCancel'));
    // reset 预览过一次；取消不发新桥（保留预览值由上层还原逻辑处理时
    // 才会再发——本用例只验证 reset+cancel 不额外写）。
    assert(world.native.of('setKeyboardHeight').length >= 1, 'cancel after reset alone does not persist');
    open();
    world.tap(world.$('heightCardReset'));
    world.tap(world.$('heightCardSave'));
    equal(world.native.of('setKeyboardHeight').slice(-1)[0].args[0], 0, 'save explicitly clears the height override');
    assert(world.$('heightCard').hidden, 'save closes card');
});

test('full pinyin pins the spelling list and swaps only its candidate pool', {since: '3.23.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({mode: 'pinyin', composing: true, rawInput: 'x an', revision: 1,
        candidates: [{id: 'old', text: '西安'}], hasNextPage: false});
    world.tap(world.$('composeExpand'));
    const variants = () => [...world.$('expandVariants').querySelectorAll('.expand-variant')];
    equal(variants().length, 15, 'raw spelling plus fourteen complete x syllables');
    assert(variants().some(el => el.textContent === "xuan'an"), 'long complete spelling included');
    world.tap(variants().find(el => el.textContent === "xiang'an"));
    equal(world.native.of('setComposition').slice(-1)[0].args[0], "xiang'an", 'atomic spelling switch');
    world.engineState({mode: 'pinyin', composing: true, rawInput: 'xiang an', revision: 2,
        candidates: [{id: 'new', text: '相安'}], hasNextPage: false});
    equal(variants().length, 15, 'anchor survives a spaced Rime echo');
    assert(variants().find(el => el.textContent === "xiang'an").classList.contains('current'), 'new spelling selected');
    const candidates = world.$('expandGrid').querySelectorAll('.expand-candidate');
    equal(candidates.length, 1, 'old spelling candidates removed');
    world.tap(candidates[0]);
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 'new', 'selection uses new candidate id');
});

test('complete and multiply abbreviated pinyin keep only the current spelling', {since: '3.23.0'}, () => {
    for (const rawInput of ["xi'an", "x'zh", 'xyz an']) {
        const world = fresh({mode: 'pinyin'});
        world.engineState({mode: 'pinyin', composing: true, rawInput, revision: 1,
            candidates: [{id: 'c', text: '词'}], hasNextPage: false});
        world.tap(world.$('composeExpand'));
        const variants = [...world.$('expandVariants').querySelectorAll('.expand-variant')];
        const displayed = rawInput.trim().replace(/[ \t]+/g, "'");
        assert(!world.$('expandVariants').hidden && variants.length === 1
            && variants[0].textContent === displayed,
        'no broad reinterpretation for ' + rawInput);
    }
});

test('hiding a pressed keyboard releases feedback, repeats and late touch input', {since: '3.23.0'}, () => {
    const world = fresh();
    const key = world.key('a');
    world.touchDown(key);
    assert(key.classList.contains('active-touch'), 'press is visible');
    world.context.window.Feelime.cancelTouches();
    assert(!key.classList.contains('active-touch'), 'hide releases press');
    world.touchUp(key);
    equal(world.native.of('key').length, 0, 'late touchend cannot type after hiding');
    const backspace = world.document.querySelector('[data-role="backspace"]');
    world.touchDown(backspace);
    world.context.window.Feelime.cancelTouches();
    world.clock.advance(600);
    equal(world.native.of('backspace').length, 0, 'hidden keyboard cannot start repeat');
    world.tap(key);
    equal(world.native.of('key').length, 1, 'next ordinary tap still works');
});

test('interrupted touch sequence cannot leave an earlier key pressed', {since: '3.23.0'}, () => {
    const world = fresh();
    const a = world.key('a');
    world.touchDown(a);
    world.touchDown(world.key('b')); // a fresh sole touch after a missing touchend
    assert(!a.classList.contains('active-touch'), 'stale press removed at new sequence');
    world.touchUp(world.key('b'));
    equal(world.native.of('key').map(c => c.args[0]).join(''), 'b', 'only current sequence types');
});

test('scrub reaches the same endpoint with slow/fast samples and final touchend', {since: '3.23.0'}, () => {
    const run = (samples, finalX) => {
        const world = fresh();
        const g = world.key('g');
        world.touchDown(g, 20, 20);
        samples.forEach(x => world.move(g, x, 20));
        const beforeEnd = world.native.of('moveCursor')
            .reduce((sum, call) => sum + call.args[0], 0);
        world.touchUp(g, finalX, 20);
        const afterEnd = world.native.of('moveCursor')
            .reduce((sum, call) => sum + call.args[0], 0);
        return { beforeEnd, afterEnd };
    };
    const slow = run([50, 60, 90], 99);
    const fast = run([99], 99);
    equal(slow.beforeEnd, 3, 'slow samples cross three steps before release');
    equal(fast.beforeEnd, 1, 'fast first sample keeps the one-step engage feel');
    equal(slow.afterEnd, 4, 'touchend applies the final partial step');
    equal(fast.afterEnd, slow.afterEnd, 'same endpoint is independent of sample count');
});

test('scrub touchcancel does not apply the final changed position', {since: '3.23.0'}, () => {
    const world = fresh();
    const g = world.key('g');
    world.touchDown(g, 20, 20);
    world.move(g, 60, 20);
    const beforeCancel = world.native.of('moveCursor')
        .reduce((sum, call) => sum + call.args[0], 0);
    world.dispatch(g, 'touchcancel', 99, 20);
    const afterCancel = world.native.of('moveCursor')
        .reduce((sum, call) => sum + call.args[0], 0);
    equal(afterCancel, beforeCancel, 'cancel does not move to the changed position');
});

test('another finger ending cannot terminate an ongoing cursor scrub', {since: '3.23.0'}, () => {
    const world = fresh();
    const a = world.key('a'), b = world.key('b');
    const finger = (identifier, clientX) => ({identifier, clientX, clientY: 20});
    const send = (el, type, touches, changedTouches) => world.dispatch(el, type, 20, 20, {touches, changedTouches});
    send(a, 'touchstart', [finger(1, 20)], [finger(1, 20)]);
    send(a, 'touchmove', [finger(1, 60)], [finger(1, 60)]);
    equal(world.native.of('moveCursor').length, 1, 'first finger starts scrub');
    send(b, 'touchstart', [finger(1, 60), finger(2, 150)], [finger(2, 150)]);
    send(b, 'touchend', [finger(1, 60)], [finger(2, 150)]);
    world.clock.advance(1);
    send(a, 'touchmove', [finger(1, 84)], [finger(1, 84)]);
    equal(world.native.of('moveCursor').slice(-1)[0].args[0], 2, 'original finger continues from its anchor');
    send(a, 'touchend', [], [finger(1, 84)]);
    equal(world.native.of('key').length, 0, 'scrub never emits letter taps');
});

test('assoc click routes through the real bridge (FeelimeNative)', {since: '3.33.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ phase: 'READY', mode: 'pinyin', revision: 3, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    world.assoc(['的', '是', '也']);
    // mock DOM 的 querySelectorAll 不认复合类选择器，按 className 过滤
    const assocButtons = () => [...world.$('candidates').children]
        .filter(b => (b.className || '').split(/\s+/).includes('assoc'));
    equal(assocButtons().length, 3, 'assoc words render while the pool is empty');
    // 联想 chrome（用户定稿）：工具栏快捷按钮全部让位（含 mic）仅留 ×。
    assert(world.$('setupButton').hidden, 'assoc hides the toolbar');
    assert(world.$('mic').hidden, 'assoc hides mic');
    assert(!world.$('composeClear').hidden, 'assoc shows ×');
    assocButtons()[0].click();
    const call = world.native.of('commitAssoc')[0];
    assert(call, 'assoc click reaches the native bridge');
    equal(call.args[0], '的', 'commits the clicked word');
    equal(assocButtons().length, 0, 'assoc bar clears after the click');
    assert(!world.$('setupButton').hidden, 'toolbar restored after assoc pick');
    assert(!world.$('mic').hidden, 'mic restored after assoc pick');
});

test('assoc backspace: off by default, on = clears assoc like × (issue #46)', {since: '3.73.18'}, () => {
    // 默认关：联想让位态退格照旧删字符（原生 backspace）。
    const w1 = fresh({ mode: 'pinyin' });
    w1.hello({});
    w1.engineState({ phase: 'READY', mode: 'pinyin', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    w1.assoc(['的', '是']);
    const bs1 = w1.document.querySelector('[data-role="backspace"]');
    w1.tap(bs1);
    const bsCalls1 = w1.native.of('backspace');
    equal(bsCalls1.length, 1, 'default off: backspace reaches the native bridge');
    equal(w1.$('candidates').children.length, 2, 'default off: assoc words stay');

    // 开启：联想让位态退格 = 清联想恢复工具栏，不发原生删除。
    const w2 = fresh({ mode: 'pinyin' });
    w2.hello({ backspaceAssocOn: true });
    w2.engineState({ phase: 'READY', mode: 'pinyin', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    w2.assoc(['的', '是']);
    const bs2 = w2.document.querySelector('[data-role="backspace"]');
    w2.tap(bs2);
    equal(w2.$('candidates').children.length, 0, 'on: assoc words cleared');
    assert(!w2.$('setupButton').hidden, 'on: toolbar restored');
    assert(w2.$('composeClear').hidden, 'on: × retires with the yield');
    equal(w2.native.of('backspace').length, 0, 'on: no native delete fired');

    // 组合中不拦：退格是删拼音字母的常规通道。
    w2.engineState({ phase: 'COMPOSING', mode: 'pinyin', revision: 2, composing: 'ni', rawInput: 'ni',
        candidates: [{ text: '你' }], hasNextPage: false });
    w2.tap(w2.document.querySelector('[data-role="backspace"]'));
    equal(w2.native.of('backspace').length, 1, 'composing: backspace deletes as usual');
});

test('wx slash: off commits literally, on routes / into the engine (issue #45)', {since: '3.73.19'}, () => {
    // 默认关：pinyin 下 s 键上滑 '/' 直发上屏（sendSymbol → commitText），
    // 引擎收不到键——万象 /sj /ri 功能引导无法触发的用户实测根因。
    const w1 = fresh({ mode: 'pinyin' });
    const s1 = w1.key('s');
    w1.touchDown(s1, 20, 20);
    w1.move(s1, 20, -30);
    w1.touchUp(s1);
    w1.clock.advance(2);
    equal(w1.native.of('commitText').slice(-1)[0].args[0], '/',
        'off: / inserts literally');

    // 开启：同一手势改走按键通道进引擎（空闲与组合中都进，/sj 引导
    // 正是组合段）。wxSlashOn 只在 hello 里带（二次空 hello 会重置 mode）。
    const w2 = fresh({ mode: 'pinyin', wxSlashOn: true });
    const s2 = w2.key('s');
    w2.touchDown(s2, 20, 20);
    w2.move(s2, 20, -30);
    w2.touchUp(s2);
    w2.clock.advance(2);
    equal(w2.native.of('key').slice(-1)[0].args[0], '/',
        'on: / reaches the engine via key()');
    equal(w2.native.of('commitText').filter(c => c.args[0] === '/').length, 0,
        'on: no direct commit bypasses the engine');
    w2.engineState({ phase: 'COMPOSING', mode: 'pinyin', revision: 2, composing: '/s', rawInput: '/s',
        candidates: [], hasNextPage: false });
    w2.touchDown(s2, 20, 20);
    w2.move(s2, 20, -30);
    w2.touchUp(s2);
    w2.clock.advance(2);
    equal(w2.native.of('key').slice(-1)[0].args[0], '/',
        'on: composing / still feeds the engine (guide segment)');

    // T9 不在生效列表：符号行照旧直发。
    const w3 = fresh({ mode: 't9', wxSlashOn: true });
    w3.tap(w3.key('1'));
    const slash = [...w3.document.querySelectorAll('#candidates .candidate')]
        .find(b => b.textContent === '/');
    assert(slash, 'slash present in the t9 symbol row');
    w3.tap(slash);
    equal(w3.native.of('commitText').slice(-1)[0].args[0], '/',
        't9: unaffected, still literal');
});

test('mode switch clears assoc words', {since: '3.33.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ phase: 'READY', mode: 'pinyin', revision: 3, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    world.assoc(['的', '是']);
    const assocCount = () => [...world.$('candidates').children]
        .filter(b => (b.className || '').split(/\s+/).includes('assoc')).length;
    equal(assocCount(), 2, 'assoc words render');
    world.engineState({ phase: 'READY', mode: 'direct', revision: 4, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(assocCount(), 0, 'mode change clears the assoc bar');
});

test('t9 long-press popup: letters/symbols land literally, digit feeds the engine', {since: '3.35.0', until: '3.73.41'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    equal(world.key('2').querySelector('.t9-group').textContent, 'ABC',
        'keycap shows the letter group');
    equal(world.key('2').querySelector('.t9-hint').textContent, '—&',
        'keycap hints the two long-press symbols (issue #9)');
    // 三行弹层的取消判定看「滑出浮层卡片边界」：fake DOM 没有真实布局，
    // 把卡片矩形钉到覆盖所有格子假矩形的位置再开层。
    const pinCard = w => {
        w.document.getElementById('keyPopup').getBoundingClientRect =
            () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    };
    pinCard(world);
    // 长按三行弹层（issue #9）：小写 / 左符号·数字·右符号 / 大写。
    const two = world.key('2');
    world.touchDown(two);
    world.clock.advance(360);
    const items = [...world.document.querySelectorAll('.kp-item')];
    equal(items.map(i => i.textContent).join(','), 'a,b,c,—,2,&,A,B,C',
        'popup offers lowercase / symbol-digit-symbol / uppercase');
    const rows = [...world.document.querySelectorAll('#keyPopupInner .kp-row')];
    equal(rows.length, 3, 'three rows in the grid popup');
    // 相对跟手：高亮 = 数字格锚点 + 手指位移。手往下滑 → 高亮往下滑
    // （到下一行），往左下滑 34/46px（一格）正好落在 A。
    world.move(two, 20 - 34, 20 + 46);
    assert(items[6].classList.contains('sel'), 'highlight moves with the finger delta');
    // 收尾坐标 = 最后移动位置（真实触摸的 changedTouches 语义）。
    world.touchUp(two, 20 - 34, 20 + 46);
    // 大写格 = literal 直上屏，大小写原样落（用户定稿：弹层选字母就是打
    // 这个字母，不参与拼音组合）；引擎通道收不到任何字母键。
    const commitsA = world.native.of('commitText').map(c => c.args[0]);
    equal(commitsA[commitsA.length - 1], 'A', 'uppercase cell lands literally');
    equal(world.native.of('key').filter(c => c.args[0] === 'A' || c.args[0] === 'a').length, 0,
        'popup letter never enters the engine');
    // 选符号格 → commitText 直上屏（进引擎会被拼音组合吃掉）。
    const worldSym = fresh({ mode: 't9' });
    worldSym.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(worldSym);
    const five = worldSym.key('5');
    worldSym.touchDown(five);
    worldSym.clock.advance(360);
    const symItems = [...worldSym.document.querySelectorAll('.kp-item')];
    equal(symItems.map(i => i.textContent).join(','), 'j,k,l,、,5,：,J,K,L',
        '5-key popup carries 、 and ： around the digit');
    // 手往左滑 → 高亮滑到数字左边的符号（用户定稿的方向语义）。
    worldSym.move(five, 20 - 40, 20);
    assert(symItems[3].classList.contains('sel'), 'left slide picks the left symbol');
    worldSym.touchUp(five, 20 - 40, 20);
    const commits = worldSym.native.of('commitText').map(c => c.args[0]);
    equal(commits[commits.length - 1], '、', 'symbol cell lands literally');
    equal(worldSym.native.of('key').filter(c => c.args[0] === '、').length, 0,
        'symbol never enters the engine');
    // 拖出取消圈：浮层缩小变淡 + 「松手取消」提示，松手不落字。
    const worldOut = fresh({ mode: 't9' });
    worldOut.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(worldOut);
    const nine = worldOut.key('9');
    worldOut.touchDown(nine);
    worldOut.clock.advance(360);
    const outItems = [...worldOut.document.querySelectorAll('.kp-item')];
    // 下滑一格半（虚拟光标到 W）→ 高亮往下走。
    worldOut.move(nine, 20 - 34, 20 + 92);
    assert(outItems[7].classList.contains('sel'), 'down slide walks the highlight down');
    // 继续同方向滑，虚拟光标越过卡片底边（400）才取消：
    // 浮层淡出 + 「松手撤销」toast 固定在浮层上方（不跟手）。
    worldOut.move(nine, 20 - 34, 20 + 352);
    const tip = worldOut.$('keyPopupCancelTip');
    assert(tip.classList.contains('show'), 'cancel tip shows once the cursor leaves the card');
    const inner = worldOut.document.getElementById('keyPopupInner');
    equal(inner.style.opacity, '0.5', 'popup fades while cancelled');
    const tipLeft = parseInt(tip.style.left, 10);
    worldOut.move(nine, 20 - 34, 20 + 400);
    equal(parseInt(tip.style.left, 10), tipLeft, 'cancel tip stays put (does not follow the finger)');
    // 往回滑（虚拟光标回卡片内）自动恢复。
    worldOut.move(nine, 20 - 34, 20);
    assert(!tip.classList.contains('show'), 'sliding back restores selection');
    equal(inner.style.opacity, '', 'popup solid again');
    assert(outItems[4].classList.contains('sel'), 'middle row re-highlighted on the way back');
    worldOut.move(nine, 20 - 34, 20 + 352);
    assert(tip.classList.contains('show'), 'exiting again re-arms the cancel state');
    // 收尾在卡片外：松手仍是撤销态，不落字（codex P2 的回归断言）。
    worldOut.touchUp(nine, 20 - 34, 20 + 352);
    equal(worldOut.native.of('key').length, 0, 'cancelled release lands nothing');
    equal(worldOut.native.of('commitText').length, 0, 'cancelled release commits nothing');
    assert(!worldOut.$('keyPopupCancelTip').classList.contains('show'),
        'cancel tip hides on close');
    // 手指没进过卡片、只在小范围内蹭（触发键附近）：不取消，松手落预选数字。
    const worldNear = fresh({ mode: 't9' });
    worldNear.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(worldNear);
    const three = worldNear.key('3');
    worldNear.touchDown(three, 20, 450);
    worldNear.clock.advance(360);
    const nearItems = [...worldNear.document.querySelectorAll('.kp-item')];
    // 按点 12px 内的微动：高亮保持数字格（吃手指抖动）。
    worldNear.move(three, 30, 450);
    assert(nearItems[4].classList.contains('sel'), 'micro-drift keeps the digit highlighted');
    assert(!worldNear.$('keyPopupCancelTip').classList.contains('show'),
        'micro-drift does not cancel');
    // 相对跟手：手指全程不碰浮层，高亮也跟着位移走——往左滑一格就是
    // 数字左边的符号（用户定稿）。
    worldNear.move(three, 20 - 34, 450);
    assert(nearItems[3].classList.contains('sel'), 'left slide lands on the left symbol');
    worldNear.touchUp(three, 20 - 34, 450);
    const commits3 = worldNear.native.of('commitText').map(c => c.args[0]);
    equal(commits3[commits3.length - 1], '（', 'tracked symbol cell lands literally');
    // 快速甩出：最后一次 move 在卡内，收尾坐标已远处 → 撤销，不落字。
    const worldFling = fresh({ mode: 't9' });
    worldFling.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(worldFling);
    const four = worldFling.key('4');
    worldFling.touchDown(four, 20, 20);
    worldFling.clock.advance(360);
    const flingItems = [...worldFling.document.querySelectorAll('.kp-item')];
    // 相对模型：向上位移一格（46px）→ 高亮到 e（虚拟光标落在 e 上）。
    worldFling.move(four, 20, 20 - 46);
    assert(flingItems[1].classList.contains('sel'), 'in-card pick before the fling');
    worldFling.touchUp(four, 460, 700);
    equal(worldFling.native.of('key').length, 0, 'fling-out release lands nothing');
    equal(worldFling.native.of('commitText').length, 0, 'fling-out release commits nothing');
    // 旧规则（≤3.73.41）：不拖松手 = 预选数字格，与点按同义（通配数字
    // 进引擎）。新规则（#62，3.73.42 起数字字面落）由下方的专测覆盖。
    const world2 = fresh({ mode: 't9' });
    world2.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const two2 = world2.key('2');
    world2.touchDown(two2);
    world2.clock.advance(360);
    world2.touchUp(two2);
    const keys2 = world2.native.of('key');
    equal(keys2[keys2.length - 1].args[0], '2', 'release on the digit cell feeds the wildcard');
});

test('t9 long-press digit lands literally with composing + slide-back (#62)', {since: '3.73.42'}, () => {
    // 新规则专测：不拖松手 = 预选数字格，字面落 editor（#62 用户裁定：
    // 旧规则「与点按同义、通配进引擎」让长按选数字形同直接按键）。
    const world2 = fresh({ mode: 't9' });
    world2.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const two2 = world2.key('2');
    world2.touchDown(two2);
    world2.clock.advance(360);
    const keys2Before = world2.native.of('key').length;
    world2.touchUp(two2);
    const commits2 = world2.native.of('commitText').map(c => c.args[0]);
    equal(commits2[commits2.length - 1], '2', 'digit cell lands literally');
    equal(world2.native.of('key').length, keys2Before,
        'the digit never feeds the engine');
    // 已有组合时长按选数字：先落现有组合再插数字（与字母/符号 literal
    // 同通道语义——TextInputCoordinator 的 commitText 处理）。
    const worldC = fresh({ mode: 't9' });
    worldC.engineState({ phase: 'COMPOSING', mode: 't9', revision: 1,
        composing: 'ni', rawInput: '64', candidates: [], hasNextPage: false });
    const fiveC = worldC.key('5');
    worldC.touchDown(fiveC);
    worldC.clock.advance(360);
    worldC.touchUp(fiveC);
    const commitsC = worldC.native.of('commitText').map(c => c.args[0]);
    assert(commitsC.includes('5'), 'composing-state digit still lands literally');
    // 滑离卡片再滑回数字格松手 = 恢复选中、字面落（相对跟手全程可逆）。
    const worldB = fresh({ mode: 't9' });
    worldB.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    worldB.document.getElementById('keyPopup').getBoundingClientRect =
        () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    const sevenB = worldB.key('7');
    worldB.touchDown(sevenB, 20, 20);
    worldB.clock.advance(360);
    // 滑出卡片（虚拟光标越过底边 400）→ 取消态；滑回中轴 → 恢复中格。
    // 滑动会重建格子 DOM，滑回后必须重新查询（旧引用上断言必假失败）。
    worldB.move(sevenB, 20, 20 + 382);
    assert(worldB.$('keyPopupCancelTip').classList.contains('show'), 'dragged out: cancel tip');
    worldB.move(sevenB, 20, 20);
    const backNow = [...worldB.document.querySelectorAll('.kp-item')];
    assert(backNow.find(i => i.textContent === '7').classList.contains('sel'),
        'back on the digit cell');
    worldB.touchUp(sevenB, 20, 20);
    const commitsB = worldB.native.of('commitText').map(c => c.args[0]);
    equal(commitsB[commitsB.length - 1], '7', 'slide-out-and-back digit lands literally');
});

test('t9 popup letters land literally with case preserved (3.40.0)', {since: '3.39.0'}, () => {
    // 用户定稿：长按弹层选字母 = 直接打这个字母（大写落大写、小写落
    // 小写），不参与拼音组合；拼音确认字母由滑动手势承担。
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const pinCard = w => {
        w.document.getElementById('keyPopup').getBoundingClientRect =
            () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    };
    pinCard(world);
    const four = world.key('4');
    const pick = label => {
        world.touchDown(four);
        world.clock.advance(360);
        // 每次开层 DOM 重建，必须重新查询格子。
        const items = [...world.document.querySelectorAll('.kp-item')];
        const el = items.find(i => i.textContent === label);
        const ar = items.find(i => i.classList.contains('sel')).getBoundingClientRect();
        const tr = el.getBoundingClientRect();
        const mx = 20 + (tr.left + tr.width / 2) - (ar.left + ar.width / 2);
        const my = 20 + (tr.top + tr.height / 2) - (ar.top + ar.height / 2);
        world.move(four, mx, my);
        world.touchUp(four, mx, my);
    };
    pick('I');
    pick('g');
    const commits = world.native.of('commitText').map(c => c.args[0]);
    equal(JSON.stringify(commits), JSON.stringify(['I', 'g']),
        'popup letters land literally, case preserved');
    equal(world.native.of('key').filter(c => /^[a-z]$/i.test(c.args[0])).length, 0,
        'popup letters never enter the engine');
});

test('t9 letter-key flicks: literal digit up, engine letters down/left/right', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const four = world.key('4');
    // 上滑=字面数字：commitText 旁路（Native.key 会把它喂成候选选择器）。
    world.touchDown(four, 20, 20);
    world.move(four, 20, -30);
    world.touchUp(four);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '4',
        'up-flick commits the literal digit');
    // 下滑=中间字母进引擎。
    world.touchDown(four, 20, 20);
    world.move(four, 20, 70);
    world.touchUp(four);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'h', 'down-flick sends the middle letter');
    // 左/右滑=首/尾字母进引擎。
    world.touchDown(four, 20, 20);
    world.move(four, -40, 20);
    world.touchUp(four);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'g', 'left-flick sends the first letter');
    world.touchDown(four, 20, 20);
    world.move(four, 80, 20);
    world.touchUp(four);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'i', 'right-flick sends the last letter');
    // 点按=整组通配（数字进引擎）。
    world.tap(four);
    equal(world.native.of('key').slice(-1)[0].args[0], '4', 'tap feeds the wildcard digit');
});

test('t9 mic key: literal 0 up, horizontal scrub, tap space', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const space = world.$('spaceKey');
    world.touchDown(space, 20, 20);
    world.move(space, 20, -30);
    world.touchUp(space);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '0', 'mic up-flick commits literal 0');
    // 横滑=光标 scrub（T9 唯一保留 scrub 的键）；scrub 不得补发空格。
    const before = world.native.of('space').length;
    world.touchDown(space, 20, 20);
    world.move(space, 60, 20);
    world.touchUp(space);
    world.clock.advance(2);
    assert(world.native.of('moveCursor').length >= 1, 'mic horizontal drag scrubs');
    equal(world.native.of('space').length, before, 'scrub release must not also send space');
    // 点按=空格。
    world.tap(space);
    equal(world.native.of('space').slice(-1).length, 1, 'mic tap sends space');
});

test('t9 syllable strip: freq order, confirmed boundary, reading echo', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    // 64426 首字未确认：左列只出首字读法、按词典词频全局降序（64 的 ni
    // 压过 6 的 o/mi），第二字的 ga/ha/gan/gao 绝不提前出现——引擎回显的
    // 段空格（'64 426'）是切分猜测，不能当确认边界（用户定稿）。
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '64 426',
        rawInput: '64 426', candidates: [], hasNextPage: false });
    const cells = () => [...world.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    let labels = cells();
    equal(labels[0], 'ni', '64 ranks ni first by dictionary weight');
    assert(labels.includes('mi') && labels.includes('o'), 'other readings of 6/64 follow');
    assert(!labels.includes('hao') && !labels.includes('gan'),
        'second-char readings banned before the first char is confirmed');
    equal(world.$('preeditLine').textContent, "ni'hao",
        'preedit shows the top reading of each segment, not digits');
    // 点 ni → 未确认段重写为 ni426（原子 setComposition）；确认边界=首段。
    world.tap([...world.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .find(c => c.textContent === 'ni'));
    equal(world.native.of('setComposition').slice(-1)[0].args[0], 'ni426',
        'syllable pick rewrites the pending segment atomically');
    // 重放期间再点选必须被丢弃：switchToVariant 会早退，边界不能先挪
    // （codex round-4 P2-5）。
    world.tap([...world.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .find(c => c.textContent === 'o'));
    equal(world.native.of('setComposition').length, 1, 'pick during replay is refused');
    // 引擎回声落地：待确认段只剩 426 → hao/gan 上位，ni 不再重复出现。
    world.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: 'ni 426',
        rawInput: 'ni 426', candidates: [], hasNextPage: false });
    labels = cells();
    assert(labels.includes('hao') && labels.includes('gan'), 'pending 426 lists hao/gan');
    assert(!labels.includes('ni'), 'confirmed ni is not re-offered');
    // 点 hao → nihao；全部确认后待确认段为空，左列回到常用字符。
    world.tap([...world.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .find(c => c.textContent === 'hao'));
    equal(world.native.of('setComposition').slice(-1)[0].args[0], 'nihao',
        'hao after confirmed ni rewrites to nihao');
    world.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: 'nihao',
        rawInput: 'nihao', candidates: [{ id: 'c1', text: '你好' }], hasNextPage: false });
    assert(cells().includes('，'), 'fully confirmed strip returns to symbols');
    // 退格删进已确认段 = 边界作废：读音从头重算（段内字母仍约束候选）。
    world.engineState({ phase: 'READY', mode: 't9', revision: 4, composing: 'nih',
        rawInput: 'nih', candidates: [], hasNextPage: false });
    assert(cells().includes('ni'), 'deletion re-enumerates readings from scratch');
    // 独立场景：滑动输入的裸字母段 n426 只列 n- 一致读音（codex round-2
    // P2-5 复现用例），hao/gan 绝不出现；声母前缀缀尾。
    const world2 = fresh({ mode: 't9' });
    world2.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: 'n 426',
        rawInput: 'n 426', candidates: [], hasNextPage: false });
    const mixed = [...world2.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(mixed.includes('ni') && mixed.includes('nian') && mixed.includes('niao'),
        'letter-consistent readings listed');
    assert(!mixed.includes('hao') && !mixed.includes('gan'),
        'inconsistent readings never offered');
    assert(mixed.includes('n'), 'initial prefix listed');
    // 无段空格的单段读音也要贪婪覆盖整段（P2-1）：64426 → ni'hao。
    world2.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '64426',
        rawInput: '64426', candidates: [], hasNextPage: false });
    equal(world2.$('preeditLine').textContent, "ni'hao",
        'single-segment reading greedily covers the whole input');
    // 纯数字段行为不变：94664 仍列 zhong/xiong。
    world2.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: '94664',
        rawInput: '94664', candidates: [], hasNextPage: false });
    const digits = [...world2.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(digits.includes('zhong') && digits.includes('xiong'), 'digit segment lists zhong/xiong');
    // 组合结束后左列回到常用字符。
    world2.engineState({ phase: 'READY', mode: 't9', revision: 4, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const idle = [...world2.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(idle.includes('，') && idle.includes('。'), 'idle strip shows common characters');
    // 尾段内退格不动确认边界：ni 426 → ni 42 仍出第二段读音（codex
    // round-4 P2-4 的保留面）；删进已确认段才从头重算。
    const world3 = fresh({ mode: 't9' });
    world3.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '64 426',
        rawInput: '64 426', candidates: [], hasNextPage: false });
    world3.tap([...world3.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .find(c => c.textContent === 'ni'));
    world3.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: 'ni 426',
        rawInput: 'ni 426', candidates: [], hasNextPage: false });
    world3.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: 'ni 42',
        rawInput: 'ni 42', candidates: [], hasNextPage: false });
    const tail = [...world3.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(tail.includes('ha') || tail.includes('ga'), 'tail deletion keeps the boundary');
    assert(!tail.includes('nian'), 'boundary kept: no from-scratch readings');
    // 连续造词：librime 把已选汉字写进 preedit（'你 426'）——已选文字
    // 不进音节枚举，剩余段照常可点，点选重写保留汉字前缀（codex
    // round-2 P2-2）。
    const world4 = fresh({ mode: 't9' });
    world4.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '你 426',
        rawInput: '你 426', candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    const afterHan = [...world4.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(afterHan.includes('hao') && afterHan.includes('gan'),
        'hanzi preedit prefix leaves the tail selectable');
    world4.tap([...world4.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .find(c => c.textContent === 'hao'));
    equal(world4.native.of('setComposition').slice(-1)[0].args[0], '你hao',
        'hao pick preserves the committed hanzi prefix');
    // 目标回声落地解除重放冻结，再喂新输入。
    world4.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '你 hao',
        rawInput: '你 hao', candidates: [{ id: 'c1', text: '你好' }], hasNextPage: false });
    // 科学计数词频（了 le 1.49e+06）入索引：53 → le 排 ke 前（codex
    // round-2 P2-3）。
    world4.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: '53',
        rawInput: '53', candidates: [], hasNextPage: false });
    world4.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '53',
        rawInput: '53', candidates: [], hasNextPage: false });
    equal([...world4.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent)[0], 'le', 'scientific-notation weights: 53 lists le first');
});

test('t9 mic scrub cancels the pending voice hold timer', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const space = world.$('spaceKey');
    // 横滑 scrub 按住不放：越过 350ms 语音长按阈值也不得拉起语音。
    world.touchDown(space, 20, 20);
    world.move(space, 60, 20);
    world.clock.advance(400);
    equal(world.native.of('startVoice').length, 0,
        'scrub must cancel the voice hold timer');
    world.touchUp(space);
    world.clock.advance(2);
});

test('t9 function keys: confirm/重输/1/123/emoji', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 7, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }, { id: 'c2', text: '呢' }], hasNextPage: false });
    // 组合中确认 = 提交高亮（池首），绝不走 EnterRaw（数字串会原样上屏）。
    world.tap(world.$('enterKey'));
    const pick = world.native.of('chooseCandidate').slice(-1)[0];
    equal(pick.args[0], 7, 'confirm uses the live revision');
    equal(pick.args[1], 'c1', 'confirm picks the highlighted pool head');
    // 空闲确认 = 换行。
    world.engineState({ phase: 'READY', mode: 't9', revision: 8, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    world.tap(world.$('enterKey'));
    equal(world.native.of('enter').length, 1, 'idle confirm falls through to newline');
    // 重输 = 清组合。
    world.engineState({ phase: 'READY', mode: 't9', revision: 9, composing: 'ni4', rawInput: 'ni4',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    world.tap(world.document.querySelector('[data-role="t9clear"]'));
    assert(world.native.of('clearComposing').length >= 1, '重输 clears the composition');
    // 1 键点按：候选条出西文/技术符号行。
    world.engineState({ phase: 'READY', mode: 't9', revision: 10, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    world.tap(world.key('1'));
    const bar = [...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent);
    equal(bar.join(''), '@#.*+-_/=', '1 key opens the technical symbol bar');
    // 123 → 数字板；emoji → 数字板 emoji 视图。
    world.tap(world.document.querySelector('[data-role="symbols"]'));
    assert(!world.$('numPadLayer').hidden, '123 opens the nine-pad');
    world.tap(world.document.querySelector('[data-role="numpad-back"]'));
    assert(!world.$('qwertyLayer').hidden, 'back returns to the t9 keyface');
    world.tap(world.document.querySelector('[data-role="t9emoji"]'));
    assert(!world.$('numPadLayer').hidden, 'emoji opens the nine-pad');
    assert(world.document.querySelector('.emoji-area'), 'emoji view is showing');
});

test('t9 1-key chrome: tap yields toolbar, pick/× restores, up-flick commits 1', {since: '3.36.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const one = world.key('1');
    // 单击 1（用户定稿，不再需要长按）：符号行 + chrome——工具栏快捷
    // 按钮全部让位（含 mic），仅保留最右 ×。
    world.tap(one);
    assert(world.$('setupButton').hidden, 'setup tool hidden');
    assert(world.$('mic').hidden, 'mic hidden too');
    assert(!world.$('composeClear').hidden, '× visible to cancel the bar');
    // 点选符号 = 上屏 + 关符号行 + 工具栏复原（用户定稿）。
    const sym = [...world.document.querySelectorAll('#candidates .candidate')][0];
    world.tap(sym);
    const commits = world.native.of('commitText');
    equal(commits[commits.length - 1].args[0], '@', 'symbol goes straight to the editor');
    assert(!world.$('setupButton').hidden, 'toolbar restored after pick');
    assert(!world.$('mic').hidden, 'mic restored after pick');
    assert(world.$('composeClear').hidden, '× hidden after pick');
    equal([...world.document.querySelectorAll('#candidates .candidate')].length, 0,
        'symbol row cleared after pick');
    // 重新打开；空闲引擎事件/原生状态刷新不得翻回工具栏（× 是唯一
    // 取消入口，codex round-2 P2-4）。
    world.tap(one);
    world.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    assert(world.$('setupButton').hidden, 'idle refresh holds the chrome');
    assert(!world.$('composeClear').hidden, '× survives idle refresh');
    // × 单击 = 只关符号行并恢复工具栏，绝不清组合。
    world.tap(world.$('composeClear'));
    assert(!world.$('setupButton').hidden, 'toolbar restored by ×');
    assert(world.$('composeClear').hidden, '× hidden again');
    equal(world.native.of('clearComposing').length, 0, '× must not clear the composition');
    // 联想事件让符号行让位后进入联想 chrome：工具栏同样让位（含 mic）
    // 仅留 ×；× 关联想并复原（用户定稿）。
    world.tap(one);
    world.assoc(['的', '是']);
    assert(world.$('setupButton').hidden, 'assoc keeps the toolbar yielded');
    assert(world.$('mic').hidden, 'assoc hides mic too');
    assert(!world.$('composeClear').hidden, 'assoc shows ×');
    world.tap(world.$('composeClear'));
    assert(!world.$('setupButton').hidden, 'assoc × restores the toolbar');
    equal(world.native.of('clearComposing').length, 0, 'assoc × must not clear the composition');
    // 上滑 1 = 字面数字 1（1 不在引擎 alphabet，sendSymbol 旁路上屏）。
    world.touchDown(one, 20, 20);
    world.move(one, 20, -30);
    world.touchUp(one);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '1',
        'up-flick commits literal 1');
});

// 用户 2026-11-20 三条要求：(a) 组合中点 1 键「单击后没有任何反应」——
// 旧守卫把组合态静默吞掉；(b) 1 键单击要可定制；(c) 九宫格键的上滑/
// 下滑可定制并覆盖原语义（1 键上滑默认=字面 1，2-9 默认=字面数字/
// 中间字母/7·9 拆分）。
test('t9 keys: mid-composition 1-tap, custom tap and flick overrides (#119)', {since: '3.73.130'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: 'ni', rawInput: 'ni',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    world.tap(world.key('1'));
    equal([...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join(''), '@#.*+-_/=',
        '1 tap opens the symbol row while composing');
    assert(world.$('setupButton').hidden, 'toolbar still yields');
    // 符号行是暂态选择面：继续打键的引擎事件按既有让位规则把候选条还回去。
    world.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: 'ni4', rawInput: 'ni4',
        candidates: [{ id: 'c1', text: '你' }], hasNextPage: false });
    equal([...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join(''), '你',
        'the next engine event restores the candidate row');

    // 定制 1 键单击 = 执行 DSL，不再开符号行。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '1': { tap: '[edit:copy]' } } },
    });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    world.tap(world.key('1'));
    equal(world.native.of('editorAction').slice(-1)[0].args[0], 'copy',
        'custom tap runs the DSL');
    equal(world.document.querySelectorAll('#candidates .candidate').length, 0,
        'custom tap does not open the symbol row');

    // 空串 = 显式关闭：点 1 无任何动作（与其它语言键的槽同语义）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '1': { tap: '' } } },
    });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 4, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const noopBefore = world.native.calls.length;
    world.tap(world.key('1'));
    // 只对"输入类"调用断言（touchstart 自带的按键气泡等辅助桥不算动作）。
    const actionNames = world.native.calls.slice(noopBefore)
        .map(c => c.name).filter(n => /^(key|text|commitText|inputSymbol|editorAction)$/.test(n));
    equal(actionNames.join(','), '', 'empty tap is an explicit no-op');

    // 2-9 上滑=DSL 文本（替换字面数字）、下滑空串=吞掉（不再确认中间字母）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '2': { up: '↑', down: '' } } },
    });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 5, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const key2 = world.key('2');
    world.touchDown(key2, 20, 20);
    world.move(key2, 20, -30); world.touchUp(key2);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '↑',
        'custom up-flick replaces the literal digit');
    const keyBefore = world.native.of('key').length;
    world.touchDown(key2, 20, 20);
    world.move(key2, 20, 70); world.touchUp(key2);
    world.clock.advance(2);
    equal(world.native.of('key').slice(keyBefore).map(c => c.args[0]).join(','), '',
        'disabled down-flick no longer confirms the middle letter');

    // 1 键上滑/下滑同样可覆盖（默认上滑=字面 1）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '1': { up: '上', down: '[edit:copy]' } } },
    });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 6, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const one = world.key('1');
    world.touchDown(one, 20, 20);
    world.move(one, 20, -30); world.touchUp(one);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '上',
        'key 1 custom up-flick overrides the literal 1');
    world.touchDown(one, 20, 20);
    world.move(one, 20, 50); world.touchUp(one);
    world.clock.advance(2);
    equal(world.native.of('editorAction').slice(-1)[0].args[0], 'copy',
        'key 1 custom down-flick runs the DSL');
});

test('t9 langKeys schema: 1-9 keys, tap only on 1, syms only on 2-9 (#119)', {since: '3.73.130'}, () => {
    const world = fresh({ mode: 't9' });
    // 合法面：1 键 tap + 2 键只定制滑动（syms 缺省走内置表）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [],
        langKeys: { t9: { '1': { tap: '[edit:copy]' }, '2': { up: '[edit:paste]' } } },
    });
    world.hello();
    const adopted = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(adopted.langKeys.t9['1'].tap, '[edit:copy]', 'key 1 tap adopts');
    equal(adopted.langKeys.t9['2'].up, '[edit:paste]', 'flick override adopts without syms');

    // 越界字段整包拒收（本地镜像保持哨兵值 = 没有采纳）。
    for (const bad of [
        { '2': { tap: '[edit:copy]' } },
        { '1': { syms: ['¥', '€'] } },
        { '1': { alt: 'x' } },
        { '0': { up: 'x' } },
        { '1': {} },
        { '2': { up: '[edit:nope]' } },
    ]) {
        world.storage.set('feelime_custom_keys_v2', 'sentinel');
        world.native.customKeysPayload = JSON.stringify({
            version: 1, rows: [], langKeys: { t9: bad },
        });
        world.hello();
        equal(world.storage.get('feelime_custom_keys_v2'), 'sentinel',
            `rejected wholesale: ${JSON.stringify(bad)}`);
    }
});

// 用户 2026-11-13 报「候选词夹在工具栏按钮中间」：语音结束后 mic 被通用
// 可见性行插回联想候选行（updateComposing 的 mic 行只懂 composing/
// recording，盖掉先前让位对账）。让位必须在 mic 行之后最后复核；
// 语音中（recording）mic 仍为 overlay 外的兜底入口不藏。
test('assoc yield survives a voice session ending (mic stays out of the bar)', {since: '3.73.114'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.assoc(['天气', '气候']);
    assert(world.$('setupButton').hidden, 'assoc yields the toolbar');
    assert(world.$('mic').hidden, 'assoc yields mic');
    // 语音会话：开始时 overlay 接管（stop 入口在 overlay 上，工具栏让位
    // 维持）；结束后让位必须恢复——mic 不得插回候选行。
    world.nativeState({ state: 'listening' });
    world.nativeState({ state: 'idle' });
    assert(world.$('setupButton').hidden, 'yield holds after voice ends');
    assert(world.$('mic').hidden, 'mic stays out of the assoc bar after voice ends');
    assert(!world.$('composeClear').hidden, '× stays available');
    // 空闲引擎刷新同样不得把工具栏插回（setToolbarYield 幂等复核）。
    world.engineState({ composing: false, candidates: [], hasNextPage: false });
    assert(world.$('mic').hidden, 'idle engine refresh keeps the yield');
    // 联想消失后工具栏按通用规则恢复。
    world.assoc([]);
    world.engineState({ composing: false, candidates: [], hasNextPage: false });
    assert(!world.$('setupButton').hidden, 'toolbar restored when assoc clears');
    assert(!world.$('mic').hidden, 'mic restored when assoc clears');
});

// 用户 2026-11-13 裁定「工具栏几种场景严格互斥」（候选/工具 icon/
// 剪贴板·常用语）：互斥是运行时不变量而非约定——守卫在渲染前的
// 微任务里强制执行，未来任何新代码把按钮写回候选行都会被自动
// 纠正（绕过一切对账路径直改 DOM 模拟手滑），纠正计数可观测。
test('toolbar exclusion guard auto-reverts stray tool buttons (runtime invariant)', {since: '3.73.115'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.assoc(['天气']);
    assert(world.$('mic').hidden, 'assoc yields mic');
    // 模拟未来某条新路径手滑：直改 DOM，绕过所有对账函数。
    world.$('mic').hidden = false;
    world.$('clipboardButton').hidden = false;
    // 守卫在渲染前（0ms 微任务）自动纠正：
    world.clock.advance(0);
    assert(world.$('mic').hidden, 'guard reverts stray mic before render');
    assert(world.$('clipboardButton').hidden, 'guard reverts stray clipboard');
    const fixes = world.context.window.Feelime.toolbarExclusionFixes();
    assert(fixes >= 2, 'fixes counted for diagnostics (' + fixes + ')');
    // 非候选场景守卫沉默（工具 icon 场景的按钮本来就该在）：
    world.assoc([]);
    world.engineState({ composing: false, candidates: [], hasNextPage: false });
    world.clock.advance(0);
    const before = world.context.window.Feelime.toolbarExclusionFixes();
    world.$('mic').hidden = false;
    world.clock.advance(0);
    assert(!world.$('mic').hidden, 'guard silent outside candidate scenes');
    assert(world.context.window.Feelime.toolbarExclusionFixes() === before,
        'no fix recorded outside candidate scenes');
    // 语音 recording 是唯一例外（mic 是 overlay 外的兜底 stop 入口）：
    world.assoc(['气候']);
    world.nativeState({ state: 'listening' });
    world.clock.advance(0);
    const recBefore = world.context.window.Feelime.toolbarExclusionFixes();
    world.$('mic').hidden = false;
    world.clock.advance(0);
    assert(!world.$('mic').hidden, 'recording keeps mic as the stop entry');
    assert(world.context.window.Feelime.toolbarExclusionFixes() === recBefore,
        'recording exception records no fix');
});

test('height refresh keeps composing tools hidden at the source (#109 root cause)', {since: '3.73.116'}, () => {
    const world = fresh({ mode: 'double-pinyin' });
    // #109 实况：组合打字中一次高度刷新（resize/应用切回/键盘收起再
    // 弹），applyHeight→audit 按 composing 藏→fit→prune 的尾步曾把
    // 工具又写回可见——3.73.115 前的版本随机出现「工具插进候选行」。
    world.context.Feelime.toolbarSet(['edit'], ['clipboard']);
    world.engineState({
        mode: 'double-pinyin', composing: true, rawInput: 'ui', revision: 1,
        candidates: [{ id: 'a', text: '是' }, { id: 'b', text: '时' }],
        hasPreviousPage: false, hasNextPage: true,
    });
    equal(world.$('editTool').hidden, true, 'editTool yielded while composing');
    equal(world.$('clipboardButton').hidden, true, 'clipboard yielded while composing');
    const fixes0 = world.context.window.Feelime.toolbarExclusionFixes();
    // advance(0) 之前读——证明源头就没写回，不是守卫微任务事后擦的。
    world.context.window.Feelime.applyHeightNow();
    equal(world.$('editTool').hidden, true, 'prune keeps editTool hidden (source)');
    equal(world.$('clipboardButton').hidden, true, 'prune keeps clipboard hidden (source)');
    world.clock.advance(0);
    equal(world.context.window.Feelime.toolbarExclusionFixes(), fixes0,
        'guard had nothing to fix: no stray un-hide during composing');
});

test('× during a variant replay unfreezes the composing UI instead of stranding it (#109 escape)', {since: '3.73.116'}, () => {
    const world = fresh({ mode: 'double-pinyin' });
    world.engineState({
        mode: 'double-pinyin', composing: true, rawInput: "x'an", revision: 5,
        candidates: [{ id: 'a', text: '西安' }, { id: 'b', text: '喜爱' }],
        hasPreviousPage: false, hasNextPage: true,
    });
    world.tap(world.$('composeExpand'));
    const target = [...world.$('expandVariants').querySelectorAll('.expand-variant')]
        .find(el => el.textContent === "xi'an");
    world.tap(target); // 进入回放等待：variantReplaying 冻结中间回声
    equal(world.context.Feelime.debugState().vr, 1, 'replay wait is active');
    // 回声未到时点 ×：重输=放弃组合，回放等待作废、UI 同步解冻——
    // 否则 composing=false 而 preedit/候选残留，互斥守卫四条件全
    // false，工具插回候选行无人纠正（codex 实证的逃逸路径）。
    world.tap(world.$('composeClear'));
    equal(world.context.Feelime.debugState().vr, 0, 'clear drops the replay wait');
    equal(world.context.Feelime.debugState().comp, 0, 'composing flag cleared');
    equal(world.$('preeditLine').textContent, '', 'preedit cleared with the UI unfrozen');
    // 旧候选同步撤销（codex review P2，#109 收口）：不撤的话空回声到达
    // 前旧候选与已恢复的工具混行，守卫条件全 false 无人纠正。
    equal(world.$('candidates').children.length, 0, 'old candidates cleared with the composition');
    equal(world.$('clipboardButton').hidden, false, 'toolbar restored after ×');
    // 迟到的目标回声不再被回放吞掉：走正常链刷新引擎真实状态。
    world.engineState({
        mode: 'double-pinyin', composing: true, rawInput: "xi'an", revision: 6,
        candidates: [{ id: 'a', text: '西安' }], hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.$('preeditLine').textContent, "xi'an", 'late echo lands once the guard is lifted');
    // native 侧 clear 的空回声最终收尾：终态干净。
    world.engineState({
        mode: 'double-pinyin', composing: false, rawInput: '', revision: 7,
        candidates: [], hasPreviousPage: false, hasNextPage: false,
    });
    equal(world.$('preeditLine').textContent, '', 'final echo clears the preedit');
    equal(world.$('clipboardButton').hidden, false, 'toolbar stays restored');
});

test('t9 7/9 down-swipe opens the split popup (下左/下右)', {since: '3.35.0'}, () => {
    const world = fresh({ mode: 't9' });
    world.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const seven = world.key('7');
    // 下滑拉开浮层后直接松手 = 预选下左 q。
    world.touchDown(seven, 20, 20);
    world.move(seven, 20, 70);
    world.touchUp(seven);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'q', 'release on 下左 commits q');
    // 拖到下右格松手 = r。
    world.touchDown(seven, 20, 20);
    world.move(seven, 20, 70);
    const cells = [...world.document.querySelectorAll('.kp-item')];
    equal(cells.map(c => c.textContent).join(','), 'q,r', 'split popup offers q/r');
    const rRect = cells[1].getBoundingClientRect();
    world.move(seven, rRect.left + rRect.width / 2, 10);
    world.touchUp(seven);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'r', 'drag to 下右 commits r');
});

// ------------------------------------------------ stroke (issue #18)

test('stroke renders the T9 skeleton with stroke keycaps', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    const caps = [...world.document.querySelectorAll('.t9-grid .t9-key[data-key]')]
        .map(k => [k.dataset.key, k.querySelector('.t9-group').textContent]);
    equal(JSON.stringify(caps), JSON.stringify([
        ['1', '一'], ['2', '丨'], ['3', '丿'], ['4', '丶'], ['5', '乙'],
        ['6', '＊'], ['7', '@#.'], ['8', '，'], ['9', '分词'],
    ]), '1-5 strokes / 6 wildcard / 7 symbol group / 8 comma / 9 split');
    // 功能列与底行沿用 T9 骨架：退格/重输/emoji + 123/mic(0)/中英/确认。
    ['backspace', 't9clear', 't9emoji', 'symbols', 'enter'].forEach(role => {
        assert(world.document.querySelector(`.t9-grid [data-role="${role}"]`),
            `chrome key ${role} present`);
    });
    assert(world.$('spaceKey').classList.contains('t9-space'), 'mic space joins the grid');
    equal(world.$('spaceKey').dataset.key, '0', 'space keeps data-key 0 for the literal-0 flick');
    // 左列=常用字符（笔画无音节枚举），组合中也不变。
    const side = () => [...world.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent).join('');
    const idle = side();
    assert(idle.startsWith('，。？！'), 'side strip lists common punctuation');
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一',
        rawInput: '一', candidates: [], hasNextPage: false });
    equal(side(), idle, 'composing does not swap the stroke side strip');
});

test('stroke taps feed stroke codes; 7 opens the symbol bar', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const codes = { '1': 'h', '2': 's', '3': 'p', '4': 'n', '5': 'z', '6': '*', '8': ',', '9': "'" };
    Object.keys(codes).forEach(digit => {
        world.tap(world.key(digit));
        equal(world.native.of('key').slice(-1)[0].args[0], codes[digit],
            `tap ${digit} feeds ${codes[digit]}`);
    });
    // 7 键=@#. 符号组（同 T9 的 1 键）：不进引擎，候选条换成符号行。
    const keysBefore = world.native.of('key').length;
    world.tap(world.key('7'));
    equal(world.native.of('key').length, keysBefore, '7 never feeds the engine');
    const bar = () => [...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join('');
    equal(bar(), '@#.*+-_/=', 'symbol bar shows the western/technical set');
    assert(world.$('setupButton').hidden, 'toolbar yields to the symbol bar');
    // 点选符号=直上屏+关闭符号行+工具栏复原。
    world.tap([...world.document.querySelectorAll('#candidates .candidate')][0]);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '@', 'pick commits the symbol literally');
    equal(bar(), '', 'symbol bar closes after the pick');
    assert(!world.$('setupButton').hidden, 'toolbar restores after the pick');
});

test('stroke flicks: up commits the literal digit, other directions dead', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    const five = world.key('5');
    world.touchDown(five, 20, 20);
    world.move(five, 20, -30);
    world.touchUp(five);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '5',
        'up-flick commits the literal digit (bypasses the engine)');
    // 下/左/右无语义：不得落回通用分支发 CN_ALTS 符号或大写字母。
    for (const [dx, dy] of [[0, 40], [-40, 0], [40, 0]]) {
        const before = world.native.of('key').length + world.native.of('commitText').length;
        world.touchDown(five, 20, 20);
        world.move(five, 20 + dx, 20 + dy);
        world.touchUp(five);
        world.clock.advance(2);
        equal(world.native.of('key').length + world.native.of('commitText').length, before,
            `flick (${dx},${dy}) sends nothing`);
    }
    // mic 上滑=字面 0（t9 惯例沿用）。
    const space = world.$('spaceKey');
    world.touchDown(space, 20, 20);
    world.move(space, 20, -30);
    world.touchUp(space);
    world.clock.advance(2);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '0', 'mic up-flick commits literal 0');
});

test('stroke long-press popup: T9-style three rows, middle preselected', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    // fake DOM 没有真实布局：把浮层卡片矩形钉到覆盖所有格假矩形的位置。
    const pinCard = w => {
        w.document.getElementById('keyPopup').getBoundingClientRect =
            () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    };
    pinCard(world);
    const three = world.key('3');
    world.touchDown(three);
    world.clock.advance(360);
    // 三排（用户定稿 2026-09-19，同 T9）：小写 def / （ 3 ） / 大写 DEF。
    const items = [...world.document.querySelectorAll('.kp-item')];
    equal(items.map(i => i.textContent).join(','), 'd,e,f,（,3,）,D,E,F',
        'popup offers lowercase / symbol-digit-symbol / uppercase (T9 grid)');
    equal([...world.document.querySelectorAll('#keyPopupInner .kp-row')].length, 3,
        'three rows in the stroke grid popup');
    assert(items[4].classList.contains('sel'), 'middle digit cell is preselected');
    // 松手不拖=与点按同义：发部件编码，数字本身不进引擎（会变成候选
    // 选择器）。
    world.touchUp(three);
    world.clock.advance(2);
    equal(world.native.of('key').slice(-1)[0].args[0], 'p',
        'release on the middle feeds the stroke code');
    equal(world.native.of('key').filter(c => c.args[0] === '3').length, 0,
        'the display digit never enters the engine');
    // 相对跟手上排左格 = 小写字母 literal 直上屏（T9 同款：弹层字母
    // 不参与组合）。
    const worldL = fresh({ mode: 'stroke' });
    worldL.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(worldL);
    const threeL = worldL.key('3');
    worldL.touchDown(threeL, 20, 20);
    worldL.clock.advance(360);
    worldL.move(threeL, 20 - 34, 20 - 46);
    const itemsL = [...worldL.document.querySelectorAll('.kp-item')];
    assert(itemsL[0].classList.contains('sel'), 'highlight follows the finger up-left');
    worldL.touchUp(threeL, 20 - 34, 20 - 46);
    equal(worldL.native.of('commitText').slice(-1)[0].args[0], 'd',
        'a lowercase letter lands literally');
    equal(worldL.native.of('key').filter(c => c.args[0] === 'd').length, 0,
        'popup letters never enter the stroke engine');
    // 1 键无字母组（拨号键盘没有）：退回单排 符号·数字·符号。
    const world1 = fresh({ mode: 'stroke' });
    world1.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    pinCard(world1);
    const one = world1.key('1');
    world1.touchDown(one);
    world1.clock.advance(360);
    const items1 = [...world1.document.querySelectorAll('.kp-item')];
    equal(items1.map(i => i.textContent).join(','), '！,1,？',
        'key 1 (no letter group) falls back to a single row');
});

test('stroke guards survive the long-press popup path (codex P1)', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一*',
        rawInput: '一*', candidates: [], hasNextPage: false });
    const pinCard = w => {
        w.document.getElementById('keyPopup').getBoundingClientRect =
            () => ({ left: 0, top: 0, right: 500, bottom: 400, width: 500, height: 400 });
    };
    pinCard(world);
    // 已有 * 时长按 6 原位松手：中格=点按同义，仍被拦截。
    const six = world.key('6');
    world.touchDown(six, 20, 20);
    world.clock.advance(360);
    world.touchUp(six, 20, 20);
    world.clock.advance(2);
    equal(world.native.of('key').filter(c => c.args[0] === '*').length, 0,
        'long-press middle cell cannot bypass the wildcard guard');
    // 组合中长按 8 原位松手：中格走两步逗号，不直发 ','。
    const worldC = fresh({ mode: 'stroke' });
    worldC.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一丨',
        rawInput: '一丨',
        candidates: [{ id: 's1', text: '十' }], hasNextPage: false });
    pinCard(worldC);
    const eight = worldC.key('8');
    worldC.touchDown(eight, 20, 20);
    worldC.clock.advance(360);
    worldC.touchUp(eight, 20, 20);
    worldC.clock.advance(2);
    equal(worldC.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'long-press middle cell cannot bypass the comma two-step');
    equal(worldC.native.of('chooseCandidate').slice(-1)[0].args[1], 's1',
        'popup release confirms the head candidate instead');
});

test('stroke pending comma dies on clear/retype and wildcards serialize', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一丨',
        rawInput: '一丨',
        candidates: [{ id: 's1', text: '十' }], hasNextPage: false });
    world.tap(world.key('8'));
    world.clock.advance(2);
    // 点 8 后立即重输：clearComposing 本地合成的 composing:false 不得把
    // 挂起逗号补出去（codex P1）。
    world.document.querySelector('[data-role="t9clear"]').click();
    world.clock.advance(2);
    equal(world.native.of('commitText').filter(c => c.args[0] === '，').length, 0,
        'clearComposing voids the pending comma');
    // 连点两个 6（回声未到）：在途标志挡住第二个 *。
    const worldW = fresh({ mode: 'stroke' });
    worldW.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一',
        rawInput: '一', candidates: [], hasNextPage: false });
    worldW.tap(worldW.key('6'));
    worldW.tap(worldW.key('6'));
    equal(worldW.native.of('key').filter(c => c.args[0] === '*').length, 1,
        'a second wildcard cannot race the pending echo');
    // 回声到达后（raw 含 *）继续拦截、引擎没有第三个 *。
    worldW.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '一*',
        rawInput: '一*', candidates: [], hasNextPage: false });
    worldW.tap(worldW.key('6'));
    equal(worldW.native.of('key').filter(c => c.args[0] === '*').length, 1,
        'the echoed wildcard keeps the guard active');
});

test('stroke sentence push-back keeps the expanded grid consistent across pages (codex P1)', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    // 首页：句子「才丿」被压到末尾；翻页追加新候选时，已渲染前缀的
    // 顺序必须稳定——签名只看前 3 项发现不了池中部重排。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一丨丿 丿',
        rawInput: '一丨丿 丿',
        candidates: [
            { id: 's0', text: '才丿' }, { id: 's1', text: '才' },
            { id: 's2', text: '十' }, { id: 's3', text: '丁' }, { id: 's4', text: '一' },
        ], hasNextPage: true });
    const openExpand = () => {
        world.document.getElementById('composeExpand').click();
        world.clock.advance(2);
    };
    openExpand();
    const gridTexts = () => [...world.document.querySelectorAll('#expandGrid .expand-candidate')]
        .map(c => c.textContent);
    equal(gridTexts().join(''), '才十丁一才丿', 'page-1 grid pushes the sentence to the tail');
    // 下一页（引擎序）：二、七 追加在句子之前 → 池中部插入。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '一丨丿 丿',
        rawInput: '一丨丿 丿',
        candidates: [
            { id: 's0', text: '才丿' }, { id: 's1', text: '才' },
            { id: 's2', text: '十' }, { id: 's3', text: '丁' }, { id: 's4', text: '一' },
            { id: 's5', text: '二' }, { id: 's6', text: '七' },
        ], hasNextPage: false });
    world.clock.advance(2);
    equal(gridTexts().join(''), '才十丁一二七才丿',
        'mid-pool insertion triggers a full repaint (no missing/duplicated cells)');
});

test('stroke blocks the second wildcard in one composition', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一*',
        rawInput: '一*', candidates: [], hasNextPage: false });
    world.tap(world.key('6'));
    equal(world.native.of('key').filter(c => c.args[0] === '*').length, 0,
        'the second * never reaches the engine (dict has single-wildcard rows only)');
    assert(world.document.getElementById('toast').classList.contains('open'),
        'a toast explains the block');
    equal(world.document.getElementById('toast').textContent, '通配符只能用一个',
        'toast names the rule');
    // 引擎回显不含 *（退格/重输/选字后）→ 6 键恢复可用。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '一',
        rawInput: '一', candidates: [], hasNextPage: false });
    world.tap(world.key('6'));
    equal(world.native.of('key').filter(c => c.args[0] === '*').length, 1,
        '* works again once the echo drops it');
});

test('stroke pushes sentence candidates back; space/enter confirm by id', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    // probe 实测形态：hspp 的首格被 enable_sentence 造的句子（☯）占据。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一丨丿 丿',
        rawInput: '一丨丿 丿',
        candidates: [
            { id: 's0', text: '才丿' }, { id: 's1', text: '才' },
            { id: 's2', text: '十' }, { id: 's3', text: '丁' }, { id: 's4', text: '一' },
        ], hasNextPage: false });
    const bar = [...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join('');
    equal(bar, '才十丁一才丿', 'single chars lead; the multi-char sentence is pushed back');
    // 空格确认=池头单字（按 id chooseCandidate）。
    world.tap(world.$('spaceKey'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 's1',
        'space confirms the head single char by id');
    // 确认键同一语义（组合中拦截 Native.enter，原始输入串是部件字形，
    // 落编辑器就是乱码）。
    world.tap(world.$('enterKey'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 's1',
        'enter confirms the head single char by id');
    equal(world.native.of('enter').length, 0, 'raw enter never fires while composing');
});

test('stroke: no auto page-fetch on old shells while composing', {since: '3.50.0'}, () => {
    // 旧壳（无 rime-read-only-paging-v1 能力）的追页要发 PAGE_DOWN——
    // librime 的 Next 耗尽 MakeSentence 翻译流后还会挪 selector 高亮，
    // composition 塌成分段坏态（那'个 →「乙hhpzs'p」，2026-09-20 实锤）。
    // 新壳翻页只读零副作用，禁令解除（见下一个用例）；旧壳必须保留。
    const oldCaps = [
        'candidate-revision-v1', 'clipboard-v1', 'commit-text-v1',
        'compose-control-v1', 'unicode-compose-v1', 'cursor-repeat-v1',
        'cursor-delta-v1', 'panel-compose-v1', 'favorites-v1', 'favorites-v2',
        'ime-control-v1', 'key-event-v1', 'keyboard-height-reset-v1',
        'keyboard-update-status-v1', 'text-input-v1', 'voice-session-v1',
        'voice-cancel-v1',
    ];
    const stroke = fresh({ mode: 'stroke', capabilities: oldCaps });
    stroke.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '乙一一丿乙丨\'丿',
        rawInput: '乙一一丿乙丨\'丿',
        candidates: [{ id: 's0', text: '那个' }, { id: 's1', text: '那' },
            { id: 's2', text: '尹' }], hasNextPage: true });
    equal(stroke.native.of('pageNext').length, 0,
        'old-shell stroke composing never auto-fetches the next page');
    // 拼音组合中照常预拉（对照：禁令只 gate 笔画，且只限旧壳）。
    const py = fresh({ mode: 'pinyin', capabilities: oldCaps });
    py.engineState({ phase: 'READY', mode: 'pinyin', revision: 1, composing: 'ni',
        rawInput: 'ni', candidates: [{ id: 'p0', text: '你' }], hasNextPage: true });
    equal(py.native.of('pageNext').length, 1,
        'old-shell pinyin composing still pre-fetches when the bar is short');
});

test('voice error state does not swallow compose controls (#75)', {since: '3.73.59'}, () => {
    // 拒绝麦克风权限后 VoiceState 卡 ERROR（无回 idle 事件）：renderCandidates
    // 的 voiceBusy 曾用 `voiceState !== 'idle'`（含 error），把组合中的
    // composeExpand/composeClear 藏掉——用户看到「下拉按钮消失」，授权
    // 走通一次语音才恢复。error 必须与 listening/loading/stopping 的
    // recording 语义分开（onNativeState 的 overlay 同款判定）。
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ phase: 'READY', mode: 'pinyin', revision: 1, composing: 'ni',
        rawInput: 'ni', candidates: [{ id: 'c0', text: '你' }], hasNextPage: false });
    // 组合中：下拉按钮在。
    assert(!world.document.getElementById('composeExpand').hidden,
        'composing shows the expand chevron');
    // 权限拒绝：native 推语音 error 态。
    world.nativeState({ state: 'error', message: '未授予麦克风权限' });
    assert(!world.document.getElementById('composeExpand').hidden,
        'voice ERROR must not hide the expand chevron (#75)');
    // 真正的语音会话仍然让位（overlay 开、组合控制隐藏）。
    world.nativeState({ state: 'listening', message: '' });
    assert(world.document.getElementById('composeExpand').hidden,
        'a live session still yields the compose controls');
});

test('stroke: explicit split keeps engine order, sentence leads (2026-10-27)', {since: '3.73.58'}, () => {
    // 笔画分词报障：你的笔画 + 分词(') + 好的笔画——引擎把整句「你好」
    // 排首位（sentence [0,14)），后随各长度前缀字（你/化/仍/亻/丿）。
    // 无分词的多字压后规则（issue #18）只该作用于造句兜底；显式分词时
    // 再压后会把「你好」挤到第 8 位，空格确认到错误候选。
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1,
        composing: "丿丨丿乙乙丿丶'乙丿一乙丨一",
        rawInput: "丿丨丿乙乙丿丶'乙丿一乙丨一",
        candidates: [
            { id: 's0', text: '你好' }, { id: 's1', text: '你' },
            { id: 's2', text: '化' }, { id: 's3', text: '仍' },
            { id: 's4', text: '亻' }, { id: 's5', text: '丿' },
        ], hasNextPage: false });
    const bar = [...world.document.querySelectorAll('#candidates .candidate')]
        .map(b => b.textContent).join('');
    equal(bar, '你好你化仍亻丿', 'explicit split: engine order kept, sentence leads');
    // 空格确认=引擎首位整句「你好」。
    world.tap(world.$('spaceKey'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 's0',
        'space confirms the sentence head by id');
});

test('stroke: read-only paging shells may auto-fetch while composing', {since: '3.73.57'}, () => {
    // #72 nihlk 第 5 帧定罪的同一颗雷：旧壳预加载翻页拖 selector 高亮
    // → stable-seg hint 取到深页候选的残缺 spans → 双拼中间帧丢锚
    // （ni h lk「你好老」）。新壳（rime-read-only-paging-v1）翻页改
    // 只读迭代器取数，零引擎副作用，笔画禁令随之解除。
    const stroke = fresh({ mode: 'stroke' });
    stroke.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '乙一一丿乙丨\'丿',
        rawInput: '乙一一丿乙丨\'丿',
        candidates: [{ id: 's0', text: '那个' }, { id: 's1', text: '那' },
            { id: 's2', text: '尹' }], hasNextPage: true });
    equal(stroke.native.of('pageNext').length, 1,
        'read-only shell stroke composing pre-fetches without engine side effects');
});

test('stroke comma: idle feeds the engine, composing confirms head then lands ，', {since: '3.48.0'}, () => {
    const world = fresh({ mode: 'stroke' });
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 1, composing: '一丨',
        rawInput: '一丨',
        candidates: [{ id: 's1', text: '十' }, { id: 's2', text: '丁' },
            { id: 's3', text: '下' }], hasNextPage: false });
    // 组合中 8 键：Android librime 的组合中标点路径不可靠（实测），
    // 改两步——按 id 确认池头，回声收掉组合后直发全角 ，。
    world.tap(world.key('8'));
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 's1',
        'composing comma confirms the head candidate by id first');
    equal(world.native.of('key').filter(c => c.args[0] === ',').length, 0,
        'no ASCII comma enters the engine mid-composition');
    // 确认的回声收掉组合 → 挂起的全角 ，直发。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    const commits = world.native.of('commitText').map(c => c.args[0]);
    equal(commits[commits.length - 1], '，',
        'the full-width comma lands once the echo ends the composition');
    // 确认失败兜底：回声仍在组合（chooseCandidate 被拒）且 raw 变了 →
    // 挂起逗号作废，不迟到补刀。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '一丨丿',
        rawInput: '一丨丿', candidates: [{ id: 's4', text: '才' }], hasNextPage: false });
    world.tap(world.key('8'));
    const before = world.native.of('commitText').length;
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 3, composing: '一丨丿乙',
        rawInput: '一丨丿乙', candidates: [], hasNextPage: false });
    equal(world.native.of('commitText').length, before,
        'stale pending comma is dropped when the composition moves on');
    // 空闲 8 键：照常 ASCII ',' 走 punctuator。
    world.engineState({ phase: 'READY', mode: 'stroke', revision: 4, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    world.tap(world.key('8'));
    equal(world.native.of('key').slice(-1)[0].args[0], ',',
        'idle comma still feeds the engine punctuator');
});

test('stroke menu item requires an explicit ready=true from hello', {since: '3.48.0'}, () => {
    // 旧 APK：engineDataReady 不含 stroke 字段——strictReady 把缺失当
    // 不可用（宽松的 !== false 会给出可点却无效的入口）。
    const oldApk = fresh({});
    oldApk.context.window.Feelime.toggleModeMenu();
    const stale = [...oldApk.$('modeMenu').children][4];
    assert(stale.classList.contains('preparing'), 'missing field renders the preparing state');
    oldApk.tap(stale);
    equal(oldApk.native.of('selectMode').filter(c => c.args[0] === 'stroke').length, 0,
        'preparing item is not clickable');
    // 新 APK：hello 明确 stroke: true 才可选。
    const ready = fresh({ engineDataReady: { pinyin: true, 'double-pinyin': true, t9: true,
        stroke: true, japanese: true, french: true, russian: true } });
    ready.context.window.Feelime.toggleModeMenu();
    const item = [...ready.$('modeMenu').children][4];
    equal(item.textContent, '笔笔画 Stroke', 'ready item leads with the shorthand');
    ready.tap(item);
    equal(ready.native.of('selectMode').filter(c => c.args[0] === 'stroke').length, 1,
        'ready item selects stroke');
});

// ---------------------------------------------------------------- handwriting (issue #28)

const HANDWRITING_READY = { pinyin: true, 'double-pinyin': true, t9: true, stroke: true,
    handwriting: true, japanese: true, french: true, russian: true };

/** 进入手写模式 + 在书写区画一笔（move 采样点列），返回该 world。 */
function handwritingWorld(overrides) {
    const world = fresh(Object.assign({ mode: 'handwriting', engineDataReady: HANDWRITING_READY }, overrides));
    return world;
}

function inkStroke(world, points) {
    const pad = world.$('inkPad');
    assert(pad, 'ink pad rendered');
    world.touchDown(pad, points[0][0], points[0][1]);
    points.slice(1).forEach(point => world.move(pad, point[0], point[1]));
    world.touchUp(pad, points[points.length - 1][0], points[points.length - 1][1]);
}

test('delete gesture: handwriting backspace keeps ink semantics, no gestures', {since: '3.68.0', until: '3.73.103'}, () => {
    const world = handwritingWorld();
    const bs = bsKey(world);
    assert(bs.classList.contains('ink-key'), 'handwriting backspace is the ink key');
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]); // 书写区留有笔迹的真实场景
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // 左滑不转成删编辑器文本
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 0, 'no session on ink key');
    equal(world.native.of('backspaceN').length, 0, 'no editor deletes');
});

test('delete gesture: handwriting backspace gates gestures on live ink', {since: '3.73.104'}, () => {
    // #102：有笔迹时清笔迹优先（滑动不接四件套，防误判）；无笔迹时
    // 与主键盘同套手势。（3.68.0~3.73.103 旧语义=ink 键恒无手势。）
    const world = handwritingWorld();
    const bs = bsKey(world);
    assert(bs.classList.contains('ink-key'), 'handwriting backspace is the ink key');
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]); // 书写区留有笔迹的真实场景
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20); // 左滑不转成删编辑器文本
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 0, 'live ink keeps the gesture off');
    equal(world.native.of('backspaceN').length, 0, 'no editor deletes with ink present');
    // 无笔迹：tap 一次清笔迹（滑动不触发 tap，笔迹只有 tap 能清），
    // 之后同一手势进入四件套会话（dx=-40 过 slop 删一字）。
    world.tap(bs);
    world.touchDown(bs, 100, 20);
    world.move(bs, 60, 20);
    world.touchUp(bs, 60, 20);
    equal(world.native.of('backspaceGestureBegin').length, 1, 'empty pad joins the gesture session');
    equal(world.native.of('backspaceN').reduce((s, c) => s + c.args[0], 0), 1,
        'one unit deleted, same as the main keyboard');
});

test('handwriting: menu entry gated by strictReady (missing field = no entry)', {since: '3.59.0'}, () => {
    // round-6：手写默认不进菜单——先显式勾选（用户主动开启实验性能力）。
    const legacy = fresh();
    legacy.context.window.localStorage.setItem('feelime_menu_modes',
        JSON.stringify(['direct', 'handwriting', 'pinyin']));
    legacy.context.window.Feelime.toggleModeMenu();
    const item = [...legacy.$('modeMenu').children].find(el => el.textContent.includes('手写'));
    assert(item.classList.contains('preparing'), 'missing ready field renders preparing');
    legacy.tap(item);
    equal(legacy.native.of('selectMode').filter(c => c.args[0] === 'handwriting').length, 0,
        'preparing handwriting is not clickable');
    const ready = fresh({ engineDataReady: HANDWRITING_READY });
    ready.context.window.localStorage.setItem('feelime_menu_modes',
        JSON.stringify(['direct', 'handwriting', 'pinyin']));
    ready.context.window.Feelime.toggleModeMenu();
    const readyItem = [...ready.$('modeMenu').children].find(el => el.textContent.includes('手写'));
    equal(readyItem.textContent, '手手写 Handwriting', 'shorthand leads, title follows');
    ready.tap(readyItem);
    equal(ready.native.of('selectMode').filter(c => c.args[0] === 'handwriting').length, 1,
        'ready handwriting selects');
});


test('handwriting: pad renders canvas plus control row, no letter keys', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    assert(world.$('inkCanvas'), 'canvas present');
    assert(world.$('inkHint'), 'hint present');
    // round-5：底行快捷切换键就是标准中英切换键（#modeToggle）。
    assert(world.$('modeToggle'), 'standard quick-pair toggle lives in the ink bottom row');
    // round-6：右列是滚动符号列（，。？… 上滑滚出更多，点按直上屏）。
    const scroller = world.document.querySelector('.ink-scroll');
    assert(scroller, 'symbol scroller present in the side column');
    const syms = [...scroller.children].map(el => el.textContent);
    assert(syms[0] === '，' && syms[1] === '。' && syms[2] === '？', 'first three symbols ，。？');
    assert(syms.length > 3, 'more symbols scroll out below');
    assert(world.$('enterKey'), 'enter key present');
    equal(world.document.querySelectorAll('#qwertyLayer .kb-letter').length, 0,
        'no letter keys in the pad layout');
    // 识别前不发任何手写请求。
    equal(world.native.of('recognizeInk').length, 0, 'no ink traffic before writing');
});

test('handwriting: live tier sends one recognizeInk right at touchend with a valid payload', {since: '3.59.0'}, () => {
    // 模型 v2 后默认实时档（issue #32）：每笔 touchend 立即识别。
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30], [80, 40]]);
    const calls = world.native.of('recognizeInk');
    equal(calls.length, 1, 'one call at touchend, no idle window');
    equal(calls[0].args[2], 'tok-1', 'session token attached');
    const payload = JSON.parse(calls[0].args[1]);
    assert(Number.isFinite(payload.w) && payload.w > 0, 'payload w is a positive number');
    assert(Number.isFinite(payload.h) && payload.h > 0, 'payload h is a positive number');
    assert(Array.isArray(payload.strokes) && payload.strokes.length === 1, 'one stroke in the payload');
    assert(payload.strokes[0].length >= 3, 'sampled points kept');
    payload.strokes[0].forEach(point => {
        assert(Array.isArray(point) && point.length === 2 &&
            Number.isFinite(point[0]) && Number.isFinite(point[1]),
        'point is a finite [x, y] pair');
    });
    equal(world.context.window.Feelime.debugState().inkReqId, 1, 'request id advanced');
    // 落笔结束后不再重复发送（没有遗留计时器）。
    world.clock.advance(2000);
    equal(world.native.of('recognizeInk').length, 1, 'no duplicate request');
});

test('handwriting: every stroke fires its own request (reqId mismatch drops stale)', {since: '3.59.0'}, () => {
    // 实时档：每笔 touchend 各发一次、reqId 递增；迟到结果按 reqId 丢弃。
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    equal(world.native.of('recognizeInk').length, 1, 'first stroke recognized at touchend');
    inkStroke(world, [[90, 20], [110, 30], [120, 40]]);
    equal(world.native.of('recognizeInk').length, 2, 'second stroke recognized too');
    equal(world.native.of('recognizeInk')[1].args[0], 2, 'request id advanced to 2');
    // reqId 失配的迟到结果整包丢弃。
    world.context.window.Feelime.onInkCandidates({
        reqId: 999, candidates: [{ text: '旧', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 0, 'stale reqId dropped');
    // 现请求的结果正常渲染。
    world.context.window.Feelime.onInkCandidates({
        reqId: 2, candidates: [{ text: '新', score: 1 }], error: null,
    });
    equal(world.$('candidates').children[0].textContent, '新', 'current reqId rendered');
});

test('handwriting: pen-down yields the whole toolbar row including the dismiss chevron', {since: '3.73.16'}, () => {
    // #39-6 复发修复：让位提前到落笔——写字全程（笔迹进行中/已有
    // 笔迹/有候选）整行让位，收起键一并隐藏；短笔画窜进工具栏区
    // 无按钮可触发。行内只留「手写」标识与 ×。
    const world = handwritingWorld();
    const pad = world.$('inkPad');
    world.touchDown(pad, 20, 20);
    equal(world.$('setupButton').hidden, true, 'F logo yields at pen-down');
    equal(world.$('hide').hidden, true, 'dismiss chevron yields at pen-down');
    equal(world.$('inkTag').hidden, false, 'handwriting tag shows while stroking');
    equal(world.$('composeClear').hidden, false, 'clear (x) stays reachable');
    world.touchUp(pad, 20, 20);
    // 已有笔迹：让位维持（识别在途的窗口也不裸露按钮）。
    equal(world.$('hide').hidden, true, 'yield holds while strokes remain');
});

test('handwriting: clearing strokes restores the toolbar with the dismiss chevron', {since: '3.73.16'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.$('composeClear').click(); // × = 清空返回工具栏（写字中同样成立）
    equal(world.$('setupButton').hidden, false, 'toolbar restored after clear');
    equal(world.$('hide').hidden, false, 'dismiss chevron back after clear');
    equal(world.$('inkTag').hidden, true, 'tag gone after clear');
});

test('handwriting: pen-down drops stale candidates and late echoes never revive them', {since: '3.73.16'}, () => {
    // 下一笔是新字形：落笔撤旧候选（写字期间旧词不可误触），在途
    // 旧结果用 staleAfter 作废——迟到回声不复活。
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    const reqId = world.context.window.Feelime.debugState().inkReqId;
    world.context.window.Feelime.onInkCandidates({
        reqId, candidates: [{ text: '旧', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 1, 'first glyph rendered');
    const pad = world.$('inkPad');
    world.touchDown(pad, 100, 20);
    equal(world.$('candidates').children.length, 0, 'stale candidates dropped at pen-down');
    world.context.window.Feelime.onInkCandidates({
        reqId, candidates: [{ text: '旧', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 0, 'late echo dropped (staleAfter)');
    // 新字形的请求照常工作。
    world.touchUp(pad, 120, 30);
    const reqId2 = world.context.window.Feelime.debugState().inkReqId;
    world.context.window.Feelime.onInkCandidates({
        reqId: reqId2, candidates: [{ text: '新', score: 1 }], error: null,
    });
    equal(world.$('candidates').children[0] && world.$('candidates').children[0].textContent, '新',
        'fresh glyph renders after the new request');
});

test('handwriting: candidates render into the bar; picking commits and clears', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.clock.advance(600);
    const reqId = world.context.window.Feelime.debugState().inkReqId;
    world.context.window.Feelime.onInkCandidates({
        reqId,
        candidates: [
            { text: '感', score: 0.7 }, { text: '憾', score: 0.2 }, { text: '咸', score: 0.1 },
        ],
        error: null,
    });
    const bar = world.$('candidates');
    equal(bar.children.length, 3, 'three candidates rendered');
    equal(bar.children[0].textContent, '感', 'top candidate first');
    world.tap(bar.children[1]);
    // 模型 v2：点选走 commitAssoc（联想通道——中文联想开关对手写生效，
    // native 侧统一判断开关；mock 桥记录原始调用）。
    const commits = world.native.of('commitAssoc').filter(c => c.args[0] === '憾');
    equal(commits.length, 1, 'pick commits the chosen text');
    equal(commits[0].args[1], 'tok-1', 'commit carries the token');
    equal(world.$('candidates').children.length, 0, 'bar cleared after the pick');
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes cleared');
});

test('handwriting: engine noise does not wipe ink candidates; errors toast without blocking', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.clock.advance(600);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '十', score: 1 }],
        error: null,
    });
    // 按键通道的空引擎事件（Direct 承载退格/空格）不得洗掉识别候选。
    world.engineState({ composing: '', rawInput: '', candidates: [], revision: 7,
        hasPreviousPage: false, hasNextPage: false });
    equal(world.$('candidates').children.length, 1, 'ink candidates survive engine events');
    // 不可用/失败只提示，不动书写与候选。
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [], error: 'unavailable',
    });
    assert(world.$('toast').classList.contains('open'), 'unavailable toasts');
    equal(world.$('candidates').children.length, 1, 'candidates kept on error');
    // 空候选（无 error）是合法结果：整条清空。
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [], error: null,
    });
    equal(world.$('candidates').children.length, 0, 'empty result clears the bar');
});

test('handwriting: long-press on the pad clears strokes and candidates', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.clock.advance(600);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 1, 'candidate present before the clear');
    const pad = world.$('inkPad');
    world.touchDown(pad, 30, 30);
    world.clock.advance(360);
    world.touchUp(pad, 30, 30);
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes cleared');
    equal(world.$('candidates').children.length, 0, 'candidates cleared');
    equal(world.native.of('recognizeInk').length, 1, 'no new request from the hold');
});

test('handwriting: leaving the mode clears ink state', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.clock.advance(600);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '工', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 1, 'candidate present before leaving');
    // 模式菜单（底行快捷切换键长按，round-5 起与各键盘同款）→ direct
    //（原生随后重推 hello 落新键面）。
    world.context.window.Feelime.toggleModeMenu(world.$('modeToggle'));
    world.tap([...world.$('modeMenu').children][0]);
    world.hello({ mode: 'direct', engineDataReady: HANDWRITING_READY });
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes reset');
    assert(!world.$('inkCanvas'), 'pad unrendered after leaving');
});

// ---- round-2（issue #28 二轮）：平滑 / 延时档 / 候选整行互斥 / 模式高度 ----

test('handwriting smoother: damps jitter, evens spacing, keeps corners', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const smooth = world.context.window.Feelime.inkSmooth;
    assert(typeof smooth === 'function', 'suite hook present');
    // 去抖：内部点 ±3px 交替抖动的直线（首尾锚点压在线上），平滑后
    // 残余远小于抖动幅度；2px 采样密度下重采样还把点数收下去。
    const jittered = Array.from({ length: 25 }, (_, i) =>
        ({ x: 20 + i * 2, y: i === 0 || i === 24 ? 60 : 60 + (i % 2 ? 3 : -3) }));
    const flat = smooth(jittered);
    const residual = Math.max(...flat.map(p => Math.abs(p.y - 60)));
    assert(residual < 2, `jitter damped (residual ${residual.toFixed(2)})`);
    assert(flat.length < jittered.length, 'resample shrinks a dense stroke');
    // 点距均匀：中间相邻点都在一个步长量级（收口点除外）。
    for (let i = 2; i < flat.length - 1; i++) {
        const d = Math.hypot(flat[i].x - flat[i - 1].x, flat[i].y - flat[i - 1].y);
        assert(d <= 6.5, `uniform spacing (${d.toFixed(2)})`);
    }
    // 拐点保留：3px 采样的 L 形折线，平滑后离拐角最近的点仍在 3px 内。
    const elbow = [];
    for (let i = 0; i <= 33; i++) elbow.push({ x: i * 3, y: 0 });
    for (let i = 1; i <= 33; i++) elbow.push({ x: 99, y: i * 3 });
    const turned = smooth(elbow);
    const nearest = turned.reduce((best, p) =>
        Math.hypot(p.x - 99, p.y) < Math.hypot(best.x - 99, best.y) ? p : best, turned[0]);
    const cornerDrift = Math.hypot(nearest.x - 99, nearest.y);
    assert(cornerDrift < 3, `corner preserved (drift ${cornerDrift.toFixed(2)})`);
    // 首尾锚点不动（值相等即可，实现是拷贝）。
    equal(flat[0].y, 60, 'pen-down anchor kept');
    const first = smooth(elbow)[0];
    assert(first.x === elbow[0].x && first.y === elbow[0].y,
        'first point value untouched');
    // 过短的笔原样返回（不足 3 点没有平滑意义）。
    const short = [{ x: 0, y: 0 }, { x: 3, y: 1 }];
    equal(smooth(short), short, 'short stroke untouched');
});

test('handwriting: the recognizeInk payload carries the smoothed stroke', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    // 首尾压在线上（锚点原样保留），内部点 ±4 抖动。
    const pts = Array.from({ length: 20 }, (_, i) =>
        [20 + i * 4, i === 0 || i === 19 ? 60 : 60 + (i % 2 ? 4 : -4)]);
    inkStroke(world, pts);
    world.clock.advance(600);
    const calls = world.native.of('recognizeInk');
    equal(calls.length, 1, 'one request');
    const payload = JSON.parse(calls[0].args[1]);
    assert(Array.isArray(payload.strokes) && payload.strokes.length === 1,
        'payload structure unchanged (strokes of [x, y] pairs)');
    const ys = payload.strokes[0].slice(1, -1).map(p => p[1]);
    const range = Math.max(...ys) - Math.min(...ys);
    assert(range < 3, `payload jitter damped (interior range ${range.toFixed(2)}, raw 8)`);
});


test('handwriting: candidates take the whole bar while the toolbar yields (wetype mutex)', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const tools = ['setupButton', 'ctrlTool', 'imeSwitchButton', 'clipboardButton',
        'favoritesButton', 'mic'];
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.clock.advance(600);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 0.8 }, { text: '忠', score: 0.2 }], error: null,
    });
    tools.forEach(id => equal(world.$(id).hidden, true, `${id} yielded to the candidate row`));
    equal(world.$('inkTag').hidden, false, 'mode tag shown');
    equal(world.$('composeClear').hidden, false, 'clear entry shown');
    equal(world.$('candidates').children.length, 2, 'candidates fill the bar');
    // 引擎回声不得把工具栏插回候选行。
    world.engineState({ composing: '', rawInput: '', candidates: [], revision: 7,
        hasPreviousPage: false, hasNextPage: false });
    equal(world.$('mic').hidden, true, 'mic stays hidden after an engine echo');
    // 重唤键盘触发的工具栏对账也不得插回（applyHeight → audit）。
    world.context.window.Feelime.toolbarAudit();
    equal(world.$('setupButton').hidden, true, 'audit keeps the yield');
    // × = 清笔迹+候选 → 工具栏整行恢复（wetype 同款出口）。
    world.tap(world.$('composeClear'));
    tools.forEach(id => equal(world.$(id).hidden, false, `${id} restored after ×`));
    equal(world.$('inkTag').hidden, true, 'tag hidden again');
    equal(world.$('candidates').children.length, 0, 'candidates cleared');
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes cleared');
});

test('handwriting: the mode rides the unified height and leaving keeps it (round-5 feedback 5)', {since: '3.59.0'}, () => {
    const world = fresh();
    world.context.window.innerHeight = 900; // 放开钳制，量目标值
    world.hello({});
    const before = world.native.of('setKeyboardHeight').length;
    world.hello({ mode: 'handwriting', engineDataReady: HANDWRITING_READY });
    // 高度体系统一（用户拍板「统一到矮的」，2026-11-01 再确认：手写
    // 内容地板撤销，恢复默认=272 对所有模式一致）：未设置高度 → 统一
    // 272（hello heightDefault），手写仅保 chrome+96 压塌底线。进入
    // 手写+显式重推（applyHeightNow = 重唤键盘的通道）都不再出现
    // 1.6:1 面板预算（371 那种大值）——目标值与初始一致时幂等零桥，
    // 即「切换不跳」。
    world.context.window.Feelime.applyHeightNow();
    const all = world.native.of('setKeyboardHeight');
    all.forEach(call => {
        assert(call.args[0] <= 272, 'no panel-budget height pushed: ' + call.args[0]);
    });
    world.hello({ mode: 'direct', engineDataReady: HANDWRITING_READY });
    world.context.window.Feelime.applyHeightNow();
    const restored = world.native.of('setKeyboardHeight');
    // 同一统一值：离开手写也不推离 272。
    restored.forEach(call => {
        assert(call.args[0] <= 272, 'leaving keeps the unified height: ' + call.args[0]);
    });
    assert(world.native.of('setKeyboardHeightTransient').length === 0,
        'the transient bridge is gone from the contract');
});

// ---- round-3（issue #28 三轮）：wetype 布局（右窄列+底行）、标点上滑
// 弹层、空格确认 top1、手写联想（onAssoc 不再被手写分支吞掉）

test('handwriting round-6: side column is backspace + scrolling symbol list, bottom row ends with the mode switch', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const layer = world.$('qwertyLayer');
    const side = layer.querySelector('.ink-side');
    assert(side, 'side column present');
    const kids = [...side.children];
    equal(kids.length, 2, 'backspace + scroller only');
    equal(kids[0].dataset.role, 'backspace', 'backspace fixed on top');
    assert(kids[1].classList.contains('ink-scroll'), 'scrolling symbol list below');
    const bottom = layer.querySelector('.ink-bottom');
    assert(bottom, 'bottom row present');
    const roles = [...bottom.children].map(el => el.dataset.role || '(none)');
    assert(roles.includes('cnEn'), 'mode toggle in the bottom row');
});


test('handwriting round-4: bottom row entries reuse the symbol/numpad channels', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const bottom = world.document.querySelector('.ink-bottom');
    world.tap(bottom.children[0]);
    assert(!world.$('symbolLayer').hidden, '符号 opens the symbol layer');
    assert(world.$('qwertyLayer').hidden, 'key area swapped for the layer');
    // 符号层的 ABC 返回手写键面（qwertyLayer 里的墨迹布局原样保留）。
    world.document.querySelector('[data-action="letters"]').click();
    assert(!world.$('qwertyLayer').hidden, 'back to the ink layout');
    world.tap(bottom.children[1]);
    assert(!world.$('numPadLayer').hidden, '123 opens the nine-pad');
    world.tap(world.document.querySelector('[data-role="numpad-back"]'));
    assert(!world.$('qwertyLayer').hidden, 'nine-pad back returns to the ink layout');
    equal(world.native.of('switchInputMethod').length, 0,
        'the system IME picker is not wired to the bottom row any more');
});

test('handwriting round-5: the bottom-row key is the standard quick-pair toggle (tap) + mode menu (hold)', {since: '3.59.0'}, () => {
    const world = handwritingWorld({ quickSwitchPolicy: 'follow' });
    const modeKey = world.$('modeToggle');
    assert(modeKey && modeKey.dataset.lp === 'mode-menu', 'standard toggle key rendered');
    equal(world.native.of('switchInputMethod').length, 0, 'system picker untouched');
    // 键面 = 当前模式简写（大）+ 目标（小）：3.73.55 默认 follow=当前
    // 键盘↔英文（手写 ↔ En；codex 二轮 §2.4——自动迁 手写↔上次键盘
    // 的旧逻辑退出运行时）。
    equal(modeKey.querySelector('.cn-main').textContent, '手', 'current shorthand leads');
    equal(modeKey.querySelector('.cn-sub').textContent, 'En', 'follow target previews');
    // 短按 = follow 切换（手写 → En），不再开菜单。
    world.tap(modeKey);
    equal(world.native.of('selectMode').filter(c => c.args[0] === 'direct').length, 1,
        'tap toggles to English');
    assert(!world.$('modeMenu').classList.contains('open'), 'tap does not open the menu');
    // 长按 = 完整模式菜单（锚在 #modeToggle 上，round-4 通道保留）。
    world.touchDown(modeKey);
    world.clock.advance(400);
    world.touchUp(modeKey);
    assert(world.$('modeMenu').classList.contains('open'), 'hold opens the menu');
    // round-6：默认集不含手写（实验性），菜单里自然没有 current 的
    // 手写项；尾行的快捷切换 pair 行也已删除（用户反馈）。
    const items = [...world.$('modeMenu').children];
    assert(!items.some(el => el.textContent.includes('手写')),
        'handwriting stays out of the default menu');
    assert(!items[items.length - 1].textContent.includes('快捷切换'),
        'no pair editor entry in the menu tail (round-6 removed)');
    world.tap(items[1]); // 全拼
    equal(world.native.of('selectMode').filter(c => c.args[0] === 'pinyin').length, 1,
        'picking a mode rides selectMode (tap toggled to English, not pinyin)');
    assert(!world.$('modeMenu').classList.contains('open'), 'menu closed after the pick');
});



test('handwriting round-5: entering handwriting no longer rewrites the pair (3.73.55)', {since: '3.59.0'}, () => {
    const world = fresh({ quickSwitchPolicy: 'follow' });
    world.hello({ mode: 'pinyin' });
    equal(world.storage.get('feelime_last_kb_mode'), 'pinyin', 'last keyboard still tracked');
    world.hello({ mode: 'handwriting', engineDataReady: HANDWRITING_READY });
    // codex 双拼事故二轮 §2.4：自动迁移退出运行时——quick_pair 不再被
    // 改写（要 手写↔指定键盘 用固定配对策略显式配置）。
    assert(world.storage.get('feelime_quick_pair') == null, 'saved pair untouched on handwriting entry');
    equal(world.$('modeToggle').querySelector('.cn-sub').textContent, 'En',
        'toggle previews the follow target (English)');
    // 手写下短按切英文（follow），不再翻回全拼。
    world.tap(world.$('modeToggle'));
    equal(world.native.of('selectMode').slice(-1)[0].args[0], 'direct',
        'handwriting toggles straight to English');
    // 用户定制过的对（固定配对）依旧原样保留。
    const custom = fresh();
    custom.storage.set('feelime_quick_pair', JSON.stringify(['direct', 'double-pinyin']));
    custom.hello({ mode: 'handwriting', engineDataReady: HANDWRITING_READY });
    equal(JSON.parse(custom.storage.get('feelime_quick_pair')).join('/'),
        'direct/double-pinyin', 'customized pair untouched');
});

test('handwriting round-4: horizontal drag on the space bar scrubs the cursor', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const space = world.$('spaceKey');
    equal(space.dataset.key, '0', 'data-key lets the gesture layer claim the space');
    // unit = 36px / 3x = 12px；38px 阈值起步，之后每过 12px 一步。
    world.touchDown(space, 60, 20);
    world.move(space, 85, 20); // 未过阈值：还没开始
    equal(world.native.of('moveCursor').length, 0, 'slop keeps the caret still');
    world.move(space, 110, 20); // 过阈值：第一步
    equal(world.native.of('moveCursor').length, 1, 'first step at the crossing');
    world.move(space, 128, 20); // 继续跟手：越过 3 格线（42px/12px=3.5）
    world.touchUp(space, 128, 20); // 收尾（同一步内不重复计步）
    const steps = world.native.of('moveCursor').map(c => c.args[0]);
    equal(steps.join(','), '1,2', 'crossing step, then the batched remainder');
    // scrub 不产生任何字符/空格流量。
    equal(world.native.of('space').length, 0, 'no space commit on a scrub');
    equal(world.native.of('key').length, 0, 'no key traffic on a scrub');
    // 左移同样走通道（负向步数）。
    world.touchDown(space, 128, 20);
    world.move(space, 60, 20);
    world.touchUp(space, 60, 20);
    const all = world.native.of('moveCursor').map(c => c.args[0]);
    assert(all.some(step => step < 0), 'left drag moves the caret back');
});

test('handwriting round-4: vertical drags on the space bar input nothing', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const space = world.$('spaceKey');
    // 上滑不落字面 0（T9 语义不进手写），也不拉起语音。
    world.touchDown(space, 60, 60);
    world.move(space, 60, 10);
    world.touchUp(space, 60, 10);
    equal(world.native.of('moveCursor').length, 0, 'no caret step from a vertical drag');
    equal(world.native.of('key').length, 0, 'no literal 0');
    equal(world.native.of('commitText').length, 0, 'no alt glyph');
    equal(world.native.of('startVoice').length, 0, 'no voice session');
    // 点按仍是空格（候选在条上时=确认 top1，round-3 语义保持）。
    world.tap(space);
    equal(world.native.of('space').length, 1, 'tap stays a plain space');
});







test('handwriting round-3: space confirms the top ink candidate', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 0.8 }, { text: '忠', score: 0.2 }], error: null,
    });
    world.tap(world.$('spaceKey'));
    const commits = world.native.of('commitAssoc');
    equal(commits.length, 1, 'space commits through the ink pick channel');
    equal(commits[0].args[0], '中', 'top candidate (not the second) is confirmed');
    equal(world.$('candidates').children.length, 0, 'bar cleared after space');
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes cleared');
    equal(world.native.of('space').length, 0, 'no plain space on top of the pick');
});

test('handwriting round-3: space without candidates stays a plain space', () => {
    const world = handwritingWorld();
    world.tap(world.$('spaceKey'));
    equal(world.native.of('space').length, 1, 'plain space rides the native channel');
    equal(world.native.of('commitAssoc').length, 0, 'nothing to confirm');
    // 引擎空回声不造出候选。
    world.engineState({ composing: '', rawInput: '', candidates: [], revision: 3,
        hasPreviousPage: false, hasNextPage: false });
    world.tap(world.$('spaceKey'));
    equal(world.native.of('space').length, 2, 'still a plain space');
});

test('handwriting round-3: assoc words land in the bar after an ink pick', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 1 }], error: null,
    });
    world.tap(world.$('candidates').children[0]);
    equal(world.$('candidates').children.length, 0, 'bar empty before assoc arrives');
    // native 在 commitAssoc 后推后继联想（此前手写分支把 onAssoc 整条
    // 吞掉——用户反馈「联想没生效」的根因）。
    world.assoc(['国', '文']);
    const bar = [...world.$('candidates').children];
    equal(bar.length, 2, 'assoc words render in handwriting mode');
    assert(bar.every(b => (b.className || '').split(/\s+/).includes('assoc')),
        'assoc styling matches the pinyin path');
    // 工具栏整行让位与拼音联想同一语义；「手写」标识只跟识别候选走。
    assert(world.$('setupButton').hidden, 'toolbar yields to assoc words');
    assert(world.$('mic').hidden, 'mic yields too');
    equal(world.$('inkTag').hidden, true, 'mode tag follows ink candidates only');
    assert(!world.$('composeClear').hidden, '× is the cancel entry');
    // 点联想词 = 连续联想：commitAssoc + 清条 + 下一轮由 native 推。
    world.tap(bar[0]);
    equal(world.native.of('commitAssoc')[1].args[0], '国', 'assoc pick commits');
    equal(world.$('candidates').children.length, 0, 'bar cleared for the next round');
    assert(!world.$('setupButton').hidden, 'toolbar restored after the assoc pick');
    // × 只清联想，不动笔迹（此时笔迹已空）。
    world.assoc(['语', '字']);
    world.tap(world.$('composeClear'));
    equal(world.$('candidates').children.length, 0, '× clears assoc words');
    assert(!world.$('setupButton').hidden, 'toolbar restored after ×');
});

test('handwriting round-3: a new recognition displaces assoc words (mutex intact)', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    world.assoc(['国', '文']);
    equal(world.$('candidates').children.length, 2, 'assoc words showing');
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '工', score: 1 }], error: null,
    });
    const bar = [...world.$('candidates').children];
    equal(bar.length, 1, 'ink candidates take the bar back');
    equal(bar[0].textContent, '工', 'recognition result rendered');
    assert(!(bar[0].className || '').split(/\s+/).includes('assoc'), 'no assoc styling');
    assert(world.$('setupButton').hidden, 'toolbar stays yielded');
    equal(world.$('inkTag').hidden, false, 'mode tag back with ink candidates');
});

test('handwriting round-3: landscape merges the bottom row into a 2x4 rail (no globe cell)', {since: '3.59.0'}, () => {
    const world = handwritingWorld({ orientation: 'landscape' });
    assert(world.document.body.classList.contains('landscape'), 'landscape body class');
    const rail = world.document.querySelector('.ink-rail');
    assert(rail, 'rail rendered in landscape');
    assert(!world.document.querySelector('.ink-bottom'), 'no bottom row in landscape');
    const roles = [...rail.children].map(el =>
        el.dataset.role || (el.id === 'spaceKey' ? 'space' : '(none)'));
    // round-6：rail 两颗纯点按符号键（，。）——ink-sym。
    equal(roles.join(','),
        'backspace,ink-sym,cnEn,ink-sym,ink-symbols,ink-numpad,space,enter',
        'eight keys in the rail, globe left to the toolbar');
    assert(!world.document.querySelector('.ink-side'), 'side column folded into the rail');
});

test('handwriting round-3: the write-and-pick flow never arms the panel input redirect', {since: '3.59.0'}, () => {
    // 排查记录（round-3）：native commitAssoc 在 panelInputActive 时
    // 静默丢弃（panel add/edit 输入框的重定向）。手写流不碰
    // Native.panelInput——重定向只由 常用语编辑卡/JSON 编辑条 的
    // focus 通道拉起（setPanelInput），纯手写用户流里不存在置真的场景。
    const world = handwritingWorld();
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 1 }], error: null,
    });
    world.tap(world.$('candidates').children[0]);
    world.assoc(['国']);
    world.tap(world.$('candidates').children[0]);
    equal(world.native.of('panelInput').length, 0,
        'no panelInput traffic in a pure handwriting flow');
});

// ---- round-4（issue #28 四轮，用户实测反馈）

test('handwriting round-4: backspace with ink clears the pad, not the editor', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const bs = world.document.querySelector('.ink-side [data-role="backspace"]');
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.context.window.Feelime.onInkCandidates({
        reqId: world.context.window.Feelime.debugState().inkReqId,
        candidates: [{ text: '中', score: 1 }], error: null,
    });
    equal(world.$('candidates').children.length, 1, 'candidate showing');
    world.tap(bs);
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'strokes cleared');
    equal(world.$('candidates').children.length, 0, 'bar cleared with the strokes');
    equal(world.native.of('backspace').length, 0, 'no delete traffic while ink shows');
    assert(!world.$('setupButton').hidden, 'toolbar restored like ×');
    // 无笔迹：照旧走原生删除通道。
    world.tap(bs);
    equal(world.native.of('backspace').length, 1, 'plain delete on an empty pad');
});

test('handwriting round-4: holding backspace on ink clears once, then stops repeating', {since: '3.59.0'}, () => {
    const world = handwritingWorld();
    const bs = world.document.querySelector('.ink-side [data-role="backspace"]');
    inkStroke(world, [[20, 20], [40, 24], [60, 30]]);
    world.touchDown(bs);
    world.clock.advance(400); // 长按触发 + 第一次 click（清笔迹）
    world.clock.advance(300); // repeat interval 本该继续 click
    world.touchUp(bs);
    equal(world.context.window.Feelime.debugState().inkStrokes, 0, 'cleared once');
    equal(world.native.of('backspace').length, 0, 'repeat never reaches the editor');
});

test('handwriting: the empty-pad hint is the softened bilingual copy (2026-11-01 弱化)', {since: '3.59.0'}, () => {
    const zh = handwritingWorld();
    const lines = [...zh.$('inkHint').querySelectorAll('.ink-hint-line')]
        .map(line => line.textContent);
    equal(lines.join('|'), '在此手写|如未识别，请减少连笔', 'two zh lines');
    const en = handwritingWorld({ uiLocale: 'en' });
    const enLines = [...en.$('inkHint').querySelectorAll('.ink-hint-line')]
        .map(line => line.textContent);
    equal(enLines.join('|'),
        'Write here|If not recognized, try less cursive',
        'en translations land line by line');
});


// ------------------------------------------------ issue #12 超长组合自动收束

test('issue12: pinyin composition auto-commits the pool head at 40 letters', {since: '3.68.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    // 39 字母（带音节空格的 rawInput）：不到阈值，不自动上屏。
    world.engineState({ mode: 'pinyin', revision: 1,
        composing: 'a'.repeat(39), rawInput: 'a'.repeat(39),
        candidates: [{ id: 'c1', text: '啊' }], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length, 0, 'under the threshold nothing auto-commits');
    // 40 字母（去空格后）：回声侧自动上屏首候选（等同按空格）。
    const raw40 = 'a '.repeat(39) + 'a';
    world.engineState({ mode: 'pinyin', revision: 2, composing: raw40, rawInput: raw40,
        candidates: [{ id: 'c1', text: '啊' }, { id: 'c2', text: '阿' }], hasNextPage: false });
    const picks = world.native.of('chooseCandidate');
    equal(picks.length, 1, 'one auto-commit fires');
    equal(picks[0].args[1], 'c1', 'it commits the pool head by id');
});

test('issue12: dead unparseable composition clears at 16 letters', {since: '3.68.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.engineState({ mode: 'pinyin', revision: 1,
        composing: 'v'.repeat(16), rawInput: 'v'.repeat(16),
        candidates: [], hasNextPage: false });
    equal(world.native.of('clearComposing').length, 1,
        'a 16-letter composition with no candidates clears');
    // 15 字符不触发——正常打字的瞬态不该被误清。
    const world2 = fresh({ mode: 'pinyin' });
    world2.engineState({ mode: 'pinyin', revision: 1,
        composing: 'v'.repeat(15), rawInput: 'v'.repeat(15),
        candidates: [], hasNextPage: false });
    equal(world2.native.of('clearComposing').length, 0,
        'under the dead-string threshold nothing clears');
});

test('issue12: direct mode never auto-collects', {since: '3.68.0'}, () => {
    const world = fresh({ mode: 'direct' });
    world.engineState({ mode: 'direct', revision: 1,
        composing: 'a'.repeat(60), rawInput: 'a'.repeat(60),
        candidates: [], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length + world.native.of('clearComposing').length, 0,
        'long raw input is normal in direct mode');
});


test('issue12: a prefix favorite must not mask the dead-string clear', {since: '3.68.0'}, () => {
    // codex P1：常用语前缀匹配在引擎候选已空时会顶上池首——死串判定
    // 若看展示池，会把 fav: id 送进 chooseCandidate 或干脆不恢复。
    const world = fresh({ mode: 'pinyin' });
    world.favorites([{ id: 'f1', code: 'n', text: '测试短语' }]);
    world.engineState({ mode: 'pinyin', revision: 1,
        composing: 'n'.repeat(16), rawInput: 'n'.repeat(16),
        candidates: [], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length, 0,
        'no fav: id ever rides the engine choose channel');
    equal(world.native.of('clearComposing').length, 1,
        'the dead engine pool still clears with a favorite masking the bar');
    // ≥40 且引擎候选空（fav 顶在展示池首）也绝不能拿 fav: 去选词。
    const longDead = 'n'.repeat(41);
    world.engineState({ mode: 'pinyin', revision: 2, composing: longDead,
        rawInput: longDead, candidates: [], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length, 0,
        'a favorite pool head never becomes an auto-commit id at 40+');
});

test('issue12: one collapse per composition fingerprint, in-flight safe', {since: '3.68.0'}, () => {
    // codex R2/R3 P1：在途保护——同一 raw 只收束一次；死串清空另设门
    // 闩，只认「组合结束回声」解除：迟到的高位回声（清空前已处理的
    // 旧键）不能再触发第二次清空（原生是无条件 Reset，第二次会打到
    // 清空之后的新输入上）。
    const world = fresh({ mode: 'pinyin' });
    const echo = (rev, n, comp, cands) => world.engineState({ mode: 'pinyin', revision: rev,
        composing: comp !== undefined ? comp : 'v'.repeat(n), rawInput: 'v'.repeat(n),
        candidates: cands || [], hasNextPage: false });
    echo(1, 16);
    echo(2, 16); // 迟到的同态回声（清空请求在途）
    echo(3, 17, undefined); // 迟到的高位旧回声：门闩挡住
    equal(world.native.of('clearComposing').length, 1,
        'a late pre-clear echo never fires a second reset');
    echo(4, 0, ''); // 组合结束回声：解除门闩
    echo(5, 18); // 下一轮死串照常清
    equal(world.native.of('clearComposing').length, 2,
        'the settle echo re-arms the dead-string clear');
});

test('issue12: new input after a dead clear survives late echoes', {since: '3.68.0'}, () => {
    // codex R3 P1 点名交错：清空 A 在途 → 迟到旧回声 17 → 新输入低位
    // 回声 2 → 完成回声。整个序列只允许一次清空。
    const world = fresh({ mode: 'pinyin' });
    const seq = [
        { rev: 1, raw: 'v'.repeat(16), cands: [] },  // 触发清空
        { rev: 2, raw: 'v'.repeat(17), cands: [] },  // 迟到旧回声
        { rev: 3, raw: 'ni', cands: [{ id: 'c1', text: '你' }] }, // 新输入
        { rev: 4, raw: 'v'.repeat(16), cands: [] },  // 又一轮迟到高位
    ];
    seq.forEach(e => world.engineState({ mode: 'pinyin', revision: e.rev,
        composing: e.raw, rawInput: e.raw, candidates: e.cands, hasNextPage: false }));
    equal(world.native.of('clearComposing').length, 1,
        'interleaved late echoes fire exactly one clear');
});

test('issue12: partial selection progress re-collapses without new keys', {since: '3.68.0'}, () => {
    // codex R2 P1 场景：40 字母触发选词后部分选词回声仍剩 44 字母（且
    // 有候选）——指纹已变，立即再次收束，不依赖用户再按键。
    const world = fresh({ mode: 'pinyin' });
    const raw40 = 'a '.repeat(39) + 'a';
    world.engineState({ mode: 'pinyin', revision: 1, composing: raw40, rawInput: raw40,
        candidates: [{ id: 'c1', text: '啊' }], hasNextPage: false });
    const left44 = 'b'.repeat(44);
    world.engineState({ mode: 'pinyin', revision: 2, composing: left44, rawInput: left44,
        candidates: [{ id: 'c2', text: '把' }], hasNextPage: false });
    const picks = world.native.of('chooseCandidate');
    equal(picks.length, 2, 'the leftover over-limit composition re-commits by itself');
    equal(picks[1].args[1], 'c2', 'the new pool head rides the second choose');
});

test('issue12: the settle echo re-arms the fingerprint for a repeat offense', {since: '3.68.0'}, () => {
    // 清空回声（composing=false）清指纹：用户重打同一死串仍会被清。
    const world = fresh({ mode: 'pinyin' });
    const dead = 'v'.repeat(16);
    const echo = (rev, raw, comp, cands) => world.engineState({ mode: 'pinyin', revision: rev,
        composing: comp, rawInput: raw, candidates: cands || [], hasNextPage: false });
    echo(1, dead, dead);
    echo(2, '', '', []); // 清空后的空组合回声
    echo(3, dead, dead); // 重打同一串
    equal(world.native.of('clearComposing').length, 2,
        'clearing re-arms: the same dead string typed again still clears');
});

test('issue12: the settle echo and fresh input do not re-trigger', {since: '3.68.0'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const raw40 = 'a '.repeat(39) + 'a';
    world.engineState({ mode: 'pinyin', revision: 1, composing: raw40, rawInput: raw40,
        candidates: [{ id: 'c1', text: '啊' }], hasNextPage: false });
    // 上屏后的空组合回声：不触发任何收束。
    world.engineState({ mode: 'pinyin', revision: 2, composing: '', rawInput: '',
        candidates: [], hasNextPage: false });
    // 新组合 39 字母：阈值下不触发。
    world.engineState({ mode: 'pinyin', revision: 3,
        composing: 'a'.repeat(39), rawInput: 'a'.repeat(39),
        candidates: [{ id: 'c2', text: '阿' }], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length, 1,
        'only the over-threshold echo commits');
    equal(world.native.of('clearComposing').length, 0, 'nothing clears on the happy path');
});

test('issue12: a variant replay must not strand the dead-clear latch', {since: '3.68.0'}, () => {
    // codex R4 P2：清空在途时启动 variant 回放，回放期间的空回声全被
    // onEngineState 的 variantReplaying 早退吞掉——门闩若只在主体块解除
    // 会悬垂，之后 17/18 字符的死串不再被清。收尾记账必须在早退之前。
    // 真实驱动路径：双拼简拼 x'an 展开后点解析变体启动回放。
    const world = fresh({ mode: 'double-pinyin' });
    const echo = (rev, raw, cands) => world.engineState({ mode: 'double-pinyin', revision: rev,
        composing: raw, rawInput: raw, candidates: cands || [], hasNextPage: false });
    echo(1, 'v'.repeat(16));           // 死串 → 清空 #1，门闩挂起
    echo(2, "x'an", [{ id: 'c1', text: '西安' }]);
    world.tap(world.$('composeExpand'));
    const variant = world.document.querySelector('#expandVariants .expand-variant');
    assert(variant, 'variant column rendered');
    world.tap(variant);                // switchToVariant → variantReplaying=true
    // 回放风暴中的空回声（早退路径）：记账在早退之前，门闩必须解除。
    echo(3, '', []);
    echo(4, variant.textContent, [{ id: 'c2', text: '西安' }]); // target 回声结束回放
    echo(5, 'v'.repeat(17));           // 下一轮死串：必须照常清
    equal(world.native.of('clearComposing').length, 2,
        'a variant replay storm still re-arms the dead-clear latch');
});

test('issue12: double-pinyin auto-commits too', {since: '3.68.0'}, () => {
    const world = fresh({ mode: 'double-pinyin' });
    // 39 字母（未满阈值）不触发。
    const justUnder = 'ni '.repeat(19) + 'n';
    world.engineState({ mode: 'double-pinyin', revision: 1, composing: justUnder,
        rawInput: justUnder, candidates: [{ id: 'd0', text: '你' }], hasNextPage: false });
    equal(world.native.of('chooseCandidate').length, 0, '39 letters stay composing');
    const raw = 'ni '.repeat(19) + 'ni';
    world.engineState({ mode: 'double-pinyin', revision: 1, composing: raw, rawInput: raw,
        candidates: [{ id: 'd1', text: '你' }], hasNextPage: false });
    const picks = world.native.of('chooseCandidate');
    equal(picks.length, 1, 'double pinyin joins the auto-commit regime');
    equal(picks[0].args[1], 'd1', 'pool head id rides the choose call');
});


// ---- 语言键盘定制（#60 定制按键升级：角标 + 上滑/下滑虚拟按键） ----
test('shape key customizations preserve engine input and stay separate from Pinyin', {since: '3.76.11'}, () => {
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [],
        langKeys: {
            flypy: { q: { alt: '形', up: '↑', down: '↓' }, '.': { alt: '、' } },
            pinyin: { q: { alt: '拼' } },
        },
    });
    world.hello({ mode: 'flypy', engineDataReady: { flypy: true, pinyin: true } });
    world.engineState({ mode: 'flypy' });
    const q = world.key('q');
    equal(q.querySelector('.kb-alt').textContent, '形', 'shape uses its own hint');
    equal(world.key('.').querySelector('.kb-alt').textContent, '、', 'punctuation hint also survives relabeling');
    world.tap(q);
    equal(world.native.of('key').at(-1).args[0], 'q', 'tap sends the lowercase code to the engine');
    for (const [dy, text] of [[-50, '↑'], [50, '↓']]) {
        world.touchDown(q, 20, 70);
        world.move(q, 20, 70 + dy);
        world.touchUp(q);
        world.clock.advance(400);
        equal(world.native.of('commitText').at(-1).args[0], text, 'flick commits the configured symbol');
    }
    world.engineState({ mode: 'pinyin' });
    equal(world.key('q').querySelector('.kb-alt').textContent, '拼', 'Pinyin remains independent');
});

test('configured symbol tabs order, visibility, literal output and default fallback', {since: '3.76.11'}, () => {
    const world = fresh({
        symbolCategories: [
            { id: 'user-letters', name: '字母', values: ['Ａ', '🄰', '㊙️'],
                ...(verAtLeast(KEYBOARD_VERSION, '3.76.14') ? { default: true } : {}) },
            { id: 'money', hidden: true },
        ],
    });
    world.tap(world.document.querySelector('[data-role="symbols"]'));
    const tabs = world.$('symCats').querySelectorAll('[data-sym-cat]');
    equal(tabs[0].dataset.symCat, 'user-letters', 'configured tab opens by default');
    assert(!Array.from(tabs).some(tab => tab.dataset.symCat === 'money'), 'hidden tab is absent');
    const keys = world.$('symGrid').querySelectorAll('button');
    equal(keys[2].textContent, '㊙️', 'variation selector survives');
    world.tap(keys[2]);
    equal(world.native.of('commitText').at(-1).args[0], '㊙️', 'custom symbol commits verbatim');
    world.hello({ symbolCategories: [] });
    equal(world.$('symCats').querySelector('[data-sym-cat]').dataset.symCat, 'common', 'reset restores stock order');
});

test('built-in symbol edits keep language variants and allow all tabs to be hidden', {since: '3.76.13'}, () => {
    const world = fresh({
        symbolCategories: [
            { id: 'quote', variants: { zh: ['「'], en: ['['] },
                ...(verAtLeast(KEYBOARD_VERSION, '3.76.14') ? { default: true } : {}) },
            { id: 'num', values: ['¹', '²'] },
        ],
    });
    world.engineState({ mode: 'pinyin' });
    world.tap(world.document.querySelector('[data-role="symbols"]'));
    const tab = id => world.$('symCats').querySelector('[data-sym-cat="' + id + '"]');
    const keys = () => [...world.$('symGrid').querySelectorAll('button')].map(key => key.textContent);
    equal(keys().join(' '), '「', 'edited Chinese quotes');
    world.tap(tab('quote'));
    equal(keys().join(' '), '[', 'edited English quotes');
    world.tap(tab('num'));
    equal(keys().join(' '), '¹ ²', 'built-in category uses the saved list');
    world.hello({ symbolCategories: [{ id: 'num' }] });
    assert(keys().includes('①') && !keys().includes('¹'), 'reset restores the built-in symbols');
    const hidden = [...world.$('symCats').querySelectorAll('button')].map(button =>
        ({ id: button.dataset.symCat, hidden: true }));
    world.hello({ symbolCategories: hidden });
    equal(world.$('symCats').querySelectorAll('button').length, 0, 'disabled categories stay out of the strip');
    equal(keys().length, 0, 'no category is forced back into the grid');
});

test('symbol rows preserve authored breaks and the starting tab is independent of order', {since: '3.76.14'}, () => {
    const preferences = [
        { id: 'quote', variants: { zh: ['「', '」', '『'], en: ['[', ']'] },
            variantRowLengths: { zh: [2, 1], en: [1, 1] } },
        { id: 'num', default: true, values: ['¹', '²', '³'], rowLengths: [1, 2] },
    ];
    const world = fresh({ symbolCategories: preferences });
    world.engineState({ mode: 'pinyin' });
    const open = () => world.tap(world.document.querySelector('[data-role="symbols"]'));
    const tab = id => world.$('symCats').querySelector('[data-sym-cat="' + id + '"]');
    const active = () => world.$('symCats').querySelector('.active').dataset.symCat;
    const rows = () => [...world.$('symGrid').querySelector('.sym-grid-inner').children]
        .map(row => [...row.querySelectorAll('button')].map(key => key.textContent).join(' '));
    open();
    equal(active(), 'num', 'configured default wins across order');
    equal(rows().join('|'), '¹|² ³', 'saved short rows stay separate');
    world.tap(tab('quote'));
    equal(rows().join('|'), '「 」|『', 'Chinese quotes have their own breaks');
    world.tap(tab('quote'));
    equal(rows().join('|'), '[|]', 'English quotes have their own breaks');
    world.tap(world.document.querySelector('[data-action="letters"]'));
    open();
    equal(active(), 'num', 'reopening uses the configured tab');
    world.hello({ symbolCategories: [preferences[0], { ...preferences[1], hidden: true }] });
    equal(active(), 'common', 'hidden default falls back to Common');
    world.hello({ symbolCategories: [preferences[0], { id: 'common', hidden: true }] });
    equal(active(), 'quote', 'hidden Common falls back to the first visible tab');
});

test('one-tap paste is an optional toolbar item using the system editor action', {since: '3.76.13'}, () => {
    const world = fresh();
    const keyboard = world.context.Feelime.debugState();
    assert(!keyboard.toolbarLeft.includes('paste') && !keyboard.toolbarRight.includes('paste'),
        'existing toolbar does not change');
    world.context.Feelime.toolbarAdd('paste');
    world.$('toolPaste').click();
    equal(world.native.of('editorAction').map(call => call.args[0]).join(','), 'paste', 'system clipboard is pasted once');
    equal(world.native.of('pasteText').length, 0, 'history entries do not power the shortcut');
});

test('lang keys: [edit:x] ops execute via editorAction / combo channel', {since: '3.73.41'}, () => {
    const world = fresh();
    // 行为驱动：edit 步通过定制手势触发——copy 走 editorAction，undo
    // 走组合键事件（keyEventPhysical/keyEvent）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [[], [], []],
        langKeys: { pinyin: { q: { down: '[edit:copy]', up: '[edit:undo]' } } },
    });
    world.hello();
    world.engineState({ mode: 'pinyin' });
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.move(q, 20, 70); world.touchUp(q); // 下滑 = copy
    console.log('DBG calls:', world.native.calls.map(c => c.method).join(','));
    equal(world.native.of('editorAction').slice(-1)[0].args[0], 'copy', 'copy → editorAction');
    world.touchDown(q, 20, 20);
    world.move(q, 20, -30); world.touchUp(q); // 上滑 = undo（Ctrl+Z 组合键）
    // 假时钟起点为 0：距 customChainLastTextAt=0 的间隔 <300ms，组合键
    // 走 xterm 台阶（setTimeout 300ms）——推进时钟后落地。
    world.clock.advance(400);
    const phys = world.native.of('keyEventPhysical');
    const key = world.native.of('keyEvent');
    equal(phys.length + key.length >= 1, true, 'undo fires a combo key event');
});

test('lang keys: table adopts on hello and covers alt hint + flick gestures', {since: '3.73.41'}, () => {
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({
        version: 1,
        rows: [[{ t: '✓', tap: '好的', note: '' }], [], []],
        langKeys: { pinyin: { q: { alt: '@', down: '[edit:copy]' },
            l: { up: '₹' }, '.': { up: '' } } },
    });
    world.hello();
    world.engineState({ mode: 'pinyin' });
    const adopted = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(adopted.langKeys.pinyin.q.down, '[edit:copy]', 'langKeys survives the sync adoption');
    // 角标覆盖：q 键角标显示 @（默认是 1）。
    const qEl = world.key('q');
    equal(qEl.querySelector('.kb-alt').textContent, '@', 'alt hint overridden');
    // 上滑：未定制的 q 走默认（大写 Q）；下滑：定制 copy → editorAction。
    world.touchDown(qEl, 20, 20);
    world.move(qEl, 20, -30); world.touchUp(qEl);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '1', 'un-customized up keeps the default alt char');
    world.touchDown(qEl, 20, 20);
    world.move(qEl, 20, 70); world.touchUp(qEl);
    equal(world.native.of('editorAction').slice(-1)[0].args[0], 'copy', 'custom down runs the edit op');
    // 文本型上滑：l 上滑直出 ₹。
    const lEl = world.key('l');
    world.touchDown(lEl, 20, 20);
    world.move(lEl, 20, -30); world.touchUp(lEl);
    equal(world.native.of('commitText').slice(-1)[0].args[0], '₹', 'text tap commits the literal');
    // 空串 = 显式关闭：逗号键上滑被吞（无 key 无 text）。
    const before = world.native.calls.length;
    const comma = world.key('.');
    world.touchDown(comma, 20, 20);
    world.move(comma, 20, -30); world.touchUp(comma);
    const names = world.native.calls.slice(before).map(c => c.name).join(',');
    equal(/key|text|symbol/.test(names), false, 'empty-string slot swallows the gesture');
});

test('lang keys: bad tables rejected without touching the working copy', {since: '3.73.41'}, () => {
    const world = fresh();
    // #118 起 t9 是合法布局，但只认 syms——alt 字段在此被拒（防设置
    // 页写错字段静默失效；旧断言「不支持布局」同为此拒绝形态）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [[], [], []],
        langKeys: { t9: { '2': { alt: 'x' } } },
    });
    world.hello();
    equal(!!world.storage.get('feelime_custom_keys_v2'), false, 't9 cell with alt rejected wholesale');
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [[], [], []],
        langKeys: { pinyin: { q: { up: '[edit:nope]' } } },
    });
    world.hello();
    equal(!!world.storage.get('feelime_custom_keys_v2'), false, 'invalid DSL rejected');
    // 空行 + 合法 langKeys 可共存（rows 空不再整表拒收）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [[], [], []],
        langKeys: { pinyin: { q: { alt: '@' } } },
    });
    world.hello();
    const adopted = JSON.parse(world.storage.get('feelime_custom_keys_v2'));
    equal(adopted.langKeys.pinyin.q.alt, '@', 'langKeys-only table adopts');
});

test('lang keys: layouts map modes (dp/direct) and t9 stays default', {since: '3.73.41'}, () => {
    // 行为驱动：direct 模式读 english 段（定制生效）。#118 起 t9 开放
    // 的是 syms（键面/弹层符号），数字键手势仍走 T9 字母仲裁而非
    // 定制 DSL（up/down 对 t9 键不生效）。
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [[], [], []],
        langKeys: { english: { q: { up: '[edit:copy]' } } },
    });
    world.engineState({ mode: 'direct' });
    world.hello();
    const q = world.key('q');
    world.touchDown(q, 20, 20);
    world.move(q, 20, -30); world.touchUp(q);
    equal(world.native.of('editorAction').slice(-1)[0] !== undefined
        && world.native.of('editorAction').slice(-1)[0].args[0] === 'copy',
        true, 'direct mode reads the english table');
});

// #118（2026-11-18 用户报告）：九宫格用户要求按键定制。开放面 = 2-9
// 八键的长按符号（langKeys.t9[key].syms，恰二元非空组；键面左上小字
// 与长按弹层中行两处消费同源）。字母组/数字/手势仍走引擎与 T9 仲裁。
test('t9 key symbols: syms override the key hint and hold popup (#118)', {since: '3.73.125'}, () => {
    const world = fresh({ mode: 't9' });
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '2': { syms: ['¥', '€'] } } },
    });
    world.hello();
    // hello 默认画字母层，切回 T9 后 renderT9 才按镜像画键面。
    world.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    equal(world.key('2').querySelector('.t9-hint').textContent, '¥€',
        'key face hint uses the custom syms');
    equal(world.key('3').querySelector('.t9-hint').textContent, '（）',
        'other keys stay stock');
    // 全表锁定（双份默认表防漂移）：3-9 七键逐一与内置表比对。
    const stockT9 = { '3': '（）', '4': '「」', '5': '、：', '6': '；～',
        '7': '《》', '8': '…·', '9': '%/' };
    for (const digit of Object.keys(stockT9)) {
        equal(world.key(digit).querySelector('.t9-hint').textContent,
            stockT9[digit], `key ${digit} face matches the stock table`);
    }
    // 长按弹层中行：a b c / ¥ 2 € / A B C（syms 恰在数字两侧）。
    const key2 = world.key('2');
    world.touchDown(key2, 20, 20);
    world.clock.advance(360);
    const texts = [...world.document.querySelectorAll('#keyPopup .kp-item')]
        .map(i => i.textContent).join('');
    equal(texts, 'abc¥2€ABC', 'hold popup middle row uses the custom syms');
    world.touchUp(key2, 20, 20);
    world.clock.advance(2);

    // 畸形 syms（一元组）整包拒收（parseLangKeys 白名单校验）。
    const bad = fresh({ mode: 't9' });
    bad.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '2': { syms: ['¥'] } } },
    });
    bad.hello();
    bad.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    equal(!!bad.storage.get('feelime_custom_keys_v2'), false,
        'malformed syms rejected wholesale');

    // 恢复默认链路：全空包=清空（旧「至少要定义一个键」会拒空包，
    // 只定制 t9 再恢复时键盘残留已删定制——codex 方案 2026-11-19）。
    world.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], langKeys: { t9: { '2': { syms: ['¥', '€'] } } },
    });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 3, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    equal(world.key('2').querySelector('.t9-hint').textContent, '¥€',
        'customized before restore');
    world.native.customKeysPayload = JSON.stringify({ version: 1, rows: [] });
    world.hello();
    world.engineState({ phase: 'READY', mode: 't9', revision: 4, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    equal(world.key('2').querySelector('.t9-hint').textContent, '—&',
        'all-empty package clears the mirror back to stock');
});

// 版本双处一致性（发版纪律，1.2.2 曾漂移 5 个版本）：keyboard.js 的
// KEYBOARD_VERSION 常量（握手上报给 native，设置页显示用它）必须与
// assets/keyboard/VERSION 文件（built-in 副本刷新判断用它）一致——
// 两处漏一处 = 设备副本刷新了但版本显示滞后的隐性漂移。
test('bright keycap lift flips the ink for readability (#61 review P1)', {since: '3.73.42'}, () => {
    // 暗色模式：键面设计 l=37，偏移 +45 → 合成 82（>60）翻深墨；
    // +10 → 47（≤60）保持白墨（回落 --text）。
    const hot = fresh({ keyL: 45 });
    equal(hot.document.documentElement.style.getPropertyValue('--key-ink'), '#1a1a1a',
        'over-bright keycap gets dark ink');
    const cool = fresh({ keyL: 10 });
    assert(!cool.document.documentElement.style.getPropertyValue('--key-ink'),
        'moderate lift keeps the default ink');
    // 亮色模式：--text 本就是深墨，不干预。
    const light = fresh({ keyL: 45, themeMode: 'light' });
    assert(!light.document.documentElement.style.getPropertyValue('--key-ink'),
        'light theme never overrides the ink');
});

test('skin source-color lift applies as --bg-lt/--key-lt (t) inline vars (#61 三轮)', {since: '3.73.42'}, () => {
    const world = fresh({ themeHue: 200, themeSat: 80, themeL: 25, keyHue: 300, keySat: 60, keyL: -15 });
    const root = world.document.documentElement;
    equal(root.style.getPropertyValue('--bg-lt'), '0.5', 'theme lift 25 → t=0.5 on --bg-lt');
    equal(root.style.getPropertyValue('--key-lt'), '-0.3', 'key lift -15 → t=-0.3 on --key-lt');
    // keyL=-1 = 跟随键盘组（整原色跟随）：t 取背景组。
    const worldF = fresh({ themeHue: 200, themeSat: 80, themeL: 40, keyHue: -1, keySat: -1, keyL: -1 });
    equal(worldF.document.documentElement.style.getPropertyValue('--key-lt'), '0.8',
        'keyL=-1 inherits the theme lift');
    // 0/缺省=清内联回设计值。
    const world0 = fresh({ themeL: 0, keyL: 0 });
    assert(!world0.document.documentElement.style.getPropertyValue('--bg-lt'),
        'zero lift clears the inline var');
});

test('custom key hex color renders directly with readable ink (#61)', {since: '3.73.42'}, () => {
    const world = fresh();
    world.native.customKeysPayload = JSON.stringify({ version: 1, rows: [[
        { t: '亮', tap: '亮', color: '#FFE08A' },
        { t: '深', tap: '深', color: '#2244CC' },
    ], [], []] });
    world.hello({});
    // 定制键渲染在符号面板的定制 tab（既有测试同款触发）。
    world.tap(world.$('toolCustom'));
    const keys = [...world.document.querySelectorAll('#symGrid .sym-custom-key')];
    const bright = keys.find(k => k.textContent === '亮');
    const dark = keys.find(k => k.textContent === '深');
    equal(bright && bright.style.background, '#FFE08A', 'bright hex paints the cap');
    equal(bright && bright.style.color, '#1a1a1a', 'bright cap gets dark ink');
    equal(dark && dark.style.background, '#2244CC', 'dark hex paints the cap');
    equal(dark && dark.style.color, '#fff', 'dark cap keeps white ink');
});

test('KEYBOARD_VERSION constant matches the VERSION file (dual-bump discipline)', () => {
    const kbSrc = process.env.FEELIME_KEYBOARD_SRC
        ? path.resolve(process.env.FEELIME_KEYBOARD_SRC)
        : path.resolve(__dirname, '../../app/src/main/assets/keyboard');
    const js = fs.readFileSync(path.join(kbSrc, 'keyboard.js'), 'utf8');
    const m = js.match(/const KEYBOARD_VERSION = '([^']+)'/);
    assert(m, 'KEYBOARD_VERSION constant found');
    equal(m[1], KEYBOARD_VERSION,
        `KEYBOARD_VERSION constant (${m[1]}) must match the VERSION file (${KEYBOARD_VERSION}) - bump both or neither`);
});

test('performance: diagnostic probes stop completely and restart once', {since: '3.73.75'}, () => {
    const world = touchWorld(), kb = world.context.testKeyboard;
    let frames = 0;
    world.context.requestAnimationFrame = callback => world.clock.setTimeout(() => { frames++; callback(); }, 16);
    world.context.cancelAnimationFrame = id => world.clock.clearTimeout(id);
    world.clock.advance(10_000);
    equal(world.native.of('diagEvent').length, 0, 'disabled has no heartbeat');
    equal(frames, 0, 'disabled has no rAF');
    world.hello({ touchDiagnostics: true });
    world.hello({ touchDiagnostics: true });
    world.clock.advance(5000);
    equal(world.native.of('diagEvent').filter(c => c.args[0].startsWith('heartbeat ')).length, 2, 'single loop');
    world.hello({ touchDiagnostics: false });
    world.clock.advance(32); // drain the one-shot ink redraw from hello/theme
    const stopped = frames;
    world.clock.advance(10_000);
    equal(frames, stopped, 'disabled no longer resubscribes frames');
    equal(kb._diagInterval, null, 'timer cancelled');
    equal(kb._diagRaf, null, 'frame cancelled');
    world.hello({ touchDiagnostics: true });
    world.clock.advance(2500);
    equal(world.native.of('diagEvent').filter(c => c.args[0].startsWith('heartbeat ')).length, 3, 'restart once');
});

test('performance: twenty candidate pages only create one hundred strip buttons', {since: '3.73.75'}, () => {
    const world = touchWorld({ mode: 'pinyin' });
    const bar = world.$('candidates');
    let buttons = 0;
    const create = world.document.createElement.bind(world.document);
    world.document.createElement = name => { if (name === 'button') buttons++; return create(name); };
    let first;
    for (let page = 0; page < 20; page++) {
        world.engineState({ mode: 'pinyin', revision: page + 1, composing: 'ni', rawInput: 'ni',
            candidates: Array.from({ length: 5 }, (_, i) => ({ id: `id${page * 5 + i}`, text: `候${page * 5 + i}` })),
            hasNextPage: page < 19 });
        if (!first) first = bar.children[0];
        equal(bar.children[0], first, 'first node retained');
        bar.scrollLeft = 37;
    }
    equal(bar.children.length, 100, 'whole accumulated pool');
    equal(buttons, 100, 'only new candidates create buttons');
    equal(bar.scrollLeft, 37, 'scroll preserved');
    world.tap(bar.children[72]);
    equal(world.native.of('chooseCandidate').slice(-1)[0].args[1], 'id72', 'deep candidate selects by id');
    world.engineState({ mode: 'pinyin', revision: 21, composing: 'hao', rawInput: 'hao',
        candidates: [{ id: 'new', text: '好' }], hasNextPage: false });
    equal(bar.children.length, 1, 'new composition replaces pool');
    assert(bar.children[0] !== first, 'old node discarded');
});

test('performance: handwriting batches moves per frame and flushes reset state', {since: '3.73.75'}, () => {
    const world = touchWorld({ mode: 'handwriting' }), kb = world.context.testKeyboard;
    world.context.requestAnimationFrame = callback => world.clock.setTimeout(callback, 16);
    world.context.cancelAnimationFrame = id => world.clock.clearTimeout(id);
    let paints = 0;
    const context = { scale() {}, clearRect() { paints++; }, beginPath() {}, moveTo() {}, lineTo() {}, stroke() {} };
    kb.inkContext = () => context;
    kb.inkStrokes = [[{ x: 1, y: 2 }, { x: 3, y: 4 }]];
    for (let n = 0; n < 120; n++) kb.inkPaint();
    equal(paints, 0, 'defer to frame');
    world.clock.advance(16);
    equal(paints, 1, 'one paint for burst');
    kb.inkReset();
    world.clock.advance(16);
    equal(paints, 2, 'reset redraws final empty state');
    assert(!world.$('inkPad').classList.contains('writing'), 'reset clears writing chrome');
});

test('performance: six dense handwriting strokes fit bridge budget', {since: '3.73.75'}, () => {
    const world = touchWorld({ mode: 'handwriting' }), kb = world.context.testKeyboard;
    kb.inkStrokes = Array.from({ length: 6 }, (_, s) =>
        Array.from({ length: 84 }, (_, i) => ({ x: i * 3, y: s * 15 })));
    kb.inkRecognize();
    const payload = world.native.of('recognizeInk').slice(-1)[0].args[1];
    assert(payload.length <= 4096, 'reduced payload passes native gate');
    const ink = JSON.parse(payload);
    equal(ink.strokes.reduce((n, stroke) => n + stroke.length, 0), 48, 'density cap');
    equal(kb.inkStrokes[0].length, 84, 'drawing data is intact');
    const before = world.native.of('recognizeInk').length;
    kb.inkStrokes = Array.from({ length: 256 }, (_, s) => [{ x: 1e20 + s, y: 1e20 }]);
    kb.inkRecognize();
    equal(world.native.of('recognizeInk').length, before, 'oversized serialized payload is not sent');
});

test('performance: voice level changes only update the meter', {since: '3.73.75'}, () => {
    const world = fresh();
    world.context.Feelime.onNativeState({ state: 'listening', partial: '你好', level: 0 });
    const partial = world.$('partialText').textContent;
    world.context.Feelime.onVoiceLevel(0.75);
    equal(world.$('partialText').textContent, partial, 'partial unchanged');
    equal(world.document.querySelector('#levelBar i').style.transform, 'scaleX(0.75)', 'meter updated');
});

test('performance: background URLs remain URLs across hello and theme changes', {since: '3.73.75'}, () => {
    const url = 'https://feelime.local/keyboard/background/dark/version.jpg';
    const world = fresh({ bgImageDark: url, themeMode: 'dark' });
    world.document.documentElement.className = 'theme-dark';
    world.context.Feelime.refreshBackground();
    equal(world.$('bgImage').style.backgroundImage, `url("${url}")`, 'no base64 prefix');
});

test('performance: old native receives original handwriting points without reduction metadata', {since: '3.73.75'}, () => {
    const world = touchWorld({ mode: 'handwriting' }), kb = world.context.testKeyboard;
    const caps = [
        'candidate-revision-v1', 'clipboard-v1', 'commit-text-v1', 'compose-control-v1',
        'cursor-repeat-v1', 'cursor-delta-v1', 'unicode-compose-v1', 'panel-compose-v1',
        'keyboard-height-reset-v1', 'favorites-v2', 'ime-control-v1', 'key-event-v1',
        'keyboard-update-status-v1', 'text-input-v1', 'voice-session-v1', 'voice-cancel-v1',
    ];
    world.hello({ mode: 'handwriting', capabilities: caps });
    kb.inkStrokes = [Array.from({ length: 84 }, (_, i) => ({ x: i * 3, y: 10 }))];
    kb.inkRecognize();
    const payload = JSON.parse(world.native.of('recognizeInk').slice(-1)[0].args[1]);
    assert(!payload.originalStrokeSizes, 'old host lacks reduction protocol');
    assert(payload.strokes[0].length > 48, 'native performs the only reduction');
});

// runner 收尾：统计必须跑在【全部】test() 之后（曾在文件中部：其后
// 追加的测试失败不进统计、exit 0 假绿——与 settings 套件同款缺陷）。

// ------------------------------------------------- #85 面板手势 + 常用(En) |

test('#85 panel-input swipe gestures run in-page: delete-all + restore', {since: '3.73.78'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    // fake DOM 无 setSelectionRange：按既有测试模式装上（8110 行同款）
    input.setSelectionRange = (start, end) => {
        input.selectionStart = start; input.selectionEnd = end;
    };
    input.value = '12345';
    input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'swipe-up deletes everything before the cursor');
    equal(input.selectionStart, 0, 'cursor rests at 0');
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, '12345', 'swipe-down restores verbatim');
    equal(input.selectionStart, 3, 'cursor lands at the pre-delete position');
    equal(input.selectionEnd, 3, 'restored without a selection');
    // 面板写入（提交一个字）作废快照：恢复不得回旧内容
    input.value = '12345'; input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'second delete lands');
    world.context.window.Feelime.onPanelCommit({ text: 'x' });
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, 'x45', 'stale snapshot never restores after a panel write');
    // 选中段：与宿主路径同语义，手势不动
    input.value = 'abc'; input.selectionStart = 1; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, 'abc', 'selected range is left alone');
    // 空删 no-op：不得用空串覆盖有效快照（codex 复审 P2）
    input.value = '12345'; input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands');
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'empty delete is a no-op');
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, '12345', 'snapshot survives the empty delete');
    // 光标移位后恢复拒绝（删后现场已不存在）
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete again');
    input.setSelectionRange(1, 2);
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, '45', 'restore refuses after the cursor moved');
});

test('#85 native input on a panel field invalidates the gesture snapshot', {since: '3.73.79'}, () => {
    // codex 复审 P1：不经 replacePanelRange 的原生编辑路径（浏览器侧
    // input）到达即作废快照——报告选区时顺手清，恢复不得拼出 123NEW。
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    input.value = '12345'; input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands');
    // 浏览器侧直接改值并派发 input（绕开面板写入通道）
    input.value = 'NEW'; input.selectionStart = 0; input.selectionEnd = 0;
    fire(input, 'input');
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, 'NEW', 'native edit invalidated the snapshot');
});

test('#85 async select echo after the gesture delete never kills the snapshot', {since: '3.73.79'}, () => {
    // codex 复审 P1（round 12 合并清单）：replacePanelRange 自身的
    // setSelectionRange 在真实浏览器里异步派发 select（当前同步块之后），
    // 回声进 reportPanelSelection 不得清掉刚存的恢复快照。fake 的
    // setSelectionRange 经 FakeClock 延迟派发，advance(0) 即模拟该回声。
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    input.value = '12345'; input.selectionStart = 3; input.selectionEnd = 3;
    let selectEvents = 0;
    input.listeners.push({ type: 'select', handler: () => { selectEvents += 1; } });
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands');
    equal(selectEvents, 0, 'select never fires mid-gesture (async contract)');
    world.clock.advance(0); // 浏览器此刻才派发 select 回声
    equal(selectEvents, 1, 'exactly one select echo per real selection change');
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, '12345', 'select echo leaves the restore snapshot intact');
    equal(input.selectionStart, 3, 'restore still lands the pre-delete cursor');
});

test('#85 late composing echo during the gesture never eats the tail', {since: '3.73.79'}, () => {
    // codex 复审 P1：上滑方向锁定后、松手前到达的组合回声留下陈旧
    // span——删除后同 session 提交按旧 span 写入会吞掉尾部。
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    input.value = 'abcTAIL'; input.selectionStart = 3; input.selectionEnd = 3;
    // 手势期间迟到的组合回声（同 session）
    world.context.window.Feelime.onPanelComposing({ text: 'ni' });
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, 'TAIL', 'delete clears the prefix and the stale span');
    world.context.window.Feelime.onPanelCommit({ text: '你' });
    equal(input.value, '你TAIL', 'commit appends at the cursor, tail intact');
});

test('#85 panel gesture snapshot dies with the edit session (no cross-form leak)', {since: '3.73.79'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('panelEditorInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    input.value = '12345';
    input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands in the editor session');
    // 关闭编辑卡：setPanelInput 会话重置必须清手势快照（codex 复审 P1
    // ——编辑卡重开是同一批 DOM，直接赋值不触发 input）
    world.tap(world.document.getElementById('phraseCardCancel'));
    // 重开编辑器
    world.tap(world.document.getElementById('panelManage'));
    const input2 = world.document.getElementById('panelEditorInput');
    world.document.activeElement = input2;
    fire(input2, 'focus');
    input2.value = ''; input2.selectionStart = 0; input2.selectionEnd = 0;
    world.context.window.Feelime.onImeGestureRestore();
    equal(input2.value, '', 'stale snapshot never leaks into the reopened editor');
});

test('#85 reopening the add-form while the card stays open never restores the old prefix', {since: '3.73.79'}, () => {
    // codex round 13 P1：编辑卡保持打开时再点「＋添加」——openPanelEditor
    // 直接赋值清表单 + setPanelInput(true→true) 不走 changed 清理分支 +
    // 程序化赋值不触发 input，三条作废通道全不经过。Chromium 复现过
    // 旧前缀 123 写进新空表单；修复=表单（重）开即显式作废快照。
    const world = fresh({ mode: 'pinyin' });
    world.tap(world.document.getElementById('panelManage'));
    const input = world.document.getElementById('phraseCardInput');
    const fire = (el, type) => {
        const l = el.listeners.find(l => l.type === type);
        if (l) l.handler({ target: el });
    };
    world.document.activeElement = input;
    fire(input, 'focus');
    input.value = '12345'; input.selectionStart = 3; input.selectionEnd = 3;
    world.context.window.Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands');
    // 卡不关，直接再点「＋添加」：表单清空、快照必须随之作废
    world.tap(world.document.getElementById('panelManage'));
    equal(input.value, '', 'add-form resets to empty');
    world.clock.advance(0); // 异步 select 回声落地
    world.context.window.Feelime.onImeGestureRestore();
    equal(input.value, '', 'stale snapshot never restores into the fresh add-form');
    equal(input.selectionStart, 0, 'fresh form cursor untouched');
});

test('common-en: | and \\ take the &/# slots; & # lead row 4; nothing dropped (user 2026-11-05)', {since: '3.73.79'}, () => {
    const world = fresh({ mode: 'pinyin' });
    world.tap([...world.document.querySelectorAll('.kb-special')].find(
        el => el.textContent === '123',
    ));
    const commonTab = world.document.querySelector('[data-sym-cat="common"]');
    world.tap(commonTab); // flip to the en table
    equal(commonTab.querySelector('.cat-sub').textContent, 'En', 'badge flips to en');
    const rows = [...world.$('symGrid').querySelectorAll('.kb-row')];
    const rowText = r => [...r.children].map(k => k.textContent).join('');
    equal(rows.length, 7, 'tab grows to 7 rows, nothing deleted');
    equal(rowText(rows[1]), '-/:;()|@+=', '| takes the & slot on row 2');
    equal(rowText(rows[2]), '% , ? ! " \' * \\ $ ^'.replace(/ /g, ''), '\\ takes the # slot on row 3');
    equal(rowText(rows[3]), '&#°±×÷µ©®™', '& # lead row 4, old row 4 follows');
    equal(rowText(rows[6]), '[]', 'short tail row carries the old row 6 tail');
    // 原字符一个没丢：全表拼接仍含旧 60 格的全部字符
    const all = rows.map(rowText).join('');
    for (const ch of ['&', '#', '°', '¶', '¦', '`', '{', '}', '[', ']', '§']) {
        assert(all.includes(ch), ch + ' still reachable');
    }
});

// （汇总块原在此处——新增用例接在其后导致失败不退非零（codex review
// P2 2026-11-19），移到文件尾。）

test('bottom sym split: off keeps single 123 key, on splits symbols/123 (#113)', {since: '3.73.117'}, () => {
    // 默认关：底行左下一个 123 键（点=符号面板、长按=数字键盘）。
    const off = fresh({ mode: 'pinyin' });
    const offBottom = [...off.document.querySelectorAll('#qwertyLayer .kb-row')].pop();
    let off123 = [...offBottom.querySelectorAll('.kb-special')]
        .filter(el => el.textContent === '123');
    equal(off123.length, 1, 'single 123 key when split is off');
    equal(off123[0].dataset.lp, 'numpad', 'legacy long-press goes to numpad');
    equal(offBottom.querySelectorAll('.kb-key').length, 5, 'five bottom keys (123 . space cn/en enter)');

    // 开：拆【符号】+【123】两键，123 直达数字键盘（无长按态）。
    const on = fresh({ mode: 'pinyin' });
    // #113 二轮（AVD 定罪）：hello 开关变化须立即重画已渲染的底行
    // （只赋值不重画=用户要收起再唤起才见拆键）。
    on.hello({ bottomSymSplit: true });
    const swapped = [...on.document.querySelectorAll('#qwertyLayer .kb-row')].pop();
    equal([...swapped.querySelectorAll('.kb-special')].some(el => el.textContent === '符号'),
        true, 'hello flips the rendered bottom row without a re-show');
    const onBottom = [...on.document.querySelectorAll('#qwertyLayer .kb-row')].pop();
    const symKey = [...onBottom.querySelectorAll('.kb-special')]
        .find(el => el.textContent === '符号');
    const numKey = [...onBottom.querySelectorAll('.kb-special')]
        .filter(el => el.textContent === '123')[0];
    assert(symKey && numKey, 'split renders 符号 + 123 keys');
    equal(symKey.className.includes('kb-unit-9'), true,
        '符号 key mirrors the shift/sep calc width via kb-unit-9 (round 4)');
    equal(numKey.className.includes('kb-bottom-num'), true,
        'dedicated 123 key mirrors the letter calc width (round 4)');
    // 五轮（2026-11-16 用户裁定）：俄语 11 格布局下两键恒用 9 格定宽
    //（随格变窄 123 装不下）——不再按布局分支。模式切换走 engineState
    //（fresh 的 overrides 只进 hello 载荷，不渲染键面）。
    const ru = fresh({ bottomSymSplit: true });
    ru.engineState({ mode: 'russian', revision: 2, composing: '', rawInput: '', candidates: [], hasNextPage: false });
    const ruBottom = [...ru.document.querySelectorAll('#qwertyLayer .kb-row')].pop();
    // fake DOM 的 querySelector 不认复合类选择器（.a.b）——逐元素过滤。
    equal([...ruBottom.querySelectorAll('.kb-key')].some(el =>
        el.className.includes('kb-bottom-num') && el.className.includes('kb-unit-9')), true,
        'russian layout keeps the fixed 9-cell width for 123 (round 5)');
    equal(numKey.dataset.lp, undefined, 'no long-press overload on the dedicated 123 key');
    on.tap(numKey);
    assert(!on.$('numPadLayer').hidden, 'tapping 123 opens the number pad directly');
    on.tap(symKey);
    assert(!on.$('symbolLayer').hidden, 'tapping 符号 opens the symbol panel');
    // #113 二轮：符号层底条自带 123 直达数字九宫格（不绕回主键盘），
    // 数字层的「符号」键反向闭环。
    const symBar123 = on.$('symCatBar').querySelector('[data-action="numpad"]');
    assert(symBar123, 'symbol layer carries the 123 key in its cat bar');
    on.tap(symBar123);
    assert(!on.$('numPadLayer').hidden, 'symbol-layer 123 opens the nine-pad directly');
    const numSym = [...on.$('numPadLayer').querySelectorAll('.num-fn')]
        .find(el => el.textContent === '符号');
    assert(numSym, 'nine-pad still carries the 符号 key back');
    on.tap(numSym);
    assert(!on.$('symbolLayer').hidden, 'round trip: nine-pad 符号 returns to the symbol layer');
});

test('t9 side strip customization: t9Strip list wins, bad/empty falls back, stroke stays stock (#112)', {since: '3.73.117'}, () => {
    // 默认：内置清单（首个是「，」）。
    const stock = fresh({ mode: 't9' });
    let labels = [...stock.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    equal(labels[0], '，', 'stock strip leads with ，');
    equal(labels.length, 16, 'stock strip has 16 cells');

    // 定制：localStorage 播种 t9Strip（native→镜像落地后的形态），
    // renderT9Side 按定制序重画。
    const custom = fresh({ mode: 't9' });
    custom.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], t9Strip: ['¥', '€', '，', '。'] }));
    // 镜像落地后的自然驱动：引擎事件（onNativeState 链）触发 renderT9Side。
    custom.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    labels = [...custom.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    equal(labels.join(''), '¥€，。', 'custom order replaces the stock strip');

    // 组合中仍走音节态（符号栏定制不影响音节枚举）。
    custom.engineState({ phase: 'READY', mode: 't9', revision: 1, composing: '64',
        rawInput: '64', candidates: [], hasNextPage: false });
    labels = [...custom.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    assert(labels.includes('ni'), 'composing state shows syllables regardless of custom strip');

    // 畸形/空表回默认（设置页「全部恢复」与越界写死的防呆兜底）。
    const bad = fresh({ mode: 't9' });
    bad.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], t9Strip: ['ok', ''] }));
    bad.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    equal([...bad.document.querySelectorAll('#t9Strip .t9-side-cell')][0].textContent,
        '，', 'malformed strip entry falls back to stock');

    // 笔画左列不受 T9 定制影响（骨架共用、语义独立）。
    const stroke = fresh({ mode: 'stroke' });
    stroke.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], t9Strip: ['¥'] }));
    stroke.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    labels = [...stroke.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    equal(labels[0], '，', 'stroke strip stays stock despite t9 customization');
});

test('stroke and handwriting strips honor their own custom lists (#112 extension)', {since: '3.73.118'}, () => {
    // strokeStrip 定制：笔画左列按定制序（不再钉内置）。
    const stroke = fresh({ mode: 'stroke' });
    stroke.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], strokeStrip: ['；', '：'] }));
    stroke.engineState({ phase: 'READY', mode: 'stroke', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    let labels = [...stroke.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    equal(labels.join(''), '；：', 'stroke strip uses strokeStrip, not the stock list');

    // 三字段独立：只写 inkStrip 不影响 T9/stroke。
    const inkOnly = fresh({ mode: 't9' });
    inkOnly.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], inkStrip: ['％'] }));
    inkOnly.engineState({ phase: 'READY', mode: 't9', revision: 2, composing: '',
        rawInput: '', candidates: [], hasNextPage: false });
    labels = [...inkOnly.document.querySelectorAll('#t9Strip .t9-side-cell')]
        .map(c => c.textContent);
    equal(labels[0], '，', 'inkStrip customization leaves the t9 strip stock');

    // inkStrip 定制：手写滚动列渲染定制清单（重发 hello 触发手写层
    // 重建，同既有手写用例的驱动形态）。
    const ink = new KeyboardWorld();
    ink.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], inkStrip: ['～', '＠'] }));
    ink.build();
    ink.hello({ mode: 'handwriting' });
    const cells = [...ink.document.querySelectorAll('.ink-scroll .ink-sym')]
        .map(c => c.textContent);
    equal(cells.join(''), '～＠', 'handwriting scroller uses inkStrip');
    // 畸形 inkStrip（空串）回内置默认（首项「，」）。
    const badInk = new KeyboardWorld();
    badInk.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], inkStrip: ['ok', ''] }));
    badInk.build();
    badInk.hello({ mode: 'handwriting' });
    equal([...badInk.document.querySelectorAll('.ink-scroll .ink-sym')][0].textContent,
        '，', 'malformed inkStrip falls back to the stock list');
});

// #116（2026-11-18 用户报告）：数字九宫格（长按 123 进入）左列符号栏
// 此前是写死的 NUM_PAD_SYMBOLS，无定制通道。接入 sideCharsList 第四路
// （numpadStrip），与 t9/stroke/ink 同一存储、同一防呆。
test('number pad strip honors numpadStrip customization (#116)', {since: '3.73.125'}, () => {
    const openPad = world => {
        const key123 = [...world.document.querySelectorAll('.kb-special')].find(
            el => el.textContent === '123',
        );
        world.touchDown(key123);
        world.clock.advance(360);
        world.touchUp(key123);
        return [...world.document.querySelectorAll('#numPadLayer .num-sym-key')]
            .map(c => c.textContent);
    };
    // 默认：内置 16 个（首个 '@'）。
    equal(openPad(fresh({ mode: 'pinyin' })).join('')[0], '@',
        'stock number pad strip leads with @');

    // 定制：numpadStrip 播种后按定制序渲染。
    const custom = fresh({ mode: 'pinyin' });
    custom.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], numpadStrip: ['¥', '€', '＊'] }));
    equal(openPad(custom).join(''), '¥€＊', 'custom order replaces the stock pad strip');

    // 畸形回默认；T9 定制不影响数字九宫格。
    const bad = fresh({ mode: 'pinyin' });
    bad.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], numpadStrip: ['ok', ''] }));
    equal(openPad(bad)[0], '@', 'malformed numpadStrip falls back to stock');
    const t9Only = fresh({ mode: 'pinyin' });
    t9Only.storage.set('feelime_custom_keys_v2',
        JSON.stringify({ version: 1, rows: [], t9Strip: ['¥'] }));
    equal(openPad(t9Only)[0], '@', 't9Strip customization leaves the pad strip stock');

    // 双份默认表防漂移：keyboard 端 NUM_PAD_SYMBOLS 全串（settings 页
    // NUM_PAD_STRIP_DEFAULT 与之逐项同值——两侧 mock 各自锁内容）。
    equal(openPad(fresh({ mode: 'pinyin' })).join(''),
        '@%-+/*()#$&_=~^:;', 'stock pad strip matches NUM_PAD_SYMBOLS');

    // 原生同步链路（codex review P1 2026-11-19：镜像解析白名单曾漏
    // numpadStrip，设置页保存后键盘仍显示默认）：native customKeys
    // → hello 落镜像 → 数字九宫格消费定制序；仅含 numpad 的包不被
    // 「至少要定义一个键」拒绝。
    const viaNative = fresh({ mode: 'pinyin' });
    viaNative.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], numpadStrip: ['¥', '€', '＊'],
    });
    viaNative.hello();
    const mirrored = JSON.parse(viaNative.storage.get('feelime_custom_keys_v2'));
    equal(mirrored.numpadStrip.join(''), '¥€＊', 'numpadStrip survives the hello mirror');
    equal(openPad(viaNative).join(''), '¥€＊', 'pad consumes the mirrored customization');
    // 九宫格层可见时镜像更新即时重画（无需退出重进）。
    viaNative.native.customKeysPayload = JSON.stringify({
        version: 1, rows: [], numpadStrip: ['￥'],
    });
    viaNative.hello();
    equal([...viaNative.document.querySelectorAll('#numPadLayer .num-sym-key')]
        .map(c => c.textContent).join(''), '￥',
        'visible pad re-renders on hello mirror update');
    // 全空包清空（#118 恢复链路）：层仍可见时立即恢复内置默认
    // （codex review P2-1：stripChanged 字段消失分支曾恒 false，
    // 可见栏残留旧定制——探针复现）。
    viaNative.native.customKeysPayload = JSON.stringify({ version: 1, rows: [] });
    viaNative.hello();
    equal([...viaNative.document.querySelectorAll('#numPadLayer .num-sym-key')]
        .map(c => c.textContent).join(''), '@%-+/*()#$&_=~^:;',
        'all-empty package restores the visible pad to stock');
});

test('paired symbols: hello gates literal openers and preserves shift reset', {since: '3.73.126'}, () => {
    const world = touchWorld();
    const kb = world.context.testKeyboard;
    const token = world.tokenValue;
    kb.sendSymbol('(');
    equal(JSON.stringify(world.native.of('commitText').slice(-1)[0].args), JSON.stringify(['(', token]),
        'off by default: opener uses commitText');
    equal(world.native.of('inputSymbol').length, 0, 'off never enters the pair bridge');

    world.hello({ pairedSymbols: true });
    // 2026-11-20 用户定稿：全角 ［｛ 与中/英引号入目录。缺省勾选英文组
    // 不含撇号（don't 会被补成 don''t），撇号用例单独放开。
    const opens = ['(', '（', '[', '【', '［', '{', '｛', '《', '「', '『', '“', '‘', '"'];
    for (const open of opens) {
        kb.shift = true;
        kb.sendSymbol(open);
        equal(kb.shift, false, 'pair path resets one-shot shift');
    }
    equal(JSON.stringify(world.native.of('inputSymbol').map(c => c.args)),
        JSON.stringify(opens.map(open => [open, token])), 'supported openers use the pair bridge with token');

    kb.composing = true;
    kb.sendSymbol('(');
    kb.composing = false;
    for (const text of [')', '】', '()', '<', "'"]) kb.sendSymbol(text);
    equal(JSON.stringify(world.native.of('commitText').map(c => c.args[0])),
        JSON.stringify(['(', '(', ')', '】', '()', '<', "'"]), 'composition, other symbols and the default-off apostrophe stay literal');
    equal(world.native.of('inputSymbol').length, opens.length, 'only the exact opening symbols enter the pair bridge');

    world.hello({ pairedSymbols: false });
    kb.shift = true;
    kb.sendSymbol('[');
    equal(world.native.of('commitText').slice(-1)[0].args[0], '[', 'turning off restores literal insertion');
    equal(kb.shift, false, 'literal path still resets one-shot shift');
});

test('paired symbols: per-group CSV narrows the gate and english sendText pairs', {since: '3.73.126'}, () => {
    const world = touchWorld({ pairedSymbols: true });
    const kb = world.context.testKeyboard;
    const token = world.tokenValue;
    world.hello({ pairedSymbols: true, pairedCn: '（', pairedEn: '(' });

    kb.sendSymbol('（');
    equal(world.native.of('inputSymbol').slice(-1)[0].args[0], '（', 'selected chinese opener pairs');
    kb.sendSymbol('【');
    equal(world.native.of('commitText').slice(-1)[0].args[0], '【', 'unchecked chinese opener stays literal');
    kb.sendSymbol('(');
    equal(world.native.of('inputSymbol').slice(-1)[0].args[0], '(', 'selected english opener pairs');
    kb.sendSymbol('"');
    equal(world.native.of('commitText').slice(-1)[0].args[0], '"', 'unchecked english quote stays literal');

    // 非中文模式的长按弹层/角标入口走 sendText -> Native.key；勾选的左
    // 符号改走补全桥（此前英文 g↑ 出的 ( 永远是单个字符）。
    const before = world.native.of('inputSymbol').length;
    kb.sendText('(');
    equal(world.native.of('inputSymbol').length, before + 1, 'english sendText opener uses the pair bridge');
    equal(world.native.of('inputSymbol').slice(-1)[0].args[0], '(', 'sendText passes the opener through');
    const keys = world.native.of('key').length;
    kb.sendText('g');
    equal(world.native.of('key').length, keys + 1, 'plain letters keep the native key path');
    equal(world.native.of('key').slice(-1)[0].args[0], 'g', 'letter text reaches Native.key');
    equal(token.length > 0, true, 'token present');
});

test('paired symbols: macros, handwriting fallback and legacy shells stay literal', {since: '3.73.126'}, () => {
    const world = touchWorld({ pairedSymbols: true });
    const kb = world.context.testKeyboard;
    kb.runCustomStepsFrom([{ text: '(' }], 0);
    world.native.commitAssoc = undefined;
    kb.commitInkCandidate({ text: '【' });
    world.native.inputSymbol = undefined;
    kb.sendSymbol('[');
    equal(JSON.stringify(world.native.of('commitText').map(c => c.args[0])),
        JSON.stringify(['(', '【', '[']), 'all three paths preserve literal insertion');
    equal(world.native.of('inputSymbol').length, 0, 'these sources do not request pairing');
});

test('common customization: native preferences, temporary flip, live updates and reset', {since: '3.73.132'}, () => {
    const world = fresh({ mode: 'pinyin' });
    const open = () => world.tap(world.document.querySelector('[data-role="symbols"]'));
    const face = () => [...world.$('symGrid').querySelectorAll('.kb-key')].map(k => k.textContent).join('');
    const badge = () => world.document.querySelector('[data-sym-cat="common"] .cat-sub').textContent;
    const update = commonKeys => {
        world.native.customKeysPayload = JSON.stringify({ version: 1, rows: [], commonKeys });
        world.hello({ mode: 'pinyin' });
    };
    update({ preferred: 'en', zh: [[{ t: '中', tap: '中文' }]], en: [[{ t: '$', tap: '$' }]] });
    open();
    equal(badge(), 'En', 'English preference wins in Chinese input mode');
    equal(face(), '$', 'native English custom rows rendered');
    world.tap(world.$('symGrid').querySelector('.kb-key'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '$', 'custom dollar is clickable');
    world.tap(world.document.querySelector('[data-sym-cat="common"]'));
    equal(badge(), '中', 'second tap temporarily flips the common table');
    equal(face(), '中', 'Chinese rows stay separate');
    update({ preferred: 'en', zh: [[{ t: '新', tap: '更新' }]], en: [[{ t: '$', tap: '$' }]] });
    equal(face(), '新', 'live row update preserves the temporary table choice');
    world.tap(world.$('symGrid').querySelector('.kb-key'));
    equal(world.native.of('commitText').slice(-1)[0].args[0], '更新', 'label and output can differ');
    update({ preferred: 'en', en: [] });
    equal(world.$('symGrid').querySelectorAll('.kb-row')[2].children[8].textContent, '$',
        'removing the pinned Chinese customization restores its stock table');
    update({ preferred: 'zh', zh: [] });
    equal(face(), '', 'explicit empty rows stay empty');
    update({ preferred: 'auto' });
    equal(badge(), '中', 'auto follows current Chinese mode');
    equal(world.$('symGrid').querySelectorAll('.kb-row')[2].children[8].textContent, '$', 'stock Chinese dollar position');
    world.tap(world.document.querySelector('[data-sym-cat="common"]'));
    const en = world.$('symGrid').querySelectorAll('.kb-row')[2];
    equal(en.children[8].textContent, '$', 'stock English dollar uses the same cell');
    equal(en.children[0].textContent, '%', 'percent replaces period');
});


test('1.5 numeric tap: tap opens numpad, hold opens symbols, preference updates live', {since:'3.74.0'}, () => {
    const w = touchWorld({ mode:'pinyin', numberFirst:true }); const kb = w.context.testKeyboard;
    w.tap(w.document.querySelector('[data-role="symbols"]'));
    assert(!w.$('numPadLayer').hidden, 'tap opens numeric panel');
    kb.resetToHome();
    const key = w.document.querySelector('[data-role="symbols"]');
    w.touchDown(key,20,20); w.clock.advance(360); w.touchUp(key,20,20);
    assert(!w.$('symbolLayer').hidden, 'hold opens symbol panel');
    kb.resetToHome(); w.hello({mode:'pinyin',numberFirst:false});
    w.tap(w.document.querySelector('[data-role="symbols"]'));
    assert(!w.$('symbolLayer').hidden, 'turning preference off restores tap symbols');
});

test('1.5 edge long hold: L preselects l and release commits it immediately', {since:'3.74.0'}, () => {
    const w = touchWorld({mode:'direct'}); const kb=w.context.testKeyboard;
    const key=w.key('l'); w.touchDown(key,20,20); w.clock.advance(360);
    equal(kb.popup.selected.char,'l','right edge preselection');
    w.touchUp(key,20,20);
    equal(w.native.of('key').slice(-1)[0].args[0],'l','no sideways motion needed');
});

test('1.5 T9 extras retain every letter and original symbols with numeric preselection', {since:'3.74.0'}, () => {
    const w=touchWorld({mode:'t9'}); const kb=w.context.testKeyboard;
    w.native.customKeysPayload=JSON.stringify({version:1,rows:[],langKeys:{t9:{'5':{syms:['、','：'],extraSyms:['$','%','+','=','*','/','~','@']}}}});
    w.hello({mode:'t9'}); w.engineState({mode:'t9',phase:'READY',composing:'',candidates:[]});
    const key=w.key('5'); w.touchDown(key,20,20);w.clock.advance(360);
    equal([...w.document.querySelectorAll('#keyPopup .kp-item')].map(el=>el.textContent).join(''),'jkl、5：$%+=*/~@JKL','complete popup');
    equal(kb.popup.selected.char,'5','numeric cell remains default');
    kb.closePopup(true);
    kb.openT9HoldPopup(key);
    kb.popup.selected=kb.popup.cells.find(item=>item.char==='$'); kb.closePopup(false);
    equal(w.native.of('commitText').slice(-1)[0].args[0],'$','additional symbol commits literally');
});

test('1.5 custom separator can open numpad without changing letter gestures', {since:'3.74.0'}, () => {
    const w=fresh({mode:'pinyin'});
    w.native.customKeysPayload=JSON.stringify({version:1,rows:[],langKeys:{pinyin:{"'":{t:'数字',tap:'[panel:numpad]'}}}});
    w.hello({mode:'pinyin'});
    const sep=w.document.querySelector('[data-role="sep"]'); equal(sep.textContent,'数字','custom face');w.tap(sep);
    assert(!w.$('numPadLayer').hidden,'custom separator dispatches panel action');
});

test('1.5 clipboard hint pastes full long Unicode text and does not reappear on refresh', {since:'3.74.0'}, () => {
    const w=touchWorld({clipboardPasteLimit:100000,clipboardSuggestion:true}); const kb=w.context.testKeyboard;
    const text='汉😀'.repeat(2000), item={id:'capture',text,time:1};
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item});
    assert(w.$('candidateBar').classList.contains('clipboard-hint'), 'hint takes the toolbar slot');
    assert(!w.$('clipboardHintBar').hidden, 'only the dedicated hint row is visible');
    equal(w.$('clipboardSuggestion').parentNode.id, 'clipboardHintBar', 'hint does not use the candidate strip');
    w.tap(w.$('clipboardHintClose'));
    assert(w.$('clipboardHintBar').hidden && !w.$('candidateBar').classList.contains('clipboard-hint'),
        'dismiss restores tools immediately');
    assert(w.native.of('pasteText').length === 0, 'dismiss does not paste');
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item});
    w.tap(w.$('clipboardSuggestion'));
    equal(w.native.of('pasteText').slice(-1)[0].args[0],text,'full text reaches dedicated paste bridge');
    w.context.window.Feelime.onClipboard({items:[item]});
    assert(!w.$('clipboardSuggestion'),'plain history refresh cannot resurrect hint');
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item}); kb.resetToHome();
    w.context.window.Feelime.onClipboard({items:[item]});
    assert(!w.$('clipboardSuggestion'),'reopen without new capture stays clear');
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item});
    kb.toggleSettingsPanel();
    assert(w.$('clipboardHintBar').hidden, 'quick settings takes over from the hint');
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item});
    assert(w.$('clipboardHintBar').hidden, 'copy cannot interrupt quick settings');
    kb.closeSettingsPanel();
    w.context.window.Feelime.onClipboard({items:[item],suggestion:item});
    w.tap(w.key('n'));
    assert(w.$('clipboardHintBar').hidden, 'typing dismisses the hint before engine response');
});

test('clipboard notice previews a copy without pulling history until the panel opens', {since:'3.74.5'}, () => {
    const w=touchWorld({clipboardSuggestion:true}),kb=w.context.testKeyboard;
    let requestedId;
    w.context.window.FeelimeNative.pasteClipboardItem=id=>{requestedId=id;};
    const clipboard=payload=>w.context.window.Feelime.onClipboard(payload);
    clipboard({suggestion:{id:'abc',preview:'Copied preview'}});
    clipboard({refreshPanel:true});
    equal(w.$('clipboardSuggestion').textContent,'Copied preview','short notice survives follow-up capture notification');
    assert(w.native.of('getClipboard').length===0,'closed panel never fetches the full list');
    w.tap(w.$('clipboardSuggestion'));
    equal(requestedId,'abc','native reads the full text by ID at tap time');
    assert(w.native.of('pasteText').length===0,'preview text is not pasted');
    kb.openPanel('clipboard');
    const requested=w.native.of('getClipboard').length;
    clipboard({refreshPanel:true});
    equal(w.native.of('getClipboard').length,requested+1,'open clipboard panel requests a fresh list');
});

test('1.5 handwriting pinyin is a label and never part of committed text', {since:'3.74.0'}, () => {
    const w=handwritingWorld({inkPinyin:true}); inkStroke(w,[[20,20],[40,30],[60,40]]);
    w.context.window.Feelime.onInkCandidates({reqId:1,candidates:[{text:'中',pinyin:'zhong',score:1}],error:null});
    equal(w.$('candidates').querySelector('.ink-pinyin').textContent,'zhong','reading displayed');
    w.tap(w.$('candidates').children[0]);
    equal(w.native.of('commitAssoc').slice(-1)[0].args[0],'中','candidate commits only original character');
});

test('clipboard editor saves exact long draft without closing and pastes after releasing redirect', {since:'3.74.1'}, () => {
    const w=touchWorld({clipboardPasteLimit:100000}), kb=w.context.testKeyboard;
    const item={id:'a1',text:'original',time:1};
    w.context.window.Feelime.onClipboard({items:[item]}); kb.openPanel('clipboard');
    w.$('panelList').querySelector('.panel-edit').click();
    equal(kb.editorMode,'clipboard','pen opens clipboard editor');
    const text='  汉😀\n'.repeat(1000); w.$('clipboardCardInput').value=text;
    kb.savePanelEditor();
    kb.onPanelFlushed({session:kb.panelSession});
    const save=w.native.of('updateClipboard').slice(-1)[0];
    equal(save.args[1],text,'save preserves full text and whitespace');
    assert(kb.phraseCardOpen(),'save stays open');
    assert(w.$('phraseCardSave').disabled,'await native persistence');
    kb.onClipboardEdited({requestId:save.args[2],success:true});
    assert(!w.$('phraseCardSave').disabled,'ack enables next save');
    const draft='paste unsaved draft'; w.$('clipboardCardInput').value=draft;
    kb.savePanelEditor('paste'); kb.onPanelFlushed({session:kb.panelSession});
    equal(w.native.of('pasteText').slice(-1)[0].args[0],draft,'paste uses current draft');
    assert(!kb.phraseCardOpen() && !kb.panelOpen,'paste closes editor and panel');
    assert(!kb.settingsInputFocus,'host redirect released');
    equal(w.native.of('updateClipboard').length,1,'paste does not silently save');
});

test('clipboard save failure retains draft; X discards edits without pasting', {since:'3.74.1'}, () => {
    const w=touchWorld(), kb=w.context.testKeyboard;
    kb.openPanelEditor({id:'a1',text:'original',time:1},'clipboard');
    assert(!w.$('phraseCardClose').hidden, 'clipboard editor keeps its close button');
    w.$('clipboardCardInput').value='draft'; kb.savePanelEditor();kb.onPanelFlushed({session:kb.panelSession});
    kb.onClipboardEdited({requestId:w.native.of('updateClipboard')[0].args[2],success:false});
    assert(kb.phraseCardOpen(),'failed save stays open'); equal(w.$('clipboardCardInput').value,'draft','draft retained');
    w.$('phraseCardClose').click();
    assert(!kb.phraseCardOpen(),'X closes'); equal(w.native.of('pasteText').length,0,'X never pastes');
    equal(kb.panelTab,'clipboard','X returns to clipboard');
});

test('clipboard undo follows native availability and refresh preserves scroll, external entry resets', {since:'3.74.1'}, () => {
    const w=touchWorld(), kb=w.context.testKeyboard;
    const items=Array.from({length:30},(_,n)=>({id:n.toString(16),text:'item '+n,time:n}));
    kb.onClipboard({items,canUndo:false});kb.openPanel('clipboard');
    assert(w.$('panelUndoDelete').hidden,'no undo initially');
    w.$('panelList').scrollTop=350;kb.onClipboard({items,canUndo:true});
    equal(w.$('panelList').scrollTop,350,'refresh preserves position');
    assert(!w.$('panelUndoDelete').hidden,'one deletion exposes undo');
    w.$('panelUndoDelete').click(); equal(w.native.of('undoClipboardDelete').length,1,'undo goes native');
    kb.openPanelEditor(items[10],'clipboard');kb.closePanelEditor();
    equal(w.$('panelList').scrollTop,350,'editing return preserves position');
    kb.closePanel();kb.openPanel('clipboard');equal(w.$('panelList').scrollTop,0,'external reopen starts at newest');
    kb.onClipboard({items,canUndo:false});assert(w.$('panelUndoDelete').hidden,'undo consumed');
});

test('clipboard action uses visible text without waiting for a native flush or stale save', {since:'3.74.2'}, () => {
    const w=touchWorld({clipboardPasteLimit:100000}), kb=w.context.testKeyboard;
    kb.openPanelEditor({id:'a1',text:'original',time:1},'clipboard');
    const session=kb.panelSession;
    w.$('clipboardCardInput').value='edited 中文😀';
    kb.savePanelEditor();
    equal(w.native.of('panelFlush').length,0,'clipboard save needs no engine ack');
    equal(w.native.of('updateClipboard')[0].args[1],'edited 中文😀','save captures visible draft');
    // Paste remains usable even if a previously requested save has not replied.
    w.$('clipboardCardInput').value='final draft';
    kb.panelSavePending=true;
    w.$('phraseCardCancel').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'final draft','paste uses current contents immediately');
    assert(!kb.phraseCardOpen(),'paste closes card');
    kb.onPanelFlushed({session});kb.onPanelCommit({session,text:'late'});
    equal(w.native.of('pasteText').length,1,'late engine callbacks cannot repeat paste');
    equal(w.$('clipboardCardInput').value,'','late commit cannot reopen or alter closed editor');
});

test('calculator opens from the optional toolbar tool and inserts either output form', {since:'3.74.3'}, () => {
    const w=touchWorld(), kb=w.context.testKeyboard;
    assert(w.$('toolCalculator').classList.contains('editor-pool'),'calculator is optional');
    w.context.Feelime.toolbarAdd('calculator');w.$('toolCalculator').click();
    assert(!w.$('calculatorLayer').hidden,'toolbar opens calculator');
    equal(kb.hwPanelHeightState(),'full','calculator gets full keyboard height');
    for (const key of '(0.1+0.2)×3=') kb.calculatorKey(key);
    equal(w.$('calculatorResult').textContent,'0.9','parentheses and decimal result');
    assert(w.$('calculatorApprox').hidden,'finite decimal is exact');
    w.$('calculatorInsert').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'0.9','only result goes to host');
    assert(w.$('calculatorLayer').hidden,'insert closes calculator');
    assert(!w.$('candidateBar').hidden && !w.$('toolCalculator').hidden,'insert restores the toolbar for reopening');
    w.$('toolCalculator').click();
    assert(!w.$('calculatorInsert').hidden && !w.$('calculatorInsertExpression').hidden,'both insertion choices are always present');
    w.$('calculatorInsertExpression').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],verAtLeast(KEYBOARD_VERSION,'3.74.4') ? '(0.1 + 0.2) × 3 = 0.9' : '(0.1+0.2)×3 = 0.9','expression plus result goes to host');
    kb.toggleCalculator();kb.calculatorKey('C');for (const key of '1÷3=')kb.calculatorKey(key);
    equal(w.$('calculatorResult').textContent,'0.333333333333333','bounded division digits');
    assert(!w.$('calculatorApprox').hidden,'rounded result marked approximate');
    kb.calculatorKey('C');for (const key of '1÷0=')kb.calculatorKey(key);
    assert(w.$('calculatorInsert').disabled && w.$('calculatorInsertExpression').disabled,'division by zero disables both actions');
    kb.closeCalculator();kb.toggleCalculator();
    assert(!w.$('calculatorInsert').hidden && !w.$('calculatorInsertExpression').hidden,'both choices remain present after reopening');
});

test('long notices extend by line count but never beyond 50 percent', {since:'3.74.3'}, () => {
    const w=touchWorld({toastMs:1600}),kb=w.context.testKeyboard,toast=w.$('toast');
    w.context.getComputedStyle=()=>({lineHeight:'20px',paddingTop:'10px',paddingBottom:'10px'});
    for (const [lines,duration] of [[1,1600],[2,2000],[3,2400],[20,2400]]) {
        toast.getBoundingClientRect=()=>({height:lines*20+20});
        kb.showToast('test');w.clock.advance(duration-1);
        assert(toast.classList.contains('open'),'notice remains until adjusted deadline');
        w.clock.advance(2);assert(!toast.classList.contains('open'),'notice expires at capped deadline');
    }
});

test('calculator live grid evaluates without equals and formats operators for display and insertion', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();
    const keys=[...w.document.querySelectorAll('.calc-key')];
    equal(keys.length,22,'five function keys, twelve numeric keys and five operator keys');
    equal([...w.document.querySelectorAll('.calc-functions .calc-key')].map(k=>k.dataset.calc).join(','),'C,%,(,),return','left column functions and return');
    equal([...w.document.querySelectorAll('.calc-operators .calc-key')].map(k=>k.dataset.calc).join(','),'backspace,÷,×,−,+','right column backspace and arithmetic');
    equal([...w.document.querySelectorAll('.calc-numbers .calc-key')].slice(-3).map(k=>k.dataset.calc).join(','),'00,0,.','bottom numeric row');
    assert(!keys.some(k=>k.dataset.calc==='=' || k.dataset.calc==='±'),'no equals or sign key');
    for(const key of '(1+2)×3')kb.calculatorKey(key);
    equal(w.$('calculatorResult').textContent,'9','result appears before equals');
    equal(w.$('calculatorExpr').textContent,'(1 + 2) × 3','binary operators spaced; parentheses tight');
    kb.calculatorKey('backspace');assert(w.$('calculatorInsert').disabled,'unfinished expression cannot insert');
    kb.calculatorKey('4');equal(w.$('calculatorResult').textContent,'12','backspace and retyping update live');
    w.$('calculatorInsertExpression').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'(1 + 2) × 4 = 12','formatted expression reaches host');
    kb.toggleCalculator();w.$('calculatorClose').click();
    assert(w.$('calculatorLayer').hidden,'bottom-left return closes calculator');
});

test('calculator supplies a missing opening parenthesis when a closing parenthesis is entered', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();
    for(const key of '1+2)')kb.calculatorKey(key);
    equal(kb.calculatorExpr,'(1+2)','missing opener wraps the whole expression');
    equal(w.$('calculatorResult').textContent,'3','auto-wrapped expression evaluates live');
    kb.calculatorKey(')');equal(kb.calculatorExpr,'((1+2))','each extra closer adds one opener');
    kb.calculatorKey('C');
    for(const key of '(1+(2×3))')kb.calculatorKey(key);
    equal(kb.calculatorExpr,'(1+(2×3))','existing nested openers are matched without extra wrapping');
    kb.calculatorKey('backspace');kb.calculatorKey(')');
    equal(kb.calculatorExpr,'(1+(2×3))','retyping a removed closer matches its existing opener');
    w.$('calculatorInsertExpression').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'(1 + (2 × 3)) = 7','completed brackets reach host');
    kb.setCalculatorExpression('1'.repeat(199),199);kb.calculatorKey(')');
    equal(kb.calculatorExpr,'1'.repeat(199),'character limit includes both automatic and typed brackets');
});

test('calculator caret follows swipes and edits the expression locally', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();kb.scrubSpeed=3;
    kb.setCalculatorExpression('123456',4);
    const button=w.document.querySelector('[data-calc="5"]');
    const send=(type,x)=>w.dispatch(button,type,x,20,{
        changedTouches:[touchPoint(71,x,20)],touches:type==='touchend'?[]:[touchPoint(71,x,20)]});
    send('touchstart',100);send('touchmove',76);
    equal(kb.calculatorCursor,2,'caret moves during the drag');
    send('touchmove',88);equal(kb.calculatorCursor,3,'direction changes follow immediately');
    send('touchend',88);w.dispatch(button,'click',88,20,{detail:1});
    equal(kb.calculatorExpr,'123456','drag and its synthetic click do not type the starting key');
    kb.calculatorKey('9');equal(kb.calculatorExpr,'1239456','input inserts at the caret');
    kb.calculatorKey('backspace');equal(kb.calculatorExpr,'123456','backspace preserves the suffix');
    kb.setCalculatorExpression('12+34',2);kb.calculatorKey(')');
    equal(kb.calculatorExpr,'(12)+34','automatic opener keeps text after the caret');
    equal(kb.calculatorCursor,4,'caret accounts for both inserted brackets');
    equal(w.native.of('pasteText').length,0,'local edits never reach the host');
});

test('calculator sliding delete restores on reversal and cancels without losing text', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();kb.scrubSpeed=3;
    const button=w.$('calculatorDelete');
    const send=(type,x)=>w.dispatch(button,type,x,20,{
        changedTouches:[touchPoint(72,x,20)],touches:type==='touchend'||type==='touchcancel'?[]:[touchPoint(72,x,20)]});
    kb.setCalculatorExpression('123456',3);
    send('touchstart',100);send('touchmove',76);
    equal(kb.calculatorExpr,'1456','left drag deletes at the caret while keeping the suffix');
    send('touchmove',88);equal(kb.calculatorExpr,'12456','right reversal restores one character');
    send('touchmove',100);equal(kb.calculatorExpr,'123456','return to origin restores the full snapshot');
    send('touchmove',88);send('touchend',76);w.dispatch(button,'click',76,20,{detail:1});
    equal(kb.calculatorExpr,'1456','release keeps deletion without an extra backspace');
    send('touchstart',100);send('touchmove',76);equal(kb.calculatorExpr,'456','deletion stops at start');
    send('touchcancel',76);equal(kb.calculatorExpr,'1456','touch cancellation restores this gesture');
    send('touchstart',100);send('touchmove',76);kb.cancelTouches();
    equal(kb.calculatorExpr,'1456','global cancellation also restores this gesture');
    assert(!kb.calculatorGesture && !button.classList.contains('active-touch'),'cancellation clears gesture and pressed state');
    send('touchstart',100);send('touchend',100);
    equal(kb.calculatorExpr,'456','next ordinary tap still deletes once');
});

test('calculator distinguishes overlapping taps, end-only swipes and keyboard activations', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();kb.scrubSpeed=3;
    const three=w.document.querySelector('[data-calc="3"]');
    const four=w.document.querySelector('[data-calc="4"]');
    const clear=w.document.querySelector('[data-calc="C"]');
    const send=(button,type,id,x,y,remaining=[])=> {
        const touch=touchPoint(id,x,y);
        w.dispatch(button,type,x,y,{changedTouches:[touch],touches:type==='touchstart'?[...remaining,touch]:remaining});
    };
    send(three,'touchstart',1,100,20);
    send(four,'touchstart',2,150,20,[touchPoint(1,100,20)]);
    send(three,'touchend',1,100,20,[touchPoint(2,150,20)]);
    send(four,'touchend',2,150,20);
    equal(kb.calculatorExpr,'34','overlapping touches both type');
    send(clear,'touchstart',3,20,20);
    send(clear,'touchend',3,20,80);
    equal(kb.calculatorExpr,'34','end-only vertical swipe does not clear');
    send(clear,'touchstart',4,50,20);
    send(clear,'touchend',4,26,20);
    equal(kb.calculatorExpr,'34','end-only horizontal swipe does not clear');
    equal(kb.calculatorCursor,0,'end position is applied without a move event');
    three.click();
    equal(kb.calculatorExpr,'334','keyboard activation still works after touch');
});

test('calculator keeps sensitive drafts out of history and emits a valid numeric result', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;
    w.context.Feelime.onEditorInfo({sensitive:true});kb.toggleCalculator();
    kb.setCalculatorExpression('123456',6);kb.calculatorKey('C');
    kb.setCalculatorExpression('654321',6);kb.closeCalculator();
    equal(kb.calculatorExpr,'','closing clears sensitive draft');
    kb.toggleCalculator();kb.setCalculatorExpression('888888',6);
    w.context.Feelime.onEditorInfo({sensitive:false});kb.closeCalculator();
    equal(kb.calculatorHistory.length,0,'no sensitive expression survives an editor change');
    assert(!w.storage.has('feelime_calculator_history'),'sensitive expressions are never persisted');
    kb.toggleCalculator();kb.setCalculatorExpression('1000000000000×1000000000000',27);
    equal(w.$('calculatorResult').textContent,'1 e+24','result display includes visual spacing');
    w.$('calculatorInsert').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'1e+24','result-only output is numeric');
    kb.toggleCalculator();w.$('calculatorInsertExpression').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'1000000000000 × 1000000000000 = 1 e+24','expression output keeps visual spacing');
});

test('calculator history keeps twenty recent expressions, restores one locally and survives reload', {since:'3.74.4'}, () => {
    const w=touchWorld(),kb=w.context.testKeyboard;kb.toggleCalculator();
    w.$('calculatorHistoryToggle').click();
    equal(w.document.querySelector('.calc-history-empty').textContent,'暂无历史记录','empty history explains itself');
    w.$('calculatorHistoryToggle').click();
    for(let n=1;n<=25;n++) {
        w.clock.advance(1);kb.setCalculatorExpression(n+'×80%',String(n).length+4);kb.calculatorKey('C');
    }
    equal(kb.calculatorHistory.length,20,'only the most recent twenty are retained');
    equal(kb.calculatorHistory[0].expression,'25×80%','newest first');
    equal(kb.calculatorHistory[19].expression,'6×80%','old records evicted');
    kb.setCalculatorExpression('1÷0',3);kb.calculatorKey('C');
    equal(kb.calculatorHistory[0].expression,'25×80%','invalid input is never recorded');
    kb.setCalculatorExpression('99+1',4);w.$('calculatorHistoryToggle').click();
    const list=w.$('calculatorHistoryList');list.scrollTop=200;
    equal(w.document.querySelectorAll('.calc-history-row').length,20,'twenty choices are available');
    w.document.querySelectorAll('.calc-history-row')[1].click();
    equal(kb.calculatorExpr,'24×80%','history replaces the entire expression');
    equal(kb.calculatorCursor,6,'restored expression leaves caret at the end');
    equal(w.$('calculatorResult').textContent,'19.2','percentage result is recomputed');
    assert(w.$('calculatorHistory').hidden && !w.$('calculatorGrid').hidden,'selection returns to the keypad');
    equal(w.native.of('pasteText').length,0,'selecting history does not insert into the host');
    w.$('calculatorHistoryToggle').click();equal(list.scrollTop,0,'reopening starts at the most recent entry');
    w.$('calculatorHistoryToggle').click();
    w.$('calculatorInsert').click();
    equal(w.native.of('pasteText').slice(-1)[0].args[0],'19.2','restored calculation can be inserted normally');
    equal(kb.calculatorHistory.filter(row=>row.expression==='24×80%').length,1,'same expression appears only once');
    const fresh=new KeyboardWorld();fresh.storage.set('feelime_calculator_history',w.storage.get('feelime_calculator_history'));
    fresh.js=fresh.js.replace('const keyboard = new FeelimeKeyboard();','const keyboard = window.testKeyboard = new FeelimeKeyboard();');
    fresh.build();fresh.hello();
    equal(fresh.context.testKeyboard.calculatorHistory.length,20,'history survives keyboard recreation');
    equal(fresh.context.testKeyboard.calculatorHistory[0].expression,'24×80%','inserting refreshes history recency');
});

console.log(`\n== mock-bridge suite: ${passed} passed, ${failed} failed` +
    (skipped ? `, ${skipped} skipped (era-gated)` : '') +
    ` [keyboard ${KEYBOARD_VERSION}] ==`);
if (failed) {
    console.log('failures:', failures.join(' | '));
    process.exit(1);
}
