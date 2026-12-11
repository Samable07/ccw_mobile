package com.samable.ccw_mobile.ui.article

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.DragTabController
import com.samable.ccw_mobile.utils.MarkdownRenderer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 文章正文视频原地内嵌播放器（观感对齐 Web 端内嵌视频卡片参考稿）：
 * 点击正文视频卡片后不跳播放页，在 [container]（页面根布局）上叠一张与卡片等大等位、
 * 同圆角的播放浮层，视频直接在卡片位置原地播放。
 *
 * 无缝衔接：浮层起播前逐像素复刻卡片的样子——舞台区用同一份封面帧（同位置同裁切，
 * 含底部压暗）、底部用同款标题条（[VideoMetaBarView] 与卡片 span 同公式同绘制）；
 * 首帧渲染时封面淡出、视频区从 16:9 舞台平滑扩展到整卡、标题条同步淡出，
 * 观感上就是「封面长出了画面」；关闭时浮层快速淡出，卡片（含标题）随之恢复。
 *
 * - mp4 等直链：[TextureView] + [MediaPlayer]，控件层按参考稿还原：
 *   底部渐变 scrim + 播放/暂停 + 自绘进度条（可拖动定位）+ 时间 + 静音；
 *   播放中控件 2.5s 自动隐藏、加载与缓冲显示 spinner、播放时叠暗角 vignette；
 * - B 站等站外播放器页：[WebView] 内嵌播放（与 VideoPlayerActivity 同款配置，页面自带控件），
 *   页面加载完成后标题条淡出。
 *
 * 浮层逐帧跟随卡片位置（正文滚动、栏目拖拽、重排时贴住原位），滚出可视区自动暂停；
 * 返回键优先关闭浮层；页面左右拖拽切换手势在浮层上不触发（见 [DragTabController.NO_SWIPE_TAG]）。
 */
class InlineVideoPlayer(
    private val activity: Activity,
    private val container: ViewGroup,
    private val body: TextView,
    /** 显隐变化通知（参数为当前是否在播放，宿主用来启停返回键拦截） */
    private val onShowingChanged: (Boolean) -> Unit = {}
) {

    companion object {
        /** 直链媒体：原生 TextureView 播放；其余（播放器页/iframe）走 WebView（与 VideoPlayerActivity 同规则） */
        private val DIRECT_MEDIA_REGEX =
            Regex("https?://[^?#]+\\.(mp4|m3u8|webm|mov|mkv|avi)([?#].*)?$", RegexOption.IGNORE_CASE)

        /** 播放中控件条自动隐藏延时（参考稿 2500ms） */
        private const val CONTROLS_AUTO_HIDE_MS = 2500L

        /** 播放进度/时间的 UI 刷新粒度（参考稿 timeupdate 约 4Hz） */
        private const val UI_SYNC_INTERVAL_MS = 200L

        /** 浮层圆角：与正文视频卡片同款 */
        private const val OVERLAY_RADIUS_DP = 12f

        /** 封面淡出时长（参考稿 poster 过渡 0.35s） */
        private const val POSTER_FADE_MS = 350L

        /** 标题条淡出 + 视频区扩展时长（与封面淡出同步） */
        private const val MORPH_MS = 300L
    }

    private var overlay: FrameLayout? = null
    private var mediaFrame: FrameLayout? = null
    private var videoLayer: TextureView? = null
    private var posterView: PosterView? = null
    private var vignetteView: VignetteView? = null
    private var spinner: ProgressBar? = null
    private var metaBarView: VideoMetaBarView? = null
    private var controlsBar: LinearLayout? = null
    private var btnPlayPause: ImageButton? = null
    private var progressView: SeekTrack? = null
    private var timeText: TextView? = null
    private var btnMute: ImageButton? = null

    private var player: MediaPlayer? = null
    private var playUrl: String? = null
    private var prepared = false
    private var isPlaying = false
    private var ended = false
    private var muted = false
    private var playbackStarted = false
    private var videoW = 0
    private var videoH = 0
    private var lastUiSync = 0L
    private var expandAnimator: ValueAnimator? = null

    // WebView 模式（B 站等站外播放器页）
    private var webView: WebView? = null
    private var webProgressBar: ProgressBar? = null
    private var isWebViewInitialized = false
    private var webViewPaused = false

    private var anchorRect: RectF? = null
    private var anchorProvider: (() -> RectF?)? = null
    private val tmpRectF = RectF()
    private val mainHandler = Handler(Looper.getMainLooper())

    val isShowing: Boolean get() = overlay != null

    private val syncFrame = object : Runnable {
        override fun run() {
            val content = overlay ?: return
            if (!syncPosition()) return // 锚点失效，浮层已自动关闭
            applyVideoLayout()
            updatePlaybackUi()
            content.postOnAnimation(this)
        }
    }

    private val hideControlsRunnable = Runnable {
        if (isPlaying) controlsBar?.visibility = View.GONE
    }

    /**
     * 在卡片位置原地播放 [url]（[title] 为卡片标题文案，起播前的标题条复刻用）；
     * [anchorProvider] 每帧取卡片当前绘制区域（正文 TextView 坐标）：
     * 正文重排（图片加载、卡片预取重渲染）后浮层实时跟随，保证始终精确盖住卡片；
     * 取值为 null（卡片 span 已被重渲染替换）时自动关闭浮层，卡片随之恢复显示。
     */
    fun show(url: String, title: String, anchorProvider: () -> RectF?) {
        hide()
        val trimmed = url.trim()
        val firstAnchor = anchorProvider.invoke()
        if (trimmed.isBlank() || firstAnchor == null) return
        this.anchorProvider = anchorProvider
        anchorRect = RectF(firstAnchor)
        val content = buildOverlay(trimmed, title)
        container.addView(content)
        overlay = content
        syncPosition()
        content.postOnAnimation(syncFrame)
        if (DIRECT_MEDIA_REGEX.matches(trimmed)) {
            startPlayback()
        }
        onShowingChanged(true)
    }

    /** 关闭浮层并释放播放器（正文重渲染 / 页面销毁等即时路径用） */
    fun hide() {
        val content = overlay ?: run {
            anchorRect = null
            anchorProvider = null
            return
        }
        content.removeCallbacks(syncFrame)
        mainHandler.removeCallbacks(hideControlsRunnable)
        expandAnimator?.cancel()
        expandAnimator = null
        player?.run {
            try { setSurface(null) } catch (_: Exception) {}
            release()
        }
        player = null
        playUrl = null
        prepared = false
        isPlaying = false
        ended = false
        muted = false
        playbackStarted = false
        videoW = 0
        videoH = 0
        if (isWebViewInitialized) {
            isWebViewInitialized = false
            webViewPaused = false
            webView?.apply {
                stopLoading()
                onPause()
                (parent as? ViewGroup)?.removeView(this)
                destroy()
            }
        }
        webView = null
        webProgressBar = null
        mediaFrame = null
        videoLayer = null
        posterView = null
        vignetteView = null
        spinner = null
        metaBarView = null
        controlsBar = null
        btnPlayPause = null
        progressView = null
        timeText = null
        btnMute = null
        container.removeView(content)
        overlay = null
        anchorRect = null
        anchorProvider = null
        onShowingChanged(false)
    }

    /** 用户关闭（返回键/关闭按钮/播完）：浮层快速淡出后移除，卡片（含标题条）随之恢复，过渡不突兀 */
    fun close() {
        val content = overlay ?: return
        if (content.alpha < 1f) return // 已在淡出中
        content.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction { hide() }
            .start()
    }

    /** 页面不可见时暂停（返回页面不自动续播，交给用户手动继续） */
    fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        isPlaying = false
        btnPlayPause?.setImageResource(R.drawable.ic_play)
        pauseWebPlayback()
    }

    /** 页面重新可见：恢复 WebView 渲染（WebView 的 onPause 会连页面媒体一起暂停） */
    fun resume() = resumeWebPlayback()

    /** 返回键优先关闭浮层；返回 true 表示已消费 */
    fun onBackPressed(): Boolean {
        if (!isShowing) return false
        close()
        return true
    }

    // ===================== 浮层构建 =====================

    private fun buildOverlay(url: String, title: String): FrameLayout {
        val density = activity.resources.displayMetrics.density
        val anchor = anchorRect!!
        val content = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            elevation = 8f * density
            // 页面左右拖拽切换手势排除区：浮层内的横向滑动（进度条/播放器页）留给视频自己
            tag = DragTabController.NO_SWIPE_TAG
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, OVERLAY_RADIUS_DP * density)
                }
            }
        }
        content.layoutParams = FrameLayout.LayoutParams(
            anchor.width().toInt().coerceAtLeast(1),
            anchor.height().toInt().coerceAtLeast(1)
        )

        if (DIRECT_MEDIA_REGEX.matches(url)) {
            setupVideoMode(content, url, title)
        } else {
            setupWebView(content, url, title)
        }
        content.addView(
            buildCloseButton(),
            FrameLayout.LayoutParams(
                (36 * density).toInt(), (36 * density).toInt(), Gravity.TOP or Gravity.END
            ).apply {
                marginEnd = (8 * density).toInt()
                topMargin = (8 * density).toInt()
            }
        )
        return content
    }

    /** 关闭按钮：与 modeck 模拟页（activity_creation_play 的 btn_back）同款——
     *  36dp 圆形浮层底 + 9dp 内边距 + ic_close（fillColor 自带 text_on_media） */
    private fun buildCloseButton(): ImageButton = ImageButton(activity).apply {
        setImageResource(R.drawable.ic_close)
        background = ContextCompat.getDrawable(activity, R.drawable.bg_circle_overlay)
        val pad = (9 * activity.resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = activity.getString(R.string.close)
        setOnClickListener { close() }
    }

    /**
     * mp4 直链：TextureView + MediaPlayer。
     * 视频区 [mediaFrame] 初始为 16:9 舞台（与卡片舞台同公式同尺寸），内部自底向上：
     * 视频层 → 暗角 → 封面海报（含底部压暗）→ spinner；起播时扩展到整卡。
     * 卡片底部标题条用 [VideoMetaBarView] 逐像素复刻，起播时淡出。
     */
    private fun setupVideoMode(content: FrameLayout, url: String, title: String) {
        val density = activity.resources.displayMetrics.density
        // 舞台高度与卡片 span 同公式同取整（几何逐像素一致，避免点击播放时细微错位）
        val stageHeight = (anchorRect!!.width() * 9f / 16f)
            .coerceIn(88f * density, 196f * density)
            .roundToInt()

        val frame = FrameLayout(activity)
        mediaFrame = frame
        frame.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, stageHeight.toInt()
        )
        content.addView(frame)

        val layer = TextureView(activity)
        videoLayer = layer
        layer.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                player?.setSurface(Surface(surface))
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                player?.setSurface(null)
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
        // 点视频呼出/收起控件（移动端惯例；起播前封面态不响应，暂停/续播交给控件条按钮）
        layer.setOnClickListener { toggleControlsVisibility() }
        frame.addView(
            layer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val vignette = VignetteView(activity).apply { alpha = 0f }
        vignetteView = vignette
        frame.addView(
            vignette,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 起播前的封面海报帧：与正文卡片同一份缓存、同位置同裁切（含底部压暗），首帧渲染后淡出
        val poster = PosterView(activity)
        posterView = poster
        frame.addView(
            poster,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        poster.bitmap = MarkdownRenderer.videoPoster(activity, url) { bitmap ->
            poster.bitmap = bitmap
        }

        val progress = ProgressBar(activity).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
            visibility = View.VISIBLE
        }
        spinner = progress
        frame.addView(
            progress,
            FrameLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt(), Gravity.CENTER)
        )

        // 底部标题条复刻（与卡片同款样式）；高度取「卡片总高 − 舞台高」，吃掉一切取整/度量残差，
        // 保证浮层边界与卡片逐像素重合（点击播放时不再有细微错位）。起播时淡出。
        val metaBar = VideoMetaBarView(activity, url, title)
        metaBarView = metaBar
        val metaBarHeight = (anchorRect!!.height() - stageHeight).coerceAtLeast(28f * density).toInt()
        content.addView(
            metaBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, metaBarHeight, Gravity.BOTTOM
            )
        )

        // 控件条钉在底部全宽（参考稿 .player-controls：left/right 0 + bottom 0）
        val bar = buildControlsBar()
        controlsBar = bar
        content.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        playUrl = url
    }

    /** 控件条（参考稿 .player-controls）：底部渐变 scrim + 播放/暂停 + 进度 + 时间 + 静音 + 全屏 */
    private fun buildControlsBar(): LinearLayout {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(14f), dp(12f), dp(10f))
            // 底部渐变 scrim（参考稿：to top, rgba(0,0,0,0.65) → transparent）
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xA6000000.toInt(), 0x00000000)
            )
            visibility = View.GONE
        }

        btnPlayPause = controlButton(R.drawable.ic_pause, dp(34f), "暂停").apply {
            setOnClickListener {
                if (isPlaying) pausePlayback() else resumePlayback()
            }
        }
        bar.addView(btnPlayPause, LinearLayout.LayoutParams(dp(34f), dp(34f)))

        progressView = SeekTrack(activity).apply {
            onScrub = { fraction ->
                val duration = player?.duration ?: 0
                if (duration > 0) {
                    timeText?.text = "${formatTime((fraction * duration).toInt())} / ${formatTime(duration)}"
                }
            }
            onSeek = { fraction ->
                val duration = player?.duration ?: 0
                if (duration > 0) {
                    ended = false
                    player?.seekTo((fraction * duration).toInt())
                }
                showControlsTemporarily()
            }
        }
        bar.addView(
            progressView,
            LinearLayout.LayoutParams(0, dp(20f), 1f).apply { marginStart = dp(2f); marginEnd = dp(8f) }
        )

        timeText = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            fontFeatureSettings = "tnum" // 参考稿 font-variant-numeric: tabular-nums
            includeFontPadding = false
            minWidth = dp(62f)
            gravity = Gravity.END
            text = "0:00 / 0:00"
        }
        bar.addView(
            timeText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6f) }
        )

        btnMute = controlButton(R.drawable.ic_volume, dp(30f), "静音").apply {
            setOnClickListener {
                muted = !muted
                val volume = if (muted) 0f else 1f
                player?.setVolume(volume, volume)
                setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume)
                contentDescription = if (muted) "取消静音" else "静音"
            }
        }
        bar.addView(btnMute, LinearLayout.LayoutParams(dp(30f), dp(30f)))
        return bar
    }

    private fun controlButton(iconRes: Int, sizePx: Int, desc: String): ImageButton {
        val density = activity.resources.displayMetrics.density
        val pad = ((sizePx - 18f * density) / 2f).toInt().coerceAtLeast(0)
        return ImageButton(activity).apply {
            setImageResource(iconRes)
            background = null
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = desc
        }
    }

    /** B 站等站外播放器页：WebView 内嵌播放（配置与 VideoPlayerActivity 一致，页面自带控件） */
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(content: FrameLayout, url: String, title: String) {
        val density = activity.resources.displayMetrics.density
        val webView = WebView(activity)
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )
        webView.setBackgroundColor(Color.BLACK)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        // 移除 wv 标识，伪装成普通浏览器（与作品游玩页同款处理）
        var ua = WebSettings.getDefaultUserAgent(activity)
        ua = ua.replace(Regex("[;\\s(]wv[;)\\s]?"), "")
        if (!ua.contains("Mobile")) {
            ua = ua.replace("Linux;", "Linux; Mobile;")
        }
        settings.userAgentString = ua
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val progressBar = ProgressBar(activity)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean = false

            /**
             * 渲染进程被系统杀掉（OOM/更新）或崩溃：摘掉本 WebView 并关闭浮层，返回 true
             * 表示已处理。默认不处理时 AwBrowserTerminator 会以「渲染进程死亡未被全部
             * WebView 处理」为由终结整个应用（游玩页等其它 WebView 宿主也会被连坐）。
             */
            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?,
            ): Boolean {
                isWebViewInitialized = false
                webViewPaused = false
                this@InlineVideoPlayer.webView = null
                (view?.parent as? ViewGroup)?.removeView(view)
                view?.destroy()
                Toast.makeText(activity, R.string.video_play_failed, Toast.LENGTH_SHORT).show()
                hide()
                return true
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress in 1 until 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
                // 页面加载完成后标题条淡出（B 站页有自己的界面）
                if (newProgress >= 100) {
                    metaBarView?.animate()?.alpha(0f)?.setDuration(MORPH_MS)
                        ?.withEndAction { metaBarView?.visibility = View.GONE }?.start()
                }
            }
        }

        content.addView(webView)
        content.addView(
            progressBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        // 起播前的标题条复刻（与卡片一致），页面加载完成后淡出
        val metaBar = VideoMetaBarView(activity, url, title)
        metaBarView = metaBar
        content.addView(
            metaBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (metaBar.pillHeight + 21f * density).roundToInt().coerceAtLeast((42f * density).toInt()),
                Gravity.BOTTOM
            )
        )
        this.webView = webView
        this.webProgressBar = progressBar
        isWebViewInitialized = true
        webView.loadUrl(url)
    }

    // ===================== 播放控制 =====================

    private fun startPlayback() {
        val layer = videoLayer ?: return
        val url = playUrl ?: return
        val p = MediaPlayer()
        player = p
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
        p.setScreenOnWhilePlaying(true)
        try {
            p.setDataSource(activity, Uri.parse(url))
        } catch (e: Exception) {
            Toast.makeText(activity, R.string.video_play_failed, Toast.LENGTH_SHORT).show()
            hide()
            return
        }
        if (layer.isAvailable) {
            p.setSurface(Surface(layer.surfaceTexture))
        }
        p.setOnPreparedListener { mp ->
            prepared = true
            videoW = mp.videoWidth
            videoH = mp.videoHeight
            applyVideoLayout()
            mp.start()
            isPlaying = true
            updatePlayPauseIcon()
            // 部分机型/编码不会回 MEDIA_INFO_VIDEO_RENDERING_START：这时封面会一直盖在
            // 已播放的画面上、控件条也不出现，观感就是「点了没播」。补一次起播过渡兜底。
            mainHandler.postDelayed({
                if (overlay != null && !playbackStarted && isPlaying) startPlaybackTransition()
            }, 320L)
        }
        p.setOnInfoListener { _, what, _ ->
            when (what) {
                MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> startPlaybackTransition()
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> spinner?.visibility = View.VISIBLE
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> spinner?.visibility = View.GONE
            }
            false
        }
        p.setOnCompletionListener {
            isPlaying = false
            ended = true
            updatePlayPauseIcon()
            showControlsPersist()
            setVignette(false)
        }
        p.setOnErrorListener { _, _, _ ->
            Toast.makeText(activity, R.string.video_play_failed, Toast.LENGTH_SHORT).show()
            hide()
            true
        }
        p.prepareAsync()
    }

    /**
     * 首帧渲染：封面淡出、标题条淡出、视频区从 16:9 舞台平滑扩展到整卡，三件事同步进行，
     * 观感上封面无缝长出画面（标题在播放期间隐藏，关闭播放时随卡片恢复）。
     */
    private fun startPlaybackTransition() {
        playbackStarted = true
        val content = overlay ?: return
        val frame = mediaFrame ?: return
        capturePosterFallback()
        posterView?.animate()?.alpha(0f)?.setDuration(POSTER_FADE_MS)
            ?.withEndAction { posterView?.visibility = View.GONE }?.start()
        metaBarView?.animate()?.alpha(0f)?.setDuration(MORPH_MS)
            ?.withEndAction { metaBarView?.visibility = View.GONE }?.start()
        spinner?.visibility = View.GONE
        setVignette(true)
        expandAnimator?.cancel()
        expandAnimator = ValueAnimator.ofInt(frame.height, content.height).apply {
            duration = MORPH_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                frame.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, it.animatedValue as Int
                )
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (playbackStarted) {
                        frame.layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    }
                }
            })
            start()
        }
        showControlsTemporarily()
    }

    /**
     * 封面兜底：抽帧失败（HLS 流、编码不支持、CDN 拒绝等）的视频没有海报，
     * 起播瞬间直接从 TextureView 抓当前真实画面回填缓存——卡片下一次绘制（含关闭播放后）即有封面。
     */
    private fun capturePosterFallback() {
        val url = playUrl ?: return
        if (MarkdownRenderer.cachedVideoPoster(url) != null) return
        val captured = videoLayer?.bitmap ?: return
        val scaled = if (captured.width > 720) {
            Bitmap.createScaledBitmap(
                captured, 720,
                (720f * captured.height / captured.width).toInt().coerceAtLeast(1), true
            )
        } else {
            captured
        }
        MarkdownRenderer.cacheVideoPoster(url, scaled)
    }

    private fun pausePlayback() {
        player?.takeIf { it.isPlaying }?.pause()
        isPlaying = false
        updatePlayPauseIcon()
        showControlsPersist()
        setVignette(false)
    }

    private fun resumePlayback() {
        val p = player ?: return
        if (!prepared) return
        if (ended) {
            p.seekTo(0)
            ended = false
        }
        p.start()
        isPlaying = true
        updatePlayPauseIcon()
        showControlsTemporarily()
        setVignette(true)
    }

    private fun updatePlayPauseIcon() {
        btnPlayPause?.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        btnPlayPause?.contentDescription = if (isPlaying) "暂停" else "播放"
    }

    private fun setVignette(on: Boolean) {
        vignetteView?.animate()?.alpha(if (on) 1f else 0f)?.setDuration(600)?.start()
    }

    private fun showControlsTemporarily() {
        if (!playbackStarted) return // 封面态不出控件（与卡片无缝衔接）
        controlsBar?.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (isPlaying) mainHandler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_MS)
    }

    private fun showControlsPersist() {
        if (!playbackStarted) return
        mainHandler.removeCallbacks(hideControlsRunnable)
        controlsBar?.visibility = View.VISIBLE
    }

    /** 点视频切换控件条显隐：播放中且可见 → 立即收起；否则唤出（暂停中常驻不自动隐藏） */
    private fun toggleControlsVisibility() {
        if (!playbackStarted) return
        val bar = controlsBar ?: return
        if (bar.visibility == View.VISIBLE && isPlaying) {
            mainHandler.removeCallbacks(hideControlsRunnable)
            bar.visibility = View.GONE
        } else {
            showControlsTemporarily()
        }
    }

    private fun pauseWebPlayback() {
        if (isWebViewInitialized && !webViewPaused) {
            webViewPaused = true
            webView?.onPause()
        }
    }

    private fun resumeWebPlayback() {
        if (isWebViewInitialized && webViewPaused) {
            webViewPaused = false
            webView?.onResume()
        }
    }

    // ===================== 每帧同步 =====================

    /**
     * 浮层对齐卡片当前位置（正文滚动/栏目拖拽/重排时逐帧跟随）；滚出可视区自动暂停，
     * 正文 section 隐藏（切到评论 tab）时浮层同步隐藏，切回正文时恢复。
     * 返回 false 表示锚点失效（卡片 span 被重渲染替换），浮层已自动关闭。
     */
    private fun syncPosition(): Boolean {
        val content = overlay ?: return false
        val anchor = anchorProvider?.invoke() ?: run {
            hide()
            return false
        }
        anchorRect?.set(anchor)
        val rect = mapAnchorToContainer(anchor) ?: return true

        // 正文被隐藏（切到评论 tab 后 section GONE）→ 浮层同步隐藏并暂停；切回正文时恢复显示
        if (!isCardVisible()) {
            if (content.visibility != View.INVISIBLE) {
                content.visibility = View.INVISIBLE
                pauseWebPlayback()
                player?.takeIf { it.isPlaying }?.pause()
            }
            return true
        }
        if (content.visibility != View.VISIBLE) content.visibility = View.VISIBLE

        // 浮点映射不取整，保证与卡片逐像素对齐（Int 截断会带来细微位移）
        content.translationX = rect.left
        content.translationY = rect.top
        if (rect.bottom <= 0 || rect.top >= container.height) {
            pauseWebPlayback()
            player?.takeIf { it.isPlaying }?.pause()
        } else {
            // 滚回可视区恢复 WebView 渲染；原生播放保持暂停，由用户手动续播
            resumeWebPlayback()
        }
        return true
    }

    /** 正文（卡片）是否在可见链路上：body 到 container 之间的视图都必须 VISIBLE（tab 切换会 GONE 掉 section） */
    private fun isCardVisible(): Boolean {
        var view: View = body
        var parent = view.parent
        while (parent is ViewGroup) {
            if (view.visibility != View.VISIBLE) return false
            if (parent === container) return true
            view = parent
            parent = view.parent
        }
        return false
    }

    /**
     * 卡片区域（正文 TextView 坐标）→ container 坐标：先补上 TextView 的绘制原点，再沿视图树
     * 向上累计 left/top/translation/scroll（浮点，不取整）。
     * span 的绘制坐标是「文本布局坐标」——TextView 画正文前把画布平移了自身 padding
     * （tv_body 有 4dp 的 paddingTop），映射时必须加回，否则浮层整体上移一个 paddingTop；
     * 这与 LinkMovementMethod 触摸换算用 getTotalPaddingTop() 修正是同一件事。
     * 不用 offsetDescendantRectToMyCoords——它不含 translation，而栏目拖拽切换靠 translationX
     * 移动正文，浮层必须跟着正文一起平移。
     */
    private fun mapAnchorToContainer(anchor: RectF): RectF? {
        tmpRectF.set(anchor)
        tmpRectF.offset(body.totalPaddingLeft.toFloat(), body.totalPaddingTop.toFloat())
        var view: View = body
        var parent = view.parent
        while (parent is ViewGroup) {
            tmpRectF.offset(
                view.left + view.translationX - parent.scrollX,
                view.top + view.translationY - parent.scrollY
            )
            if (parent === container) return tmpRectF
            view = parent
            parent = view.parent
        }
        return null
    }

    /** 按视频宽高比调整 TextureView 尺寸：cover 填满（参考稿 object-fit: cover） */
    private fun applyVideoLayout() {
        val layer = videoLayer ?: return
        val frame = mediaFrame ?: return
        val pw = frame.width
        val ph = frame.height
        if (pw <= 0 || ph <= 0) return
        val vw = videoW.takeIf { it > 0 } ?: 16
        val vh = videoH.takeIf { it > 0 } ?: 9
        val scale = max(pw.toFloat() / vw, ph.toFloat() / vh)
        val w = (vw * scale).toInt().coerceAtLeast(1)
        val h = (vh * scale).toInt().coerceAtLeast(1)
        val lp = layer.layoutParams
        if (lp == null || lp.width != w || lp.height != h) {
            layer.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
    }

    /** 进度/时间刷新（参考稿 timeupdate 粒度 ~200ms；拖动中不覆盖手上的视觉） */
    private fun updatePlaybackUi() {
        val p = player ?: return
        if (!prepared) return
        if (progressView?.isPressed == true) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastUiSync < UI_SYNC_INTERVAL_MS) return
        lastUiSync = now
        val duration = p.duration
        if (duration <= 0) return
        val position = p.currentPosition
        progressView?.fraction = position / duration.toFloat()
        timeText?.text = "${formatTime(position)} / ${formatTime(duration)}"
    }

    private fun formatTime(ms: Int): String {
        if (ms < 0) return "0:00"
        val totalSec = ms / 1000
        return "${totalSec / 60}:${(totalSec % 60).let { if (it < 10) "0$it" else "$it" }}"
    }

    // ===================== 参考稿同款的自绘子视图 =====================

    /**
     * 封面海报层：bitmap centerCrop + 底部压暗渐变（参考稿 .video-poster background-size: cover
     * + poster::after 的 4%→28% 黑渐变），与正文卡片的舞台绘制完全一致。
     */
    private class PosterView(context: Context) : View(context) {
        var bitmap: Bitmap? = null
            set(value) {
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var scrimHeight = -1

        override fun onDraw(canvas: Canvas) {
            val bitmap = bitmap ?: return
            if (width <= 0 || height <= 0) return
            val scale = max(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            canvas.drawBitmap(
                bitmap, null,
                RectF(
                    (width - dw) / 2f, (height - dh) / 2f,
                    (width + dw) / 2f, (height + dh) / 2f
                ),
                paint
            )
            if (scrimHeight != height) {
                scrimPaint.shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    0x0A000000, 0x47000000, Shader.TileMode.CLAMP
                )
                scrimHeight = height
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        }
    }

    /** 暗角（参考稿 playing 态 vignette：中心透明 55% → 边缘 rgba(0,0,0,0.18)，0.6s 淡入） */
    private class VignetteView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var shaderHeight = -1

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && shaderHeight != h) {
                paint.shader = RadialGradient(
                    w / 2f, h / 2f, max(w, h) / 2f,
                    intArrayOf(0x00000000, 0x00000000, 0x2E000000),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                shaderHeight = h
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (paint.shader != null) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            }
        }
    }

    /**
     * 底部标题条复刻：与 MarkdownRenderer.VideoCardSpan 的信息底栏同款绘制
     * （surface 底 + ▶ 类型角标胶囊 + 标题单行省略），起播前与卡片逐像素对齐。
     * 高度由外部按「卡片总高 − 舞台高」给定，不参与几何推导。
     */
    private inner class VideoMetaBarView(context: Context, url: String, title: String) :
        View(context) {

        private val density = context.resources.displayMetrics.density
        private val baseTextSize = body.paint.textSize

        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.surface)
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000 }
        private val badgeIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = baseTextSize * 0.78f
        }
        private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.text_primary)
            textSize = baseTextSize * 0.88f
        }

        /** 与卡片 span 同规则：B 站播放器页 → B站视频，其余 → 视频 */
        private val badgeText: String = run {
            val host = url.substringAfter("://").substringBefore('/')
            if (host.contains("bilibili") || host.contains("b23.tv")) "B站视频" else "视频"
        }

        private val titleText: String = title.ifBlank { "点击播放" }

        /** 角标 ▶ 小三角边长（dp）：与卡片 span 的 BADGE_ICON_SIZE 一致 */
        private val badgeIconSize = 3.5f * density

        val pillHeight = (badgeTextPaint.fontMetrics.let { it.descent - it.ascent } + 7f * density)
            .coerceAtLeast(20f * density)
        private val pillWidth = 8f * density + badgeIconSize + 3f * density +
            badgeTextPaint.measureText(badgeText) + 9f * density

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), barPaint)
            val barCy = height / 2f
            val pillLeft = 12f * density
            val pillTop = barCy - pillHeight / 2f
            canvas.drawRoundRect(
                pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight,
                pillHeight / 2f, pillHeight / 2f, badgePaint
            )
            val iconCx = pillLeft + 8f * density + badgeIconSize / 2f
            val half = badgeIconSize / 2f
            val badgeIcon = android.graphics.Path().apply {
                moveTo(iconCx - half * 0.7f, barCy - half)
                lineTo(iconCx - half * 0.7f, barCy + half)
                lineTo(iconCx + half * 0.9f, barCy)
                close()
            }
            canvas.drawPath(badgeIcon, badgeIconPaint)
            val badgeFm = badgeTextPaint.fontMetrics
            canvas.drawText(
                badgeText,
                pillLeft + 8f * density + badgeIconSize + 3f * density,
                barCy - (badgeFm.ascent + badgeFm.descent) / 2f,
                badgeTextPaint
            )

            val titleLeft = pillLeft + pillWidth + 10f * density
            val titleAvail = width - 12f * density - titleLeft
            if (titleAvail > 0 && titleText.isNotEmpty()) {
                val titleFm = titlePaint.fontMetrics
                val ellipsized = TextUtils.ellipsize(titleText, titlePaint, titleAvail, TextUtils.TruncateAt.END)
                canvas.drawText(
                    ellipsized.toString(),
                    titleLeft,
                    barCy - (titleFm.ascent + titleFm.descent) / 2f,
                    titlePaint
                )
            }
        }
    }

    /** 进度条（参考稿 .ctrl-progress：3px 圆角轨道，白 30% 底 + 白色进度，支持点击/拖动定位） */
    @SuppressLint("ClickableViewAccessibility")
    private inner class SeekTrack(context: Context) : View(context) {
        var fraction = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        /** 拖动中：只更新视觉（时间文案由外部刷新） */
        var onScrub: ((Float) -> Unit)? = null

        /** 松手：真正 seekTo */
        var onSeek: ((Float) -> Unit)? = null

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val dp = context.resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val radius = 1.5f * dp
            val cy = height / 2f
            canvas.drawRoundRect(0f, cy - radius, width.toFloat(), cy + radius, radius, radius, trackPaint)
            val fillW = width * fraction
            if (fillW > radius) {
                canvas.drawRoundRect(0f, cy - radius, fillW, cy + radius, radius, radius, fillPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.coerceAtLeast(1)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onScrub?.invoke((event.x / w).coerceIn(0f, 1f))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onSeek?.invoke((event.x / w).coerceIn(0f, 1f))
                    } else {
                        onScrub?.invoke(fraction)
                    }
                }
            }
            return true
        }
    }
}
