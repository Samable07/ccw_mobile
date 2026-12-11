package com.samable.ccw_mobile.ui.widget

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText

/**
 * 正文编辑的撤销 / 重做栈。
 *
 * 系统 [EditText] 没有公开的撤销接口（IME 自带的那套既不可编程、也不覆盖格式化按钮的改动），
 * 所以这里自己做一份快照栈：
 *
 * - **按打字停顿合并**：连续输入只在停顿 [GROUP_DELAY_MS] 后记一次快照，
 *   撤销一次回到「这一段输入之前」，而不是一个字一个字地退，符合用户心智；
 * - **不碰文本本身**：只存纯文本 + 光标位置，撤销时整段回填，交给调用方重新渲染样式；
 * - **栈深有限**：默认 [maxDepth] 步，长文也不会吃掉太多内存；
 * - **可撤销的格式化**：加粗、标题、插入卡片这些按钮改动同样走文本变化，一并进栈。
 *
 * 用法：`attach()` 之后调用 [undo] / [redo]，状态变化通过 [onChanged] 通知调用方刷新按钮可用态。
 */
class EditHistory(
    private val edit: EditText,
    private val maxDepth: Int = 40,
) {

    private data class Snapshot(val text: String, val start: Int, val end: Int)

    private val handler = Handler(Looper.getMainLooper())

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()

    /** 最近一次「已经进栈」的状态；打字期间它保持不变，直到停顿后才推进 */
    private var committed: Snapshot? = null

    /** 回填期间屏蔽自己的 TextWatcher，避免把撤销动作又记成一次新编辑 */
    private var restoring = false

    private var started = false

    /** 撤销 / 重做 / 新增编辑时回调，调用方据此刷新按钮 */
    var onChanged: (() -> Unit)? = null

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private val commitTask = Runnable { commit() }

    /** 挂上监听并记录初始状态（新文章是空文档，编辑模式是回填后的正文） */
    fun attach() {
        if (started) return
        started = true
        committed = current()
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (restoring) return
                // 输入停顿后才推进快照；连续敲字始终只对应「一次」撤销
                handler.removeCallbacks(commitTask)
                handler.postDelayed(commitTask, GROUP_DELAY_MS)
            }
        })
    }

    /** 内容整体被替换（如详情回填）后重置历史，不给用户撤销到「空文档」的机会 */
    fun reset() {
        handler.removeCallbacks(commitTask)
        undoStack.clear()
        redoStack.clear()
        committed = current()
        onChanged?.invoke()
    }

    /** 把还没落栈的改动立即结算，保证紧接着的撤销包含刚才那一段输入 */
    fun flush() {
        handler.removeCallbacks(commitTask)
        commit()
    }

    fun undo() {
        flush()
        val previous = undoStack.removeLastOrNull() ?: return
        committed?.let { redoStack.addLast(it) }
        restore(previous)
    }

    fun redo() {
        flush()
        val next = redoStack.removeLastOrNull() ?: return
        committed?.let { undoStack.addLast(it) }
        restore(next)
    }

    fun release() {
        handler.removeCallbacks(commitTask)
    }

    // ===================== 内部 =====================

    private fun current(): Snapshot {
        val text = edit.text?.toString().orEmpty()
        val start = edit.selectionStart.coerceIn(0, text.length)
        val end = edit.selectionEnd.coerceIn(0, text.length)
        return Snapshot(text, start, end)
    }

    private fun commit() {
        if (restoring) return
        val now = current()
        val last = committed ?: run { committed = now; return }
        // 只挪了光标（没有文本变化）不算一次编辑
        if (now.text == last.text) {
            committed = now
            return
        }
        undoStack.addLast(last)
        // 超出栈深丢掉最早的一条，避免长文编辑累积占用
        while (undoStack.size > maxDepth) undoStack.removeFirst()
        redoStack.clear()
        committed = now
        onChanged?.invoke()
    }

    private fun restore(snapshot: Snapshot) {
        restoring = true
        try {
            edit.setText(snapshot.text)
            val length = edit.text?.length ?: 0
            val start = snapshot.start.coerceIn(0, length)
            val end = snapshot.end.coerceIn(0, length)
            edit.setSelection(minOf(start, end), maxOf(start, end))
        } finally {
            restoring = false
        }
        committed = current()
        onChanged?.invoke()
    }

    private companion object {
        /** 打字停顿多久算「一段」：短到不打断思路，长到能手速连打合并成一步 */
        const val GROUP_DELAY_MS = 600L
    }
}
