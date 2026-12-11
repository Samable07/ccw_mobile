package com.samable.ccw_mobile.ui.customkeys

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityCustomKeyEditorBinding
import com.samable.ccw_mobile.modeck.custom.CustomKeyDirection
import com.samable.ccw_mobile.modeck.custom.CustomKeyItem
import com.samable.ccw_mobile.modeck.custom.CustomKeyLayout
import com.samable.ccw_mobile.modeck.custom.CustomKeyCatalog
import com.samable.ccw_mobile.modeck.custom.CustomKeyStore
import com.samable.ccw_mobile.modeck.custom.SHAPE_CIRCLE
import com.samable.ccw_mobile.modeck.custom.SHAPE_ROUND_RECT
import com.samable.ccw_mobile.modeck.custom.directionKeys
import com.samable.ccw_mobile.modeck.ui.CustomKeyView
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.widget.AppDialog
import com.samable.ccw_mobile.ui.widget.BottomSheetChooser
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.roundToInt

/**
 * 自定义按键编辑页（横屏、沉浸式，坐标系与试玩页一致）。
 * 画布上的按键可拖动、右下角手柄缩放、右上角手柄删除；选中后底部面板编辑
 * 键位 / 形状 / 文字 / 颜色 / 透明度。「试玩」在画布上原地体验手感（不派发键位）。
 * 改动即时写回内存中的 [layout]，点「保存」才落盘；有未保存改动时离开会二次确认。
 */
class CustomKeyEditorActivity : BaseActivity() {

    // 沉浸式画布，insets 由本页自行处理（与试玩页同款）
    override val insetTopByBase = false

    private lateinit var binding: ActivityCustomKeyEditorBinding
    private lateinit var layout: CustomKeyLayout
    private var dirty = false
    private var testing = false

    /** 正在补藏系统栏，避免 insets 回调重入 */
    private var hidingBars = false

    /** 最近一次补藏系统栏的时间（去抖用，见 [keepSystemBarsHidden]） */
    private var lastHideAt = 0L

    /** 可选的主体颜色（#RRGGBB）：深灰 / 白 / 红 / 蓝 / 绿 / 黄 */
    private val palette = listOf("#1C2733", "#FFFFFF", "#E11D48", "#2E7BFF", "#22C55E", "#F59E0B")

    companion object {
        private const val EXTRA_OID = "oid"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_COVER = "cover"

        /** 补藏系统栏的最小间隔：手势临时呼出时不与系统动画互抢，避免闪烁 */
        private const val HIDE_DEBOUNCE_MS = 350L

        fun intent(context: Context, oid: String, title: String, cover: String): Intent =
            Intent(context, CustomKeyEditorActivity::class.java)
                .putExtra(EXTRA_OID, oid)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_COVER, cover)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val oid = intent.getStringExtra(EXTRA_OID).orEmpty()
        if (oid.isBlank()) {
            finish()
            return
        }
        binding = ActivityCustomKeyEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val cover = intent.getStringExtra(EXTRA_COVER).orEmpty()
        layout = CustomKeyStore.get(this, oid)
            // 入口带来的标题/封面可能比已存方案新（作品改名/换封面）
            ?.let { it.copy(workTitle = title.ifBlank { it.workTitle }, workCover = cover.ifBlank { it.workCover }) }
            ?: CustomKeyLayout(workOid = oid, workTitle = title, workCover = cover)

        enterImmersiveMode()

        binding.tvTitle.text = layout.workTitle.ifBlank { getString(R.string.custom_keys_title) }
        binding.btnBack.setOnClickListener { leave() }
        binding.btnAddJoystick.setOnClickListener { addKey(isJoystick = true) }
        binding.btnAddButton.setOnClickListener { addKey(isJoystick = false) }
        binding.btnTest.setOnClickListener { toggleTesting() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnMore.setOnClickListener { showMore() }
        binding.btnCopy.setOnClickListener {
            // 复制当前按键：同属性错位放在旁边并选中
            binding.customOverlay.selectedItem()?.let { original ->
                val copy = original.copy(
                    id = CustomKeyStore.newId(),
                    cx = (original.cx + 0.08f).coerceAtMost(0.92f),
                    cy = (original.cy + 0.08f).coerceAtMost(0.92f),
                )
                binding.customOverlay.addItem(copy)
                dirty = true
            }
        }
        setupPanel()

        binding.customOverlay.onSelectionChanged = {
            refreshHint()
            refreshPanel()
        }
        binding.customOverlay.listener = object : CustomKeyView.Listener {
            override fun onItemChanged(item: CustomKeyItem) { dirty = true }
            override fun onItemDelete(item: CustomKeyItem) { dirty = true }
        }
        binding.customOverlay.editMode = true
        binding.customOverlay.setItems(layout.items)
        refreshHint()

        onBackPressedDispatcher.addCallback(this) { leave() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 从弹窗/输入法返回后系统栏可能重新出现，拿到焦点再藏一次
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        // 从后台回来、弹窗关闭后系统栏可能被系统重新显示，回到前台立刻再藏一次
        hideSystemBars()
    }

    // ===================== 工具栏 =====================

    private fun addKey(isJoystick: Boolean) {
        val count = binding.customOverlay.items.size
        // 新按键落在左右拇指区，按已有数量轻微错开避免叠在一起
        val (cx, cy) = if (isJoystick) {
            0.2f to (0.68f + (count % 2) * 0.1f)
        } else {
            0.8f to (0.55f + (count % 3) * 0.12f)
        }
        val fresh = if (isJoystick) CustomKeyStore.defaultJoystick() else CustomKeyStore.defaultButton()
        binding.customOverlay.addItem(fresh.copy(cx = cx, cy = cy).normalizedShape())
        dirty = true
    }

    private fun toggleTesting() {
        testing = !testing
        binding.customOverlay.select(null)
        binding.customOverlay.editMode = !testing
        binding.btnAddJoystick.visibility = if (testing) View.GONE else View.VISIBLE
        binding.btnAddButton.visibility = if (testing) View.GONE else View.VISIBLE
        binding.btnTest.text = getString(if (testing) R.string.custom_key_edit else R.string.custom_key_test)
        binding.btnSave.visibility = if (testing) View.GONE else View.VISIBLE
        binding.btnMore.visibility = if (testing) View.GONE else View.VISIBLE
        refreshHint()
        refreshPanel()
    }

    private fun save() {
        CustomKeyStore.save(this, layout.copy(items = binding.customOverlay.items))
        dirty = false
        Toast.makeText(this, R.string.custom_key_saved, Toast.LENGTH_SHORT).show()
    }

    private fun leave() {
        if (!dirty) {
            finish()
            return
        }
        AppDialog.Builder(this)
            .title(R.string.personal_info_discard_title)
            .message(R.string.personal_info_discard_message)
            .negative(R.string.cancel)
            .positive(R.string.personal_info_discard_confirm) { finish() }
            .immersive()
            .show()
    }

    private fun refreshHint() {
        binding.tvHint.visibility = if (binding.customOverlay.items.isEmpty() && !testing) View.VISIBLE else View.GONE
    }

    // ===================== 布局复制 / 导入 =====================

    private fun showMore() {
        BottomSheetChooser.show(
            this, getString(R.string.custom_keys_title),
            listOf(
                getString(R.string.custom_key_layout_copy),
                getString(R.string.custom_key_layout_import),
            ),
            -1,
            immersive = true,
        ) { which ->
            if (which == 0) copyLayoutToClipboard() else importLayoutFromClipboard()
        }
    }

    /** 把画布上的全部按键序列化成 JSON 放进剪贴板，可在别的作品（或发给朋友）里导入 */
    private fun copyLayoutToClipboard() {
        val items = binding.customOverlay.items
        if (items.isEmpty()) {
            Toast.makeText(this, R.string.custom_key_export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(
            android.content.ClipData.newPlainText("custom_keys", CustomKeyStore.exportJson(items))
        )
        Toast.makeText(this, R.string.custom_key_layout_copied, Toast.LENGTH_SHORT).show()
    }

    /** 从剪贴板读取布局 JSON；有按键时先确认再替换当前画布 */
    private fun importLayoutFromClipboard() {
        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        val items = text?.let { CustomKeyStore.importItems(it) }
        if (items == null) {
            Toast.makeText(this, R.string.custom_key_import_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        val apply = {
            binding.customOverlay.setItems(items)
            dirty = true
            refreshHint()
            refreshPanel()
            Toast.makeText(this, R.string.custom_key_imported, Toast.LENGTH_SHORT).show()
        }
        AppDialog.Builder(this)
            .title(R.string.custom_key_import_title)
            .message(getString(R.string.custom_key_import_message, items.size))
            .negative(R.string.cancel)
            .positive(R.string.custom_key_import_confirm) { apply() }
            .immersive()
            .show()
    }

    // ===================== 属性面板 =====================

    private fun setupPanel() {
        binding.btnKeys.setOnClickListener { showKeyEditor() }
        binding.btnShape.setOnClickListener { showShapeChooser() }
        binding.btnDelete.setOnClickListener {
            binding.customOverlay.selectedItem()?.let { binding.customOverlay.removeItem(it.id) }
        }
        binding.etLabel.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                val item = binding.customOverlay.selectedItem() ?: return
                if (item.label == text) return
                updateItem { it.copy(label = text) }
            }
        })
        // 面板是横向滚动的：按下滑块时拦住外层滚动，否则横向拖动会被滚走、滑块不动
        binding.seekOpacity.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                binding.propertyScroll.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        binding.seekOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                updateItem { it.copy(opacity = progress.coerceAtLeast(15) / 100f) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun refreshPanel() {
        val item = binding.customOverlay.selectedItem()
        binding.propertyPanel.visibility = if (item != null && !testing) View.VISIBLE else View.GONE
        if (item == null) return
        binding.tvKeysValue.text = keysSummary(item)
        // 已映射键位时用强调色描边提示，一眼能看出这个按键是不是空的
        binding.btnKeys.setBackgroundResource(
            if (hasBoundKeys(item)) R.drawable.bg_ck_tile_active else R.drawable.bg_ck_tile
        )
        binding.tvShapeValue.text = getString(
            if (item.shape == SHAPE_ROUND_RECT) R.string.custom_key_shape_round_rect else R.string.custom_key_shape_circle
        )
        // 正在输入时不回写，否则光标会跳到开头
        if (binding.etLabel.text.toString() != item.label) binding.etLabel.setText(item.label)
        val opacity = (item.opacity * 100f).roundToInt().coerceAtLeast(15)
        binding.seekOpacity.progress = opacity
        binding.tvOpacityValue.text = "$opacity%"
        renderSwatches(item)
    }

    /** 该按键是否已经绑定了键位（摇杆看四个方向里是否有任意一组） */
    private fun hasBoundKeys(item: CustomKeyItem): Boolean =
        if (item.isJoystick) {
            CustomKeyDirection.entries.any { item.directionKeys(it).isNotEmpty() }
        } else {
            item.keys.isNotEmpty()
        }

    /** 面板上「键位」按钮的文字：按钮列出全部键；摇杆按 ↑ ↓ ← → 四组列出 */
    private fun keysSummary(item: CustomKeyItem): String {
        fun names(keys: List<String>): String =
            keys.joinToString("·") { CustomKeyCatalog.label(this, it) }.ifEmpty { getString(R.string.custom_key_keys_none) }
        return if (item.isJoystick) {
            CustomKeyDirection.entries.joinToString("  ") { "${directionSymbol(it)} ${names(item.directionKeys(it))}" }
        } else {
            names(item.keys)
        }
    }

    private fun directionSymbol(dir: CustomKeyDirection): String = when (dir) {
        CustomKeyDirection.UP -> "↑"
        CustomKeyDirection.DOWN -> "↓"
        CustomKeyDirection.LEFT -> "←"
        CustomKeyDirection.RIGHT -> "→"
    }

    private fun updateItem(change: (CustomKeyItem) -> CustomKeyItem) {
        val current = binding.customOverlay.selectedItem() ?: return
        val next = change(current)
        if (next == current) return
        binding.customOverlay.replaceItem(next)
        dirty = true
        refreshPanel()
    }

    // ---- 键位 ----

    private fun showKeyEditor() {
        val item = binding.customOverlay.selectedItem() ?: return
        if (!item.isJoystick) {
            KeyPickerDialog.show(this, getString(R.string.custom_key_keys_button), item.keys, immersive = true) { keys ->
                updateItem { it.copy(keys = keys) }
            }
            return
        }
        // 摇杆：先选方向，再选该方向的键位
        val dirs = CustomKeyDirection.entries
        BottomSheetChooser.show(
            this, getString(R.string.custom_key_pick_direction),
            dirs.map { dir ->
                val keys = item.directionKeys(dir)
                "${directionSymbol(dir)}  " + keys.joinToString("·") { CustomKeyCatalog.label(this, it) }
                    .ifEmpty { getString(R.string.custom_key_keys_none) }
            },
            -1,
            immersive = true,
        ) { which ->
            val dir = dirs[which]
            KeyPickerDialog.show(
                this, getString(R.string.custom_key_keys_direction, directionSymbol(dir)),
                binding.customOverlay.selectedItem()?.directionKeys(dir) ?: item.directionKeys(dir),
                immersive = true,
            ) { keys -> updateItem { dir.applyKeys(it, keys) } }
        }
    }

    private fun CustomKeyDirection.applyKeys(item: CustomKeyItem, keys: List<String>): CustomKeyItem = when (this) {
        CustomKeyDirection.UP -> item.copy(up = keys)
        CustomKeyDirection.DOWN -> item.copy(down = keys)
        CustomKeyDirection.LEFT -> item.copy(left = keys)
        CustomKeyDirection.RIGHT -> item.copy(right = keys)
    }

    // ---- 形状 ----

    private fun showShapeChooser() {
        BottomSheetChooser.show(
            this, getString(R.string.custom_key_shape),
            listOf(getString(R.string.custom_key_shape_circle), getString(R.string.custom_key_shape_round_rect)),
            -1,
            immersive = true,
        ) { which ->
            val shape = if (which == 0) SHAPE_CIRCLE else SHAPE_ROUND_RECT
            updateItem { it.copy(shape = shape).normalizedShape() }
        }
    }

    // ---- 颜色 ----

    private fun renderSwatches(item: CustomKeyItem) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val row = binding.colorRow
        row.removeAllViews()
        palette.forEach { hex ->
            val on = hex.equals(item.color, ignoreCase = true)
            val swatch = android.view.View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(android.graphics.Color.parseColor(hex))
                    // 选中：强调色描边；未选中：细浅描边让白色色块在浅色面板上也可见
                    setStroke(dp(if (on) 2 else 1), if (on) ThemeManager.accentColor(context) else ContextCompat.getColor(context, R.color.divider))
                }
                contentDescription = hex
                setOnClickListener { updateItem { it.copy(color = hex) } }
            }
            row.addView(swatch, android.widget.LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(5) })
        }
    }

    // ===================== 沉浸式 =====================

    /** 与试玩页同款：隐藏状态栏/导航栏，内容延伸进刘海区，保证两页坐标系一致 */
    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
        keepSystemBarsHidden()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * 兜底：系统栏一旦被系统重新显示（弹窗出现、输入法收起、手势边缘临时呼出），
     * 立刻再藏一次，让本页任何操作都看不到状态栏/导航条。
     * 输入法弹出期间系统会强制保留导航条，这时不抢（抢也无效，还会和输入法动画打架）。
     */
    private fun keepSystemBarsHidden() {
        val content = findViewById<ViewGroup>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content, object : androidx.core.view.OnApplyWindowInsetsListener {
            override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val barsVisible = bars.left > 0 || bars.top > 0 || bars.right > 0 || bars.bottom > 0
                val now = android.os.SystemClock.uptimeMillis()
                if (barsVisible && ime.bottom == 0 && !hidingBars && now - lastHideAt >= HIDE_DEBOUNCE_MS) {
                    hidingBars = true
                    lastHideAt = now
                    v.post {
                        hideSystemBars()
                        hidingBars = false
                    }
                }
                return insets
            }
        })
    }
}
