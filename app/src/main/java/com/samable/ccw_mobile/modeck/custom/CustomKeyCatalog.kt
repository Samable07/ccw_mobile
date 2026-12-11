package com.samable.ccw_mobile.modeck.custom

import android.content.Context
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.modeck.model.KEY_MOUSE_LEFT

/** 一个可映射的键：Scratch 键名 + 展示名（单字符键直接大写显示） */
data class CustomKeyDef(val key: String, val labelRes: Int = 0) {
    fun label(context: Context): String =
        if (labelRes != 0) context.getString(labelRes) else key.uppercase()
}

/**
 * 键位选择目录：键位选择弹窗按此列出可选键。
 * 键名必须是 Scratch 键名（InputDispatcher.dispatchKey → postKeyboard 的码空间）。
 */
object CustomKeyCatalog {

    private fun letter(key: Char) = CustomKeyDef(key.toString())

    /** 数字行按实体键盘排：1 2 3 4 5 6 7 8 9 0 */
    private val DIGITS = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { CustomKeyDef(it) }
    private val QWERTY_TOP = "qwertyuiop".map { letter(it) }
    private val QWERTY_HOME = "asdfghjkl".map { letter(it) }
    private val QWERTY_BOTTOM = "zxcvbnm".map { letter(it) }

    /** 特殊键：方向键 / 空格 / 回车 / Shift / 鼠标左键 */
    private val SPECIALS = listOf(
        CustomKeyDef("up arrow", R.string.custom_key_up_arrow),
        CustomKeyDef("down arrow", R.string.custom_key_down_arrow),
        CustomKeyDef("left arrow", R.string.custom_key_left_arrow),
        CustomKeyDef("right arrow", R.string.custom_key_right_arrow),
        CustomKeyDef("space", R.string.custom_key_space),
        CustomKeyDef("enter", R.string.custom_key_enter),
        CustomKeyDef("shift", R.string.custom_key_shift),
        CustomKeyDef(KEY_MOUSE_LEFT, R.string.custom_key_mouse_left),
    )

    /** 字母/数字键的四行（实体键盘的逐行排布），弹窗按此摆成 QWERTY 键盘 */
    fun qwertyRows(): List<List<CustomKeyDef>> = listOf(DIGITS, QWERTY_TOP, QWERTY_HOME, QWERTY_BOTTOM)

    /** 特殊键（方向键、空格、回车、Shift、鼠标左键），单独一行展示 */
    fun specials(): List<CustomKeyDef> = SPECIALS

    private val validNamed = setOf(
        "up arrow", "down arrow", "left arrow", "right arrow", "space", "enter", "shift",
        "backspace", "delete", "caps lock", "scroll lock", "control", "escape", "insert",
        "home", "end", "page up", "page down", KEY_MOUSE_LEFT,
    )

    /** 校验外部（JSON）键名：单字母/数字或已知具名键，其余丢弃 */
    fun isKnown(key: String?): Boolean {
        if (key.isNullOrBlank() || key.length > 16) return false
        if (key.length == 1) return key[0].isLetterOrDigit()
        return key in validNamed
    }

    /** 键的展示名（未收录的键原样返回） */
    fun label(context: Context, key: String): String {
        SPECIALS.firstOrNull { it.key == key }?.let { return it.label(context) }
        return when (key) {
            "backspace" -> "Backspace"
            "delete" -> "Delete"
            "caps lock" -> "CapsLock"
            "scroll lock" -> "ScrollLock"
            "control" -> "Ctrl"
            "escape" -> "Esc"
            "insert" -> "Insert"
            "home" -> "Home"
            "end" -> "End"
            "page up" -> "PgUp"
            "page down" -> "PgDn"
            else -> key.uppercase()
        }
    }
}
