package com.samable.ccw_mobile.modeck.mapping

import com.samable.ccw_mobile.modeck.model.Binding
import com.samable.ccw_mobile.modeck.model.Control
import com.samable.ccw_mobile.modeck.model.InputMapping
import com.samable.ccw_mobile.modeck.model.KEY_MOUSE_LEFT

/**
 * 作品配置的按键映射：App 不内置任何默认键位，键盘映射唯一来源是
 * 作品内容里的 modeckInputMapping（经 vm.getGandiConfigProperty 读取，
 * CreationPlayActivity 轮询应用）；作品没配置的按键即无键盘映射（仍走虚拟手柄通道）。
 * 键名必须是 Scratch 键名（postIOData("keyboard", {key, isDown})）。
 *
 * 解析规则镜像官网 Gandi 包的官方归一化（vendor~Gandi 的 g/p/m 函数）：
 * schemaVersion 非 1 按空表处理；control 限 16 键；键名经别名表归一、未知键取
 * 首字符、不可转 DOM 键的丢弃；{mouseButton:0, key:""} 视为鼠标左键；
 * "any" 与其余鼠标绑定丢弃。
 *
 * START = 绿旗重启（Activity 特殊处理，不走键位表）；L3/R3 = 摇杆，无按键绑定。
 */
object WorkMapping {

    /** 官方别名表（u）：小写化后的原始输入 → Scratch 键名 */
    private val KEY_ALIASES = mapOf(
        " " to "space", "space" to "space", "spacebar" to "space",
        "arrowup" to "up arrow", "up" to "up arrow", "up arrow" to "up arrow",
        "arrowdown" to "down arrow", "down" to "down arrow", "down arrow" to "down arrow",
        "arrowleft" to "left arrow", "left" to "left arrow", "left arrow" to "left arrow",
        "arrowright" to "right arrow", "right" to "right arrow", "right arrow" to "right arrow",
        "return" to "enter", "enter" to "enter", "any" to "any", "any key" to "any",
        "backspace" to "backspace", "delete" to "delete", "shift" to "shift",
        "capslock" to "caps lock", "caps lock" to "caps lock",
        "scrolllock" to "scroll lock", "scroll lock" to "scroll lock",
        "ctrl" to "control", "control" to "control",
        "esc" to "escape", "escape" to "escape",
        "insert" to "insert", "home" to "home", "end" to "end",
        "pageup" to "page up", "page up" to "page up",
        "pagedown" to "page down", "page down" to "page down",
    )

    /** 官方 l 表的多字键：可转成 DOM 键派发；单字符键总是可派发 */
    private val NAMED_KEYS = setOf(
        "space", "up arrow", "down arrow", "left arrow", "right arrow",
        "enter", "backspace", "delete", "shift", "caps lock", "scroll lock",
        "control", "escape", "insert", "home", "end", "page up", "page down",
    )

    /** 官方 p()+m()：原始键名 → Scratch 键名；null = 该键不可派发 */
    private fun normalizeKey(raw: String?): String? {
        if (raw == null) return null
        if (raw == " ") return "space"
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 64) return null
        if (trimmed.any { it.code <= 31 || it.code == 127 }) return null
        val lowered = trimmed.lowercase()
        // 官方 p()：未命中别名表时取首字符（未知多字键如 "shiftkey" → "s"）
        val mapped = KEY_ALIASES[lowered] ?: lowered.take(1)
        if (mapped.isEmpty() || mapped == "any") return null
        return if (mapped.length == 1 || mapped in NAMED_KEYS) mapped else null
    }

    /** JSON 原始条目：Gson 反射填充，字段可能缺省/非法（经 Unsafe 不走构造校验） */
    private data class RawBinding(val control: Control?, val key: String?, val mouseButton: Int? = null)
    private data class RawMapping(val schemaVersion: Int? = null, val bindings: List<RawBinding>? = null)

    /**
     * 解析 evaluateJavascript 回传的作品映射。
     * JS 侧 readWorkMapping 返回 JSON.stringify(mapping)，eval 结果会被 JSON 再包一层引号，
     * 因此先按字符串解包、再反序列化；未配置（JS 回空表）与配置了解析为空表都会返回非 null，
     * 调用方据此停止轮询；只有桥接/VM 尚不可用时返回 null 继续轮询。
     */
    fun fromJsEvalResult(value: String?): InputMapping? {
        if (value.isNullOrBlank() || value == "null") { return null }
        val gson = com.google.gson.Gson()
        val inner: String? = try { gson.fromJson(value, String::class.java) } catch (e: Exception) { null }
        for (candidate in listOfNotNull(inner, value)) {
            if (candidate.isBlank()) { continue }
            fromRawConfigJson(candidate)?.let { return it }
        }
        return null
    }

    /**
     * Raw 配置 JSON → 归一化映射（官方 g() 语义）。
     * schemaVersion 非 1 或 bindings 缺失 = 空表（作品侧已定论）；
     * 不是合法 JSON 对象 = null（尚未定论，调用方继续轮询）。
     */
    fun fromRawConfigJson(candidate: String): InputMapping? {
        val gson = com.google.gson.Gson()
        val raw = try { gson.fromJson(candidate, RawMapping::class.java) } catch (e: Exception) { null }
            ?: return null
        if (raw.schemaVersion != 1) { return InputMapping.EMPTY }
        val bindings = raw.bindings ?: return InputMapping.EMPTY
        val byControl = LinkedHashMap<Control, Binding>()
        for (b in bindings) {
            val control = b.control ?: continue
            val key: String = when {
                // 鼠标左键绑定：{mouseButton:0, key:""}
                b.mouseButton == 0 && b.key == "" -> KEY_MOUSE_LEFT
                // 其余鼠标绑定（右/中键等）官方直接丢弃
                b.mouseButton != null -> continue
                else -> normalizeKey(b.key) ?: continue
            }
            byControl.putIfAbsent(control, Binding(control, key))
        }
        return InputMapping(byControl.values.toList())
    }

    /**
     * sb3 的 project.json 文本 → 映射（原生直连路径）。
     * 官方读取位置：顶层 gandi.configs['modeckInputMapping']；兜底再扫 targets[*].gandi.configs。
     * 有 gandi.configs 但未配置 = EMPTY（调用方停止轮询）；
     * 连 gandi 都没有 = null（多半是误抓的非工程文件，调用方换下一个候选 URL）；JSON 损坏 = null。
     */
    fun fromSb3ProjectJson(json: String): InputMapping? {
        val root = try { org.json.JSONObject(json) } catch (e: Exception) { return null }
        var sawGandi = false
        val configsList = mutableListOf<org.json.JSONObject>()
        root.optJSONObject("gandi")?.optJSONObject("configs")?.let { sawGandi = true; configsList.add(it) }
        val targets = root.optJSONArray("targets")
        val count = targets?.length() ?: 0
        for (i in 0 until count) {
            targets?.optJSONObject(i)?.optJSONObject("gandi")?.optJSONObject("configs")?.let {
                sawGandi = true
                configsList.add(it)
            }
        }
        if (!sawGandi) { return null }
        for (configs in configsList) {
            if (!configs.has("modeckInputMapping")) { continue }
            val config = configs.opt("modeckInputMapping") ?: return InputMapping.EMPTY
            if (config is org.json.JSONObject) {
                fromRawConfigJson(config.toString())?.let { return it }
            }
        }
        return InputMapping.EMPTY
    }
}
