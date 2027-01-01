#!/usr/bin/env node
/*
 * Settings-page mock-bridge suite: runs the REAL assets/settings/index.html +
 * settings.js against a fake DOM and a recording bridge, and asserts the
 * contract: EVERY user-visible control must
 * trigger the right native capability with the right args (and the token on
 * every call). Zero deps, same fake-DOM approach as mock_bridge_harness.js.
 *
 *   node scripts/verify/mock_settings_tests.js
 */
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const { loadDocument, KEYBOARD_VERSION, parseShard, maybeRunSharded } = require('./mock_bridge_harness.js');
if (!process.env.FEELIME_SKIP_LEGACY_CHECK) {
    require('./check_legacy_web'); // #90 legacy WebView 产物一致性 gate
}
if (maybeRunSharded(
    __filename,
    /^== settings mock-bridge suite: (\d+)\/(\d+) passed(?: \((\d+) failed\))?/,
    (p, f, _s, w) => `\n== settings mock-bridge suite: ${p}/${p + f} passed [${w} workers] ==`,
)) {
    return;
}
const SHARD = parseShard();
let testSeq = 0;

const ROOT = path.resolve(__dirname, '../..');
const HTML_PATH = path.join(ROOT, 'app/src/main/assets/settings/index.html');
const JS_PATH = path.join(ROOT, 'app/src/main/assets/settings/settings.js');
const CACHED_SETTINGS_HTML = fs.readFileSync(HTML_PATH, 'utf8');
const CACHED_DP_SCRIPT = new vm.Script(
    fs.readFileSync(path.join(path.dirname(HTML_PATH), 'dp-data.js'), 'utf8'),
    { filename: 'dp-data.js' },
);
const CACHED_LAYOUT_SCRIPT = new vm.Script(
    fs.readFileSync(path.join(ROOT, 'app/src/main/assets/addon-face/direct-layout-v2.js'), 'utf8'),
    { filename: 'direct-layout-v2.js' },
);
const CACHED_SETTINGS_SCRIPT = new vm.Script(
    fs.readFileSync(JS_PATH, 'utf8'),
    { filename: 'settings.js' },
);

const RESULTS = [];
function test(name, bodyOrOpts, body) {
    const seq = testSeq++;
    if (SHARD && (seq % SHARD.total) !== SHARD.index) return;
    const opts = typeof bodyOrOpts === 'object' ? bodyOrOpts : null;
    if (opts?.since && KEYBOARD_VERSION.localeCompare(opts.since, 'en', { numeric: true }) < 0) {
        console.log(`SKIP ${name} (needs keyboard >= ${opts.since})`);
        return;
    }
    try {
        (opts ? body : bodyOrOpts)();
        RESULTS.push([name, true, '']);
        console.log(`PASS ${name}`);
    } catch (error) {
        RESULTS.push([name, false, error.message]);
        console.log(`FAIL ${name} :: ${error.message}`);
    }
}
function assert(cond, message) {
    if (!cond) throw new Error(message);
}
function equal(actual, expected, label) {
    const a = JSON.stringify(actual);
    const b = JSON.stringify(expected);
    assert(a === b, `${label}: expected ${b}, got ${a}`);
}

// ---------------------------------------------------------- recording bridge

class MockSettingsNative {
    constructor() {
        this.calls = [];
    }
    _rec(method, args) {
        this.calls.push({ method, args });
    }
    // FeelimeService SettingsBridge surface. Every @JavascriptInterface method
    // ends with the page token; the mocks accept anything and record it.
    ready(...a) { this._rec('ready', a); }
    setQuickSwitchPolicy(...a) { this._rec('setQuickSwitchPolicy', a); }
    enableIme(...a) { this._rec('enableIme', a); }
    imeInputFocused(...a) { this._rec('imeInputFocused', a); }
    imeGestureSupport(...a) { this._rec('imeGestureSupport', a); }
    pickIme(...a) { this._rec('pickIme', a); }
    addImeShortcut(...a) { this._rec('addImeShortcut', a); }
    addImeTile(...a) { this._rec('addImeTile', a); }
    requestMic(...a) { this._rec('requestMic', a); }
    openAppStore(...a) { this._rec('openAppStore', a); }
    downloadJapanese(...a) { this._rec('downloadJapanese', a); }
    setDoublePinyinScheme(...a) { this._rec('setDoublePinyinScheme', a); }
    setPinyinEngine(...a) { this._rec('setPinyinEngine', a); }
    setInferenceAccelMode(...a) { this._rec('setInferenceAccelMode', a); }
    runInferenceAccelBenchmark(...a) { this._rec('runInferenceAccelBenchmark', a); }
    resetInferenceAccelBlacklist(...a) { this._rec('resetInferenceAccelBlacklist', a); }
    setContextRerankEnabled(...a) { this._rec('setContextRerankEnabled', a); }
    setContextRerankSource(...a) { this._rec('setContextRerankSource', a); }
    testContextRerankSources(...a) { this._rec('testContextRerankSources', a); }
    downloadContextRerankModel(...a) { this._rec('downloadContextRerankModel', a); }
    uninstallContextRerankModel(...a) { this._rec('uninstallContextRerankModel', a); }
    toggleDomainDict(...a) { this._rec('toggleDomainDict', a); }
    deleteDomainDict(...a) { this._rec('deleteDomainDict', a); }
    setModelBackend(...a) { this._rec('setModelBackend', a); }
    setModelDownloadSource(...a) { this._rec('setModelDownloadSource', a); }
    testModelDownloadSpeed(...a) { this._rec('testModelDownloadSpeed', a); return true; }
    switchDownloadSource(...a) { this._rec('switchDownloadSource', a); }
    downloadModel(...a) { this._rec('downloadModel', a); }
    openModelDocument(...a) { this._rec('openModelDocument', a); }
    openKeyboardDocument(...a) { this._rec('openKeyboardDocument', a); }
    deleteKeyboardAddon(...a) { this._rec('deleteKeyboardAddon', a); }
    restoreBundledKeyboards(...a) { this._rec('restoreBundledKeyboards', a); }
    confirmKeyboardAddonInstall(...a) { this._rec('confirmKeyboardAddonInstall', a); }
    confirmKeyboardAddonOverwrite(...a) { this._rec('confirmKeyboardAddonOverwrite', a); }
    exportUserdata(...a) { this._rec('exportUserdata', a); }
    webdavGetConfig(...a) {
        this._rec('webdavGetConfig', a);
        return JSON.stringify(this.webdavConfig || { url: '', user: '', password: '' });
    }
    webdavSaveConfig(...a) { this._rec('webdavSaveConfig', a); }
    webdavTest(...a) { this._rec('webdavTest', a); }
    webdavBackup(...a) { this._rec('webdavBackup', a); }
    webdavListBackups(...a) { this._rec('webdavListBackups', a); }
    webdavRestore(...a) { this._rec('webdavRestore', a); }
    openBackupDocument(...a) { this._rec('openBackupDocument', a); }
    getAgentProvider(...a) {
        this._rec('getAgentProvider', a);
        return this.agentProvider || '';
    }
    saveAgentProvider(...a) { this._rec('saveAgentProvider', a); }
    getAgentLastTab() { return this.agentLastTab || ''; }
    setAgentLastTab(tab, token) {
        this._rec('setAgentLastTab', [tab, token]);
        this.agentLastTab = tab;
    }
    quickSetupDeepSeek(...a) { this._rec('quickSetupDeepSeek', a); }
    openKeyboardDraft(...a) {
        this._rec('openKeyboardDraft', a);
        return this.agentDraft || '';
    }
    getKeyboardTemplate(...a) {
        this._rec('getKeyboardTemplate', a);
        return this.agentTemplate || '';
    }
    listKeyboardDrafts(...a) {
        this._rec('listKeyboardDrafts', a);
        return this.agentDraftList || '[]';
    }
    openKeyboardDraftById(...a) {
        this._rec('openKeyboardDraftById', a);
        return this.agentDraft || '';
    }
    createKeyboardDraft(...a) {
        this._rec('createKeyboardDraft', a);
        return this.agentCreated || '';
    }
    renameKeyboardDraft(...a) {
        this._rec('renameKeyboardDraft', a);
        return this.agentRenamed || '';
    }
    listKeyboardDraftRevisions(...a) {
        this._rec('listKeyboardDraftRevisions', a);
        return this.agentRevisions || '[]';
    }
    restoreKeyboardDraftRevision(...a) {
        this._rec('restoreKeyboardDraftRevision', a);
        return this.agentRestored || '';
    }
    deleteKeyboardDraftById(...a) { this._rec('deleteKeyboardDraftById', a); }
    undoKeyboardDraftById(...a) { this._rec('undoKeyboardDraftById', a); }
    installKeyboardDraftById(...a) { this._rec('installKeyboardDraftById', a); }
    exportKeyboardDraftById(...a) { this._rec('exportKeyboardDraftById', a); }
    compactKeyboardAgentSession(...a) { this._rec('compactKeyboardAgentSession', a); }
    setAgentModel(...a) { this._rec('setAgentModel', a); }
    testAgentProvider(...a) { this._rec('testAgentProvider', a); }
    sendKeyboardAgentTurn(...a) { this._rec('sendKeyboardAgentTurn', a); }
    cancelKeyboardAgentTurn(...a) { this._rec('cancelKeyboardAgentTurn', a); }
    stopKeyboardAgentTurn(...a) { this._rec('stopKeyboardAgentTurn', a); }
    undoKeyboardDraft(...a) { this._rec('undoKeyboardDraft', a); }
    installKeyboardDraft(...a) { this._rec('installKeyboardDraft', a); }
    exportKeyboardDraft(...a) { this._rec('exportKeyboardDraft', a); }
    confirmKeyboardInstall(...a) { this._rec('confirmKeyboardInstall', a); }
    dismissKeyboardInstall(...a) { this._rec('dismissKeyboardInstall', a); }
    confirmModelDownload(...a) { this._rec('confirmModelDownload', a); }
    cancelModelDownload(...a) { this._rec('cancelModelDownload', a); }
    deleteModel(...a) { this._rec('deleteModel', a); }
    saveAsrSettings(...a) { this._rec('saveAsrSettings', a); }
    setAsrToggles(...a) { this._rec('setAsrToggles', a); }
    setAsrIdleUnload(...a) { this._rec('setAsrIdleUnload', a); }
    setAsrHotwordsEnabled(...a) { this._rec('setAsrHotwordsEnabled', a); }
    setTinyStreaming(...a) { this._rec('setTinyStreaming', a); }
    setTinyAsr(...a) { this._rec('setTinyAsr', a); }
    setAsrEngine(...a) { this._rec('setAsrEngine', a); }
    setAsrRecognitionMode(...a) { this._rec('setAsrRecognitionMode', a); }
    importBgImage(...a) { this._rec('importBgImage', a); }
    saveCustom(...a) { this._rec('saveCustom', a); }
    checkUpdate(...a) { this._rec('checkUpdate', a); }
    installZip(...a) { this._rec('installZip', a); }
    restoreBuiltInKeyboard(...a) { this._rec('restoreBuiltInKeyboard', a); }
    setUiLanguage(...a) { this._rec('setUiLanguage', a); }
    setAutoUpdateCheck(...a) { this._rec('setAutoUpdateCheck', a); }
    setBottomPadPortrait(...a) { this._rec('setBottomPadPortrait', a); }
    setBottomPadLandscape(...a) { this._rec('setBottomPadLandscape', a); }
    setFeelOptions(...a) { this._rec('setFeelOptions', a); }
    setCandidateFont(...a) { this._rec('setCandidateFont', a); }
    setKeycapFont(...a) { this._rec('setKeycapFont', a); }
    requestUserFontImport(...a) { this._rec('requestUserFontImport', a); }
    setSymbolFreqSort(...a) { this._rec('setSymbolFreqSort', a); }
    confirmLargeFontImport(...a) { this._rec('confirmLargeFontImport', a); }
    clearUserFont(...a) { this._rec('clearUserFont', a); }
    setInkDelay(...a) { this._rec('setInkDelay', a); }
    setFuzzyPinyinMask(...a) { this._rec('setFuzzyPinyinMask', a); }
    setAssociation(...a) { this._rec('setAssociation', a); }
    setDynamicDateTime(...a) { this._rec('setDynamicDateTime', a); }
    openBaseDictDocument(...a) { this._rec('openBaseDictDocument', a); }
    clearBaseDict(...a) { this._rec('clearBaseDict', a); }
    activateBaseDictSlot(...a) { this._rec('activateBaseDictSlot', a); }
    deleteBaseDictSlot(...a) { this._rec('deleteBaseDictSlot', a); }
    saveCustomPhrases(...a) { this._rec('saveCustomPhrases', a); }
    setDiagnostics(...a) { this._rec('setDiagnostics', a); }
    exportDiagnostics(...a) { this._rec('exportDiagnostics', a); }
    setOneHandPad(...a) { this._rec('setOneHandPad', a); }
    setKeySound(...a) { this._rec('setKeySound', a); }
    setKeyHaptic(...a) { this._rec('setKeyHaptic', a); }
    setVoiceOnSpace(...a) { this._rec("setVoiceOnSpace", a); }
    setSpaceHoldAction(...a) { this._rec("setSpaceHoldAction", a); }
    setSpaceHoldTap(...a) { this._rec("setSpaceHoldTap", a); }
    setKeySoundVolume(...a) { this._rec('setKeySoundVolume', a); }
    setInputOption(...a) { this._rec('setInputOption', a); }
    setKeyHapticStrength(...a) { this._rec('setKeyHapticStrength', a); }
    // /R8: page reporting (BACK returns home first) + about-page
    // one-tap copy.
    reportPage(...a) { this._rec('reportPage', a); }
    reportSettingsOverlay(...a) { this._rec('reportSettingsOverlay', a); }
    reportCkState(...a) { this._rec('reportCkState', a); }
    setThemeMode(...a) { this._rec('setThemeMode', a); }
    setThemePreset(...a) { this._rec('setThemePreset', a); }
    setThemeHue(...a) { this._rec('setThemeHue', a); }
    setThemeSat(...a) { this._rec('setThemeSat', a); }
    setKeyHue(...a) { this._rec('setKeyHue', a); }
    setKeySat(...a) { this._rec('setKeySat', a); }
    setKeyL(...a) { this._rec('setKeyL', a); }
    setThemeL(...a) { this._rec('setThemeL', a); }
    setKeySat(...a) { this._rec('setKeySat', a); }
    setOneHandMode(...a) { this._rec('setOneHandMode', a); }
    setPreeditBold(...a) { this._rec('setPreeditBold', a); }
    setCustomEnabled(...a) { this._rec('setCustomEnabled', a); }
    setKeyOpacity(...a) { this._rec('setKeyOpacity', a); }
    setVoiceFirst(...a) { this._rec('setVoiceFirst', a); }
    setKeyBubble(...a) { this._rec('setKeyBubble', a); }
    setPairedSymbols(...a) { this._rec('setPairedSymbols', a); }
    setPairedSymbolGroup(...a) { this._rec('setPairedSymbolGroup', a); }
    setCnEnComposingGuard(...a) { this._rec('setCnEnComposingGuard', a); }
    setVoiceReadyHaptic(...a) { this._rec('setVoiceReadyHaptic', a); }
    setBubbleLinger(...a) { this._rec('setBubbleLinger', a); }
    setToastMs(...a) { this._rec('setToastMs', a); }
    setBottomSymSplit(...a) { this._rec('setBottomSymSplit', a); }
    saveUserWords(...a) { this._rec('saveUserWords', a); }
    setFlickSwap(...a) { this._rec('setFlickSwap', a); }
    setDoubleShiftLock(...a) { this._rec('setDoubleShiftLock', a); }
    setKbHeight(...a) { this._rec('setKbHeight', a); }
    previewKeyboard(...a) { this._rec('previewKeyboard', a); }
    setBgImage(...a) { this._rec('setBgImage', a); }
    clearBgImage(...a) { this._rec('clearBgImage', a); }
    setBuiltinBgImage(...a) { this._rec('setBuiltinBgImage', a); }
    copyText(...a) { this._rec('copyText', a); }
    // 1.2.1 批次：键盘排序（mode_order 真相源）+ 英文词直出开关 + 按键
    // 音效风格（#排序/#29-3/#30-2）。
    saveKeyboardSelection(...a) { this._rec('saveKeyboardSelection', a); }
    setEnglishWords(...a) { this._rec('setEnglishWords', a); }
    setKeySoundStyle(...a) { this._rec('setKeySoundStyle', a); }
    openKeySoundDocument(...a) { this._rec('openKeySoundDocument', a); }
    clearKeySoundFile(...a) { this._rec('clearKeySoundFile', a); }
    of(method) {
        return this.calls.filter(c => c.method === method);
    }
}

// ------------------------------------------------------------------- world

class SettingsWorld {
    constructor() {
        this.native = new MockSettingsNative();
        this.token = 'tok-settings-1';
        const sandbox = {
            console: { warn() {}, log() {}, error() {} },
            Native: this.native,
            localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
            JSON, Math, Object, Array, String, Number, Boolean, Promise, Date,
            Event: class { constructor(type, options = {}) { this.type = type; Object.assign(this, options); } },
            // Keep this suite deterministic even when Node runs under an
            // English host locale; the production fallback is navigator.language.
            navigator: { language: 'zh-CN' },
            getComputedStyle: el => ({ fontSize: el.style.fontSize || '13.05px' }),
            // 搜索/锚定（验收 2026-09-24 二改）：rAF 同步执行让断言无需等
            // 帧；flashAnchor 的清理 setTimeout 只入队不跑（flushTimers 手动
            // 冲洗）；location.hash 由 focusSetting 写入，断言直达锚。
            requestAnimationFrame: fn => { fn(); return 0; },
            setTimeout: fn => { this.timers.push(fn); return this.timers.length; },
            clearTimeout: () => {},
            location: { hash: '' },
            // #51 hashtag 直达：hashchange 收集（applyLocationHash 顶层
            // 注册；测试改写 location.hash 后手动派发）。
            addEventListener: (type, fn) => {
                (this.winListeners = this.winListeners || {})[type] = fn;
            },
            removeEventListener: () => {},
            scrollTo: (x, y) => { this.lastScrollTo = [x, y]; },
        };
        this.timers = [];
        sandbox.window = sandbox;
        // select 事件的延迟派发与 sandbox setTimeout 同队列（flushTimers
        // 手动冲洗）——浏览器契约里 select 在当前同步块之后才派发。
        this.doc = loadDocument(CACHED_SETTINGS_HTML,
            fn => this.timers.push(fn));
        sandbox.document = this.doc;
        const context = vm.createContext(sandbox);
        // The REAL generated data file loads first, exactly as index.html
        // orders it - the suite asserts against shipped data, not a copy.
        CACHED_DP_SCRIPT.runInContext(context);
        CACHED_LAYOUT_SCRIPT.runInContext(context);
        CACHED_SETTINGS_SCRIPT.runInContext(context);
        this.sandbox = sandbox;
        // First handshake, as SetupActivity does after onPageFinished.
        this.FeelimeSettings().onBridgeHello({ token: this.token, theme: 'dark' });
        this.native.calls.length = 0; // ready() asserted separately
    }
    FeelimeSettings() {
        return this.sandbox.window.FeelimeSettings;
    }
    $(id) {
        const el = this.doc.getElementById(id);
        assert(el, `missing element #${id}`);
        return el;
    }
    push(state) {
        this.FeelimeSettings().onEvent({ type: 'state', state });
    }
    lastCall(method) {
        const list = this.native.of(method);
        assert(list.length > 0, `expected a ${method} call, got none`);
        return list[list.length - 1];
    }
}

const BASE_STATE = {
    ime: { enabled: false, isDefault: false },
    mic: { granted: false },
    models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'missing' },
    ],
    asr: { stripPeriod: true, hotwords: '' },
    custom: { enabled: false, summary: '未定制', json: '' },
   update: { source: '', sourceMode: 'default', sourceConfigured: false, autoCheck: false, autoCheckLastAttemptAt: 0, url: '', activeSource: 'built_in', activeVersion: '3.20.0',
              activeContentHash: '', state: 'ok', lastError: '', lastErrorCode: '',
              lastErrorDetail: '', lastSuccessAt: '' },
    appVersion: '0.17.6',
    keyboardVersion: '3.21.0',
    device: { manufacturer: 'Google', model: 'Pixel 8', release: '15', sdkInt: 35 },
    notices: 'NOTICES',
    uiLanguage: 'auto',
    uiLocale: 'zh',
    doubleShiftLock: true,
    pairedSymbols: false,
};

// ------------------------------------------------------------------- tests

test('IME readiness arriving after initial state collapses status and preserves manual expansion', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, ime: {enabled: false, isDefault: false} });
    assert(world.$('imeDetails').open, 'setup actions are visible');
    world.push({ ...BASE_STATE, ime: {enabled: true, isDefault: true} });
    assert(!world.$('imeDetails').open, 'ready transition collapses status');
    world.$('imeDetails').open = true;
    world.push({ ...BASE_STATE, ime: {enabled: true, isDefault: true} });
    assert(world.$('imeDetails').open, 'stable ready state preserves manual expansion');
});

test('page-owned choices update the existing bridge once and Back closes the list first', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    assert(world.$('uiLanguage').classList.contains('custom-select-source'), 'native select is suppressed');
    assert(!world.$('settingsOverlay').closest('.ck-modal'), 'overlay is outside hidden editor modals');
    world.$('uiLanguageControl').click();
    assert(!world.$('settingsOverlay').hidden, 'picker opens');
    const option = [...world.doc.querySelectorAll('#settingsChoices .settings-option')].find(el => el.dataset.value === 'en');
    assert(option, 'English option exists in page list');
    option.click();
    equal(world.$('uiLanguage').value, 'en', 'backing value follows choice');
    equal(world.native.of('setUiLanguage').length, 1, 'one persistence call');
    equal(world.lastCall('setUiLanguage').args, ['en', world.token], 'existing token protocol');
    assert(world.$('settingsOverlay').hidden, 'picker closes after selection');
    world.$('uiLanguageControl').click();
    world.FeelimeSettings().onBridgeHello({token:world.token, uiLocale:'en'});
    equal(world.lastCall('reportSettingsOverlay').args, [true, world.token], 'resume restores native overlay state');
    world.FeelimeSettings().backPressed();
    assert(world.$('settingsOverlay').hidden, 'Back consumes picker');
    equal(world.lastCall('reportSettingsOverlay').args, [false, world.token], 'native Back gate clears');
});

test('choices wait for the keyboard inset to clear and restore the skin preview on dismissal', () => {
    const world = new SettingsWorld(); world.push({...BASE_STATE});
    world.sandbox.showPage('skin');
    let inset = 180;
    world.sandbox.getComputedStyle = () => ({getPropertyValue: () => inset + 'px'});
    world.$('uiLanguageControl').click();
    assert(world.$('settingsOverlay').hidden, 'moving IME layout has no tappable choices');
    equal(world.lastCall('previewKeyboard').args, [false, world.token], 'hide the keyboard first');
    world.sandbox.resumeSettingsSelectAfterIme();
    assert(world.$('settingsOverlay').hidden, 'nonzero inset keeps list pending');
    inset = 0; world.sandbox.resumeSettingsSelectAfterIme();
    assert(!world.$('settingsOverlay').hidden, 'settled inset reveals the choices');
    world.FeelimeSettings().backPressed();
    equal(world.lastCall('previewKeyboard').args, [true, world.token], 'skin preview returns');
    inset = 180; world.$('uiLanguageControl').click();
    world.FeelimeSettings().backPressed();
    inset = 0; world.sandbox.resumeSettingsSelectAfterIme();
    assert(world.$('settingsOverlay').hidden, 'Back cancels a pending list too');
});

test('generated choice controls track disabled state, conditional visibility and option changes', () => {
    const world = new SettingsWorld();
    const select = world.doc.createElement('select'); select.id = 'dynamicChoice';
    const option = world.doc.createElement('option'); option.value = 'a'; option.textContent = 'Alpha';
    select.append(option); select.value = 'a'; world.doc.body.append(select);
    world.sandbox.refreshSettingsSelects();
    assert(world.$('dynamicChoiceControl').textContent.includes('Alpha'), 'dynamic editor choice is enhanced');
    select.disabled = true; select.hidden = true; world.sandbox.refreshSettingsSelects();
    assert(world.$('dynamicChoiceControl').disabled, 'disabled is mirrored');
    assert(world.$('dynamicChoiceControl').parentElement.hidden, 'conditional field stays hidden');
    select.disabled = false; select.hidden = false; option.textContent = 'Renamed'; world.sandbox.refreshSettingsSelects();
    assert(world.$('dynamicChoiceControl').textContent.includes('Renamed'), 'new option label is mirrored');
});

test('important descriptions span their row and help survives translation without entering search labels', () => {
    const world = new SettingsWorld(); world.push({...BASE_STATE});
    assert(!world.$('btnOpenCustomKeys').querySelector('.help-icon'), 'navigation has no nested help button');
    assert(world.$('btnOpenCustomKeys').querySelector('.row-description'), 'navigation copy uses a full line');
    assert(world.$('toastMs').closest('.row').querySelector('.row-description'), 'toast explanation is full width');
    assert(world.$('kbHeight').closest('.row').querySelector('.row-description'), 'height explanation is full width');
    const help = world.doc.querySelector('.help-icon'); help.click();
    assert(!world.$('settingsDialogText').hidden, 'help copy is in page tooltip');
    world.FeelimeSettings().backPressed();
    world.push({...BASE_STATE, uiLanguage: 'en', uiLocale: 'en'});
    assert(help.isConnected, 'locale refresh preserves the help button');
    help.click();
    assert(world.$('settingsDialogText').textContent, 'translated help still opens');
});


test('hello handshake calls ready() with the page token exactly once', () => {
    const world = new SettingsWorld();
    equal(world.native.of('ready').length, 0, 'ready consumed by world setup');
    // A fresh world records its own ready() during onBridgeHello.
    const raw = new SettingsWorld();
    raw.native.calls.length = 0;
    raw.FeelimeSettings().onBridgeHello({ token: 'tok-x', theme: 'light' });
    const ready = raw.lastCall('ready');
    equal(ready.args, ['tok-x'], 'ready token');
});

test('theme from hello lands on <html> class', () => {
    const world = new SettingsWorld();
    equal(world.doc.documentElement.className, 'theme-dark', 'html theme class');
});

test('interface language is independent from input state and persists through state pushes', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const language = world.$('uiLanguage');
    equal(language.value, 'auto', 'default follows system');
    language.value = 'en';
    const change = language.listeners.find(listener => listener.type === 'change');
    assert(change, 'language select has a change listener');
    change.handler({ target: language });
    equal(world.lastCall('setUiLanguage').args, ['en', world.token], 'setUiLanguage token');
    assert(world.$('imeTitle').textContent.includes('Input method'), 'English IME title');
    equal(world.$('uiLanguage').value, 'en', 'English selection retained');
    equal(world.doc.querySelector('[data-page="input"] [data-back]').getAttribute('aria-label'),
        'Back to home', 'English back label');
    assert(world.$('updateSource').getAttribute('placeholder').startsWith('https://'),
        'URLs stay as URL placeholders');

    // Native is authoritative after the bridge round trip. The input mode
    // and user-entered content are unrelated to UI locale.
    world.push({ ...BASE_STATE, uiLanguage: 'en', uiLocale: 'en', asr: { stripPeriod: true, hotwords: '你好' } });
    assert(world.doc.querySelector('.hero-tag').textContent.includes('Input method settings'), 'English hero copy');
    equal(world.$('hotwords').value, '你好', 'user content is not translated');
});

test('home shows input status and keeps versions on the about page', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    // hero 状态行已删（用户实录：不该占在搜索框上方）——正常/异常态
    // 都由「输入法状态」卡表达（LED+按钮），页首不再有状态文案。
    assert(!world.doc.getElementById('heroStatus'), 'hero status line removed');
    world.push({ ...BASE_STATE, ime: { enabled: true, isDefault: true } });
    assert(!world.doc.getElementById('heroStatus'), 'still gone when default');
});

test('ime rows: LEDs reflect state; action buttons appear only when actionable', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    equal(world.$('btnEnableIme').hidden, false, '去启用 visible when disabled');
    equal(world.$('btnPickIme').hidden, false, '去切换 visible when not default');
    world.push({ ...BASE_STATE, ime: { enabled: true, isDefault: true } });
    equal(world.$('btnEnableIme').hidden, true, '去启用 hidden when enabled');
    equal(world.$('btnPickIme').hidden, true, '去切换 hidden when default');
});

test('去启用 / 去切换 / 去授权 buttons trigger the system-intent bridge calls', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('btnEnableIme').click();
    world.$('btnPickIme').click();
    world.$('btnMic').click();
    equal(world.lastCall('enableIme').args, [world.token], 'enableIme token');
    equal(world.lastCall('pickIme').args, [world.token], 'pickIme token');
    equal(world.lastCall('requestMic').args, [world.token], 'requestMic token');
});

test('desktop shortcut and Quick Settings entry use their dedicated bridge calls', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('btnAddShortcut').click();
    world.$('btnAddTile').click();
    equal(world.lastCall('addImeShortcut').args, [world.token], 'shortcut token');
    equal(world.lastCall('addImeTile').args, [world.token], 'tile token');
});

test('model row renders state copy and the 下载/取消/删除 buttons hit the bridge with the model id', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const row = world.doc.querySelector('.model[data-id="m-stream"]');
    assert(row, 'model row built');
    equal(row.querySelector('.model-name').textContent, '流式语音识别（中英）', 'title');
    equal(row.querySelector('.model-status').textContent, '未下载（约 116.9 MB）', 'missing copy');
    const [download, cancel, remove] = ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'));
    equal(cancel.hidden, true, 'cancel hidden when idle');
    equal(remove.hidden, true, 'remove hidden when missing');
    download.click();
    world.$('kbConfirmOk').click();
    equal(world.lastCall('downloadModel').args, ['m-stream', 'auto', world.token], 'downloadModel args');
    const importer = row.querySelector('[data-action="import"]');
    assert(importer && !importer.hidden, 'import action visible when missing');
    importer.click();
    equal(world.lastCall('openModelDocument').args, ['m-stream', world.token], 'openModelDocument args');

    world.push({ ...BASE_STATE, models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'downloading' },
    ] });
    equal(row.querySelector('.model-status').textContent, '下载中 0%', 'downloading copy');
    const [dl2, cancel2, remove2] = ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'));
    equal(dl2.hidden, false, 'reopen progress while downloading');
    world.$('kbConfirmCancel').click();
    dl2.click();
    assert(!world.$('transferProgress').hidden && !world.$('kbConfirmModal').hidden, 'reopens progress');
    world.FeelimeSettings().onEvent({ type: 'modelDownloadEnded', id: 'm-stream' });
    assert(world.$('kbConfirmModal').hidden, 'close when model finishes');
    equal(cancel2.hidden, false, 'cancel shown while downloading');
    cancel2.click();
    equal(world.lastCall('cancelModelDownload').args, [world.token], 'cancelModelDownload token');

    world.push({ ...BASE_STATE, models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'installed' },
    ] });
    equal(row.querySelector('.model-status').textContent, '已下载，校验通过', 'installed copy');
    const remove3 = ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[2];
    equal(remove3.hidden, false, 'remove shown when installed');
    remove3.click();
    equal(world.lastCall('deleteModel').args, ['m-stream', world.token], 'deleteModel args');
});

test('model source rows persist choices and render speed test results', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, modelDownloadSource: { mode: 'gitee', customBase: '' }, modelSourceSpeed: {} });
    const rows = () => [...world.$('modelSourceRows').querySelectorAll('.source-row')];
    equal(rows().length, 5, 'auto/gitee/github/ghproxy/custom rows');
    equal(rows()[1].className.includes('active'), true, 'gitee default active');
    rows()[3].click();
    equal(world.lastCall('setModelDownloadSource').args, ['ghproxy', '', world.token], 'row click saves');
    rows()[4].click();
    equal(world.$('modelSourceCustomBox').hidden, false, 'custom box visible on row click');
    world.$('modelDownloadCustom').value = 'https://models.example.test/models/';
    world.$('btnSaveCustomSource').click();
    equal(world.lastCall('setModelDownloadSource').args,
        ['custom', 'https://models.example.test/models/', world.token], 'custom source call');
    world.push({ ...BASE_STATE, modelDownloadSource: { mode: 'gitee', customBase: '' },
        modelSourceSpeed: { gitee: 120, github: 800, ghproxy: -1, running: false } });
    equal(rows()[1].textContent.includes('2.1 MB/s'), true, 'sample transfer speed shown');
    equal(rows()[1].textContent.includes('最快 ✓'), true, 'fastest badge on min ms');
    equal(rows()[3].textContent.includes('不可用'), true, 'fail label on negative');
    world.$('btnSpeedTest').click();
    equal(world.lastCall('testModelDownloadSpeed').args, [world.token], 'speed test call');
    world.push({ ...BASE_STATE, modelDownloadSource: { mode: 'gitee', customBase: '' },
        modelSourceSpeed: { gitee: 120, github: 800, ghproxy: -1, running: true } });
    equal(world.$('btnSpeedTest').disabled, true, 'button disabled while running');
});

test('X-ASR offers ModelScope without exposing it for standard models', () => {
    const world = new SettingsWorld();
    const rows = () => [...world.$('modelSourceRows').querySelectorAll('.source-row')];
    world.push({ ...BASE_STATE, asr: { engine: 'xasr' }, modelDownloadSource: { mode: 'modelscope' },
        modelSourceSpeed: { modelscope: 64, github: 400 } });
    const ms = rows().find(row => row.textContent.includes('ModelScope'));
    assert(ms && ms.className.includes('active') && ms.textContent.includes('最快'), 'selected fastest source');
    ms.click();
    equal(world.lastCall('setModelDownloadSource').args, ['modelscope', '', world.token], 'save ModelScope');
    world.push({ ...BASE_STATE, asr: { engine: 'default' }, modelDownloadSource: { mode: 'auto' } });
    assert(!rows().some(row => row.textContent.includes('ModelScope')), 'standard sources unchanged');
});

test('persistent model failure stays visible with detail and keeps retry/import actions', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, models: [{
        id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743,
        state: 'missing', errorCode: 'MODEL_DOWNLOAD_FAILED', errorDetail: 'HTTP 503 from hf-mirror',
    }] });
    const row = world.doc.querySelector('.model[data-id="m-stream"]');
    assert(row.querySelector('.model-status').textContent.includes('HTTP 503'), 'failure detail visible');
    assert(!row.querySelector('[data-action="download"]').hidden, 'retry remains visible');
    assert(!row.querySelector('[data-action="import"]').hidden, 'import remains visible');
});

test('model import status shows reading and verification progress', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, models: [{
        id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'importing',
    }] });
    const row = world.doc.querySelector('.model[data-id="m-stream"]');
    world.FeelimeSettings().onEvent({ type: 'modelImportStatus', id: 'm-stream', status: 'validating' });
    assert(row.querySelector('.model-status').textContent.includes('验证'), 'validation status visible');
});

test('modelProgress event moves the bar; a state re-push keeps the percent (no 0% flash)', () => {


    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'downloading' },
    ] });
    const row = world.doc.querySelector('.model[data-id="m-stream"]');
    world.FeelimeSettings().onEvent({ type: 'modelProgress', id: 'm-stream', percent: 42,
        doneBytes: 100, totalBytes: 240 });
    equal(row.querySelector('.progress').firstElementChild.style.width, '42%', 'bar width');
    assert(row.querySelector('.model-status').textContent.includes('42%'), 'status text');
    world.push({ ...BASE_STATE, models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'downloading' },
    ] });
    equal(row.querySelector('.model-status').textContent, '下载中 42%',
        'state re-push reuses last percent');
});

test('English model rows translate titles and action labels for installed/downloading states', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, uiLanguage: 'en', uiLocale: 'en', models: [
        { id: 'streaming-zipformer-bilingual-zh-en', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'installed' },
        { id: 'paraformer-zh-small', title: '整句纠错识别', sizeBytes: 52428800, state: 'downloading' },
    ] });
    const installed = world.doc.querySelector('.model[data-id="streaming-zipformer-bilingual-zh-en"]');
    const downloading = world.doc.querySelector('.model[data-id="paraformer-zh-small"]');
    equal(installed.querySelector('.model-name').textContent, 'Streaming speech recognition (Chinese/English)', 'English installed title');
    equal(installed.querySelector('[data-action="remove"]').textContent, 'Delete', 'English installed action');
    equal(downloading.querySelector('.model-name').textContent, 'Full-sentence correction', 'English downloading title');
    equal(downloading.querySelector('[data-action="cancel"]').textContent, 'Cancel', 'English downloading action');
});

test('archive model shows transfer size separately from installed size', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, uiLocale: 'en', uiLanguage: 'en', models: [
        { id: 'm-stream', title: 'Streaming', sizeBytes: 100 * 1024 * 1024,
            downloadBytes: 350 * 1024 * 1024, state: 'missing' },
    ] });
    const text = world.doc.querySelector('.model-size').textContent;
    assert(text.includes('Download 350') && text.includes('Installed size 100'), text);
});

test('metered-network confirmation: cancel and approve use one-shot confirm bridge calls', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().onEvent({
        type: 'modelDownloadConfirmation', id: 'm-stream',
        name: '流式语音识别（中英）', bytes: 122577743,
    });
    equal(world.$('modelConsent').hidden, false, 'consent card shown');
    assert(world.$('modelConsentMessage').textContent.includes('流量费用'), 'Chinese consent copy');
    world.$('modelConsentCancel').click();
    equal(world.lastCall('confirmModelDownload').args,
        ['m-stream', false, world.token], 'cancel consumes pending request');
    equal(world.$('modelConsent').hidden, true, 'cancel hides consent card');

    world.FeelimeSettings().onEvent({
        type: 'modelDownloadConfirmation', id: 'm-stream',
        name: '流式语音识别（中英）', bytes: 122577743,
    });
    world.$('modelConsentConfirm').click();
    equal(world.lastCall('confirmModelDownload').args,
        ['m-stream', true, world.token], 'approval is explicit');
    world.$('modelConsentConfirm').click();
    equal(world.native.of('confirmModelDownload').length, 2,
        'hidden consent cannot reuse an old approval');
});

test('backup: export calls straight through; import gates on overwrite consent; status notes render', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('btnExportBackup').click();
    equal(world.lastCall('exportUserdata').args, [world.token], 'export opens the save picker');

    world.$('btnImportBackup').click();
    equal(world.$('backupConsent').hidden, false, 'import shows the overwrite consent first');
    equal(world.native.of('openBackupDocument').length, 0, 'no picker before consent');
    world.$('backupConsentCancel').click();
    equal(world.$('backupConsent').hidden, true, 'cancel backs out');
    world.$('btnImportBackup').click();
    world.$('backupConsentConfirm').click();
    equal(world.lastCall('openBackupDocument').args, [world.token], 'consent opens the file picker');

    world.FeelimeSettings().onEvent({ type: 'backupStatus', direction: 'import', ok: true });
    assert(world.$('backupNote').textContent.includes('导入完成'), 'success note');
    world.FeelimeSettings().onEvent({ type: 'backupStatus', direction: 'import', ok: false, code: 'KIND' });
    assert(world.$('backupNote').textContent.includes('不是 Feelime 备份'), 'wrong-kind note');
    world.FeelimeSettings().onEvent({ type: 'backupStatus', direction: 'import', ok: false, code: 'SCHEMA' });
    assert(world.$('backupNote').textContent.includes('设置项的类型或取值无效'), 'schema error renders in Chinese');
});

test('keyboard signature mismatch: confirmable errors open the consent; confirm reinstalls once', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().onEvent({
        type: 'updateError', code: 'SIGNATURE_BAD', message: 'x', confirmable: true, confirmId: 'abc123',
    });
    equal(world.$('kbSigConsent').hidden, false, 'signature consent shown');
    world.$('kbSigConsentCancel').click();
    equal(world.$('kbSigConsent').hidden, true, 'cancel hides it');
    equal(world.lastCall('dismissKeyboardInstall').args, ['abc123', world.token],
        'cancel invalidates the stashed package');
    world.FeelimeSettings().onEvent({
        type: 'updateError', code: 'IO_ERROR', message: 'x', confirmable: false,
    });
    equal(world.$('kbSigConsent').hidden, true, 'plain errors never open the consent');
    world.FeelimeSettings().onEvent({
        type: 'updateError', code: 'SIGNATURE_BAD', message: 'x', confirmable: true, confirmId: 'def456',
    });
    world.$('kbSigConsentConfirm').click();
    equal(world.lastCall('confirmKeyboardInstall').args, ['def456', world.token],
        'confirm carries the package-bound id');
    equal(world.native.of('confirmKeyboardInstall').length, 1, 'one confirmation per consent');
});

test('model errors translate stable codes without altering model names', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, uiLanguage: 'en', uiLocale: 'en' });
    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id: 'm-stream', code: 'NO_NETWORK' });
    assert(world.$('modelNote').textContent.includes('No network'), 'English no-network error');
    world.FeelimeSettings().onEvent({ type: 'modelDownloadConfirmation', id: 'm-stream', name: '模型', bytes: 100 });
    world.$('modelConsentCancel').click();
    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id: 'm-stream', code: 'STALE_CONFIRMATION' });
    assert(world.$('modelNote').textContent.includes('expired'), 'English stale error');
    world.FeelimeSettings().onEvent({
        type: 'modelDownloadConfirmation', id: 'm-stream', name: 'GPU model / 用户版', bytes: 100,
    });
    assert(world.$('modelConsentMessage').textContent.includes('GPU model / 用户版'),
        'model name stays verbatim');
    assert(world.$('modelConsentMessage').textContent.includes('data charges'), 'English consent copy');
});

test('model retry clears the old error across state and locale refreshes, then shows a new failure', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id: 'm-stream', code: 'TIMEOUT' });
    assert(world.$('modelNote').textContent.includes('网络请求超时'), 'initial timeout is shown');

    const row = world.doc.querySelector('.model[data-id="m-stream"]');
    row.querySelector('[data-action="download"]').click();
    world.$('kbConfirmOk').click();
    equal(world.lastCall('downloadModel').args, ['m-stream', 'auto', world.token], 'retry call');
    equal(world.$('modelNote').textContent, '', 'retry clears the old note immediately');

    world.push({ ...BASE_STATE, models: [
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'downloading' },
    ] });
    equal(world.$('modelNote').textContent, '', 'downloading state keeps the note clear');
    const language = world.$('uiLanguage');
    language.value = 'en';
    language.listeners.find(listener => listener.type === 'change').handler({ target: language });
    equal(world.$('modelNote').textContent, '', 'locale refresh does not resurrect the old error');

    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id: 'm-stream', code: 'NETWORK_ERROR' });
    assert(world.$('modelNote').textContent.includes('network request failed'), 'new failure remains visible');
});

test('保存识别设置 sends the checkbox + textarea verbatim', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('stripPeriod').checked = false;
    world.$('numItn').checked = false;
    world.$('hotwords').value = '倪妮\nGPU';
    world.$('btnSaveAsr').click();
    equal(world.lastCall('saveAsrSettings').args,
        [false, false, '倪妮\nGPU', world.token], 'saveAsrSettings args');
    assert(world.$('asrNote').textContent.includes('已保存'), 'save note shown');
});

test('识别 toggle 拨动即存走窄接口，热词草稿不受触碰', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('hotwords').value = '编辑中的草稿';
    world.$('numItn').checked = true;
    const itn = world.$('numItn');
    itn.listeners.find(listener => listener.type === 'change').handler({ target: itn });
    equal(world.lastCall('setAsrToggles').args,
        [true, true, world.token], 'toggle change saves via setAsrToggles only');
    equal(world.native.of('saveAsrSettings').length, 0, 'toggle does not route through saveAsrSettings');
    equal(world.$('hotwords').value, '编辑中的草稿', 'draft survives the toggle save');
});

test('保存定制 absorbs the box into the unified save chain; 插入模板 fills valid JSON without calling the bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('customJson').value = '{"version":1,"rows":[[]]}';
    world.$('customEnabled').checked = true;
    world.$('btnSaveCustom').click();
    // 统一保存链（验收实录：「保存定制」曾直存 textarea 原串、不带
    // langKeys）：rows 语义保留（空行补齐到 3 行），enabled+token 随行。
    const saved = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(saved.version, 1, 'version');
    equal(JSON.stringify(saved.rows), JSON.stringify([[], [], []]),
        'rows absorbed and normalized');
    equal(world.lastCall('saveCustom').args[1], true, 'enabled switch');
    world.$('btnCustomTemplate').click();
    const filled = world.$('customJson').value;
    assert(/"version":\s*1/.test(filled) && filled.includes('rows'), 'template JSON');
    equal(world.native.of('saveCustom').length, 1, 'template insert does not save');
});

test('custom templates: practical is the default, developer keeps full coverage (2026-10-03)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('btnCustomTemplate').click();
    const practical = world.$('customJson').value;
    const rows = JSON.parse(practical).rows;
    // 三行填满（用户裁定 2026-10-03 二轮：不实用=不行）。
    equal(rows.length, 3, 'three rows');
    rows.forEach((row, i) => assert(row.length >= 5, `row ${i + 1} is filled`));
    // 行1 高频短语；行2 组合键+单键；行3 [open:]/span/color/note/⌫。
    assert(practical.includes('谢谢') && practical.includes('收到'), 'everyday phrases');
    assert(practical.includes('[ctrl+z]') && practical.includes('[ctrl+c]')
        && practical.includes('[ctrl+s]'), 'useful combos');
    assert(practical.includes('[enter]'), 'single key present');
    // 支付宝扫码/收付款官方 scheme（微信外部 scheme 被封，不收录）。
    assert(practical.includes('[open:alipays://platformapi/startapp?saId=10000007]'),
        'alipay scan deeplink');
    assert(practical.includes('[open:alipays://platformapi/startapp?saId=20000056]'),
        'alipay pay deeplink');
    const last = rows[rows.length - 1];
    equal(last[last.length - 1].tap, '[backspace]',
        'backspace sits at the end of the last row');
    equal(last[0].align, 'right', 'row 3 is right-aligned (align showcase)');
    assert(last.some(k => k.span === 2), 'row 3 carries a span-2 key');
    assert(last.some(k => k.color === 'blue') && last.some(k => k.color === 'green'),
        'deeplink keys are color-coded');
    assert(rows.flat().some(k => (k.note || '').length > 0), 'notes explain the keys');
    world.$('btnCustomTemplateDev').click();
    const dev = world.$('customJson').value;
    // 开发者模板承载全覆盖验收：单键/混排/组合/功能键/光标/⌫/[open:]/align。
    for (const token of ['[esc]', ':w[enter]', '[ctrl+s]', '[f5]', '[left]',
        '[backspace]', '[open:https://fanyi.baidu.com]', 'align']) {
        assert(dev.includes(token), 'dev template covers ' + token);
    }
});

test('custom key editor: open type validates URI at apply time', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    g.ckOpenNew(2);
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const tInput = g.document.getElementById('ckT');
    tInput.value = '翻译'; fire(tInput, 'input');
    const pickMode = value => {
        const sel = world.doc.getElementById('ckMode');
        sel.value = value;
        fire(sel, 'change');
    };
    pickMode('open');
    // 坏 URI：intent:// 走私被拦，确定按钮不落表（ckRows 是 let，不进
    // vm 全局——经行 chips 断言，与既有测试同一口径）。
    const uri = g.document.getElementById('ckOpenUri');
    uri.value = 'intent://x#Intent;end'; fire(uri, 'input');
    world.$('ckApply').click();
    assert(world.$('ckEditNote').textContent.length > 0, 'bad uri rejected with a note');
    assert(!g.document.getElementById('ckRowList').textContent.includes('翻译'),
        'rejected key not added');
    // 好 URI：落表为 [open:...]，行 chips 出现「翻译」。
    uri.value = 'doubao://chat'; fire(uri, 'input');
    world.$('ckApply').click();
    assert(g.document.getElementById('ckRowList').textContent.includes('翻译'),
        'open cell saved and rendered');
    // 保存全部 → saveCustom 桥收到 [open:...] 的 tap。
    world.$('ckSave').click();
    const saved = world.lastCall('saveCustom').args[0];
    assert(saved.includes('[open:doubao://chat]'), 'saveCustom carries the open tap');
});

test('custom key editor: long URIs are stopped at apply time (review P2-3)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    g.ckOpenNew(0);
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const tInput = g.document.getElementById('ckT');
    tInput.value = '长链'; fire(tInput, 'input');
    const modeSel = world.doc.getElementById('ckMode');
    modeSel.value = 'open';
    fire(modeSel, 'change');
    // 220 字符 URI：scheme 合法但 tap 会超 128——必须在确定时拦下
    // （键盘侧整表拒收会让全部定制键静默消失）。
    const uri = g.document.getElementById('ckOpenUri');
    uri.value = 'https://example.com/' + 'a'.repeat(200); fire(uri, 'input');
    world.$('ckApply').click();
    assert(world.$('ckEditNote').textContent.includes('128'),
        'over-limit tap length rejected with the limit named');
    assert(!g.document.getElementById('ckRowList').textContent.includes('长链'),
        'long-uri key not added');
});

test('custom key editor: span survives edit and quick-pick (review P3-4)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: '邮箱', tap: 'me@example.com', span: 2 }], [], []],
    });
    g.ckEnter();
    // 编辑已有键：改名不改布局，span 必须保留（无独立控件，丢了就是
    // 静默数据丢失——默认样例的邮箱 span2 引导用户「改成自己的」）。
    g.ckOpenChip(0, 0);
    const tInput = g.document.getElementById('ckT');
    tInput.value = '我的邮箱'; fire(tInput, 'input');
    g.document.getElementById('ckApply').click();
    world.$('ckSave').click();
    let rows = JSON.parse(world.lastCall('saveCustom').args[0]).rows;
    equal(rows[0][0].t, '我的邮箱', 'edit applied');
    equal(rows[0][0].span, 2, 'span kept through an edit');
    // 快捷库的 span2 邮箱：选中即带入。
    g.ckOpenNew(1);
    const chip = [...world.doc.querySelectorAll('.ck-common-chip')]
        .find(e => e.textContent === '邮箱');
    assert(chip, 'quick-library email chip rendered');
    fire(chip, 'click');
    g.document.getElementById('ckApply').click();
    // 新键（没选带 span 的条目）不带 span 字段。ckBuildForm 每次重建
    // 表单：#ckT 必须重查，旧引用已 detach。
    g.ckOpenNew(2);
    const t2 = g.document.getElementById('ckT');
    t2.value = 'A'; fire(t2, 'input');
    g.document.getElementById('ckApply').click();
    world.$('ckSave').click();
    rows = JSON.parse(world.lastCall('saveCustom').args[0]).rows;
    equal(rows[1][0].span, 2, 'quick-pick carries span');
    equal(rows[2][0].span, undefined, 'fresh key has no span');
});

test('custom key editor: row alignment control writes the marker cell (2026-10-03)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const lines = () => [...world.doc.querySelectorAll('#ckRowList .ck-row-line')];
    const btns = r => lines()[r].querySelectorAll('.ck-align-btn');
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }, { t: 'B', tap: 'B' }], [], []],
    });
    g.ckEnter();
    // 有键的行才有对齐控件（标记要挂 cell，空行没载体）；默认左。
    equal(btns(0).length, 3, 'row 1 renders the 3-way align control');
    equal(lines()[1].querySelector('.ck-align'), null, 'empty row has no align control');
    equal(btns(0)[0].className.includes('on'), true, 'left (default) marked on');
    // 点「右」：标记写进行内首键，其他 cell 不动。
    fire(btns(0)[2], 'click');
    world.$('ckSave').click();
    let rows = JSON.parse(world.lastCall('saveCustom').args[0]).rows;
    equal(rows[0][0].align, 'right', 'align marker on the first cell');
    equal(rows[0][1].align, undefined, 'other cells untouched');
    // 编辑首键（ckApply 重建 cell）：标记保留。
    g.ckOpenChip(0, 0);
    const tInput = g.document.getElementById('ckT');
    tInput.value = 'A2'; fire(tInput, 'input');
    g.document.getElementById('ckApply').click();
    world.$('ckSave').click();
    equal(JSON.parse(world.lastCall('saveCustom').args[0]).rows[0][0].align, 'right',
        'align survives a key edit');
    // 切回「左」：标记清除。
    fire(btns(0)[0], 'click');
    world.$('ckSave').click();
    equal(JSON.parse(world.lastCall('saveCustom').args[0]).rows[0][0].align, undefined,
        'left clears the marker');
    // 重新设右后删掉载体键（× 删除）：标记转移给留下的新首键，行停靠
    // 不静默回左（评审 P3-1）。× 现在先弹二次确认（2026-10-04），确认
    // 才真删。
    fire(btns(0)[2], 'click');
    g.ckEnterEditMode([...world.doc.querySelector('#ckRowList .ck-row-strip').querySelectorAll('.ck-chip')][0]);
    const xbtn = [...world.doc.querySelectorAll('#ckRowList .ck-x')][0];
    xbtn.listeners.find(l => l.type === 'click').handler({ stopPropagation() {} });
    equal(g.document.getElementById('ckDelModal').hidden, false, 'delete asks first');
    equal(g.document.getElementById('ckDelText').textContent.includes('A'), true,
        'confirm dialog names the key');
    g.document.getElementById('ckDelGo').listeners.find(l => l.type === 'click').handler();
    world.$('ckSave').click();
    const after = JSON.parse(world.lastCall('saveCustom').args[0]).rows[0];
    equal(after.length, 1, 'marker key removed');
    equal(after[0].align, 'right', 'align transferred to the new first key');
});

test('custom key editor: back key asks before leaving edit mode / dirty state (2026-10-04)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    // backPressed 只在 customkeys 页响应（防误伤其他页的 back）。
    world.FeelimeSettings().showPage('customkeys');
    const strip0 = world.doc.querySelector('#ckRowList .ck-row-strip');
    g.ckEnterEditMode([...strip0.querySelectorAll('.ck-chip')][0]);
    // 编辑态 + 跟手拖影：ghost 克隆被拖键挂在 body 上。
    const ghost = g.document.querySelector('.ck-ghost') || [...g.document.body.children]
        .find(el => el.className === 'ck-ghost');
    equal(ghost && ghost.textContent, 'A', 'drag ghost mirrors the held key');
    equal(ghost.style.fontSize, '13.05px', 'body ghost preserves the fitted chip font');
    // BACK：编辑态弹确认，放弃=退出编辑态（改动保留为脏）。
    world.FeelimeSettings().backPressed();
    equal(g.document.getElementById('ckBackModal').hidden, false, 'back asks in edit mode');
    g.document.getElementById('ckBackGo').listeners.find(l => l.type === 'click').handler();
    equal(g.document.getElementById('ckBackModal').hidden, true, 'choice closes the dialog');
    equal(g.document.getElementById('ckEditBar').hidden, true, 'discard exits edit mode');
    // 状态上报随变化点走：值序列锁住（进编辑 [true,false]、退出
    // [false,false]）——只数条数锁不住残留 bug（review P1-2）。
    const reports = world.native.of('reportCkState').map(r => r.args.slice(0, 2));
    equal(JSON.stringify(reports[reports.length - 2]), JSON.stringify([true, false]),
        'entering edit mode reports [editing=true]');
    equal(JSON.stringify(reports[reports.length - 1]), JSON.stringify([false, false]),
        'discard reports both false');
    // 编辑态下从页内 ‹ 离开：编辑态必须回落并上报，否则壳侧 BACK 分流
    // 键残留 true，其他页的返回被吞（review P1-2 真机可达路径）。
    g.ckEnterEditMode([...world.doc.querySelector('#ckRowList .ck-row-strip').querySelectorAll('.ck-chip')][0]);
    world.FeelimeSettings().showPage('home');
    const last = world.native.of('reportCkState').pop().args;
    equal(JSON.stringify(last.slice(0, 2)), JSON.stringify([false, false]),
        'page-leave mirrors the state down to the shell');
    // 脏态下的 BACK 复用离开确认。
    world.FeelimeSettings().showPage('customkeys');
    g.ckMarkDirty(true);
    world.FeelimeSettings().backPressed();
    equal(g.document.getElementById('ckLeaveModal').hidden, false, 'dirty back reuses leave confirm');
});

test('custom key editor: head carries the add button, strip stays preview-pure (2026-10-04)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    // ＋ 在行头（空行也有——否则空行无法加键），strip 不再有虚线加号。
    // （fake DOM 不支持 :not()——恒空断言守不住门，用总数+归属断言。）
    equal(world.doc.querySelectorAll('#ckRowList .ck-head-add').length, 3, 'one add per row head');
    const allAdds = [...world.doc.querySelectorAll('#ckRowList .ck-add-chip')];
    equal(allAdds.length, 3, 'no add chips outside the heads');
    equal(allAdds.every(el => el.parentElement.className.includes('ck-row-head')), true,
        'every add chip lives in a row head');
    const emptyHead = [...world.doc.querySelectorAll('#ckRowList .ck-row-head')][1];
    equal(emptyHead.querySelectorAll('.ck-head-add').length, 1, 'empty row head still offers ＋');
    equal(emptyHead.querySelectorAll('.ck-align-btn').length, 0, 'empty row has no align buttons');
});

test('custom key editor: merged rows carry a row-number head (2026-10-04)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [{ t: 'B', tap: 'B' }], []],
    });
    g.ckEnter();
    // 定制即预览：每行行头常驻行号（空行也有），对齐按钮仅挂有键的行
    // （align 标记需要 cell 载体）；独立预览区已删。
    const heads = [...world.doc.querySelectorAll('#ckRowList .ck-row-head')];
    equal(heads.length, 3, 'every row (incl. empty) has a numbered head');
    equal(heads[0].textContent.includes('第 1 行'), true, 'row 1 head names its number');
    equal(heads[2].querySelector('.ck-align-btn'), null, 'empty row shows no align control');
    equal(heads[0].querySelector('.ck-align-btn') !== null, true, 'keyed row has the align control');
    equal(world.doc.querySelectorAll('#ckRowList .ck-row-strip').length, 3,
        'merged view renders one strip per row');
    // 合并行就是对齐预览本体：data-align 停靠标记挂上（CSS 首键
    // auto margin，与键盘同款）。
    g.ckSetRowAlign(0, 'right');
    g.ckRenderRows();
    equal(world.doc.querySelectorAll('#ckRowList .ck-row-strip')[0].dataset.align, 'right',
        'merged strip carries the align attribute');
});

test('custom key editor: overwide rows scale their font instead of wrapping (2026-10-04)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    // ckFitStrip 直测：jsdom 无布局（clientWidth=0 渲染路径自动跳过，
    // 不炸即可），几何用仿射模型模拟——固定部分（min-width/padding/
    // gap）不随字缩，可变部分（字面宽）随 fontSize 线性缩。静态
    // getter 测不出多轮收敛（review P1：第二轮比例是相对当前字号的）。
    const el = world.doc.createElement('div');
    const affine = (fixed, base) => {
        Object.defineProperty(el, 'clientWidth', { get: () => 320, configurable: true });
        Object.defineProperty(el, 'scrollWidth', {
            // 右对齐徽章的固定溢出不随字缩；fit 必须排除它。
            get: () => Math.round(fixed + base * (parseInt(el.style.fontSize, 10) || 100) / 100)
                + (el.classList.contains('ck-fitting') ? 0 : 7),
            configurable: true,
        });
    };
    // fixed=60 base=340：100% 宽 400 → 一轮 80% 仍 332 → 乘法精化到
    // 76%（残差循环逐 1% 收净，sw≤avail）。一轮算法在 parent 上会停在
    // 80% 溢出，锁住多轮收敛+残差收尾。
    affine(60, 340);
    g.ckFitStrip(el, 55);
    equal(el.style.fontSize, '76%', 'successive rounds refine past the first estimate');
    // 重跑从自然尺寸重新算（fontSize 先清空）。
    affine(60, 340);
    g.ckFitStrip(el, 55);
    equal(el.style.fontSize, '76%', 'fit is recomputed from scratch each render');
    // 极端溢出：钳在下限，不做蚂蚁字（放不下交还滚动兜底）。
    affine(200, 700);
    g.ckFitStrip(el, 55);
    equal(el.style.fontSize, '55%', 'extreme overflow clamps at the floor, not ant text');
    // 刚好放得下：保持自然字号。
    affine(100, 200);
    g.ckFitStrip(el, 55);
    equal(el.style.fontSize, '', 'fitting rows keep the natural size');
    // 右对齐的末键徽章多出 7px，不能让它参与键帽缩放测量。
    Object.defineProperty(el, 'scrollWidth', {
        get: () => el.classList.contains('ck-fitting') ? 320 : 327,
        configurable: true,
    });
    g.ckFitStrip(el, 55);
    equal(el.style.fontSize, '', 'delete badge overflow does not shrink a fitting row');
    equal(el.classList.contains('ck-fitting'), false, 'badges return after measurement');
    // 渲染路径冒烟：行 strip 挂了 nowrap 类（定制即预览合并视图）。
    const strip = world.doc.querySelector('#ckRowList .ck-row-strip');
    equal(strip !== null, true, 'row strip carries the no-wrap scaling class');
    strip.style.fontSize = '72%';
    g.ckRenderRows(true);
    equal(world.doc.querySelector('#ckRowList .ck-row-strip').style.fontSize, '72%',
        'drag reorder preserves the fitted row size without measuring again');
});

test('custom key editor: open presets are a dropdown with full labels (2026-10-04)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    g.ckOpenNew(2);
    const tInput = g.document.getElementById('ckT');
    const modeSel = world.doc.getElementById('ckMode');
    modeSel.value = 'open';
    fire(modeSel, 'change');
    const sel = g.document.getElementById('ckOpenPreset');
    assert(sel, 'preset dropdown rendered');
    const labels = [...sel.querySelectorAll('option')].map(o => o.textContent);
    equal(labels.includes('支付宝扫一扫'), true, 'dropdown shows the full label');
    equal(labels[0], '选择常用应用…', 'placeholder option first');
    // 预设按钮不再有（挤）；选「支付宝扫一扫」→ URI 与短键面预填。
    equal(world.doc.querySelectorAll('#ckActionHolder .ck-seg-btn').length, 0,
        'preset buttons replaced by the dropdown');
    sel.value = 'alipays://platformapi/startapp?saId=10000007';
    fire(sel, 'change');
    equal(g.document.getElementById('ckOpenUri').value,
        'alipays://platformapi/startapp?saId=10000007', 'picking fills the URI field');
    equal(g.document.getElementById('ckT').value, '扫一扫', 'keycap prefilled with the short name');
    g.document.getElementById('ckApply').click();
    world.$('ckSave').click();
    const saved = world.lastCall('saveCustom').args[0];
    assert(saved.includes('[open:alipays://platformapi/startapp?saId=10000007]'),
        'preset round-trips into the saved tap');
});

test('hot-update card: 检查更新/下载安装/恢复内置 pass the field values', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, update: { ...BASE_STATE.update, source: 'http://s/meta.json', url: 'http://s/kb.zip' } });
    equal(world.$('updateSource').value, 'http://s/meta.json', 'source field filled from state');
    world.$('btnCheckUpdate').click();
    equal(world.lastCall('checkUpdate').args, ['http://s/meta.json', world.token], 'checkUpdate args');
    world.$('btnInstallZip').click();
    equal(world.lastCall('installZip').args, ['http://s/kb.zip', world.token], 'installZip args');
    world.$('btnImportZip').click();
    equal(world.lastCall('openKeyboardDocument').args, [world.token], 'local ZIP picker args');
    world.$('btnRestore').click();
    equal(world.lastCall('restoreBuiltInKeyboard').args, [world.token], 'restore token');
});

test('update source status and daily auto-check toggle use the native bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, update: {
        ...BASE_STATE.update, source: 'https://github.com/feelime/feelime',
        sourceMode: 'default', autoCheck: false,
    } });
    assert(world.$('updateStatus').textContent.includes('官方默认源'), 'default source status');
    world.$('autoUpdateCheck').checked = true;
    const change = world.$('autoUpdateCheck').listeners.find(listener => listener.type === 'change');
    assert(change, 'auto-check toggle listener');
    change.handler({ target: world.$('autoUpdateCheck') });
    equal(world.lastCall('setAutoUpdateCheck').args, [true, world.token], 'auto-check toggle');
});

test('diagnostics toggle records via bridge; copy button exports', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, diagnosticsOn: false });
    equal(world.$('diagnosticsOn').checked, false, 'diagnostics off from state');
    const box = world.$('diagnosticsOn');
    const change = box.listeners.find(listener => listener.type === 'change');
    assert(change, '#diagnosticsOn has a change listener');
    box.checked = true;
    change.handler({ target: box });
    equal(world.lastCall('setDiagnostics').args, [true, world.token], 'setDiagnostics + token');
    assert(world.$('diagNote').textContent.length > 0, 'note tells the user recording started');
    // 导出按钮：开关打开 → exportDiagnostics；未打开 → 只提示不导出。
    world.push({ ...BASE_STATE, diagnosticsOn: true });
    world.$('btnExportDiagnostics').click();
    equal(world.lastCall('exportDiagnostics').args, [world.token], 'export button exports');
    world.push({ ...BASE_STATE, diagnosticsOn: false });
    world.$('btnExportDiagnostics').click();
    equal(world.native.of('exportDiagnostics').length, 1,
        'export is gated on the toggle (no second export)');
});

test('one-handed pad select mirrors state and routes setOneHandPad', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, oneHand: 1, oneHandPad: 25 });
    equal(world.$('oneHandPad').value, '25', 'select mirrors the hello state');
    world.native.calls.length = 0;
    const sel = world.$('oneHandPad');
    const change = sel.listeners.filter(l => l.type === 'change');
    assert(change.length >= 1, '#oneHandPad has a change listener');
    change[0].handler({ target: { value: '35' } });
    equal(world.lastCall('setOneHandPad').args, [35, world.token],
        'change routes the pad tier with token');
});

test('custom key editor: tap parse/build round-trips (#39-12)', () => {
    const world = new SettingsWorld();
    const g = world.sandbox;
    // 反猜型别：单键/组合/文本/宏。
    equal(g.ckTapParse('[esc]').mode, 'single', '[esc] -> single');
    equal(g.ckTapParse('[esc]').single, 'esc', 'single key name');
    const combo = g.ckTapParse('[ctrl+s]');
    equal(combo.mode, 'combo', '[ctrl+s] -> combo');
    equal(combo.comboKey, 's', 'combo key');
    equal([...combo.mods].join(','), 'ctrl', 'combo mods');
    equal(g.ckTapParse('me@example.com').mode, 'text', 'plain text -> text');
    equal(g.ckTapParse('[esc]ggVGD').mode, 'advanced', 'macro -> advanced');
    // [open:URI] 反猜为 open 型，且 URI 大小写保留（lowercase 之前识别）。
    const open = g.ckTapParse('[open:https://X.COM/Search]');
    equal(open.mode, 'open', '[open:..] -> open');
    equal(open.open, 'https://X.COM/Search', 'uri keeps its case');
    equal(g.ckTapFromDraft({ mode: 'open', open: 'doubao://chat' }),
        '[open:doubao://chat]', 'open build');
    equal(g.ckTapFromDraft({ mode: 'open', open: '  ' }), '', 'blank uri builds empty tap');
    // 构造：四型生成 tap 串。
    equal(g.ckTapFromDraft({ mode: 'text', text: ':w' }), ':w', 'text build');
    equal(g.ckTapFromDraft({ mode: 'single', single: 'f5' }), '[f5]', 'single build');
    equal(g.ckTapFromDraft({ mode: 'combo', comboKey: 's', mods: new Set(['ctrl']) }),
        '[ctrl+s]', 'combo build');
    equal(g.ckTapFromDraft({ mode: 'advanced', dsl: '[esc]ggVGD' }), '[esc]ggVGD',
        'advanced build');
});

test('custom key editor: new key -> apply -> save rides the saveCustom bridge (#39-12)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    g.ckEnter();
    // 行 chips 从 textarea 载入（定制即预览：合并视图就是唯一呈现）。
    equal(g.document.getElementById('ckRowList').textContent.includes('A'), true,
        'existing key rendered as chip');
    // 新建一颗组合键：走表单控件的 listener 链（ckDraft 是 let，不进
    // vm 全局——只能从 UI 路径驱动，这本身也断言了接线）。
    g.ckOpenNew(1);
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const tInput = g.document.getElementById('ckT');
    tInput.value = '存'; fire(tInput, 'input');
    // 类型是下拉（#50 三轮：九项排不开一字排开），色板仍是 segmented。
    const modeSel = world.doc.getElementById('ckMode');
    modeSel.value = 'combo';
    fire(modeSel, 'change');
    const keySel = g.document.getElementById('ckKey');
    keySel.value = 's'; fire(keySel, 'change');
    // 颜色：切「自定义」展开 hue 滑块，设 120。
    const customBtn = [...world.doc.querySelectorAll('#ckEditBody .ck-seg-btn')]
        .find(el => el.textContent === '自定义');
    fire(customBtn, 'click');
    const hueInput = g.document.querySelector('.ck-hue input');
    assert(hueInput, 'hue slider appears only after picking custom');
    hueInput.value = '120';
    hueInput.listeners.find(l => l.type === 'input').handler();
    // popup 开着（apply 前可见），确定后关闭。
    equal(g.document.getElementById('ckModal').hidden, false, 'popup open while editing');
    fire(g.document.getElementById('ckApply'), 'click');
    equal(g.document.getElementById('ckModal').hidden, true, 'popup closes on apply');
    // 脏态：保存条高亮 + 提示可见（用户验收：改完没保存必须看得见）。
    equal(g.document.getElementById('ckSave').classList.contains('ck-save-dirty'),
        true, 'save bar shows the dirty state');
    equal(g.document.getElementById('ckDirtyHint').hidden, false, 'dirty hint visible');
    // 保存走 saveCustom 桥，payload 携带新键。
    world.native.calls.length = 0;
    g.document.getElementById('ckSave').listeners
        .find(l => l.type === 'click').handler();
    const save = world.lastCall('saveCustom');
    const rows = JSON.parse(save.args[0]).rows;
    equal(rows[1][0].t, '存', 'new key saved on row 2');
    equal(rows[1][0].tap, '[ctrl+s]', 'combo tap serialized');
    equal(rows[1][0].color, 'h120s65', 'custom hue+sat serialized');
});

test('custom key editor: unsaved changes gate page navigation (#39-12)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'A' }], [], []],
    });
    // 先真切进定制按键页（拦截看的是 currentPage，直调 ckEnter 不切页）。
    world.FeelimeSettings().showPage('customkeys');
    equal(world.doc.querySelector('[data-page="customkeys"]').hidden, false,
        'entered the customkeys page');
    // 弄脏：走脏态接口（快捷库卡已并入「＋」popup 的常用区）。
    g.ckMarkDirty(true);
    equal(g.document.getElementById('ckSave').classList.contains('ck-save-dirty'),
        true, 'marking dirty lights the save bar');
    // 脏态离开：被拦下弹页内确认，页面没切。
    world.FeelimeSettings().showPage('home');
    equal(g.document.getElementById('ckLeaveModal').hidden, false, 'leave confirm pops');
    equal(world.doc.querySelector('[data-page="customkeys"]').hidden, false,
        'still on the customkeys page');
    // 「留下」= 关确认、停留、脏态保留。
    g.document.getElementById('ckLeaveStay').listeners
        .find(l => l.type === 'click').handler();
    equal(g.document.getElementById('ckLeaveModal').hidden, true, 'stay closes confirm');
    equal(g.document.getElementById('ckSave').classList.contains('ck-save-dirty'),
        true, 'dirty state kept after staying');
    // 再离开走「丢弃」= 真切走且脏态清。
    world.FeelimeSettings().showPage('home');
    g.document.getElementById('ckLeaveGo').listeners
        .find(l => l.type === 'click').handler();
    equal(world.doc.querySelector('[data-page="home"]').hidden, false, 'leave-go navigates');
    equal(g.document.getElementById('ckSave').classList.contains('ck-save-dirty'),
        false, 'dirty cleared after discarding');
    // 干净态离开不弹确认。
    world.FeelimeSettings().showPage('customkeys');
    world.FeelimeSettings().showPage('home');
    equal(g.document.getElementById('ckLeaveModal').hidden, true, 'clean leave has no confirm');
});

test('custom key editor: move mode (×/drag) + popup slimmed (#39-12)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    g.document.getElementById('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: 'A', tap: 'a' }, { t: 'B', tap: 'b' }], [{ t: 'C', tap: 'c' }], []],
    });
    g.ckEnter();
    // popup 瘦身：无删除按钮、无移行控件（移动/删除全走长按模式）。
    g.ckOpenChip(0, 0);
    equal(g.document.getElementById('ckDelete'), null, 'popup has no delete button');
    equal(g.document.getElementById('ckEditBody').textContent.includes('移到'), false,
        'popup has no move-to-row control');
    g.document.getElementById('ckModalCancel').listeners.find(l => l.type === 'click').handler();
    // 可移动模式：× 徽章 + × 删除 + dirty。
    const chipA = () => [...world.doc.querySelectorAll('#ckRowList .ck-chip')]
        .find(e => e.textContent.replace('×','') === 'A');
    const heldChip = chipA();
    heldChip.listeners.find(l => l.type === 'touchstart').handler({
        touches: [{ clientX: 10, clientY: 10 }],
    });
    g.ckEnterEditMode(heldChip);
    equal(heldChip.listeners.filter(l => l.type === 'touchmove').length, 2,
        'drag listens on the original touch target across edit-mode rendering');
    equal(g.document.getElementById('ckEditBar').hidden, false, 'edit bar visible');
    const x = (chipA().children || []).find(c => c.className === 'ck-x')
        || [...world.doc.querySelectorAll('#ckRowList .ck-x')][0];
    x.listeners.find(l => l.type === 'click').handler({ stopPropagation() {} });
    // 二次确认（2026-10-04）：× 只弹框，确认才删。
    equal(g.document.getElementById('ckDelModal').hidden, false, 'delete confirmation opens');
    g.document.getElementById('ckDelGo').listeners.find(l => l.type === 'click').handler();
    const rowTexts = [...world.doc.querySelectorAll('#ckRowList .ck-chips[data-ck-row]')]
        .map(st => [...st.children].filter(e => e.classList.contains('ck-chip')
            && !e.classList.contains('ck-add-chip'))
            .map(e => e.textContent.replace('×', '')).join(','));
    equal(rowTexts[0], 'B', '× removes the key (row 1 now B only)');
    equal(g.document.getElementById('ckSave').classList.contains('ck-save-dirty'), true,
        'removal marks dirty');
    g.ckExitEditMode();
    equal(g.document.getElementById('ckEditBar').hidden, true, 'done hides the bar');
    g.ckEndDragSession();
    equal(heldChip.listeners.filter(l => l.type === 'touchmove').length, 1,
        'session cleanup removes the detached target drag listener');
    // 长按链：touchstart 起定时器（不等待，仅验证接线不抛错）+ 位移取消。
    // ＋ 已挪进行头（2026-10-04），行内键从 strip 里取（fake DOM 不支持
    // 双类后代选择器，分两段查）。
    const strip0 = world.doc.querySelector('#ckRowList .ck-row-strip');
    const chip = strip0 && [...strip0.querySelectorAll('.ck-chip')][0];
    const ts = chip.listeners.find(l => l.type === 'touchstart');
    ts.handler({ touches: [{ clientX: 10, clientY: 10 }] });
    chip.listeners.find(l => l.type === 'touchmove')
        .handler({ touches: [{ clientX: 60, clientY: 10 }] });
    chip.listeners.find(l => l.type === 'touchend').handler({});
    equal(g.document.getElementById('ckEditBar').hidden, true,
        'a scroll-sized move cancels the hold (no edit mode)');
    ts.handler({ touches: [{ clientX: 10, clientY: 10 }] });
    g.ckEnterEditMode(chip);
    assert(world.doc.querySelector('#ckRowList .ck-row-strip').children[0] === chip,
        'entering edit mode retains the original touch target');
    g.ckRenderRows(true);
    assert(world.doc.querySelector('#ckRowList .ck-row-strip').children[0] === chip,
        'live reorder retains the original touch target');
    g.ckEndDragSession();
    // 编辑态再按一颗键 = 按下即拖（2026-10-04 用户操作模型：进编辑态
    // 后往往已松手，再按想拖——此前 touchstart 对编辑态直接短路）。
    // 断言必须设防（review P1）：先收掉进编辑态自动武装的会话清基线，
    // 且 chipB 要在重渲后重新取（旧引用已脱离文档）。
    g.ckEnterEditMode(chip);
    equal(g.document.body.classList.contains('ck-editing'), true,
        'edit mode claims the gesture (touch-action none via body class)');
    g.ckEndDragSession();
    const stripNow = world.doc.querySelector('#ckRowList .ck-row-strip');
    const chipB = [...stripNow.querySelectorAll('.ck-chip')][0];
    chipB.listeners.find(l => l.type === 'touchstart')
        .handler({ touches: [{ clientX: 120, clientY: 300 }], target: chipB });
    assert(chipB.classList.contains('ck-dragging'), 'pressing a key in edit mode starts a drag');
    assert(world.doc.querySelectorAll('.ck-ghost').length, 1, 'drag ghost armed');
    equal(chipB.listeners.filter(l => l.type === 'touchmove').length, 2,
        'drag touchmove listener bound on the press target');
    // 多指二按让位（review P2）：第一拖动未松手时第二指按下另一颗键，
    // 旧 ghost 必须被收掉（恒 1），松手后归零。
    const chipC = [...world.doc.querySelector('#ckRowList .ck-row-strip').querySelectorAll('.ck-chip')][1]
        || chipB;
    chipC.listeners.find(l => l.type === 'touchstart')
        .handler({ touches: [{ clientX: 130, clientY: 320 }], target: chipC });
    equal(world.doc.querySelectorAll('.ck-ghost').length, 1, 'second press yields, no orphan ghost');
    g.ckEndDragSession();
    equal(world.doc.querySelectorAll('.ck-ghost').length, 0, 'release clears the ghost');
    // × 徽章上的按下是删除意图：不起拖。
    const xSpan = chipC.querySelector('.ck-x') || world.doc.querySelector('#ckRowList .ck-x');
    if (xSpan) {
        chipC.listeners.find(l => l.type === 'touchstart')
            .handler({ touches: [{ clientX: 130, clientY: 320 }], target: xSpan });
        equal(world.doc.querySelectorAll('.ck-ghost').length, 0, 'press on the × badge never drags');
    }
    g.ckExitEditMode();
});

test('navigation: home starts as the only visible page; showPage swaps and reports', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.native.calls.length = 0;

    const hiddenMap = () => Object.fromEntries(
        [...world.doc.querySelectorAll('[data-page]')].map(p => [p.dataset.page, p.hidden]));
    equal(hiddenMap(), {
        home: false, appearance: true, skin: true, input: true, pairs: true, fuzzy: true, landscape: true, keyboards: true, kbagent: true, dict: true, domaindicts: true, userwords: true, phrases: true, voice: true, modelsources: true, engine: true, update: true,
        backup: true, about: true, customkeys: true, ckcommon: true, cksymbol: true, ckcategories: true, cklang: true,
        ckt9strip: true, ckstrokestrip: true, ckinkstrip: true, cknumpadstrip: true, licenses: true, test: true,
    }, 'initial: home visible, sub-pages hidden');

    world.FeelimeSettings().showPage('voice');
    equal(hiddenMap(), {
        home: true, appearance: true, skin: true, input: true, pairs: true, fuzzy: true, landscape: true, keyboards: true, kbagent: true, dict: true, domaindicts: true, userwords: true, phrases: true, voice: false, modelsources: true, engine: true, update: true,
        backup: true, about: true, customkeys: true, ckcommon: true, cksymbol: true, ckcategories: true, cklang: true,
        ckt9strip: true, ckstrokestrip: true, ckinkstrip: true, cknumpadstrip: true, licenses: true, test: true,
    }, 'voice page visible, everything else hidden');
    equal(world.lastCall('reportPage').args, ['voice', 'home', world.token], 'reportPage(page, parent) on sub-page');

    world.FeelimeSettings().showPage('home');
    equal(hiddenMap().home, false, 'home visible again');
    equal(world.lastCall('reportPage').args, ['home', 'home', world.token], 'reportPage(home) on home');

    // #39-12 守门：DOM 里每个 .page 都必须能被 showPage 切到——
    // PAGES 白名单漏登新页时入口点了没反应（真机实录），这里全量枚举。
    [...world.doc.querySelectorAll('[data-page]')].forEach(node => {
        const name = node.dataset.page;
        world.FeelimeSettings().showPage(name);
        equal(node.hidden, false, name + ' is switchable via showPage');
    });
    world.FeelimeSettings().showPage('home');

    // 三级页守门（用户实录：自造词/定制按键系统 BACK 落回 home）：
    // showPage 上报的父级必须与该页 ‹ 按钮 data-back 一致，且是合法页名
    // ——壳侧系统 BACK 直接消费这个父级，这里锁死「单一事实源」链路。
    const parents = {};
    [...world.doc.querySelectorAll('[data-page]')].forEach(node => {
        const name = node.dataset.page;
        world.FeelimeSettings().showPage(name);
        parents[name] = world.lastCall('reportPage').args[1];
    });
    world.FeelimeSettings().showPage('home');
    [...world.doc.querySelectorAll('[data-page]')].forEach(node => {
        const btn = node.querySelector('.page-back');
        const declared = btn?.dataset.back || 'home';
        equal(parents[node.dataset.page], declared,
            node.dataset.page + ' reports its ‹ data-back as parent (' + declared + ')');
        assert([...world.doc.querySelectorAll('[data-page]')]
            .some(p => p.dataset.page === declared),
            declared + ' is a real page (parent target exists)');
    });
    equal(parents.userwords, 'dict', 'userwords backs to the dict page');
    equal(parents.domaindicts, 'dict', 'domaindicts backs to the dict page');
    equal(parents.customkeys, 'input', 'customkeys backs to the input page');
    equal(parents.fuzzy, 'input', 'fuzzy backs to the input page');
    equal(parents.keyboards, 'input', 'keyboards backs to the input page');

    // Unknown page names are a no-op (device gates probe with typos).
    world.FeelimeSettings().showPage('nosuch');
    equal(hiddenMap().home, false, 'unknown page leaves the current page alone');
});

test('navigation: home entry buttons open their group; the sub-page back button returns home', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const inputEntry = [...world.doc.querySelectorAll('[data-target]')]
        .find(b => b.dataset.target === 'input');
    inputEntry.click();
    equal(world.doc.querySelector('[data-page="input"]').hidden, false, 'input page open');
    equal(world.doc.querySelector('[data-page="home"]').hidden, true, 'home hidden');
    equal(world.lastCall('reportPage').args, ['input', 'home', world.token], 'entry click reports the page name');

    const back = world.doc.querySelector('[data-page="input"] [data-back]');
    back.click();
    equal(world.doc.querySelector('[data-page="home"]').hidden, false, 'back returns home');
    equal(world.doc.querySelector('[data-page="input"]').hidden, true, 'input page hidden');
    equal(world.lastCall('reportPage').args, ['home', 'home', world.token], 'back reports home');
});

test('Japanese dictionary waits for confirmation and preserves the keyboard toggle', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, japaneseDictionary: 'missing', japaneseSource: 'gitee' });
    const box = world.$('kbMode_japanese');
    assert(box.disabled, 'missing data cannot be selected');
    const button = box.parentElement.parentElement.children[2];
    button.click();
    world.$('kbConfirmCancel').click();
    equal(world.native.of('downloadJapanese').length, 0, 'cancel does not download');
    button.click();
    equal(world.$('transferSourceRow').hidden, false, 'dictionary has its own source picker');
    equal(world.$('transferSource').value, 'auto', 'automatic by default');
    world.$('transferSource').value = 'modelscope';
    world.$('kbConfirmOk').click();
    equal(world.lastCall('downloadJapanese').args, ['modelscope', world.token], 'confirmed download from ModelScope');
    assert(!world.$('transferProgress').hidden && !world.$('kbConfirmModal').hidden, 'progress dialog visible');
    world.FeelimeSettings().onEvent({ type: 'modelProgress', id: 'mozc', percent: 42, doneBytes: 420, totalBytes: 1000 });
    equal(world.$('transferProgressBar').style.width, '42%', 'dictionary progress');
    world.$('transferSource').value = 'github';
    world.$('transferSource').dispatchEvent({ type: 'change' });
    world.$('kbConfirmOk').click();
    equal(world.lastCall('switchDownloadSource').args, ['mozc', 'github', world.token], 'switch without losing the task');
    equal(world.$('transferProgressBar').style.width, '42%', 'switch preserves displayed progress');
    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id: 'mozc', message: '连接中断', partialBytes: 1048576 });
    equal(world.$('kbConfirmOk').textContent, '继续下载', 'resume when partial data exists');
    equal(world.$('transferSource').value, 'auto', 'retry probes again');
    world.$('kbConfirmOk').click();
    equal(world.lastCall('downloadJapanese').args, ['auto', world.token], 'resume with automatic source');
    world.push({ ...BASE_STATE, japaneseDictionary: 'ready' });
    assert(world.$('kbConfirmModal').hidden, 'close after verification');
    assert(!world.$('kbMode_japanese').disabled, 'keyboard enabled after verification');
});

test('TinyASR keeps only its own sources, keeps the selection during progress and resumes after failure', () => {
    const world = new SettingsWorld();
    const id = 'tinyasr-zh';
    world.push({ ...BASE_STATE, asr: { engine: 'tinyasr', tinySource: 'auto' },
        models: [{ id, title: 'TinyASR 中文', state: 'missing', sizeBytes: 2000000,
            sources: ['modelscope', 'huggingface'] }] });
    world.doc.querySelector('.model[data-id="tinyasr-zh"]').querySelector('[data-action="download"]').click();
    const picker = world.$('transferSource');
    equal([...picker.querySelectorAll('option')].map(o => o.value), ['auto', 'modelscope', 'huggingface'], 'per-model sources');
    world.$('kbConfirmOk').click();
    picker.value = 'huggingface';
    picker.dispatchEvent({ type: 'change' });
    world.FeelimeSettings().onEvent({ type: 'modelProgress', id, percent: 25, doneBytes: 500000, totalBytes: 2000000 });
    equal(picker.value, 'huggingface', 'progress does not reset picker');
    world.$('kbConfirmOk').click();
    equal(world.lastCall('switchDownloadSource').args, [id, 'huggingface', world.token], 'switch TinyASR source');
    world.FeelimeSettings().onEvent({ type: 'modelDownloadError', id, partialBytes: 500000, message: '连接中断' });
    equal(world.$('kbConfirmOk').textContent, '继续下载', 'resume from saved bytes');
});

test('input page splits fuzzy and keyboards into third-level pages (2026-09-30 acceptance)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    // fake DOM 不支持 :not([hidden])——遍历比对（同 renderDictBase 口径）。
    const visible = () => [...world.doc.querySelectorAll('[data-page]')]
        .find(p => !p.hidden).dataset.page;

    // 入口在 input 页：点开各自的三级页，内容 id 原样迁入。
    world.FeelimeSettings().showPage('input');
    world.$('btnOpenFuzzy').click();
    equal(visible(), 'fuzzy', 'fuzzy entry opens the fuzzy page');
    assert(world.$('fuzzyBit16'), 'fuzzy switches live on the fuzzy page');
    equal(world.lastCall('reportPage').args, ['fuzzy', 'input', world.token],
        'fuzzy reports input as its parent');
    world.doc.querySelector('[data-page="fuzzy"] [data-back]').click();
    equal(visible(), 'input', 'in-page back returns to input');

    world.$('btnOpenKeyboards').click();
    equal(visible(), 'keyboards', 'keyboards entry opens the keyboards page');
    assert(world.$('kbModeList') && world.$('quickPairA'),
        'keyboard list and quick-pair selects live on the keyboards page');
    equal(world.lastCall('reportPage').args, ['keyboards', 'input', world.token],
        'keyboards reports input as its parent');

    // 快捷设置 tile 深链（openSetupPage → focusSetting）：锚点随卡片
    // 迁入后要直接落到三级页。
    world.FeelimeSettings().showPage('home');
    equal(world.FeelimeSettings().focusSetting('quickPairA'), true,
        'quickPairA anchor still resolves');
    equal(visible(), 'keyboards', 'quickPairA tile lands on the keyboards page');
    world.FeelimeSettings().showPage('home');
    equal(world.FeelimeSettings().focusSetting('menuModesRow'), true,
        'menuModesRow anchor still resolves');
    equal(visible(), 'keyboards', 'menuModesRow tile lands on the keyboards page');
    world.FeelimeSettings().showPage('home');
    equal(world.FeelimeSettings().focusSetting('fuzzyBit16'), true,
        'fuzzy switch anchor resolves');
    equal(visible(), 'fuzzy', 'fuzzy anchors land on the fuzzy page');

    // input 页瘦身：两张内容卡不在 input 页里了，只剩入口卡。
    world.FeelimeSettings().showPage('input');
    const inputPage = world.doc.querySelector('[data-page="input"]');
    assert(inputPage.querySelector('#sec-fuzzy-entry'), 'fuzzy entry card on input');
    assert(inputPage.querySelector('#secKeyboards-entry'), 'keyboards entry card on input');
    equal(inputPage.querySelector('#sec-fuzzy'), null, 'fuzzy card moved out');
    equal(inputPage.querySelector('#secKeyboards'), null, 'keyboards card moved out');
});

test('quick switch policy lives on the keyboards page, defaults fixed (2026-11-05 用户裁定)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const sel = world.$('quickSwitchPolicy');
    assert(sel, 'policy select exists');
    equal(sel.closest('[data-page]').dataset.page, 'keyboards', 'policy select lives on the keyboards page');
    assert(!sel.closest('#sec-hwkb'),
        'policy select no longer sits in the physical-keyboard card');
    equal(sel.value, 'fixed', 'default render is fixed (state without quickSwitchPolicy)');
    world.push({ ...BASE_STATE, quickSwitchPolicy: 'follow' });
    equal(sel.value, 'follow', 'explicit follow renders back');
    // 回写带 token（fire change 沿用 setUiLanguage 的同款调用链）
    sel.value = 'fixed';
    sel.listeners.find(l => l.type === 'change').handler({ target: sel });
    equal(world.lastCall('setQuickSwitchPolicy').args, ['fixed', world.token],
        'change writes setQuickSwitchPolicy(value, token)');
});

test('AI keyboard agent: pick a draft, chat carries interactions and usage', () => {
    const world = new SettingsWorld();
    const rows = [{ id: 'r1', keys: [{ id: 'thanks', label: '谢谢',
        tap: { type: 'text', text: '谢谢' } }] }];
    world.native.agentProvider = JSON.stringify({
        id: 'demo-provider', name: 'Demo provider',
        baseUrl: 'http://api.example.com/v1',
        endpoint: 'http://api.example.com/v1/chat/completions',
        model: 'demo-model', models: ['demo-model', 'demo-2'],
        contextSize: 8192, maxOutput: 1024, hasKey: true,
        credentialState: 'usable',
    });
    world.native.agentDraftList = JSON.stringify([{
        draftId: 'draft-1', name: { zh: '随手谢', en: 'Thanks' },
        rev: 3, exportVersion: 3, updatedAt: 0, installed: null,
        sourceKind: 'blank', packageId: 'org.feelime.custom.demo',
    }]);
    world.native.agentDraft = JSON.stringify({
        draft: {
            draftId: 'draft-1', rev: 3,
            name: { zh: '随手谢', en: 'Thanks' },
            short: { zh: '谢', en: 'TY' },
            versionCode: 1, packageId: 'org.feelime.custom.demo',
            layout: { formatVersion: 2, rows },
        },
        session: {
            sessionId: 's-1', draftId: 'draft-1', summary: '', compacted: 0,
            totals: { turns: 1, input: 120, output: 30, reportedCalls: 1, missingCalls: 0 },
            messages: [{ role: 'user', text: '先做一个谢谢键' },
                { role: 'assistant', text: '已加好' }],
        },
        installed: null,
    });
    let mounted = null;
    world.sandbox.FeelimeDirectLayout = {
        mount(root, gotRows, opts, sink) {
            mounted = { rows: gotRows, opts, sink };
            const box = world.doc.createElement('div');
            box.className = 'd2-root';
            root.append(box);
            return { destroy() {} };
        },
    };
    world.$('kbAgentOpen').click();
    assert(world.$('kbAgentDraftList').textContent.includes('随手谢'),
        'draft list renders before a keyboard is chosen');
    equal(world.$('kbAgentChatView').hidden, true, 'chat stays hidden until a draft is chosen');

    world.$('kbAgentDraftList').querySelector('.agent-draft-main').click();
    equal(world.lastCall('openKeyboardDraftById').args[0], 'draft-1', 'opens the chosen draft');
    equal(world.$('agentBaseUrl').value, 'http://api.example.com/v1', 'provider URL filled');
    equal(world.$('agentModel').value, 'demo-model', 'active model filled');
    equal(world.$('kbAgentChatView').hidden, false, 'chat view shown');
    assert(mounted && mounted.rows.length === 1, 'preview mounted from the draft');
    assert(world.$('kbAgentLog').textContent.includes('先做一个谢谢键'),
        'persisted session history renders after reopening');
    equal(world.$('kbAgentRev').textContent, 'v3', 'revision label');
    assert(!world.doc.getElementById('kbAgentStats'),
        'cumulative usage text is gone from the composer');
    equal(world.$('kbAgentModelSelectButton').textContent.trim().replace(/\s+/g, ''), '模型▾',
        'model button shows a fixed label instead of the model name');
    const actionRow = [...world.$('kbAgentSend').parentElement.querySelectorAll('button')]
        .map(b => b.id).filter(Boolean);
    assert(actionRow.join(',') ===
        'kbAgentInstall,kbAgentExport,kbAgentModelSelectButton,kbAgentPreviewJump,kbAgentSend,kbAgentCancel',
        'composer keeps one row of install/export/model/preview/send');

    // 预览手势结算：适配器写入试打框并留下可反馈的记录。
    mounted.opts.onRecord({ keyId: 'thanks', gesture: 'tap', status: 'applied',
        effect: { inserted: '谢谢', deletedCount: 0 } });
    assert(world.$('kbAgentInteractions').textContent.includes('thanks'),
        'interaction line rendered');

    world.$('kbAgentInput').value = '把谢谢的上滑改成谢啦';
    world.$('kbAgentSend').click();
    assert(!world.$('kbConfirmModal').hidden, 'first send asks for confirmation');
    const disclosure = world.$('kbConfirmMessage').textContent;
    for (const item of ['Demo provider', 'http://api.example.com/v1/chat/completions', '键盘草稿',
        '会话上下文', '32', 'API Key', 'TLS']) assert(disclosure.includes(item), 'disclosure includes ' + item);
    equal(world.native.calls.filter(c => c.method === 'sendKeyboardAgentTurn').length, 0, 'no request before confirmation');
    world.$('kbConfirmCancel').click();
    equal(world.$('kbAgentInput').value, '把谢谢的上滑改成谢啦', 'cancel preserves prompt');
    equal(world.native.calls.filter(c => c.method === 'sendKeyboardAgentTurn').length, 0, 'cancel sends nothing');
    world.$('kbAgentSend').click();
    world.$('kbConfirmOk').click();
    const sent = world.lastCall('sendKeyboardAgentTurn');
    equal(sent.args[1], world.token, 'send carries the page token');
    const payload = JSON.parse(sent.args[0]);
    equal(payload.text, '把谢谢的上滑改成谢啦', 'user text sent');
    equal(payload.draftId, 'draft-1', 'send is bound to the chosen draft');
    equal(payload.baseRev, 3, 'send carries the draft revision');
    equal(payload.sessionId, 's-1', 'send carries the session id');
    equal(payload.model, 'demo-model', 'send carries the selected model');
    equal(payload.providerId, 'demo-provider', 'send is pinned to the shown provider');
    equal(payload.endpoint, 'http://api.example.com/v1/chat/completions', 'send is pinned to the confirmed address');
    equal(payload.transferConfirmed, true, 'positive consent reaches the native bridge');
    equal(payload.interactions.length, 1, 'preview interaction attached');
    equal(payload.interactions[0].keyId, 'thanks', 'interaction key id');
    equal(payload.history, undefined, 'history comes from the native session, not the page');
    equal(world.$('kbAgentCancel').hidden, false, 'stop becomes available');
    assert(!world.$('kbAgentInteractions').textContent.includes('thanks'),
        'sent records clear from the pending list');

    world.FeelimeSettings().onEvent({
        type: 'keyboardAgentProgress', requestId: payload.requestId, draftId: 'draft-1',
        event: { phase: 'tool', name: 'apply_ops', ok: true },
    });
    assert(world.$('kbAgentToolStatus').textContent.includes('修改按键'),
        'tool phase is visible while the turn runs');

    world.FeelimeSettings().onEvent({
        type: 'keyboardAgentReply', requestId: payload.requestId, draftId: 'draft-1',
        reply: '已改好', applied: 1, durationMs: 3400,
        usage: { input: 1200, output: 96, reportedCalls: 1, missingCalls: 0 },
        tools: [{ name: 'apply_ops', ok: true }],
        draft: { draftId: 'draft-1', rev: 4, name: { zh: '随手谢', en: 'Thanks' },
            short: { zh: '谢', en: 'TY' }, versionCode: 1,
            packageId: 'org.feelime.custom.demo', layout: { formatVersion: 2, rows } },
        session: { sessionId: 's-1', draftId: 'draft-1', summary: '', compacted: 0,
            totals: { turns: 2, input: 1320, output: 126, reportedCalls: 2, missingCalls: 0 },
            messages: [{ role: 'user', text: '先做一个谢谢键' },
                { role: 'assistant', text: '已加好' },
                { role: 'user', text: '把谢谢的上滑改成谢啦' },
                { role: 'assistant', text: '已改好', durationMs: 3400, toolCount: 1,
                    usage: { input: 1200, output: 96,
                        reportedCalls: 1, missingCalls: 0 } }] },
        installed: null,
    });
    equal(world.$('kbAgentCancel').hidden, true, 'send re-enabled after reply');
    equal(world.$('kbAgentRev').textContent, 'v4', 'preview follows the new revision');
    assert(world.$('kbAgentLog').textContent.includes('已改好'), 'assistant reply rendered');
    assert(world.$('kbAgentLog').textContent.includes('3.4 秒'), 'turn duration rendered');
    assert(world.$('kbAgentLog').textContent.includes('工具调用 1 次'), 'tool count rendered');
    assert(world.$('kbAgentLog').textContent.includes('1.2k'), 'turn usage rendered');
    assert(world.$('kbAgentNote').textContent.includes('1'), 'applied count note');

    // 另一块键盘的迟到回执不能覆盖当前预览。
    world.FeelimeSettings().onEvent({
        type: 'keyboardAgentReply', requestId: 'other', draftId: 'draft-2',
        reply: '别处', applied: 9,
        draft: { draftId: 'draft-2', rev: 9, name: { zh: '别的', en: 'Other' },
            short: { zh: '别', en: 'O' }, versionCode: 1,
            layout: { formatVersion: 2, rows } },
    });
    equal(world.$('kbAgentRev').textContent, 'v4', 'another draft never overwrites the preview');

    world.native.agentProvider = JSON.stringify({
        ...JSON.parse(world.native.agentProvider),
        baseUrl: 'https://other.example.com/v1',
        endpoint: 'https://other.example.com/v1/chat/completions',
    });
    world.FeelimeSettings().onEvent({ type: 'agentProviderSaved', ok: true });
    world.$('kbAgentInput').value = '再加一键';
    world.$('kbAgentSend').click();
    assert(!world.$('kbConfirmModal').hidden, 'new endpoint needs its own confirmation');
    assert(world.$('kbConfirmMessage').textContent.includes('https://other.example.com'), 'displays the new destination');
    equal(world.native.calls.filter(c => c.method === 'sendKeyboardAgentTurn').length, 1, 'no turn sent to unconfirmed endpoint');
});

test('AI keyboard agent: provider presets, save/clear/test, template creation, rename', () => {
    const world = new SettingsWorld();
    world.native.agentProvider = JSON.stringify({
        baseUrl: '', endpoint: '', model: '', models: [],
        contextSize: 8192, maxOutput: 1024, hasKey: false,
        credentialState: 'missing',
    });
    world.native.agentDraftList = '[]';
    world.native.agentTemplate = JSON.stringify({
        kind: 't9',
        layout: { formatVersion: 1, rows: [
            { keys: ['abc', 'def', 'ghi'] },
            { keys: ['jkl', 'mno', 'pqrs'] },
            { keys: ['tuv', 'wxyz'] },
        ] },
    });
    world.$('kbAgentOpen').click();
    assert(world.$('kbAgentDraftList').textContent.includes('还没有自定义键盘'),
        'empty state explains how to start');
    world.$('agentTabProvider').click();
    equal(world.$('agentPanelProvider').hidden, false, 'provider tab visible');

    // 用的是自绘下拉，不走原生 select：点按钮再点选项。
    world.$('agentPresetButton').click();
    const deepseek = [...world.$('agentPresetMenu').querySelectorAll('.agent-menu-item')]
        .find(node => node.textContent === 'DeepSeek');
    assert(deepseek, 'preset menu lists DeepSeek');
    deepseek.click();
    equal(world.$('agentBaseUrl').value, 'https://api.deepseek.com', 'preset fills the base URL');
    equal(world.$('agentProviderName').value, 'deepseek',
        'preset name defaults to its identifier');
    equal(Number(world.$('agentContext').value), 262144, 'preset supplies the default context');
    equal(Number(world.$('agentMaxOutput').value), 128000, 'preset supplies the default output cap');

    // 完整往返：模板 → 自定义 → 改地址 → 模板，不能按旧地址把选项抢回。
    world.$('agentPresetButton').click();
    world.$('agentPresetMenu').querySelectorAll('.agent-menu-item')[0].click();
    equal(world.$('agentPresetLabel').textContent, '自定义', 'custom selection updates the visible label');
    world.$('agentBaseUrl').listeners.filter(l => l.type === 'input')
        .forEach(l => l.handler({ target: world.$('agentBaseUrl'), type: 'input' }));
    equal(world.$('agentPresetLabel').textContent, '自定义', 'custom survives an address refresh');
    world.$('agentProviderName').value = 'local';
    world.$('agentBaseUrl').value = 'http://localhost:18080/v1';
    world.$('agentApiKey').value = 'local-test-key';
    world.$('agentApiKey').listeners.filter(l => l.type === 'input')
        .forEach(l => l.handler({ target: world.$('agentApiKey'), type: 'input' }));
    world.$('agentProviderSave').click();
    const custom = JSON.parse(world.lastCall('saveAgentProvider').args[0]);
    equal(custom.baseUrl, 'http://localhost:18080/v1', 'custom HTTP address reaches native save');
    equal(custom.keyOrigin, 'http://localhost:18080', 'HTTP key binding preserves the port');
    equal(custom.contextSize, 262144, 'new context survives saving');
    equal(custom.maxOutput, 128000, 'new output cap survives saving');
    world.$('agentProviderTest').click();
    equal(JSON.parse(world.lastCall('testAgentProvider').args[0]).maxOutput, 128000,
        'connection test uses the same default output cap');
    world.$('agentPresetButton').click();
    [...world.$('agentPresetMenu').querySelectorAll('.agent-menu-item')]
        .find(node => node.textContent === 'DeepSeek').click();
    equal(world.$('agentPresetLabel').textContent, 'DeepSeek', 'preset can be selected again');

    equal(world.$('agentModel').value, 'deepseek-flash', 'DeepSeek preset defaults to Flash');
    world.$('agentContext').value = '8192';
    world.$('agentMaxOutput').value = '1024';
    world.$('agentApiKey').value = 'sk-secret';
    // 真实页面靠 input 事件绑定「输入时的 origin」；直接赋值不会触发，
    // 补发事件才走用户实际路径。
    world.$('agentApiKey').listeners
        .filter(l => l.type === 'input')
        .forEach(l => l.handler({ target: world.$('agentApiKey'), type: 'input' }));
    world.$('agentProviderSave').click();
    const saved = JSON.parse(world.lastCall('saveAgentProvider').args[0]);
    equal(saved.keyMode, 'replace', 'typed key replaces the stored one');
    equal(saved.apiKey, 'sk-secret', 'key travels only to native save');
    equal(saved.keyOrigin, 'https://api.deepseek.com:443',
        'key carries the origin it was typed under');
    equal(saved.name, 'deepseek', 'save carries the provider name');
    equal(saved.id, '', 'new provider starts without an id');
    equal(saved.models.includes('deepseek-flash'), true, 'model list is saved');

    world.$('agentProviderTest').click();
    const tested = JSON.parse(world.lastCall('testAgentProvider').args[0]);
    equal(tested.model, 'deepseek-flash', 'test uses the form model');
    equal(tested.keyMode, 'replace', 'test uses the typed key');
    world.FeelimeSettings().onEvent({
        type: 'agentProviderTested', requestId: tested.requestId, ok: true,
        model: 'deepseek-flash', latencyMs: 620,
    });
    assert(world.$('agentProviderStatus').textContent.includes('可响应'),
        'test result is visible');

    world.$('agentKeyClear').click();
    equal(world.$('kbConfirmModal').hidden, false, 'clear key asks for confirmation');
    world.$('kbConfirmOk').click();
    equal(JSON.parse(world.lastCall('saveAgentProvider').args[0]).keyMode, 'clear',
        'clear button sends the clear mode');

    world.$('agentTabChat').click();
    world.$('kbAgentNew').click();
    world.$('kbAgentCategories').querySelector('[data-mode="pinyin"]').click();
    world.$('kbAgentTemplates').querySelector('[data-kind="t9"]').click();
    assert(world.lastCall('getKeyboardTemplate').args[0] === 't9',
        'template preview asks native for the real layout');
    const t9Keys = [...world.$('kbAgentTemplatePreview')
        .querySelectorAll('.agent-t9-face .agent-engine-key')];
    equal(t9Keys.length, 9, 'T9 preview renders the nine-key grid');
    equal(t9Keys.map(k => k.querySelector('.agent-engine-alt').textContent).join(','),
        '1,2,3,4,5,6,7,8,9', 'digits sit above the letter groups');
    equal(t9Keys[1].querySelector('.agent-engine-group').textContent, 'ABC',
        'letter group matches the installed T9 face');
    world.$('kbAgentNewName').value = '我的九宫格';
    world.native.agentCreated = JSON.stringify({
        draft: { draftId: 'draft-9', rev: 1, name: { zh: '我的九宫格', en: '我的九宫格' },
            short: { zh: '我的', en: '我的' }, versionCode: 1,
            packageId: 'org.feelime.custom.nine',
            layout: { formatVersion: 2, rows: [{ id: 'r1', keys: [
                { id: 'k1', label: '1', tap: { type: 'text', text: '1' } },
            ] }] } },
        session: { sessionId: 's-9', draftId: 'draft-9', summary: '', compacted: 0,
            totals: { turns: 0, input: 0, output: 0, reportedCalls: 0, missingCalls: 0 },
            messages: [] },
        installed: null,
    });
    world.$('kbAgentCreateGo').click();
    const created = JSON.parse(world.lastCall('createKeyboardDraft').args[0]);
    equal(created.kind, 't9', 'create sends the selected template');
    equal(created.name, '我的九宫格', 'create sends the typed name');
    equal(world.$('kbAgentChatView').hidden, false, 'new keyboard opens the chat view');
    equal(world.$('kbAgentKbName').textContent, '我的九宫格', 'new name is shown');
    equal(world.$('kbAgentShortBadge').textContent, '我的', 'short badge shows the short label');
    equal(world.$('kbAgentRevBadge').textContent, 'v1', 'revision badge is rendered on the same line');
    equal(world.$('kbAgentInstallBadge').textContent, '未安装', 'install state is visible in the header');
    equal(world.$('kbAgentSwitch').textContent.trim(), '返回', 'header starts with a back button');
    const actions = [...world.$('kbAgentSend').parentElement.querySelectorAll('button')];
    const order = actions.map(b => b.id);
    assert(order.indexOf('kbAgentModelSelectButton') > order.indexOf('kbAgentExport') &&
        order.indexOf('kbAgentModelSelectButton') < order.indexOf('kbAgentSend'),
        'model picker sits between export and send');
    assert(order.indexOf('kbAgentPreviewJump') === order.indexOf('kbAgentSend') - 1,
        'preview button sits directly left of send');
    assert(!world.$('kbAgentSwitch').parentElement.contains(world.$('kbAgentModelSelectButton')),
        'model picker is no longer in the header');

    world.$('kbAgentRename').click();
    world.$('kbAgentNameInput').value = '改名后';
    world.native.agentRenamed = JSON.stringify({
        draftId: 'draft-9', rev: 2, name: { zh: '改名后', en: '改名后' },
        short: { zh: '改名', en: '改名' }, versionCode: 1,
        packageId: 'org.feelime.custom.nine',
        layout: { formatVersion: 2, rows: [{ id: 'r1', keys: [
            { id: 'k1', label: '1', tap: { type: 'text', text: '1' } },
        ] }] },
    });
    world.$('kbAgentNameSave').click();
    const renamed = JSON.parse(world.lastCall('renameKeyboardDraft').args[0]);
    equal(renamed.draftId, 'draft-9', 'rename targets the open draft');
    equal(renamed.name, '改名后', 'rename carries the new name');
    equal(world.$('kbAgentKbName').textContent, '改名后', 'header follows the rename');
});


test('AI keyboard agent: multiple providers, masked key prefill, provider-qualified models', () => {
    const world = new SettingsWorld();
    const p1 = {
        id: 'deepseek', name: 'deepseek', baseUrl: 'https://api.deepseek.com',
        endpoint: 'https://api.deepseek.com/chat/completions',
        model: 'deepseek-v4-flash', models: ['deepseek-v4-flash', 'deepseek-flash'],
        contextSize: 8192, maxOutput: 1024, hasKey: true,
        credentialState: 'usable', keyPreview: 'sk-a••••••z9',
        protocol: 'openai',
    };
    const p2 = {
        id: 'openai', name: 'openai', baseUrl: 'https://api.openai.com/v1',
        endpoint: 'https://api.openai.com/v1/chat/completions',
        model: 'gpt-6.1-sol', models: ['gpt-6.1-sol'],
        contextSize: 128000, maxOutput: 4096, hasKey: true,
        credentialState: 'usable', keyPreview: 'sk-b••••••y8',
        protocol: 'openai',
    };
    world.native.agentProvider = JSON.stringify({ ...p1, providers: [p1, p2] });
    world.$('kbAgentOpen').click();
    world.$('agentTabProvider').click();
    equal(world.$('agentProviderName').value, 'deepseek', 'active provider name is shown');
    equal(Number(world.$('agentContext').value), 8192, 'saved explicit context is preserved');
    equal(Number(world.$('agentMaxOutput').value), 1024, 'saved explicit output cap is preserved');
    equal(world.$('agentApiKey').value, 'sk-a••••••z9',
        'saved key is prefilled as a mask instead of a small hint');
    equal(world.$('agentProviderDelete').hidden, false,
        'existing provider can be deleted');

    world.$('agentProviderSave').click();
    const kept = JSON.parse(world.lastCall('saveAgentProvider').args[0]);
    equal(kept.id, 'deepseek', 'save targets the edited provider');
    equal(kept.keyMode, 'keep', 'untouched mask keeps the stored key');
    equal(kept.apiKey, '', 'mask is never sent as a key');

    world.$('agentProviderSelectButton').click();
    const openaiItem = [...world.$('agentProviderSelectMenu').querySelectorAll('.agent-menu-item')]
        .find(node => node.textContent === 'openai');
    assert(openaiItem, 'provider menu lists every saved provider');
    openaiItem.click();
    equal(world.$('agentBaseUrl').value, 'https://api.openai.com/v1',
        'switching provider loads its config');
    equal(world.$('agentApiKey').value, 'sk-b••••••y8', 'its own key mask loads');

    world.$('kbAgentModelSelectButton').click();
    const modelItem = [...world.$('kbAgentModelSelectMenu').querySelectorAll('.agent-menu-item')]
        .find(node => node.textContent === '[deepseek/deepseek-v4-flash]');
    assert(modelItem, 'model menu labels entries as [provider/model]');
    modelItem.click();
    const picked = JSON.parse(world.lastCall('setAgentModel').args[0]);
    equal(picked.providerId, 'deepseek', 'picking a model also picks its provider');
    equal(picked.model, 'deepseek-v4-flash', 'picking a model sends the model');
});

test('AI keyboard agent: keyboard type comes first, then the base layout', () => {
    const world = new SettingsWorld();
    world.$('kbAgentOpen').click();
    world.$('kbAgentNew').click();
    const categories = [...world.$('kbAgentCategories').querySelectorAll('.agent-category')];
    equal(categories.map(node => node.textContent).join(','), '直出,全拼,双拼',
        'three keyboard types are offered before any template');
    const directKinds = [...world.$('kbAgentTemplates').querySelectorAll('.agent-template')]
        .map(node => node.dataset.kind);
    equal(directKinds.join(','), 'blank,qwerty',
        'direct offers blank/26 and no standalone 14-key direct template');
    assert(!directKinds.includes('t9'), 'T9 is a pinyin keyboard, not a direct template');
    assert(!directKinds.includes('kb14'), 'the old standalone 14-key direct template is gone');
    equal(world.$('kbAgentTemplatePreview').hidden, true,
        'blank template shows no pre-creation preview');
    world.$('kbAgentTemplates').querySelector('[data-kind="qwerty"]').click();
    equal(world.$('kbAgentTemplatePreview').hidden, false,
        'non-blank template brings the preview back');

    world.$('kbAgentCategories').querySelector('[data-mode="pinyin"]').click();
    const pinyinKinds = [...world.$('kbAgentTemplates').querySelectorAll('.agent-template')]
        .map(node => node.dataset.kind);
    equal(pinyinKinds.join(','), 'pinyin26,pinyin14,t9',
        'pinyin offers 26/14/T9 as base layouts');
    world.$('kbAgentTemplates').querySelector('[data-kind="pinyin14"]').click();
    world.$('kbAgentCreateGo').click();
    const created = JSON.parse(world.lastCall('createKeyboardDraft').args[0]);
    equal(created.kind, 'pinyin14', 'the chosen base layout is the created kind');
});

test('AI keyboard agent: pinyin template previews engine keys and creates a pinyin draft', () => {
    const world = new SettingsWorld();
    const engineLayout = {
        formatVersion: 1,
        rows: [
            { keys: ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'] },
            { keys: ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l'], indent: true },
            { keys: ['z', 'x', 'c', 'v', 'b', 'n', 'm'], shift: true, backspace: true },
        ],
    };
    world.native.agentTemplate = JSON.stringify({ kind: 'pinyin26', layout: engineLayout });
    world.$('kbAgentOpen').click();
    world.$('kbAgentNew').click();
    world.$('kbAgentCategories').querySelector('[data-mode="pinyin"]').click();
    world.$('kbAgentTemplates').querySelector('[data-kind="pinyin26"]').click();
    equal(world.lastCall('getKeyboardTemplate').args[0], 'pinyin26',
        'pinyin template asks native for the engine layout');
    equal(world.$('kbAgentTemplatePreview').querySelectorAll('.agent-engine-group').length, 26,
        'engine template preview renders every letter key');

    world.native.agentCreated = JSON.stringify({
        draft: {
            draftId: 'draft-p26', rev: 1,
            name: { zh: '我的全拼', en: 'My Pinyin' },
            short: { zh: '全拼', en: 'PY' }, versionCode: 1,
            packageId: 'org.feelime.custom.p26', inputMode: 'pinyin',
            layout: engineLayout,
        },
        session: { sessionId: 's-p26', draftId: 'draft-p26', summary: '', compacted: 0,
            totals: { turns: 0, input: 0, output: 0, reportedCalls: 0, missingCalls: 0 },
            messages: [] },
        installed: null,
    });
    world.$('kbAgentCreateGo').click();
    equal(JSON.parse(world.lastCall('createKeyboardDraft').args[0]).kind, 'pinyin26',
        'create carries the pinyin template kind');
    equal(world.$('kbAgentPreview').querySelectorAll('.agent-engine-group').length, 26,
        'chat preview switches to the engine face');
    world.$('kbAgentPreview').querySelector('.agent-engine-key').click();
    const recorded = world.$('kbAgentInteractions').textContent;
    assert(recorded.includes('q') && recorded.includes('tap'),
        'engine key taps are recorded for the next turn');
});

test('AI keyboard agent: 14-key engine preview matches the installed uppercase face', () => {
    const world = new SettingsWorld();
    const layout = {
        formatVersion: 1,
        rows: [
            { keys: ['qw', 'er', 'ty', 'ui', 'op'] },
            { keys: ['as', 'df', 'gh', 'jk', 'l'], indent: true },
            { keys: ['zx', 'cv', 'bn', 'm'], shift: true, backspace: true },
        ],
        alts: { q: '0', e: '1', t: '2', u: '3', o: '4', a: '5', d: '6', g: '7',
            j: '8', l: '9', z: '！', c: '@', b: '-', m: '?' },
    };
    world.native.agentTemplate = JSON.stringify({ kind: 'pinyin14', layout: layout });
    world.$('kbAgentOpen').click();
    world.$('kbAgentNew').click();
    world.$('kbAgentCategories').querySelector('[data-mode="pinyin"]').click();
    world.$('kbAgentTemplates').querySelector('[data-kind="pinyin14"]').click();
    const face = world.$('kbAgentTemplatePreview');
    const groups = [...face.querySelectorAll('.agent-engine-group')];
    equal(groups.length, 14, 'all 14 group keys render');
    equal(groups[0].textContent, 'QW', 'group label is uppercase like the installed key face');
    equal(face.querySelectorAll('.agent-engine-up').length, 0,
        'no separate swipe-up letter: the whole key is one tap target');
    layout.rows = [{ keys: ['qwe', 'rty', 'uio', 'p'] },
        { keys: ['asd', 'fgh', 'jkl'] }, { keys: ['zxc', 'vbn', 'm'] }];
    world.native.agentTemplate = JSON.stringify({ kind: 'pinyin14', layout });
    world.$('kbAgentTemplates').querySelector('[data-kind="pinyin14"]').click();
    equal(face.querySelector('.agent-t9-face'), null, 'three-letter groups stay pinyin');
    equal(face.querySelector('.agent-engine-group').textContent, 'QWE', 'arbitrary group labels remain intact');
});

test('AI guide: first entry, remembered tab and DeepSeek setup receipts', () => {
    const world = new SettingsWorld();
    world.$('kbAgentOpen').click();
    equal(world.$('agentPanelGuide').hidden, false, 'first entry shows the tutorial');
    equal(world.$('agentPanelChat').hidden, true, 'chat starts hidden');
    equal(world.$('agentTabGuide').getAttribute('aria-selected'), 'true', 'guide tab is selected');
    world.$('kbAgentGuideStart').click();
    equal(world.$('agentPanelChat').hidden, false, 'Start goes to chat');
    equal(world.native.agentLastTab, 'chat', 'tab persists through the native bridge');
    const reopened = new SettingsWorld();
    reopened.native.agentLastTab = world.native.agentLastTab;
    reopened.$('kbAgentOpen').click();
    equal(reopened.$('agentPanelChat').hidden, false, 'reopening restores last tab');

    world.$('agentTabGuide').click();
    const field = world.$('kbAgentGuideKey');
    const form = world.$('kbAgentGuideSetup');
    const submit = () => form.dispatchEvent({ type: 'submit', preventDefault() {} });
    field.value = 'demo-not-a-real-key';
    submit();
    submit();
    equal(world.native.of('quickSetupDeepSeek').length, 1, 'double submit cannot send a second test');
    equal(world.lastCall('quickSetupDeepSeek').args, [field.value, world.token], 'the user only supplies the key');
    world.FeelimeSettings().onEvent({ type: 'agentDeepSeekSetup', code: 'HTTP_402' });
    assert(world.$('kbAgentGuideNote').textContent.includes('余额不足'), 'the user sees the balance error');
    equal(field.value, 'demo-not-a-real-key', 'failed test preserves the typed key for retry');
    submit();
    world.FeelimeSettings().onEvent({ type: 'agentDeepSeekSetup', ok: true, id: 'preview-deepseek' });
    equal(field.value, '', 'successful setup clears the key field');
    assert(world.$('kbAgentGuideNote').textContent.includes('已设置'), 'the user sees confirmation');
    equal(world.$('agentPanelGuide').hidden, false, 'setup keeps the tutorial open');
});

test('AI keyboard agent: header tabs, read-only trial and mixed direct keys', () => {
    const world = new SettingsWorld();
    equal(world.$('kbAgentTrial').getAttribute('readonly') !== null, true,
        'trial output is read-only');
    assert(world.$('agentTabChat').closest('.page-head'),
        'chat/model tabs sit inside the page header');
    assert(world.$('agentTabProvider').closest('.agent-head') === null ||
        world.$('agentTabProvider').closest('.page-head'),
        'model-service tab shares the header row');

    const mixed = {
        formatVersion: 1,
        rows: [
            { keys: ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'] },
            { keys: ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l'], indent: true },
            { keys: ['z', 'x', 'c', 'v', 'b', 'n', 'm'], shift: true, backspace: true },
            { keys: [
                { id: 'emoji', label: '😄', tap: { type: 'text', text: '😄' } },
                { id: 'enter', label: '回车', tap: { type: 'edit', name: 'enter' } },
            ] },
        ],
    };
    world.native.agentTemplate = JSON.stringify({ kind: 'pinyin26', layout: mixed });
    world.$('kbAgentOpen').click();
    world.$('kbAgentNew').click();
    world.$('kbAgentCategories').querySelector('[data-mode="pinyin"]').click();
    world.$('kbAgentTemplates').querySelector('[data-kind="pinyin26"]').click();
    const preview = world.$('kbAgentTemplatePreview');
    equal(preview.querySelectorAll('.agent-engine-direct').length, 2,
        'mixed direct keys render in the template preview');
    equal([...preview.querySelectorAll('.agent-engine-direct')][0]
        .querySelector('.d2-label').textContent, '😄',
        'emoji key keeps its label');

    world.native.agentCreated = JSON.stringify({
        draft: {
            draftId: 'draft-mix', rev: 1,
            name: { zh: '混排全拼', en: 'Mixed' },
            short: { zh: '混', en: 'MX' }, versionCode: 1,
            packageId: 'org.feelime.custom.mix', inputMode: 'pinyin',
            layout: mixed,
        },
        session: { sessionId: 's-mix', draftId: 'draft-mix', summary: '', compacted: 0,
            totals: { turns: 0, input: 0, output: 0, reportedCalls: 0, missingCalls: 0 },
            messages: [] },
        installed: null,
    });
    world.$('kbAgentCreateGo').click();
    const draftPreview = world.$('kbAgentPreview');
    const emoji = draftPreview.querySelector('.agent-engine-direct');
    assert(emoji, 'chat preview keeps the mixed direct key');
    emoji.click();
    const recorded = world.$('kbAgentInteractions').textContent;
    assert(recorded.includes('😄'), 'direct key taps record the inserted emoji');
});

test('AI keyboard agent: draft switching isolates input; provider keys are origin-bound', () => {
    const world = new SettingsWorld();
    const rowsA = [{ id: 'r1', keys: [{ id: 'a', label: '甲',
        tap: { type: 'text', text: '甲' } }] }];
    const rowsB = [{ id: 'r1', keys: [{ id: 'b', label: '乙',
        tap: { type: 'text', text: '乙' } }] }];
    const payload = (id, name, rows) => JSON.stringify({
        draft: { draftId: id, rev: 1, name: { zh: name, en: name },
            short: { zh: name.slice(0, 1), en: 'X' }, versionCode: 1,
            packageId: 'org.feelime.custom.' + id,
            layout: { formatVersion: 2, rows } },
        session: { sessionId: 's-' + id, draftId: id, summary: '', compacted: 0,
            totals: { turns: 0, input: 0, output: 0, reportedCalls: 0, missingCalls: 0 },
            messages: [] },
        installed: null,
    });
    world.native.agentProvider = JSON.stringify({
        baseUrl: 'https://a.example.com/v1',
        endpoint: 'https://a.example.com/v1/chat/completions',
        model: 'model-a', models: ['model-a'], contextSize: 8192, maxOutput: 1024,
        hasKey: true, credentialState: 'usable',
    });
    world.native.agentDraftList = JSON.stringify([
        { draftId: 'A', name: { zh: '甲', en: 'A' }, rev: 1, exportVersion: 1,
            updatedAt: 0, installed: null },
        { draftId: 'B', name: { zh: '乙', en: 'B' }, rev: 1, exportVersion: 1,
            updatedAt: 0, installed: null },
    ]);
    let current = payload('A', '甲', rowsA);
    const originalOpen = world.native.openKeyboardDraftById.bind(world.native);
    world.native.openKeyboardDraftById = (...args) => {
        originalOpen(...args);
        return current;
    };
    world.sandbox.FeelimeDirectLayout = {
        mount(root) {
            const box = world.doc.createElement('div');
            root.append(box);
            return { destroy() {} };
        },
    };
    const fireInput = (el) => el.listeners
        .filter(l => l.type === 'input')
        .forEach(l => l.handler({ target: el, type: 'input' }));

    world.$('kbAgentOpen').click();
    world.$('kbAgentDraftList').querySelector('.agent-draft-main').click();
    world.$('kbAgentInput').value = '给甲的要求';
    world.$('kbAgentSwitch').click();
    current = payload('B', '乙', rowsB);
    const rows = [...world.$('kbAgentDraftList').querySelectorAll('.agent-draft-row')];
    rows.find(r => r.textContent.includes('乙')).querySelector('.agent-draft-main').click();
    equal(world.$('kbAgentKbName').textContent, '乙', 'switched to the second draft');
    equal(world.$('kbAgentInput').value, '', 'unsent text does not follow to another draft');

    world.$('kbAgentSwitch').click();
    current = payload('A', '甲', rowsA);
    const rows2 = [...world.$('kbAgentDraftList').querySelectorAll('.agent-draft-row')];
    rows2.find(r => r.textContent.includes('甲')).querySelector('.agent-draft-main').click();
    equal(world.$('kbAgentInput').value, '给甲的要求', 'unsent text is restored with its own draft');

    world.$('agentTabProvider').click();
    world.$('agentBaseUrl').value = 'https://a.example.com/v1';
    fireInput(world.$('agentBaseUrl'));
    world.$('agentApiKey').value = 'sk-secret';
    fireInput(world.$('agentApiKey'));
    world.$('agentBaseUrl').value = 'https://b.example.com/v1';
    fireInput(world.$('agentBaseUrl'));
    equal(world.$('agentApiKey').value, '', 'typed key is cleared when the origin changes');
    assert(world.$('agentProviderNote').textContent.includes('重新输入'),
        'user is told to re-enter the key for the new origin');
});

test('hidden pages still render from state pushes (R7: render does not follow the page)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE }); // still on home
    assert(world.doc.querySelector('.model[data-id="m-stream"]'),
        'model row built although the voice page is hidden');
    assert(world.$('updateStatus').textContent.includes('版本'),
        'update status rendered although the update page is hidden');
    assert([...world.$('aboutRows').querySelectorAll('.row')].length >= 4,
        'about rows rendered although the about page is hidden');
});

test('about page: version rows from device + active/built-in keyboards; 复制版本信息 posts copyText', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, inputStats: { today: 12, total: 345 } });
    const rows = [...world.$('aboutRows').querySelectorAll('.row')]
        .map(r => r.textContent);
    assert(rows.some(t => t.includes('App 版本') && t.includes('0.17.6')), `app row: ${rows}`);
    assert(rows.some(t => t.includes('当前') && t.includes('3.20.0')), `active kb row: ${rows}`);
    assert(rows.some(t => t.includes('内置') && t.includes('3.21.0')), `built-in kb row: ${rows}`);
    assert(rows.some(t => t.includes('手机型号') && t.includes('Google Pixel 8')), `model row: ${rows}`);
    assert(rows.some(t => t.includes('系统版本') && t.includes('Android 15') && t.includes('35')),
        `os row: ${rows}`);
    // #41 输入字数行渲染（今日/累计），但复制版本信息不带（易变数据）。
    assert(rows.some(t => t.includes('输入字数') && t.includes('12') && t.includes('345')),
        `stats row: ${rows}`);

    world.$('btnCopyAbout').click();
    const [text, token] = world.lastCall('copyText').args;
    equal(token, world.token, 'copyText token');
    const lines = text.split('\n');
    equal(lines.length, 5, 'copy block is one line per version row');
    equal(lines.some(l => l.includes('输入字数')), false, 'volatile stats never join the copy block');
    assert(lines.some(l => l === 'App 版本: v0.17.6'), `app line: ${lines}`);
    assert(lines.some(l => l === '键盘版本（当前）: v3.20.0'), `active line: ${lines}`);
    assert(lines.some(l => l === '键盘版本（内置）: v3.21.0'), `built-in line: ${lines}`);
    assert(lines.some(l => l === '手机型号: Google Pixel 8'), `model line: ${lines}`);
    assert(lines.some(l => l === '系统版本: Android 15（API 35）'), `os line: ${lines}`);
    equal(world.$('aboutNote').textContent, '已复制', 'copy note shown');
});

test('bridge error events land in their note nodes (customError / updateError / asrNote)', () => {
    const world = new SettingsWorld();
    world.FeelimeSettings().onEvent({ type: 'customError', message: 'JSON 需为 {"version":1,…}' });
    assert(world.$('customNote').textContent.includes('JSON 需为'), 'customNote');
    world.FeelimeSettings().onEvent({ type: 'updateError', message: '请先填入更新源地址' });
    assert(world.$('updateStatus').textContent.includes('请先填入更新源地址'), 'updateStatus');
    world.FeelimeSettings().onEvent({ type: 'asrNote', message: '已保存，但超长/超量的 1 行热词被忽略' });
    assert(world.$('asrNote').textContent.includes('超量'), 'asrNote');
});

test('focused fields are never re-rendered by a state push', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('hotwords').focus();
    world.doc.activeElement = world.$('hotwords');
    world.$('hotwords').value = '打字中';
    world.push({ ...BASE_STATE, asr: { stripPeriod: true, hotwords: '保存过的旧值' } });
    equal(world.$('hotwords').value, '打字中', 'focused textarea untouched');
    world.doc.activeElement = null;
    world.push({ ...BASE_STATE, asr: { stripPeriod: true, hotwords: '保存过的旧值' } });
    equal(world.$('hotwords').value, '保存过的旧值', 'unfocused field syncs');
});

test('model backend control is removed; sources live on a third-level page', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, modelBackend: 'remote', modelDownloadSource: { mode: 'auto' } });
    assert(!world.doc.getElementById('modelBackend'), 'no manual backend selector');
    equal(world.native.of('setModelBackend').length, 0, 'render never changes legacy preferences');
    world.$('btnOpenModelSources').click();
    assert(!world.doc.querySelector('[data-page="modelsources"]').hidden, 'sources page opened');
    equal(world.lastCall('reportPage').args.slice(0, 2), ['modelsources', 'voice'], 'Back returns to voice');
});

test('Play app updates have their own store action while keyboard ZIP controls remain available', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, playDistribution: false });
    assert(world.$('btnAppStore').hidden, 'direct channel hides store action');
    world.push({ ...BASE_STATE, playDistribution: true });
    assert(!world.$('btnAppStore').hidden, 'Play channel exposes store action');
    world.$('btnAppStore').listeners.find(l => l.type === 'click').handler();
    equal(world.native.of('openAppStore').slice(-1)[0].args, [world.token], 'store action authenticated');
    assert(!world.$('btnInstallZip').hidden, 'keyboard resource installation stays available');
});

// ------------------------------------------------- custom phrases (issue #17)

test('custom phrases: state renders the list; CRUD resends the full payload with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, customPhrases: {
        enabled: true, items: [{ text: '↑', code: 'shang' }, { text: '✓', code: 'dui' }],
    } });
    equal(world.$('phrasesOn').checked, true, 'toggle on from state');
    const rows = [...world.doc.querySelectorAll('#phraseList .phrase-row')];
    equal(rows.length, 2, 'two rows rendered');
    equal(rows[0].querySelector('.phrase-text').textContent, '↑', 'row text');
    equal(rows[0].querySelector('code').textContent, 'shang', 'row code');

    // 同一个输入码可以有多个候选，添加时重发全量。
    world.$('phraseText').value = '⭕️';
    world.$('phraseCode').value = 'Dui';
    world.$('btnSavePhrase').click();
    const args = world.lastCall('saveCustomPhrases').args;
    equal(args.length, 3, 'items + enabled + token');
    equal(args[2], world.token, 'token');
    equal(JSON.parse(args[0]).length, 3, 'full list resent');
    // #81 起契约带 rank（0=未指定，渲染层默认第 3 位）。
    equal(JSON.parse(args[0])[2], { text: '⭕️', code: 'dui', rank: 0 }, 'same code accepted and normalized to lowercase');
    equal(args[1], true, 'enabled carried through');

    // 内容和输入码都一致时，拒绝重复词条。
    const calls = world.native.of('saveCustomPhrases').length;
    world.$('phraseText').value = '↑';
    world.$('phraseCode').value = 'shang';
    world.$('btnSavePhrase').click();
    equal(world.native.of('saveCustomPhrases').length, calls, 'identical entry not saved');

    // 编辑：点行进入编辑态，保存改写该行。
    world.push({ ...BASE_STATE, customPhrases: {
        enabled: true, items: [{ text: '↑', code: 'shang' }, { text: '✓', code: 'dui' }],
    } });
    [...world.doc.querySelectorAll('#phraseList .phrase-edit')][1].click();
    equal(world.$('btnSavePhrase').textContent, '保存修改', 'edit mode label');
    equal(world.$('btnCancelPhraseEdit').hidden, false, 'cancel visible in edit mode');
    world.$('phraseText').value = '✔';
    world.$('btnSavePhrase').click();
    const edited = JSON.parse(world.lastCall('saveCustomPhrases').args[0]);
    equal(edited[1], { text: '✔', code: 'dui', rank: 0 }, 'edit rewrites the row');

    // 删除：行内 ✕ 立即重发剩余表。
    world.push({ ...BASE_STATE, customPhrases: {
        enabled: true, items: [{ text: '↑', code: 'shang' }, { text: '✓', code: 'dui' }],
    } });
    [...world.doc.querySelectorAll('#phraseList .phrase-del')][0].click();
    equal(JSON.parse(world.lastCall('saveCustomPhrases').args[0]).length, 1, 'delete resends the rest');

    // 开关：只翻 enabled，词条表保持。
    const box = world.$('phrasesOn');
    box.checked = false;
    box.listeners.find(l => l.type === 'change').handler({ target: box });
    const offArgs = world.lastCall('saveCustomPhrases').args;
    equal(offArgs[1], false, 'toggle off carried');
    equal(JSON.parse(offArgs[0]).length, 1, 'items unchanged by the toggle');
});

test('custom phrases: the 200-entry cap is enforced locally before the bridge call', () => {
    const world = new SettingsWorld();
    const items = Array.from({ length: 200 }, (_, i) => ({ text: '词' + i, code: 'w' + i }));
    world.push({ ...BASE_STATE, customPhrases: { enabled: true, items } });
    world.$('phraseText').value = '多一条';
    world.$('phraseCode').value = 'duo';
    world.$('btnSavePhrase').click();
    equal(world.native.of('saveCustomPhrases').length, 0, 'the 201st entry is refused locally');
    // 删除一条后同一添加立即通过（200 上限是硬边界不是粘滞态）。
    [...world.doc.querySelectorAll('#phraseList .phrase-del')][0].click();
    const afterDelete = JSON.parse(world.lastCall('saveCustomPhrases').args[0]);
    equal(afterDelete.length, 199, 'delete resends 199');
    world.$('phraseText').value = '多一条';
    world.$('phraseCode').value = 'duo';
    world.$('btnSavePhrase').click();
    equal(JSON.parse(world.lastCall('saveCustomPhrases').args[0]).length, 200, 'add passes at 200');
});

// ---- 自造词（issue #29-5）：词库管理的三级编辑页 ----
test('user words: state renders the list; CRUD resends the full payload with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, userWords: [{ text: '你好世界', code: 'nihaoshijie' }] });
    const rows = [...world.doc.querySelectorAll('#userWordList .phrase-row')];
    equal(rows.length, 1, 'one row rendered');
    equal(rows[0].querySelector('.phrase-text').textContent, '你好世界', 'row text');
    equal(rows[0].querySelector('code').textContent, 'nihaoshijie', 'row code');
    equal(world.$('userWordEmpty').hidden, true, 'empty hint hidden with rows');

    // 添加：全量重发（saveUserWords 只带 items+token，无 enabled）。
    world.$('userWordText').value = '张伟';
    world.$('userWordCode').value = 'ZhangWei';
    world.$('btnSaveUserWord').click();
    const args = world.lastCall('saveUserWords').args;
    equal(args.length, 2, 'items + token');
    equal(args[1], world.token, 'token');
    equal(JSON.parse(args[0]).length, 2, 'full list resent');
    equal(JSON.parse(args[0])[1], { text: '张伟', code: 'zhangwei' }, 'code normalized to lowercase');

    // 重复码拒绝、且不发桥调用；超长码本地拒绝。
    const calls = world.native.of('saveUserWords').length;
    world.$('userWordText').value = 'dup';
    world.$('userWordCode').value = 'zhangwei';
    world.$('btnSaveUserWord').click();
    equal(world.native.of('saveUserWords').length, calls, 'duplicate code not saved');
    world.$('userWordText').value = 'bad';
    world.$('userWordCode').value = 'a'.repeat(49);
    world.$('btnSaveUserWord').click();
    equal(world.native.of('saveUserWords').length, calls, 'over-long code rejected locally');

    // 编辑与删除。
    [...world.doc.querySelectorAll('#userWordList .phrase-edit')][0].click();
    equal(world.$('btnSaveUserWord').textContent, '保存', 'edit mode label');
    world.$('userWordText').value = '改';
    world.$('btnSaveUserWord').click();
    equal(JSON.parse(world.lastCall('saveUserWords').args[0])[0], { text: '改', code: 'nihaoshijie' }, 'edit rewrites the row');
    [...world.doc.querySelectorAll('#userWordList .phrase-del')][0].click();
    equal(JSON.parse(world.lastCall('saveUserWords').args[0]).length, 1, 'delete shrinks the list');
});

test('user words: CRUD is refused before the first state push; 200 cap local', () => {
    const world = new SettingsWorld();
    // state 未到：空副本全量重发会把用户词表清空——必须拒绝。
    world.$('userWordText').value = 'x';
    world.$('userWordCode').value = 'xx';
    world.$('btnSaveUserWord').click();
    equal(world.native.of('saveUserWords').length, 0, 'no bridge call before state');

    world.push({ ...BASE_STATE, userWords: [] });
    const filled = Array.from({ length: 200 }, (_, i) => ({ text: `t${i}`, code: `c${i}` }));
    world.push({ ...BASE_STATE, userWords: filled });
    world.$('userWordText').value = 'overflow';
    world.$('userWordCode').value = 'overflow';
    world.$('btnSaveUserWord').click();
    equal(world.native.of('saveUserWords').length, 0, '201st entry rejected locally');
});

test('custom phrases: CRUD is refused before the first state push (no seed wipe)', () => {
    const world = new SettingsWorld();
    // Bridge hello only - no state push yet. phraseItems is still null.
    world.$('phraseText').value = '瓢虫';
    world.$('phraseCode').value = 'pichong';
    world.$('btnSavePhrase').click();
    equal(world.native.of('saveCustomPhrases').length, 0, 'add refused before state arrives');
    const box = world.$('phrasesOn');
    box.checked = false;
    box.listeners.find(l => l.type === 'change').handler({ target: box });
    equal(world.native.of('saveCustomPhrases').length, 0, 'toggle refused before state arrives');
});

test('webdav: config fills the form; save reaches the bridge trimmed + token', () => {
    const world = new SettingsWorld();
    world.native.webdavConfig = { url: 'https://dav.example.com/dav/feelime/', user: 'felix', password: 'app-pass' };
    world.FeelimeSettings().webdavFillConfig();
    equal(world.$('webdavUrl').value, 'https://dav.example.com/dav/feelime/', 'url filled');
    equal(world.$('webdavUser').value, 'felix', 'user filled');
    equal(world.$('webdavPass').value, 'app-pass', 'password filled');

    world.$('webdavUrl').value = ' https://dav.example.com/dav/x/ ';
    world.$('btnWebdavSave').listeners.find(l => l.type === 'click').handler();
    const save = world.lastCall('webdavSaveConfig');
    equal(save.args.slice(0, 3),
        ['https://dav.example.com/dav/x/', 'felix', 'app-pass'],
        'saveConfig args trimmed + token last');
});

test('webdav: backup modal prefills a name; dup warns and flips to overwrite; bad name disabled', () => {
    const world = new SettingsWorld();
    // 预置云端名单（模拟 webdavList 事件已回来）。
    world.FeelimeSettings().onEvent({ type: 'webdavList', ok: true, items: [
        { name: 'feelime-backup-20260101-000000.json', size: 100, modified: '' }] });
    world.$('btnWebdavBackup').listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavBackupModal').hidden, false, 'modal opens');
    equal(world.lastCall('webdavListBackups').args, [world.token],
        'opening pulls the cloud list for dup check');
    const name = world.$('webdavNameInput').value;
    assert(/^feelime-backup-\d{8}-\d{6}\.json$/.test(name), 'prefilled timestamp name: ' + name);
    equal(world.$('webdavDupWarn').hidden, true, 'fresh name: no dup warning');
    equal(world.$('webdavBackupGo').disabled, false, 'go enabled');

    // 改成云端已有名字 → 覆盖警告 + 按钮翻成「覆盖」。
    world.$('webdavNameInput').value = 'feelime-backup-20260101-000000.json';
    world.$('webdavNameInput').listeners.find(l => l.type === 'input').handler();
    equal(world.$('webdavDupWarn').hidden, false, 'dup warning shown');
    assert(world.$('webdavBackupGo').textContent.includes('覆盖'), 'go flips to overwrite');
    assert(world.$('webdavBackupGo').className.includes('ck-btn-danger'), 'overwrite is danger-styled');

    // 丢了前缀的名字（将来恢复不了）→ 禁用并说明格式。
    world.$('webdavNameInput').value = 'my-backup.json';
    world.$('webdavNameInput').listeners.find(l => l.type === 'input').handler();
    equal(world.$('webdavBackupGo').disabled, true, 'bad name disables go');

    // 合法新名字 → 确认 → webdavBackup(name, overwrite=false, token)。
    // 弹窗保持开（成功才收），上传中按钮禁用。
    world.$('webdavNameInput').value = 'feelime-backup-20990101-111111.json';
    world.$('webdavNameInput').listeners.find(l => l.type === 'input').handler();
    world.$('webdavBackupGo').listeners.find(l => l.type === 'click').handler();
    equal(world.lastCall('webdavBackup').args,
        ['feelime-backup-20990101-111111.json', false, world.token], 'backup name + no-overwrite + token');
    equal(world.$('webdavBackupModal').hidden, false, 'modal stays open while uploading');
    equal(world.$('webdavBackupGo').disabled, true, 'go disabled while uploading');
    world.FeelimeSettings().onEvent({
        type: 'webdavStatus', op: 'backup', ok: true, name: 'feelime-backup-20990101-111111.json' });
    equal(world.$('webdavBackupModal').hidden, true, 'modal closes on backup ok');
});

test('webdav: unknown cloud list still uploads; server 412 flips to explicit overwrite', () => {
    const world = new SettingsWorld();
    world.FeelimeSettings().onEvent({ type: 'webdavList', ok: false, code: 'NETWORK' });
    world.$('btnWebdavBackup').listeners.find(l => l.type === 'click').handler();
    // 名单未知：不拦上传（服务器仲裁），但要告知。
    equal(world.$('webdavDupWarn').hidden, false, 'unknown-list notice shown');
    assert(world.$('webdavDupWarn').textContent.includes('核对'), 'notice explains the fallback');
    equal(world.$('webdavBackupGo').className, 'btn primary', 'still a normal upload button');
    world.$('webdavBackupGo').listeners.find(l => l.type === 'click').handler();
    equal(world.lastCall('webdavBackup').args.slice(1, 2), [false],
        'unknown list uploads with overwrite=false (server arbitrates)');
    // 服务器 412 → 弹窗回到前台翻覆盖确认，不默认覆盖。
    world.FeelimeSettings().onEvent({ type: 'webdavStatus', op: 'backup', ok: false, code: 'CONFLICT' });
    equal(world.$('webdavBackupModal').hidden, false, 'conflict reopens the modal');
    assert(world.$('webdavBackupGo').textContent.includes('覆盖'), 'go flips to overwrite');
    assert(world.$('webdavBackupGo').className.includes('ck-btn-danger'), 'overwrite is danger-styled');
    world.$('webdavBackupGo').listeners.find(l => l.type === 'click').handler();
    equal(world.lastCall('webdavBackup').args.slice(1, 2), [true],
        'confirmed overwrite re-sends with true');
});

test('webdav: names with spaces or + are rejected up front (URL round-trip)', () => {
    const world = new SettingsWorld();
    world.$('btnWebdavBackup').listeners.find(l => l.type === 'click').handler();
    for (const bad of ['feelime-backup-my backup.json', 'feelime-backup-a+b.json']) {
        world.$('webdavNameInput').value = bad;
        world.$('webdavNameInput').listeners.find(l => l.type === 'input').handler();
        equal(world.$('webdavBackupGo').disabled, true, 'rejected: ' + bad);
    }
});

test('webdav: unreadable listing is visible in the picker and unknown sizes stay blank', () => {
    const world = new SettingsWorld();
    world.$('btnWebdavRestore').listeners.find(l => l.type === 'click').handler();
    world.FeelimeSettings().onEvent({ type: 'webdavList', ok: false, code: 'BAD_LIST' });
    assert(world.$('webdavPickHint').textContent.includes('无法读取 WebDAV 目录'), 'show the parse error');
    world.FeelimeSettings().onEvent({ type: 'webdavList', ok: true, items: [
        { name: 'feelime-backup-20261229-123456.json', size: -1, modified: '' }] });
    const row = world.doc.querySelectorAll('#webdavPickList .webdav-pick-row')[0];
    equal(row.querySelector('.webdav-pick-size').textContent, '', 'no invented file size');
    row.listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavRestoreGo').disabled, false, 'unknown size does not block restore');
});

test('webdav: restore modal lists time/size apart; pick → confirm → restore + token', () => {
    const world = new SettingsWorld();
    world.$('btnWebdavRestore').listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavRestoreModal').hidden, false, 'modal opens');
    equal(world.$('webdavRestoreGo').disabled, true, 'go disabled until a pick');
    world.FeelimeSettings().onEvent({
        type: 'webdavList', ok: true, items: [
            { name: 'feelime-backup-20261009-213905.json', size: 57198, modified: 'x' },
            { name: 'feelime-backup-20261008-060025.json', size: 12, modified: 'y' },
        ],
    });
    const rows = [...world.doc.querySelectorAll('#webdavPickList .webdav-pick-row')];
    equal(rows.length, 2, 'two cloud backups rendered');
    const first = rows[0].querySelector('.webdav-pick-time').textContent;
    assert(first.includes('2026-10-09 21:39:05'), 'timestamp decoded for display: ' + first);
    assert(!first.includes('56 KB'), 'time column free of the size text');
    assert(rows[0].querySelector('.webdav-pick-size').textContent.includes('56 KB'),
        'size rendered in its own column');

    // 选中 → 确认视图（覆盖警告 + 文件名）→ 确认才发 webdavRestore。
    rows[0].listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavRestoreGo').disabled, false, 'go enabled after pick');
    world.$('webdavRestoreGo').listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavConfirmView').hidden, false, 'confirm view shown');
    assert(world.$('webdavConfirmName').textContent.includes('2026-10-09'),
        'confirm names the picked backup');
    world.$('webdavRestoreConfirm').listeners.find(l => l.type === 'click').handler();
    equal(world.lastCall('webdavRestore').args,
        ['feelime-backup-20261009-213905.json', world.token], 'restore name + token');
    equal(world.$('webdavRestoreModal').hidden, true, 'modal closed after confirm');
});

test('webdav: status failures map codes to readable notes; backup ok refreshes; cancel sends no restore', () => {
    const world = new SettingsWorld();
    world.FeelimeSettings().onEvent({ type: 'webdavStatus', op: 'test', ok: false, code: 'AUTH' });
    assert(world.$('webdavNote').textContent.includes('认证失败'), 'AUTH mapped to text');
    world.FeelimeSettings().onEvent({ type: 'webdavStatus', op: 'backup', ok: true, name: 'feelime-backup-20261009-213905.json' });
    assert(world.$('webdavNote').textContent.includes('2026-10-09 21:39:05'),
        'backup ok names the new file');
    equal(world.lastCall('webdavListBackups').args, [world.token], 'backup ok refreshes the list');
    // 取消路径：弹窗选了但取消 → 不发 webdavRestore、弹窗收起。
    world.$('btnWebdavRestore').listeners.find(l => l.type === 'click').handler();
    world.FeelimeSettings().onEvent({ type: 'webdavList', ok: true, items: [
        { name: 'feelime-backup-20261009-213905.json', size: 1, modified: '' }] });
    const row = [...world.doc.querySelectorAll('#webdavPickList .webdav-pick-row')][0];
    row.listeners.find(l => l.type === 'click').handler();
    world.$('webdavRestoreCancel').listeners.find(l => l.type === 'click').handler();
    equal(world.$('webdavRestoreModal').hidden, true, 'cancel closes the modal');
    equal(world.native.of('webdavRestore').length, 0, 'cancel sends no restore');
});

test('custom phrases: empty list shows the hint; third-level page routes back to dict', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, customPhrases: { enabled: false, items: [] } });
    equal(world.$('phraseEmpty').hidden, false, 'empty hint visible');
    equal(world.$('phrasesOn').checked, false, 'toggle off from state');

    // 三级页（#54 归位）：back 回 dict，不回 input/home；开关与
    // 管理按钮现在挂在词库页卡片里，输入页不再有这两个元素。
    world.FeelimeSettings().showPage('dict');
    world.FeelimeSettings().showPage('phrases');
    equal(world.doc.querySelector('[data-page="phrases"]').hidden, false, 'phrases page open');
    world.doc.querySelector('[data-page="phrases"] [data-back]').click();
    equal(world.doc.querySelector('[data-page="dict"]').hidden, false, 'back lands on dict');
    equal(world.doc.querySelector('[data-page="phrases"]').hidden, true, 'phrases closed');
    assert(world.$('sec-dict-phrases').contains(world.$('phrasesOn')),
        'symbol toggle lives in the dict page card');
    assert(world.$('sec-dict-phrases').contains(world.$('btnManagePhrases')),
        'manage button lives in the dict page card');
    assert(!world.$('sec-phrases').contains(world.$('phrasesOn')),
        'input page no longer hosts the symbol toggle');
    equal(world.$('phrasesTitle').textContent, '候选增强',
        'input card renamed to the english/slash scope');
});

// ------------------------------------------------- double-pinyin scheme (§2)

test('double-pinyin selector reflects state and sends the change with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, dpScheme: 'flypy' });
    equal(world.$('dpScheme').value, 'flypy', 'state value wins');
    assert(world.$('dpNote').textContent.length > 0, 'per-scheme note rendered');
    const select = world.$('dpScheme');
    select.value = 'sogou';
    select.listeners.find(l => l.type === 'change').handler({ target: select });
    equal(world.lastCall('setDoublePinyinScheme').args, ['sogou', world.token],
        'setDoublePinyinScheme token');
    // Native stays authoritative after the round trip.
    world.push({ ...BASE_STATE, dpScheme: 'sogou' });
    equal(world.$('dpScheme').value, 'sogou', 'selection follows the state push');
});

test('double-pinyin key map renders the active scheme chart from dp-data.js', () => {
    const world = new SettingsWorld();
    assert(world.sandbox.FeelimeDp && world.sandbox.FeelimeDp.maps,
        'real dp-data.js loaded into the page');
    world.push({ ...BASE_STATE, dpScheme: 'sogou' });
    const cells = [...world.doc.querySelectorAll('#dpKeymap .kmap-key')];
    const semi = cells.find(el => el.querySelector('b').textContent === ';');
    assert(semi, 'sogou chart carries the ; key cell');
    assert(semi.textContent.includes('ing'), '; cell shows the ing final');
    // Switching schemes redraws the chart from the same host.
    const select = world.$('dpScheme');
    select.value = 'flypy';
    world.push({ ...BASE_STATE, dpScheme: 'flypy' });
    const flypyCells = [...world.doc.querySelectorAll('#dpKeymap .kmap-key')];
    const k = flypyCells.find(el => el.querySelector('b').textContent === 'K');
    assert(k && k.textContent.includes('uai'), 'flypy chart shows K=ing/uai');
    // 自然码 folds ui + ü onto one line in V.
    world.push({ ...BASE_STATE, dpScheme: 'ziranma' });
    const zCells = [...world.doc.querySelectorAll('#dpKeymap .kmap-key')];
    const v = zCells.find(el => el.querySelector('b').textContent === 'V');
    assert(v && v.textContent.includes('ü'), 'ziranma V carries ui ü');
    // 紫光（issue #16）：state 推送回显选中项（白名单），N 折叠 ui üe，
    // C 无韵母不出格，; 键 ing。
    world.push({ ...BASE_STATE, dpScheme: 'ziguang' });
    equal(world.$('dpScheme').value, 'ziguang', 'ziguang state round-trips');
    const gCells = [...world.doc.querySelectorAll('#dpKeymap .kmap-key')];
    const n = gCells.find(el => el.querySelector('b').textContent === 'N');
    assert(n && n.textContent.includes('ui') && n.textContent.includes('üe'),
        'ziguang N folds ui üe');
    const gSemi = gCells.find(el => el.querySelector('b').textContent === ';');
    assert(gSemi && gSemi.textContent.includes('ing'), 'ziguang ; carries ing');
    assert(!gCells.find(el => el.querySelector('b').textContent === 'C'),
        'ziguang C (no final) is omitted from the chart');
});

// ------------------------------------------------- feel tuning card (UI-18/19)

// ---- 上下滑方向互换（issue #29-2）：feel 卡开关 ----
test('flick swap toggle reflects state and commits setFlickSwap with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    equal(world.$('flickSwap').checked, false, 'default off');
    world.push({ ...BASE_STATE, flickSwap: true });
    equal(world.$('flickSwap').checked, true, 'follows state');
    const box = world.$('flickSwap');
    box.checked = true;
    box.listeners.find(l => l.type === 'change').handler({ target: box });
    equal(world.lastCall('setFlickSwap').args, [true, world.token], 'commit + token');
});

test('double shift lock toggle reflects state and commits setDoubleShiftLock (#63)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    equal(world.$('doubleShiftLock').checked, true, 'default on (#63)');
    world.push({ ...BASE_STATE, doubleShiftLock: false });
    equal(world.$('doubleShiftLock').checked, false, 'follows state');
    const box = world.$('doubleShiftLock');
    box.checked = false;
    box.listeners.find(l => l.type === 'change').handler({ target: box });
    equal(world.lastCall('setDoubleShiftLock').args, [false, world.token], 'commit + token');
});

test('slider readouts follow state and input (#106: saturation/opacity/height/volume)', () => {
    const world = new SettingsWorld();
    // 本套件无 era 门：对旧 settings 资产（无 output 元素）自动让位，
    // baseline 轮不因缺元素误报（world.$ 缺元素会 throw，走 getElementById）。
    if (!world.doc.getElementById('keySatOut')) return;
    world.push({ ...BASE_STATE, keySat: 60, keyOpacity: 65, kbHeightPortrait: 300, keySoundVolume: 40 });
    equal(world.$('keySatOut').textContent, '60%', 'keySat readout from state');
    equal(world.$('keyOpacityOut').textContent, '65%', 'keyOpacity readout from state');
    equal(world.$('kbHeightOut').textContent, '300 px', 'kbHeight readout from state');
    equal(world.$('keySoundVolumeOut').textContent, '40%', 'volume readout from state');
    // 拖动实时刷新读数：addEventListener 挂的走 listeners，oninput 挂的直呼。
    const vol = world.$('keySoundVolume');
    vol.value = '75';
    vol.listeners.find(l => l.type === 'input').handler({ target: vol });
    equal(world.$('keySoundVolumeOut').textContent, '75%', 'volume readout follows input');
    const h = world.$('kbHeight');
    h.value = '340';
    h.listeners.find(l => l.type === 'input').handler({ target: h });
    equal(world.$('kbHeightOut').textContent, '340 px', 'height readout follows input');
    const sat = world.$('keySat');
    sat.value = '30';
    sat.oninput();
    equal(world.$('keySatOut').textContent, '30%', 'keySat readout follows input');
    const op = world.$('keyOpacity');
    op.value = '85';
    op.listeners.find(l => l.type === 'input').handler({ target: op });
    equal(world.$('keyOpacityOut').textContent, '85%', 'keyOpacity readout follows input');
});

test('feel card renders state values and commits each control with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, bottomPadPortrait: 24, bottomPadLandscape: 12, holdMs: 450, scrubSpeed: 2, popupSnap: 2, candidateFont: 135 });
    equal(world.$('bottomPadPortrait').value, '24', 'portrait pad from state');
    equal(world.$('bottomPadLandscape').value, '12', 'landscape pad from state');
    equal(world.$('holdMs').value, '450', 'hold ms from state');
    equal(world.$('scrubSpeed').value, '2', 'scrub speed from state');
    equal(world.$('popupSnap').value, '2', 'popup snap from state');
    equal(world.$('candidateFont').value, '135', 'candidate font from state (#42 slider)');
    equal(world.$('candidateFontOut').textContent, '135%', 'slider readout follows state');

    const fire = (id) => {
        const select = world.$(id);
        const change = select.listeners.find(listener => listener.type === 'change');
        assert(change, `#${id} has a change listener`);
        change.handler({ target: select });
    };
    // The three feel selects always report all three values together.
    fire('holdMs');
    equal(world.lastCall('setFeelOptions').args, [2, 450, 2, world.token], 'feel triple + token');
    fire('scrubSpeed');
    equal(world.lastCall('setFeelOptions').args, [2, 450, 2, world.token], 'unchanged values still complete');
    fire('bottomPadPortrait');
    equal(world.lastCall('setBottomPadPortrait').args, [24, world.token], 'portrait pad + token');
    fire('bottomPadLandscape');
    equal(world.lastCall('setBottomPadLandscape').args, [12, world.token], 'landscape pad + token');
    fire('candidateFont');
    equal(world.lastCall('setCandidateFont').args, [135, world.token], 'candidate font + token');
});

test('keycap font and user font render from state and commit (#70)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, keycapFont: 145, userFont: { digest: 'd1', name: 'x.ttf' } });
    equal(world.$('keycapFont').value, '145', 'keycap font from state');
    equal(world.$('keycapFontOut').textContent, '145%', 'keycap readout follows state');
    equal(world.$('btnClearFont').hidden, false, 'clear button visible with font');
    assert(world.$('userFontNote').textContent.includes('x.ttf'), 'active font name shown');

    const slider = world.$('keycapFont');
    const change = slider.listeners.find(listener => listener.type === 'change');
    assert(change, '#keycapFont has a change listener');
    change.handler({ target: slider });
    equal(world.lastCall('setKeycapFont').args, [145, world.token], 'keycap font + token');

    world.$('btnImportFont').click();
    equal(world.lastCall('requestUserFontImport').args, [world.token], 'import asks SAF picker');
    world.$('btnClearFont').click();
    equal(world.lastCall('clearUserFont').args, [world.token], 'clear commits');

    // digest 空 = 未导入/丢失：隐藏恢复按钮，不显示当前名。
    world.push({ ...BASE_STATE, userFont: { digest: '', name: '' } });
    equal(world.$('btnClearFont').hidden, true, 'clear button hidden without font');
    equal(world.$('userFontNote').textContent, '', 'no active-font note without font');
});


test('large font import asks consent, confirm retries via bridge (#80)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const s = world.FeelimeSettings();
    // 对话框必须住在字体行所在的 appearance 页里——跨页放会被祖先
    // .page[hidden] 整个藏掉（codex review P1，首版放 update 页翻车）。
    equal(world.$('fontConsent').closest('.page').dataset.page, 'appearance',
        'consent dialog lives on the appearance page');
    // 超 20MB 软上限：先弹确认（bytes 换算成 MB 讲给用户）。
    s.onEvent({ type: 'fontImportStatus', ok: false, code: 'CONFIRM_LARGE', bytes: 28626513 });
    equal(world.$('fontConsent').hidden, false, 'consent dialog shown for large font');
    assert(world.$('fontConsentMessage').textContent.includes('27.3'), 'message carries the file size');
    // 事件后必到的 state 回推不能把带参文案回写成裸 {mb} 模板
    //（首版挂在 data-i18n 上被静态 i18n 播撒覆盖，AVD 实测 {mb} 裸奔）。
    world.push({ ...BASE_STATE });
    assert(world.$('fontConsentMessage').textContent.includes('27.3'),
        'state re-render keeps the substituted size text');
    equal(world.$('fontConsent').hidden, false, 'dialog stays up across the state push');
    // 取消：只收起，不重导。
    world.$('fontConsentCancel').click();
    equal(world.$('fontConsent').hidden, true, 'cancel hides the dialog');
    equal(world.native.of('confirmLargeFontImport').length, 0, 'cancel does not retry');
    // 再触发 → 确认：带 token 走桥重导，对话框收起。
    s.onEvent({ type: 'fontImportStatus', ok: false, code: 'CONFIRM_LARGE', bytes: 28626513 });
    world.$('fontConsentConfirm').click();
    equal(world.$('fontConsent').hidden, true, 'confirm hides the dialog');
    equal(world.lastCall('confirmLargeFontImport').args, [world.token], 'confirm retries via bridge + token');
    // 成功事件独立关框（不依赖确认点击先行）。
    s.onEvent({ type: 'fontImportStatus', ok: false, code: 'CONFIRM_LARGE', bytes: 28626513 });
    equal(world.$('fontConsent').hidden, false, 'dialog re-shown for another large pick');
    s.onEvent({ type: 'fontImportStatus', ok: true, name: 'big.ttf' });
    equal(world.$('fontConsent').hidden, true, 'success event dismisses the dialog');
    assert(world.$('userFontNote').textContent.includes('big.ttf'), 'success note shown');
    // 新导入开始时收起残留对话框。
    s.onEvent({ type: 'fontImportStatus', ok: false, code: 'CONFIRM_LARGE', bytes: 28626513 });
    world.$('btnImportFont').click();
    equal(world.$('fontConsent').hidden, true, 'starting a new import hides the dialog');
});


test('symbol freq switch and per-word rank round-trip (issue #81)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, customPhrases: {
        enabled: true, englishEnabled: true,
        items: [{ text: '↑', code: 'shang' }, { text: '★', code: 'xing' }],
        importedCount: 0,
        symbolRanks: { '↑': 2 },
        symbolFreqSort: false,
    } });
    // 开关回显 + 接线：change 走桥带 token。
    equal(world.$('symbolFreqSort').checked, false, 'freq switch defaults off from state');
    const freqBox = world.$('symbolFreqSort');
    freqBox.checked = true;
    freqBox.listeners.find(l => l.type === 'change').handler({ target: freqBox });
    equal(world.lastCall('setSymbolFreqSort').args, [true, world.token], 'freq switch commits + token');
    // rank 徽标渲染 + 编辑回填 + 保存携带。
    const rowText = world.$('phraseList').textContent;
    assert(rowText.includes('#2'), 'rank badge rendered on the entry');
    world.$('phraseList').querySelector('.phrase-edit').click();
    equal(String(world.$('phraseRank').value), '2', 'edit form pre-fills the rank');
    world.$('phraseRank').value = '5';
    world.$('phraseText').value = '↑';
    world.$('phraseCode').value = 'shang';
    world.$('btnSavePhrase').click();
    const saved = JSON.parse(world.lastCall('saveCustomPhrases').args[0]);
    equal(saved[0], { text: '↑', code: 'shang', rank: 5 }, 'edited rank rides the CRUD payload');
    // 越界输入按未指定（rank 0）。
    world.$('phraseList').querySelectorAll('.phrase-edit')[1].click();
    world.$('phraseRank').value = '42';
    world.$('phraseText').value = '★';
    world.$('phraseCode').value = 'xing';
    world.$('btnSavePhrase').click();
    const saved2 = JSON.parse(world.lastCall('saveCustomPhrases').args[0]);
    equal(saved2[1], { text: '★', code: 'xing', rank: 0 }, 'out-of-range rank degrades to unspecified');
});

test('feel card defaults when state omits the values and never adopts off-whitelist ones', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    equal(world.$('bottomPadPortrait').value, '0', 'portrait pad default 0');
    equal(world.$('bottomPadLandscape').value, '0', 'landscape pad default 0');
    equal(world.$('holdMs').value, '350', 'hold default 350');
    equal(world.$('scrubSpeed').value, '3', 'scrub default 3x');
    equal(world.$('popupSnap').value, '1', 'snap default standard');
    equal(world.$('candidateFont').value, '100', 'candidate font default 100% (#42 slider)');
    // Native validates too, but the page must not blindly mirror junk.
    world.push({ ...BASE_STATE, bottomPadPortrait: 7, bottomPadLandscape: 9, holdMs: 1234, scrubSpeed: 99, popupSnap: 9, candidateFont: 5 });
    equal(world.$('bottomPadPortrait').value, '0', 'off-list portrait pad ignored');
    equal(world.$('bottomPadLandscape').value, '0', 'off-list landscape pad ignored');
    equal(world.$('holdMs').value, '350', 'off-list hold ignored');
    equal(world.$('scrubSpeed').value, '3', 'off-list scrub ignored');
    equal(world.$('popupSnap').value, '1', 'off-list snap ignored');
    equal(world.$('candidateFont').value, '100', 'off-range candidate font ignored');
});

test('fuzzy-pinyin group toggles reflect the state mask and commit the combined mask', () => {
    const world = new SettingsWorld();
    const boxes = () => [...world.doc.querySelectorAll('input[data-fuzzy-bit]')];
    world.push({ ...BASE_STATE, fuzzyPinyinMask: 3 });
    equal(boxes().map(box => box.checked), [true, true, false, false, false],
        'bits 1|2 checked from state mask 3');
    world.push({ ...BASE_STATE });
    equal(boxes().some(box => box.checked), false, 'default mask 0 leaves all off');

    // 只点第 5 组：change 组合所有已勾选位（已有 1）→ 17。
    world.push({ ...BASE_STATE, fuzzyPinyinMask: 1 });
    const nasal = world.$('fuzzyBit16');
    const change = nasal.listeners.find(listener => listener.type === 'change');
    assert(change, '#fuzzyBit16 has a change listener');
    nasal.checked = true;
    change.handler({ target: nasal });
    equal(world.lastCall('setFuzzyPinyinMask').args, [17, world.token],
        'combined mask + token');

    // 焦点所在的组不被异步 state 推送回写（连续点按不丢）。
    nasal.checked = true;
    world.doc.activeElement = nasal;
    world.push({ ...BASE_STATE, fuzzyPinyinMask: 1 });
    equal(nasal.checked, true, 'focused box keeps user state');
    world.doc.activeElement = null;
    world.push({ ...BASE_STATE, fuzzyPinyinMask: 1 });
    equal(nasal.checked, false, 'unfocused box follows state again');
});

test('association toggle reflects state and commits with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, associationOn: true });
    equal(world.$('associationOn').checked, true, 'association on from state');
    world.push({ ...BASE_STATE });
    equal(world.$('associationOn').checked, false, 'association default off');

    const box = world.$('associationOn');
    const change = box.listeners.find(listener => listener.type === 'change');
    assert(change, '#associationOn has a change listener');
    box.checked = true;
    change.handler({ target: box });
    equal(world.lastCall('setAssociation').args, [true, world.token],
        'association toggle + token');
});

test('datetime candidates toggle defaults on and commits with the token', () => {
    const world = new SettingsWorld();
    // 缺字段（旧 native 的 state）与 true 都按开处理。
    world.push({ ...BASE_STATE });
    equal(world.$('dynamicDateTimeOn').checked, true, 'missing field falls back to on');
    world.push({ ...BASE_STATE, dynamicDateTimeOn: false });
    equal(world.$('dynamicDateTimeOn').checked, false, 'explicit off renders off');

    const box = world.$('dynamicDateTimeOn');
    const change = box.listeners.find(listener => listener.type === 'change');
    assert(change, '#dynamicDateTimeOn has a change listener');
    box.checked = false;
    change.handler({ target: box });
    equal(world.lastCall('setDynamicDateTime').args, [false, world.token],
        'datetime toggle + token');
});

test('base dictionary card renders builtin/custom/building and wires the actions (#23 + #7 slots)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    // builtin 态：槽列表只有内置行（builtin radio 选中）+ 换装可点。
    assert(world.$('dictBaseCurrent').textContent.includes('rime-frost'),
        'builtin shows the built-in lexicon');
    const slotRows = () => [...world.doc.querySelectorAll('#dictBaseSlots .dict-slot')];
    equal(slotRows().length, 1, 'no slots yet: only the builtin row');
    assert(slotRows()[0].querySelector('input').checked,
        'builtin radio checked');
    equal(world.$('btnBaseDictPick').disabled, false, 'pick enabled on builtin');
    equal(world.$('dictBaseBuilding').hidden, true, 'building hint hidden');

    // custom + 槽：列表 = 内置 + 槽们，激活槽 radio 选中、槽行带删除。
    world.push({ ...BASE_STATE, baseDict: { mode: 'custom', building: false,
        name: 'rime-ice.base.dict.yaml', installedAt: 1758300000000,
        activeSlot: 'abc123def456',
        slots: [
            { id: 'abc123def456', name: 'rime-ice.base.dict.yaml', entries: 89000,
              installedAt: 1758300000000 },
            { id: 'fff222eee333', name: 'wanxiang-lite.zip', entries: 2700000,
              installedAt: 1758400000000 },
        ] } });
    assert(world.$('dictBaseCurrent').textContent.includes('rime-ice.base.dict.yaml'),
        'custom shows the imported name');
    equal(slotRows().length, 3, 'builtin + two slots');
    const checkedId = slotRows().map(r => r.querySelector('input'))
        .find(i => i.checked).value;
    equal(checkedId, 'abc123def456', 'active slot radio checked');
    equal(slotRows()[0].querySelector('.slot-del'), null,
        'builtin row has no delete');
    assert(slotRows()[2].querySelector('.slot-del'), 'slot rows carry delete');

    // building 态：radio/删除全部禁用。
    world.push({ ...BASE_STATE, baseDict: { mode: 'builtin', building: true } });
    equal(world.$('dictBaseBuilding').hidden, false, 'building hint visible');
    equal(world.$('btnBaseDictPick').disabled, true, 'pick disabled while building');
    assert(slotRows().every(r => r.querySelector('input').disabled),
        'slot radios disabled while building');

    // 事件：进度文案（阶段 + 已耗时）与完成收尾。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 32000 });
    assert(world.$('dictBaseBuilding').textContent.includes('32'),
        'elapsed seconds surface in the hint');

    // 进度条（#95 后续）：COPYING 字节比 → 百分比文案+条；COMPILING
    // 产物步进 → 计数+正在编+ETA（elapsed/percent 外推）；无 progress
    // 回退原阶段文案且条隐藏；完成收起。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COPYING',
        elapsedMs: 1500,
        progress: { percent: 6, done: 1000000, total: 16930834,
                    detail: 'base.dict.yaml' } });
    assert(world.$('dictBaseBuilding').textContent.includes('6'),
        'copy percent surfaces');
    equal(world.$('dictBaseProgressBar').hidden, false, 'copy bar visible');
    equal(world.$('dictBaseProgressBar').firstElementChild.style.width, '6%',
        'bar width follows percent');
    // 主产物落地前（done=0）：不给 ETA（外推会单调上修），尾巴是可离开
    // 提示；0/N 不知道在编哪项，不冒「正在编」。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 55000,
        progress: { percent: 15, done: 0, total: 8 } });
    assert(!world.$('dictBaseBuilding').textContent.includes('约'),
        'no eta before the main table lands');
    assert(!world.$('dictBaseBuilding').textContent.includes('正在编'),
        'no in-progress guess at 0/N');
    assert(world.$('dictBaseBuilding').textContent.includes('可离开'),
        'can-leave hint while table compiles');
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 42000,
        progress: { percent: 45, done: 2, total: 7, detail: 'luna_pinyin_t9' } });
    assert(world.$('dictBaseBuilding').textContent.includes('2/7'),
        'compile step count surfaces');
    assert(world.$('dictBaseBuilding').textContent.includes('九宫格'),
        'compile detail maps to a readable name');
    assert(world.$('dictBaseBuilding').textContent.includes('约'),
        'eta surfaces past the early window');
    // 全产物落盘（detail 空）：显示收尾，不冒「正在编」。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 88000,
        progress: { percent: 95, done: 8, total: 8 } });
    assert(world.$('dictBaseBuilding').textContent.includes('收尾'),
        'finalize wording when detail is empty');
    assert(!world.$('dictBaseBuilding').textContent.includes('正在编'),
        'no stale in-progress label when done');
    // ANALYZING 心跳：读满后的抽样/staging 空窗有文案在动，条隐藏。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'ANALYZING',
        elapsedMs: 21000 });
    assert(world.$('dictBaseBuilding').textContent.includes('分析'),
        'analyzing stage surfaces its own label');
    equal(world.$('dictBaseProgressBar').hidden, true, 'analyzing hides the bar');
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 33000 });
    equal(world.$('dictBaseProgressBar').hidden, true, 'bar hides without progress');
    world.FeelimeSettings().onEvent({ type: 'dictBaseDone',
        message: '基底词库换装完成' });
    equal(world.$('dictBaseBuilding').hidden, true, 'done collapses the hint');
    equal(world.$('dictBaseNote').textContent, '基底词库换装完成', 'note carries the message');

    // 按钮接线（带 token）：导入走 SAF；radio 点槽 = activate；点内置 =
    // revert（恢复内置并入列表第一项）；删除按钮带槽 id。
    world.$('btnBaseDictPick').click();
    equal(world.lastCall('openBaseDictDocument').args, [world.token], 'pick opens the SAF picker');
    world.push({ ...BASE_STATE, baseDict: { mode: 'custom', building: false,
        name: 'x', activeSlot: 'abc123def456',
        slots: [{ id: 'abc123def456', name: 'x', entries: 1 }] } });
    const activeRadio = slotRows().map(r => r.querySelector('input'))
        .find(i => i.value === 'abc123def456');
    activeRadio.checked = true;
    activeRadio.listeners.find(l => l.type === 'change').handler({ target: activeRadio });
    equal(world.lastCall('activateBaseDictSlot').args, ['abc123def456', world.token],
        'radio on a slot activates it');
    const builtinRadio = slotRows()[0].querySelector('input');
    builtinRadio.checked = true;
    builtinRadio.listeners.find(l => l.type === 'change').handler({ target: builtinRadio });
    equal(world.lastCall('clearBaseDict').args, [world.token],
        'radio on builtin reverts');
    slotRows()[1].querySelector('.slot-del').listeners
        .find(l => l.type === 'click').handler({ preventDefault() {}, stopPropagation() {} });
    equal(world.lastCall('deleteBaseDictSlot').args, ['abc123def456', world.token],
        'delete carries the slot id');
});

test('base dictionary switching copy states the effective lexicon and the target (#7 user ruling)', () => {
    const world = new SettingsWorld();
    // 复现路径：刚切回内置（note 残留「已恢复内置词库」）再点槽激活。
    world.push({ ...BASE_STATE, baseDict: { mode: 'builtin', building: false,
        slots: [
            { id: 'abc123def456', name: 'rime-ice.base.dict.yaml', entries: 89000,
              installedAt: 1758300000000 },
            { id: 'fff222eee333', name: 'wanxiang-lite.zip', entries: 2700000,
              installedAt: 1758400000000 },
        ] } });
    world.FeelimeSettings().onEvent({ type: 'dictBaseDone',
        message: '已恢复内置词库' });
    equal(world.$('dictBaseNote').textContent, '已恢复内置词库', 'stale revert note in place');

    const slotRows = () => [...world.doc.querySelectorAll('#dictBaseSlots .dict-slot')];
    const wanxiang = slotRows().map(r => r.querySelector('input'))
        .find(i => i.value === 'fff222eee333');
    wanxiang.checked = true;
    wanxiang.listeners.find(l => l.type === 'change').handler({ target: wanxiang });
    equal(world.lastCall('activateBaseDictSlot').args, ['fff222eee333', world.token],
        'radio activates the slot');
    equal(world.$('dictBaseNote').textContent, '', 'starting a switch clears the stale note');

    // 编译期进度事件（state 尚未回推）：文案 = 实际生效 + 切换目标。
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', stage: 'COMPILING',
        elapsedMs: 32000 });
    const hint = world.$('dictBaseBuilding').textContent;
    assert(hint.includes('当前生效') && hint.includes('rime-frost'),
        'hint names the still-effective lexicon: ' + hint);
    assert(hint.includes('wanxiang-lite.zip'),
        'hint names the switch target: ' + hint);
    assert(hint.includes('32'), 'stage/elapsed still surface');

    // 页面重开（state 恢复）：targetSlot 决定选中态——不再回落到内置。
    world.push({ ...BASE_STATE, baseDict: { mode: 'builtin', building: true,
        stage: 'COMPILING', elapsedMs: 60000, targetSlot: 'fff222eee333',
        slots: [
            { id: 'abc123def456', name: 'rime-ice.base.dict.yaml', entries: 89000 },
            { id: 'fff222eee333', name: 'wanxiang-lite.zip', entries: 2700000 },
        ] } });
    equal(world.$('dictBaseBuilding').hidden, false, 'building restored from state');
    const checkedId = slotRows().map(r => r.querySelector('input'))
        .find(i => i.checked).value;
    equal(checkedId, 'fff222eee333', 'radio points at the in-flight target, not builtin');
    assert(world.$('dictBaseBuilding').textContent.includes('正在切换到'),
        'restored hint carries the target too');

    // 完成：pending 清掉，note 反映实际生效词库。
    world.FeelimeSettings().onEvent({ type: 'dictBaseDone',
        message: '已切换到 wanxiang-lite.zip' });
    equal(world.$('dictBaseNote').textContent, '已切换到 wanxiang-lite.zip',
        'done note names the swapped-in lexicon');
    world.push({ ...BASE_STATE, baseDict: { mode: 'custom', building: false,
        name: 'wanxiang-lite.zip', activeSlot: 'fff222eee333',
        slots: [
            { id: 'abc123def456', name: 'rime-ice.base.dict.yaml', entries: 89000 },
            { id: 'fff222eee333', name: 'wanxiang-lite.zip', entries: 2700000 },
        ] } });
    equal(slotRows().map(r => r.querySelector('input')).find(i => i.checked).value,
        'fff222eee333', 'active slot stays checked after the swap');
    assert(world.$('dictBaseCurrent').textContent.includes('wanxiang-lite.zip'),
        'current line reflects the effective lexicon');
});

test('issue-39/50: hold-space virtual custom key (summary + editor) / volume / haptic', () => {
    const world = new SettingsWorld();
    // 摘要反映：tap 值优先，旧布尔回退，默认 voice。
    world.push({ ...BASE_STATE, spaceHoldTap: 'dsl:[panel:clipboard]', keySoundVolume: 40, keyHapticStrength: 2 });
    equal(world.$('spaceHoldSummary').textContent, '剪贴板面板', 'panel tap renders panel label');
    equal(world.$('keySoundVolume').value, '40', 'volume slider reflects state');
    equal(world.$('keyHapticStrength').value, '2', 'haptic strength reflects state');
    world.push({ ...BASE_STATE, voiceOnSpace: false });
    equal(world.$('spaceHoldSummary').textContent, '关闭', 'legacy boolean false maps to none');
    world.push({ ...BASE_STATE });
    equal(world.$('spaceHoldSummary').textContent, '语音输入', 'default maps to voice');
    world.push({ ...BASE_STATE, spaceHoldTap: 'dsl:hi there' });
    equal(world.$('spaceHoldSummary').textContent.includes('文本'), true,
        'text tap renders mode + preview: ' + world.$('spaceHoldSummary').textContent);
    // 编辑器：入口按钮 → 同款弹层（类型下拉，voice 置顶）→ 文本型保存
    // 走 setSpaceHoldTap('dsl:<tap>')。
    const fire = (el, type, target) =>
        el.listeners.find(l => l.type === type).handler({ target });
    world.$('spaceHoldEdit').click();
    equal(world.$('ckModalTitle').textContent, '长按空格动作', 'space editor title');
    const modeSel = world.doc.getElementById('ckMode');
    equal(modeSel.tagName, 'SELECT', 'type picker is a dropdown (9 kinds)');
    equal([...modeSel.querySelectorAll('option')].length, 10, 'voice/none prepended for space (+动作)');
    equal(modeSel.value, 'text', 'current tap back-fills the type');
    const textInput = world.doc.getElementById('ckText');
    textInput.value = 'me@x.com'; fire(textInput, 'input');
    world.$('ckApply').click();
    equal(world.lastCall('setSpaceHoldTap').args, ['dsl:me@x.com', world.token],
        'editor posts setSpaceHoldTap with dsl prefix + token');
    equal(world.$('spaceHoldSummary').textContent.includes('me@x.com'), true,
        'summary refreshes after save');
    equal(world.$('ckModal').hidden, true, 'modal closes after save');
    fire(world.$('keyHapticStrength'), 'change', { value: '0' });
    equal(world.lastCall('setKeyHapticStrength').args, [0, world.token], 'strength posts setKeyHapticStrength');
    // 音量滑条防抖 250ms：input 当拍不进桥（sandbox 的 setTimeout 只入队）。
    fire(world.$('keySoundVolume'), 'input', { value: '75' });
    equal(world.native.of('setKeySoundVolume').length, 0, 'volume debounced (not posted yet)');
});

// #65：面板目标扩到六项（+表情/定制键）。下拉/摘要/保存校验共用
// CK_PANEL_TARGETS——此前保存白名单独持一份枚举，新目标会存不下。
test('issue-65: panel targets offer emoji/custom end to end', () => {
    const world = new SettingsWorld();
    const fire = (el, type, target) =>
        el.listeners.find(l => l.type === type).handler({ target });
    // 摘要：emoji/custom 直译；favorites 旧文案「表情/常用面板」改准。
    world.push({ ...BASE_STATE, spaceHoldTap: 'dsl:[panel:emoji]' });
    equal(world.$('spaceHoldSummary').textContent, '表情面板', 'emoji target summary');
    world.push({ ...BASE_STATE, spaceHoldTap: 'dsl:[panel:custom]' });
    equal(world.$('spaceHoldSummary').textContent, '定制键面板', 'custom target summary');
    world.push({ ...BASE_STATE, spaceHoldTap: 'dsl:[panel:favorites]' });
    equal(world.$('spaceHoldSummary').textContent, '常用语面板', 'favorites renamed to phrases');
    // 编辑器：面板型目标下拉六项，选 emoji 保存走 setSpaceHoldTap。
    world.$('spaceHoldEdit').click();
    const modeSel = world.doc.getElementById('ckMode');
    modeSel.value = 'panel'; fire(modeSel, 'change');
    const targetSel = world.doc.getElementById('ckPanelTarget');
    equal([...targetSel.querySelectorAll('option')].map(o => o.value).join(','),
        'clipboard,favorites,emoji,edit,control,custom,symbols,numpad,voice', 'panel targets include numeric/symbol/voice actions');
    targetSel.value = 'emoji'; fire(targetSel, 'change');
    world.$('ckApply').click();
    equal(world.lastCall('setSpaceHoldTap').args, ['dsl:[panel:emoji]', world.token],
        'save whitelist accepts the emoji target');
});

test('key feedback toggles reflect state and commit with the token (default off)', () => {
    const world = new SettingsWorld();
    // Both default off: empty state renders unchecked.
    world.push({ ...BASE_STATE });
    equal(world.$('keySound').checked, false, 'key sound default off');
    equal(world.$('keyHaptic').checked, false, 'key haptic default off');
    world.push({ ...BASE_STATE, keySound: true, keyHaptic: true });
    equal(world.$('keySound').checked, true, 'key sound follows state');
    equal(world.$('keyHaptic').checked, true, 'key haptic follows state');

    for (const [id, method] of [['keySound', 'setKeySound'], ['keyHaptic', 'setKeyHaptic']]) {
        const box = world.$(id);
        const change = box.listeners.find(listener => listener.type === 'change');
        assert(change, `#${id} has a change listener`);
        box.checked = true;
        change.handler({ target: box });
        equal(world.lastCall(method).args, [true, world.token], `${id} toggle + token`);
    }
});

test('appearance page reflects state and commits themeMode / keyOpacity with the token', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    equal(world.$('themeMode').value, 'auto', 'theme mode default auto');
    equal(world.$('keyOpacity').value, '100', 'key opacity default 100 (opaque)');
    world.push({ ...BASE_STATE, themeMode: 'dark', keyOpacity: 45 });
    equal(world.$('themeMode').value, 'dark', 'theme mode follows state');
    equal(world.$('keyOpacity').value, '45', 'key opacity follows state');

    // Off-whitelist values never adopt.
    world.push({ ...BASE_STATE, themeMode: 'sepia', keyOpacity: 9999 });
    equal(world.$('themeMode').value, 'auto', 'bad theme mode falls back to auto');
    equal(world.$('keyOpacity').value, '100', 'out-of-range opacity clamps to 100');

    const theme = world.$('themeMode');
    theme.listeners.find(l => l.type === 'change').handler({ target: { value: 'light' } });
    equal(world.lastCall('setThemeMode').args, ['light', world.token], 'theme mode commit + token');

    world.push({...BASE_STATE, voiceFirst: true});
    assert(world.$('voiceFirst').checked && !world.$('voiceFirstGuide').hidden, 'voice-first guide visible');
    world.$('voiceFirst').listeners.find(l => l.type === 'change').handler({target:{checked:false}});
    equal(world.lastCall('setVoiceFirst').args, [false, world.token], 'voice-first switch commits');
    world.push({...BASE_STATE, voiceFirst: false});
    assert(world.$('voiceFirstGuide').hidden, 'voice-first guide hidden when off');

    // 按键气泡（issue #30-1）：默认关，state 回显，change 带提交。
    const bubbleToggle = world.$('keyBubble');
    equal(bubbleToggle.checked, false, 'key bubble defaults off');
    world.push({ ...BASE_STATE, keyBubble: true });
    equal(bubbleToggle.checked, true, 'key bubble follows state');
    bubbleToggle.listeners.find(l => l.type === 'change')
        .handler({ target: { checked: true } });
    equal(world.lastCall('setKeyBubble').args, [true, world.token],
        'key bubble commit + token');

    // #89 组词防误触开关：默认关、回显、拨动即过桥
    const guardToggle = world.$('cnEnComposingGuard');
    world.push({ ...BASE_STATE });
    equal(guardToggle.checked, false, 'composing guard default off');
    world.push({ ...BASE_STATE, cnEnComposingGuard: true });
    equal(guardToggle.checked, true, 'composing guard follows state');
    guardToggle.listeners.find(l => l.type === 'change')
        .handler({ target: { checked: true } });
    equal(world.lastCall('setCnEnComposingGuard').args, [true, world.token],
        'composing guard commit + token');

    // 语音就绪震动（公众号 NULL）：默认关、回显、拨动即过桥
    const vrhToggle = world.$('voiceReadyHaptic');
    world.push({ ...BASE_STATE });
    equal(vrhToggle.checked, false, 'voice ready haptic default off');
    world.push({ ...BASE_STATE, voiceReadyHaptic: true });
    equal(vrhToggle.checked, true, 'voice ready haptic follows state');
    vrhToggle.listeners.find(l => l.type === 'change')
        .handler({ target: { checked: true } });
    equal(world.lastCall('setVoiceReadyHaptic').args, [true, world.token],
        'voice ready haptic commit + token');

    // 气泡停留档（验收 2026-09-24）：回显 + 换档过桥。
    const lingerSel = world.$('bubbleLinger');
    world.push({ ...BASE_STATE, bubbleLinger: 400 });
    equal(lingerSel.value, '400', 'linger echo renders the tier');
    lingerSel.value = '600';
    lingerSel.listeners.find(l => l.type === 'change').handler({ target: { value: '600' } });
    equal(world.lastCall('setBubbleLinger').args, [600, world.token],
        'linger tier commit + token');

    // toast 停留时长滑杆（300-10000ms）：回显 + 拖动刷读数 + 松手才过桥。
    const toastSlider = world.$('toastMs');
    world.push({ ...BASE_STATE, toastMs: 500 });
    equal(toastSlider.value, '500', 'toastMs echo renders the value');
    equal(world.$('toastMsOut').textContent, '500 ms', 'toastMs readout follows the echo');
    const tInput = toastSlider.listeners.find(l => l.type === 'input');
    const tChange = toastSlider.listeners.find(l => l.type === 'change');
    assert(tInput && tChange, 'toastMs slider has input + change listeners');
    tInput.handler({ target: { value: '2500' } });
    equal(world.$('toastMsOut').textContent, '2500 ms', 'dragging refreshes the readout');
    equal(world.native.calls.filter(c => c.method === 'setToastMs').length, 0,
        'dragging (input) does not commit');
    tChange.handler({ target: { value: '2500' } });
    equal(world.lastCall('setToastMs').args, [2500, world.token],
        'toastMs commit + token');

    // Slider: input only marks dirty, change commits once with the parsed value.
    const slider = world.$('keyOpacity');
    const inputEvt = slider.listeners.find(l => l.type === 'input');
    const changeEvt = slider.listeners.find(l => l.type === 'change');
    assert(inputEvt && changeEvt, 'slider has input + change listeners');
    inputEvt.handler({ target: { value: '70' } });
    equal(world.native.calls.filter(c => c.method === 'setKeyOpacity').length, 0,
        'dragging (input) does not commit');
    changeEvt.handler({ target: { value: '70' } });
    equal(world.lastCall('setKeyOpacity').args, [70, world.token], 'release commits once + token');
    changeEvt.handler({ target: { value: '70' } });
    equal(world.native.calls.filter(c => c.method === 'setKeyOpacity').length, 1,
        'change without a prior input is ignored (no duplicate commit)');

    // Background selects still commit from the appearance page (the handler
    // reads the select's own value, not the event target).
    const bgLight = world.$('bgImageLight');
    bgLight.value = 'builtin';
    bgLight.listeners.find(l => l.type === 'change').handler({ target: bgLight });
    equal(world.lastCall('setBuiltinBgImage').args, ['light', world.token],
        'bg builtin commit keeps working from the appearance page');
});

test('keyboard height slider commits setKbHeight; reset writes 0; preview follows state', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, theme: 'dark', kbHeightPortrait: 0, kbHeightMin: 210, kbHeightMax: 400 });
    equal(world.$('kbHeight').min, '210', 'slider min from the shell bounds');
    equal(world.$('kbHeight').max, '400', 'slider max from the shell bounds');
    equal(world.$('kbHeight').value, '272', '0 (default) shows the built-in default');

    world.push({ ...BASE_STATE, theme: 'dark', kbHeightPortrait: 320, kbHeightMin: 210, kbHeightMax: 400 });
    equal(world.$('kbHeight').value, '320', 'saved height fills the slider');

    const slider = world.$('kbHeight');
    // 拖动（input 标记 dirty）→ 松手（change 才提交），与按键透明度同款。
    slider.listeners.find(l => l.type === 'input').handler({ target: { value: '300' } });
    slider.listeners.find(l => l.type === 'change').handler({ target: { value: '300' } });
    equal(world.lastCall('setKbHeight').args, [300, world.token], 'release commits px + token');

    world.$('kbHeightReset').listeners.find(l => l.type === 'click').handler({});
    equal(world.lastCall('setKbHeight').args[0], 0, 'reset writes 0 (= remove pref)');

    world.push({
        ...BASE_STATE, theme: 'dark', themeMode: 'auto', keyOpacity: 50,
        kbHeightPortrait: 320, kbHeightMin: 210, kbHeightMax: 400,
        bottomPadPortrait: 24, bgImageDark: 'REFEQz=', bgImageLight: '',
    });

    // 滑块 input 只标记（松手 change 才提交），预览交给真实键盘。
    const opacitySlider = world.$('keyOpacity');
    opacitySlider.value = '35';
    opacitySlider.listeners.find(l => l.type === 'input').handler({ target: { value: '35' } });
    equal(world.native.calls.filter(c => c.method === 'setKeyOpacity').length, 0,
        'dragging alone does not commit');
});

test('appearance no longer auto-pops the keyboard; skin page does (2026-10-13 裁定)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const S = world.FeelimeSettings();
    S.showPage('appearance');
    equal(world.native.of('previewKeyboard').length, 0,
        'entering appearance does NOT auto-pop the real keyboard');
    S.showPage('skin');
    equal(world.native.of('previewKeyboard').slice(-1)[0].args, [true, world.token],
        'entering skin pops it (live color preview)');
    S.showPage('appearance');
    equal(world.native.of('previewKeyboard').slice(-1)[0].args, [false, world.token],
        'leaving skin dismisses it');
});

test('bridge validation errors surface on the feel note', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().onEvent({ type: 'feelOptionsError', code: 'INVALID_FEEL_OPTION' });
    assert(world.$('feelNote').textContent.includes('手感参数无效'), 'zh feel error note');
    world.FeelimeSettings().onEvent({ type: 'bottomPadError', code: 'BAD_BOTTOM_PAD' });
    assert(world.$('feelNote').textContent.length > 0, 'bottom pad error also lands on the note');
    world.FeelimeSettings().onEvent({ type: 'candidateFontError', code: 'BAD_CANDIDATE_FONT' });
    assert(world.$('feelNote').textContent.length > 0, 'candidate font error lands on the note');
});

// ------------------------------------------------- 搜索与直达锚（验收二改）

test('settings search surfaces setting rows with hints: 背景 → 亮色/暗色背景', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const input = world.$('settingsSearch');
    input.value = '背景';
    input.listeners.find(l => l.type === 'input').handler({ target: input });
    const box = world.$('searchResults');
    assert(!box.hidden, 'results visible');
    const hits = [...box.querySelectorAll('.search-hit')];
    const titles = hits.map(b => b.querySelector('.search-hit-main span').textContent);
    equal(titles[0], '亮色背景', '亮色背景 is the first hit');
    equal(titles[1], '暗色背景', '暗色背景 is the second hit');
    assert(titles.indexOf('外观') < 0, 'card fallback is hidden when its rows hit');
    // 说明小注跟着条目走（用户要看的不只是名字）。
    assert(hits[0].querySelector('.search-hit-desc').textContent.includes('铺满整个键盘区域'),
        'row hint rides along as the description');
    assert(hits[0].querySelector('.search-hit-page').textContent.length > 0, 'page label shown');
});

test('search hit click routes to the exact row via focusSetting', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const input = world.$('settingsSearch');
    input.value = '亮色背景';
    input.listeners.find(l => l.type === 'input').handler({ target: input });
    const hit = world.$('searchResults').querySelectorAll('.search-hit')[0];
    hit.listeners.find(l => l.type === 'click').handler();
    // 输入清空 + 下拉收起 + hashtag 锚到具体控件 + 整行呼吸。
    equal(world.$('settingsSearch').value, '', 'query cleared');
    equal(world.$('searchResults').hidden, true, 'dropdown hidden');
    equal(world.sandbox.location.hash, '#bgImageLight', 'hashtag anchors the exact row');
    const row = world.$('bgImageLight').closest('.row, label.row');
    assert(row.classList.contains('search-flash'), 'the whole row breathes');
    assert(row._scrollIntoView, 'row scrolled into view');
    assert(!world.$('bgImageLight').closest('.page').hidden, 'skin page shown (row migrated)');
});

test('focusSetting anchors rows and whole cards; unknown ids return false', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    // 行级：quickPairA（键盘 tile 深链的锚）→ 所在行整行呼吸。
    equal(world.FeelimeSettings().focusSetting('quickPairA'), true, 'row anchor resolves');
    const pairRow = world.$('quickPairA').closest('.row, label.row');
    assert(pairRow.classList.contains('search-flash'), 'whole row breathes');
    assert(pairRow._scrollIntoView, 'row scrolled into view');
    equal(world.sandbox.location.hash, '#quickPairA', 'hashtag updated');
    // 卡级：customTitle（定制键盘 tile 的锚）→ 整卡呼吸。
    equal(world.FeelimeSettings().focusSetting('customTitle'), true, 'card anchor resolves');
    const card = world.$('customTitle').closest('section.card');
    assert(card.classList.contains('search-flash'), 'whole card breathes');
    assert(!world.$('customTitle').closest('.page').hidden, 'input page shown for the card');
    // 未知锚点不炸，返回 false（Kotlin 侧轮询重试依赖此契约）。
    equal(world.FeelimeSettings().focusSetting('nope'), false, 'unknown anchor returns false');
    // 呼吸类到点清理（定时器挂起队列手动冲洗）。
    world.timers.splice(0).forEach(fn => fn());
    assert(!pairRow.classList.contains('search-flash'), 'breathe class clears after the timer');
});

// --------------------------------------------------- 1.2.1 批次（排序/英文词/音效）

// fake DOM 没有 Event 构造器/dispatchEvent：直调元素上挂的 listener，
// handler 抛错会直接浮出到测试断言（比 click() 的静默吞错更可诊断）。
const fire = (el, type) => {
    const handlers = (el.listeners || []).filter(l => l.type === type);
    assert(handlers.length > 0, `element has a ${type} listener`);
    handlers.forEach(l => l.handler({ target: el, type }));
};

// 排序真相源（评审 P1 修正）：行序 = feelime_mode_order（键盘长按菜单/
// 快捷设置拖拽共用），勾选只是集合。拖动把手保存全序作第 3 参
// （验收二轮：箭头按钮已移除，拖动是唯一排序方式；落点按指针 y 直接
// 映射目标位，不逐格步进）。
test('addon rows: delete sits after the name and before the toggle', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, keyboards: {
        menuModes: JSON.stringify(['direct', 'addon:org.example.kbtest']),
        quickPair: JSON.stringify(['direct', 'addon:org.example.kbtest']),
        modeOrder: JSON.stringify(['direct', 'addon:org.example.kbtest']),
        currentId: 'direct',
        items: [
            { id: 'direct', addon: false, mode: 'direct', name: { zh: '英文 Direct', en: 'English Direct' },
              short: { zh: 'En', en: 'En' }, schemes: [], unavailable: '' },
            { id: 'addon:org.example.kbtest', addon: true, mode: 'pinyin',
              name: { zh: '测试键盘', en: 'Test Keyboard' },
              short: { zh: '测', en: 'T' }, schemes: ['pinyin'], unavailable: '',
              versionName: '0.0.1', source: 'file', signature: 'none' },
        ],
    } });
    const row = world.$('kbMode_addon:org.example.kbtest').closest('.row');
    const buttons = [...row.querySelectorAll('button')];
    assert(!buttons.some(b => b.textContent === 'Use' || b.textContent === '设为当前'),
        'no set-current button');
    const remove = buttons.find(b => b.textContent === '删除' || b.textContent === 'Remove');
    assert(remove, 'addon row has a delete button');
    const label = row.querySelector('label');
    const parts = [...label.children];
    assert(parts.indexOf(remove) > parts.indexOf(label.querySelector('.row-label')),
        'delete button sits after the keyboard name');
    assert(parts.indexOf(remove) < parts.indexOf(label.querySelector('input.toggle')),
        'delete button sits before the toggle');
    remove.click();
    assert(!world.$('kbConfirmModal').hidden, 'in-page confirm modal opens (no native confirm)');
    world.$('kbConfirmCancel').click();
    equal(world.native.of('deleteKeyboardAddon').length, 0, 'cancel keeps the keyboard');
    remove.click();
    world.$('kbConfirmOk').click();
    equal(world.native.of('deleteKeyboardAddon').length, 1, 'confirm deletes through the bridge');
});

test('install card restores bundled keyboards through the bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('kbAddonRestore').click();
    equal(world.lastCall('restoreBundledKeyboards').args.length, 1,
        'restore uses the token-only bridge');
});

test('keyboard rows render in modeOrder and drag reorder saves the full order', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, keyboards: {
        menuModes: JSON.stringify(['direct', 'pinyin', 'double-pinyin', 't9', 'stroke']),
        quickPair: JSON.stringify(['pinyin', 'direct']),
        modeOrder: JSON.stringify(['t9', 'pinyin', 'direct', 'double-pinyin', 'stroke']),
    } });
    const ids = () => [...world.doc.querySelectorAll('#kbModeList input[data-kb-mode]')]
        .map(b => b.dataset.kbMode);
    equal(ids(), ['t9', 'pinyin', 'direct', 'double-pinyin', 'stroke', 'flypy', 'handwriting', 'french', 'russian', 'japanese'],
        'rows follow modeOrder, unlisted modes appended in catalog order');
    assert(!world.doc.querySelector('.kb-move'), 'arrow buttons are gone (drag is the only reorder)');
    // 把 handwriting（flypy 入 catalog 后是第 7 行）拖到指针越过前 2 行
    // 中心的位置：落点直接映射（跨多格），全序落盘作第 3 参。
    const rows = [...world.doc.querySelectorAll('#kbModeList .row')];
    const handle = rows[6].querySelector('.kb-drag');
    assert(handle, 'drag handle rendered');
    // jsdom 不做 layout：给每行打桩等高 44px 依次排布（y=100 起）。
    rows.forEach((r, i) => {
        r.getBoundingClientRect = () => ({ x: 0, y: 100 + i * 44, top: 100 + i * 44, height: 40, width: 300, bottom: 140 + i * 44, left: 0, right: 300 });
    });
    // jsdom 无 PointerEvent 构造：直接合成裸事件对象走监听器（settings 的
    // handler 只读 pointerId/clientY/button/pointerType 字段）。
    // fake DOM 无 dispatchEvent：直调元素上的 listener（fire 的内联版，
    // 需要带 pointerId/clientY 的自定义事件对象）。pointerdown 挂在
    // handle；move/up 监听被 beginKbRowDrag 挂到 host（列表容器）。
    const mkEv = (y) => ({ pointerId: 7, clientX: 10, clientY: y, pointerType: 'touch', button: 0, preventDefault: () => {}, type: '' });
    const emit = (el, type, ev) => {
        const handlers = (el.listeners || []).filter(l => l.type === type);
        assert(handlers.length > 0, `${type} listener present`);
        handlers.forEach(l => l.handler(ev));
    };
    const host = rows[6].parentElement;
    // 行6中心 y=384，上拖到 142：落在行1（pinyin，中心 164）之前——
    // handwriting 跨 4 格直接落到第 2 位。
    emit(handle, 'pointerdown', mkEv(384));
    emit(host, 'pointermove', mkEv(142));
    emit(host, 'pointerup', mkEv(142));
    const call = world.lastCall('saveKeyboardSelection');
    equal(JSON.parse(call.args[2]), ['t9', 'handwriting', 'pinyin', 'direct', 'double-pinyin', 'stroke', 'flypy', 'french', 'russian', 'japanese'],
        'drag persists the full row order as the 3rd arg (feelime_mode_order)');
    // 勾选集仍按行序收集 checked（menuModes 只是集合，序无关紧要）。
    equal(JSON.parse(call.args[0]).slice().sort(), ['direct', 'double-pinyin', 'pinyin', 'stroke', 't9'],
        'checked set follows rows');
    // 实参顺序契约：call() 把 token 追加在末尾，第 3 参必须是 order——
    // Kotlin 签名 token 若排第 3 位会静默拒绝（真机验收 2026-09-26 问题 A）。
    equal(typeof call.args[3], 'string', 'token rides last after the order json');
    equal(JSON.parse(call.args[2]).length, 10, 'arg #3 parses as the order array');
    // 保存失败要可见：keyboardsError 事件落到同一 note（覆盖乐观「已保存」）。
    world.FeelimeSettings().onEvent({ type: 'keyboardsError', code: 'BAD_KEYBOARD_SELECTION',
        message: '键盘选择数据格式错误' });
    assert(world.doc.getElementById('keyboardsNote').textContent.includes('键盘选择'),
        'keyboardsError surfaces on the card note');
});

test('english words toggle posts setEnglishWords with the checkbox value', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, customPhrases: { enabled: true, items: [], englishEnabled: true } });
    const box = world.$('englishWordsOn');
    assert(box.checked, 'english words default on from state');
    box.checked = false;
    fire(box, 'change');
    equal(world.lastCall('setEnglishWords').args[0], false, 'setEnglishWords(false)');
});

test('key sound style select posts style; custom routes to the file picker', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, keySound: false, keySoundStyle: 'default', keySoundName: '' });
    const sel = world.$('keySoundStyle');
    assert(world.$('keySoundFileRow').hidden, 'file row hidden at default');
    sel.value = 'keypress';
    fire(sel, 'change');
    equal(world.lastCall('setKeySoundStyle').args[0], 'keypress', 'style change posts');
    sel.value = 'custom';
    fire(sel, 'change');
    assert(world.native.of('openKeySoundDocument').length > 0, 'choosing custom opens the picker');
});

// #31 键盘色调：swatch 行按 state 渲染选中态，点击发 setThemePreset。
test('theme preset swatches render state and post on click', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, themePreset: 'ocean' });
    const dots = [...world.doc.querySelectorAll('#themePresetSwatches .preset-swatch')];
    equal(dots.length, 6, 'six presets');
    equal(dots.find(d => d.dataset.preset === 'ocean').className.includes('active'), true,
        'current preset marked active');
    dots.find(d => d.dataset.preset === 'violet').click();
    equal(world.lastCall('setThemePreset').args[0], 'violet', 'click posts the preset id');
});

// 单手模式 select → 桥（codex R1 P1 回归防护）：#38 直达切换后设置页
// 是选侧唯一正式入口，桥方法缺失会让选择静默失效。
test('one-hand side select reaches the bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const sel = world.$('oneHand');
    sel.value = '1';
    sel.listeners.find(l => l.type === 'change').handler({ target: sel });
    equal(world.lastCall('setOneHandMode').args[0], 1, 'left selection posts setOneHandMode(1)');
    sel.value = '2';
    sel.listeners.find(l => l.type === 'change').handler({ target: sel });
    equal(world.lastCall('setOneHandMode').args[0], 2, 'right selection posts setOneHandMode(2)');
});

// #39-1/#39-2：两个「桥端缺失/无监听」的开关回归防护——开关拨动必须
// 到达桥（缺失时静默失败，任何 state 回推都把勾选洗回默认）。
test('issue-39 toggles reach the bridge: preedit bold and custom-keyboard enable', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const bold = world.$('preeditBold');
    bold.checked = true;
    bold.listeners.find(l => l.type === 'change').handler({ target: bold });
    equal(world.lastCall('setPreeditBold').args[0], true, 'bold toggle posts setPreeditBold(true)');
    const custom = world.$('customEnabled');
    custom.checked = false;
    custom.listeners.find(l => l.type === 'change').handler({ target: custom });
    equal(world.lastCall('setCustomEnabled').args[0], false,
        'custom-enable toggle posts setCustomEnabled immediately (not only via save)');
});

// 键面色调同款取色（用户验收五轮）：跟随档 + 六预置；未自定义时跟随
// 选中，点预置=setKeyHue(预置 hue)，点跟随=setKeyHue(-1) 还原继承。
test('keycap hue swatches carry presets only; follow is a separate switch (2026-10-13)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const dots = [...world.doc.querySelectorAll('#keyHueSwatches .preset-swatch')];
    equal(dots.length, 6, 'six presets, no follow chip');
    dots[1].click();
    equal(world.lastCall('setKeyHue').args[0], 212, 'preset click posts its hue');
    // 开关：开=继承（-1/-1），关=写显式值。
    const sw = world.$('keyFollow');
    equal(sw.checked, true, 'follow on by default (inherit)');
    sw.checked = false;
    sw.onchange();
    equal(world.lastCall('setKeyHue').args[0] >= 0, true, 'turning off posts an explicit hue');
    equal(world.lastCall('setKeySat').args[0] >= 0, true, 'turning off posts an explicit sat');
    sw.checked = true;
    sw.onchange();
    equal(world.lastCall('setKeyHue').args[0], -1, 'turning on restores inherit');
    equal(world.lastCall('setKeySat').args[0], -1, 'turning on restores sat inherit');
});

// 皮肤页行序（用户验收五轮定稿）：色调两组在前、背景图居中、预览收尾。
test('skin hex boxes: editing a bright color drives hue/sat/lift + sliders live (#61)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const hex = world.$('themeHex');
    // 亮黄（本 issue 的动机：比滑条能达到的更亮）→ 反解 (h,s,l) 拆到
    // 三通道：hue 滑条、sat 倍率（clamp 100）、亮度偏移（clamp +50）。
    // hex/滑条是 oninput/onchange 属性式绑定（与产线同款），直调。
    hex.value = '#FFF3B0';
    hex.oninput();
    hex.onchange();
    const last = m => world.native.of(m).pop().args[0];
    const hsl = g.hexToHsl('#FFF3B0');
    equal(last('setThemeHue'), hsl.h, 'hue committed from the hex');
    equal(last('setThemeSat'), 100, 'source saturation lands directly (no base division)');
    equal(last('setThemeL'), 35, 'source lift = hex lightness - 50 (faithful round-trip)');
    equal(world.$('themeHue').value, String(hsl.h), 'hue slider mirrors the edit');
    // 真实打字态（焦点在框上）输入不被合成色回写吃掉；失焦提交后才
    // 收敛为采用色。焦点守卫是防线（mock 里直设 activeElement）。
    const box2 = world.$('themeHex');
    world.doc.activeElement = box2;
    box2.value = '#FFE9A8';
    box2.oninput();
    equal(box2.value, '#FFE9A8', 'typing (focused) is not eaten by the composed echo');
    world.doc.activeElement = null;
    // 滑条拖动 → 色号框实时刷新（oninput → updateThemePreview → refresh）。
    const hueSlider = world.$('themeHue');
    hueSlider.value = '300';
    hueSlider.oninput();
    assert(/^#[0-9A-F]{6}$/.test(hex.value) && hex.value !== '#FFF3B0',
        'hex box refreshes as the slider moves');
});

test('skin hex boxes: invalid input rolls back; follow state composes from the theme group (#61)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    // 非法输入：不提交、回滚为当前合成色。
    const before = world.native.calls.length;
    const hex = world.$('themeHex');
    hex.value = '#GGHHII';
    hex.onchange();
    equal(world.native.calls.length, before, 'garbage hex commits nothing');
    assert(/^#[0-9A-F]{6}$/.test(hex.value), 'garbage rolls back to the composed color');
    // 跟随态：键面色号显示背景组 hue/sat 与键面基准 l 的合成。
    const keyHex = world.$('keyHex');
    const composed = g.feelHexOf('key');
    equal(keyHex.value, composed, 'follow state composes from the theme group');
    // 跟随键盘开关（2026-10-13 改独立开关）：开=继承（亮度本就独立，
    // 开关不动 keyL——与旧色板档位一并清零的行为不同，见新测试）。
    // state 回显：亮度偏移下发后，框显与合成一致；确认值同步（非法
    // 回滚的目标）。
    const state = JSON.parse(JSON.stringify(BASE_STATE));
    state.themeL = 20; state.keyL = -10;
    world.push(state);
    equal(world.$('themeHex').value, g.feelHexOf('theme'),
        'composed color consistent after push');
    // 截限后的实际采用色必须回显（review P3：旧实现提交后仍显示用户
    // 输入的假色）。
    const box = world.$('themeHex');
    box.value = '#FFF3B0';
    box.oninput(); box.onchange();
    equal(box.value, g.feelHexOf('theme'), 'clamped result is echoed back after commit');
    assert(box.value !== '#FFF3B0', 'the unattainable input is not echoed');
});

test('skin page row order: tints, saturations, hex codes, opacity, backgrounds, preview last', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const ids = [...world.doc.querySelectorAll('[data-page="skin"] .row')]
        .map(r => r.querySelector('select[id], input[id], span[id]')?.id)
        .filter(Boolean);
    // #61：每组（色调+饱和度）后跟色号行（swatch span 是行内首个带 id
    // 的元素，随后是 hex input——白名单按首个 id 记）。
    // 2026-10-13 分块：键盘（hue/sat/hex/背景图）→ 键面（跟随开关/
    // hue/sat/hex/不透明度）→ 预览。开关行内首控件是 keyFollow。
    equal(ids, ['themeHue', 'themeSat', 'themeHexSwatch', 'bgImageLight',
        'bgImageDark', 'keyFollow', 'keyHue', 'keySat', 'keyHexSwatch',
        'keyOpacity', 'themePreview'], 'rows follow the agreed order');
});

// 皮肤入口（用户验收五轮）：与其他入口同款 .entry 行（label+chevron），
// 不再是无样式 entry-card。
test('skin entry is a standard entry row with chevron', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const entry = world.doc.querySelector('button[data-target="skin"]');
    assert(entry, 'skin entry button exists');
    assert(entry.className.split(' ').includes('entry'), 'uses the standard .entry class');
    assert(entry.querySelector('.entry-label small'), 'subtitle present');
    assert(entry.querySelector('.entry-chevron'), 'chevron present');
    assert(!world.doc.querySelector('.entry-card'), 'legacy entry-card gone');
});

// 效果预览（用户验收五轮）：亮/暗双板、每板两行键；不透明度与背景图
// base64 经 --pv-key-alpha / --pv-bg-img-* 进预览。
test('preview duo boards render and carry opacity + background image vars', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, keyOpacity: 60,
        bgImageLightSource: 'builtin', bgImageLight: 'QUJD',
        bgImageDarkSource: 'none' });
    const pv = world.$('themePreview');
    const boards = [...pv.querySelectorAll('.tp-board')];
    equal(boards.length, 2, 'light and dark boards');
    boards.forEach(board => {
        equal(board.querySelectorAll('.tp-row').length, 2, 'two key rows per board');
        equal(board.querySelectorAll('.tp-key').length, 8, 'eight keycaps per board');
    });
    equal(pv.style.getPropertyValue('--pv-key-alpha'), '0.6', 'key opacity feeds the preview');
    equal(pv.style.getPropertyValue('--pv-bg-img-light'),
        'url("data:image/jpeg;base64,QUJD")', 'light background image rides into the preview');
    equal(pv.style.getPropertyValue('--pv-bg-img-dark'), 'none', 'dark board stays imageless');
    // 不透明度拖动实时更新预览（不落盘，松手才提交）。
    const slider = world.$('keyOpacity');
    slider.value = '40';
    slider.listeners.find(l => l.type === 'input').handler({ target: slider });
    equal(pv.style.getPropertyValue('--pv-key-alpha'), '0.4', 'opacity drag updates the preview live');
});

test('dictionary operation progress stays in its own card after reopening', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, baseDict: { mode: 'builtin', building: true,
        operation: 'base', stage: 'COPYING', flypy: { installed: true, name: 'shape.dict.yaml' } } });
    equal(world.$('dictBaseBuilding').hidden, false, 'base progress visible');
    equal(world.$('flypyBuilding').hidden, true, 'shape does not pretend to read');
    equal(world.$('btnFlypyPick').disabled, true, 'global operation remains exclusive');
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', operation: 'base',
        stage: 'ACTIVATING', elapsedMs: 500 });
    assert(world.$('dictBaseBuilding').textContent.includes('正在切换词库'), 'cache switch says switching');
    assert(!world.$('dictBaseBuilding').textContent.includes('已编译'), 'cache switch does not pretend to compile');
    world.push({ ...BASE_STATE, baseDict: { mode: 'builtin', building: true,
        operation: 'flypy', stage: 'COPYING' } });
    equal(world.$('dictBaseBuilding').hidden, true, 'base does not pretend to compile shape');
    equal(world.$('flypyBuilding').hidden, false, 'shape progress restored from state');
    world.FeelimeSettings().onEvent({ type: 'dictBaseProgress', operation: 'flypy',
        stage: 'COMPILING', elapsedMs: 12000 });
    equal(world.$('dictBaseBuilding').hidden, true, 'shape event stays out of base');
    assert(world.$('flypyBuilding').textContent.includes('12'), 'shape gets elapsed time');
});

// ---------------------------------------------------------------- runner

test('showPage restores each page scroll offset (issue #51)', () => {
    const world = new SettingsWorld();
    const S = world.FeelimeSettings();
    // 模拟滚动：window.scrollY 由测试直接拨动（fake scroller 无布局）。
    const win = world.sandbox.window;
    S.showPage('input');
    win.scrollY = 640;
    S.showPage('home');
    equal(world.lastScrollTo, [0, 0], 'fresh home starts at top');
    S.showPage('input');
    equal(world.lastScrollTo, [0, 640], 'returning to input restores 640');
    // 新访问过的页从顶部开始：voice 从未记过滚动。
    win.scrollY = 0;
    S.showPage('voice');
    equal(world.lastScrollTo, [0, 0], 'unvisited page starts at top');
});

test('location hash routes to the anchor on load and on change (issue #51)', () => {
    const world = new SettingsWorld();
    const win = world.sandbox.window;
    // 启动消费：hash 已在（外部 deeplink / tile 深链复用同一锚语义）。
    // applyLocationHash 在脚本顶层已跑过一次（hash 为空 → no-op），
    // 这里直接改写再手动派发，覆盖 hashchange 路径。
    win.location.hash = '#keySound';
    assert(world.winListeners && typeof world.winListeners.hashchange === 'function',
        'hashchange listener registered');
    world.winListeners.hashchange();
    assert(world.lastCall('reportPage').args[0] === 'input',
        'anchor routes to its page first');
    equal(win.location.hash, '#keySound', 'focusSetting keeps the anchor');
    // focusSetting 自己写回的 hash 不回环（lastAppliedHash 挡板）。
    const reports = world.native.calls.filter(c => c.name === 'reportPage').length;
    world.winListeners.hashchange();
    equal(world.native.calls.filter(c => c.name === 'reportPage').length, reports,
        'self-written hash does not re-run');
});

test('custom key setting mode round-trips [setting:id] (issue #51)', () => {
    const world = new SettingsWorld();
    const S = world.FeelimeSettings();
    // 表单值 → DSL。
    let draft = { mode: 'setting', setting: 'keySound', t: '声音' };
    equal(S.ckTapFromDraft(draft), '[setting:keySound]', 'draft builds the setting token');
    // DSL → 表单（编辑回填）。
    const parsed = S.ckTapParse('[setting:candidateFont]');
    equal(parsed.mode, 'setting', 'parse recognizes the token');
    equal(parsed.setting, 'candidateFont', 'anchor id kept');
});


// ---- 语言键盘定制（#60 定制按键升级：三级页入口 + 四级页 + 编辑器） ----
test('lang keys: entry page lists keyboards and counts customized keys', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    try {
    equal(world.doc.querySelectorAll('[data-cklang]').length, 7, 'seven language keyboard entries including Shape');
    world.FeelimeSettings().showPage('cklang');
    const kb = world.doc.getElementById('cklangKb');
    const allKeys = kb.querySelectorAll('.ck-lang-key');
    const locked = kb.querySelectorAll('.ck-lang-key-sp');
    equal(allKeys.length - locked.length, 28,
        '26 letters + comma + separator are customizable');
    equal(locked.length, 5, 'locked keys: bs/123/space/cnEn/enter');
    } catch (e) { console.error('STACK', e.stack); throw e; }
});

test('lang keys: editor saves alt + flick slots into langKeys and the pack', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('cklang');
    // 渲染器进入 pinyin（默认）后点 q。
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const qKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'q');
    qKey.click();
    const body = world.doc.getElementById('ckEditBody');
    equal(!!body.querySelector('.ck-lang-lock'), true, 'lock row renders');
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    // 角标 @（编辑器里唯一的 input）。
    const alt = body.querySelector('input');
    alt.value = '@'; fire(alt, 'input');
    // 下滑=动作·复制：类型下拉在第二小节。
    const secs = body.querySelectorAll('.ck-lang-sec');
    equal(secs.length, 2, 'up + down sections');
    const downType = secs[1].querySelector('select');
    downType.value = 'op';
    fire(downType, 'change');
    const secSel = world.doc.getElementById('ckEditBody').querySelectorAll('.ck-lang-sec')[1]
        .querySelectorAll('select');
    const opSel = secSel[secSel.length - 1];
    // fake DOM 的 select 无 options 集合：直接设值触发（选项集由保存
    // 结果断言覆盖——[edit:copy] 只有下拉选 copy 才会合成）。
    opSel.value = 'copy'; fire(opSel, 'change');
    world.$('ckApply').click();
    // 计数与「保存全部」的 JSON 带 langKeys。
    equal(world.doc.getElementById('cklangCount-pinyin').textContent.includes('1'), true,
        'entry count updates');
    world.$('ckSave').click();
    const saved = world.lastCall('saveCustom').args[0];
    const parsed = JSON.parse(saved);
    equal(parsed.langKeys.pinyin.q.alt, '@', 'alt saved');
    equal(parsed.langKeys.pinyin.q.down, '[edit:copy]', 'down slot saved as [edit:x]');
});

// #118/#119 T9 九宫格定制：入口第六行 → 3×3 预览（1-9 可点）→ 编辑器
// （2-9 左右长按符号两输入框；全键上滑/下滑槽；1 键单击槽）→
// ckLangKeys.t9 打包 syms/tap/up/down。
test('t9 keys: preview renders 3x3, editors pack syms/flicks/tap (#118/#119)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const FS = world.FeelimeSettings();
    FS.showPage('cklang');
    world.doc.querySelector('[data-cklang="t9"]').click();
    const kb = world.doc.getElementById('cklangKb');
    // 3×3：九个键格，全部可点编辑（#119 起 1 键也开放）。
    const keys = kb.querySelectorAll('.ck-lang-key');
    equal(keys.length, 9, '3x3 grid renders nine cells');
    equal(kb.querySelectorAll('.ck-lang-key-sp').length, 0, 'no locked cells left');
    const key1 = [...keys].find(el => el.querySelector('.ck-t9-sup')?.textContent === '1');
    equal(key1.tagName, 'BUTTON', '1 key is editable');
    equal(key1.querySelector('.ck-lang-main').textContent, '@#.', '1 key symbol face');
    // 默认符号上键面（2 → —&，与 keyboard.js keySymbols 同源）。
    const key2 = [...keys].find(el => el.querySelector('.ck-t9-sup')?.textContent === '2');
    equal(key2.querySelector('.ck-lang-sub').textContent, '—&',
        'stock syms on the preview');
    equal(key2.querySelector('.ck-lang-main').textContent, 'ABC', 'letter group face');
    // 全表锁定（双份默认表防漂移，codex 清单 9）：3-9 逐键比对。
    const stockT9 = { '3': '（）', '4': '「」', '5': '、：', '6': '；～',
        '7': '《》', '8': '…·', '9': '%/' };
    for (const digit of Object.keys(stockT9)) {
        equal([...keys].find(el => el.querySelector('.ck-t9-sup')?.textContent === digit)
            .querySelector('.ck-lang-sub').textContent, stockT9[digit],
            `settings key ${digit} matches the stock table`);
    }
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    // 点 2 → 编辑器：两输入框（预填默认）+ 上滑/下滑两槽（#119）。
    key2.click();
    let body = world.doc.getElementById('ckEditBody');
    const inputs = body.querySelectorAll('.ck-t9-field input');
    equal(inputs.length, 2, 'letter keys keep two symbol inputs');
    equal(inputs[0].value, '—', 'left input prefills the stock symbol');
    inputs[0].value = '¥'; fire(inputs[0], 'input');
    inputs[1].value = '€'; fire(inputs[1], 'input');
    let secs = body.querySelectorAll('.ck-lang-sec');
    equal(secs.length, 2, 'up/down slots render for letter keys');
    // 上滑槽 → 文本「↑」：切型别会整表重建，syms 草稿要活着。
    let upSel = secs[0].querySelector('select');
    upSel.value = 'text'; fire(upSel, 'change');
    body = world.doc.getElementById('ckEditBody');
    equal(body.querySelectorAll('.ck-t9-field input')[0].value, '¥',
        'symbol inputs survive the slot rebuild');
    const upText = world.$('ckText');
    upText.value = '↑'; fire(upText, 'input');
    world.$('ckApply').click();
    equal(world.doc.getElementById('cklangCount-t9').textContent.includes('1'), true,
        'entry count updates');
    // 键面即时刷新 + 打包 langKeys.t9.syms/up（apply 触发 renderLangKb
    // 重建，旧元素引用失效——重新查询）。
    equal([...world.doc.getElementById('cklangKb').querySelectorAll('.ck-lang-key')]
        .find(el => el.querySelector('.ck-t9-sup')?.textContent === '2')
        .querySelector('.ck-lang-sub').textContent, '¥€',
        'preview refreshes after apply');
    world.$('ckSave').click();
    let parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.t9['2'].syms.join(''), '¥€', 'syms packed into langKeys.t9');
    equal(parsed.langKeys.t9['2'].up, '↑', 'flick-up packed into langKeys.t9');
    // 1 键：单击/上滑/下滑三槽，单击默认摘要=符号行。
    world.doc.querySelector('[data-cklang="t9"]').click();
    [...world.doc.getElementById('cklangKb').querySelectorAll('.ck-lang-key')]
        .find(el => el.querySelector('.ck-t9-sup')?.textContent === '1').click();
    body = world.doc.getElementById('ckEditBody');
    secs = body.querySelectorAll('.ck-lang-sec');
    equal(secs.length, 3, 'key 1 edits tap/up/down');
    equal(secs[0].querySelector('.ck-lang-sec-cur').textContent, '默认 · 符号行',
        'tap default summary is the symbol row');
    const tapSel = secs[0].querySelector('select');
    tapSel.value = 'combo'; fire(tapSel, 'change');
    world.$('ckApply').click();
    world.$('ckSave').click();
    parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.t9['1'].tap, '[ctrl+s]', 'key 1 tap packed');
    equal(parsed.langKeys.t9['1'].syms, undefined, 'key 1 never carries syms');
    equal([...world.doc.getElementById('cklangKb').querySelectorAll('.ck-lang-key')]
        .find(el => el.querySelector('.ck-t9-sup')?.textContent === '1')
        .classList.contains('ck-lang-custom'), true, 'key 1 marked customized');
    // 空槽拒绝（左右符号必填——弹层拆行假设中行恒三格）。apply 不触发
    // saveCustom，断言走错误文案+弹窗仍开+预览未变（codex review P2：
    // 读 lastCall 是上一次保存的假阳性——变异校验条件后旧断言仍过）。
    world.doc.querySelector('[data-cklang="t9"]').click();
    [...world.doc.getElementById('cklangKb').querySelectorAll('.ck-lang-key')]
        .find(el => el.querySelector('.ck-t9-sup')?.textContent === '3').click();
    const badInputs = world.doc.getElementById('ckEditBody')
        .querySelectorAll('.ck-t9-field input');
    badInputs[0].value = ''; fire(badInputs[0], 'input');
    badInputs[1].value = 'x'; fire(badInputs[1], 'input');
    world.$('ckApply').click();
    equal(world.doc.getElementById('ckEditNote').textContent,
        '左右符号都必填（1-3 个字符）', 'empty slot shows the required error');
    equal(world.doc.getElementById('ckModal').hidden, false, 'editor stays open on error');
    equal([...world.doc.getElementById('cklangKb').querySelectorAll('.ck-lang-key')]
        .find(el => el.querySelector('.ck-t9-sup')?.textContent === '3')
        .querySelector('.ck-lang-sub').textContent, '（）',
        'key 3 preview untouched by the rejected apply');
    world.$('ckModalCancel').click();
    // 恢复默认：整页 reset 删 langKeys.t9 后保存 → 包里 t9 段消失。
    world.confirm = () => true;
    world.doc.getElementById('cklangReset').click();
    world.$('ckSave').click();
    const resetPack = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(resetPack.langKeys && resetPack.langKeys.t9, undefined,
        'page reset drops the t9 table from the pack');
});

test('lang keys: corner-mark checkbox links flick-up to the mark (altAsUp)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('cklang');
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const qKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'q');
    qKey.click();
    let body = world.doc.getElementById('ckEditBody');
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    // 角标 € → 勾「上滑直接输入角标内容」→ 上滑槽=文本:€（裸文本 DSL）。
    const alt = body.querySelector('input');
    alt.value = '€'; fire(alt, 'input');
    let cb = [...body.querySelectorAll('input')].find(el => el.type === 'checkbox');
    equal(cb.checked, false, 'unchecked while flick-up is keyboard default');
    cb.checked = true; fire(cb, 'change');
    world.$('ckApply').click();
    world.$('ckSave').click();
    let parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.q.up, '€', 'flick-up saves as the literal mark');
    equal(parsed.langKeys.pinyin.q.alt, '€', 'corner mark saved');
    // 重开：勾选态派生（up 文本 == 角标）；改角标 → 上滑跟随。
    qKey.click();
    body = world.doc.getElementById('ckEditBody');
    cb = [...body.querySelectorAll('input')].find(el => el.type === 'checkbox');
    equal(cb.checked, true, 'derived check on reopen');
    const alt2 = body.querySelector('input');
    alt2.value = '℃'; fire(alt2, 'input');
    world.$('ckApply').click();
    world.$('ckSave').click();
    parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.q.up, '℃', 'flick-up follows the mark');
    // 手动改上滑文本（联动断开，codex review P2 两连）：手动值必须胜出
    // ——ckBuildAction 的 text 监听捕获 d.up 对象，联动若替换对象则
    // 手动编辑写进孤儿丢失；派生勾选态必须原地弹起。
    qKey.click();
    body = world.doc.getElementById('ckEditBody');
    // text 型控件 id 恒 ckText（ckBuildAction）且 modal 内唯一。
    let upText = world.$('ckText');
    equal(!!upText, true, 'text input renders while linked');
    upText.value = '¥';
    // 两个 input listener（ckBuildAction 的 d.text 写入 + 派生刷新）都要跑
    upText.listeners.filter(l => l.type === 'input').forEach(l => l.handler());
    const cbManual = [...body.querySelectorAll('input')].find(el => el.type === 'checkbox');
    equal(cbManual.checked, false, 'manual edit drops the derived check in place');
    world.$('ckApply').click();
    world.$('ckSave').click();
    parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.q.up, '¥', 'manual flick-up text wins over the link');
    // 取消勾选 → 上滑回键盘默认（不落字段）。
    qKey.click();
    body = world.doc.getElementById('ckEditBody');
    cb = [...body.querySelectorAll('input')].find(el => el.type === 'checkbox');
    cb.checked = false; fire(cb, 'change');
    world.$('ckApply').click();
    world.$('ckSave').click();
    parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.q.up, undefined, 'uncheck falls back to keyboard default');
    equal(parsed.langKeys.pinyin.q.alt, '℃', 'mark untouched by uncheck');
});

test('lang keys: deep-link edit keeps existing customizations (codex review P1)', () => {
    // 预置：英文键盘 w 已定制 + 空三行（native state 推送的真值）。
    const preset = { version: 1, rows: [[], [], []],
        langKeys: { english: { w: { alt: '$', up: '$' } } } };
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE,
        custom: { enabled: true, summary: '已定制 1 个键', json: JSON.stringify(preset) } });
    // 深链直进语言键盘页（不经 ckEnter，ckRows 仍 null）：修复前保存
    // 整包 rows 被保底成 []、langKeys 只剩本次编辑——旧定制被覆盖丢。
    world.FeelimeSettings().showPage('cklang');
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const qKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'q');
    qKey.click();
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const alt = world.doc.getElementById('ckEditBody').querySelector('input');
    alt.value = '€'; fire(alt, 'input');
    world.$('ckApply').click();
    world.$('ckSave').click();
    const parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.english.w.up, '$', 'other layouts survive a deep-link edit');
    equal(parsed.langKeys.pinyin.q.alt, '€', 'the new edit saves too');
});

test('lang keys: none slot saves as empty string (gesture off)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('cklang');
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const lKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'l');
    lKey.click();
    const secs = world.doc.querySelectorAll('#ckEditBody .ck-lang-sec');
    const fire2 = (el, type) => el.listeners.find(l => l.type === type).handler();
    const upType = secs[0].querySelector('select');
    upType.value = 'none';
    fire2(upType, 'change');
    world.$('ckApply').click();
    world.$('ckSave').click();
    const parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.l.up, '', 'off slot persists as empty string');
});


test('lang keys: every slot type renders inputs without undefined values', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('cklang');
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const hKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'h');
    hKey.click();
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    // 上滑槽遍历全部类型：每个类型重建后所有 input.value 都不得是
    // "undefined"（缺省字段没建时的典型症状，真机验收实录）。
    for (const mode of ['text', 'open', 'setting', 'panel', 'single', 'combo', 'op', 'advanced', 'none', 'def']) {
        const body = world.doc.getElementById('ckEditBody');
        const typeSel = body.querySelectorAll('.ck-lang-sec')[0].querySelector('select');
        typeSel.value = mode;
        fire(typeSel, 'change');
        const rebuilt = world.doc.getElementById('ckEditBody');
        rebuilt.querySelectorAll('input').forEach(input => {
            if (String(input.value) === 'undefined') {
                throw new Error('slot type ' + mode + ' rendered undefined in input');
            }
        });
    }
    // 关闭态回填：保存 none 后重开编辑器，类型应显示「关闭」而非「文本」。
    const body2 = world.doc.getElementById('ckEditBody');
    const s = body2.querySelectorAll('.ck-lang-sec')[0].querySelector('select');
    s.value = 'none'; fire(s, 'change');
    world.$('ckApply').click();
    world.$('ckSave').click();
    const parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.h.up, '', 'none saved as empty string');
});

// #66：语言键盘槽位选「组合」后点修饰键，参数区必须仍是组合控件。
// 回归对象是重绘漏传槽位草稿——错误版本会渲染成「高级」DSL 框，
// 用户在 DSL 框里的输入写进外层草稿、保存时被静默丢弃。
test('lang keys: mod-chip tap keeps combo controls in the slot (#66)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('cklang');
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const hKey = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => el.querySelector('.ck-lang-main').textContent === 'h');
    hKey.click();
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const upSec = () => world.doc.querySelectorAll('.ck-lang-sec')[0];
    const upSel = upSec().querySelector('select');
    upSel.value = 'combo'; fire(upSel, 'change');
    // 上下滑各有一套控件：断言全部限定在槽位 section 内。
    const comboChips = () => [...upSec().querySelectorAll('.ck-seg .ck-seg-btn')];
    equal(comboChips().length, 4, 'four modifier chips before any tap');
    // 多次增删修饰键：每次重绘都不得退化成高级 DSL 框。
    fire(comboChips().find(b => b.textContent === 'Alt'), 'click');
    equal(comboChips().length, 4, 'mod chips survive the first re-render');
    equal(upSec().querySelectorAll('select').length, 2, 'type select + key select present');
    equal(upSec().querySelector('input'), null, 'no DSL input rendered');
    fire(comboChips().find(b => b.textContent === 'Shift'), 'click');
    equal(comboChips().length, 4, 'mod chips survive the second re-render');
    // 键位下拉仍可选且写进槽位草稿（不是外层）。
    const keySel = upSec().querySelectorAll('select')[1];
    keySel.value = 'z';
    fire(keySel, 'change');
    // 选中态跟随：Alt/Shift 高亮、Ctrl 保持默认选中。
    const selected = comboChips().filter(b => b.classList.contains('selected'))
        .map(b => b.textContent).sort().join(',');
    equal(selected, 'Alt,Ctrl,Shift', 'modifier selection state tracked');
    world.$('ckApply').click();
    world.$('ckSave').click();
    const parsed = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(parsed.langKeys.pinyin.h.up, '[ctrl+alt+shift+z]', 'combo saved with all mods');
    equal(parsed.langKeys.pinyin.h.down, undefined, 'down slot untouched');
});

test('lang keys preview: left key and punct alt mirror the real keyboard (排版验收)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const S = world.FeelimeSettings();
    const leftKeyLabel = () => {
        const rows = [...world.doc.querySelectorAll('#cklangKb .ck-lang-row')];
        return rows[2].firstElementChild.textContent;
    };
    // 中文键盘第三行左键=分词；英文/法俄=Shift 图标（真机 isChineseMode
    // 分支，验收实录预览恒画「分词」与真机不符）。
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    equal(leftKeyLabel(), '分词', 'pinyin row-3 left key is the split key');
    world.doc.querySelector('[data-cklang="english"]').click();
    equal(leftKeyLabel(), '\u21e7', 'english row-3 left key is the shift icon');
    // 标点槽默认角标=「。」（真机中文态主「，」+顶角标「。」；预览旧版
    // 角标为空）。
    world.doc.querySelector('[data-cklang="pinyin"]').click();
    const punct = [...world.doc.querySelectorAll('#cklangKb .ck-lang-key')]
        .find(el => {
            const main = el.querySelector('.ck-lang-main');
            return main && main.textContent === '，';
        });
    equal(punct && punct.querySelector('.ck-lang-sub').textContent, '。',
        'punct slot default alt is 。');
});

test('custom keys: disabled symbol table keeps its settings entry (#125)', () => {
    const world = new SettingsWorld();
    const S = world.FeelimeSettings();
    const card = () => world.doc.getElementById('ckSymCard');
    // BASE_STATE 的开关默认关：先推 enabled=true 再断言可见。
    const on = JSON.parse(JSON.stringify(BASE_STATE));
    on.custom.enabled = true;
    world.push(on);
    equal(card().hidden, false, 'entry visible while enabled');
    // 关闭（state 回推驱动，与开关 change→桥→回推同链）。
    const state = JSON.parse(JSON.stringify(BASE_STATE));
    state.custom.enabled = false;
    world.push(state);
    equal(card().hidden, false, 'disabled table remains reachable to turn it back on');
    const state2 = JSON.parse(JSON.stringify(BASE_STATE));
    state2.custom.enabled = true;
    world.push(state2);
    equal(card().hidden, false, 'entry back when re-enabled');
    // 开关本体随符号页（首页不再承载）。
    S.showPage('cksymbol');
    const host = world.doc.getElementById('customEnabled').closest('.page');
    equal(host.dataset.page, 'cksymbol', 'the switch lives on the symbol page');
});

test('custom keys: save bar lives on the two editor pages only (分页保存裁定)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const S = world.FeelimeSettings();
    const bar = world.doc.getElementById('ckSaveBar');
    const pageOf = el => el && el.parentElement && el.parentElement.dataset
        && el.parentElement.dataset.page;
    S.showPage('customkeys');
    equal(pageOf(bar), 'cksymbol', 'home does not host the save bar (initial home entry)');
    S.showPage('cksymbol');
    equal(pageOf(bar), 'cksymbol', 'symbol page hosts it');
    S.showPage('cklang');
    equal(pageOf(bar), 'cklang', 'lang page hosts it');
    S.showPage('customkeys');
    equal(pageOf(bar), 'cklang', 'back on home the bar stays with the last editor page');
    equal(world.doc.querySelector('[data-i18n="ck.save"]').textContent, '保存',
        'button label is just 保存 now');
    // #116：数字九宫格符号栏页也属于编辑页家族（CK_FAMILY 曾漏登——
    // 页面能进但保存条不跟随、脏态离开确认失效，codex review P1）。
    S.showPage('cknumpadstrip');
    equal(pageOf(bar), 'cknumpadstrip', 'numpad strip page hosts the save bar');
    S.showPage('home');
    equal(pageOf(bar), 'cknumpadstrip', 'leaving the family keeps the bar on the last editor page');
});

test('custom keys: dirty survives a family round-trip; home no longer resets it (验收反馈)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.FeelimeSettings().showPage('customkeys');
    // 经编辑器真实路径置脏（ckDirty 是 let，不进 vm 全局——脏态以
    // 保存条 DOM 为载体断言）。
    const g = world.sandbox;
    g.ckOpenNew(0);
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const tInput = g.document.getElementById('ckT');
    tInput.value = '脏键'; fire(tInput, 'input');
    g.document.getElementById('ckApply').click();
    equal(g.document.getElementById('ckDirtyHint').hidden, false, 'edit marks dirty');
    // 子页改完 → 回首页：脏标保留（旧实现回首页即清，未保存改动失去
    // 「保存全部」引导，退出即丢）。
    world.FeelimeSettings().showPage('customkeys');
    equal(g.document.getElementById('ckDirtyHint').hidden, false,
        'dirty keeps glowing after returning to the home');
});

test('custom keys: entering the symbol page syncs the advanced box with the live draft (验收主诉)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    world.FeelimeSettings().showPage('customkeys');
    // 编辑器改动（草稿变、textarea 未刷新——旧实现进页不投影，「高
    // 级」看到的不是当前实际）。
    g.ckOpenNew(0);
    const fire = (el, type) => el.listeners.find(l => l.type === type).handler();
    const tInput = g.document.getElementById('ckT');
    tInput.value = '投影键'; fire(tInput, 'input');
    g.document.getElementById('ckApply').click();
    world.FeelimeSettings().showPage('cksymbol');
    assert(world.$('customJson').value.includes('投影键'),
        'advanced textarea reflects the draft after entering the page');
    // 进页补一轮渲染（真机语义：首次渲染发生在 hidden 容器里
    // clientWidth=0、行缩放 fit 全跳过——进页重渲才恢复「行缩放进
    // 容器」约束；mock 无布局，以 DOM 反映新草稿作载体断言）。
    assert(g.document.getElementById('ckRowList').textContent.includes('投影键'),
        'entering the page re-renders the rows (the fit carrier on real devices)');
});

test('custom keys: hand-edited JSON is absorbed on page entry, not clobbered by the projection', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const g = world.sandbox;
    world.FeelimeSettings().showPage('customkeys');
    world.FeelimeSettings().showPage('cksymbol');
    // 用户在「高级」手改（≠ 当前投影）→ 离开再进：先吸收进草稿，
    // 不被投影覆盖；吸收结果经「保存全部」的桥参数断言（草稿变量
    // 是 let 不进 vm 全局）。
    world.$('customJson').value = JSON.stringify({
        version: 1,
        rows: [[{ t: '手改', tap: '手改' }], [], []],
        langKeys: { pinyin: { h: { up: 'hi' } } },
    });
    world.FeelimeSettings().showPage('customkeys');
    world.FeelimeSettings().showPage('cksymbol');
    assert(world.$('customJson').value.includes('手改'),
        'textarea keeps the hand-edited content');
    world.$('ckSave').click();
    const saved = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(saved.rows[0][0].t, '手改', 'hand-edited rows absorbed into the draft');
    equal(saved.langKeys.pinyin.h.up, 'hi', 'hand-edited langKeys absorbed');
});

test('custom keys: bad JSON in the advanced box is rejected without touching the bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    world.$('customJson').value = '{broken';
    world.$('btnSaveCustom').click();
    equal(world.native.of('saveCustom').length, 0, 'no saveCustom call on bad JSON');
    assert(world.$('customNote').textContent.length > 0, 'rejection is surfaced in the note');
    // 修好后再存：同一条统一链落盘。
    world.$('customJson').value = JSON.stringify({
        version: 1, rows: [[{ t: '好', tap: '好' }], [], []],
    });
    world.$('btnSaveCustom').click();
    const saved = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(saved.rows[0][0].t, '好', 'fixed JSON saves through the unified chain');
});

// failed 快照必须在【全部】test() 之后（曾放在文件中部 runner 注释
// 处：此后追加的测试失败不进统计、exit 0 假绿——2026-10-12 新增尾部
test('focusin scroll: toggles stay put, editable inputs center (#83)', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const docListeners = world.sandbox.document.listeners;
    const focusin = docListeners.find(l => l.type === 'focusin').handler;
    const cb = world.$('associationOn');
    cb._scrollIntoView = null;
    focusin({ target: cb });
    assert(cb._scrollIntoView === null, 'checkbox focus must not scroll the page');
    const input = world.$('settingsSearch');
    input._scrollIntoView = null;
    focusin({ target: input });
    assert(input._scrollIntoView, 'editable input still centers for IME avoidance');
    input.readOnly = true;
    input._scrollIntoView = null;
    focusin({ target: input });
    assert(input._scrollIntoView === null, 'readonly inputs do not scroll');
});

test('ASR idle unloading defaults off and is controlled by native state', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, asr: {} });
    const toggle = world.$('asrIdleUnload');
    assert(!toggle.checked, 'default off');
    toggle.checked = true;
    toggle.listeners.find(listener => listener.type === 'change').handler({ target: toggle });
    equal(world.lastCall('setAsrIdleUnload').args, [true, world.token], 'bridge token and value');
    world.push({ ...BASE_STATE, asr: { idleUnload: false } });
    assert(!toggle.checked, 'native value wins');
    world.push({ ...BASE_STATE, uiLanguage: 'en', uiLocale: 'en', asr: { idleUnload: true } });
    assert(toggle.checked, 'native enabled');
    assert(world.doc.querySelector('[data-i18n="voice.asr.idleUnloadHint"]').textContent.includes('5 minutes'), 'English hint');
});

test('TinyASR selects its own source, only shows the selected pack and copies its upstream link', () => {
    const world = new SettingsWorld();
    const pack = { id: 'tinyasr-zh', title: 'TinyASR', state: 'missing', sizeBytes: 49000000,
        downloadBytes: 37000000, links: { modelscope: 'https://example.org/zh.tzf.gz' } };
    world.push({ ...BASE_STATE, models: [...BASE_STATE.models, pack], asr: {
        engine: 'tinyasr', tinySource: 'auto', tinyLanguage: 'zh-Hans', tinyLanguages: ['zh-Hans', 'zh-Hant', 'no-Bokmål']
    } });
    equal(world.$('asrEngine').value, 'tinyasr', 'engine');
    equal(world.$('tinyOptions').hidden, false, 'options visible');
    const streaming = world.$('tinyStreaming');
    equal(streaming.checked, false, 'existing installations default to final only');
    streaming.checked = true;
    streaming.listeners.find(l => l.type === 'change').handler({ target: streaming });
    equal(world.lastCall('setTinyStreaming').args, [true, world.token], 'streaming opt-in');
    equal(world.$('btnOpenModelSources').hidden, true, 'legacy sources hidden');
    equal(world.$('asrModeRow').hidden, true, 'integrated mode');
    const row = world.doc.querySelector('.model[data-id="tinyasr-zh"]');
    equal(row.hidden, false, 'active pack');
    row.querySelector('[data-action="import"]').click();
    equal(world.lastCall('openModelDocument').args, ['tinyasr-zh', world.token], 'pick gzip for pack');
    world.$('tinyMs').click();
    equal(world.lastCall('copyText').args, [pack.links.modelscope, world.token], 'copy actual link');
    world.$('tinySource').value = 'huggingface';
    world.$('tinySource').listeners.find(l => l.type === 'change').handler();
    equal(world.lastCall('setTinyAsr').args, ['zh-Hans', 'huggingface', world.token], 'save source');
    world.push(BASE_STATE);
    equal(world.$('tinyOptions').hidden, true, 'options hidden after switching back');
    streaming.checked = false;
    world.push({ ...BASE_STATE, asr: { engine: 'tinyasr', tinyStreaming: true } });
    equal(streaming.checked, true, 'saved streaming choice restored');
    world.push(BASE_STATE);
    equal(world.$('btnOpenModelSources').hidden, false, 'legacy source restored');
});

test('ASR dropdowns preserve choices and explain effective fallback', () => {
    const world = new SettingsWorld();
    const base = { ...BASE_STATE, asr: { engine: 'xasr', mode: 'final_only', modeSelection: 'auto', engineReady: true, hotwords: 'GPU:12' } };
    world.push(base);
    equal(world.$('asrEngine').value, 'xasr', 'saved version');
    equal(world.$('asrMode').value, 'auto', 'automatic choice remains automatic');
    assert(world.$('asrModeHint').textContent.includes('下载流式模型'), 'streaming is optional');
    world.$('asrEngine').value = 'default';
    world.$('asrEngine').listeners.find(l => l.type === 'change').handler({ target: world.$('asrEngine') });
    equal(world.lastCall('setAsrEngine').args, ['default', world.token], 'authenticated version change');
    world.$('asrMode').value = 'streaming_only';
    world.$('asrMode').listeners.find(l => l.type === 'change').handler({ target: world.$('asrMode') });
    equal(world.lastCall('setAsrRecognitionMode').args, ['streaming_only', world.token], 'authenticated mode change');
    world.push({ ...base, asr: { ...base.asr, engineReady: false } });
    assert(world.$('asrEngineHint').textContent.includes('请下载') && !world.$('asrEngineHint').textContent.includes('当前使用'), 'missing X-ASR prompts download without assuming a legacy bundle');
    world.push({ ...base, asr: { ...base.asr, engineLoadFailed: true } });
    assert(world.$('asrEngineHint').textContent.includes('加载失败'), 'load failure explained');
    world.push({ ...base, asr: { engine: 'default', mode: 'final_only' } });
    assert(world.$('hotwordsSummary').textContent.includes('暂不生效'), 'Standard sentence-only hotword limitation');
    world.push({ ...base, asr: { engine: 'xasr', engineReady: true, mode: 'final_only' } });
    assert(!world.$('hotwordsSummary').textContent.includes('暂不生效'), 'X-ASR sentence-only supports hotwords');
});

test('hotword rows restore optional weights, preserve dirty edits and keep disabled words', () => {
    const world = new SettingsWorld();
    const state = { ...BASE_STATE, asr: { hotwords: 'GPU\nClaude:12', hotwordsEnabled: true } };
    world.push(state);
    let rows = world.$('hotwordRows').querySelectorAll('.hotword-edit-row');
    equal(rows.length, 2, 'one row per word');
    equal(rows[0].querySelector('.hotword-weight').value, '', 'empty weight stays default');
    equal(rows[1].querySelector('.hotword-weight').value, '12', 'explicit weight restored');
    const word = rows[0].querySelector('.hotword-word'); word.value = 'OpenGL';
    word.listeners.find(l => l.type === 'input').handler({ target: word });
    world.push({ ...state, asr: { ...state.asr, itn: true } });
    equal(world.$('hotwordRows').querySelector('.hotword-word').value, 'OpenGL', 'state pushes preserve an unsaved row');
    world.$('hotwordsEnabled').checked = false;
    world.$('hotwordsEnabled').listeners.find(l => l.type === 'change').handler({ target: world.$('hotwordsEnabled') });
    equal(world.lastCall('setAsrHotwordsEnabled').args, [false, world.token], 'master switch does not erase list');
    world.push({ ...state, asr: { ...state.asr, hotwordsEnabled: false } });
    assert(world.$('hotwordsEditor').hidden, 'disabled editor collapsed');
    equal(world.$('hotwords').value, 'OpenGL\nClaude:12', 'draft words retained');
    world.$('btnAddHotword').click();
    equal(world.$('hotwordRows').querySelectorAll('.hotword-edit-row').length, 3, 'add row');
});

test('late autosave receipts do not replace a newer hotword list', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, asr: { hotwords: 'First:12' } });
    world.$('hotwords').value = 'First:15'; world.$('btnSaveAsr').click();
    world.$('hotwords').value = 'Second:10'; world.$('btnSaveAsr').click();
    world.FeelimeSettings().onEvent({ type: 'asrNote', message: '已保存', hotwords: 'First:15', submittedHotwords: 'First:15' });
    equal(world.$('hotwords').value, 'Second:10', 'stale receipt cannot replace the newer draft');
    world.FeelimeSettings().onEvent({ type: 'asrNote', message: '已保存', hotwords: 'Second:10', submittedHotwords: 'Second:10' });
    equal(world.$('hotwords').value, 'Second:10', 'matching receipt accepted');
});

test('a model without an official archive hides the import action', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, models: [
        { id: 'xasr-zh-en', title: 'X-ASR 引擎语音模型（X-ASR 流式 + 整句）', sizeBytes: 412167526,
            downloadBytes: 357586085, importable: false, state: 'missing' },
        { id: 'm-stream', title: '流式语音识别（中英）', sizeBytes: 122577743, state: 'missing' },
    ] });
    const set = world.doc.querySelector('.model[data-id="xasr-zh-en"]');
    equal(set.querySelector('[data-action="import"]').hidden, true, 'nothing to pick: import hidden');
    equal(set.querySelector('[data-action="download"]').hidden, false, 'download stays');
    // Older bridges do not send the flag: import stays available unless it is explicitly false.
    equal(world.doc.querySelector('.model[data-id="m-stream"] [data-action="import"]').hidden, false, 'importable models keep it');
});

test('the default plan renders as one card: Download and Delete act on the set, members are only import targets', () => {
    const world = new SettingsWorld();
    const MB = 1048576;
    const member = (id, title, state, extra = {}) => ({ id, title, state, sizeBytes: 50 * MB, downloadBytes: 50 * MB, ...extra });
    const set = (state, members, extra = {}) => ({
        id: 'default-set', title: '标准引擎语音模型（流式识别 + 整句纠错 + 标点）',
        sizeBytes: 150 * MB, downloadBytes: 150 * MB, importable: true, state, ready: 1, members, ...extra,
    });
    const members = [
        member('streaming-zipformer-bilingual-zh-en', '流式语音识别（中英）', 'installed'),
        member('paraformer-zh-small', '整句纠错识别', 'missing'),
        member('offline-punct-zh-en', '中英标点恢复', 'missing'),
    ];
    world.push({ ...BASE_STATE, models: [set('partial', members, { downloadBytes: 100 * MB })] });
    // 三件只出一张卡，不再各占一行。
    equal(world.doc.querySelectorAll('#modelRows .model').length, 1, 'single card');
    const row = world.doc.querySelector('.model[data-id="default-set"]');
    equal(row.querySelector('.model-name').textContent, '标准引擎语音模型（流式识别 + 整句纠错 + 标点）', 'set title from the bridge');
    equal(row.querySelector('.model-size').textContent, '150.0 MB', 'installed size');
    equal(row.querySelector('.model-status').textContent, '部分就绪（1/3）', 'partial copy');
    const actions = ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'));
    equal(actions[0].hidden, false, 'download visible');
    actions[0].click();
    world.$('kbConfirmOk').click();
    equal(world.lastCall('downloadModel').args, ['default-set', 'auto', world.token], 'download targets the set id');
    // 已经下下来的一件可以删掉腾空间（原来三张卡各自能删）。
    equal(actions[2].hidden, false, 'remove shown when a downloaded member exists');
    equal(actions[3].textContent, '导入单个模型', 'import label names the set behaviour');

    // 成员列表默认收起，只用来挑单个模型导入；整套本身没有「一包导入」。
    const list = row.querySelector('.model-members');
    equal(list.hidden, true, 'members collapsed');
    equal(list.querySelectorAll('.model-member').length, 3, 'one row per member');
    equal(list.querySelector('[data-member-id="streaming-zipformer-bilingual-zh-en"] .model-status').textContent, '已下载，校验通过', 'installed member copy');
    equal(list.querySelector('[data-member-id="streaming-zipformer-bilingual-zh-en"] .model-status').className, 'model-status ok', 'installed member style');
    equal(list.querySelector('[data-member-id="paraformer-zh-small"] .model-status').textContent, '未下载（约 50.0 MB）', 'missing member copy');
    actions[3].click();
    equal(world.native.of('openModelDocument').length, 0, 'the set itself is never imported');
    equal(list.hidden, false, 'members expanded');
    list.querySelector('[data-member-id="paraformer-zh-small"] [data-action="import"]').click();
    equal(world.lastCall('openModelDocument').args, ['paraformer-zh-small', world.token], 'member import targets the member');

    // 下载中：整套一个进度条，进度行点名正在下的那一件。
    world.push({ ...BASE_STATE, models: [set('downloading', [
        members[0], member('paraformer-zh-small', '整句纠错识别', 'downloading'), members[2],
    ])] });
    equal(row.querySelector('.model-status').textContent, '下载中 0%', 'downloading copy');
    // 整套自己在下时成员行不给导入入口（点了也只会被拒）。
    equal(list.querySelectorAll('[data-action="import"]').length, 0, 'no member import while the set is busy');
    equal(['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[1].hidden, false, 'cancel visible');
    ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[1].click();
    equal(world.lastCall('cancelModelDownload').args, [world.token], 'cancel token');
    // 进度事件自带正在下的成员名：不靠页面状态去猜（状态推送和进度事件走两条通道，会乱序）。
    world.FeelimeSettings().onEvent({ type: 'modelProgress', id: 'default-set', percent: 40, doneBytes: 60 * MB, totalBytes: 150 * MB, member: '整句纠错识别' });
    equal(row.querySelector('.progress').firstElementChild.style.width, '40%', 'one bar for the set');
    equal(row.querySelector('.model-status').textContent, '下载中 40%（60.0 MB / 150.0 MB） · 整句纠错识别', 'set percent names the member in flight');
    world.push({ ...BASE_STATE, models: [set('downloading', [
        members[0], member('paraformer-zh-small', '整句纠错识别', 'downloading'), members[2],
    ])] });
    equal(row.querySelector('.model-status').textContent, '下载中 40% · 整句纠错识别', 'state re-push keeps percent and member name');
    // 整套的进度事件不带成员自己的百分比，成员行不能显示假的 0%。
    equal(row.querySelector('[data-member-id="paraformer-zh-small"] .model-status').textContent, '下载中…', 'member row copy');
    world.FeelimeSettings().onEvent({ type: 'modelImportStatus', id: 'offline-punct-zh-en', status: 'validating' });
    equal(row.querySelector('[data-member-id="offline-punct-zh-en"] .model-status').textContent, '正在验证模型文件…', 'member import status reaches the member row');

    // 全部就绪：删除删的是整套。
    world.push({ ...BASE_STATE, models: [set('installed', members.map(m => ({ ...m, state: 'installed' })), { ready: 3 })] });
    equal(row.querySelector('.model-status').textContent, '已下载，校验通过', 'installed copy');
    const installedActions = ['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'));
    equal(installedActions[0].hidden, true, 'download hidden when installed');
    equal(installedActions[2].hidden, false, 'remove visible');
    installedActions[2].click();
    equal(world.lastCall('deleteModel').args, ['default-set', world.token], 'delete targets the set id');

    // 整套级别的失败（下到一半换网）显示在整套卡片上。
    world.push({ ...BASE_STATE, models: [set('partial', members, { downloadBytes: 100 * MB, errorCode: 'MODEL_NETWORK_CHANGED', errorDetail: '' })] });
    equal(row.querySelector('.model-status').textContent, '网络已变化，下载已暂停；请重新确认后重试。', 'set error copy');
    equal(row.querySelector('.model-status').className, 'model-status bad', 'set error style');

    // 部分就绪但下下来的那件是随包提供的：没有可删的下载副本。
    world.push({ ...BASE_STATE, models: [set('partial', [
        { ...members[0], state: 'built_in' }, members[1], members[2],
    ])] });
    equal(['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[2].hidden, true, 'remove hidden when the ready member is bundled');

    // 某个成员导入失败（三件其实都在）：卡片点名是哪一件，成员行照常显示错误。
    const failed = { ...members[1], state: 'installed', errorCode: 'MODEL_IMPORT_FAILED', errorDetail: 'bad zip' };
    world.push({ ...BASE_STATE, models: [set('installed', [members[0], failed, { ...members[2], state: 'installed' }],
        { ready: 3, errorCode: 'MODEL_IMPORT_FAILED', errorDetail: 'bad zip', errorMember: 'paraformer-zh-small' })] });
    equal(row.querySelector('.model-status').textContent,
        '整句纠错识别：模型导入失败，请检查官方归档格式后重试。 bad zip', 'member error names the member');
    equal(row.querySelector('.model-status').className, 'model-status bad', 'member error style on the card');
    equal(row.querySelector('[data-member-id="paraformer-zh-small"] .model-status').textContent,
        '模型导入失败，请检查官方归档格式后重试。 bad zip', 'member row keeps its own error');
    equal(['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[0].hidden, false, 'redownload offered to repair the member');

    // 英文界面照常。
    world.push({ ...BASE_STATE, uiLanguage: 'en', uiLocale: 'en', models: [set('partial', members, { downloadBytes: 100 * MB })] });
    equal(row.querySelector('.model-status').textContent, 'Partly ready (1/3)', 'English partial copy');
    equal(['download', 'cancel', 'remove', 'import'].map(action => row.querySelector('[data-action="' + action + '"]'))[3].textContent, 'Import one model', 'English import label');
});

test('background resource URLs feed preview directly and errors are visible', () => {
    const world = new SettingsWorld();
    const url = 'https://feelime.local/keyboard/background/light/new-version.jpg';
    world.push({ ...BASE_STATE, bgImageLightSource: 'custom', bgImageLight: url });
    equal(world.$('themePreview').style.getPropertyValue('--pv-bg-img-light'), `url("${url}")`, 'versioned local URL');
    world.FeelimeSettings().onEvent({ type: 'bgImageError', code: 'BAD_BG_IMAGE' });
    assert(!world.$('bgImageNote').hidden, 'failed import is visible');
    assert(world.$('bgImageNote').textContent.includes('图片过大'), 'actionable size hint');
});

test('background picker sends undecoded bytes and discards stale file reads', () => {
    const world = new SettingsWorld();
    const readers = [];
    world.sandbox.FileReader = class {
        readAsDataURL(file) { this.file = file; this.result = 'data:image/png;base64,YWJj'; readers.push(this); }
    };
    world.sandbox.Image = class { constructor() { throw new Error('full image must not decode in JS'); } };
    const create = world.doc.createElement.bind(world.doc);
    let fileInput;
    world.doc.createElement = tag => {
        const element = create(tag);
        if (tag === 'input') fileInput = element;
        return element;
    };
    const select = world.$('bgImageLight');
    const choose = value => {
        select.value = value;
        select.listeners.find(listener => listener.type === 'change').handler({ target: select });
    };
    const picked = size => {
        fileInput.files = [{ size }];
        fileInput.listeners.find(listener => listener.type === 'change').handler({ target: fileInput });
    };
    choose('pick'); picked(100);
    choose('builtin');
    readers[0].onload();
    equal(world.native.of('importBgImage').length, 0, 'stale read cannot overwrite newer choice');
    choose('pick'); picked(100);
    readers[1].onload();
    equal(world.lastCall('importBgImage').args, ['light', 'YWJj', world.token], 'raw bytes use native decode path');
    choose('pick'); picked(16 * 1024 * 1024 + 1);
    equal(readers.length, 2, 'oversized source is rejected before read/decode');
    assert(!world.$('bgImageNote').hidden, 'size error visible');
});

// ------------------------------------------------- #85 IME 手势直连（设置页）

test('#85 imeInputFocused reports editable focus to native for gesture routing', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const doc = world.sandbox.document;
    const fireDoc = (type, ev) => doc.listeners.filter(l => l.type === type)
        .forEach(l => l.handler(ev));
    const reported = () => {
        const calls = world.native.of('imeInputFocused');
        return calls.length ? calls[calls.length - 1].args[0] : undefined;
    };
    const input = world.$('settingsSearch');
    world.doc.activeElement = input;
    fireDoc('focusin', { target: input });
    equal(reported(), true, 'text input focus reports true');
    fireDoc('focusout', { target: input });
    equal(reported(), false, 'blur reports false');
    // 非文字控件（checkbox）不上报——路由只认会弹键盘的输入框
    const before = world.native.of('imeInputFocused').length;
    const cb = world.doc.querySelector('input[type=checkbox]');
    fireDoc('focusin', { target: cb });
    equal(world.native.of('imeInputFocused').length, before,
        'checkbox focus stays unreported');
});

test('#85 settings-page swipe gestures edit the focused input in-page', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const Feelime = world.sandbox.window.Feelime;
    const input = world.$('settingsSearch');
    world.doc.activeElement = input;
    input.value = '12345';
    input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'up-swipe deletes everything before the cursor');
    equal(input.selectionStart, 0, 'cursor rests at 0');
    Feelime.onImeGestureRestore();
    equal(input.value, '12345', 'down-swipe restores verbatim');
    equal(input.selectionStart, 3, 'cursor lands at the pre-delete position');
    equal(input.selectionEnd, 3, 'restored without a selection');
    // 删除后输入过 → 快照过期：input 清理后恢复不得回旧内容
    input.value = '12345'; input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'second delete lands');
    input.value = 'x45'; input.setSelectionRange(1, 1);
    world.sandbox.document.listeners.filter(l => l.type === 'input')
        .forEach(l => l.handler({ target: input }));
    Feelime.onImeGestureRestore();
    equal(input.value, 'x45', 'stale snapshot never restores after typing');
    // 选中段：与宿主路径同语义，手势不动
    input.value = 'abc'; input.setSelectionRange(1, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, 'abc', 'selected range is left alone');
    // 无焦点目标：安全 no-op
    world.doc.activeElement = null;
    Feelime.onImeGestureDeleteAll();
    Feelime.onImeGestureRestore();
});

test('#85 gesture edge cases: empty delete keeps snapshot; moved cursor blocks restore', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const Feelime = world.sandbox.window.Feelime;
    const input = world.$('settingsSearch');
    world.doc.activeElement = input;
    // 空删 no-op：第二次上滑不得用空串覆盖第一次的有效快照（codex
    // 复审 P2——宿主路径同款语义）。
    input.value = '12345'; input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'first delete lands');
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'empty delete is a no-op');
    Feelime.onImeGestureRestore();
    equal(input.value, '12345', 'snapshot survives the empty delete');
    // 光标移位后：删后现场已不存在，不得恢复（P2：恢复不得折叠选中段）
    input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete again');
    input.setSelectionRange(1, 2); // 用户重选/移位
    Feelime.onImeGestureRestore();
    equal(input.value, '45', 'restore refuses after the cursor moved');
    equal(input.selectionStart, 1, 'selection untouched by the refusal');
});

test('#85 number input has no gesture capability: no crash, no value loss', () => {
    // codex 复审 P1：type=number 的 selectionStart 恒 null，按删光标
    // 前处理会清空整值且 setSelectionRange 抛 InvalidStateError。
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const Feelime = world.sandbox.window.Feelime;
    const rank = world.$('phraseRank');
    assert(rank && rank.getAttribute('type') === 'number', 'number input present');
    world.doc.activeElement = rank;
    rank.value = '3';
    rank.selectionStart = null; rank.selectionEnd = null; // Chromium 契约
    Feelime.onImeGestureDeleteAll();
    equal(rank.value, '3', 'value untouched, no exception');
    Feelime.onImeGestureRestore();
    equal(rank.value, '3', 'restore is a no-op too');
});

test('#85 phrase form resets clear gesture snapshots (no cross-form leak)', () => {
    // codex 复审 P1：resetPhraseForm/startPhraseEdit 直接赋值不触发
    // input——旧前缀不得借快照写进新表单。
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, customPhrases: {
        enabled: true, items: [{ text: '你好', code: 'nihao', rank: 1 }],
    } });
    const Feelime = world.sandbox.window.Feelime;
    const input = world.$('phraseText');
    world.doc.activeElement = input;
    input.value = '12345'; input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands in the phrase form');
    // 编辑态切换（startPhraseEdit 直接赋值重置表单）——快照必须被清
    const editBtn = world.doc.querySelectorAll('.phrase-edit')[0];
    assert(editBtn, 'phrase edit button present');
    editBtn.click();
    equal(world.$('phraseText').value, '你好', 'startPhraseEdit refilled the form');
    world.doc.activeElement = input;
    Feelime.onImeGestureRestore();
    equal(input.value, '你好', 'stale snapshot never leaks into the reloaded form');
});

test('#85 user-word form resets clear gesture snapshots too', () => {
    // codex 复审 P1：resetUserWordForm/startUserWordEdit 也是直接赋值
    // 路径——自造词表单的旧前缀不得借快照写回。
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, userWords: [{ text: '你好世界', code: 'nihaoshijie' }] });
    const Feelime = world.sandbox.window.Feelime;
    const input = world.$('userWordText');
    world.doc.activeElement = input;
    input.value = '12345'; input.setSelectionRange(3, 3);
    Feelime.onImeGestureDeleteAll();
    equal(input.value, '45', 'delete lands in the user-word form');
    // 进入编辑态（startUserWordEdit 直接赋值重置表单）
    const editBtn = world.doc.querySelectorAll('#userWordList .phrase-edit')[0];
    assert(editBtn, 'user-word edit button present');
    editBtn.click();
    equal(input.value, '你好世界', 'startUserWordEdit refilled the form');
    world.doc.activeElement = input;
    input.setSelectionRange(0, 0);
    Feelime.onImeGestureRestore();
    equal(input.value, '你好世界', 'stale snapshot never leaks into the user-word form');
});

test('#85 page reports gesture capability to native', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    // 构造期的 hello 已被 world 清账——重推一次 hello 再断言
    world.FeelimeSettings().onBridgeHello({ token: world.token, theme: 'dark' });
    assert(world.native.of('imeGestureSupport').length >= 1,
        'page declares imeGestureSupport on hello');
});



test('#113 bottom sym split switch: state echo + change persists via bridge', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, bottomSymSplit: true });
    equal(world.$('bottomSymSplit').checked, true, 'state.bottomSymSplit echoes to the toggle');
    world.$('bottomSymSplit').checked = false;
    world.$('bottomSymSplit').listeners.find(l => l.type === 'change')
        .handler({ target: world.$('bottomSymSplit') });
    equal(world.lastCall('setBottomSymSplit').args, [false, world.token],
        'toggling calls setBottomSymSplit(value, token)');
});

test('#112 strip pages: three entries route to independent pages, drag reorder, delete/add/reset, save packs fields', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const FS = world.FeelimeSettings();
    // 三入口 → 三个独立页，各自渲染自己的清单（t9/stroke 16、ink 12）。
    FS.showPage('customkeys');
    FS.showPage('ckt9strip');
    equal([...world.doc.querySelectorAll('#ckt9List .ck-strip-row')].length, 16, 't9 page lists 16 defaults');
    FS.showPage('ckstrokestrip');
    equal([...world.doc.querySelectorAll('#ckstrokeList .ck-strip-row')].length, 16, 'stroke page lists 16 defaults');
    FS.showPage('ckinkstrip');
    equal([...world.doc.querySelectorAll('#ckinkList .ck-strip-row')].length, 12, 'ink page lists 12 defaults');
    // #116 第四页：数字九宫格符号栏（16 个默认，与其他三页独立）。
    FS.showPage('cknumpadstrip');
    equal([...world.doc.querySelectorAll('#cknumpadList .ck-strip-row')].length, 17, 'numpad page lists 17 defaults');
    equal([...world.doc.querySelectorAll('#cknumpadList .ck-strip-row')][0].dataset.stripValue, '@', 'numpad defaults lead with @');
    // 双份默认表防漂移：与 keyboard.js NUM_PAD_SYMBOLS 逐项同值
    //（bridge 套件锁键盘端那份）。
    equal([...world.doc.querySelectorAll('#cknumpadList .ck-strip-row')]
        .map(r => r.dataset.stripValue).join(''), '@%-+/*()#$&_=~^:;',
        'numpad defaults match NUM_PAD_SYMBOLS in full');
    // ink 添加 ％ → 13 项；t9 页不受影响。
    const inkInput = world.$('ckinkAddInput');
    inkInput.value = '％';
    world.$('ckinkAddBtn').listeners.find(l => l.type === 'click').handler();
    equal([...world.doc.querySelectorAll('#ckinkList .ck-strip-row')].length, 13, 'ink add appends ％');
    // #116：numpad 页同样可添加，且与其他草稿互不影响。
    FS.showPage('cknumpadstrip');
    const npInput = world.$('cknumpadAddInput');
    npInput.value = '¥';
    world.$('cknumpadAddBtn').listeners.find(l => l.type === 'click').handler();
    equal([...world.doc.querySelectorAll('#cknumpadList .ck-strip-row')].length, 18, 'numpad add appends ¥');
    // 回 t9 页：仍 16（页面独立，草稿互不影响）。
    FS.showPage('ckt9strip');
    equal([...world.doc.querySelectorAll('#ckt9List .ck-strip-row')].length, 16, 't9 untouched by ink edits');
    // 拖动：row6（'、'）上拖越过 row1 中心 → 落第 2 位（跨多行直接映射）。
    // 桩与事件形态照抄键盘选择拖动用例（rect 等高排布 + 裸事件直调）。
    const rows = [...world.doc.querySelectorAll('#ckt9List .ck-strip-row')];
    rows.forEach((r, i) => {
        r.getBoundingClientRect = () => ({ x: 0, y: 100 + i * 44, top: 100 + i * 44,
            height: 40, width: 300, bottom: 140 + i * 44, left: 0, right: 300 });
    });
    const host = rows[0].parentElement;
    host.setPointerCapture = () => {}; host.releasePointerCapture = () => {};
    const mkEv = (y) => ({ pointerId: 7, clientX: 10, clientY: y, pointerType: 'touch',
        isPrimary: true, button: 0, preventDefault: () => {} });
    // handler 靠 ev.type 区分 pointerup/cancel：emit 注入真实事件名。
    const emit = (el, type, ev) => (el.listeners || []).filter(l => l.type === type)
        .forEach(l => l.handler(Object.assign({}, ev, { type })));
    const handle = rows[6].querySelector('.ck-strip-handle');

    emit(handle, 'pointerdown', mkEv(100 + 6 * 44 + 20));   // row6（'、'）中心

    emit(host, 'pointermove', mkEv(100 + 0 * 44 + 2));      // 上拖过 row0 中心 → 落第 1 位

    emit(host, 'pointerup', mkEv(100 + 0 * 44 + 2));

    const after = [...world.doc.querySelectorAll('#ckt9List .ck-strip-row')]
        .map(r => r.dataset.stripValue);
    equal(after[0], '、', 'dragged row lands first');
    equal(after[1], '，', 'original first row follows');
    // 松手即标脏、DOM 顺序=草稿；保存后三字段独立打包。
    world.$('customJson').value = '{"version":1,"rows":[[]]}';
    world.$('btnSaveCustom').click();
    const saved = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(saved.t9Strip[0], '、', 'packed t9Strip reflects drag order');
    equal(saved.inkStrip[saved.inkStrip.length - 1], '％', 'packed inkStrip keeps ％');
    equal(saved.numpadStrip[saved.numpadStrip.length - 1], '¥', 'packed numpadStrip keeps ¥ (#116)');
    equal(saved.strokeStrip, undefined, 'stroke untouched = field omitted');
    // 删除：重排后删的是当前行（row0 现在是 '、'）。
    FS.showPage('ckt9strip');
    const fresh = [...world.doc.querySelectorAll('#ckt9List .ck-strip-row')];
    const del = fresh[0].querySelectorAll('button')[1];
    equal(del.textContent, '✕', 'delete button rendered');
    del.listeners.find(l => l.type === 'click').handler();
    const afterDel = [...world.doc.querySelectorAll('#ckt9List .ck-strip-row')]
        .map(r => r.dataset.stripValue);
    equal(afterDel[0], '，', 'delete removes the dragged-first row');
    assert(!afterDel.includes('、'), '、 is gone');
    // 最后一项禁删（新页删到 1 项时按钮 disabled）。
    FS.showPage('ckinkstrip');
    for (let i = 0; i < 12; i++) {
        const rs = [...world.doc.querySelectorAll('#ckinkList .ck-strip-row')];
        rs[rs.length - 1].querySelectorAll('button')[1]
            .listeners.find(l => l.type === 'click').handler();
    }
    const lastRow = [...world.doc.querySelectorAll('#ckinkList .ck-strip-row')][0];
    assert(lastRow.querySelectorAll('button')[1].disabled, 'last remaining row disables delete');
    // Recovery uses the same page-owned confirmation as all settings.
    world.$('ckinkReset').listeners.find(l => l.type === 'click').handler();
    world.$('settingsConfirmGo').click();
    equal([...world.doc.querySelectorAll('#ckinkList .ck-strip-row')].length, 12, 'reset restores 12 defaults');
});


test('paired symbols switch writes both values and follows settings state', () => {
    const world = new SettingsWorld();
    const toggle = world.doc.querySelector('[data-page="input"] #pairedSymbols');
    assert(toggle, 'switch belongs on the input page');
    world.push({ ...BASE_STATE });
    equal(toggle.checked, false, 'off by default');
    const change = toggle.listeners.find(l => l.type === 'change').handler;
    for (const checked of [true, false]) {
        change({ target: { checked } });
        equal(world.lastCall('setPairedSymbols').args, [checked, world.token], 'setting and token reach the bridge');
        world.push({ ...BASE_STATE, pairedSymbols: checked });
        equal(toggle.checked, checked, 'state echoes the saved value');
    }
});

test('paired symbols page: grouped pickers toggle per-symbol and echo state', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE });
    const entry = world.$('btnOpenPairs');
    assert(entry, 'entry row lives on the input page');
    entry.listeners.find(l => l.type === 'click').handler();
    equal(world.doc.querySelector('[data-page="pairs"]').hidden, false, 'sub-page opens');

    const boxes = group => [...world.doc.querySelectorAll(
        `[data-page="pairs"] input[data-pair-group="${group}"]`)];
    const cn = boxes('cn');
    const en = boxes('en');
    equal(cn.length, 9, 'chinese group renders every catalog entry');
    equal(en.length, 5, 'english group renders every catalog entry');
    equal(cn.every(b => b.checked), true, 'unset state = whole group checked');
    equal(en.every(b => b.checked), true, 'unset state = whole group checked (en)');
    equal(cn[0].value, '（', 'cells carry the opener as their value');

    // 取消一个中文项：落盘 CSV 不含它，其余按目录顺序保留。
    cn[0].checked = false;
    fire(cn[0], 'change');
    equal(world.lastCall('setPairedSymbolGroup').args, ['cn', '【［｛《「『“‘', world.token],
        'unchecking one opener saves the rest of the chinese group');

    // 再取消一个英文项（半角单引号）后回显。
    en[4].checked = false;
    fire(en[4], 'change');
    equal(world.lastCall('setPairedSymbolGroup').args, ['en', '([{"', world.token],
        'english group saves its own csv');
    world.push({ ...BASE_STATE, pairedCn: '【［', pairedEn: '([' });
    equal(cn.filter(b => b.checked).map(b => b.value).join(''), '【［', 'state narrows the chinese checks');
    equal(en.filter(b => b.checked).map(b => b.value).join(''), '([', 'state narrows the english checks');
});

test('common rows: empty deletion, confirm/cancel, renumbering and save preserve other tables', () => {
    const preset = { version: 1, rows: [[{ t: '原', tap: '原有定制' }], [], []],
        langKeys: { english: { q: { up: 'Q' } } }, numpadStrip: ['$', '%'],
        commonKeys: { preferred: 'en', zh: [[{ t: '甲', tap: '甲' }], [{ t: '乙', tap: '乙' }]],
            en: [[{ t: '$', tap: '$' }]] } };
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, custom: { enabled: false, json: JSON.stringify(preset) } });
    world.FeelimeSettings().showPage('ckcommon');
    assert(world.$('ckCommonPreferredControl').textContent.includes('En'), 'saved preference is visible on entry');
    const lines = () => world.$('ckRowList').querySelectorAll('.ck-row-line');
    const deletes = () => world.$('ckRowList').querySelectorAll('.ck-head-delete');
    world.$('ckCommonAddRow').click();
    equal(lines().length, 3, 'new empty row visible');
    deletes()[2].click();
    equal(lines().length, 2, 'empty row deletes immediately');
    assert(world.$('ckDelModal').hidden, 'empty row needs no confirmation');
    deletes()[0].click();
    assert(!world.$('ckDelModal').hidden, 'nonempty deletion asks first');
    equal(world.$('ckDelTitle').textContent, '删除行', 'confirmation names the entire row');
    assert(world.$('ckDelText').textContent.includes('1'), 'confirmation identifies the row and key count');
    world.$('ckDelCancel').click();
    equal(lines().length, 2, 'cancel preserves content');
    deletes()[0].click();
    world.$('ckDelGo').click();
    equal(lines().length, 1, 'confirmed deletion removes entire row');
    equal(lines()[0].querySelector('.ck-row-head span').textContent, '第 1 行', 'remaining row is renumbered');
    world.$('ckSave').click();
    const pack = JSON.parse(world.lastCall('saveCustom').args[0]);
    equal(pack.commonKeys.zh, [[{ t: '乙', tap: '乙' }]], 'deleted row stays deleted in saved data');
    equal(pack.commonKeys.en, preset.commonKeys.en, 'English table untouched');
    equal(pack.commonKeys.preferred, 'en', 'preferred variant untouched');
    equal(pack.rows, preset.rows, 'custom symbol table untouched');
    equal(pack.langKeys, preset.langKeys, 'language gestures untouched');
    equal(pack.numpadStrip, preset.numpadStrip, 'other strips untouched');
    equal(world.lastCall('saveCustom').args[1], false, 'common settings save even with custom symbols disabled');
    const reload = new SettingsWorld();
    reload.push({ ...BASE_STATE, custom: { enabled: false, json: JSON.stringify(pack) } });
    reload.FeelimeSettings().showPage('ckcommon');
    equal(reload.$('ckRowList').querySelectorAll('.ck-row-line').length, 1, 'saved deletion survives reload');
});

test('common rows: delete all, add back and recover row capacity', () => {
    const world = new SettingsWorld();
    world.push({ ...BASE_STATE, custom: { enabled: true, json: JSON.stringify({ version: 1, rows: [],
        commonKeys: { zh: [[{ t: '字', tap: '字' }]] } }) } });
    world.FeelimeSettings().showPage('ckcommon');
    world.$('ckRowList').querySelector('.ck-head-delete').click();
    world.$('ckDelGo').click();
    equal(world.$('ckRowList').querySelectorAll('.ck-row-line').length, 0, 'last row can be deleted');
    world.$('ckSave').click();
    equal(JSON.parse(world.lastCall('saveCustom').args[0]).commonKeys.zh, [], 'empty table is explicit');
    for (let n = 0; n < 12; n++) world.$('ckCommonAddRow').click();
    equal(world.$('ckRowList').querySelectorAll('.ck-row-line').length, 12, 'can rebuild from empty');
    assert(world.$('ckCommonAddRow').disabled, 'row cap disables adding');
    world.$('ckRowList').querySelector('.ck-head-delete').click();
    assert(!world.$('ckCommonAddRow').disabled, 'deletion frees row capacity');
    world.$('ckCommonAddRow').click();
    equal(world.$('ckRowList').querySelectorAll('.ck-row-line').length, 12, 'freed capacity is reusable');
});


test('1.5 input settings: mutually exclusive notices and independent feedback controls', () => {
    const w = new SettingsWorld();
    const change = id => w.$(id).listeners.find(l => l.type === 'change').handler({target:w.$(id)});
    w.push({ ...BASE_STATE, bottomSymSplit: true });
    w.$('numberFirst').checked = true; change('numberFirst');
    equal(w.$('bottomSymSplit').checked, false, 'enabling numeric tap clears split locally');
    assert(w.$('bottomNumberModeNote').textContent.includes('关闭'), 'automatic change has a visible notice');
    equal(w.lastCall('setInputOption').args, ['numberFirst', '1', w.token], 'native saves both values');
    w.$('bottomSymSplit').checked = true; change('bottomSymSplit');
    equal(w.$('numberFirst').checked, false, 'enabling split clears numeric tap locally');
    for (const key of ['systemKeyHaptic', 'hwTools', 'hwVoice']) {
        assert(!w.$(key).checked, key + ' defaults off');
        w.$(key).checked = true; change(key);
        equal(w.lastCall('setInputOption').args, [key, '1', w.token], key);
    }
    w.push({...BASE_STATE, systemKeyHaptic:true});
    assert(w.$('hapticDuration').disabled && w.$('hapticAmplitude').disabled, 'system controls the motor');
    w.push(BASE_STATE);
    assert(w.$('clipboardBackground').checked, 'background history defaults on');
    w.$('clipboardBackground').checked = false; change('clipboardBackground');
    equal(w.lastCall('setInputOption').args, ['clipboardBackground', '0', w.token], 'can disable background history');
    assert(!w.$('panelSmallIcons').checked && w.$('panelSeparators').checked, 'panel style defaults');
    w.$('panelSmallIcons').checked = true; change('panelSmallIcons');
    equal(w.lastCall('setInputOption').args, ['panelSmallIcons', '1', w.token], 'saves the small icons option');
    assert(w.$('panelSeparators').checked, 'icon change leaves dividers enabled');
    w.$('panelSeparators').checked = false; change('panelSeparators');
    equal(w.lastCall('setInputOption').args, ['panelSeparators', '0', w.token], 'saves the dividers option');
    w.push({ ...BASE_STATE, panelSmallIcons: true, panelSeparators: false });
    assert(w.$('panelSmallIcons').checked && !w.$('panelSeparators').checked, 'renders saved styles');
    for (const [id, value] of [['hapticAmplitude','1'], ['hapticDuration','3'], ['clipboardMaxItems','2000'], ['clipboardBudgetMiB','16']]) {
        w.$(id).value = value; change(id);
        equal(w.lastCall('setInputOption').args, [id, value, w.token], 'native persists '+id);
    }
});

test('1.5 T9 extras: save all symbols and reject over-limit without losing draft', () => {
    const w = new SettingsWorld(); w.push({ ...BASE_STATE });
    w.FeelimeSettings().showPage('cklang'); w.doc.querySelector('[data-cklang="t9"]').click();
    [...w.$('cklangKb').querySelectorAll('.ck-lang-key')].find(el => el.querySelector('.ck-t9-sup')?.textContent === '5').click();
    const extra = w.$('ckT9ExtraSyms');
    extra.value = '$ % + = * / ~ @ !'; extra.listeners.find(l => l.type === 'input').handler();
    w.$('ckApply').click();
    assert(!w.$('ckModal').hidden, 'invalid extras keep editor open');
    assert(w.$('ckEditNote').textContent.includes('8'), 'limit explained');
    extra.value = '$ % + = * / ~ @'; extra.listeners.find(l => l.type === 'input').handler();
    w.$('ckApply').click(); w.$('ckSave').click();
    equal(JSON.parse(w.lastCall('saveCustom').args[0]).langKeys.t9['5'].extraSyms,
        ['$','%','+','=','*','/','~','@'], 'all additional symbols saved');
});

test('1.5 separator: panel action survives form rebuild, reload and reset', () => {
    const w = new SettingsWorld(); w.push({ ...BASE_STATE }); w.FeelimeSettings().showPage('cklang');
    const sep = () => [...w.$('cklangKb').querySelectorAll('button')].find(el => el.textContent === '分词');
    sep().click();
    w.$('ckMode').value = 'panel'; w.$('ckMode').listeners.find(l => l.type === 'change').handler();
    const panels = w.$('ckActionHolder').querySelector('select');
    panels.value = 'numpad'; panels.listeners.find(l => l.type === 'change').handler();
    w.$('ckApply').click(); w.$('ckSave').click();
    const pack = JSON.parse(w.lastCall('saveCustom').args[0]);
    equal(pack.langKeys.pinyin["'"].tap, '[panel:numpad]', 'panel choice stored');
    sep().click();
    equal(w.$('ckMode').value, 'panel', 'stored action restored');
    equal(w.$('ckActionHolder').querySelector('select').value, 'numpad', 'stored target restored');
    [...w.$('ckEditBody').querySelectorAll('button')].find(el => el.textContent.includes('恢复')).click();
    w.$('ckSave').click();
    assert(!JSON.parse(w.lastCall('saveCustom').args[0]).langKeys?.pinyin?.["'"], 'reset removes only separator override');
});

test('AI keyboard agent: a failed send keeps its text, shows the reason and retries in place', () => {
    const world = new SettingsWorld();
    const rows = [{ id: 'r1', keys: [{ id: 'thanks', label: '谢谢',
        tap: { type: 'text', text: '谢谢' } }] }];
    world.native.agentProvider = JSON.stringify({
        id: 'demo-provider', baseUrl: 'https://api.example.com/v1', model: 'demo-model',
        endpoint: 'https://api.example.com/v1/chat/completions', transferDisclosureAccepted: true,
        contextSize: 8192, maxOutput: 1024, hasKey: true, credentialState: 'usable',
    });
    world.native.agentDraftList = JSON.stringify([{
        draftId: 'draft-1', name: { zh: '随手谢', en: 'Thanks' },
        rev: 3, exportVersion: 3, updatedAt: 0, installed: null,
        sourceKind: 'blank', packageId: 'org.feelime.custom.demo',
    }]);
    world.native.agentDraft = JSON.stringify({
        draft: { draftId: 'draft-1', rev: 3, name: { zh: '随手谢', en: 'Thanks' },
            short: { zh: '谢', en: 'TY' }, versionCode: 1,
            packageId: 'org.feelime.custom.demo', layout: { formatVersion: 2, rows } },
        session: { sessionId: 's-1', draftId: 'draft-1', summary: '', compacted: 0,
            totals: { turns: 0, input: 0, output: 0, reportedCalls: 0, missingCalls: 0 },
            messages: [] },
        installed: null,
    });
    world.sandbox.FeelimeDirectLayout = {
        mount(root, gotRows) {
            const box = world.doc.createElement('div');
            box.className = 'd2-root';
            root.append(box);
            return { destroy() {} };
        },
    };
    world.$('kbAgentOpen').click();
    world.$('kbAgentDraftList').querySelector('.agent-draft-main').click();
    world.$('kbAgentInput').value = '把谢谢改成谢啦';
    world.$('kbAgentSend').click();
    const first = world.lastCall('sendKeyboardAgentTurn');
    const sent = JSON.parse(first.args[0]);
    world.FeelimeSettings().onEvent({
        type: 'keyboardAgentError', requestId: sent.requestId, draftId: 'draft-1',
        code: 'NETWORK', message: 'offline',
    });
    const log = world.$('kbAgentLog');
    assert(log.textContent.includes('把谢谢改成谢啦'), 'the failed text stays visible');
    assert(log.textContent.includes('发送失败'), 'the footer shows the failure reason');
    assert(log.textContent.includes('网络请求失败'), 'the friendly reason is used');
    const retry = log.querySelector('.agent-retry');
    assert(retry, 'a refresh-style retry button is rendered');
    equal(world.$('kbAgentCancel').hidden, true, 'the composer leaves the busy state');
    equal(world.$('kbAgentSend').hidden, false, 'send becomes available again');

    retry.click();
    const retried = JSON.parse(world.lastCall('sendKeyboardAgentTurn').args[0]);
    equal(retried.text, '把谢谢改成谢啦', 'retry resends the same text');
    equal(retried.retryOf, sent.requestId, 'retry asks native to drop the failed copy');
    const occurrences = log.textContent.split('把谢谢改成谢啦').length - 1;
    equal(occurrences, 1, 'retry replaces the failed bubble instead of duplicating it');
    assert(!log.textContent.includes('发送失败'), 'the old failure footer is gone');
    assert(world.$('kbAgentCancel').hidden === false, 'retry starts a fresh turn');
    // 全新页面只读持久会话，也应能恢复失败状态和原请求号。
    const reopened = new SettingsWorld();
    reopened.native.agentProvider = world.native.agentProvider;
    reopened.native.agentDraftList = world.native.agentDraftList;
    const saved = JSON.parse(world.native.agentDraft);
    saved.session.messages = [{ role: 'user', text: sent.text, requestId: sent.requestId,
        failureCode: 'NETWORK', rev: 1 }];
    reopened.native.agentDraft = JSON.stringify(saved);
    reopened.sandbox.FeelimeDirectLayout = world.sandbox.FeelimeDirectLayout;
    reopened.$('kbAgentOpen').click();
    reopened.$('kbAgentDraftList').querySelector('.agent-draft-main').click();
    const recoveredRetry = reopened.$('kbAgentLog').querySelector('.agent-retry');
    assert(recoveredRetry, 'reopening restores the retry from persisted metadata');
    recoveredRetry.click();
    equal(JSON.parse(reopened.lastCall('sendKeyboardAgentTurn').args[0]).retryOf, sent.requestId,
        'reopened retry keeps the exact failed request identity');
    equal(reopened.$('kbAgentLog').textContent.split(sent.text).length - 1, 1,
        'reopened retry does not duplicate the persisted bubble');
});

test('accel: renders verification results, toggles running button state, overrides mode, and resets blacklist', () => {
    const world = new SettingsWorld();
    world.push({
        ...BASE_STATE,
        inferenceAccelRunning: false,
        inferenceAccel: {
            mode: 'auto',
            effectiveBackend: 'cpu',
            recommendedBackend: 'cpu',
            fallbackReason: '',
            deviceSummary: 'TestPhone · SM8650',
            probeSource: '',
            testedAt: 0,
            cacheStale: true,
            benchmarks: [
                { backend: 'npu', status: 'not_tested' },
                { backend: 'gpu', status: 'not_tested' },
                { backend: 'cpu', status: 'not_tested' },
            ],
            blacklist: {},
        },
    });
    world.FeelimeSettings().showPage('engine');
    equal(world.$('btnRunAccelBench').disabled, false, 'verify button enabled initially');

    world.$('btnRunAccelBench').click();
    equal(world.$('btnRunAccelBench').disabled, true, 'verify button disabled while probing');
    equal(world.lastCall('runInferenceAccelBenchmark').args, [world.token], 'invokes runInferenceAccelBenchmark');

    world.FeelimeSettings().onEvent({ type: 'accelBenchmarkDone' });
    world.push({
        ...BASE_STATE,
        inferenceAccelRunning: false,
        inferenceAccel: {
            mode: 'auto',
            effectiveBackend: 'gpu',
            recommendedBackend: 'gpu',
            fallbackReason: '',
            deviceSummary: 'TestPhone · SM8650',
            probeSource: 'builtin_transformer_24x32',
            testedAt: 1700000000000,
            cacheStale: false,
            benchmarks: [
                { backend: 'npu', status: 'missing_runtime', reason: 'qnn_ep_not_bundled' },
                { backend: 'gpu', status: 'ok', p50Ms: 12.3, p95Ms: 13.5, firstRunMs: 280.0, cosSim: 0.9999 },
                { backend: 'cpu', status: 'ok', p50Ms: 25.0, p95Ms: 27.0, loadMs: 40.0, cosSim: 1.0 },
            ],
            blacklist: { npu: 'probe_crash' },
        },
    });
    equal(world.$('btnRunAccelBench').disabled, false, 'verify button re-enabled immediately after completion');
    equal(world.$('accelEffectiveBadge').textContent, 'GPU', 'effective badge updated to GPU');
    equal(world.$('accelBenchList').querySelectorAll('.accel-bench-item').length, 2, 'unsupported NPU hidden from benchmark list');
    assert(!world.$('accelBenchList').textContent.includes('NPU'), 'benchmark list text omits unsupported NPU');
    equal(world.$('sec-accel-blacklist').hidden, true, 'unsupported NPU blacklist hidden');

    const accelSel = world.$('accelModeSelect');
    assert(!accelSel.querySelector('.accel-npu-option'), 'unsupported NPU omitted from selector');
    const verified = {
        mode: 'npu', effectiveBackend: 'npu', recommendedBackend: 'npu',
        benchmarks: [{ backend: 'npu', status: 'ok' }], blacklist: { gpu: 'probe_crash' },
    };
    world.push({ ...BASE_STATE, inferenceAccel: verified });
    world.push({ ...BASE_STATE, inferenceAccel: verified });
    equal(accelSel.querySelectorAll('.accel-npu-option').length, 1, 'verified NPU appears once');
    equal(accelSel.value, 'npu', 'verified forced mode selectable');
    equal(world.$('sec-accel-blacklist').hidden, false, 'GPU blacklist shown');
    world.push({ ...BASE_STATE, inferenceAccel: { ...verified, mode: 'auto', effectiveBackend: 'cpu', recommendedBackend: 'cpu', benchmarks: [] } });
    assert(!accelSel.querySelector('.accel-npu-option'), 'stale NPU removed');
    accelSel.value = 'cpu';
    accelSel.listeners.filter(l => l.type === 'change').forEach(l => l.handler({ target: accelSel }));
    equal(world.lastCall('setInferenceAccelMode').args, ['cpu', world.token], 'overrides mode to cpu');

    world.$('btnResetAccelBlacklist').click();
    equal(world.lastCall('resetInferenceAccelBlacklist').args, [world.token], 'resets blacklist');
});

test('context reranker & domain dicts: render controls and invoke bridge actions', () => {
    const world = new SettingsWorld();
    world.push({
        ...BASE_STATE,
        pinyinEngine: 'feelime',
        contextRerank: {
            version: 'v0.4.1',
            installed: false,
            gpuModelReady: false,
            enabled: true,
            downloading: false,
            progress: 0,
            activeBackend: '',
            lastLatencyMs: 0,
            error: '',
            downloadBytes: 33648293,
        },
        domainDicts: {
            supported: true,
            items: [
                {
                    id: 'tech',
                    titleZh: '计算机与 AI 扩展',
                    titleEn: 'CS & AI Extended',
                    descZh: '开发与 AI 术语',
                    descEn: 'CS & AI terms',
                    approxKb: 155,
                    installed: false,
                    fpyBytes: 0,
                    enabled: false,
                    busy: false,
                    progress: 0,
                    error: '',
                },
                {
                    id: 'medical',
                    titleZh: '医学与药学',
                    titleEn: 'Medical & Pharma',
                    descZh: '医学术语',
                    descEn: 'Medical terms',
                    approxKb: 5400,
                    installed: true,
                    fpyBytes: 4200000,
                    enabled: true,
                    busy: false,
                    progress: 0,
                    error: '',
                },
            ],
        },
    });
    equal(world.$('btnContextRerankDownload').hidden, false, 'download button visible before install');
    equal(world.$('contextRerankOn').disabled, true, 'toggle disabled before install');
    const crSrc = world.$('contextRerankSource');
    crSrc.value = 'huggingface';
    crSrc.listeners.filter(l => l.type === 'change').forEach(l => l.handler({ target: crSrc }));
    equal(world.lastCall('setContextRerankSource').args, ['huggingface', world.token], 'sets preferred M1 download source');
    world.$('btnTestContextSources').click();
    equal(world.lastCall('testContextRerankSources').args, [world.token], 'triggers M1 source speed test');
    world.FeelimeSettings().onEvent({ type: 'contextRerankSpeedDone' });
    world.$('btnContextRerankDownload').click();
    equal(world.lastCall('downloadContextRerankModel').args, [world.token], 'triggers M1 download');

    world.FeelimeSettings().onEvent({ type: 'contextRerankDone' });
    world.push({
        ...BASE_STATE, pinyinEngine: 'feelime',
        contextRerank: { installed: true, bundled: true, gpuModelReady: false, enabled: true },
    });
    equal(world.$('btnContextRerankDownload').hidden, false, 'bundled CPU still offers GPU download');
    equal(world.$('btnContextRerankDownload').textContent.includes('GPU'), true, 'GPU-only download label');
    equal(world.$('contextRerankNote').textContent.includes('GPU'), false, 'CPU-only status');
    equal(world.$('btnContextRerankUninstall').hidden, true, 'bundled CPU is not removable');
    world.push({
        ...BASE_STATE,
        pinyinEngine: 'feelime',
        contextRerank: {
            version: 'v0.4.1',
            installed: true,
            gpuModelReady: true,
            enabled: true,
            downloading: false,
            progress: 100,
            activeBackend: 'gpu',
            lastLatencyMs: 28.9,
            error: '',
            downloadBytes: 33648293,
        },
        domainDicts: {
            supported: true,
            items: [
                {
                    id: 'tech',
                    titleZh: '计算机与 AI 扩展',
                    titleEn: 'CS & AI Extended',
                    descZh: '开发与 AI 术语',
                    descEn: 'CS & AI terms',
                    approxKb: 155,
                    installed: false,
                    fpyBytes: 0,
                    enabled: false,
                    busy: false,
                    progress: 0,
                    error: '',
                },
                {
                    id: 'medical',
                    titleZh: '医学与药学',
                    titleEn: 'Medical & Pharma',
                    descZh: '医学术语',
                    descEn: 'Medical terms',
                    approxKb: 5400,
                    installed: true,
                    fpyBytes: 4200000,
                    enabled: true,
                    busy: false,
                    progress: 0,
                    error: '',
                },
            ],
        },
    });
    equal(world.$('btnContextRerankDownload').hidden, true, 'download button hides when installed');
    equal(world.$('btnContextRerankUninstall').hidden, false, 'uninstall button shown when installed');
    equal(world.$('contextRerankStatus').hidden, false, 'live latency status shown');
    const crToggle = world.$('contextRerankOn');
    crToggle.checked = false;
    crToggle.listeners.filter(l => l.type === 'change').forEach(l => l.handler({ target: crToggle }));
    equal(world.lastCall('setContextRerankEnabled').args, [false, world.token], 'toggles context reranker');
    world.$('btnContextRerankUninstall').click();
    equal(world.lastCall('uninstallContextRerankModel').args, [world.token], 'uninstalls context reranker');

    equal(world.$('domainDictsRimeLock').hidden, true, 'Rime lock hidden when using Feelime engine');
    equal(world.$('domainEntryRimeLock').hidden, true, 'Rime entry lock hidden when using Feelime engine');
    world.$('btnOpenDomainDicts').click();
    equal(world.doc.querySelector('[data-page="domaindicts"]').hidden, false, 'opens 3rd-level domaindicts page on Feelime');
    const domainBoxes = [...world.$('domainDictList').querySelectorAll('input')];
    equal(domainBoxes.length, 2, 'two domain checkboxes rendered');
    const techBox = domainBoxes[0];
    techBox.checked = true;
    techBox.listeners.filter(l => l.type === 'change').forEach(l => l.handler({ target: techBox }));
    equal(world.lastCall('toggleDomainDict').args, ['tech', true, world.token], 'enables tech domain dict');

    const medDel = world.$('domainDictList').querySelector('.domain-dict-del');
    assert(medDel, 'cached medical pack shows remove button');
    medDel.click();
    equal(world.lastCall('deleteDomainDict').args, ['medical', world.token], 'deletes cached medical domain dict');

    // Switching to Rime greys out Feelime-only cards and guides user to switch back on click.
    world.push({
        ...BASE_STATE,
        pinyinEngine: 'rime',
        contextRerank: {
            version: 'v0.4.1', installed: true, gpuModelReady: true, enabled: true,
            downloading: false, progress: 100, activeBackend: 'gpu', lastLatencyMs: 28.9, error: '', downloadBytes: 33648293,
        },
        domainDicts: { supported: false, items: [] },
    });
    equal(world.$('contextRerankRimeLock').hidden, false, 'context rerank lock banner visible on Rime');
    equal(world.$('domainEntryRimeLock').hidden, false, 'domain entry lock banner visible on Rime');
    equal(world.$('contextRerankOn').disabled, true, 'context rerank toggle disabled on Rime');
    world.FeelimeSettings().showPage('dict');
    world.$('btnOpenDomainDicts').click();
    equal(world.doc.querySelector('[data-page="domaindicts"]').hidden, true, 'locked domain entry does not open on Rime');
    world.$('btnDomainEntrySwitchFeelime').click();
    equal(world.lastCall('setPinyinEngine').args, ['feelime', world.token], 'guidance button switches engine to feelime');
});

// 统计必须在全部测试注册之后求值（曾因提前求值吞掉尾部用例的失败，
// 119/119 假绿实为 118/119——codex 复审 P1；2026-11-15 再犯：strip 用例
// append 在汇总之后，FAIL 不影响退出码——汇总块必须在真实文件末尾）。
const failed = RESULTS.filter(([, ok]) => !ok);
if (SHARD) {
    console.log(`\n== settings mock-bridge suite: ${RESULTS.length - failed.length}/${failed.length} passed ==`);
} else {
    console.log(`\n== settings mock-bridge suite: ${RESULTS.length - failed.length}/${RESULTS.length} passed ==`);
}
if (failed.length) {
    console.log('failures: ' + failed.map(([name]) => name).join(' | '));
    process.exit(1);
}
