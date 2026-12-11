package com.samable.ccw_mobile.ui.customkeys

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ItemCustomKeyWorkBinding
import com.samable.ccw_mobile.modeck.custom.CustomKeyLayout
import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder

/** 自定义按键页列表：每个作品一套方案，可点进编辑、就地开关、删除 */
class CustomKeysAdapter(
    private val onOpen: (CustomKeyLayout) -> Unit,
    private val onToggle: (CustomKeyLayout, Boolean) -> Unit,
    private val onDelete: (CustomKeyLayout) -> Unit,
) : RecyclerView.Adapter<CustomKeysAdapter.ViewHolder>() {

    private val items = mutableListOf<CustomKeyLayout>()

    /** 整表替换（列表规模小，直接刷新即可） */
    fun submit(list: List<CustomKeyLayout>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun current(): List<CustomKeyLayout> = items

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemCustomKeyWorkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(private val binding: ItemCustomKeyWorkBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(layout: CustomKeyLayout) {
            val context = binding.root.context
            Glide.with(context)
                .load(layout.workCover.ifBlank { null })
                .placeholder(ThemePlaceholder.color(context, R.color.surface_raised))
                .into(binding.ivCover)
            binding.tvTitle.text = layout.workTitle.ifBlank {
                context.getString(R.string.custom_keys_untitled, layout.workOid.takeLast(6))
            }
            binding.tvSubtitle.text = if (layout.items.isEmpty()) {
                context.getString(R.string.custom_keys_no_items)
            } else {
                context.getString(R.string.custom_keys_item_count, layout.items.size)
            }

            // 开关选中色跟随当前配色（同设置页 applyAccentTints）
            val accent = ThemeManager.accentColor(context)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked))
            binding.switchEnabled.setOnCheckedChangeListener(null)
            binding.switchEnabled.isChecked = layout.enabled
            binding.switchEnabled.thumbTintList = ColorStateList(
                states, intArrayOf(accent, ContextCompat.getColor(context, R.color.text_secondary)),
            )
            binding.switchEnabled.trackTintList = ColorStateList(
                states,
                intArrayOf((accent and 0x00FFFFFF) or 0x59000000, ContextCompat.getColor(context, R.color.switch_track_off)),
            )
            binding.switchEnabled.setOnCheckedChangeListener { _, checked ->
                val current = items.firstOrNull { it.workOid == layout.workOid } ?: return@setOnCheckedChangeListener
                if (current.enabled != checked) onToggle(current, checked)
            }

            binding.root.setOnClickListener { onOpen(layout) }
            binding.btnDelete.setOnClickListener { onDelete(layout) }
        }
    }
}
