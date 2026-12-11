package com.samable.ccw_mobile.modeck.controller

import com.samable.ccw_mobile.modeck.mapping.MappingOps
import com.samable.ccw_mobile.modeck.model.Control
import com.samable.ccw_mobile.modeck.model.InputMapping

/**
 * 掌机输入控制器：多来源（ownerId）按键/摇杆状态归一。
 * 按键走键盘映射（MappingOps，Scratch 键名）；摇杆只走扩展摇杆通道，
 * 不合成十字键/方向键——真机摇杆也不会联动十字键，虚拟手柄保持一致。
 * 同一按键被多指按下时，只在第一个来源按下时发 down，最后一个来源抬起时发 up。
 */
class ModeckController(
    private val dispatcher: InputDispatcher,
    private var mapping: InputMapping = InputMapping.EMPTY,
) {

    interface Listener {
        fun onStateChanged(pressed: Set<Control>, sticks: Map<Control, Pair<Float, Float>>)
        fun onRelevantActivity(control: Control, key: String)
        fun onVibrationRequest(durationMs: Long)
        fun onLightColorRequest(color: String)
    }

    private val listeners = mutableListOf<Listener>()
    private val pressed = mutableMapOf<Control, MutableSet<String>>()
    private val stickVectors = mutableMapOf<Control, MutableMap<String, Pair<Float, Float>>>()

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    fun setMapping(m: InputMapping) { mapping = MappingOps.normalize(m) }

    // ---------- 按钮 ----------

    fun pressButton(control: Control, ownerId: String) {
        val owners = pressed.getOrPut(control) { mutableSetOf() }
        val wasEmpty = owners.isEmpty()
        owners.add(ownerId)
        if (wasEmpty) {
            val key = MappingOps.keyOf(mapping, control)
            if (key != null) {
                dispatcher.dispatchKey(key, down = true)
                listeners.forEach { it.onRelevantActivity(control, key) }
            }
            // 虚拟手柄通道：扩展的 buttonPressed/whenButton 积木读 fake gamepad 的 buttons
            dispatcher.dispatchButton(control.id, down = true)
        }
        notifyState()
    }

    fun releaseButton(control: Control, ownerId: String) {
        val owners = pressed[control] ?: return
        if (owners.remove(ownerId) && owners.isEmpty()) {
            val key = MappingOps.keyOf(mapping, control)
            if (key != null) dispatcher.dispatchKey(key, down = false)
            dispatcher.dispatchButton(control.id, down = false)
            pressed.remove(control)
        }
        notifyState()
    }

    /** 释放某来源的全部按键/摇杆（手指抬起、页面失焦时调用） */
    fun releaseOwner(ownerId: String) {
        pressed.keys.toList().forEach { releaseButton(it, ownerId) }
        stickVectors.keys.toList().forEach { releaseStick(it, ownerId) }
    }

    fun releaseAll() {
        // 逐个补发抬起，避免聚合释放让作品漏收 up 事件
        pressed.keys.toList().forEach { control ->
            MappingOps.keyOf(mapping, control)?.let { dispatcher.dispatchKey(it, down = false) }
            dispatcher.dispatchButton(control.id, down = false)
        }
        pressed.clear()
        stickVectors.clear()
        dispatcher.releaseAll()
        notifyState()
    }

    // ---------- 摇杆 ----------

    fun moveStick(stick: Control, ownerId: String, x: Float, y: Float) {
        val map = stickVectors.getOrPut(stick) { mutableMapOf() }
        map[ownerId] = x to y
        val (ax, ay) = map.values.first()
        dispatcher.dispatchStick(stick, ax, ay)
        notifyState()
    }

    fun releaseStick(stick: Control, ownerId: String) {
        val map = stickVectors[stick] ?: return
        map.remove(ownerId)
        // 先清空条目再发事件/回调，保证 notifyState 看不到空集合（历史崩溃点）
        if (map.isEmpty()) {
            stickVectors.remove(stick)
            dispatcher.dispatchStick(stick, 0f, 0f)
        } else {
            val (ax, ay) = map.values.first()
            dispatcher.dispatchStick(stick, ax, ay)
        }
        notifyState()
    }

    // ---------- 体感（仅保留通道） ----------

    fun updateMotion(roll: Float, pitch: Float, yaw: Float) {
        dispatcher.dispatchMotion(roll, pitch, yaw)
    }

    // ---------- WebView → Native 回调 ----------

    fun requestVibration(durationMs: Long) {
        listeners.forEach { it.onVibrationRequest(durationMs) }
    }

    fun requestLightColor(color: String) {
        listeners.forEach { it.onLightColorRequest(color) }
    }

    private fun notifyState() {
        val p = pressed.filter { it.value.isNotEmpty() }.keys.toSet()
        // 防御空集合：任何时刻 stickVectors 里都不该有空 map，但失效即崩，这里过滤兜底
        val s = stickVectors.filterValues { it.isNotEmpty() }
            .mapValues { entry -> entry.value.values.first() }
        listeners.forEach { it.onStateChanged(p, s) }
    }
}
