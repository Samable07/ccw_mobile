package com.samable.ccw_mobile.modeck.mapping

import com.samable.ccw_mobile.modeck.model.Binding
import com.samable.ccw_mobile.modeck.model.Control
import com.samable.ccw_mobile.modeck.model.InputMapping
import com.samable.ccw_mobile.modeck.model.KEY_MOUSE_LEFT
import com.samable.ccw_mobile.modeck.model.KeyboardRequirements

/** 映射纯函数层：零 Android 依赖 */
object MappingOps {

    fun normalize(raw: InputMapping?): InputMapping =
        raw?.copy(bindings = raw.bindings.distinctBy { it.control }) ?: InputMapping.EMPTY

    /** 某按钮绑定的 key */
    fun keyOf(m: InputMapping, control: Control): String? =
        m.bindings.firstOrNull { it.control == control }?.key

    /** 某 key 被哪些按钮绑定 */
    fun controlsOf(m: InputMapping, key: String): List<Control> =
        m.bindings.filter { it.key == key }.map { it.control }

    /** 添加/替换绑定 */
    fun bind(m: InputMapping, control: Control, key: String): InputMapping =
        InputMapping(m.bindings.filter { it.control != control } + Binding(control, key))

    /** 解除绑定 */
    fun unbind(m: InputMapping, control: Control): InputMapping =
        InputMapping(m.bindings.filter { it.control != control })

    /** 映射是否完整（对照作品键盘需求） */
    fun isComplete(m: InputMapping, req: KeyboardRequirements): Boolean {
        val mapped = m.bindings.map { it.key }.toSet()
        val missing = req.keys.filter { it.key != KEY_MOUSE_LEFT && it.key !in mapped }
        if (missing.isNotEmpty()) return false
        if (req.anyKey && m.bindings.none { it.key != KEY_MOUSE_LEFT }) return false
        return true
    }

    fun displayName(key: String): String = when (key) {
        KEY_MOUSE_LEFT -> "鼠标左键"
        " " -> "Space"
        "ArrowUp" -> "↑"; "ArrowDown" -> "↓"
        "ArrowLeft" -> "←"; "ArrowRight" -> "→"
        "Enter" -> "Enter"; "Backspace" -> "Backspace"
        "Shift" -> "Shift"
        else -> key.uppercase()
    }
}
