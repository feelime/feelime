package com.feelime.ime

import android.Manifest
import android.app.StatusBarManager
import android.content.Intent
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.text.InputType
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.feelime.ime.update.KeyboardStore
import com.feelime.ime.update.KeyboardPackageVerifier
import com.feelime.ime.update.KeyboardUpdateErrorCode
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.feelime.ime.update.KeyboardUpdateCenter
import org.json.JSONObject
import java.security.SecureRandom

/** Thin shell around the full-settings WebView (design §6.2).
 * (assets/settings/). All layout/interaction lives in the HTML page and its
 * bridge ([SettingsBridge]); the shell keeps only what must be native:
 * permission runtime flow, system IME intents, the launch nonce consumed by
 * device gates, and the debug editor fixtures (gates drive them by
 * contentDescription). */
class SetupActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var bridge: SettingsBridge
    private lateinit var rootLayout: LinearLayout
    /** Drops callbacks already posted by SettingsBridge when this Activity is
     * finishing or has been destroyed. */
    @Volatile private var destroyed = false

    /** #85 设置页手势通道的本实例代际（onPause 只注销自己）。 */
    private var settingsChannelGen: Int? = null

    /** #60：最近一次注入页面的 insets CSS 变量脚本（去重 + 页面重载重放）。
     *  bars（systemBars/cutout）与 ime 分开记：bars 只在旋转/显示形态变化
     *  时变，可即时注入；ime 走 [imeInsetHandler] 去抖。 */
    @Volatile private var lastBarsScript: String? = null
    @Volatile private var lastImeScript: String? = null

    /** #60 的 ime insets 去抖：键盘弹起动画期间 ime 值逐帧不同，若每帧
     *  evaluateJavascript，UI 线程被 JS 桥往返反复阻塞——设置页输入字段
     *  焦点无法维持（1.3.11 门禁 9l 定罪：textarea 被 JS focus() 都夺不回
     *  焦点；v1.3.10 无此 listener 时正常）。动画中间值没有避让意义，
     *  等稳定 150ms 再注入一次。 */
    private val imeInsetHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var imeInsetRunnable: Runnable? = null

    /** K1 gate oracle: the launch nonce rides this dedicated 1px view - a
     * populated WebView a11y tree shadows the WebView's own
     * contentDescription, so the dump would never show it there. */
    private lateinit var launchMarker: android.widget.TextView

    /** Debug-only editor fixtures; visible only under
     * [EXTRA_SHOW_FIXTURES] (null on release builds). */
    private var debugFixtures: LinearLayout? = null
    private val debugFixtureViews = mutableMapOf<String, android.view.View>()
    private var debugFixtureReceiver: android.content.BroadcastReceiver? = null

    /** #fixtures-collapse：收起后的细条恢复入口（同 fixtures 仅 debug
     *  且 intent 带 extra 时可见）。自动化每次带 extra 重拉即复位展示，
     *  人手收起不被最近任务的重投 intent 反复骚扰。 */
    private var debugFixturesSliver: android.widget.Button? = null
    private var fixturesCollapsed = false
    private var pendingModelImportId: String? = null
    /** AI 草稿导出：系统文件选择器打开期间保存操作 ID，回调时归属校验。 */
    private var pendingDraftExportOperation: String? = null

    /** The system picker can cover this Activity without pausing it. Observe
     * the secure setting so the status card is refreshed as soon as the user
     * finishes choosing Feelime. */
    private val defaultImeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            refreshSettingsState()
        }
    }

    /** Keep an already visible settings page in sync with changes made by
     * another surface (for example the keyboard's quick settings). */
    private val uiLanguageListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == UiLanguage.KEY_CHOICE) {
            runOnUiThread {
                pushHello()
                bridge.pushState()
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        bridge.pushState()
    }

    /** ACTION_OPEN_DOCUMENT grants this activity a read URI for the selected
     * file. The model importer consumes it immediately through ContentResolver
     * and never requests broad shared-storage permissions. */
    private val modelDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val modelId = pendingModelImportId
        pendingModelImportId = null
        if (uri != null && modelId != null) {
            // The importer consumes the URI immediately.  Keep only the
            // transient activity grant; persisting every one-off selection
            // would accumulate provider permission entries over time.
            bridge.importModelFromUri(modelId, uri)
        }
    }

    /** ACTION_OPEN_DOCUMENT gives a one-time read grant; the bridge consumes
     * it immediately and sends the bytes through KeyboardStore.install(). */
    private val keyboardDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) bridge.installKeyboardFromUri(uri)
    }

    /** 独立键盘包（可加载键盘）：与键盘热更 zip 是两条链路，绝不能混。 */
    private val keyboardAddonDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) bridge.installKeyboardAddonFromUri(uri)
    }

    /** AI 草稿导出：CreateDocument 的 URI 回调直接写已经校验过的 zip
     *  字节；取消时不产生安装记录。 */
    private val keyboardDraftCreateLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        val operation = pendingDraftExportOperation ?: ""
        pendingDraftExportOperation = null
        if (uri != null) bridge.writeKeyboardDraftToUri(uri, operation)
        else bridge.discardPendingDraftExport(operation)
    }

    /** ACTION_OPEN_DOCUMENT for importing a rime .dict.yaml lexicon
     * (issue #37: 叠加进 custom_phrase 通道的词表导入). */
    private val dictOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) bridge.importDictFromUri(uri)
    }

    /** ACTION_OPEN_DOCUMENT for a custom key sound (#30-2): short audio
     *  copied into filesDir; SoundPool plays it on key taps. */
    private val keySoundOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) bridge.importKeySoundFromUri(uri)
    }

    /** ACTION_OPEN_DOCUMENT for the user keyboard font (#70): magic+size
     *  validated, atomically swapped into filesDir/fonts/keyboard/. */
    private val fontOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            // SAF 的 lastPathSegment 在部分提供者上是 document id
            // （真机实测「msf:491」），显示名走 DISPLAY_NAME 查询，
            // 与 baseDict 导入同款语义。
            val name = runCatching {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
            bridge.importUserFontFromUri(uri, name)
        }
    }

    /** ACTION_OPEN_DOCUMENT for the base dictionary (issue #23: device-side
     *  rebuild via librime maintenance). Display name via DISPLAY_NAME query
     *  —— SAF 的 lastPathSegment 是 document id（真机实测「msf:491」），
     *  不是文件名。 */
    private val baseDictOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = runCatching {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "dict.yaml"
            bridge.installBaseDict(uri, name)
        }
    }

    /** ACTION_OPEN_DOCUMENT for the shape-code table (issue #20). Same
     *  display-name semantics as the base-dict picker. */
    private val flypyOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val name = runCatching {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "flypy.dict.yaml"
            bridge.installFlypy(uri, name)
        }
    }

    /** ACTION_CREATE_DOCUMENT for the userdata backup export
     * (docs/design/userdata.md §1). The bridge writes through the granted
     * stream immediately; no persisted grant. */
    private val backupCreateLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) bridge.writeUserdataBackupToUri(uri)
    }

    /** ACTION_OPEN_DOCUMENT for importing a userdata backup file. */
    private val backupOpenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) bridge.restoreUserdataBackupFromUri(uri)
    }

    /** Background-image picker (WebView <input type=file>). Without this
     * override the settings page's input.click() is a silent no-op - the
     * stock WebChromeClient never shows anything (真机: 点击无效果). */
    private var pendingFileChooser: android.webkit.ValueCallback<
        Array<android.net.Uri>>? = null

    private val imagePickLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        pendingFileChooser?.onReceiveValue(
            uri?.let { arrayOf(it) }
        )
        pendingFileChooser = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        debugCrashIfRequested(intent)
        destroyed = false
        // #52 复发修复（XYNEXT：MIUI 14 / Android 13 顶底黑条）：v1.3.3
        // 的沉浸式依赖「targetSdk 35 + Android 15+」的强制 edge-to-edge，
        // Android 13/14 设备没有强制行为、decor 仍 fit 系统栏——黑条回归。
        // 显式 opt-in（WindowCompat 向下兼容），透明系统栏 + 内容铺满，
        // 安全区避让仍由页面 CSS env(safe-area-inset-*) 处理（viewport-fit
        // 已 cover）。Android 15+ 上这些 setter 是无害 no-op。
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        applyPageSystemBars()
        // route 诊断链 3/3：设置页到达（target 空 = 普通打开）。
        Diagnostics.log("route", "SetupActivity onCreate target=${intent.getStringExtra(SETUP_PAGE_EXTRA) ?: ""}")
        // P1-5 补口（真机第 5 轮 G 段定罪）：force-stop 中断安装后直接开
        // 设置页不走 FeelimeService.onCreate，卡片会残留误导性的「自定义」
        // 态——这里也扫一遍（幂等，prefs 无 installing 标记即 no-op）。
        com.feelime.ime.engine.BaseDictInstaller.sweepPending(this)
        pendingModelImportId = savedInstanceState?.getString(KEY_PENDING_MODEL_IMPORT_ID)
        pendingDraftExportOperation = savedInstanceState?.getString(
            KEY_PENDING_DRAFT_EXPORT_OP,
        )
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@SetupActivity, R.color.feelime_bg))
        }
        // targetSdk 35 强制 edge-to-edge：WebView 全屏铺满（页面背景经
        // viewport-fit=cover 填到 statusbar/手势条下，无原生深色割裂带），
        // 安全区避让交给 CSS 的 env(safe-area-inset-*)（二轮反馈：native
        // padding 让安全区露出 #0F0F18 深底，与浅色页面割裂）。
        launchMarker = android.widget.TextView(this).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setSingleLine()
            textSize = 1f
            // alpha 0 would drop the view from the a11y tree entirely (the
            // K1 gate reads it from the uiautomator dump) - 0.05 stays
            // imperceptible while remaining visible to accessibility.
            alpha = 0.05f
        }
        rootLayout.addView(launchMarker, LinearLayout.LayoutParams(1, 1))
        bridge = SettingsBridge(this, host)
        // #60：edge-to-edge 下 WebView 的 env(safe-area-inset-*) 只映射
        // 挖孔（cutout），三键导航栏不属于 cutout——无挖孔的机器 inset
        // 恒 0，CSS 避让全失效（AVD 实录：底部设置行被导航条压住）；且
        // adjustResize 在 decorFits=false 下失效，软键盘 insets 无人消费
        // （输入框被键盘盖住）。真实 insets 由 native 测得注入 CSS 变量
        // （--app-inset-* / --app-ime-bottom），settings.css 以
        // max(env(), var()) 兜住——注入的是变量不是 padding，页面背景
        // 仍铺满全屏，不会露出 1.3.9 二轮反馈的 native 深底割裂带。
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            // fixtures（debug 编辑框区）与设置页同需避让系统栏：edge-to-edge
            // 下 rootLayout 铺满全屏，WebView 用注入的 CSS 变量避让，native
            // fixtures 不避让会让最后一项沉到屏底、被三键导航/手势条整条盖住
            // （clipboard-seed 按 a11y 置零、门禁点不到；1.4.7 门禁实录）。
            debugFixtures?.setPadding(0, 0, 0, bars.bottom)
            // WindowInsets 是物理 px，页面 CSS 要 CSS px——除以 density
            // 再注入（否则 density≠1 的机器避让量随密度成倍放大）。
            val density = resources.displayMetrics.density
            fun css(px: Int) = (px / density).toInt().toString() + "px"
            val barsScript = buildString {
                append("document.documentElement.style.setProperty('--app-inset-top','").append(css(bars.top)).append("');")
                append("document.documentElement.style.setProperty('--app-inset-bottom','").append(css(bars.bottom)).append("');")
                append("document.documentElement.style.setProperty('--app-inset-left','").append(css(bars.left)).append("');")
                append("document.documentElement.style.setProperty('--app-inset-right','").append(css(bars.right)).append("');")
            }
            if (barsScript != lastBarsScript) {
                lastBarsScript = barsScript
                pushScript(barsScript)
            }
            val imeScript = buildString {
                append("document.documentElement.style.setProperty('--app-ime-bottom','").append(css(ime.bottom)).append("');")
                // 键盘弹起注入完成后重滚获焦元素：focusin 时刻的同步滚动
                // 会被 clamp（此刻 --app-ime-bottom 还没落到 body padding，
                // 文档高度不够，scrollIntoView 的目标 scrollY 超出上限，
                // AVD 实录被压回原位）；兜底 setTimeout 又撞上键盘弹起的
                // 窗口 timer 冻结整批丢。注入是 native 侧 evaluate，执行
                // 不依赖页面 timer——在这里重滚一次即可到位。
                append("var a=document.activeElement;")
                // #83：重滚只认会弹键盘的文字控件（与 settings.js focusin
                // 的白名单同源）——checkbox 获焦不弹键盘，居中滚动会把
                // 页面跳到开关处（用户实录）。
                append("var ok=a&&((a.tagName==='TEXTAREA'&&!a.readOnly)||(a.tagName==='INPUT'&&!a.readOnly&&['text','search','url','password','number','email','tel'].indexOf(a.type)>=0));")
                append("if(ok&&a.scrollIntoView)a.scrollIntoView({block:'center',behavior:'instant'});")
            }
            // ime 动画帧只重排去抖窗口，不注入（见 imeInsetHandler 注释）。
            imeInsetRunnable?.let { imeInsetHandler.removeCallbacks(it) }
            imeInsetRunnable = Runnable {
                if (destroyed) return@Runnable
                if (imeScript != lastImeScript) {
                    lastImeScript = imeScript
                    pushScript(imeScript)
                }
            }.also { imeInsetHandler.postDelayed(it, 150) }
            // WebView M139 起会用下发的 IME inset 缩小 visualViewport。
            // 设置页已用同一 inset 排版和补滚，交给页面这一层处理，保留系统栏和挖孔数据。
            androidx.core.view.WindowInsetsCompat.Builder(insets)
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.NONE)
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), false)
                .build()
        }
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
            false,
            defaultImeObserver,
        )
        UiLanguage.preferences(this)
            .registerOnSharedPreferenceChangeListener(uiLanguageListener)
        // Design §5.3 pattern: a fresh random token per page load, pushed to
        // JS through onBridgeHello; every bridge call carries it back.
        bridge.pageToken = newToken()
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            // Settings content is local-only; never let the page wander off.
            settings.allowContentAccess = false
            // 外观预览把真键盘页面嵌成 iframe（file:///android_asset/...）。
            // API 30+ 默认 false 会把子 frame 的 file URL 整个拒成空文档
            // （主 frame 的 android_asset 不受此开关影响）；导航仍被
            // shouldOverrideUrlLoading 锁死，FromFileURLs 保持 false。
            settings.allowFileAccess = true
            settings.allowFileAccessFromFileURLs = false
            // 设置页是 file:// 资产：WebView 的缓存按 URL 命中，APK 升级
            // 后同一 URL 可能继续返回旧 JS（ace 验收现场：release 旧包与
            // dev 新包混淆，删除按钮顺序对不上）。页面入口和每个子资源
            // 都带安装时间戳版本，升级后必换 URL；这里再禁一层缓存。
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?, request: android.webkit.WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    val url = request?.url ?: return null
                    if (url.scheme == "https" && url.host == BackgroundImageStore.HOST &&
                        url.path.orEmpty().startsWith(BackgroundImageStore.PREFIX)
                    ) return BackgroundImageStore.response(this@SetupActivity, url.path.orEmpty())
                        ?: android.webkit.WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                            emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    return null
                }
                // 外观预览的键盘 iframe（?preview=1）是唯一放行的子 frame；
                // 其余一切导航（主 frame 含内）全部拒绝，设置页不允许漂移。
                // 例外（许可三级页）：http(s) 链接转系统浏览器打开，页面
                // 本体不跳转——组件致谢的上游链接只有这一条外跳通道。
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                ): Boolean {
                    val url = request?.url ?: return true
                    if (url.scheme == "http" || url.scheme == "https") {
                        runCatching {
                            startActivity(android.content.Intent(
                                android.content.Intent.ACTION_VIEW, url,
                            ))
                        }
                        return true
                    }
                    return !(request.isForMainFrame == false
                        && url.scheme == "file"
                        && url.path?.startsWith("/android_asset/keyboard/") == true)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!canTouchWebView() || view !== webView) return
                    Log.i(TAG, "settings page finished: $url")
                    pushHello()
                    routeToSetupTarget()
                }

                // 与键盘共用渲染进程：这里不处理，系统会连同输入法服务
                // 一起结束。
                override fun onRenderProcessGone(
                    view: WebView,
                    detail: android.webkit.RenderProcessGoneDetail,
                ): Boolean = recoverSettingsRenderer(view, detail)
            }
            webChromeClient = object : android.webkit.WebChromeClient() {
                // FileChooserParams is an inner class of WebChromeClient -
                // referencing it as android.webkit.FileChooserParams does
                // not resolve (compileDirectDebugKotlin).
                // Settings-page JS errors surface as logs ( 探针教训:
                // 无日志的前台调试 = 猜谜).
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
                    Log.w(TAG, "console: ${message?.message() ?: "?"} @${message?.lineNumber() ?: "?"}")
                    return true
                }

                /** <input type=file> 落到这里;不覆写时选择器永远不弹,
                 *  页面的 input.click() 静默无效(背景图片入口)。 */
                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
                    params: android.webkit.WebChromeClient.FileChooserParams,
                ): Boolean {
                    if (pendingFileChooser != null) {
                        callback.onReceiveValue(null)
                        return true
                    }
                    pendingFileChooser = callback
                    imagePickLauncher.launch("image/*")
                    return true
                }
            }
        }
        webView.addJavascriptInterface(bridge, BRIDGE_NAME)
        val assetVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        webView.loadUrl(
            "file:///android_asset/settings/index.html?v=$assetVersion",
        )
        rootLayout.addView(webView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
        ))
        if (BuildConfig.DEBUG) {
            // Device-gate fixtures (selected-range backspace, search action…)
            // stay native: they seed real InputConnections for the suites.
            // Fix: collapsed behind a toggle after they squeezed the
            // settings WebView. The toggle itself is GONE too -
            // the fixtures now show only when the activity is started with
            // EXTRA_SHOW_FIXTURES (automation passes it; humans never see
            // the block at all). No in-page entry exists on purpose.
            // #fixtures-collapse：顶部加「收起测试项」——验证脚本反复带
            // extra 拉起后最近任务也原样重投 intent，人手只能强退清场；
            // 一键收起留细条恢复，自动化下次带 extra 拉起自动复位。
            val fixtures = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val collapseBar = android.widget.Button(this).apply {
                text = "收起测试项"
                textSize = 12f
                isAllCaps = false
                setPadding(24, 8, 24, 8)
                minHeight = 0
                minimumHeight = 0
                setOnClickListener { setFixturesCollapsed(true) }
            }
            fixtures.addView(collapseBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
            debugFixtures = fixtures
            addDebugEditorFixtures(fixtures)
            rootLayout.addView(fixtures, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            debugFixturesSliver = android.widget.Button(this).apply {
                text = "··· 显示测试项（debug）"
                textSize = 11f
                isAllCaps = false
                setPadding(24, 4, 24, 4)
                minHeight = 0
                minimumHeight = 0
                visibility = android.view.View.GONE
                setOnClickListener { setFixturesCollapsed(false) }
            }
            rootLayout.addView(debugFixturesSliver, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            applyFixturesVisibility(intent)
            registerDebugFixtureReceiver()
        }
        setContentView(rootLayout)
        updateSetupLaunchMarker(intent)
        takeSetupTarget(intent)
        onBackPressedDispatcher.addCallback(this) {
            if (bridge.settingsOverlayOpen) {
                bridge.settingsOverlayOpen = false
                bridge.evaluate("window.FeelimeSettings && window.FeelimeSettings.backPressed()")
                return@addCallback
            }

            // 定制按键编辑态/脏态（2026-10-04 用户裁定）：BACK 先问页面——
            // 弹确认框（放弃编辑/继续、丢弃/留下），用户选择由页面收口，
            // 本次 BACK 不翻页不退出。必须同页才转（review P1-2）：字段由
            // JS 变化点上报，页内 ‹ 离开不走编辑态出口时可能残留 true——
            // 无 subPageName 门闸的话 BACK 在任意页被吞、finish() 永远
            // 走不到。subPageName 由 reportPage 维护，对残留状态免疫。
            if ((bridge.ckEditing || bridge.ckDirty) && bridge.subPageName in setOf("customkeys", "ckcommon")) {
                bridge.evaluate(
                    "window.FeelimeSettings && window.FeelimeSettings.backPressed" +
                        " && window.FeelimeSettings.backPressed()",
                )
                return@addCallback
            }
            // A sub-page is open - the first BACK returns home
            // (design §6.2). The flag is also cleared here because the
            // evaluateJavascript round-trip is async; a fast second tap must
            // not finish the activity mid-navigation. The page re-reports
            // its state after showPage lands anyway.
            if (bridge.onSubPage) {
                // 逐级返回（issue #17 三级页）：目标页由页面 ‹ 按钮的
                // data-back 随 reportPage 上报（userwords → dict、
                // customkeys → input、licenses → about…），壳侧不再维护
                // 第二份映射——那份 when 漂移过（自造词/定制按键落回 home）。
                val parent = bridge.subPageParent
                bridge.onSubPage = false
                bridge.evaluate(
                    "window.FeelimeSettings && window.FeelimeSettings.showPage" +
                        " && window.FeelimeSettings.showPage('" + parent + "')",
                )
            } else {
                finish()
            }
        }
        if (intent.getStringExtra(KeyboardUpdateCenter.INBOX_EXTRA) != null) installFromInbox()
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun pushHello() {
        val payload = JSONObject()
            .put("token", bridge.pageToken)
            .put("theme", themeName())
            .put("uiLanguage", UiLanguage.choice(this))
            .put("uiLocale", UiLanguage.locale(this))
            .put("appIcon", com.feelime.ime.appIconDataUri(this))
        bridge.evaluate("window.FeelimeSettings && window.FeelimeSettings.onBridgeHello($payload)")
        // 页面（重）加载后 documentElement 上的 CSS 变量随 DOM 重置——
        // ready 时机重放一次最近 insets（#60，bars 与 ime 各自重放）。
        pushScript(lastBarsScript)
        pushScript(lastImeScript)
    }

    /** #60 的 insets 注入（空脚本直接跳过）。 */
    private fun pushScript(script: String?) {
        if (script == null || !canTouchWebView()) return
        runCatching { webView.evaluateJavascript(script, null) }
            .onFailure { Log.w(TAG, "inset css push failed", it) }
    }

    private fun applyPageSystemBars() {
        // Settings follow the system theme; keyboard color mode is a
        // separate preference and must not change icons over this page.
        val lightBars = themeName() != "dark"
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    private fun themeName(): String {
        val night = resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return if (night == android.content.res.Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
    }

    override fun onResume() {
        super.onResume()
        applyPageSystemBars()
        // #85：先注册设置页脚本通道（IME 上滑删/下滑恢复手势直连页面
        // JS；代际注册，旋转重建时旧实例的 onPause 不清新实例的通道）
        // ——再刷新状态：refreshSettingsState→pushHello 会触发页面重报
        // 焦点/能力，必须落在注册完成的通道上（codex 复审 P2）。
        settingsChannelGen = ImeSettingsChannel.register { script ->
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching { webView.evaluateJavascript(script, null) }
            }
        }
        bridge.channelGeneration = settingsChannelGen ?: -1
        // Resolve the current preference on every show; the process may have
        // survived while the keyboard or another settings instance changed it.
        refreshSettingsState()
    }

    override fun onPause() {
        settingsChannelGen?.let(ImeSettingsChannel::unregister)
        settingsChannelGen = null
        bridge.channelGeneration = -1
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_PENDING_MODEL_IMPORT_ID, pendingModelImportId)
        outState.putString(KEY_PENDING_DRAFT_EXPORT_OP, pendingDraftExportOperation)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        // Set this before releasing the bridge so a queued host callback sees
        // the destroyed state even if it runs between the two operations.
        destroyed = true
        debugFixtureReceiver?.let {
            runCatching { unregisterReceiver(it) }
            debugFixtureReceiver = null
        }
        imeInsetRunnable?.let { imeInsetHandler.removeCallbacks(it) }
        contentResolver.unregisterContentObserver(defaultImeObserver)
        UiLanguage.preferences(this)
            .unregisterOnSharedPreferenceChangeListener(uiLanguageListener)
        bridge.release()
        super.onDestroy()
    }

    private val host = object : SettingsBridge.Host {
        override fun evaluate(script: String) {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching { webView.evaluateJavascript(script, null) }
                    .onFailure { Log.w(TAG, "settings WebView callback dropped", it) }
            }
        }

        override fun requestMicPermission() {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        override fun hideKeyboard() {
            runOnUiThread {
                if (canTouchWebView()) {
                    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                        .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
                }
            }
        }

        override fun showImeEnableSettings() {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }

        override fun showImePicker() {
            getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        }

        override fun onSettingsPageReady() {
            rerouteSetupTargetOnReady()
        }

        override fun openModelDocument(modelId: String) {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                pendingModelImportId = modelId
                runCatching {
                    // Files providers can label .tar.bz2 with different MIME types.
                    // The importer checks the archive format and verifies every model file.
                    modelDocumentLauncher.launch(arrayOf("*/*"))
                }.onFailure { Log.w(TAG, "model picker launch dropped", it) }
            }
        }

        override fun openDictDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    dictOpenLauncher.launch(arrayOf(
                        "text/*",
                        "application/octet-stream",
                        "application/yaml",
                        "application/x-yaml",
                    ))
                }.onFailure { Log.w(TAG, "dict picker launch dropped", it) }
            }
        }

        override fun openKeySoundDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    keySoundOpenLauncher.launch(arrayOf("audio/*", "application/ogg"))
                }.onFailure { Log.w(TAG, "key sound picker launch dropped", it) }
            }
        }

        override fun openFontDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    // SAF 对字体 MIME 上报不一（octet-stream 常见）：
                    // 放宽选择，真校验在 KeyboardFontStore 的魔数。
                    fontOpenLauncher.launch(arrayOf(
                        "application/octet-stream",
                        "font/ttf", "font/otf",
                        "application/x-font-ttf", "application/x-font-otf",
                    ))
                }.onFailure { Log.w(TAG, "font picker launch dropped", it) }
            }
        }

        override fun openBaseDictDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    baseDictOpenLauncher.launch(arrayOf(
                        "text/*",
                        "application/octet-stream",
                        "application/yaml",
                        "application/x-yaml",
                        // #35：万象 Lite 是多文件包（umbrella + dicts/*.lite），
                        // zip 整包导入。
                        "application/zip",
                        "application/x-zip-compressed",
                    ))
                }.onFailure { Log.w(TAG, "base-dict picker launch dropped", it) }
            }
        }

        override fun openFlypyDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    flypyOpenLauncher.launch(arrayOf(
                        "text/*",
                        "application/octet-stream",
                        "application/yaml",
                        "application/x-yaml",
                        // #20：rime-flypy 形态是「伞 + flypy/ 分表」目录，
                        // 用户打包 zip 导入（条目在 picker 里禁用就是 mime
                        // 没放行，AVD 实测）。
                        "application/zip",
                        "application/x-zip-compressed",
                    ))
                }.onFailure { Log.w(TAG, "flypy picker launch dropped", it) }
            }
        }

        override fun openKeyboardDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    keyboardDocumentLauncher.launch(arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/octet-stream",
                    ))
                }.onFailure { Log.w(TAG, "keyboard package picker launch dropped", it) }
            }
        }

        override fun openKeyboardAddonDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    keyboardAddonDocumentLauncher.launch(arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/octet-stream",
                    ))
                }.onFailure { Log.w(TAG, "keyboard addon picker launch dropped", it) }
            }
        }

        override fun createKeyboardDraftDocument(name: String, operationId: String) {
            if (!canTouchWebView()) {
                bridge.discardPendingDraftExport(operationId)
                return
            }
            runOnUiThread {
                if (!canTouchWebView()) {
                    bridge.discardPendingDraftExport(operationId)
                    return@runOnUiThread
                }
                pendingDraftExportOperation = operationId
                runCatching { keyboardDraftCreateLauncher.launch(name) }
                    .onFailure {
                        Log.w(TAG, "keyboard draft export picker launch dropped", it)
                        pendingDraftExportOperation = null
                        bridge.discardPendingDraftExport(operationId)
                    }
            }
        }

        override fun createBackupDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                val stamp = java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmm", java.util.Locale.US,
                ).format(java.util.Date())
                runCatching {
                    backupCreateLauncher.launch("feelime-backup-$stamp.json")
                }.onFailure { Log.w(TAG, "backup create picker launch dropped", it) }
            }
        }

        override fun openBackupDocument() {
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                runCatching {
                    backupOpenLauncher.launch(arrayOf(
                        "application/json",
                        "application/octet-stream",
                        "text/*",
                    ))
                }.onFailure { Log.w(TAG, "backup open picker launch dropped", it) }
            }
        }

        override fun addImeShortcut() = requestImeShortcut()

        override fun addImeTile() = requestImeTile()

        override fun onSettingsChanged() {
            // SettingsBridge invokes this from its preference listener so the
            // hello payload and the page theme/language switch together.
            if (!canTouchWebView()) return
            runOnUiThread {
                if (!canTouchWebView()) return@runOnUiThread
                pushHello()
            }
        }
    }

    /** 旧 WebView 已不可用：销毁并重建 Activity，页面从头加载。 */
    private fun recoverSettingsRenderer(
        view: WebView,
        detail: android.webkit.RenderProcessGoneDetail,
    ): Boolean {
        val recover = destroyed || isFinishing ||
            rendererRecovery.tryAcquire(android.os.SystemClock.elapsedRealtime())
        Diagnostics.log("bridge", "settingsRendererGone crash=${detail.didCrash()} recover=$recover")
        if (!recover) return false
        val rebuild = !destroyed && !isFinishing
        // 重建前到达的回调不得再碰已销毁的 WebView（canTouchWebView）。
        destroyed = true
        pendingFileChooser = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (rebuild) recreate()
        return true
    }

    private fun canTouchWebView(): Boolean =
        !destroyed && !isFinishing && !isDestroyed && ::webView.isInitialized

    private fun refreshSettingsState() {
        if (!canTouchWebView()) return
        runOnUiThread {
            if (!canTouchWebView()) return@runOnUiThread
            pushHello()
            bridge.pushState()
        }
    }

    /** Shortcut artwork: the Feelime mark on a full-bleed dark square with a
     * green ON pip at the top-right (adaptive: the launcher crops it; the
     * bottom-right app badge stays clear of the pip). */
    private fun shortcutIconBitmap(context: android.content.Context): Bitmap {
        val size = 108
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.parseColor("#11121A")
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        val drawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(
            context, R.drawable.ic_tile_feelime,
        )!!
        val mark = (size * 0.5f).toInt()
        drawable.setBounds(
            (size * 0.08f).toInt(), (size * 0.28f).toInt(),
            (size * 0.08f).toInt() + mark, (size * 0.28f).toInt() + mark,
        )
        drawable.draw(canvas)
        val pip = size * 0.52f
        paint.color = Color.parseColor("#09D967")
        canvas.drawCircle(size * 0.68f, size * 0.32f, pip / 2, paint)
        paint.color = Color.WHITE
        paint.textSize = pip * 0.46f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(
            "ON", size * 0.68f,
            size * 0.32f - (paint.descent() + paint.ascent()) / 2,
            paint,
        )
        return bitmap
    }

    private fun pickerIntent(): Intent = Intent(this, ImePickerActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
        )
    }

    /** Request a launcher-pinned shortcut. Android still shows the launcher's
     * own confirmation UI; this app never writes DEFAULT_INPUT_METHOD. */
    private fun requestImeShortcut() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        val manager = getSystemService(ShortcutManager::class.java)
        if (manager == null || !manager.isRequestPinShortcutSupported) {
            Toast.makeText(this, R.string.shortcut_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        val shortcut = ShortcutInfo.Builder(this, SHORTCUT_ID)
            .setShortLabel(getString(R.string.shortcut_ime_short))
            .setLongLabel(getString(R.string.shortcut_ime_long))
            .setIcon(Icon.createWithAdaptiveBitmap(shortcutIconBitmap(this)))
            .setIntent(pickerIntent())
            .build()
        val accepted = manager.requestPinShortcut(shortcut, null)
        Toast.makeText(
            this,
            if (accepted) R.string.shortcut_request_sent else R.string.shortcut_request_rejected,
            Toast.LENGTH_LONG,
        ).show()
    }

    /** Android 13+ can show the system's add-tile confirmation. Older systems
     * still expose the same tile through the manual control-center editor. */
    private fun requestImeTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.ime_tile_manual_steps, Toast.LENGTH_LONG).show()
            return
        }
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, R.string.ime_tile_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, ImeTileService::class.java),
            getString(R.string.ime_tile_name),
            Icon.createWithResource(this, R.drawable.ic_tile_feelime),
            mainExecutor,
        ) { result ->
            val message = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.ime_tile_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.ime_tile_already_added
                else -> R.string.ime_tile_request_rejected
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugCrashIfRequested(intent)
        Diagnostics.log("route", "SetupActivity onNewIntent target=${intent.getStringExtra(SETUP_PAGE_EXTRA) ?: ""}")
        setIntent(intent)
        updateSetupLaunchMarker(intent)
        takeSetupTarget(intent)
        routeToSetupTarget()
        // The fixtures follow the launch intent in BOTH entries (the
        // activity is singleTop - a relaunch with the extra lands here).
        // #fixtures-collapse：显式带 extra 的拉起视为自动化请求，复位
        // 展示（套件永远拿得到测试框）；无 extra（最近任务重投旧 intent
        // 以外的常规打开）则隐藏。
        if (BuildConfig.DEBUG) {
            if (intent.getBooleanExtra(EXTRA_SHOW_FIXTURES, false)) fixturesCollapsed = false
            applyFixturesVisibility(intent)
        }
        if (intent.getStringExtra(KeyboardUpdateCenter.INBOX_EXTRA) != null) installFromInbox()
    }

    /** 仅 debug 取证门禁：在真实主线程抛异常，避免系统 am crash 的平台差异。 */
    private fun debugCrashIfRequested(intent: Intent) {
        if (BuildConfig.DEBUG && Diagnostics.isRecording() &&
            intent.getBooleanExtra(EXTRA_DEBUG_JAVA_CRASH, false)) {
            intent.removeExtra(EXTRA_DEBUG_JAVA_CRASH)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                throw IllegalStateException("controlled diagnostics Java crash")
            }
        }
    }

    /** Installs the ZIP pushed by scripts/push-keyboard.sh (same mechanism). */
    private fun installFromInbox() {
        val file = KeyboardUpdateCenter.inboxFile(this)
        if (!file.isFile) return
        runCatching {
            val bytes = file.readBytes()
            file.delete()
            when (val result = KeyboardUpdateCenter.store(this).install(bytes)) {
                is KeyboardStore.InstallResult.Ok -> KeyboardUpdateCenter.notifyUpdated(this)
                is KeyboardStore.InstallResult.Fail -> {
                    // 设计 docs/design/userdata.md §3：inbox 推送遇签名不符
                    // 也给确认通道（设置页走 bridge 的 pending/confirm）。
                    if (result.code == KeyboardUpdateErrorCode.SIGNATURE_BAD) {
                        confirmBadSignatureInstall(bytes)
                    }
                }
            }
        }
        bridge.pushState()
    }

    private fun confirmBadSignatureInstall(bytes: ByteArray) {
        runOnUiThread {
            android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.keyboard_signature_bad_title))
                .setMessage(getString(R.string.keyboard_signature_bad_message))
                .setPositiveButton(R.string.keyboard_signature_bad_confirm) { _, _ ->
                    runCatching {
                        val result = KeyboardUpdateCenter.store(this)
                            .install(bytes, confirmBadSignature = true)
                        if (result is KeyboardStore.InstallResult.Ok) {
                            KeyboardUpdateCenter.notifyUpdated(this)
                        }
                    }
                    bridge.pushState()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun updateSetupLaunchMarker(intent: Intent) {
        val nonce = intent.getLongExtra(SETUP_LAUNCH_EXTRA, 0L)
        launchMarker.contentDescription = "$SETUP_LAUNCH_DESCRIPTION_PREFIX$nonce"
    }

    /** 快捷设置 tile 直达（SETUP_PAGE_EXTRA）：页面加载后调设置页的
     *  focusSetting(id)——它自己翻页（目标可能在 input 之外的页）、滚到
     *  整行并呼吸提醒。onPageFinished 时 JS 未必初始化完，注入的脚本自带
     *  轮询重试（30×200ms）；页面 ready（ready ping）时再重放一次兜底
     *  ——冷启动 WebView 慢于轮询窗口时第一次会落空。锚点：quickPairA=
     *  快捷切换对、menuModesRow=长按菜单、customTitle=定制键盘卡。 */
    private var pendingSetupTarget = ""

    private fun takeSetupTarget(intent: Intent) {
        pendingSetupTarget = intent.getStringExtra(SETUP_PAGE_EXTRA) ?: ""
    }

    /** 注入一次 focusSetting 调用；命中（同步返回 true）才消费 pending，
     *  否则 Kotlin 侧延迟重试。不能把轮询/Promise 放进注入脚本：
     *  evaluateJavascript 不 await Promise，回调只拿到 "{}"——上一版
     *  因此永远判不成 true，pending 不清、ready 每次重放旧锚，覆盖
     *  用户后续的搜索定位（实测「搜背景被拉回旧锚」）。 */
    private fun routeToSetupTarget(attempt: Int = 0) {
        val target = pendingSetupTarget
        if (target.isEmpty()) return
        runOnUiThread {
            if (!canTouchWebView()) return@runOnUiThread
            runCatching {
                webView.evaluateJavascript(
                    "(window.FeelimeSettings&&window.FeelimeSettings.focusSetting)?" +
                        "window.FeelimeSettings.focusSetting('" + target + "'):'pending'",
                ) { r ->
                    if (!canTouchWebView()) return@evaluateJavascript
                    when {
                        r == "true" -> {
                            pendingSetupTarget = ""
                            // route 诊断链 4/4：锚命中（含重试次数——冷启
                            // 动 WebView 慢时会 >0，配合 3/3 看到达与命中
                            // 的间隔）。
                            Diagnostics.log("route", "target hit=$target attempt=$attempt")
                        }
                        // JS 未就绪（'pending'）或锚未命中：页面加载慢于
                        // 首次注入，Kotlin 侧重试（约 40×250ms）。
                        attempt < 40 -> webView.postDelayed(
                            { routeToSetupTarget(attempt + 1) }, 250)
                        else -> Diagnostics.log("route", "target MISS=$target retries exhausted")
                    }
                }
            }
        }
    }

    /** 页面 ready（SettingsBridge.ready）时重放未消费的 pending：冷启动
     *  WebView 慢于重试窗口时路由落空，ready 是 JS 完全就绪的确定时机。
     *  只消费 pending（一次性语义），已完成的锚不会越权重放。 */
    private fun rerouteSetupTargetOnReady() {
        if (pendingSetupTarget.isEmpty()) return
        routeToSetupTarget()
    }

    /** #fixtures-collapse：收起/展开调试测试区（会话级，无 pref）。
     *  可见性 = intent 带 extra（自动化/最近任务重投）且未收起；
     *  收起时留细条恢复入口。 */
    private fun setFixturesCollapsed(collapsed: Boolean) {
        fixturesCollapsed = collapsed
        applyFixturesVisibility(intent)
    }

    private fun applyFixturesVisibility(intent: Intent) {
        val requested = intent.getBooleanExtra(EXTRA_SHOW_FIXTURES, false)
        debugFixtures?.visibility =
            if (requested && !fixturesCollapsed) android.view.View.VISIBLE else android.view.View.GONE
        debugFixturesSliver?.visibility =
            if (requested && fixturesCollapsed) android.view.View.VISIBLE else android.view.View.GONE
    }

    /**
     * Real InputConnection fixtures for device gates. They intentionally live
     * in the host Activity (instead of a mock bridge), and are omitted from
     * release builds so the production setup surface stays unchanged.
     */
    private fun addDebugEditorFixtures(parent: LinearLayout) {
        fun fixture(description: String, configure: EditText.() -> Unit) {
            val view = EditText(this).apply {
                contentDescription = description
                setTextColor(Color.WHITE)
                setHintTextColor(0xff77778f.toInt())
                setBackgroundColor(0xff1e1e30.toInt())
                setPadding(dp(14), dp(10), dp(14), dp(10))
                configure()
            }
            debugFixtureViews[description] = view
            parent.addView(view, matchWidth(top = 8))
        }

        // §6: the release 输入测试 lives in the HTML page; gates need a
        // native EditText they can locate by description and read exactly.
        fixture(TEST_INPUT_DESCRIPTION) {
            // No hint: an empty EditText's a11y text reports the hint, which
            // the upgrade gate (expects text == "") would read as a failure.
            setSingleLine(true)
        }
        fixture(SELECTION_INPUT_DESCRIPTION) {
            hint = "debug: selected-range backspace"
            setSingleLine(true)
            // Reseed unconditionally on every focus gain: earlier cases or
            // runs leave arbitrary residue here, and the first-launch gate needs the
            // exact 'abcd'+range precondition each time.
            setOnFocusChangeListener { _, focused ->
                if (focused) {
                    setText("abcd")
                    // A tap assigns its cursor after onFocusChanged. Post the
                    // range so the device gate exercises selected-text
                    // deletion instead of accidentally testing end deletion.
                    postDelayed({ if (hasFocus()) setSelection(1, 3) }, 300)
                }
            }
        }
        fixture(MULTILINE_INPUT_DESCRIPTION) {
            hint = "debug: multiline enter"
            setSingleLine(false)
            minLines = 2
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val searchResult = android.widget.TextView(this).apply {
            contentDescription = SEARCH_RESULT_IDLE_DESCRIPTION
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        debugFixtureViews[SEARCH_RESULT_IDLE_DESCRIPTION] = searchResult
        fixture(SEARCH_INPUT_DESCRIPTION) {
            hint = "debug: search editor action"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
            setOnEditorActionListener { _, actionId, _ ->
                val fired = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                if (fired) searchResult.contentDescription = SEARCH_RESULT_FIRED_DESCRIPTION
                fired
            }
        }
        parent.addView(searchResult, LinearLayout.LayoutParams(1, 1))
        fixture(PASSWORD_INPUT_DESCRIPTION) {
            hint = "debug: password input"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        }
        addClipboardSeed(parent)
    }

    /** debug-only device fixture: seeds a real system clipboard entry. */
    private fun addClipboardSeed(parent: LinearLayout) {
        val seedBtn = button(t(this, "写入测试剪贴板", "Write test clipboard")) {
            val seedId = android.os.SystemClock.elapsedRealtime()
            val text = "feelime-clip-$seedId"
            val manager = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            manager.setPrimaryClip(android.content.ClipData.newPlainText("feelime", text))
            android.util.Log.d(TAG, "clipboardSeedId=$seedId")
        }.apply { contentDescription = CLIPBOARD_SEED_DESCRIPTION }
        debugFixtureViews[CLIPBOARD_SEED_DESCRIPTION] = seedBtn
        parent.addView(seedBtn, matchWidth(top = 8))
    }

    /** Debug-only fast oracle for AVD gates: reads/clears/focuses the real native
     *  EditText fixtures directly on the UI thread instead of invoking full-screen
     *  uiautomator dumps (~50ms vs ~2500ms). Never registered in release builds. */
    private fun registerDebugFixtureReceiver() {
        if (!BuildConfig.DEBUG || debugFixtureReceiver != null) return
        val action = "$packageName.DEBUG_FIXTURE"
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: Intent?) {
                if (destroyed || intent == null) return
                val op = intent.getStringExtra("op") ?: "read"
                val desc = intent.getStringExtra("desc") ?: TEST_INPUT_DESCRIPTION
                val resp = org.json.JSONObject()
                if (op == "focus" || op == "expand") {
                    fixturesCollapsed = false
                    debugFixtures?.visibility = android.view.View.VISIBLE
                    debugFixturesSliver?.visibility = android.view.View.GONE
                }
                val view = debugFixtureViews[desc]
                if (view == null) {
                    resp.put("ok", false).put("error", "unknown_desc")
                } else {
                    if (op == "clear" && view is EditText) {
                        view.setText("")
                        val imm = getSystemService(INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager
                        imm?.restartInput(view)
                    } else if (op == "set_text" && view is EditText) {
                        val txt = intent.getStringExtra("text") ?: ""
                        view.setText(txt)
                        view.setSelection(txt.length)
                        val imm = getSystemService(INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager
                        imm?.restartInput(view)
                    } else if (op == "focus") {
                        view.requestFocus()
                        val imm = getSystemService(INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager
                        imm?.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    } else if (op == "seed_clipboard") {
                        val custom = intent.getStringExtra("text")
                        val text = if (!custom.isNullOrEmpty()) custom
                            else "feelime-clip-${android.os.SystemClock.elapsedRealtime()}"
                        val mgr = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        mgr.setPrimaryClip(android.content.ClipData.newPlainText("feelime", text))
                        resp.put("seeded", text)
                    }
                    val loc = IntArray(2)
                    view.getLocationOnScreen(loc)
                    val bounds = org.json.JSONArray()
                        .put(loc[0]).put(loc[1])
                        .put(loc[0] + view.width).put(loc[1] + view.height)
                    resp.put("ok", true)
                        .put("bounds", bounds)
                        .put("visible", view.isShown && view.width > 0 && view.height > 0)
                        .put("focused", view.hasFocus())
                        .put("desc", view.contentDescription?.toString() ?: "")
                    if (view is EditText) {
                        resp.put("text", view.text?.toString() ?: "")
                    }
                }
                val b64 = android.util.Base64.encodeToString(
                    resp.toString().toByteArray(Charsets.UTF_8),
                    android.util.Base64.NO_WRAP,
                )
                resultCode = android.app.Activity.RESULT_OK
                resultData = b64
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            receiver,
            android.content.IntentFilter(action),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        debugFixtureReceiver = receiver
    }

    private fun button(label: String, action: () -> Unit) = android.widget.Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun matchWidth(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "FeelimeSettingsShell"
        /** 进程级：recreate() 会换 Activity 实例，限流计数必须跨实例保留。 */
        private val rendererRecovery = RendererRecoveryPolicy()
        const val TEST_INPUT_DESCRIPTION = "feelime-test-input"
        /** Suites expand the collapsed debug fixtures through this desc. */
        const val SELECTION_INPUT_DESCRIPTION = "feelime-selection-input"
        const val MULTILINE_INPUT_DESCRIPTION = "feelime-multiline-input"
        const val SEARCH_INPUT_DESCRIPTION = "feelime-search-input"
        const val SEARCH_RESULT_IDLE_DESCRIPTION = "feelime-search-action:idle"
        const val SEARCH_RESULT_FIRED_DESCRIPTION = "feelime-search-action:fired"
        const val PASSWORD_INPUT_DESCRIPTION = "feelime-password-input"
        const val SETUP_LAUNCH_EXTRA = "com.feelime.ime.extra.SETUP_LAUNCH_NONCE"

        /** 快捷设置 tile 直达的目标卡（custom=定制键盘，keyboards=键盘选择）。
         *  值是设置页 JS 侧的锚 id，SetupActivity 就绪后注入路由脚本。 */
        const val SETUP_PAGE_EXTRA = "com.feelime.ime.extra.SETUP_TARGET"
        const val SETUP_LAUNCH_DESCRIPTION_PREFIX = "feelime-setup-launch:"
        // Debug fixtures show ONLY when the launcher passes this
        // boolean extra (automation does; humans never see the block).
        const val EXTRA_SHOW_FIXTURES = "com.feelime.ime.extra.SHOW_DEBUG_FIXTURES"
        const val EXTRA_DEBUG_JAVA_CRASH = "com.feelime.ime.extra.DEBUG_JAVA_CRASH"
        const val CLIPBOARD_SEED_DESCRIPTION = "feelime-clipboard-seed"
        private const val SHORTCUT_ID = "ime-picker"
        private const val KEY_PENDING_MODEL_IMPORT_ID =
            "com.feelime.ime.pending_model_import_id"
        private const val KEY_PENDING_DRAFT_EXPORT_OP =
            "com.feelime.ime.pending_draft_export_op"
        const val BRIDGE_NAME = "Native"
    }
}
