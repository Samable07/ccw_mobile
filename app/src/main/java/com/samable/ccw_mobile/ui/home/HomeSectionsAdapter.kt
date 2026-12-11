package com.samable.ccw_mobile.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.utils.PinnedWork

/**
 * 首页栏目列表适配器。
 *
 * 第 0 项固定为黄历/人品卡片行（item_home_top_cards，不参与排序），由
 * [topCardsBinder] 在 ViewHolder 创建时绑定内容；第 1 项为 Pin 作品小栏
 * （item_pinned_strip，有 Pin 作品时才出现）；其后为各作品栏目，共用
 * item_home_section 布局，按 [sections] 的顺序排列。
 *
 * 栏目排序由 ItemTouchHelper 驱动：标题区长按回调 [onDragHandleLongPress]
 * 触发 startDrag，拖动换位时调用 [moveSection]。完整顺序（含未登录时
 * 隐藏的收藏栏）始终记录在 [sections] 中，隐藏的栏目不丢位置，重新
 * 登录后回到原处。
 */
class HomeSectionsAdapter(
    savedOrderIds: List<String>,
    private val topCardsBinder: (View) -> Unit,
    private val onMoreClick: (SectionType) -> Unit,
    private val onWorkClick: (CreationSimple) -> Unit,
    private val onAvatarClick: (String) -> Unit,
    private val onPinnedClick: (PinnedWork) -> Unit,
    private val onPinnedUnpin: (PinnedWork) -> Unit,
    private val onDragHandleLongPress: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** 首页作品栏目；声明顺序即默认排列顺序 */
    enum class SectionType(val id: String, val titleRes: Int, val descRes: Int) {
        FAVORITES("favorites", R.string.home_favorites_title, R.string.home_favorites_desc),
        EXCELLENT("excellent", R.string.home_excellent_title, R.string.home_excellent_desc),
        POTENTIAL("potential", R.string.home_potential_title, R.string.home_potential_desc),
        WEEKLY("weekly", R.string.home_weekly_title, R.string.home_weekly_desc),
        FEATURED("featured", R.string.home_featured_title, R.string.home_featured_desc),
        ONLINE("online", R.string.home_online_title, R.string.home_online_desc)
    }

    private class TopCardsHolder(view: View) : RecyclerView.ViewHolder(view)

    private class PinnedStripHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvCount: TextView = view.findViewById(R.id.tv_pinned_count)
        val rvWorks: RecyclerView = view.findViewById(R.id.rv_pinned_works)

        init {
            rvWorks.layoutManager =
                LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
        }
    }

    private class SectionHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tv_section_title)
        val tvDesc: TextView = view.findViewById(R.id.tv_section_desc)
        val tvMore: TextView = view.findViewById(R.id.tv_section_more)
        val rvList: RecyclerView = view.findViewById(R.id.rv_section_list)
        val dragHandle: View = view.findViewById(R.id.section_drag_handle)

        init {
            rvList.layoutManager =
                LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
        }
    }

    /** 排序后的完整栏目表（含隐藏的收藏栏，保持其记忆位置） */
    private val sections = ArrayList<SectionType>()

    /** 收藏栏是否展示（登录态） */
    private var favoritesVisible = false

    /** 各栏目数据；列表适配器按栏目缓存，Holder 回收重建后直接复用 */
    private val sectionData = HashMap<SectionType, List<CreationSimple>>()
    private val sectionAdapters = HashMap<SectionType, HomeWorkAdapter>()

    /** Pin 作品列表与适配器；为空时第 1 项（Pin 小栏）整项不出现 */
    private var pinnedWorks: List<PinnedWork> = emptyList()
    private val pinnedAdapter by lazy { PinnedWorksAdapter(onPinnedClick, onPinnedUnpin) }

    init {
        // 恢复持久化顺序：已知 id 按保存顺序排列，未知/新增栏目按默认顺序补到末尾
        sections.addAll(
            savedOrderIds
                .mapNotNull { id -> SectionType.values().firstOrNull { it.id == id } }
                .distinct()
        )
        SectionType.values().forEach { if (!sections.contains(it)) sections.add(it) }
    }

    override fun getItemViewType(position: Int): Int = when {
        position == 0 -> TYPE_TOP_CARDS
        position == 1 && pinnedWorks.isNotEmpty() -> TYPE_PINNED
        else -> TYPE_SECTION
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_TOP_CARDS -> TopCardsHolder(
                inflater.inflate(R.layout.item_home_top_cards, parent, false)
            ).also { topCardsBinder(it.itemView) }
            TYPE_PINNED -> PinnedStripHolder(
                inflater.inflate(R.layout.item_pinned_strip, parent, false)
            ).also { it.rvWorks.adapter = pinnedAdapter }
            else -> SectionHolder(
                inflater.inflate(R.layout.item_home_section, parent, false)
            ).also { holder ->
                // 长按标题/小标题区域开始拖动排序（ItemTouchHelper 关闭了整项长按拖动）
                holder.dragHandle.setOnLongClickListener {
                    onDragHandleLongPress(holder)
                    true
                }
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is PinnedStripHolder) {
            holder.tvCount.text = pinnedWorks.size.toString()
            pinnedAdapter.submit(pinnedWorks)
            return
        }
        if (holder is SectionHolder) {
            val section = visibleSections()[position - sectionOffset()]
            holder.tvTitle.setText(section.titleRes)
            holder.tvDesc.setText(section.descRes)
            holder.tvMore.setOnClickListener { onMoreClick(section) }
            val listAdapter = sectionAdapters.getOrPut(section) {
                HomeWorkAdapter(
                    onItemClick = onWorkClick,
                    onAvatarClick = onAvatarClick
                )
            }
            // 同一 Holder 复用于其他栏目时才换适配器，避免重置列表
            if (holder.rvList.adapter !== listAdapter) {
                holder.rvList.adapter = listAdapter
            }
            listAdapter.submit(sectionData[section] ?: emptyList())
        }
    }

    override fun getItemCount(): Int = sectionOffset() + visibleSections().size

    /** 首个作品栏目在 adapter 中的位置：0 为顶卡行，Pin 小栏存在时再占 1 项 */
    fun sectionOffset(): Int = if (pinnedWorks.isNotEmpty()) 2 else 1

    /** Pin 作品列表变化：空 ↔ 非空时增删整项，否则原地刷新小栏内容 */
    fun setPinnedWorks(list: List<PinnedWork>) {
        val wasVisible = pinnedWorks.isNotEmpty()
        val nowVisible = list.isNotEmpty()
        pinnedWorks = list
        pinnedAdapter.submit(list)
        when {
            !wasVisible && nowVisible -> notifyItemInserted(1)
            wasVisible && !nowVisible -> notifyItemRemoved(1)
            wasVisible && nowVisible -> notifyItemChanged(1)
        }
    }

    /** Pin 小栏是否处于长按展开的「管理态」（此时点小栏以外的地方应退出） */
    fun isPinnedActionMode(): Boolean = pinnedAdapter.isInActionMode

    /** 退出 Pin 小栏的管理态 */
    fun exitPinnedActionMode() = pinnedAdapter.exitActionMode()

    /** 收藏栏随登录态显隐；显隐变化带 RecyclerView 默认插入/移除动画 */
    fun setFavoritesVisible(visible: Boolean) {
        if (favoritesVisible == visible) return
        val oldPos = indexOfVisible(SectionType.FAVORITES)
        favoritesVisible = visible
        val newPos = indexOfVisible(SectionType.FAVORITES)
        if (oldPos >= 0) notifyItemRemoved(oldPos + sectionOffset())
        else if (newPos >= 0) notifyItemInserted(newPos + sectionOffset())
    }

    /** 拖动换位（fromPos/toPos 为含顶卡行/Pin 小栏的 adapter 位置）；同步维护完整顺序表 */
    fun moveSection(fromPos: Int, toPos: Int): Boolean {
        val offset = sectionOffset()
        val from = fromPos - offset
        val to = toPos - offset
        val visible = visibleSections()
        if (from !in visible.indices || to !in visible.indices || from == to) return false
        val moving = visible[from]
        val target = visible[to]
        sections.remove(moving)
        val targetIndex = sections.indexOf(target)
        // 向下拖：插到目标栏目之后；向上拖：插到目标栏目之前（隐藏的收藏栏位置不受影响）
        if (to > from) sections.add(targetIndex + 1, moving) else sections.add(targetIndex, moving)
        notifyItemMoved(fromPos, toPos)
        return true
    }

    /** 当前完整顺序（含隐藏栏目），用于持久化 */
    fun currentOrderIds(): List<String> = sections.map { it.id }

    /** 栏目数据加载完成后上屏；已创建的列表适配器原地更新，未创建的在绑定时取用 */
    fun setSectionData(section: SectionType, list: List<CreationSimple>) {
        sectionData[section] = list
        sectionAdapters[section]?.submit(list)
    }

    private fun visibleSections(): List<SectionType> =
        if (favoritesVisible) sections
        else sections.filter { it != SectionType.FAVORITES }

    private fun indexOfVisible(section: SectionType): Int = visibleSections().indexOf(section)

    companion object {
        private const val TYPE_TOP_CARDS = 0
        private const val TYPE_PINNED = 1
        private const val TYPE_SECTION = 2
    }
}
