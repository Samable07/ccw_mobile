package com.samable.ccw_mobile.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.samable.ccw_mobile.R

/**
 * 长按复制评论文本：把内容全文写入系统剪贴板并给出轻提示。
 */
object TextCopyHelper {
    fun copyComment(context: Context, content: CharSequence?): Boolean {
        val text = content?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return false
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("comment", text))
        Toast.makeText(context, R.string.comment_copied, Toast.LENGTH_SHORT).show()
        return true
    }
}
