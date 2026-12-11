package com.samable.ccw_mobile.modeck.custom

/** 键型：按钮 / 摇杆 */
const val ITEM_BUTTON = "button"
const val ITEM_JOYSTICK = "joystick"

/** 形状：圆形 / 圆角矩形 */
const val SHAPE_CIRCLE = "circle"
const val SHAPE_ROUND_RECT = "roundRect"

/**
 * 单个按键组件。位置与尺寸都是比例值（不随分辨率变化）：
 * cx/cy 为中心点相对覆盖层宽/高的比例；w/h 相对覆盖层短边的比例。
 * 键名为 Scratch 键名（与 InputDispatcher.dispatchKey / postKeyboard 同一码空间），
 * 鼠标左键用 [com.samable.ccw_mobile.modeck.model.KEY_MOUSE_LEFT]。
 * 由 Gson 反序列化，字段都可能缺省/非法，读取后须经 [sanitize]。
 */
data class CustomKeyItem(
    val id: String = "",
    val type: String = ITEM_BUTTON,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val w: Float = 0.16f,
    val h: Float = 0.16f,
    val shape: String = SHAPE_CIRCLE,
    /** 中间显示的文字（字母/数字/任意短文本），为空则不显示 */
    val label: String = "",
    /** 主体颜色，#RRGGBB */
    val color: String = "#1C2733",
    /** 整体不透明度 0~1 */
    val opacity: Float = 0.45f,
    /** 按钮映射的键位（可多个，同时按下） */
    val keys: List<String> = emptyList(),
    /** 摇杆四方向各自映射的键位 */
    val up: List<String> = emptyList(),
    val down: List<String> = emptyList(),
    val left: List<String> = emptyList(),
    val right: List<String> = emptyList(),
) {
    val isJoystick: Boolean get() = type == ITEM_JOYSTICK

    /** 摇杆恒为正方形；圆形强制等宽高 */
    fun normalizedShape(): CustomKeyItem = when {
        isJoystick -> copy(h = w)
        shape == SHAPE_CIRCLE -> copy(h = w)
        else -> this
    }
}

/** 某作品的一套自定义按键方案 */
data class CustomKeyLayout(
    val version: Int = 1,
    val workOid: String = "",
    val workTitle: String = "",
    val workCover: String = "",
    /** 关闭后试玩页不再使用该方案 */
    val enabled: Boolean = true,
    val updatedAt: Long = 0L,
    val items: List<CustomKeyItem> = emptyList(),
) {
    /** 试玩页是否应启用该方案 */
    val isActive: Boolean get() = enabled && items.isNotEmpty()
}

/**
 * 摇杆方向 → 键位列表。试玩页与编辑页共用，避免两边各写一份 when。
 */
fun CustomKeyItem.directionKeys(direction: CustomKeyDirection): List<String> = when (direction) {
    CustomKeyDirection.UP -> up
    CustomKeyDirection.DOWN -> down
    CustomKeyDirection.LEFT -> left
    CustomKeyDirection.RIGHT -> right
}

enum class CustomKeyDirection { UP, DOWN, LEFT, RIGHT }
