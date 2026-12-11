package com.samable.ccw_mobile.ui.article

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.ImageSaver
import java.io.File

/**
 * 图片查看器。
 *
 * 交互：
 * - 沉浸式全屏，状态栏/导航栏隐藏，工具条常驻浮在图片上方；
 * - 轻触图片（或返回键、关闭按钮）缩小淡出退出，双击放大，双指捏合缩放，放大后单指平移；
 * - 右上角分享 / 保存：保存优先原图字节落盘（保留 PNG 透明与 GIF 动图），
 *   分享复用同一份下载文件，操作期间按钮上显示进度，避免重复点击。
 */
class ImagePreviewActivity : BaseActivity() {

    /** 沉浸式页面：状态栏避让由顶部工具条自己处理 */
    override val insetTopByBase: Boolean = false

    private lateinit var root: View
    private lateinit var image: ZoomableImageView
    private lateinit var topBar: View
    private lateinit var loading: View
    private lateinit var errorGroup: View
    private lateinit var saveButton: View
    private lateinit var saveProgress: View
    private lateinit var shareButton: View
    private lateinit var shareProgress: View

    private var url: String = ""
    private var hasImage = false
    private var saving = false
    private var sharing = false
    private var closing = false

    /** Android 10 以下写公共相册目录需要存储权限 */
    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) performSave() else toast(R.string.image_save_failed)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }
        setContentView(R.layout.activity_image_preview)
        bindViews()
        setupWindow()
        setupInsets()
        setupActions()
        loadImage()
    }

    private fun bindViews() {
        root = findViewById(R.id.preview_root)
        image = findViewById(R.id.preview_image)
        topBar = findViewById(R.id.preview_top_bar)
        loading = findViewById(R.id.preview_loading)
        errorGroup = findViewById(R.id.preview_error)
        saveButton = findViewById(R.id.preview_download)
        saveProgress = findViewById(R.id.preview_save_progress)
        shareButton = findViewById(R.id.preview_share)
        shareProgress = findViewById(R.id.preview_share_progress)
    }

    // -------------------- 窗口 / 系统栏 --------------------

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 窗口底色固定纯黑：查看器首帧、退场淡出都只会有黑色，不会闪一下页面底色
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        // 查看器是纯黑背景，系统栏必须透明且用浅色图标，否则顶部会出现一条浅色带
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 从通知栏/多任务返回后系统栏会重新出现，这里再收一次
        if (hasFocus) hideSystemBars()
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topBar.setPadding(dp(16) + bars.left, dp(12) + bars.top, dp(16) + bars.right, dp(24))
            insets
        }
    }

    // -------------------- 交互 --------------------

    private fun setupActions() {
        findViewById<View>(R.id.preview_close).apply {
            pressFeedback()
            setOnClickListener { closeWithFade() }
        }
        findViewById<View>(R.id.preview_retry).apply {
            pressFeedback()
            setOnClickListener { loadImage() }
        }
        saveButton.apply {
            pressFeedback()
            setOnClickListener { saveImage() }
        }
        shareButton.apply {
            pressFeedback()
            setOnClickListener { shareImage() }
        }

        // 轻触图片直接退出；不做拖动跟手关闭，工具条常驻
        image.dragToDismissEnabled = false
        image.onSingleTap = { closeWithFade() }

        onBackPressedDispatcher.addCallback(this) { closeWithFade() }
    }

    /** 按下轻微缩放，弥补全局关闭了点击涟漪后的「无反馈」感 */
    private fun View.pressFeedback() {
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
    }

    // -------------------- 加载 --------------------

    private fun loadImage() {
        loading.visibility = View.VISIBLE
        loading.alpha = 1f
        errorGroup.visibility = View.GONE
        hasImage = false
        refreshActionState()

        val dm = resources.displayMetrics
        // 解码尺寸留出 2 倍放大余量：既能看清细节，又不会因超大图 OOM
        val box = (maxOf(dm.widthPixels, dm.heightPixels) * 2).coerceIn(1600, 2560)
        Glide.with(this)
            .asBitmap()
            .load(url)
            .override(box, box)
            // AT_MOST：按短边降采样，避免竖长图为了填满解码框而整张原图解码（超大图会 OOM）
            .downsample(DownsampleStrategy.AT_MOST)
            .listener(object : RequestListener<Bitmap> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Bitmap>,
                    isFirstResource: Boolean
                ): Boolean {
                    loading.visibility = View.GONE
                    errorGroup.visibility = View.VISIBLE
                    errorGroup.alpha = 1f
                    return false
                }

                override fun onResourceReady(
                    resource: Bitmap,
                    model: Any,
                    target: Target<Bitmap>,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    loading.visibility = View.GONE
                    hasImage = true
                    refreshActionState()
                    return false
                }
            })
            .into(image)
    }

    /** 无图时操作按钮半透明不可用；下载中按钮让位给进度圈 */
    private fun refreshActionState() {
        saveButton.alpha = when {
            saving -> 0.25f
            hasImage -> 1f
            else -> 0.35f
        }
        shareButton.alpha = when {
            sharing -> 0.25f
            hasImage -> 1f
            else -> 0.35f
        }
        saveProgress.visibility = if (saving) View.VISIBLE else View.GONE
        shareProgress.visibility = if (sharing) View.VISIBLE else View.GONE
    }

    // -------------------- 保存 / 分享 --------------------

    private fun saveImage() {
        if (!hasImage || saving || isFinishing) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        performSave()
    }

    private fun performSave() {
        if (!hasImage || saving || isFinishing) return
        saving = true
        refreshActionState()
        ImageSaver.saveFromUrl(this, url, album = "CCW") { success ->
            if (isFinishing || isDestroyed) return@saveFromUrl
            saving = false
            refreshActionState()
            toast(if (success) R.string.image_saved else R.string.image_save_failed)
        }
    }

    private fun shareImage() {
        if (!hasImage || sharing || isFinishing) return
        sharing = true
        refreshActionState()
        ImageSaver.downloadToCache(this, url) { file, mime ->
            if (isFinishing || isDestroyed) return@downloadToCache
            sharing = false
            refreshActionState()
            if (file == null) {
                toast(R.string.image_share_failed)
                return@downloadToCache
            }
            sendImage(file, mime)
        }
    }

    private fun sendImage(file: File, mime: String) {
        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (e: Exception) {
            null
        }
        if (uri == null) {
            toast(R.string.image_share_failed)
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime.substringBefore(';')
            putExtra(Intent.EXTRA_STREAM, uri)
            // 部分接收方只读取 clipData 里的 URI，两处都带上更稳
            clipData = ClipData.newUri(contentResolver, "image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.share)))
        } catch (e: Exception) {
            toast(R.string.image_share_failed)
        }
    }

    // -------------------- 关闭 --------------------

    /** 关闭按钮 / 返回键：图片轻微缩小淡出后再退场，避免硬切 */
    private fun closeWithFade() {
        if (closing || isFinishing) return
        closing = true
        image.animate()
            .alpha(0f)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .setDuration(140)
            .withEndAction { close() }
            .start()
        topBar.animate().alpha(0f).setDuration(110).start()
    }

    private fun close() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, R.anim.anim_fade_out)
    }

    // -------------------- 工具 --------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_URL = "imageUrl"
    }
}
