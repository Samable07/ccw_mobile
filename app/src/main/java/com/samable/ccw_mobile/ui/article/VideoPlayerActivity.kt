package com.samable.ccw_mobile.ui.article

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.ThemeManager
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 沉浸式视频播放页。
 *
 * 直链媒体使用 TextureView + MediaPlayer，提供完整的触控播放界面；
 * 站外播放器页仍交给 WebView，保留网页自己的播放控制与浏览历史。
 */
@SuppressLint("ClickableViewAccessibility")
class VideoPlayerActivity : BaseActivity() {

    override val insetTopByBase = false

    companion object {
        const val EXTRA_URL = "videoUrl"
        private val DIRECT_MEDIA_REGEX = Regex(
            "https?://[^?#]+\\.(mp4|m3u8|webm|mov|mkv|avi)([?#].*)?$",
            RegexOption.IGNORE_CASE
        )
        private const val CONTROLS_TIMEOUT_MS = 3_500L
        private const val DOUBLE_TAP_MS = 280L
        private const val UI_UPDATE_MS = 250L
        private const val LONG_PRESS_SPEED_MS = 420L
        private const val STATE_POSITION = "video_position"
        private const val STATE_PLAYING = "video_playing"
    }

    private enum class Gesture { NONE, SEEK, BRIGHTNESS, VOLUME }

    private lateinit var root: FrameLayout
    private lateinit var textureView: TextureView
    private lateinit var webView: WebView
    private lateinit var controls: View
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var loadingGroup: View
    private lateinit var errorGroup: View
    private lateinit var webProgress: ProgressBar
    private lateinit var btnBack: ImageButton
    private lateinit var btnLock: ImageButton
    private lateinit var btnUnlock: ImageButton
    private lateinit var btnCenterPlay: ImageButton
    private lateinit var speedIndicator: View
    private lateinit var btnMute: ImageButton
    private lateinit var seekBar: SeekBar
    private lateinit var currentTime: TextView
    private lateinit var durationTime: TextView
    private lateinit var gestureFeedback: View
    private lateinit var gestureIcon: ImageView
    private lateinit var gestureText: TextView
    private lateinit var gestureProgress: ProgressBar

    private val handler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private var mediaPlayer: MediaPlayer? = null
    private var videoUrl = ""
    private var isDirectVideo = false
    private var isPrepared = false
    private var isBuffering = false
    private var isPlaying = false
    private var isEnded = false
    private var isMuted = false
    private var isLocked = false
    private var isAccelerating = false
    private var controlsVisible = false
    private var shouldResume = true
    private var resumePosition = 0
    private var videoWidth = 0
    private var videoHeight = 0
    private var isWebViewInitialized = false
    private var webViewPaused = false
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private var activeGesture = Gesture.NONE
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L
    private var lastTapTime = 0L
    private var gestureStartPosition = 0
    private var gestureSeekPosition = 0
    private var gestureStartBrightness = 0.5f
    private var gestureStartVolume = 0
    private var touchSlop = 0
    private var seekingFromBar = false

    private val singleTapAction = Runnable {
        if (isLocked) showUnlockTemporarily() else toggleControls()
    }
    private val hideControlsAction = Runnable { hideControls() }
    private val accelerateAction = Runnable { startAcceleration() }
    private val hideUnlockAction = Runnable { btnUnlock.visibility = View.GONE }
    private val updateProgressAction = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, UI_UPDATE_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterImmersiveMode()
        setContentView(R.layout.activity_video_player)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        bindViews()
        setupInsets()
        setupControls()
        setupBackNavigation()

        videoUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        if (videoUrl.isBlank()) {
            finish()
            return
        }
        resumePosition = savedInstanceState?.getInt(STATE_POSITION) ?: 0
        shouldResume = savedInstanceState?.getBoolean(STATE_PLAYING) ?: true
        isDirectVideo = DIRECT_MEDIA_REGEX.matches(videoUrl)
        if (isDirectVideo) setupVideoView() else setupWebView(videoUrl)
    }

    private fun bindViews() {
        root = findViewById(R.id.player_root)
        textureView = findViewById(R.id.video_texture)
        webView = findViewById(R.id.web_view)
        controls = findViewById(R.id.controls_overlay)
        topBar = findViewById(R.id.top_bar)
        bottomBar = findViewById(R.id.bottom_bar)
        loadingGroup = findViewById(R.id.loading_group)
        errorGroup = findViewById(R.id.error_group)
        webProgress = findViewById(R.id.web_progress)
        btnBack = findViewById(R.id.btn_back)
        btnLock = findViewById(R.id.btn_lock)
        btnUnlock = findViewById(R.id.btn_unlock)
        btnCenterPlay = findViewById(R.id.btn_center_play)
        speedIndicator = findViewById(R.id.speed_indicator)
        btnMute = findViewById(R.id.btn_mute)
        seekBar = findViewById(R.id.video_seek)
        currentTime = findViewById(R.id.current_time)
        durationTime = findViewById(R.id.duration_time)
        gestureFeedback = findViewById(R.id.gesture_feedback)
        gestureIcon = findViewById(R.id.gesture_icon)
        gestureText = findViewById(R.id.gesture_text)
        gestureProgress = findViewById(R.id.gesture_progress)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topBar.setPadding(16.dp + bars.left, 10.dp + bars.top, 16.dp + bars.right, 20.dp)
            bottomBar.setPadding(16.dp + bars.left, 10.dp, 10.dp + bars.right, 8.dp)
            (bottomBar.layoutParams as FrameLayout.LayoutParams).setMargins(
                12.dp + bars.left, 0, 12.dp + bars.right, 12.dp + bars.bottom
            )
            (btnUnlock.layoutParams as FrameLayout.LayoutParams).setMargins(
                16.dp + bars.left, 16.dp + bars.top, 16.dp + bars.right, 16.dp
            )
            (speedIndicator.layoutParams as FrameLayout.LayoutParams).topMargin = 68.dp + bars.top
            insets
        }
    }

    private fun setupControls() {
        btnBack.setOnClickListener { handleExit() }
        btnCenterPlay.setOnClickListener { togglePlayback() }
        findViewById<View>(R.id.btn_rotate).setOnClickListener { toggleOrientation() }
        btnMute.setOnClickListener { toggleMute() }
        btnLock.setOnClickListener { lockScreen() }
        btnUnlock.setOnClickListener { unlockScreen() }
        findViewById<View>(R.id.btn_retry).setOnClickListener { retry() }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val duration = mediaPlayer?.duration ?: 0
                    currentTime.text = formatTime(duration * progress / 1000)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                seekingFromBar = true
                showControls(false)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                seekingFromBar = false
                val player = mediaPlayer
                if (isPrepared && player != null && player.duration > 0) {
                    player.seekTo(player.duration * seekBar.progress / 1000)
                    isEnded = false
                    updatePlayButtons()
                }
                showControls(true)
            }
        })
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleExit()
            }
        })
    }

    private fun handleExit() {
        if (fullscreenView != null) {
            fullscreenCallback?.onCustomViewHidden()
            return
        }
        if (isWebViewInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            finish()
        }
    }

    // -------------------- 原生视频 --------------------

    private fun setupVideoView() {
        errorGroup.visibility = View.GONE
        loadingGroup.visibility = View.VISIBLE
        textureView.visibility = View.VISIBLE
        webView.visibility = View.GONE
        webProgress.visibility = View.GONE
        controls.visibility = View.VISIBLE
        controlsVisible = true
        btnCenterPlay.visibility = View.GONE
        bottomBar.visibility = View.GONE
        btnLock.visibility = View.VISIBLE
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                mediaPlayer?.setSurface(Surface(surface))
                fitVideoToScreen()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                fitVideoToScreen()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                mediaPlayer?.setSurface(null)
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
        // 触摸监听挂在根布局：视频按比例居中后，上下黑边（letterbox）也必须能唤出控制层，
        // 否则控制层自动收起后点黑边毫无反应，观感就是「点了不动」。
        root.setOnTouchListener { _, event -> handleVideoTouch(event) }
        preparePlayer()
        handler.post(updateProgressAction)
    }

    private fun preparePlayer() {
        releasePlayer()
        isPrepared = false
        isBuffering = false
        isEnded = false
        errorGroup.visibility = View.GONE
        loadingGroup.visibility = View.VISIBLE
        val player = MediaPlayer()
        mediaPlayer = player
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
        player.setScreenOnWhilePlaying(true)
        applyVolume()
        try {
            player.setDataSource(this, Uri.parse(videoUrl))
            if (textureView.isAvailable) {
                player.setSurface(Surface(textureView.surfaceTexture))
            }
            player.setOnPreparedListener { onPrepared(it) }
            player.setOnInfoListener { _, what, _ ->
                when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                        isBuffering = true
                        loadingGroup.visibility = View.VISIBLE
                    }
                    MediaPlayer.MEDIA_INFO_BUFFERING_END,
                    MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                        isBuffering = false
                        loadingGroup.visibility = View.GONE
                        // 起播前就开始缓冲时，onPrepared 里的 start 会被缓冲动效挡住；
                        // 缓冲结束这里补一次起播，避免停在「只有播放键」的黑屏态。
                        if (shouldResume && isPrepared && mediaPlayer?.isPlaying == false) {
                            startPlayback()
                        }
                    }
                }
                false
            }
            player.setOnCompletionListener {
                stopAcceleration()
                isPlaying = false
                shouldResume = false
                isEnded = true
                updatePlayButtons()
                showControls(true)
            }
            player.setOnErrorListener { _, _, _ ->
                showError()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            showError()
        }
    }

    private fun onPrepared(player: MediaPlayer) {
        if (player !== mediaPlayer) return
        isPrepared = true
        videoWidth = player.videoWidth
        videoHeight = player.videoHeight
        fitVideoToScreen()
        bottomBar.visibility = View.VISIBLE
        btnCenterPlay.visibility = View.VISIBLE
        if (resumePosition > 0 && player.duration > 0) {
            player.seekTo(resumePosition.coerceAtMost(player.duration))
        }
        durationTime.text = formatTime(player.duration)
        updateProgress()
        updatePlayButtons()
        if (shouldResume) startPlayback() else showControls(true)
    }

    private fun startPlayback() {
        val player = mediaPlayer ?: return
        if (!isPrepared) return
        if (isEnded || (player.duration > 0 && player.currentPosition >= player.duration)) {
            player.seekTo(0)
            isEnded = false
        }
        try {
            player.start()
        } catch (_: IllegalStateException) {
            // 播放器已被释放或处于错误态：交给 onError 处理，不在这里崩溃。
            return
        }
        isPlaying = true
        shouldResume = true
        updatePlayButtons()
        showControls(true)
    }

    private fun pausePlayback() {
        stopAcceleration()
        mediaPlayer?.takeIf { isPrepared && it.isPlaying }?.pause()
        isPlaying = false
        shouldResume = false
        updatePlayButtons()
        showControls(true)
    }

    private fun togglePlayback() {
        if (!isPrepared) return
        if (isPlaying) pausePlayback() else startPlayback()
    }

    private fun updateProgress() {
        val player = mediaPlayer ?: return
        if (!isPrepared || seekingFromBar) return
        val duration = player.duration.coerceAtLeast(0)
        val position = player.currentPosition.coerceIn(0, duration.coerceAtLeast(0))
        seekBar.progress = if (duration > 0) (position * 1000L / duration).toInt() else 0
        currentTime.text = formatTime(position)
        durationTime.text = formatTime(duration)
        // 播放器真实状态是唯一事实来源：缓冲/卡顿时图标不能一直停在「暂停」，
        // 否则用户会以为还在播，点一下反而变成暂停。
        val playingNow = isPrepared && player.isPlaying
        if (playingNow != isPlaying) {
            isPlaying = playingNow
            updatePlayButtons()
        }
    }

    private fun updatePlayButtons() {
        val icon = when {
            isEnded -> R.drawable.ic_restart
            isPlaying -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        btnCenterPlay.setImageResource(icon)
        val description = getString(
            when {
                isEnded -> R.string.video_replay
                isPlaying -> R.string.common_pause
                else -> R.string.common_resume
            }
        )
        btnCenterPlay.contentDescription = description
    }

    private fun fitVideoToScreen() {
        if (videoWidth <= 0 || videoHeight <= 0 || root.width <= 0 || root.height <= 0) return
        val scale = min(root.width.toFloat() / videoWidth, root.height.toFloat() / videoHeight)
        textureView.layoutParams = FrameLayout.LayoutParams(
            (videoWidth * scale).roundToInt(),
            (videoHeight * scale).roundToInt(),
            Gravity.CENTER
        )
    }

    private fun toggleMute() {
        isMuted = !isMuted
        applyVolume()
        btnMute.setImageResource(if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume)
        btnMute.imageTintList = ColorStateList.valueOf(
            if (isMuted) {
                ThemeManager.accentColor(this)
            } else {
                ContextCompat.getColor(this, R.color.text_on_media)
            }
        )
        btnMute.contentDescription = if (isMuted) "取消静音" else "静音"
        showControls(true)
    }

    private fun applyVolume() {
        val volume = if (isMuted) 0f else 1f
        mediaPlayer?.setVolume(volume, volume)
    }

    // -------------------- 原生视频手势 --------------------

    private fun handleVideoTouch(event: MotionEvent): Boolean {
        if (!isDirectVideo) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchDownTime = event.eventTime
                activeGesture = Gesture.NONE
                if (!isLocked && isPrepared && isPlaying) {
                    handler.postDelayed(accelerateAction, LONG_PRESS_SPEED_MS)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isLocked || !isPrepared) return true
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                if (max(abs(dx), abs(dy)) > touchSlop) {
                    handler.removeCallbacks(accelerateAction)
                    if (isAccelerating) stopAcceleration()
                }
                if (activeGesture == Gesture.NONE && max(abs(dx), abs(dy)) > touchSlop) {
                    handler.removeCallbacks(singleTapAction)
                    activeGesture = when {
                        abs(dx) > abs(dy) -> Gesture.SEEK
                        touchDownX < root.width / 2f -> Gesture.BRIGHTNESS
                        else -> Gesture.VOLUME
                    }
                    beginGesture()
                }
                when (activeGesture) {
                    Gesture.SEEK -> updateSeekGesture(dx)
                    Gesture.BRIGHTNESS -> updateBrightnessGesture(-dy)
                    Gesture.VOLUME -> updateVolumeGesture(-dy)
                    Gesture.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(accelerateAction)
                if (isAccelerating) {
                    stopAcceleration()
                    activeGesture = Gesture.NONE
                    return true
                }
                if (activeGesture != Gesture.NONE) {
                    finishGesture()
                    activeGesture = Gesture.NONE
                    return true
                }
                val isTap = max(abs(event.x - touchDownX), abs(event.y - touchDownY)) <= touchSlop &&
                    event.eventTime - touchDownTime < LONG_PRESS_SPEED_MS
                if (isTap) handleTap()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(accelerateAction)
                if (isAccelerating) stopAcceleration()
                if (activeGesture == Gesture.SEEK) updateProgress()
                gestureFeedback.visibility = View.GONE
                activeGesture = Gesture.NONE
                handler.removeCallbacks(singleTapAction)
                return true
            }
        }
        return true
    }

    private fun handleTap() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTapTime <= DOUBLE_TAP_MS) {
            lastTapTime = 0L
            handler.removeCallbacks(singleTapAction)
            if (!isLocked) togglePlayback()
        } else {
            lastTapTime = now
            handler.postDelayed(singleTapAction, DOUBLE_TAP_MS)
        }
    }

    private fun startAcceleration() {
        val player = mediaPlayer ?: return
        if (isLocked || !isPrepared || !isPlaying || isAccelerating) return
        try {
            player.playbackParams = player.playbackParams.setSpeed(2f)
            isAccelerating = true
            handler.removeCallbacks(hideControlsAction)
            if (controlsVisible) hideControls()
            speedIndicator.animate().cancel()
            speedIndicator.alpha = 1f
            speedIndicator.visibility = View.VISIBLE
        } catch (_: IllegalStateException) {
            isAccelerating = false
        }
    }

    private fun stopAcceleration() {
        if (!isAccelerating) return
        isAccelerating = false
        try {
            mediaPlayer?.let { it.playbackParams = it.playbackParams.setSpeed(1f) }
        } catch (_: IllegalStateException) {
            // 播放器已结束或释放时无需恢复速率。
        }
        speedIndicator.animate().cancel()
        speedIndicator.animate().alpha(0f).setDuration(120).withEndAction {
            speedIndicator.visibility = View.GONE
        }.start()
    }

    private fun beginGesture() {
        handler.removeCallbacks(hideControlsAction)
        gestureFeedback.visibility = View.VISIBLE
        when (activeGesture) {
            Gesture.SEEK -> {
                gestureStartPosition = mediaPlayer?.currentPosition ?: 0
                gestureSeekPosition = gestureStartPosition
                gestureIcon.setImageResource(R.drawable.ic_playtime)
                gestureProgress.visibility = View.GONE
            }
            Gesture.BRIGHTNESS -> {
                gestureStartBrightness = window.attributes.screenBrightness.takeIf { it >= 0f }
                    ?: readSystemBrightness()
                gestureIcon.setImageResource(R.drawable.ic_sun)
                gestureProgress.visibility = View.VISIBLE
            }
            Gesture.VOLUME -> {
                gestureStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                gestureIcon.setImageResource(R.drawable.ic_volume)
                gestureProgress.visibility = View.VISIBLE
            }
            Gesture.NONE -> Unit
        }
    }

    private fun updateSeekGesture(dx: Float) {
        val duration = mediaPlayer?.duration ?: return
        if (duration <= 0) {
            gestureText.text = "当前视频不支持拖动定位"
            return
        }
        val delta = (dx / root.width.coerceAtLeast(1) * duration).toInt()
        gestureSeekPosition = (gestureStartPosition + delta).coerceIn(0, duration)
        val direction = when {
            gestureSeekPosition > gestureStartPosition -> "快进至"
            gestureSeekPosition < gestureStartPosition -> "快退至"
            else -> "定位至"
        }
        gestureText.text = "$direction ${formatTime(gestureSeekPosition)}\n/ ${formatTime(duration)}"
    }

    private fun updateBrightnessGesture(dy: Float) {
        val value = (gestureStartBrightness + dy / (root.height.coerceAtLeast(1) / 2f)).coerceIn(0.02f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = value }
        gestureText.text = "亮度 ${(value * 100).roundToInt()}%"
        gestureProgress.progress = (value * 100).roundToInt()
    }

    private fun updateVolumeGesture(dy: Float) {
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val value = (gestureStartVolume + dy / (root.height.coerceAtLeast(1) / 2f) * maxVolume)
            .roundToInt().coerceIn(0, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
        gestureText.text = "音量 ${(value * 100f / maxVolume).roundToInt()}%"
        gestureProgress.progress = (value * 100f / maxVolume).roundToInt()
        gestureIcon.setImageResource(if (value == 0) R.drawable.ic_volume_off else R.drawable.ic_volume)
    }

    private fun finishGesture() {
        gestureFeedback.visibility = View.GONE
        if (activeGesture == Gesture.SEEK && isPrepared && (mediaPlayer?.duration ?: 0) > 0) {
            mediaPlayer?.seekTo(gestureSeekPosition)
            isEnded = false
            updateProgress()
            updatePlayButtons()
        }
        showControls(true)
    }

    // -------------------- 控制层、锁定与屏幕 --------------------

    private fun toggleControls() {
        if (controlsVisible) hideControls() else showControls(true)
    }

    private fun showControls(autoHide: Boolean) {
        if (isLocked || !isDirectVideo) return
        handler.removeCallbacks(hideControlsAction)
        controls.animate().cancel()
        controls.visibility = View.VISIBLE
        controls.alpha = 1f
        controlsVisible = true
        if (autoHide) {
            // 播放中和暂停态都自动收起，避免暂停键与控制栏长期遮挡画面。
            handler.postDelayed(hideControlsAction, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun hideControls() {
        if (!isDirectVideo || isLocked || seekingFromBar) return
        handler.removeCallbacks(hideControlsAction)
        controls.animate().cancel()
        controls.animate().alpha(0f).setDuration(180).withEndAction {
            if (!isLocked) controls.visibility = View.GONE
        }.start()
        controlsVisible = false
    }

    private fun lockScreen() {
        isLocked = true
        handler.removeCallbacks(hideControlsAction)
        controls.visibility = View.GONE
        controlsVisible = false
        showUnlockTemporarily()
    }

    private fun showUnlockTemporarily() {
        handler.removeCallbacks(hideUnlockAction)
        btnUnlock.visibility = View.VISIBLE
        btnUnlock.bringToFront()
        handler.postDelayed(hideUnlockAction, CONTROLS_TIMEOUT_MS)
    }

    private fun unlockScreen() {
        isLocked = false
        handler.removeCallbacks(hideUnlockAction)
        btnUnlock.visibility = View.GONE
        showControls(true)
    }

    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        showControls(true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root.post { fitVideoToScreen() }
    }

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
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // -------------------- 网页播放器 --------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(url: String) {
        isWebViewInitialized = true
        textureView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        controlsVisible = true
        btnCenterPlay.visibility = View.GONE
        bottomBar.visibility = View.GONE
        btnLock.visibility = View.GONE
        loadingGroup.visibility = View.GONE
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        var userAgent = WebSettings.getDefaultUserAgent(this)
        userAgent = userAgent.replace(Regex("[;\\s(]wv[;)\\s]?"), "")
        if (!userAgent.contains("Mobile")) {
            userAgent = userAgent.replace("Linux;", "Linux; Mobile;")
        }
        settings.userAgentString = userAgent
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.setBackgroundColor(Color.BLACK)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = false

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) showError()
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                isWebViewInitialized = false
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
                showError()
                return true
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                webProgress.visibility = if (newProgress in 1 until 100) View.VISIBLE else View.GONE
                webProgress.progress = newProgress
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                fullscreenCallback?.onCustomViewHidden()
                fullscreenView = view
                fullscreenCallback = callback
                controls.visibility = View.GONE
                webProgress.visibility = View.GONE
                root.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }

            override fun onHideCustomView() {
                fullscreenView?.let { root.removeView(it) }
                fullscreenView = null
                fullscreenCallback = null
                controls.visibility = View.VISIBLE
                hideSystemBars()
            }
        }
        webView.loadUrl(url)
    }

    private fun retry() {
        if (isDirectVideo) {
            resumePosition = 0
            shouldResume = true
            controls.visibility = View.VISIBLE
            btnCenterPlay.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
            preparePlayer()
        } else if (isWebViewInitialized) {
            errorGroup.visibility = View.GONE
            webView.reload()
        } else {
            finish()
        }
    }

    private fun showError() {
        handler.removeCallbacks(hideControlsAction)
        if (isDirectVideo) releasePlayer()
        isPlaying = false
        shouldResume = false
        isBuffering = false
        loadingGroup.visibility = View.GONE
        gestureFeedback.visibility = View.GONE
        btnCenterPlay.visibility = View.GONE
        bottomBar.visibility = View.GONE
        errorGroup.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        controls.alpha = 1f
        controlsVisible = true
        Toast.makeText(this, R.string.video_play_failed, Toast.LENGTH_SHORT).show()
    }

    // -------------------- 生命周期 --------------------

    override fun onPause() {
        handler.removeCallbacks(accelerateAction)
        if (isDirectVideo) {
            stopAcceleration()
            shouldResume = isPrepared && mediaPlayer?.isPlaying == true
            resumePosition = mediaPlayer?.currentPosition ?: resumePosition
            mediaPlayer?.takeIf { isPrepared && it.isPlaying }?.pause()
            isPlaying = false
        }
        if (isWebViewInitialized && !webViewPaused) {
            webViewPaused = true
            webView.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (isWebViewInitialized && webViewPaused) {
            webViewPaused = false
            webView.onResume()
        }
        if (isDirectVideo && isPrepared && shouldResume && errorGroup.visibility != View.VISIBLE) {
            startPlayback()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mediaPlayer?.let {
            if (isPrepared) outState.putInt(STATE_POSITION, it.currentPosition)
        }
        outState.putBoolean(STATE_PLAYING, shouldResume)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        if (isWebViewInitialized) {
            webView.stopLoading()
            webView.onPause()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
            isWebViewInitialized = false
        }
        fullscreenView = null
        fullscreenCallback = null
        super.onDestroy()
    }

    private fun releasePlayer() {
        stopAcceleration()
        mediaPlayer?.run {
            try {
                setSurface(null)
                release()
            } catch (_: Exception) {
                // 播放器已处于释放态时无需重复处理。
            }
        }
        mediaPlayer = null
        isPrepared = false
        isPlaying = false
    }

    private fun readSystemBrightness(): Float = try {
        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    } catch (_: Settings.SettingNotFoundException) {
        0.5f
    }

    private fun formatTime(milliseconds: Int): String {
        val totalSeconds = milliseconds.coerceAtLeast(0) / 1000
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
        }
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).roundToInt()
}
