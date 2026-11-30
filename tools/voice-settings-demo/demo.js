/* Standalone interaction proposal. All state is in memory; no native bridge,
 * microphone, model downloads, network probes or persistent settings are used. */
'use strict';
const $ = (id) => document.getElementById(id);
const params = new URLSearchParams(location.search);
const sourceNames = { auto: '自动探测', gitee: 'Gitee', github: 'GitHub', proxy: 'GitHub 加速', custom: '自定义源' };
const speeds = { gitee: 6.8, github: 0.6, proxy: 2.1 };
const modes = {
  streaming: '实时出字，内存占用低，长句准确率略低。',
  two_pass: '实时预览后整句校正，更准确，内存占用较高。',
  final: '整句识别更准确，没有实时文字预览。',
};
const sizes = { streaming: 161.5, final: 166.97 };
const state = {
  ram: [8, 10, 12, 16].includes(Number(params.get('ram'))) ? Number(params.get('ram')) : 12,
  scenario: ['ready', 'missing', 'partial'].includes(params.get('scenario')) ? params.get('scenario') : 'ready',
  version: params.get('version') === 'standard' ? 'standard' : 'xasr',
  mode: ['streaming', 'two_pass', 'final'].includes(params.get('mode')) ? params.get('mode') : 'auto',
  source: 'auto', customUrl: '', installed: new Set(), permission: params.get('permission') !== 'denied',
  status: 'idle', progress: 0, downloadRoles: [], activeSource: '', total: 0,
  speedTested: false, testing: false, simulateFailure: false, generation: 0, probeGeneration: 0,
};
let downloadTimer, verificationTimer, toastTimer;
let currentPage = '', scrollPositions = {};
function effectiveMode() { return state.mode === 'auto' ? (state.ram < 10 ? 'streaming' : 'two_pass') : state.mode; }
function requiredRoles() { return effectiveMode() === 'two_pass' ? ['streaming', 'final'] : [effectiveMode()]; }
function missingRoles() { return state.version === 'standard' ? [] : requiredRoles().filter((role) => !state.installed.has(role)); }
function activeDownload() { return ['probing', 'downloading', 'paused', 'error', 'verifying'].includes(state.status); }
function transferBusy() { return ['probing', 'downloading', 'verifying'].includes(state.status); }
function isCustomValid() {
  try { return ['http:', 'https:'].includes(new URL(state.customUrl).protocol); } catch (_) { return false; }
}
function preferredSource() { return state.source === 'auto' ? Object.keys(speeds).sort((a, b) => speeds[b] - speeds[a])[0] : state.source; }
function toast(message) {
  clearTimeout(toastTimer);
  $('toast').textContent = message; $('toast').hidden = false;
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 2300);
}
function stopTimers() { clearInterval(downloadTimer); clearTimeout(verificationTimer); state.generation++; state.probeGeneration++; state.testing = false; }
function applyScenario() {
  stopTimers();
  state.installed = new Set(state.scenario === 'ready' ? ['streaming', 'final'] : state.scenario === 'partial' ? ['streaming'] : []);
  state.status = 'idle'; state.progress = 0; state.activeSource = ''; state.downloadRoles = [];
  render();
}
function render() {
  $('ramSelect').value = String(state.ram); $('scenarioSelect').value = state.scenario;
  $('permissionSelect').value = state.permission ? 'granted' : 'denied';
  $('permissionNotice').hidden = state.permission;
  $('versionSelect').value = state.version; $('modeSelect').value = state.mode;
  $('modeSelect').options[0].textContent = '自动选择 · ' + (state.ram < 10 ? '仅流式' : '流式＋整句');
  $('modeSelect').title = state.mode === 'auto' ? `根据设备 ${state.ram} GB 总内存自动选择` : '手动选择优先';
  $('versionHint').textContent = state.version === 'xasr' ? '支持中英混说，自带标点。' : '安装包内即可使用，模型占用更小。';
  $('modeHint').textContent = modes[effectiveMode()];
  $('hotwordCompatibility').hidden = !(state.version === 'standard' && effectiveMode() === 'final');
  $('versionSelect').disabled = activeDownload(); $('modeSelect').disabled = activeDownload();
  $('sourceSummary').textContent = sourceNames[state.source];
  renderDownload(); renderSources();
}
function renderDownload() {
  const missing = missingRoles();
  const needed = missing.length > 0;
  $('readyLine').hidden = needed || activeDownload();
  $('downloadPanel').hidden = !needed && !activeDownload();
  $('readyText').textContent = '模型已就绪';
  $('modelOrigin').textContent = state.version === 'standard' && state.scenario !== 'ready' ? '使用安装包内版本' : '使用已下载版本';
  $('sourceEntry').hidden = ['probing', 'downloading', 'verifying'].includes(state.status);
  $('downloadPercent').textContent = '';
  $('progressTrack').hidden = !activeDownload();
  $('progressTrack').classList.toggle('indeterminate', ['probing', 'verifying'].includes(state.status));
  $('progressTrack').setAttribute('aria-valuenow', String(Math.round(state.progress)));
  $('progressFill').style.width = state.progress + '%';
  $('activeSourceRow').hidden = !activeDownload();
  $('downloadButton').hidden = false; $('downloadButton').disabled = false;
  $('pauseButton').hidden = !['downloading', 'paused', 'error'].includes(state.status);
  $('pauseButton').textContent = ['paused', 'error'].includes(state.status) ? '取消' : '暂停';
  $('fallbackNote').textContent = '下载完成前，暂用安装包内的标准版。';
  const total = activeDownload() ? state.total : missing.reduce((n, r) => n + sizes[r], 0);
  const mb = Math.round(total);
  if (state.status === 'idle') {
    $('downloadTitle').textContent = '首次使用需要下载';
    $('downloadDescription').textContent = missing.length === 1 && missing[0] === 'final' && state.installed.has('streaming')
      ? '流式模型已就绪，还需下载整句模型。' : '只下载当前识别模式所需的模型。';
    $('downloadButtonText').textContent = `下载模型 · ${mb} MB`;
  } else if (state.status === 'probing') {
    $('downloadTitle').textContent = '正在自动选择下载源';
    $('downloadDescription').textContent = '比较各个来源的下载速度…';
    $('activeSourceText').textContent = '测速完成后开始下载';
    $('downloadButton').hidden = true; $('pauseButton').hidden = true;
  } else if (state.status === 'verifying') {
    $('downloadTitle').textContent = '正在校验模型';
    $('downloadDescription').textContent = '确认文件完整后，将自动启用。';
    $('downloadPercent').textContent = '100%';
    $('activeSourceText').textContent = `下载源：${sourceNames[state.activeSource]}`;
    $('downloadButton').hidden = true; $('pauseButton').hidden = true;
  } else {
    $('downloadTitle').textContent = state.status === 'error' ? '下载连接中断' : state.status === 'paused' ? '下载已暂停' : '正在下载语音模型';
    $('downloadPercent').textContent = Math.round(state.progress) + '%';
    $('downloadDescription').textContent = state.status === 'error' ? '已保留下载进度，可重试或更换下载源。' : `${Math.round(total * state.progress / 100)} / ${mb} MB`;
    $('activeSourceText').textContent = state.activeSource ? `下载源：${sourceNames[state.activeSource]}${state.source === 'auto' ? ' · 自动探测' : ''}` : '尚未选择可用来源';
    $('downloadButton').hidden = state.status === 'downloading';
    $('downloadButtonText').textContent = state.status === 'error' ? '重试下载' : '继续下载';
  }
  $('downloadDescription').classList.toggle('input-error', state.status === 'error');
  renderSources();
}
function renderSources() {
  document.querySelectorAll('input[name="source"]').forEach((input) => { input.checked = input.value === state.source; });
  $('customSourceFields').hidden = state.source !== 'custom';
  $('customError').textContent = state.source === 'custom' && state.customUrl && !isCustomValid() ? '请输入完整的 http 或 https 地址。' : '';
  $('speedButton').disabled = state.testing;
  $('speedButton').textContent = state.testing ? '测速中…' : state.speedTested ? '重新测速' : '测速';
  document.querySelectorAll('[data-speed]').forEach((node) => {
    const source = node.dataset.speed;
    node.textContent = state.testing ? '测速中…' : state.speedTested ? `${speeds[source].toFixed(1)} MB/s` : '待测速';
    node.classList.toggle('fastest', state.speedTested && !state.testing && source === 'gitee');
  });
  $('speedNote').textContent = state.testing ? '正在比较各来源的下载速度…' : state.source === 'auto'
    ? state.speedTested ? '本次 Gitee 最快；下次下载前会重新测速。' : '使用自动探测，无需手动选择。'
    : state.source === 'custom' ? '填入镜像地址后使用，下载文件仍会校验完整性。' : `已指定 ${sourceNames[state.source]}，下载时使用该来源。`;
  $('sourceDownloadNotice').hidden = !activeDownload();
  $('sourceDownloadTitle').textContent = state.status === 'paused' ? '模型下载已暂停' : state.status === 'error' ? '下载中断，可更换来源后重试' : state.status === 'verifying' ? '模型正在校验' : state.status === 'probing' ? '正在选择下载源' : `模型正在下载 · ${Math.round(state.progress)}%`;
  $('sourceDownloadDescription').textContent = state.activeSource ? `正在使用 ${sourceNames[state.activeSource]}` : '自动比较各来源的速度';
}
function probeSources(callback) {
  const probe = ++state.probeGeneration;
  state.testing = true; renderSources();
  setTimeout(() => {
    if (probe !== state.probeGeneration) return;
    state.testing = false; state.speedTested = true; renderSources();
    if (callback) callback();
  }, 1500);
}
function beginTransfer() {
  if (state.source === 'custom' && !isCustomValid()) {
    state.status = 'error'; render(); toast('请先填写有效的自定义源地址'); location.hash = 'sources'; route(); $('customUrl').focus(); return;
  }
  state.activeSource = preferredSource(); state.status = 'downloading'; render();
  clearInterval(downloadTimer);
  const generation = state.generation;
  downloadTimer = setInterval(() => {
    if (generation !== state.generation || state.status !== 'downloading') return;
    state.progress = Math.min(100, state.progress + 3.9);
    if (state.simulateFailure && state.progress >= 35) {
      state.status = 'error'; state.simulateFailure = false; $('failureCheck').checked = false;
      clearInterval(downloadTimer); render(); return;
    }
    if (state.progress >= 100) {
      clearInterval(downloadTimer); state.status = 'verifying'; render();
      verificationTimer = setTimeout(() => {
        if (generation !== state.generation) return;
        state.downloadRoles.forEach((r) => state.installed.add(r)); state.status = 'idle'; state.progress = 0;
        render(); toast('模型已就绪，下次语音输入将使用 X-ASR 2026');
      }, 1000);
    } else renderDownload();
  }, 350);
}
$('downloadButton').addEventListener('click', () => {
  if (transferBusy()) return;
  if (state.status === 'idle') {
    state.downloadRoles = missingRoles(); state.total = state.downloadRoles.reduce((n, r) => n + sizes[r], 0); state.progress = 0;
  }
  if (state.source === 'auto') { state.status = 'probing'; render(); probeSources(beginTransfer); }
  else beginTransfer();
});
$('pauseButton').addEventListener('click', () => {
  if (['paused', 'error'].includes(state.status)) { stopTimers(); state.status = 'idle'; state.progress = 0; render(); toast('已取消本次下载'); }
  else { clearInterval(downloadTimer); state.status = 'paused'; render(); }
});
$('versionSelect').addEventListener('change', (e) => { state.version = e.target.value; render(); });
$('modeSelect').addEventListener('change', (e) => { state.mode = e.target.value; render(); });
$('ramSelect').addEventListener('change', (e) => { state.ram = Number(e.target.value); if (activeDownload()) applyScenario(); else render(); });
$('scenarioSelect').addEventListener('change', (e) => { state.scenario = e.target.value; applyScenario(); });
$('permissionSelect').addEventListener('change', (e) => { state.permission = e.target.value === 'granted'; render(); });
$('grantButton').addEventListener('click', () => { state.permission = true; render(); toast('麦克风权限已允许（演示）'); });
$('failureCheck').addEventListener('change', (e) => { state.simulateFailure = e.target.checked; });
$('speedButton').addEventListener('click', () => probeSources());
document.querySelectorAll('input[name="source"]').forEach((input) => input.addEventListener('change', () => {
  state.source = input.value;
  if (state.status === 'downloading') {
    if (state.source === 'custom' && !isCustomValid()) { clearInterval(downloadTimer); state.status = 'paused'; }
    else { state.activeSource = preferredSource(); toast(`已改用 ${sourceNames[state.activeSource]}，继续下载`); }
  }
  render();
}));
$('customUrl').addEventListener('input', (e) => { state.customUrl = e.target.value.trim(); renderSources(); });
function hotwordCount() {
  const lines = $('hotwords').value.split('\n').filter((line) => line.trim());
  $('hotwordCount').textContent = `${lines.length} 个热词`;
  return lines;
}
$('hotwords').addEventListener('input', () => { hotwordCount(); $('hotwordError').textContent = ''; $('hotwords').removeAttribute('aria-invalid'); });
$('hotwords').addEventListener('blur', () => {
  const lines = hotwordCount(); let error = lines.length > 50 ? '最多填写 50 个热词。' : '';
  for (const [index, line] of $('hotwords').value.split('\n').entries()) {
    if (!line.trim()) continue;
    const parts = line.trim().replaceAll('：', ':').split(':');
    if (parts.length > 2 || !parts[0].trim() || /[\/#<>]/.test(line)) { error = `第 ${index + 1} 行格式不正确。`; break; }
    if (parts.length === 2 && (!/^\d+(\.\d)?$/.test(parts[1].trim()) || Number(parts[1]) < 1 || Number(parts[1]) > 20)) { error = `第 ${index + 1} 行权重应为 1～20。`; break; }
  }
  $('hotwordError').textContent = error; $('hotwords').setAttribute('aria-invalid', String(Boolean(error)));
});
$('hotwordToggle').addEventListener('change', (e) => { $('hotwordEditor').hidden = !e.target.checked; });
function setTheme(theme) {
  document.documentElement.dataset.theme = theme;
  $('themeButton').innerHTML = `<svg><use href="#i-${theme === 'light' ? 'moon' : 'sun'}"/></svg>`;
  $('themeButton').setAttribute('aria-label', theme === 'light' ? '切换深色外观' : '切换浅色外观');
  document.querySelector('meta[name="theme-color"]').content = theme === 'light' ? '#f5f6f4' : '#191f1c';
}
$('themeButton').addEventListener('click', () => setTheme(document.documentElement.dataset.theme === 'light' ? 'dark' : 'light'));
function toggleConditions() { $('environmentPanel').hidden = !$('environmentPanel').hidden; $('environmentButton').setAttribute('aria-expanded', String(!$('environmentPanel').hidden)); }
$('environmentButton').addEventListener('click', toggleConditions);
$('showConditions').addEventListener('click', toggleConditions);
document.addEventListener('pointerdown', (e) => { if (!$('environmentPanel').hidden && !$('environmentPanel').contains(e.target) && !$('environmentButton').contains(e.target) && !$('showConditions').contains(e.target)) { $('environmentPanel').hidden = true; $('environmentButton').setAttribute('aria-expanded', 'false'); } });
document.addEventListener('keydown', (e) => { if (e.key === 'Escape') { $('environmentPanel').hidden = true; $('environmentButton').setAttribute('aria-expanded', 'false'); $('environmentButton').focus(); } });
$('resetButton').addEventListener('click', () => { location.href = location.pathname; });
function route() {
  const hash = location.hash.slice(1); const page = ['voice', 'sources', 'settings'].includes(hash) ? hash : 'voice';
  if (currentPage) scrollPositions[currentPage] = $('appScroll').scrollTop;
  for (const name of ['voice', 'sources', 'settings']) $(name + 'Page').hidden = name !== page;
  currentPage = page; $('appScroll').scrollTop = scrollPositions[page] || 0;
  document.title = `Feelime · ${page === 'sources' ? '模型下载源' : page === 'settings' ? '设置' : '语音识别'}预览`;
}
window.addEventListener('hashchange', route);
setTheme(params.get('theme') === 'dark' ? 'dark' : 'light'); applyScenario(); route(); hotwordCount();
