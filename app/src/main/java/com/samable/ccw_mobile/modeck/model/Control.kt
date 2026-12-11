package com.samable.ccw_mobile.modeck.model

/** 掌机按键枚举：id 用于映射表与 JS 通道，label 用于界面展示 */
enum class Control(val id: String, val label: String) {
    A("A", "A"), B("B", "B"), X("X", "X"), Y("Y", "Y"),
    L1("L1", "L1"), R1("R1", "R1"), L2("L2", "L2"), R2("R2", "R2"),
    UP("UP", "上"), DOWN("DOWN", "下"), LEFT("LEFT", "左"), RIGHT("RIGHT", "右"),
    L3("L3", "L3"), R3("R3", "R3"),
    START("START", "Start"), SELECT("SELECT", "Select");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** 特殊 key：鼠标左键 */
const val KEY_MOUSE_LEFT = "__mouse_left__"
