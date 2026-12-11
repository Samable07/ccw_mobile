package com.samable.ccw_mobile.modeck.custom

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

/** 自定义按键页里可选的作品（标题/封面可能缺省） */
data class CustomKeyWork(
    val oid: String,
    val title: String,
    val coverUrl: String,
)

/**
 * 自定义按键方案的 JSON 存取：全部作品集中在 filesDir/custom_keys.json，
 * { "作品oid": CustomKeyLayout, ... }（个人配置，不受「清除缓存」影响）。
 * 与 PlaytimeManager 同一套落盘方式：先写临时文件再原子替换。
 */
object CustomKeyStore {

    private const val FILE_NAME = "custom_keys.json"
    private val gson = Gson()
    private val mapType = object : TypeToken<MutableMap<String, CustomKeyLayout>>() {}.type

    /** 某作品的方案；未配置返回 null */
    fun get(context: Context, oid: String): CustomKeyLayout? {
        if (oid.isBlank()) return null
        return readAll(file(context))[oid]?.let { runCatching { sanitize(it) }.getOrNull() }
    }

    /** 全部方案，按最近修改倒序 */
    fun all(context: Context): List<CustomKeyLayout> =
        readAll(file(context)).values.mapNotNull { runCatching { sanitize(it) }.getOrNull() }
            .filter { it.workOid.isNotBlank() }
            .sortedByDescending { it.updatedAt }

    fun save(context: Context, layout: CustomKeyLayout) {
        if (layout.workOid.isBlank()) return
        synchronized(this) {
            val file = file(context)
            val data = readAll(file)
            data[layout.workOid] = layout.copy(version = 1, updatedAt = System.currentTimeMillis())
            writeAll(file, data)
        }
    }

    fun remove(context: Context, oid: String) {
        if (oid.isBlank()) return
        synchronized(this) {
            val file = file(context)
            val data = readAll(file)
            if (data.remove(oid) != null) writeAll(file, data)
        }
    }

    /**
     * 新建方案的候选作品：被 Pin 的 + 玩过的（游玩时长记录里只有 oid，标题可能缺省），
     * 已有方案的排在最前（用于列表页展示），未配置的排后面（用于「添加作品」）。
     */
    fun works(context: Context): List<CustomKeyWork> {
        val out = LinkedHashMap<String, CustomKeyWork>()
        all(context).forEach { out[it.workOid] = CustomKeyWork(it.workOid, it.workTitle, it.workCover) }
        runCatching {
            com.samable.ccw_mobile.utils.PinnedWorksManager.list(context).forEach {
                out.putIfAbsent(it.oid, CustomKeyWork(it.oid, it.title, it.coverUrl))
            }
        }
        runCatching {
            com.samable.ccw_mobile.utils.PlaytimeManager.getAllByDay(context).keys.forEach { oid ->
                out.putIfAbsent(oid, CustomKeyWork(oid, "", ""))
            }
        }
        return out.values.toList()
    }

    fun newId(): String = UUID.randomUUID().toString().take(8)

    /** 导出：布局 JSON（只含按键，不带作品信息），用于复制到剪贴板 */
    fun exportJson(items: List<CustomKeyItem>): String =
        gson.toJson(CustomKeyLayout(items = items))

    /**
     * 导入：解析剪贴板里的布局 JSON，只取按键列表；id 重新生成以免与画布上的冲突。
     * 不是 JSON、结构不对或没有任何按键时返回 null。
     */
    fun importItems(text: String): List<CustomKeyItem>? {
        val layout = try {
            gson.fromJson(text.trim(), CustomKeyLayout::class.java)
        } catch (_: Exception) {
            null
        } ?: return null
        val clean = runCatching { sanitize(layout) }.getOrNull() ?: return null
        if (clean.items.isEmpty()) return null
        return clean.items.map { it.copy(id = newId()) }
    }

    fun defaultButton(): CustomKeyItem = CustomKeyItem(
        id = newId(), type = ITEM_BUTTON, label = "A", keys = listOf("a"),
    )

    /** 默认摇杆：灰色摇杆帽，四方向映射方向键 */
    fun defaultJoystick(): CustomKeyItem = CustomKeyItem(
        id = newId(), type = ITEM_JOYSTICK, w = 0.3f, h = 0.3f, color = "#4B5563",
        opacity = 0.9f,
        up = listOf("up arrow"), down = listOf("down arrow"),
        left = listOf("left arrow"), right = listOf("right arrow"),
    )

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    private fun readAll(file: File): MutableMap<String, CustomKeyLayout> = synchronized(this) {
        try {
            if (file.exists()) {
                gson.fromJson<MutableMap<String, CustomKeyLayout>>(file.readText(), mapType)
                    ?: mutableMapOf()
            } else {
                mutableMapOf()
            }
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    private fun writeAll(file: File, data: Map<String, CustomKeyLayout>) {
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(data))
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeText(gson.toJson(data))
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 兜底 JSON 里的异常字段：越界比例、未知枚举、非法键名，逐项修正后仍可使用。
     * Gson 不走构造器：缺省字段是 null / 0 而非 Kotlin 默认值，因此字符串与列表都要按可空读。
     */
    private fun sanitize(layout: CustomKeyLayout): CustomKeyLayout {
        val ids = HashSet<String>()
        val items = (layout.items as List<CustomKeyItem>?).orEmpty().mapNotNull { raw ->
            fun keys(list: List<String>?): List<String> =
                list?.filter { CustomKeyCatalog.isKnown(it) }?.distinct() ?: emptyList()
            val item = raw.copy(
                id = (raw.id as String?) ?: "",
                type = if (raw.type == ITEM_JOYSTICK) ITEM_JOYSTICK else ITEM_BUTTON,
                cx = raw.cx.safe().coerceIn(0f, 1f),
                cy = raw.cy.safe().coerceIn(0f, 1f),
                w = raw.w.safe().coerceIn(0.05f, 1f),
                h = raw.h.safe().coerceIn(0.05f, 1f),
                shape = if (raw.shape == SHAPE_ROUND_RECT) SHAPE_ROUND_RECT else SHAPE_CIRCLE,
                label = ((raw.label as String?) ?: "").take(4),
                color = (raw.color as String?)?.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#1C2733",
                opacity = raw.opacity.safe().let { if (it <= 0f) 0.45f else it.coerceAtMost(1f) },
                keys = keys(raw.keys as List<String>?),
                up = keys(raw.up as List<String>?),
                down = keys(raw.down as List<String>?),
                left = keys(raw.left as List<String>?),
                right = keys(raw.right as List<String>?),
            ).normalizedShape()
            val id = item.id.ifBlank { newId() }
            if (!ids.add(id)) null else item.copy(id = id)
        }
        return layout.copy(
            workOid = ((layout.workOid as String?) ?: "").trim(),
            workTitle = (layout.workTitle as String?) ?: "",
            workCover = (layout.workCover as String?) ?: "",
            enabled = layout.enabled,
            items = items,
        )
    }

    /** NaN/无穷回落到中位；缺省的 0 由各字段自行钳制 */
    private fun Float.safe(): Float = if (isFinite()) this else 0.5f
}
