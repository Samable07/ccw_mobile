package com.samable.ccw_mobile.ui.creation

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.net.Uri
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.modeck.bridge.ModeckJsBridge
import com.samable.ccw_mobile.modeck.bridge.WebViewInjector
import com.samable.ccw_mobile.modeck.cast.DlnaController
import com.samable.ccw_mobile.modeck.cast.DlnaRenderer
import com.samable.ccw_mobile.modeck.cast.ModeckCastEngine
import com.samable.ccw_mobile.modeck.cast.SsdpDiscovery
import com.samable.ccw_mobile.modeck.cast.SsdpResult
import com.samable.ccw_mobile.modeck.controller.InputDispatcher
import com.samable.ccw_mobile.modeck.controller.ModeckController
import com.samable.ccw_mobile.modeck.custom.CustomKeyInput
import com.samable.ccw_mobile.modeck.custom.CustomKeyLayout
import com.samable.ccw_mobile.modeck.custom.CustomKeyStore
import com.samable.ccw_mobile.modeck.mapping.WorkMapping
import com.samable.ccw_mobile.modeck.mapping.WorkMappingSb3
import com.samable.ccw_mobile.modeck.model.Control
import com.samable.ccw_mobile.modeck.model.InputMapping
import com.samable.ccw_mobile.modeck.ui.CustomKeyOverlay
import com.samable.ccw_mobile.modeck.ui.ModeckStickView
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.CookieManager as AppCookieManager
import com.samable.ccw_mobile.utils.PlaytimeManager
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.samable.ccw_mobile.model.CreationReleasePageResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class CreationPlayActivity : BaseActivity() {

    // 游玩页 insets 由本页自行处理
    override val insetTopByBase = false

    // 试玩页唯一 WebView：MoDeck 模拟模式在机身屏幕框内，普通模式重父容器为全屏
    private lateinit var webView: WebView
    private lateinit var btnBack: View
    private lateinit var btnPauseResume: ImageView
    private lateinit var btnRestart: ImageView
    private lateinit var btnModeckToggle: ImageView
    private lateinit var btnModeckRotate: ImageView
    private lateinit var btnModeckCast: ImageView
    private lateinit var btnPlayFloatingBall: ImageView
    private lateinit var topButtons: View
    private lateinit var playRoot: View
    private lateinit var progressBar: ProgressBar
    private lateinit var modeckOverlay: View

    // HTML5 全屏（网页 requestFullscreen）承载视图，由 WebChromeClient 回调控制
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    // 顶部按钮组/悬浮球在 XML 里的 elevation：全屏期间不再抬升，退出时按此恢复
    // （旧逻辑退出全屏时写死 0f，会把 XML 的 24dp / 32dp 抹掉）
    private var topButtonsBaseElevation = 0f
    private var floatingBallBaseElevation = 0f

    private var originalRequiredOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var isWebViewInitialized = false
    private var pauseButtonSelected = false

    // 当前游玩的作品 oid：渲染进程被系统杀掉后原地重建 WebView 时重载用
    private var currentOid: String? = null

    // MoDeck 模式状态：设置项偏好（重进恢复）/ 本次会话实际模式 / 作品是否使用 modeck 扩展
    private var modeckSetting = false
    private var modeckActive = false
    private var modeckWorkDetected = false
    private var modeckWorkTries = 0
    private var manualModeOverride = false
    private var floatingBallEnabled = true
    private var topButtonsExpanded = true
    private var floatingBallMoved = false
    private var floatingBallDownRawX = 0f
    private var floatingBallDownRawY = 0f
    private var floatingBallStartX = 0f
    private var floatingBallStartY = 0f

    // 竖版掌机布局：true = 整个试玩 UI 容器旋转 90°（设备保持横屏，玩家转机竖持），仅会话内有效。
    // 不改设备方向：页面坐标系始终横版，避免页面自身的竖屏适配把舞台转乱
    private var modeckPortrait = false

    // 窗口 insets 缓存（顶部按钮组间距取用）：竖版时容器顶边即持机物理顶部（摄像头挖孔所在），
    // 顶部按钮组与 WebView 屏幕框都要按挖孔深度整体下移
    private var systemTopInset = 0
    private var cutoutInset = 0

    // 投屏状态（占位）：仅切换按钮图标，具体投屏逻辑待接入
    private var castActive = false

    // ---------- 投屏（双通道） ----------
    // ① MediaRouter 无线显示路由（Miracast，系统投屏同款机制）：主动扫描发现，
    //    选中后用 Presentation 直接把 WebView 帧画到电视，延迟低；
    // ② DLNA（局域网 MediaRenderer）：SSDP 搜索，引擎硬编 H264 TS 推流，覆盖国产电视。
    // 两条通道发现到谁就显示谁，手机端均以遮罩盖住 WebView（其仍在渲染、照常处理输入）。
    // 投屏引擎按需创建、断开即置空：引擎构造时就带一块 1280x720 的像素缓冲（约 3.7MB），
    // 之前用 by lazy 后 stopCasting/onDestroy 也会初始化它并常驻到页面销毁，纯属浪费内存
    private var castEngine: ModeckCastEngine? = null
    private lateinit var castCover: View
    private var castRenderer: DlnaRenderer? = null

    private val mediaRouter by lazy { MediaRouter.getInstance(this) }
    private val castRouteSelector = MediaRouteSelector.Builder()
        .addControlCategory(MediaControlIntent.CATEGORY_LIVE_VIDEO)
        .build()
    private val castRoutes = mutableListOf<MediaRouter.RouteInfo>()
    private var selectedCastRoute: MediaRouter.RouteInfo? = null
    private var defaultCastRoute: MediaRouter.RouteInfo? = null
    private var castPresentation: Presentation? = null
    private var castSurfaceHolder: SurfaceHolder? = null
    private var castBitmap: Bitmap? = null
    private val castPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val castFrameHandler = Handler(Looper.getMainLooper())
    private var dispatcher: InputDispatcher? = null
    private var controller: ModeckController? = null

    // 自定义按键：作品配置并启用了方案时（customLayout 非空）在普通模式下生效；MoDeck 模式下让位给 MoDeck
    private lateinit var customKeyOverlay: CustomKeyOverlay
    private var customLayout: CustomKeyLayout? = null
    private var customInput: CustomKeyInput? = null
    private val customKeysActive: Boolean get() = customLayout != null

    // 体感传感器：仅在模拟器开启时监听，读数经 updateMotion → dispatchMotion → 页面 __modeckMotion
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private var motionSensorRegistered = false

    // 作品配置的按键映射轮询（vm.getGandiConfigProperty）
    private var workMappingApplied = false
    private var workMappingTries = 0

    // 已尝试下载解析的工程文件 URL（避免反复下载同一个文件）；
    // .sb3 命中允许重试若干次（首次失败可能是大文件未落盘/防盗链等暂时性问题）
    private val triedSb3Urls = mutableSetOf<String>()
    private val sb3AttemptCount = mutableMapOf<String, Int>()

    // 主文档交付校验：onPageFinished 只代表「导航结束」，SPA 的内容是异步挂载的，
    // 单次探针会把「还没渲染完」误判成「空文档」，接着清缓存重载——越修越糟，
    // 最终必然弹「加载失败」。改为轮询探针 + 分级重载，见 verifyMainDocument。
    private var docCheckRounds = 0          // 当前这一轮已经探测的次数
    private var docReloadAttempts = 0       // 连续空文档导致的第几次重载
    private var docFailureNotified = false  // 失败提示只弹一次
    private val docCheckHandler = Handler(Looper.getMainLooper())
    private var docCheckTask: Runnable? = null

    // 渲染进程被系统回收（OOM）的时间戳：短时间连续多次说明作品体量超出本机余量，
    // 停止自动重建，避免「重建 → 再被回收」的空转持续占用内存
    private val rendererDeathTimes = ArrayDeque<Long>()

    // Cookie 刷新的批次号：异步清除还没回来时又发起新一轮刷新，旧回调要作废
    private var cookieRefreshToken = 0

    private val gson = Gson()

    // 游玩时长统计：前台期间每分钟落盘一次，进程被直接杀死时最多丢最后一分钟
    private val playtimeTickHandler = Handler(Looper.getMainLooper())
    private val playtimeTick = object : Runnable {
        override fun run() {
            PlaytimeManager.flush(this@CreationPlayActivity)
            playtimeTickHandler.postDelayed(this, PLAYTIME_TICK_MS)
        }
    }

    // 预查作品拓展用的 HTTP 客户端（creation_release/page，与详情页「工程」栏同源）
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private companion object {
        private val SB3_URL = Regex("\\.sb3([?#]|$)", RegexOption.IGNORE_CASE)

        // 投屏功能暂未上线：设备发现对部分电视/ROM 不兼容，入口先隐藏。
        // 恢复时置 true 即可（设置里的投屏开关与按钮逻辑都已保留）。
        const val CAST_FEATURE_ENABLED = false

        // 游玩时长周期落盘间隔：整分钟
        private const val PLAYTIME_TICK_MS = 60_000L

        // 主文档交付校验：400ms 一轮、最多 10 轮（≈4s，足够 SPA 完成首帧挂载）
        private const val DOC_CHECK_INTERVAL_MS = 400L
        private const val DOC_CHECK_MAX_ROUNDS = 10
        private const val DOC_RETRY_DELAY_MS = 250L

        // Cookie 清除的超时兜底：个别 ROM 不回调时不能把页面卡死
        private const val COOKIE_CLEAR_TIMEOUT_MS = 1_500L

        // 渲染进程被回收后的自动重建限频：60 秒窗口内最多死亡 3 次，第 4 次直接放弃并退出，
        // 不再让超大作品无限「重建 → 再被回收」
        private const val RENDERER_DEATH_WINDOW_MS = 60_000L
        private const val RENDERER_DEATH_MAX_IN_WINDOW = 3

        // 新渲染进程起跑前稍等片刻，让系统先回收旧渲染进程占用的内存
        private const val RENDERER_REBUILD_DELAY_MS = 300L

        // 探针三态：ok=已渲染 / empty=确认空文档 / hijack=文档根被顶掉 / pending=还看不出来。
        // 附带诊断信息：readyState | body.children.length | documentElement.innerHTML 长度 |
        // documentElement.tagName | location.href
        private const val DOC_PROBE_JS =
            "(function(){" +
                "var b=document.body,d=document.documentElement;" +
                "var info=(document.readyState||'')+'|'+(b?b.children.length:-1)+'|'" +
                "+(d?d.innerHTML.length:0)+'|'+(d&&d.tagName?d.tagName:'-')+'|'" +
                "+(document.location?document.location.href:'');" +
                "if(d&&d.tagName&&d.tagName!=='HTML'&&!b){return 'hijack|'+info;}" +
                "if(b&&b.children.length>0){return 'ok|'+info;}" +
                "if(!b){return (document.readyState==='loading'?'pending|':'empty|')+info;}" +
                "return (document.readyState==='complete'?'empty|':'pending|')+info;" +
                "})()"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        originalRequiredOrientation = requestedOrientation
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        super.onCreate(savedInstanceState)
        enterImmersiveMode()
        setContentView(R.layout.activity_creation_play)

        // 试玩页是重 WebView 负载（渲染进程内存主要耗在作品本身）：进页第一件事先把
        // 前序页面（首页/详情）留在 Glide 内存缓存与 Bitmap 池里的图片让出去，
        // 把应用进程压到最低，尽量给 WebView 渲染进程多留一点余量
        releaseImageCaches()

        initViews()
        isWebViewInitialized = true

        setupBackGesture()
        setupInsets()
        findViewById<View>(R.id.top_buttons).bringToFront()

        btnBack.setOnClickListener { finish() }

        // 长按返回键：弹出 MoDeck 桥接诊断，无需连电脑；完整内容同时进 logcat
        btnBack.setOnLongClickListener {
            webView.evaluateJavascript(
                "window.__modeckBridge && window.__modeckBridge.diag ? window.__modeckBridge.diag() : 'no-bridge'"
            ) { value ->
                val diag = value ?: "null"
                Log.d("ModeckDiag", diag)
                Toast.makeText(this, diag.take(1100), Toast.LENGTH_LONG).show()
            }
            true
        }

        setupWebView()

        val oid = intent.getStringExtra(CreationDetailActivity.KEY_CREATION_OID)
        if (oid.isNullOrBlank()) {
            finish()
            return
        }
        currentOid = oid
        applyCustomKeys()

        injectCookiesAndLoadUrl(oid)
    }

    /**
     * 作品配置了自定义按键方案（且已启用、含按键）：普通模式下铺覆盖层。
     * 以当前模式为准：MoDeck 模式用 MoDeck 的布局与键位，切回普通模式才显示自定义按键。
     */
    private fun applyCustomKeys() {
        val layout = currentOid?.let { CustomKeyStore.get(this, it) }?.takeIf { it.isActive } ?: return
        customLayout = layout
        updateCustomKeyOverlay()
        syncMobileControls()
        updateModeckToggle()
    }

    /**
     * 自定义按键覆盖层随模式显隐：自定义方案生效且不在 MoDeck 模式时显示。
     * 收起前先抬起已按下的键，避免切模式后键卡住。
     */
    private fun updateCustomKeyOverlay() {
        val show = customKeysActive && !modeckActive
        if (!show) {
            customInput?.releaseAll()
            customKeyOverlay.resetInput()
        }
        if (show && customKeyOverlay.visibility != View.VISIBLE) {
            customLayout?.let { customKeyOverlay.setItems(it.items) }
        }
        customKeyOverlay.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** 作品自带移动端虚拟按键的显隐：MoDeck 模式或自定义按键生效时隐藏（两者都会替代它） */
    private fun syncMobileControls() {
        if (!isWebViewInitialized) { return }
        WebViewInjector.setMobileControlsHidden(webView, modeckActive || customKeysActive)
    }

    private fun setupFloatingBall() {
        updateFloatingBallVisibility()
        btnPlayFloatingBall.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    floatingBallMoved = false
                    floatingBallDownRawX = event.rawX
                    floatingBallDownRawY = event.rawY
                    floatingBallStartX = view.x
                    floatingBallStartY = view.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - floatingBallDownRawX
                    val dy = event.rawY - floatingBallDownRawY
                    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                        floatingBallMoved = true
                    }
                    if (floatingBallMoved) {
                        val maxX = (playRoot.width - view.width).coerceAtLeast(0).toFloat()
                        val maxY = (playRoot.height - view.height).coerceAtLeast(0).toFloat()
                        view.x = (floatingBallStartX + dx).coerceIn(0f, maxX)
                        view.y = (floatingBallStartY + dy).coerceIn(0f, maxY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!floatingBallMoved) toggleTopButtons()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun toggleTopButtons() {
        if (modeckActive) { return }
        topButtonsExpanded = !topButtonsExpanded
        updateTopButtonsVisibility()
    }

    private fun updateTopButtonsVisibility() {
        val expanded = modeckActive || topButtonsExpanded
        topButtons.visibility = if (expanded) View.VISIBLE else View.GONE
        topButtons.isClickable = expanded
        topButtons.isFocusable = expanded
        btnPlayFloatingBall.setImageResource(
            if (expanded) R.drawable.ic_play_float_filled else R.drawable.ic_play_float_outline
        )
        btnPlayFloatingBall.contentDescription = getString(
            if (expanded) R.string.play_controls_visible else R.string.play_controls_hidden
        )
    }

    private fun updateFloatingBallVisibility() {
        btnPlayFloatingBall.visibility = if (floatingBallEnabled && !modeckActive) View.VISIBLE else View.GONE
        updateTopButtonsVisibility()
    }

    private fun initViews() {
        progressBar = findViewById(R.id.progress_bar)
        btnBack = findViewById(R.id.btn_back)
        btnPauseResume = findViewById(R.id.btn_pause_resume)
        btnRestart = findViewById(R.id.btn_restart)
        btnModeckToggle = findViewById<ImageView>(R.id.btn_modeck_toggle)
        btnModeckRotate = findViewById(R.id.btn_modeck_rotate)
        btnModeckCast = findViewById(R.id.btn_modeck_cast)
        btnPlayFloatingBall = findViewById(R.id.btn_play_floating_ball)
        topButtons = findViewById(R.id.top_buttons)
        playRoot = findViewById(R.id.play_root)
        castCover = findViewById(R.id.cast_cover)
        modeckOverlay = findViewById(R.id.modeck_controls)
        customKeyOverlay = findViewById(R.id.custom_key_overlay)
        topButtonsBaseElevation = topButtons.elevation
        floatingBallBaseElevation = btnPlayFloatingBall.elevation

        // 起始固定普通模式：仅当设置开启且检测到作品使用 modeck 扩展时才自动进入模拟器
        modeckSetting = SettingsManager.isMoDeckSimulationEnabled(this)
        floatingBallEnabled = SettingsManager.isPlayFloatingBallEnabled(this)
        modeckActive = false
        modeckOverlay.visibility = View.GONE
        setupFloatingBall()

        webView = findViewById(R.id.web_view)
        setupModeckInput()
        applyWebviewLayout()

        btnPauseResume.setOnClickListener {
            pauseButtonSelected = !pauseButtonSelected
            btnPauseResume.setImageResource(
                if (pauseButtonSelected) R.drawable.ic_play else R.drawable.ic_pause
            )
            btnPauseResume.contentDescription = getString(
                if (pauseButtonSelected) R.string.common_resume else R.string.common_pause
            )
            WebViewInjector.setPaused(webView, pauseButtonSelected)
        }
        btnRestart.setOnClickListener { dispatcher?.dispatchRestart() }
        btnModeckToggle.setOnClickListener {
            manualModeOverride = true
            if (modeckActive) { switchToNormal() } else { switchToModeck() }
        }
        // 旋转掌机：竖/横版互切。设备保持横屏，只旋转 UI 容器——页面坐标系不变，
        // 不会触发页面自身的竖屏适配（此前真转设备会让页面 HTML 转竖而游戏内容错乱）
        btnModeckRotate.setOnClickListener {
            modeckPortrait = !modeckPortrait
            applyRotateRootTransform()
            applyTopButtonsMargin()
            if (modeckActive) { relayoutModeck() }
        }
        // 投屏：未投屏时弹出设备选择，选中后开始投屏；投屏中再点即断开、画面回到手机
        btnModeckCast.setOnClickListener {
            if (castActive) { stopCasting() } else { showCastDevicePicker() }
        }
        // 无线显示路由只在主动扫描时出现：页面驻留期间持续主动扫描（含 Miracast 设备）
        mediaRouter.addCallback(
            castRouteSelector, castRouteCallback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
        )
        updateModeckToggle()
    }

    /**
     * 切到 MoDeck 模拟器：WebView 定位进屏幕框，隐藏站点触控键，显示掌机外设。
     * 首选入口是加载前的接口预查命中（见 fetchWorkUsesModeck）——页面尚未加载，直接以
     * 模拟器布局加载；reloadForLayout=true 仅用于运行时兜底检测命中（页面已按普通全屏
     * 加载，需重载才能以模拟器布局渲染）；手动切换不重载（保留游玩进度）。
     */
    private fun switchToModeck(reloadForLayout: Boolean = false) {
        if (modeckActive) { return }
        modeckActive = true
        // 默认方向按设置：Pro 横版 / Arcade 竖版（会话内仍可用旋转按钮切换）。方向变化时
        // 容器转正/旋转 + 顶部按钮间距复位（若不复位，横屏下按键会留在屏幕外），
        // 并走 relayoutModeck 等容器换尺寸后的那次 layout 再适配屏幕框
        val wantPortrait =
            SettingsManager.modeckOrientation(this) == SettingsManager.MODECK_ORIENTATION_ARCADE
        if (modeckPortrait != wantPortrait) {
            modeckPortrait = wantPortrait
            applyRotateRootTransform()
            applyTopButtonsMargin()
            relayoutModeck()
        }
        applyModeckOrientation()
        applyWebviewLayout()
        // 嵌入模式：页面的 requestFullscreen 只同步 DOM 状态，不走原生全屏接管
        WebViewInjector.setFullscreenEmbed(webView, true)
        updateCustomKeyOverlay()
        syncMobileControls()
        modeckOverlay.visibility = View.VISIBLE
        setMotionSensorEnabled(true)
        updateFloatingBallVisibility()
        updateModeckToggle()
        if (reloadForLayout) {
            // 稍等 WebView 完成缩放再重载；期间若已切回普通模式则不再重载
            webView.postDelayed({
                if (isWebViewInitialized && modeckActive) { webView.reload() }
            }, 100)
        } else {
            notifyPageViewportChanged()
        }
    }

    /** 切回普通试玩页：WebView 恢复全屏（页面不重载），恢复站点触控键，收起掌机外设并释放按键 */
    private fun switchToNormal() {
        if (!modeckActive) { return }
        controller?.releaseAll()
        modeckActive = false
        setMotionSensorEnabled(false)
        stopCasting()
        // 竖版掌机切回普通模式时恢复横屏（普通模式按默认方向全屏显示），竖版状态随之复位
        if (modeckPortrait) {
            modeckPortrait = false
            applyRotateRootTransform()
            applyTopButtonsMargin()
        }
        applyWebviewLayout()
        // 切回普通模式：恢复 WebView 常驻全屏，页面可正常走原生全屏（onShowCustomView）
        WebViewInjector.setFullscreenEmbed(webView, false)
        // 切回普通模式：有自定义方案则显示自定义按键；两种模式下作品自带移动端按键都保持隐藏
        updateCustomKeyOverlay()
        syncMobileControls()
        modeckOverlay.visibility = View.GONE
        updateFloatingBallVisibility()
        updateModeckToggle()
        notifyPageViewportChanged()
    }

    /**
     * WebView 新尺寸生效后派发视口事件，页面收到 orientationchange 才会重算
     * 作品显示范围（见 WebViewInjector.notifyViewportChanged）。
     * 派发时 WebView 布局可能尚未生效，250ms / 800ms 后各补发一次兜底（重算幂等）。
     */
    private fun notifyPageViewportChanged() {
        if (!isWebViewInitialized) { return }
        WebViewInjector.notifyViewportChanged(webView)
        webView.postDelayed({
            if (isWebViewInitialized) { WebViewInjector.notifyViewportChanged(webView) }
        }, 250)
        webView.postDelayed({
            if (isWebViewInitialized) { WebViewInjector.notifyViewportChanged(webView) }
        }, 800)
    }

    private fun updateModeckToggle() {
        // 仅设置开启 MoDeck 模拟且作品使用了 modeck 扩展时提供手动切换
        val show = modeckSetting && modeckWorkDetected
        btnModeckToggle.visibility = if (show) View.VISIBLE else View.GONE
        // 旋转按钮只跟随模拟器开关（横竖两个方向上都要能切回去）；
        // 投屏按钮还需要设置开启与功能开关，隐藏时复位为未投屏图标
        btnModeckRotate.visibility = if (modeckActive) View.VISIBLE else View.GONE
        val castShow = CAST_FEATURE_ENABLED && modeckActive && SettingsManager.isModeckCastEnabled(this)
        btnModeckCast.visibility = if (castShow) View.VISIBLE else View.GONE
        if (!castShow && castActive) {
            castActive = false
            btnModeckCast.setImageResource(R.drawable.ic_modeck_cast)
        }
        if (show) {
            btnModeckToggle.setImageResource(
                if (modeckActive) R.drawable.ic_modeck_phone else R.drawable.ic_modeck
            )
        }
    }

    /**
     * 运行时兜底：轮询检测作品是否使用 modeck 扩展（桥接查扩展加载状态）。
     * 加载前的接口预查（fetchWorkUsesModeck）命中时这里会被 modeckWorkDetected 短路；
     * 预查失败或判定未用而实际用时，此处检测到 → 自动进模拟器并重载为模拟器布局。
     */
    private fun pollWorkKind() {
        if (!modeckSetting) { return }
        val fetch = object : Runnable {
            override fun run() {
                if (modeckWorkTries > 30) { return }
                modeckWorkTries++
                webView.evaluateJavascript(
                    "window.__modeckBridge && window.__modeckBridge.isModeckWork ? window.__modeckBridge.isModeckWork() : 'false'"
                ) { value ->
                    if (value?.contains("true") == true && !modeckWorkDetected) {
                        modeckWorkDetected = true
                        updateModeckToggle()
                        if (!modeckActive && !manualModeOverride) { switchToModeck(reloadForLayout = true) }
                    }
                    if (!modeckWorkDetected) {
                        webView.postDelayed(this, 1000)
                    }
                }
            }
        }
        webView.postDelayed(fetch, 2500)
    }

    /** 按键触摸 → controller（ownerId=touch:{pointerId}，多指互不顶掉） */
    private fun bindButton(view: View, control: Control) {
        view.isClickable = true
        view.isFocusable = true
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    Log.d("CreationPlay", "touch down $control")
                    controller?.pressButton(control, "touch:${event.getPointerId(0)}")
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    Log.d("CreationPlay", "touch up $control")
                    controller?.releaseButton(control, "touch:${event.getPointerId(0)}")
                }
            }
            true
        }
    }

    private fun setupModeckInput() {
        val d = InputDispatcher(webView)
        dispatcher = d
        // 初始为空映射：不发任何键盘事件，键位只来自作品配置（pollWorkMapping）
        val c = ModeckController(d)
        controller = c
        c.addListener(object : ModeckController.Listener {
            override fun onStateChanged(pressed: Set<Control>, sticks: Map<Control, Pair<Float, Float>>) {}
            override fun onRelevantActivity(control: Control, key: String) {
                Log.d("CreationPlay", "press $control -> key '$key'")
            }
            override fun onVibrationRequest(durationMs: Long) { vibrate(durationMs) }
            override fun onLightColorRequest(color: String) {}
        })
        webView.addJavascriptInterface(ModeckJsBridge(c), WebViewInjector.BRIDGE_NAME)

        // 自定义按键走同一条键盘管线：键名即 Scratch 键名（鼠标左键由 dispatchKey 特判）
        val keyInput = CustomKeyInput { key, down -> dispatcher?.dispatchKey(key, down) }
        customInput = keyInput
        customKeyOverlay.keyInput = keyInput
        // 按住摇杆/按键期间，其它手指点在空白处要能穿透到作品
        customKeyOverlay.passthroughTarget = webView
        // 页面侧兜底：转发的触摸没被作品当成点击时，由桥接直接把鼠标按下状态写给 VM
        customKeyOverlay.onPassthroughTouch = { down, x, y ->
            val method = when (down) {
                true -> "tapDown"
                false -> "tapUp"
                else -> "tapMove"
            }
            webView.evaluateJavascript(
                "window.__modeckBridge && window.__modeckBridge.$method($x, $y, ${webView.width})", null
            )
        }

        bindButton(findViewById(R.id.btn_modeck_a), Control.A)
        bindButton(findViewById(R.id.btn_modeck_b), Control.B)
        bindButton(findViewById(R.id.btn_modeck_x), Control.X)
        bindButton(findViewById(R.id.btn_modeck_y), Control.Y)
        bindButton(findViewById(R.id.btn_modeck_l1), Control.L1)
        bindButton(findViewById(R.id.btn_modeck_l2), Control.L2)
        bindButton(findViewById(R.id.btn_modeck_r1), Control.R1)
        bindButton(findViewById(R.id.btn_modeck_r2), Control.R2)
        bindButton(findViewById(R.id.btn_modeck_up), Control.UP)
        bindButton(findViewById(R.id.btn_modeck_down), Control.DOWN)
        bindButton(findViewById(R.id.btn_modeck_left), Control.LEFT)
        bindButton(findViewById(R.id.btn_modeck_right), Control.RIGHT)
        bindButton(findViewById(R.id.btn_modeck_select), Control.SELECT)

        // START = 绿旗重启作品，不走键盘映射
        val btnStart = findViewById<View>(R.id.btn_modeck_start)
        btnStart.isClickable = true
        btnStart.isFocusable = true
        btnStart.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    dispatcher?.dispatchRestart()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.isPressed = false
            }
            true
        }

        val stickLeft = findViewById<ModeckStickView>(R.id.stick_left)
        // L3/R3 铭牌由布局里的 chip 承担，帽面保持干净的同心圆
        stickLeft.listener = object : ModeckStickView.OnStickListener {
            override fun onMove(pointerId: Int, x: Float, y: Float) {
                controller?.moveStick(Control.L3, "stick:$pointerId", x, y)
            }
            override fun onRelease(pointerId: Int) {
                controller?.releaseStick(Control.L3, "stick:$pointerId")
            }
        }
        val stickRight = findViewById<ModeckStickView>(R.id.stick_right)
        stickRight.listener = object : ModeckStickView.OnStickListener {
            override fun onMove(pointerId: Int, x: Float, y: Float) {
                controller?.moveStick(Control.R3, "stick:$pointerId", x, y)
            }
            override fun onRelease(pointerId: Int) {
                controller?.releaseStick(Control.R3, "stick:$pointerId")
            }
        }

        pollWorkMapping()
        pollWorkKind()
    }

    /**
     * 轮询作品配置的按键映射，两条路径：
     * ① 页面内直读：window.__modeckBridge.readWorkMapping()（VM 的 getGandiConfigProperty）；
     * ② 原生直连：桥接从 performance 资源时间线捕获播放器加载的 .sb3 工程文件 URL，
     *    原生下载解析 project.json 的 gandi.configs.modeckInputMapping（不依赖页面内 VM）。
     * 命中后作为唯一键位来源；作品未配置会收到空表，同样停止轮询。
     */
    private fun pollWorkMapping() {
        val fetch = object : Runnable {
            override fun run() {
                // 键位映射只对 MoDeck 模拟有意义（与 pollWorkKind 同款门槛）：
                // 普通游玩不轮询，更不为非 modeck 作品白下载几 MB 的工程文件
                if (!modeckSetting || workMappingApplied || !isWebViewInitialized || workMappingTries > 60) { return }
                workMappingTries++
                webView.evaluateJavascript(
                    "window.__modeckBridge && window.__modeckBridge.readWorkMapping ? window.__modeckBridge.readWorkMapping() : null"
                ) { value ->
                    if (workMappingApplied) { return@evaluateJavascript }
                    WorkMapping.fromJsEvalResult(value)?.let {
                        applyWorkMapping(it)
                        return@evaluateJavascript
                    }
                    // 作品未确认使用 modeck 前不做工程文件下载：页面内直读是零成本的，
                    // 可继续轮询；下载几 MB 的 sb3 只为解析一个非 modeck 作品的空映射
                    // 属于纯浪费（流量/电量/瞬时内存）
                    if (!modeckWorkDetected) {
                        webView.postDelayed(this, 1000)
                        return@evaluateJavascript
                    }
                    // 路径②：捕获工程文件 URL 候选，原生下载解析（按 ZIP 格式逐个验证）
                    webView.evaluateJavascript(
                        "window.__modeckBridge && window.__modeckBridge.getProjectResourceUrls ? window.__modeckBridge.getProjectResourceUrls() : '[]'"
                    ) { urlsValue ->
                        if (workMappingApplied) { return@evaluateJavascript }
                        val candidates = parseSb3Urls(urlsValue)
                        // .sb3 命中允许重试 3 次；其余候选只试一次
                        val newUrls = candidates.filter { u ->
                            if (SB3_URL.containsMatchIn(u)) { (sb3AttemptCount[u] ?: 0) < 3 } else { triedSb3Urls.add(u) }
                        }.take(3)
                        newUrls.filter { SB3_URL.containsMatchIn(it) }.forEach { u ->
                            sb3AttemptCount[u] = (sb3AttemptCount[u] ?: 0) + 1
                        }
                        if (newUrls.isEmpty()) {
                            webView.postDelayed(this, 1000)
                            return@evaluateJavascript
                        }
                        Log.d("CreationPlay", "sb3 candidates: $newUrls")
                        Thread(Runnable {
                            val mapping = WorkMappingSb3.fetchMapping(newUrls)
                            runOnUiThread {
                                if (!workMappingApplied && mapping != null) { applyWorkMapping(mapping) }
                                webView.postDelayed(this, 1000)
                            }
                        }).start()
                    }
                }
            }
        }
        webView.postDelayed(fetch, 1500)
    }

    private fun applyWorkMapping(mapping: InputMapping) {
        workMappingApplied = true
        controller?.setMapping(mapping)
        Log.d(
            "CreationPlay",
            "work mapping applied: ${mapping.bindings.size} bindings [" +
                mapping.bindings.joinToString { "${it.control}->${it.key}" } + "]"
        )
    }

    /** 解析桥接回传的工程文件 URL 列表（JSON 数组字符串，外层可能再包一层引号） */
    private fun parseSb3Urls(value: String?): List<String> {
        if (value.isNullOrBlank() || value == "null") { return emptyList() }
        val gson = com.google.gson.Gson()
        val inner: String? = try { gson.fromJson(value, String::class.java) } catch (e: Exception) { null }
        val candidate = inner ?: value
        return try {
            gson.fromJson(candidate, Array<String>::class.java)?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 屏幕框保持 16:9，按机身尺寸取最大矩形；上下各预留肩键/START 行（26dp）的高度，避免与按键重叠。
     *  WebView 常驻全屏根布局，模拟器模式下用 LayoutParams 定位到屏幕框内（框 = WebView 外圈 5dp 边框）
     */
    private fun fitScreenFrame() {
        modeckOverlay.post {
            val availW = modeckOverlay.width - modeckOverlay.paddingLeft - modeckOverlay.paddingRight
            val contentH = modeckOverlay.height - modeckOverlay.paddingTop - modeckOverlay.paddingBottom
            if (availW <= 0 || contentH <= 0) return@post
            val density = resources.displayMetrics.density
            if (modeckPortrait) { fitPortraitScreenFrame(availW, contentH, density) }
            else { fitLandscapeScreenFrame(availW, contentH, density) }
            // 屏幕框尺寸变了，全屏视图同步回到 WebView 的地盘与层级
            fullscreenView?.let { placeFullscreenView(it) }
        }
    }

    /** 横版（默认）：屏幕框居中，十字/摇杆分列两侧 */
    private fun fitLandscapeScreenFrame(availW: Int, contentH: Int, density: Float) {
        val screenFrame = findViewById<View>(R.id.modeck_screen_frame)
        // 顶部返回键（2+6+36=44dp 屏幕坐标 ≈ 30dp 内容坐标）与肩键行、底部
        // START/SELECT 行（26dp）各留约 10dp 间隙 → 上下各预留 38dp（小屏最多压到 1/4）
        val reserve = minOf((38 * density).toInt(), contentH / 4)
        val availH = contentH - reserve * 2
        val ratio = 16f / 9f
        var w = availW
        var h = (w / ratio).toInt()
        if (h > availH) {
            h = availH
            w = (h * ratio).toInt()
        }
        // 宽高比偏方（如平板横屏）的兜底：16:9 屏幕框占满全宽时两侧放不下控件，
        // 限制宽度给两侧各留「摇杆 + 水平边距 + 间隙」；常规横屏下该上限高于高度约束，无实际影响
        val sideNeed = naturalStickWidthPx() + (20 * density).toInt()
        val maxW = availW - sideNeed * 2
        if (maxW > availW * 0.45f && w > maxW) {
            w = maxW
            h = (w / ratio).toInt()
        }
        screenFrame.layoutParams = (screenFrame.layoutParams as FrameLayout.LayoutParams).also {
            it.width = w
            it.height = h
            it.gravity = Gravity.CENTER
            it.topMargin = 0
        }
        // 黑色屏幕模块的厚边框（参考 MoDeck Pro 的宽边屏幕）
        val inset = (10 * density).toInt()
        webView.layoutParams = FrameLayout.LayoutParams(w - inset * 2, h - inset * 2, Gravity.CENTER)
        castCover.layoutParams = FrameLayout.LayoutParams(w - inset * 2, h - inset * 2, Gravity.CENTER)
        screenFrame.requestLayout()
        webView.requestLayout()
        fitSideControls()
    }

    /**
     * 竖版：屏幕框 1.41:1 顶部居中（低于顶部返回/旋转按钮行），WebView 随之略下移；
     * 屏幕框下方依次为：肩键行（L1/L2、R1/R2）→ 十字/ABXY 行 → 双摇杆 → START/SELECT 行。
     */
    private fun fitPortraitScreenFrame(availW: Int, contentH: Int, density: Float) {
        val screenFrame = findViewById<View>(R.id.modeck_screen_frame)
        val dpad = findViewById<View>(R.id.modeck_dpad)
        val padTop = modeckOverlay.paddingTop
        // 顶部返回/旋转按钮行（36dp，已按挖孔深度下移，见 applyTopButtonsMargin）+ 间隙，
        // 屏幕框从其下方开始；叠加挖孔深度让 WebView 画面同样避开挖孔
        val reserveTop = (52 * density).toInt() + cutoutInset
        val gap = (12 * density).toInt()
        val shoulderH = (22 * density).toInt()
        val clusterH = dpad.layoutParams.height
        val stickSize = naturalStickWidthPx()
        // 按键区（肩键行+十字排+摇杆行+START 行及各间隙）+ 与屏幕框的最小间隙
        val below = (8 * density).toInt() + shoulderH + gap + clusterH + gap + stickSize + gap + shoulderH
        val ratio = 1.41f
        var w = availW
        var h = (w / ratio).toInt()
        if (contentH - reserveTop - h < below) {
            h = (contentH - reserveTop - below).coerceAtLeast(1)
            w = (h * ratio).toInt()
        }
        screenFrame.layoutParams = (screenFrame.layoutParams as FrameLayout.LayoutParams).also {
            it.width = w
            it.height = h
            it.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            it.topMargin = reserveTop
        }
        // WebView 与屏幕框不同父级（旋转容器自身无 padding），纵坐标要补上机身的 paddingTop，否则会高出屏幕框
        val inset = (10 * density).toInt()
        webView.layoutParams = FrameLayout.LayoutParams(
            w - inset * 2, h - inset * 2, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).also { it.topMargin = padTop + reserveTop + inset }
        castCover.layoutParams = FrameLayout.LayoutParams(
            w - inset * 2, h - inset * 2, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).also { it.topMargin = padTop + reserveTop + inset }
        screenFrame.requestLayout()
        webView.requestLayout()
        layoutPortraitControls(availW, contentH, reserveTop + h, stickSize, clusterH, density)
    }

    /** 竖版控件排布（自屏幕框往下依次：肩键行 → 十字/ABXY → 双摇杆 → START/SELECT 行） */
    private fun layoutPortraitControls(
        availW: Int, contentH: Int, frameBottom: Int, stickSize: Int, clusterH: Int, density: Float,
    ) {
        val shouldersLeft = findViewById<View>(R.id.modeck_shoulders_left)
        val shouldersRight = findViewById<View>(R.id.modeck_shoulders_right)
        val dpad = findViewById<View>(R.id.modeck_dpad)
        val abxy = findViewById<View>(R.id.modeck_abxy)
        val stickLeft = findViewById<View>(R.id.stick_left)
        val stickRight = findViewById<View>(R.id.stick_right)
        val menuRow = findViewById<View>(R.id.modeck_menu_row)
        val gap = (12 * density).toInt()
        val shoulderH = (22 * density).toInt()

        // 所有按键作为整体下移：组合中心对齐屏幕自下而上约 28% 处；
        // 空间不足贴不到理想位时，钳制在屏幕框下方 8dp
        val stackH = shoulderH + gap + clusterH + gap + stickSize + gap + shoulderH
        val stackTop = maxOf(
            frameBottom + (8 * density).toInt(),
            contentH * 72 / 100 - stackH / 2,
        )
        val shouldersTop = stackTop
        (shouldersLeft.layoutParams as FrameLayout.LayoutParams).topMargin = shouldersTop
        (shouldersRight.layoutParams as FrameLayout.LayoutParams).topMargin = shouldersTop

        // 十字/ABXY：肩键行下方；高度/宽度不够时等比缩小（下限 0.6），横向锚定外侧边缘
        val clustersTop = shouldersTop + shoulderH + gap
        val reserveBelowClusters = gap + stickSize + gap + shoulderH
        val scale = minOf(
            1f,
            (contentH - reserveBelowClusters - clustersTop) / clusterH.toFloat(),
            (availW / 2f - gap) / dpad.layoutParams.width.toFloat(),
        ).coerceIn(0.6f, 1f)
        listOf(dpad to true, abxy to false).forEach { (view, anchorStart) ->
            val lp = view.layoutParams as FrameLayout.LayoutParams
            lp.gravity = if (anchorStart) Gravity.START or Gravity.TOP else Gravity.END or Gravity.TOP
            lp.topMargin = clustersTop
            view.layoutParams = lp
            view.scaleX = scale
            view.scaleY = scale
            view.pivotX = if (anchorStart) 0f else lp.width.toFloat()
            view.pivotY = 0f
        }
        val clustersBottom = clustersTop + (clusterH * scale).toInt()

        // 双摇杆与 START/SELECT 行依次往下排（不再贴底）
        listOf(stickLeft to false, stickRight to true).forEach { (view, anchorEnd) ->
            val lp = view.layoutParams as FrameLayout.LayoutParams
            lp.width = stickSize
            lp.height = stickSize
            lp.gravity = if (anchorEnd) Gravity.END or Gravity.TOP else Gravity.START or Gravity.TOP
            lp.topMargin = clustersBottom + gap
            if (anchorEnd) lp.marginEnd = (12 * density).toInt() else lp.marginStart = (12 * density).toInt()
            view.layoutParams = lp
        }
        (menuRow.layoutParams as FrameLayout.LayoutParams).also {
            it.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            it.topMargin = clustersBottom + gap + stickSize + gap
        }
    }

    /**
     * 竖/横版切换后的重摆入口：先切各控件基准位，再等容器换尺寸后的那一次 layout，
     * 然后适配屏幕框并通知页面视口变化（此前子控件重排触发的 layout 尺寸未变，跳过）。
     */
    private fun relayoutModeck() {
        applyModeckOrientation()
        val expectW = modeckOverlay.width
        val expectH = modeckOverlay.height
        modeckOverlay.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                view: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
            ) {
                if (view.width == expectW && view.height == expectH) { return }
                view.removeOnLayoutChangeListener(this)
                if (modeckActive) {
                    fitScreenFrame()
                    notifyPageViewportChanged()
                }
            }
        })
    }

    /** 竖版时把承载整个试玩 UI 的容器旋转 90°（尺寸随旋转对调、居中铺满窗口），横版恢复直通全屏 */
    private fun applyRotateRootTransform() {
        val rotateRoot = findViewById<View>(R.id.modeck_rotate_root)
        val playRoot = findViewById<View>(R.id.play_root)
        rotateRoot.rotation = if (modeckPortrait) 270f else 0f
        rotateRoot.layoutParams = (rotateRoot.layoutParams as FrameLayout.LayoutParams).also {
            if (modeckPortrait) {
                // 容器按竖屏尺寸布局（宽=窗口高、高=窗口宽），旋转 90° 后恰好铺满横屏窗口
                it.width = playRoot.height
                it.height = playRoot.width
                it.gravity = Gravity.CENTER
            } else {
                it.width = ViewGroup.LayoutParams.MATCH_PARENT
                it.height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
    }

    /**
     * 竖/横版控件基准位：横版十字/ABXY 两侧垂直居中、摇杆贴底 22dp、肩键行浮于上沿、START 行贴底；
     * 竖版的纵位全部依赖屏幕框尺寸，由 layoutPortraitControls 计算，这里只还原尺寸。
     */
    private fun applyModeckOrientation() {
        val density = resources.displayMetrics.density
        val dpad = findViewById<View>(R.id.modeck_dpad)
        val abxy = findViewById<View>(R.id.modeck_abxy)
        val stickLeft = findViewById<View>(R.id.stick_left)
        val stickRight = findViewById<View>(R.id.stick_right)
        val shouldersLeft = findViewById<View>(R.id.modeck_shoulders_left)
        val shouldersRight = findViewById<View>(R.id.modeck_shoulders_right)
        val menuRow = findViewById<View>(R.id.modeck_menu_row)
        val stickSize = naturalStickWidthPx()

        if (modeckPortrait) {
            (dpad.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.START or Gravity.TOP
            (abxy.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.END or Gravity.TOP
            // 摇杆只还原尺寸，纵位由竖版排布按屏幕框计算
            listOf(stickLeft, stickRight).forEach { v ->
                val lp = v.layoutParams as FrameLayout.LayoutParams
                lp.width = stickSize
                lp.height = stickSize
                v.layoutParams = lp
            }
        } else {
            (dpad.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.START or Gravity.CENTER_VERTICAL
            (abxy.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.END or Gravity.CENTER_VERTICAL
            listOf(stickLeft to false, stickRight to true).forEach { (view, anchorEnd) ->
                val lp = view.layoutParams as FrameLayout.LayoutParams
                lp.width = stickSize
                lp.height = stickSize
                lp.gravity = if (anchorEnd) Gravity.END or Gravity.BOTTOM else Gravity.START or Gravity.BOTTOM
                lp.topMargin = 0
                lp.bottomMargin = (22 * density).toInt()
                if (anchorEnd) lp.marginEnd = (12 * density).toInt() else lp.marginStart = (12 * density).toInt()
                view.layoutParams = lp
            }
            // 肩键行浮回机身上沿、START/SELECT 行贴底（横版基准）
            (shouldersLeft.layoutParams as FrameLayout.LayoutParams).topMargin = -(10 * density).toInt()
            (shouldersRight.layoutParams as FrameLayout.LayoutParams).topMargin = -(10 * density).toInt()
            (menuRow.layoutParams as FrameLayout.LayoutParams).also {
                it.gravity = Gravity.CENTER or Gravity.BOTTOM
                it.topMargin = 0
                it.bottomMargin = (4 * density).toInt()
            }
        }
        listOf(dpad, abxy).forEach { v ->
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationY = 0f
            (v.layoutParams as FrameLayout.LayoutParams).topMargin = 0
        }
    }

    /** 摇杆自然宽度：fitSideControls 可能缩小摇杆，这里记录首次读到的原始布局宽度 */
    private var naturalStickWidth = 0

    private fun naturalStickWidthPx(): Int {
        if (naturalStickWidth <= 0) {
            naturalStickWidth = findViewById<View>(R.id.stick_left).layoutParams.width
        }
        return naturalStickWidth
    }

    /** 按当前模式摆放 WebView：模拟器 = 屏幕框内，普通 = 全屏 */
    private fun applyWebviewLayout() {
        // WebView 恒为内容层底：Z 不参与抬升，任何原生控件都在它之上
        webView.elevation = 0f
        webView.translationZ = 0f
        if (modeckActive) {
            fitScreenFrame()
        } else {
            webView.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER
            )
            webView.requestLayout()
            progressBar.bringToFront() // 普通模式进度条要在全屏 WebView 之上
        }
        // 普通模式尺寸立刻生效，全屏视图跟着回到 WebView 那一层（模拟器模式由
        // fitScreenFrame 的 post 在布局完成后同步，见下）
        if (!modeckActive) { fullscreenView?.let { placeFullscreenView(it) } }
    }

    /**
     * WebView 触发 HTML5 全屏时把 WebChromeClient 交回的 custom view 固定在「WebView 层」：
     * 挂到 WebView 的同一个父容器（modeck_rotate_root）、紧跟在 WebView 之后，因此位于
     * 投屏遮罩 / 顶部按钮组 / 悬浮球之前；尺寸与 gravity 复制 WebView，不设 elevation。
     *
     * 旧实现把它挂到最外层 play_root 并设 elevation=1000f：play_root 的子 View 里
     * modeck_rotate_root 的 elevation 是 0，整棵原生 UI 子树（含被抬到 1001f 的按钮）
     * 都绘制在 custom view 之下，表现为「点全屏后 WebView 盖住所有控件」。
     * Z 排序只在同一父容器内比较，靠抬子 View 的 elevation 无法跨过父容器，故改为同层。
     *
     * 复制尺寸还有一个作用：模拟器模式（若兜底路径真的走进来）全屏画面仍被限制在
     * 屏幕框内，不会把掌机外壳整个盖掉。幂等：先摘除再按 WebView 当前 index 插回。
     */
    private fun placeFullscreenView(view: View) {
        val host = webView.parent as? ViewGroup ?: return
        val lp = webView.layoutParams
        val customLp = if (lp is FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams(lp.width, lp.height, lp.gravity).also {
                it.setMargins(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
            }
        } else {
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        view.elevation = 0f
        view.translationZ = 0f
        (view.parent as? ViewGroup)?.removeView(view)
        val index = host.indexOfChild(webView)
        host.addView(view, if (index >= 0) index + 1 else host.childCount, customLp)
    }

    /** 恢复顶部按钮组/悬浮球在 XML 里的 elevation（全屏期间不再改动它们） */
    private fun restoreOverlayElevation() {
        topButtons.elevation = topButtonsBaseElevation
        btnPlayFloatingBall.elevation = floatingBallBaseElevation
    }

    /**
     * 窄屏自动布局：按屏幕框两侧剩余宽度适配两侧控件——
     * ① 摇杆先收外边距（最小 6dp），仍不够再缩控件本身；
     * ② 十字键/XYAB 适配「肩键行底 ← 摇杆顶」竖向带区 + 侧区宽度：超了就等比缩小
     *    （scale 连触摸区一起缩、缩放下限 0.6，避免与肩键/摇杆重叠），摇杆尺寸维持现状。
     */
    private fun fitSideControls() {
        val density = resources.displayMetrics.density
        val contentW = modeckOverlay.width - modeckOverlay.paddingLeft - modeckOverlay.paddingRight
        val contentH = modeckOverlay.height - modeckOverlay.paddingTop - modeckOverlay.paddingBottom
        val screenFrame = findViewById<View>(R.id.modeck_screen_frame)
        val frameW = screenFrame.layoutParams.width
        if (frameW <= 0 || frameW >= contentW || contentH <= 0) { return }
        val sideSpace = (contentW - frameW) / 2f
        val gap = (8 * density).toInt()

        val dpad = findViewById<View>(R.id.modeck_dpad)
        val abxy = findViewById<View>(R.id.modeck_abxy)
        val stickLeft = findViewById<View>(R.id.stick_left)
        val stickRight = findViewById<View>(R.id.stick_right)

        fun fitStick(view: View, anchorEnd: Boolean) {
            val lp = view.layoutParams as ViewGroup.MarginLayoutParams
            var size = lp.width
            val minMargin = (6 * density).toInt()
            var margin = if (anchorEnd) lp.marginEnd else lp.marginStart
            if (size + margin > sideSpace) {
                margin = maxOf(minMargin, (sideSpace - size).toInt())
                if (size + margin > sideSpace) { size = (sideSpace - margin).toInt() }
            }
            if (anchorEnd) { lp.marginEnd = margin } else { lp.marginStart = margin }
            if (size > 0 && size != lp.width) { lp.width = size; lp.height = size }
            view.layoutParams = lp
        }
        fitStick(stickLeft, anchorEnd = false)
        fitStick(stickRight, anchorEnd = true)

        // 键簇适配「肩键行底 ← 摇杆顶」竖向带区 + 侧区宽度：超了就等比缩小（缩放下限 0.6），
        // 横向锚定外侧边缘、纵向在带区内居中，不与肩键或摇杆重叠
        fun fitCluster(view: View, anchorStart: Boolean, stick: View) {
            val naturalW = view.layoutParams.width.toFloat()
            val naturalH = view.layoutParams.height.toFloat()
            val stickBottom = (stick.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
            val stickTop = contentH - stickBottom - stick.layoutParams.height
            val bandTop = 30 * density  // 肩键行 22dp（浮于机身上沿）+ 8dp 间隙
            val bandBottom = stickTop - gap
            val wScale = ((sideSpace - gap) / naturalW).coerceIn(0.6f, 1f)
            val hScale = ((bandBottom - bandTop) / naturalH).coerceIn(0.6f, 1f)
            val scale = minOf(wScale, hScale)
            view.scaleX = scale
            view.scaleY = scale
            view.pivotX = if (anchorStart) 0f else naturalW
            view.pivotY = naturalH / 2f
            view.translationY = (bandTop + bandBottom) / 2f - contentH / 2f
        }
        fitCluster(dpad, anchorStart = true, stick = stickLeft)
        fitCluster(abxy, anchorStart = false, stick = stickRight)
    }

    /**
     * 试玩页沉浸式：隐藏状态栏（横屏顶部白条）与底部导航条，内容延伸进刘海区
     * （横屏左侧白条）。从底部上滑仅临时呼出系统栏，松手自动隐藏。
     */
    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // systemBars = 状态栏 + 导航条，整页沉浸
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 从对话框/下拉通知返回后系统栏可能重新出现，拿到焦点再藏一次
        if (hasFocus) hideSystemBars()
    }

    private fun vibrate(durationMs: Long) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        val ms = durationMs.coerceIn(1, 5000)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION") vibrator.vibrate(ms)
        }
    }

    /**
     * 体感读数：姿态取自旋转矢量（优先免地磁的 GAME_ROTATION_VECTOR）。
     * 传感器坐标系固定跟随设备自然方向，而玩家所见坐标系随握持变化，需重映射：
     * 横版=玩家横持（即屏幕当前显示方向），按 display.rotation 重映射；
     * 竖版=玩家把手机从横持再顺时针转 90° 竖持（容器旋转 270° 的补偿），
     * 即显示方向基础上再多转 90°。输出 (roll, pitch, yaw)，单位度：
     * roll 左右倾斜、pitch 前后俯仰、yaw 水平转向。
     */
    private val motionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR &&
                event.sensor.type != Sensor.TYPE_ROTATION_VECTOR
            ) { return }
            val deviceR = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(deviceR, event.values)
            @Suppress("DEPRECATION")
            val displayDeg = when (windowManager.defaultDisplay.rotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
            val rotDeg = if (modeckPortrait) (displayDeg + 270) % 360 else displayDeg
            val (axisX, axisY) = when (rotDeg) {
                90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            val viewR = FloatArray(9)
            SensorManager.remapCoordinateSystem(deviceR, axisX, axisY, viewR)
            val angles = FloatArray(3)
            SensorManager.getOrientation(viewR, angles)
            val yaw = Math.toDegrees(angles[0].toDouble()).toFloat()
            val pitch = Math.toDegrees(angles[1].toDouble()).toFloat()
            val roll = Math.toDegrees(angles[2].toDouble()).toFloat()
            controller?.updateMotion(roll, pitch, yaw)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /** 模拟器开启时监听体感，切回普通模式/页面后台时停掉 */
    private fun setMotionSensorEnabled(enabled: Boolean) {
        if (enabled == motionSensorRegistered) { return }
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: return
        motionSensorRegistered = enabled
        if (enabled) {
            sensorManager.registerListener(motionListener, sensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            sensorManager.unregisterListener(motionListener)
        }
    }

    // ===================== 投屏 =====================

    /** 把当前 WebView 内容等比铺进 720p 画布（主线程由引擎回调，DLNA 推流用） */
    private fun drawGameInto(canvas: Canvas) {
        if (webView.width <= 0 || webView.height <= 0) { return }
        canvas.save()
        val scale = minOf(
            ModeckCastEngine.WIDTH.toFloat() / webView.width,
            ModeckCastEngine.HEIGHT.toFloat() / webView.height,
        )
        canvas.translate(
            (ModeckCastEngine.WIDTH - webView.width * scale) / 2f,
            (ModeckCastEngine.HEIGHT - webView.height * scale) / 2f,
        )
        canvas.scale(scale, scale)
        webView.draw(canvas)
        canvas.restore()
    }

    private val castRouteCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) { refreshCastRoutes() }
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
            if (route === selectedCastRoute) { stopCasting() }
            refreshCastRoutes()
        }
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) { refreshCastRoutes() }
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo) {
            // 用户在系统投屏设置里连上电视，或从我们的列表选中路由，都从这里接管。
            // 前提：模拟器开启且未在投屏中；无远端显示能力的路由忽略。
            if (castActive || !modeckActive) { return }
            val display = route.presentationDisplay ?: return
            selectedCastRoute = route
            startPresentationCasting(display)
        }
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo) {
            if (route === selectedCastRoute) { stopCasting() }
        }
        override fun onRouteVolumeChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {}
    }

    private fun refreshCastRoutes() {
        castRoutes.clear()
        for (route in mediaRouter.routes) {
            if (route.isDefault) { defaultCastRoute = route }
            if (route.isEnabled && !route.isDefault) { castRoutes.add(route) }
        }
        val dump = castRoutes.joinToString { route ->
            "${route.name}${if (route.presentationDisplay != null) "(可投屏)" else ""}"
        }
        Log.d("ModeckCast", "wireless routes: ${castRoutes.size} [$dump]")
    }

    /**
     * 设备选择：合并两路发现结果——无线显示路由（Miracast，主动扫描中实时到齐）
     * 与 SSDP 搜到的 DLNA 渲染设备（约 2.5 秒窗口）。哪个都没搜到才提示失败。
     */
    private fun showCastDevicePicker() {
        Toast.makeText(this, R.string.cast_searching, Toast.LENGTH_SHORT).show()
        refreshCastRoutes()
        var dlnaResults: SsdpResult? = null
        var presented = false
        fun present() {
            if (presented || isFinishing || isDestroyed) { return }
            presented = true
            val result = dlnaResults
            val routerItems = castRoutes.filter { it.presentationDisplay != null }
            val rows = mutableListOf<Pair<String, () -> Unit>>()
            routerItems.forEach { route ->
                rows.add(route.name to {
                    selectedCastRoute = route
                    // 路由已被系统选中（用户刚在系统设置里连过）时直接接管，无需再 select
                    val display = route.presentationDisplay
                    if (route.isSelected && display != null) {
                        startPresentationCasting(display)
                    } else {
                        try { route.select() } catch (e: Exception) {
                            Log.d("CreationPlay", "cast route select failed: $e")
                        }
                    }
                })
            }
            result?.renderers?.forEach { renderer ->
                rows.add(renderer.name to { startDlnaCast(renderer) })
            }
            // 系统投屏入口：第三方无法发起 Miracast 配对，引导用户在系统设置里连电视；
            // 连接成功的瞬间 onRouteSelected 会自动接管（电视显游戏、手机只留控制器）
            rows.add(getString(R.string.cast_open_system) to {
                try {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                } catch (e: Exception) {
                    try { startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (e2: Exception) {}
                    Toast.makeText(this, R.string.cast_open_system_hint, Toast.LENGTH_LONG).show()
                }
            })
            if (rows.size == 1) {
                Log.d(
                    "ModeckCast",
                    "picker: no devices (router=${routerItems.size}, ssdp=$result)"
                )
                // 只剩系统入口时附带诊断数字，方便不看日志定位
                val stats = result?.let { "（SSDP响应${it.responses}/描述${it.locations}/单播${it.unicastHosts}）" }
                Toast.makeText(
                    this,
                    getString(R.string.cast_no_device) + (stats ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Log.d("ModeckCast", "picker: ${rows.size - 1} device(s)")
            }
            showPickerDialog(rows)
        }
        SsdpDiscovery.search(this, 2500) { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) { return@runOnUiThread }
                dlnaResults = result
                present()
            }
        }
        castFrameHandler.postDelayed({ present() }, 3000)
    }

    private fun showPickerDialog(rows: List<Pair<String, () -> Unit>>) {
        // 投屏设备选择：OS 风格底部弹窗（无选中项，点击即执行动作）
        com.samable.ccw_mobile.ui.widget.BottomSheetChooser.show(
            this,
            getString(R.string.cast_pick_device),
            rows.map { it.first }
        ) { index -> rows[index].second() }
    }

    /** 启动本机推流服务并把地址下发给电视；任一步失败都回收资源 */
    private fun startDlnaCast(renderer: DlnaRenderer) {
        val engine = castEngine ?: ModeckCastEngine { canvas -> drawGameInto(canvas) }
            .also { castEngine = it }
        val url = engine.start()
        if (url == null) {
            engine.stop()
            castEngine = null
            Toast.makeText(this, R.string.cast_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val ok = DlnaController.castTo(renderer.controlUrl, url, "MoDeck")
        if (!ok) {
            Toast.makeText(this, R.string.cast_failed, Toast.LENGTH_SHORT).show()
            engine.stop()
            castEngine = null
            return
        }
        castRenderer = renderer
        castActive = true
        castCover.visibility = View.VISIBLE
        btnModeckCast.setImageResource(R.drawable.ic_modeck_casting)
    }

    /** 电视端画面：黑底 SurfaceView，由采集泵持续绘制 WebView 帧（无线显示路由专用） */
    private inner class CastPresentation(display: Display) : Presentation(this@CreationPlayActivity, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val surface = SurfaceView(context)
            surface.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { castSurfaceHolder = holder }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    castSurfaceHolder = holder
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    if (castSurfaceHolder === holder) { castSurfaceHolder = null }
                }
            })
            val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
            root.addView(
                surface,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            setContentView(root)
        }
    }

    /** 采集泵：约 20fps，WebView.draw 出未旋转的页面内容（竖版容器的旋转不影响画面） */
    private val castFramePump = object : Runnable {
        override fun run() {
            if (!castActive) { return }
            val holder = castSurfaceHolder
            if (holder != null && holder.surface.isValid && webView.width > 0 && webView.height > 0) {
                try {
                    val targetW = minOf(720, webView.width)
                    val targetH = (targetW.toFloat() / webView.width * webView.height).toInt().coerceAtLeast(1)
                    val bmp = castBitmap?.takeIf { it.width == targetW && it.height == targetH }
                        ?: Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also { castBitmap = it }
                    webView.draw(Canvas(bmp))
                    val canvas = holder.lockCanvas()
                    if (canvas != null) {
                        canvas.drawColor(Color.BLACK)
                        val scale = minOf(canvas.width / bmp.width.toFloat(), canvas.height / bmp.height.toFloat())
                        val dw = bmp.width * scale
                        val dh = bmp.height * scale
                        canvas.drawBitmap(
                            bmp, null,
                            RectF(
                                (canvas.width - dw) / 2f, (canvas.height - dh) / 2f,
                                (canvas.width + dw) / 2f, (canvas.height + dh) / 2f
                            ),
                            castPaint
                        )
                        holder.unlockCanvasAndPost(canvas)
                    }
                } catch (e: Exception) {
                    Log.d("CreationPlay", "cast frame failed: $e")
                }
            }
            castFrameHandler.postDelayed(this, 50)
        }
    }

    private fun startPresentationCasting(display: Display) {
        if (castActive) { return }
        val presentation = CastPresentation(display)
        try {
            presentation.show()
        } catch (e: Exception) {
            Log.d("CreationPlay", "cast presentation show failed: $e")
            Toast.makeText(this, R.string.cast_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        castPresentation = presentation
        castActive = true
        castCover.visibility = View.VISIBLE
        btnModeckCast.setImageResource(R.drawable.ic_modeck_casting)
        castFrameHandler.post(castFramePump)
    }

    /** 断开投屏：按当前通道回收（Presentation / DLNA 引擎），画面回到手机 */
    private fun stopCasting() {
        castFrameHandler.removeCallbacks(castFramePump)
        castSurfaceHolder = null
        castPresentation?.dismiss()
        castPresentation = null
        castRenderer?.let { renderer ->
            Thread { DlnaController.stop(renderer.controlUrl) }.start()
        }
        castRenderer = null
        castEngine?.stop()
        castEngine = null
        // 采集泵已停：顺手回收 720p 帧缓冲（约 3.6MB），下次投屏按需重建
        recycleCastBitmap()
        if (castActive) {
            castActive = false
            castCover.visibility = View.GONE
            btnModeckCast.setImageResource(R.drawable.ic_modeck_cast)
        }
        if (selectedCastRoute != null) {
            try { defaultCastRoute?.select() } catch (e: Exception) {
                Log.d("CreationPlay", "cast route deselect failed: $e")
            }
            selectedCastRoute = null
        }
    }

    private fun setupBackGesture() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isWebViewInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun setupInsets() {
        val topBarInsetsListener = { v: View, apply: (Int) -> Unit ->
            ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
                val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
                apply(top)
                view.requestLayout()
                insets
            }
        }
        val topButtons = findViewById<View>(R.id.top_buttons)
        ViewCompat.setOnApplyWindowInsetsListener(topButtons) { view, insets ->
            systemTopInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            // 挖孔深度取各边最大值：横屏时挖孔落在窗口某条侧边，无需区分具体是哪条
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            cutoutInset = maxOf(cutout.left, cutout.right, cutout.top)
            applyTopButtonsMargin()
            view.requestLayout()
            view.bringToFront()
            btnPlayFloatingBall.bringToFront()
            insets
        }
        topBarInsetsListener(progressBar) { top ->
            (progressBar.layoutParams as FrameLayout.LayoutParams).topMargin = 16 + top
        }
    }

    /**
     * 顶部按钮组与容器顶边的间距：
     * 横版沿用状态栏 inset（横屏顶部中央无挖孔/状态栏图标）；竖版容器顶边即持机物理顶部
     * （摄像头挖孔所在一侧），在基础 12dp 上叠加挖孔深度整体下移，避免按钮组压在挖孔上。
     */
    private fun applyTopButtonsMargin() {
        val topButtons = findViewById<View>(R.id.top_buttons)
        val lp = topButtons.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.topMargin = if (modeckPortrait) {
            (12 * resources.displayMetrics.density).toInt() + cutoutInset
        } else {
            12 + systemTopInset.coerceAtMost(6)
        }
        topButtons.requestLayout()
    }

    override fun onStart() {
        super.onStart()
        // 游玩时长：进入试玩页（或从后台回到页面）开始记录
        currentOid?.let { PlaytimeManager.start(this, it) }
        playtimeTickHandler.postDelayed(playtimeTick, PLAYTIME_TICK_MS)
    }

    override fun onStop() {
        // 关闭试玩页 / 离开软件 / 关闭软件都会走到这里：终止记录并落盘
        playtimeTickHandler.removeCallbacks(playtimeTick)
        PlaytimeManager.stop(this)
        super.onStop()
    }

    /**
     * 系统内存吃紧时主动让出本页持有的非必需内存：
     * ① Glide 内存缓存 / Bitmap 池默认只在 UI_HIDDEN 及以上才自动裁剪，前台游玩中收到
     *    RUNNING_LOW 就先清空，别等系统对 WebView 渲染进程下手；
     * ② CRITICAL 时再清 WebView 的 RAM 资源缓存（动不到磁盘缓存，不会让下次加载变慢）；
     * ③ 未投屏时回收投屏采集帧缓冲。
     */
    @Suppress("DEPRECATION") // TRIM_MEMORY_RUNNING_* 在新 SDK 标废弃，但仍是前台内存告急的唯一信号
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            releaseImageCaches()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            if (isWebViewInitialized) {
                try {
                    webView.clearCache(false)
                } catch (e: Exception) {
                    Log.d("CreationPlay", "webView.clearCache failed: $e")
                }
            }
            if (!castActive) { recycleCastBitmap() }
        }
    }

    /** 释放应用侧图片内存缓存与 Bitmap 池（Glide 要求主线程调用） */
    private fun releaseImageCaches() {
        try {
            Glide.get(applicationContext).clearMemory()
        } catch (e: Throwable) {
            Log.d("CreationPlay", "clear Glide memory failed: $e")
        }
    }

    /** 回收投屏采集用的帧缓冲；仅在采集泵已停（未投屏）时调用 */
    private fun recycleCastBitmap() {
        castBitmap?.recycle()
        castBitmap = null
    }

    override fun onResume() {
        super.onResume()
        if (isWebViewInitialized) {
            webView.onResume()
        }
        if (modeckActive) { setMotionSensorEnabled(true) }
    }

    override fun onPause() {
        if (isWebViewInitialized) {
            controller?.releaseAll()
            // 自定义按键：补发抬起并复位按压/摇杆状态，避免切后台时手指已离开而键卡住
            customInput?.releaseAll()
            customKeyOverlay.resetInput()
            setMotionSensorEnabled(false)
            webView.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        requestedOrientation = originalRequiredOrientation
        // 主文档探针/重载在页面销毁后不得再跑（它们会碰已 destroy 的 WebView）
        docCheckTask?.let { docCheckHandler.removeCallbacks(it) }
        docCheckHandler.removeCallbacksAndMessages(null)
        playtimeTickHandler.removeCallbacksAndMessages(null)
        castFrameHandler.removeCallbacksAndMessages(null)
        cookieRefreshToken++
        stopCasting()
        mediaRouter.removeCallback(castRouteCallback)
        if (isWebViewInitialized) {
            controller?.releaseAll()
            hideCustomView()
            webView.removeJavascriptInterface(WebViewInjector.BRIDGE_NAME)
            // 停止加载并清空历史，再从视图树摘除并销毁：确保媒体/网络请求和渲染资源
            // 立刻停止、彻底释放（只 destroy 不 stopLoading 时正在进行的请求可能拖尾）
            webView.stopLoading()
            webView.clearHistory()
            // 先从视图树摘除再销毁，避免 "destroy called while still attached" 警告
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
            isWebViewInitialized = false
        }
        super.onDestroy()
    }

    /** 退出网页请求的 HTML5 全屏，移除 custom view 并恢复应用内控件 */
    private fun hideCustomView() {
        val view = fullscreenView ?: return
        fullscreenView = null
        (view.parent as? ViewGroup)?.removeView(view)
        // WebView 的原生全屏不回写 DOM 状态机，宿主收回 custom view 时同步清掉，
        // 否则依赖 document.fullscreenElement 判断全屏的作品会一直认为还在全屏
        WebViewInjector.notifyDomFullscreenExited(webView)
        val callback = fullscreenCallback
        fullscreenCallback = null
        callback?.onCustomViewHidden()
        // 恢复应用控件的 XML 层级（旧实现写死 0f 会抹掉 24dp / 32dp）
        restoreOverlayElevation()
        updateTopButtonsVisibility()
        updateFloatingBallVisibility()
    }

    /**
     * 播放页导航锁定：主文档只允许停在 https://www.ccw.site/player/{oid}。
     * 作品里的外链、站点其它页面、登录/注册跳转、重定向、window.open 都不得把
     * WebView 带离 player；shouldBlockNavigation 返回 true 即由宿主丢弃该导航。
     *
     * 注意：CSS / JS / 图片 / 工程文件等子资源请求不走 shouldOverrideUrlLoading，
     * 完全不受影响；iframe 子框架也不是主文档（不改 WebView 地址栏），故放行，
     * 避免把页面自身需要的嵌入内容一起挡掉。
     */
    private fun isPlayerUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host != "www.ccw.site" && host != "ccw.site") return false
        val path = uri.path ?: return false
        return path == "/player" || path.startsWith("/player/")
    }

    /**
     * 是否拦截这次导航。about/data/blob/javascript 是页面内部伪协议，放行；
     * tel:/mailto:/intent:/weixin: 等外部 scheme 会拉起别的应用，一律拦掉；
     * http(s) 中只有主框架需要校验 player 白名单。
     */
    private fun shouldBlockNavigation(url: String?, isMainFrame: Boolean): Boolean {
        if (url.isNullOrBlank()) return false
        val scheme = Uri.parse(url).scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") {
            return false
        }
        if (scheme != "http" && scheme != "https") return true
        if (!isMainFrame) return false
        return !isPlayerUrl(url)
    }

    private var lastPlayerRestoreAt = 0L

    /**
     * 兜底：表单 POST 提交等少数导航不经过 shouldOverrideUrlLoading，只能在
     * onPageStarted 里发现主文档已被带离 player 时停载并拉回当前作品页。
     * 2 秒限频，防止 stopLoading / loadUrl 互相触发形成重载死循环。
     */
    private fun restorePlayerUrl() {
        val oid = currentOid ?: return
        val now = System.currentTimeMillis()
        if (now - lastPlayerRestoreAt < 2_000L) return
        lastPlayerRestoreAt = now
        webView.post { webView.loadUrl("https://www.ccw.site/player/$oid") }
    }

    /**
     * 主文档交付校验（改造版）：onPageFinished 只说明导航结束，不代表内容到位——
     * ① SPA 的 DOM 是异步挂载的，立刻探针经常还看不到 body 子节点；
     * ② 渲染进程忙/正在二次导航时 evaluateJavascript 可能直接拿不到回值。
     * 旧实现在这两种情况下一律当「空文档」，直接 clearCache(true) + LOAD_NO_CACHE 重载：
     * 清缓存把播放器 JS/CSS、作品贴图全冲掉，重载更慢、更容易再次被判空，
     * 两次之后必然弹「加载失败，请稍后重试」——这就是「所有作品大概率进不去」的由来。
     *
     * 现在改为：轮询探针（pending 不算失败）→ 确认为空才分级重载（普通重载 → 绕缓存
     * 重载 → 刷 Cookie 再取），全程不动整站缓存。
     */
    private fun verifyMainDocument(url: String) {
        docCheckRounds = 0
        scheduleDocCheck(url)
    }

    private fun scheduleDocCheck(url: String) {
        docCheckTask?.let { docCheckHandler.removeCallbacks(it) }
        val task = Runnable { checkMainDocument(url) }
        docCheckTask = task
        docCheckHandler.postDelayed(task, DOC_CHECK_INTERVAL_MS)
    }

    private fun checkMainDocument(url: String) {
        if (!isWebViewInitialized || isDestroyed || isFinishing) { return }
        webView.evaluateJavascript(DOC_PROBE_JS) { value ->
            if (!isWebViewInitialized || isDestroyed || isFinishing) { return@evaluateJavascript }
            // evaluateJavascript 回的是 JSON 字符串（带引号），格式见 DOC_PROBE_JS
            val raw = value?.trim()?.trim('"').orEmpty()
            val parts = raw.split("|")
            val verdict = parts.firstOrNull().orEmpty()
            val readyState = parts.getOrNull(1).orEmpty()

            if (verdict == "ok") {
                onMainDocumentReady()
                return@evaluateJavascript
            }
            // 空文档已经「提交」了：body 里没有子节点，且文档加载结束（complete/interactive）。
            // 这种情况再等也不会长出内容，立刻进重载阶梯，别让用户对着黑屏干等几秒。
            // hijack（文档根不是 <html>）同理——那是注入节点顶掉了根节点，只能重载
            val committedEmpty = (verdict == "empty" || verdict == "hijack") &&
                (readyState == "complete" || readyState == "interactive")
            docCheckRounds++
            if (!committedEmpty && docCheckRounds < DOC_CHECK_MAX_ROUNDS) {
                scheduleDocCheck(url)
                return@evaluateJavascript
            }
            // probe 详情：verdict|readyState|body子节点数|innerHTML长度|根节点名|实际URL
            if (verdict == "hijack") {
                Log.e(
                    "CreationPlay",
                    "player document root hijacked (documentElement is not <html>): '$raw'"
                )
            } else {
                Log.w("CreationPlay", "player document probe gave up: '$raw'")
            }
            retryLoadPlayerDocument(url)
        }
    }

    private fun onMainDocumentReady() {
        docCheckTask?.let { docCheckHandler.removeCallbacks(it) }
        docCheckTask = null
        docCheckRounds = 0
        if (docReloadAttempts > 0) {
            Log.d("CreationPlay", "player document ready after $docReloadAttempts retries")
            docReloadAttempts = 0
        }
        if (webView.settings.cacheMode != WebSettings.LOAD_DEFAULT) {
            webView.settings.cacheMode = WebSettings.LOAD_DEFAULT
        }
    }

    /** 分级重载：1 普通重载 → 2 绕缓存取 → 3 自己取 HTML 直塞 →（失败则刷 Cookie 再取一次）→ 提示 */
    private fun retryLoadPlayerDocument(url: String) {
        docCheckRounds = 0
        docReloadAttempts++
        when (docReloadAttempts) {
            1 -> {
                // 用 loadUrl 而不是 reload()：若 WebView 提交的是 about:blank，reload() 等于
                // 重新加载这张空白页，什么都不会变；loadUrl 才能重新发起导航
                Log.w("CreationPlay", "player document retry 1/3 — reload by url")
                webView.postDelayed({
                    if (isWebViewInitialized) { webView.loadUrl(url) }
                }, DOC_RETRY_DELAY_MS)
            }
            2 -> {
                // 绕 HTTP 缓存重取主文档。不用 clearCache(true)：它会把整站静态资源一起清掉，
                // 下一轮更慢、更容易再判空，形成恶性循环
                Log.w("CreationPlay", "player document retry 2/3 — bypass cache")
                webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                webView.postDelayed({
                    if (isWebViewInitialized) { webView.loadUrl(url) }
                }, DOC_RETRY_DELAY_MS)
            }
            3 -> {
                // 主战场：WebView 提交空文档时，重载多少次都是空的，改由原生取 HTML 直塞
                Log.w("CreationPlay", "player document retry 3/3 — fetch and inject document")
                loadPlayerDocumentByFetch(url) {
                    // 取回来的东西不可用：刷一遍登录 Cookie 再取一次（登录态丢失会让站点
                    // 回空白壳，这是「取到 HTML 但仍是空页面」的唯一合理原因）
                    Log.w("CreationPlay", "player document retry 3/3 — refresh cookies, then fetch again")
                    refreshAuthCookies { loadPlayerDocumentByFetch(url) { notifyLoadFailure() } }
                }
            }
            else -> {
                Log.e("CreationPlay", "player document still empty after $docReloadAttempts reloads")
                notifyLoadFailure()
            }
        }
    }

    private fun notifyLoadFailure() {
        if (docFailureNotified) { return }
        docFailureNotified = true
        Toast.makeText(this, R.string.toast_load_failed, Toast.LENGTH_LONG).show()
    }

    /**
     * 最后一档兜底：自己把主文档取回来，再以 player 页地址为 base 交给 WebView 渲染。
     *
     * 现场特征：站点侧 200 + 完整 HTML（同 UA 用 curl 复验 3111 字节），但 WebView 提交的
     * 是一份 body 里没有任何子节点的空文档 —— 说明问题在 WebView 的响应提交环节
     * （坏缓存 / 渲染进程状态 / ServiceWorker），不是站点，所以再 reload 多少次都是空的。
     *
     * 这里用 OkHttp 直取（Cookie 直接放请求头，绕开 WebView 的 cookie 时序问题），
     * 再 loadDataWithBaseURL：base 用 player 页地址，页面的 origin、location.pathname、
     * 同源 Cookie 全部与正常导航一致，SPA 的脚本与后续 XHR 照常工作。
     */
    private fun loadPlayerDocumentByFetch(url: String, onUnusable: () -> Unit) {
        val cookie = CookieManager.getInstance().getCookie("https://www.ccw.site").orEmpty()
        Log.w("CreationPlay", "fetching player document directly (cookieLen=${cookie.length})")
        thread {
            var html: String? = null
            var code = -1
            try {
                val bust = if (url.contains('?')) "&_ccw_t=" else "?_ccw_t="
                val request = Request.Builder()
                    .url(url + bust + System.currentTimeMillis())
                    .header(
                        "Accept",
                        "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                    )
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Referer", "https://www.ccw.site/")
                    .apply { if (cookie.isNotBlank()) { header("Cookie", cookie) } }
                    .build()
                apiClient.newCall(request).execute().use { response ->
                    code = response.code
                    html = response.body?.string()
                }
            } catch (e: Exception) {
                Log.e("CreationPlay", "direct fetch failed: ${e.message}")
            }
            val doc = html
            runOnUiThread {
                if (isDestroyed || isFinishing || !isWebViewInitialized) { return@runOnUiThread }
                if (doc != null && doc.length > 500 && doc.contains("<html", ignoreCase = true)) {
                    Log.w("CreationPlay", "direct fetch ok (HTTP $code, ${doc.length} bytes) — injecting")
                    docFailureNotified = false
                    webView.loadDataWithBaseURL(url, doc, "text/html", "utf-8", null)
                } else {
                    Log.e(
                        "CreationPlay",
                        "direct fetch unusable: HTTP $code, ${doc?.length ?: 0} bytes"
                    )
                    onUnusable()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION") // databaseEnabled 在 API 33+ 废弃，但旧设备 WebView 仍需开启
    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // window.open / target="_blank" 不新开 WebView，统一留在当前 WebView 里，
        // 随后由 shouldOverrideUrlLoading 判定，避免借新窗口脱离 player
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        // 试玩不需要 WebView 自身的缩放/过度滚动：关掉后少了缩放层与边缘光晕绘制，
        // 也避免误触发缩放打乱作品输入坐标
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        webView.overScrollMode = View.OVER_SCROLL_NEVER

        // 移除 wv 标识，伪装成普通浏览器
        var ua = WebSettings.getDefaultUserAgent(this)
        ua = ua.replace(Regex("[;\\s(]wv[;)\\s]?"), "")
        if (!ua.contains("Mobile")) {
            ua = ua.replace("Linux;", "Linux; Mobile;")
        }
        settings.userAgentString = ua
        Log.d("CreationPlay", "User-Agent: ${settings.userAgentString}")

        settings.databaseEnabled = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        }

        webView.setBackgroundColor("#0F1419".toColorInt())

        // 渲染进程优先级固定为前台重要、不随 WebView 短暂不可见降级（API 29+）：
        // 默认策略下弹窗/切页瞬间渲染进程会被降级，系统低内存回收（LMK）更容易
        // 命中正在跑游戏的渲染进程（即上次日志里的 OOM 闪退）；固定后大幅降低概率
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webView.setRendererPriorityPolicy(
                WebView.RENDERER_PRIORITY_IMPORTANT, false
            )
        }

        webView.webViewClient = object : WebViewClient() {
            /** 导航锁定：主框架只留在 player 页；两个重载覆盖新旧 WebView 版本 */
            override fun shouldOverrideUrlLoading(
                view: WebView?, request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString()
                val blocked = shouldBlockNavigation(url, request?.isForMainFrame ?: true)
                if (blocked) { Log.w("CreationPlay", "blocked navigation: $url") }
                return blocked
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val blocked = shouldBlockNavigation(url, true)
                if (blocked) { Log.w("CreationPlay", "blocked navigation: $url") }
                return blocked
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                // 兜底：表单 POST 提交等不经过 shouldOverrideUrlLoading 的导航，
                // 若主文档仍被带离 player，立刻停载并拉回当前作品页
                if (shouldBlockNavigation(url, true)) {
                    Log.w("CreationPlay", "stopped non-player document: $url")
                    view?.stopLoading()
                    restorePlayerUrl()
                    return
                }
                Log.d("CreationPlay", "Page started: $url")
                super.onPageStarted(view, url, favicon)
                WebViewInjector.inject(webView)
                // 页面重载会重置 JS 状态，嵌入开关随注入一起重设（MoDeck 模式下页面
                // 的 requestFullscreen 不得走原生全屏，否则掌机布局被顶掉）
                WebViewInjector.setFullscreenEmbed(webView, modeckActive)
                syncMobileControls()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d("CreationPlay", "Page finished: $url")
                WebViewInjector.inject(webView)
                WebViewInjector.setFullscreenEmbed(webView, modeckActive)
                syncMobileControls()
                // 主文档加载「完成」不代表内容真的到了：首次请求偶发拿到空响应也会走到这里，
                // 交付校验与缓存旁路重载（见 verifyMainDocument）
                if (url != null && isPlayerUrl(url)) { verifyMainDocument(url) }
            }

            /**
             * 主文档加载失败（断网、DNS、TLS、被中断）：WebView 不会画错误页，只留空白，
             * 后续探针必然判空。留档错误码才能区分「网络问题」和「页面问题」。
             */
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    Log.w(
                        "CreationPlay",
                        "main document error ${error?.errorCode}: ${error?.description} ${request.url}"
                    )
                }
            }

            /**
             * 主文档 HTTP 错误留档：这类响应同样会走到 onPageFinished，DOM 通常只剩站点
             * 错误壳，探针会判空并进入重载阶梯。日志用于区分「网络/账号问题」与「站点错误」。
             */
            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: android.webkit.WebResourceResponse?,
            ) {
                if (request?.isForMainFrame == true) {
                    Log.w(
                        "CreationPlay",
                        "main document HTTP ${errorResponse?.statusCode} ${request.url}"
                    )
                }
            }

            /**
             * 渲染进程被系统杀掉（OOM/更新）或崩溃：原地销毁并重建 WebView、重载作品，
             * 并返回 true 表示已处理。默认不处理时 AwBrowserTerminator 会以
             * 「渲染进程死亡未被全部 WebView 处理」为由终结整个应用（表现为闪退）。
             * 游戏进度随渲染进程丢失，但用户留在游玩页无需手动重进。
             */
            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?,
            ): Boolean {
                val reason = when {
                    detail == null -> "unknown"
                    detail.didCrash() -> "crash"
                    else -> "killed (OOM or update)"
                }
                Log.w("CreationPlay", "renderer process gone: $reason — rebuilding")
                rebuildWebView()
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1 until 100) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else if (newProgress >= 100) {
                    progressBar.visibility = View.GONE
                }
            }

            // 网页（CCW player）通过 HTML5 Fullscreen API 请求全屏时，
            // 必须由宿主把 WebView 提供的 custom view 接到视图树，否则 requestFullscreen 会失败。
            override fun onShowCustomView(
                view: View?,
                callback: WebChromeClient.CustomViewCallback?,
            ) {
                if (view == null || fullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                // MoDeck 模拟器模式兜底：正常路径下嵌入模式已在 JS 钩子里跳过原生
                // requestFullscreen，到不了这里；万一到了（旧 WebView 未走钩子等），
                // 立即退回，DOM 状态由注入脚本保持全屏，避免原生全屏接管打乱掌机布局。
                if (modeckActive) {
                    Log.d("CreationPlay", "onShowCustomView suppressed in modeck mode")
                    callback?.onCustomViewHidden()
                    return
                }
                Log.d("CreationPlay", "onShowCustomView")
                fullscreenView = view
                fullscreenCallback = callback
                progressBar.visibility = View.GONE
                // 全屏视图与 WebView 同层：紧跟 WebView、位于所有原生控件之下，
                // 尺寸跟随 WebView，不抬 elevation（详见 placeFullscreenView）
                placeFullscreenView(view)
                // 顶部按钮组/悬浮球保持 XML 层级；bringToFront 兜住后续 insets 回调重排，
                // 显示状态按当前用户偏好恢复而非强制显示
                restoreOverlayElevation()
                btnPlayFloatingBall.bringToFront()
                topButtons.bringToFront()
                updateFloatingBallVisibility() // 内含 updateTopButtonsVisibility
            }

            override fun onHideCustomView() {
                Log.d("CreationPlay", "onHideCustomView")
                hideCustomView()
            }
        }

        WebViewInjector.inject(webView)
        WebViewInjector.setFullscreenEmbed(webView, modeckActive)
        syncMobileControls()
    }

    /**
     * 渲染进程被系统杀掉（OOM/更新）或崩溃后的原地重建：销毁持有死亡渲染进程的
     * 旧 WebView（必须处理并返回 true，否则 AwBrowserTerminator 会终结整个应用），
     * 新建 WebView 原位接回、重走全套初始化并重载作品。游戏进度随渲染进程丢失，
     * 但用户留在游玩页无需手动重进；Cookie 在全局 CookieManager 中仍然有效。
     */
    private fun rebuildWebView() {
        if (!isWebViewInitialized || isDestroyed || isFinishing) { return }
        // 限频：短时间连续换渲染进程说明作品体量已超出本机可用内存，再重建只会继续被回收。
        // 直接退出比无限「重建 → 再被回收」更省内存，也避免用户一直卡在反复重载里
        val now = System.currentTimeMillis()
        while (rendererDeathTimes.isNotEmpty() &&
            now - rendererDeathTimes.first() > RENDERER_DEATH_WINDOW_MS
        ) {
            rendererDeathTimes.removeFirst()
        }
        rendererDeathTimes.addLast(now)
        if (rendererDeathTimes.size > RENDERER_DEATH_MAX_IN_WINDOW) {
            Log.e("CreationPlay", "renderer killed ${rendererDeathTimes.size} times in window — giving up")
            Toast.makeText(this, R.string.play_renderer_oom_giveup, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // 旧 WebView 的探针作废，重建后重新计数（重载阶梯从头开始）
        docCheckTask?.let { docCheckHandler.removeCallbacks(it) }
        docCheckTask = null
        docCheckRounds = 0
        docReloadAttempts = 0
        docFailureNotified = false
        Toast.makeText(this, R.string.play_renderer_recovered, Toast.LENGTH_LONG).show()
        controller?.releaseAll()
        // 渲染进程刚被系统回收，重建前把应用侧能放的内存先放掉（图片缓存/Bitmap 池/投屏缓冲），
        // 给新渲染进程腾余量，降低刚重建又被回收的概率
        stopCasting()
        releaseImageCaches()
        // 摘除全屏 custom view（渲染进程已死，不再向页面发 JS；hideCustomView 的
        // JS 通知对死亡渲染器无意义且可能在销毁后才执行，这里内联精简版）
        fullscreenView?.let { customView ->
            (customView.parent as? ViewGroup)?.removeView(customView)
            fullscreenCallback?.onCustomViewHidden()
            fullscreenView = null
            fullscreenCallback = null
            // 恢复应用控件的 XML 层级（与 hideCustomView 同款）
            restoreOverlayElevation()
            updateTopButtonsVisibility()
            updateFloatingBallVisibility()
        }
        val parent = webView.parent as? ViewGroup
        val index = parent?.indexOfChild(webView) ?: -1
        val lp = webView.layoutParams
        parent?.removeView(webView)
        webView.removeJavascriptInterface(WebViewInjector.BRIDGE_NAME)
        webView.stopLoading()
        webView.clearHistory()
        webView.destroy()
        if (parent == null || index < 0) {
            Log.e("CreationPlay", "webview parent missing — cannot rebuild")
            finish()
            return
        }
        val newView = WebView(this)
        parent.addView(newView, index, lp)
        webView = newView
        // 重走初始化：设置/客户端/注入（setupWebView）、按键与桥接（setupModeckInput）、
        // 布局（applyWebviewLayout；模拟器模式下把新 WebView 摆回屏幕框）。轮询任务
        // 的重复启动由各自的 applied/detected 标记兜住
        setupWebView()
        setupModeckInput()
        applyWebviewLayout()
        val oid = currentOid
        if (oid.isNullOrBlank()) {
            finish()
            return
        }
        // 稍等片刻再发起加载：给系统一点时间回收刚死掉的渲染进程占用的内存，
        // 避免新渲染进程在内存尚未回落时立刻起跑又被回收
        webView.postDelayed({
            if (!isWebViewInitialized || isDestroyed || isFinishing) { return@postDelayed }
            webView.loadUrl("https://www.ccw.site/player/$oid")
        }, RENDERER_REBUILD_DELAY_MS)
    }

    /**
     * 刷新登录 Cookie 后再回调。
     *
     * 关键：CookieManager.removeAllCookies 是异步的，旧实现「清空 → 立刻 setCookie →
     * flush → 主线程 sleep(1000)」并不能保证顺序——清除可能落在 setCookie 之后执行，
     * 把刚写进去的 token 一起抹掉。请求不带登录态时站点会回一份空白壳/登录页，
     * 主文档判空 → 重载 → 再判空，最终弹「加载失败」。
     * 这正是「所有作品大概率进不去、小概率能正常进」的时序特征。
     *
     * 现在严格串行：等清除回调返回后再写入并 flush，写入完成才去加载页面；
     * 同时保留超时兜底（个别 ROM 不回调），并去掉主线程 sleep。
     */
    private fun refreshAuthCookies(onReady: () -> Unit) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && isWebViewInitialized) {
            cm.setAcceptThirdPartyCookies(webView, true)
        }
        val token = ++cookieRefreshToken
        val finished = AtomicBoolean(false)

        fun finishOnce() {
            if (finished.compareAndSet(false, true)) { onReady() }
        }

        docCheckHandler.postDelayed({
            if (token == cookieRefreshToken && !finished.get()) {
                Log.w("CreationPlay", "removeAllCookies 回调缺失，超时后继续加载")
                applyAuthCookies(cm)
                flushCookies(cm)
                finishOnce()
            }
        }, COOKIE_CLEAR_TIMEOUT_MS)

        cm.removeAllCookies {
            // 回调线程取决于调用线程的 Looper，统一切回主线程处理
            docCheckHandler.post {
                if (token != cookieRefreshToken) { return@post }
                // 超时分支已写过一遍时这里再写一次：晚到的清除不会再把 token 抹掉
                val late = finished.get()
                applyAuthCookies(cm)
                flushCookies(cm)
                if (late) {
                    Log.w("CreationPlay", "cookies re-applied after late removeAllCookies")
                }
                finishOnce()
            }
        }
    }

    private fun applyAuthCookies(cm: CookieManager) {
        val token = AppCookieManager.getToken(this)
        val studentOid = AppCookieManager.getStudentOid(this)

        Log.d("CreationPlay", "=== Cookie Debug ===")
        Log.d("CreationPlay", "token: ${token?.take(20)}...")
        Log.d("CreationPlay", "studentOid: $studentOid")

        if (token.isNullOrBlank() || studentOid.isNullOrBlank()) {
            Log.w("CreationPlay", "登录态缺失，页面可能落在未登录态")
            return
        }
        // 多种 Domain 格式确保兼容所有 WebView 版本
        cm.setCookie("https://www.ccw.site", "token=$token; path=/")
        cm.setCookie("https://www.ccw.site", "cookie-user-id=$studentOid; path=/")
        cm.setCookie(".ccw.site", "token=$token; path=/")
        cm.setCookie(".ccw.site", "cookie-user-id=$studentOid; path=/")
        cm.setCookie("www.ccw.site", "token=$token; path=/")
        cm.setCookie("www.ccw.site", "cookie-user-id=$studentOid; path=/")
        Log.d("CreationPlay", "Cookies set")
    }

    private fun flushCookies(cm: CookieManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.flush()
        }
        Log.d("CreationPlay", "Cookie verified: ${cm.getCookie("https://www.ccw.site")}")
    }

    private fun injectCookiesAndLoadUrl(oid: String) {
        refreshAuthCookies { loadPlayerUrl(oid) }
    }

    /** 登录态就绪后启动页面加载（Cookie 已同步写入，不再需要 sleep 等落盘） */
    private fun loadPlayerUrl(oid: String) {
        if (!isWebViewInitialized || isFinishing || isDestroyed) { return }
        webView.postDelayed({
            if (!isWebViewInitialized || isFinishing || isDestroyed) { return@postDelayed }
            if (modeckSetting) {
                // 加载前先查作品是否使用 modeck 拓展（与详情页「工程 > 使用的拓展」同源）：
                // 命中就把 WebView 摆进屏幕框后再加载，页面原生按模拟器布局渲染，无需重载；
                // 查询失败或判定未用时先按普通全屏加载，交给运行时轮询检测兜底
                fetchWorkUsesModeck(oid) { usesModeck ->
                    if (isDestroyed || isFinishing || !isWebViewInitialized) { return@fetchWorkUsesModeck }
                    if (usesModeck == true) {
                        modeckWorkDetected = true
                        updateModeckToggle()
                        if (!modeckActive) { switchToModeck() }
                    }
                    webView.loadUrl("https://www.ccw.site/player/$oid")
                }
            } else {
                webView.loadUrl("https://www.ccw.site/player/$oid")
            }
        }, 300)
    }

    /**
     * 预查作品是否使用 modeck 拓展：creation_release/page 最新迭代的 extensions 列表
     * （详情页工程栏「使用的拓展」数据源）。结果三态：
     * true/false = 接口结论；null = 请求失败或数据缺失（调用方回落运行时检测）。
     */
    private fun fetchWorkUsesModeck(oid: String, onResult: (Boolean?) -> Unit) {
        thread {
            var result: Boolean? = null
            try {
                val url = "https://community-web.ccw.site/creation_release/page" +
                    "?page=1&perPage=1&sortField=submittedAt&sortType=DESC"
                val jsonBody = """{"creationOid": "$oid", "page": 1, "perPage": 1, """ +
                    """"sortType": "DESC", "sortField": "submittedAt", "withProfiling": true}"""
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${AppCookieManager.getToken(this) ?: ""}")
                    .build()

                val response = apiClient.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val latest = gson.fromJson(json, CreationReleasePageResponse::class.java)
                        .body?.data?.firstOrNull()
                    result = latest?.extensions?.any { it.equals("modeck", ignoreCase = true) }
                } else {
                    Log.e("CreationPlay", "预查作品拓展失败：HTTP ${response.code}")
                }
            } catch (e: Exception) {
                Log.e("CreationPlay", "预查作品拓展失败：${e.message}")
            }
            runOnUiThread { onResult(result) }
        }
    }
}
