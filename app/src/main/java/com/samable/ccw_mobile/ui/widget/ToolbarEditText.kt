package com.samable.ccw_mobile.ui.widget

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.R
import androidx.appcompat.widget.AppCompatEditText

/**
 * 会通知「光标/选区变了」的输入框。
 *
 * 系统 EditText 没有选区变化的回调（`setOnSelectionChangedListener` 在 API 24 以上仍是隐藏接口），
 * 而格式工具栏需要跟随光标实时回显当前样式，所以这里把 [onSelectionChanged] 暴露出来。
 *
 * 注意：`onSelectionChanged` 在每次文本变化后也会被调用一次（插入字符会移动光标），
 * 回调里只做「读一遍文本状态 + 刷几个按钮的 tint/背景」这种廉价操作，不要做重排。
 */
class ToolbarEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.editTextStyle,
) : AppCompatEditText(context, attrs, defStyleAttr) {

    /** 选区/光标变化回调；布局阶段也可能被触发，实现方需自行保证幂等 */
    var onSelectionChanged: (() -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelectionChanged?.invoke()
    }
}
