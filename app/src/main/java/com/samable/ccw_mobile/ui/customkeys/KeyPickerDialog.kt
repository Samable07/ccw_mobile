package com.samable.ccw_mobile.ui.customkeys

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.modeck.custom.CustomKeyCatalog
import com.samable.ccw_mobile.modeck.custom.CustomKeyDef
import com.samable.ccw_mobile.ui.widget.fillScreenFrom
import com.samable.ccw_mobile.ui.widget.hideSystemBarsInWindow
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.min

/**
 * 键位多选弹窗（编辑页横屏用）：按键摆成实体键盘的样子——
 * 数字行 + QWERTY 三行逐行错位，下面单独一行是方向键/空格/回车/Shift/鼠标左键。
 * 点选切换、可多选，确定后回传。
 *
 * 自绘居中卡片（同 AppDialog 的做法，配色全走语义色）：标题行右侧实时显示已选数量，
 * 键帽为低对比圆角块，选中后整格填充强调色并切到 text_on_accent 保证两种模式下都可读。
 */
object KeyPickerDialog {

    /** 字母/数字行固定 10 列（与实体键盘一致），不足 10 个的行整体居中 */
    private const val KEY_COLUMNS = 10

    fun show(
        context: Context,
        title: CharSequence,
        current: List<String>,
        immersive: Boolean = false,
        onDone: (List<String>) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val chosen = current.filter { CustomKeyCatalog.isKnown(it) }.toMutableSet()
        val accent = ThemeManager.accentColor(context)
        val onAccent = ContextCompat.getColor(context, R.color.text_on_accent)
        val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
        val cellOff = ContextCompat.getColor(context, R.color.dialog_btn_secondary)

        val dialog = Dialog(context)
        val cells = mutableListOf<Pair<TextView, String>>()

        // ---- 标题行：标题 + 已选数量 ----
        val countView = TextView(context).apply {
            includeFontPadding = false
            setTextColor(textSecondary)
            textSize = 11f
        }

        fun refreshCells() {
            cells.forEach { (view, key) ->
                val on = key in chosen
                view.background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(if (on) accent else cellOff)
                }
                view.setTextColor(if (on) onAccent else textPrimary)
            }
            countView.text = context.getString(R.string.custom_key_selected_count, chosen.size)
        }

        // ---- 键帽 ----
        val keyGap = dp(5)
        val rowHeight = dp(30)

        fun keyCell(def: CustomKeyDef, cellWidth: Int, height: Int, marginStart: Int): TextView {
            val label = def.label(context)
            // 按标签实际占宽自动缩字号：中日韩字符约 1em，拉丁字符约 0.62em
            val units = label.count { it.code > 0x2E80 } +
                label.count { it.code <= 0x2E80 } * 0.62f
            val fitSp = (cellWidth / density) * 0.92f / units.coerceAtLeast(1f)
            return TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textSize = fitSp.coerceIn(8.5f, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setOnClickListener {
                    if (!chosen.remove(def.key)) chosen.add(def.key)
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    refreshCells()
                }
                layoutParams = LinearLayout.LayoutParams(cellWidth, height).apply {
                    this.marginStart = marginStart
                }
            }.also { cells.add(it to def.key) }
        }

        // ---- 卡片 ----
        val cardWidth = min(context.resources.displayMetrics.widthPixels - dp(40), dp(560))
        val contentWidth = cardWidth - dp(40)
        val cellWidth = (contentWidth - keyGap * (KEY_COLUMNS - 1)) / KEY_COLUMNS
        val specials = CustomKeyCatalog.specials()
        val specialWidth = (contentWidth - keyGap * (specials.size - 1)) / specials.size

        fun matchParentWrap(top: Int) = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }

        /** 一行键帽：横向排列，宽度不足一屏时整行居中，形成键盘逐行错位的样子 */
        fun keyRow(defs: List<CustomKeyDef>, cellW: Int, height: Int): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                defs.forEachIndexed { index, def ->
                    addView(keyCell(def, cellW, height, if (index == 0) 0 else keyGap))
                }
            }

        val keyboard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            CustomKeyCatalog.qwertyRows().forEachIndexed { index, row ->
                addView(
                    keyRow(row, cellWidth, rowHeight),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, rowHeight
                    ).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = if (index == 0) 0 else dp(4)
                    },
                )
            }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_card)
            isClickable = true
            setPadding(dp(20), dp(16), dp(20), dp(14))
        }
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = title
                includeFontPadding = false
                setTextColor(textPrimary)
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(countView)
        })
        card.addView(keyboard, matchParentWrap(12))
        // 特殊键单独一行，与字母区拉开一点距离
        card.addView(
            keyRow(specials, specialWidth, dp(32)),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            },
        )
        // 键帽全部就位后再统一套一次选中态（含特殊键）
        refreshCells()
        card.addView(TextView(context).apply {
            text = context.getString(R.string.custom_key_pick_hint)
            gravity = Gravity.CENTER
            setTextColor(textSecondary)
            textSize = 11f
        }, matchParentWrap(8))

        fun button(text: CharSequence, bg: Int, color: Int, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            gravity = Gravity.CENTER
            includeFontPadding = false
            setBackgroundResource(bg)
            setTextColor(color)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { onClick() }
        }
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                button(context.getString(R.string.cancel), R.drawable.bg_dialog_btn_secondary, textPrimary) {
                    dialog.dismiss()
                },
                LinearLayout.LayoutParams(0, dp(44), 1f),
            )
            addView(
                button(context.getString(R.string.dialog_ok), R.drawable.bg_dialog_btn_primary, ContextCompat.getColor(context, R.color.dialog_btn_primary_text)) {
                    dialog.dismiss()
                    onDone(chosen.toList())
                },
                LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(10) },
            )
        }, matchParentWrap(14))

        val scrim = FrameLayout(context).apply {
            setBackgroundResource(R.color.dialog_scrim)
            setOnClickListener { dialog.dismiss() }
            addView(
                card,
                FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
            )
        }

        dialog.setContentView(scrim)
        dialog.window?.apply {
            // 全屏透明窗口，遮罩与进出场动画由自绘视图驱动（同 AppDialog）
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(0)
            // 同 BottomSheetChooser：窗口默认避开系统栏，遮罩会在导航条上方断掉、露出背后的页面
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        // 遮罩盖住导航条区域后，导航栏图标按日夜模式取反，避免在遮罩上看不清
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        dialog.window?.let { WindowCompat.getInsetsController(it, scrim).isAppearanceLightNavigationBars = !night }

        dialog.setOnCancelListener { dialog.dismiss() }
        dialog.show()
        // 同 BottomSheetChooser：MATCH_PARENT 可能只铺到导航条上沿，按像素尺寸再强制铺满一次
        dialog.window?.fillScreenFrom(context)
        // 全屏沉浸的宿主页：弹窗自己的窗口也要藏掉系统栏，否则一弹出导航条就跟着冒出来
        if (immersive) dialog.window?.hideSystemBarsInWindow(scrim)
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(160L).start()
        card.scaleX = 0.96f
        card.scaleY = 0.96f
        card.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
    }
}
