package com.samable.ccw_mobile.modeck.custom

/**
 * 键位派发出口。试玩页接 InputDispatcher.dispatchKey，编辑页试玩接空实现。
 * @param key Scratch 键名（或 KEY_MOUSE_LEFT）
 */
fun interface CustomKeySink {
    fun dispatch(key: String, down: Boolean)
}

/**
 * 自定义按键的按下状态归一：同一键被多个按键/方向（或多指）按下时，
 * 只在第一个来源按下时发 down、最后一个来源抬起时发 up。
 * ownerId 形如 "{itemId}:{pointerId}"，抬起时必须成对调用。
 */
class CustomKeyInput(private val sink: CustomKeySink) {

    private val owners = HashMap<String, MutableSet<String>>()

    fun press(keys: List<String>, ownerId: String) {
        keys.forEach { press(it, ownerId) }
    }

    fun release(keys: List<String>, ownerId: String) {
        keys.forEach { release(it, ownerId) }
    }

    fun press(key: String, ownerId: String) {
        val set = owners.getOrPut(key) { mutableSetOf() }
        val wasEmpty = set.isEmpty()
        set.add(ownerId)
        if (wasEmpty) sink.dispatch(key, true)
    }

    fun release(key: String, ownerId: String) {
        val set = owners[key] ?: return
        if (set.remove(ownerId) && set.isEmpty()) {
            owners.remove(key)
            sink.dispatch(key, false)
        }
    }

    /** 某来源（一根手指 / 一个按键组件）全部抬起 */
    fun releaseOwner(ownerId: String) {
        owners.keys.toList().forEach { release(it, ownerId) }
    }

    fun releaseAll() {
        owners.keys.toList().forEach { sink.dispatch(it, false) }
        owners.clear()
    }
}
