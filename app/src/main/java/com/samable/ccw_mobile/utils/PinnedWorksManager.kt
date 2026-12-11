package com.samable.ccw_mobile.utils

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * 被 Pin 的作品（本地收藏式置顶，仅保存在本机）。
 *
 * 详情页下拉 Pin 后写入，首页「黄历/加入时间」下方的 Pin 小栏读取并展示封面卡片；
 * 只存展示与跳转必需的最小信息（oid / 标题 / 封面 / Pin 时间）。
 */
data class PinnedWork(
    val oid: String,
    val title: String = "",
    val coverUrl: String = "",
    val pinnedAt: Long = 0L
)

/** Pin 作品存取（SharedPreferences + JSON，按 Pin 时间倒序，最新 Pin 的排最前） */
object PinnedWorksManager {

    private const val PREFS = "pinned_works"
    private const val KEY_LIST = "list"

    private val gson = Gson()
    private val listType = object : TypeToken<List<PinnedWork>>() {}.type

    /** 当前 Pin 的作品列表，最新的排最前 */
    fun list(context: Context): List<PinnedWork> {
        val raw = prefs(context).getString(KEY_LIST, null) ?: return emptyList()
        val parsed = try {
            gson.fromJson<List<PinnedWork>>(raw, listType)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        // 单条记录异常（oid 为空等）只丢弃这一条，不影响整栏展示
        return parsed.mapNotNull { work ->
            runCatching { if (work.oid.isBlank()) null else work }.getOrNull()
        }.sortedByDescending { it.pinnedAt }
    }

    fun isPinned(context: Context, oid: String): Boolean {
        if (oid.isBlank()) return false
        return list(context).any { it.oid == oid }
    }

    /** Pin 作品：已在列表中则原位更新展示信息，不重复添加 */
    fun pin(context: Context, oid: String, title: String, coverUrl: String) {
        if (oid.isBlank()) return
        val current = list(context).toMutableList()
        val now = System.currentTimeMillis()
        val index = current.indexOfFirst { it.oid == oid }
        val item = PinnedWork(oid = oid, title = title, coverUrl = coverUrl, pinnedAt = now)
        if (index >= 0) {
            // 保留原 Pin 时间，仅刷新标题/封面
            current[index] = item.copy(pinnedAt = current[index].pinnedAt)
        } else {
            current.add(0, item)
        }
        save(context, current)
    }

    /**
     * 用作品详情页拿到的最新信息刷新已 Pin 的记录（标题 / 封面）。
     *
     * Pin 动作可能发生在详情数据回来之前（此时还没有封面地址），或作品的封面后来被作者替换，
     * 这里在详情页加载完成后回写，保证首页 Pin 小栏始终能显示封面。
     */
    fun updateMeta(context: Context, oid: String, title: String, coverUrl: String) {
        if (oid.isBlank()) return
        val current = list(context).toMutableList()
        val index = current.indexOfFirst { it.oid == oid }
        if (index < 0) return
        val old = current[index]
        val newTitle = title.ifBlank { old.title }
        val newCover = coverUrl.ifBlank { old.coverUrl }
        if (newTitle == old.title && newCover == old.coverUrl) return
        current[index] = old.copy(title = newTitle, coverUrl = newCover)
        save(context, current)
    }

    /** 取消 Pin；返回是否确实移除了该作品 */    fun unpin(context: Context, oid: String): Boolean {
        val current = list(context).toMutableList()
        val removed = current.removeAll { it.oid == oid }
        if (removed) save(context, current)
        return removed
    }

    private fun save(context: Context, list: List<PinnedWork>) {
        prefs(context).edit().putString(KEY_LIST, gson.toJson(list)).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
