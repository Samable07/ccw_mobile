package com.samable.ccw_mobile.modeck.model

/** 单条绑定：掌机按键 -> 键盘 key（或 KEY_MOUSE_LEFT） */
data class Binding(val control: Control, val key: String)

/** 映射表 */
data class InputMapping(val bindings: List<Binding>) {
    companion object { val EMPTY = InputMapping(emptyList()) }
}

/** 作品用到的某个 key 及使用次数 */
data class KeyReq(val key: String, val uses: Int)

/** 作品的键盘需求（由 WebView 侧分析回传，运行端可先空缺） */
data class KeyboardRequirements(
    val keys: List<KeyReq>,
    val anyKey: Boolean,
    val mousePointer: Boolean,
    val unresolvedArguments: Boolean,
)
