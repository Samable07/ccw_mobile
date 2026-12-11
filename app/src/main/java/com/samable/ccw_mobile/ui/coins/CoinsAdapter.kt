package com.samable.ccw_mobile.ui.coins

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ItemCoinCheckinBinding
import com.samable.ccw_mobile.model.CheckInRecord
import com.samable.ccw_mobile.utils.ThemeManager

class CoinsAdapter : RecyclerView.Adapter<CoinsAdapter.ViewHolder>() {
    private val records: MutableList<CheckInRecord?> = MutableList(30) { null }

    fun submitRecords(newRecords: List<CheckInRecord>) {
        for (index in 0 until 30) records[index] = newRecords.getOrNull(index)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemCoinCheckinBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(position + 1, records[position])
    }

    override fun getItemCount(): Int = 30

    class ViewHolder(private val binding: ItemCoinCheckinBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(cycleDay: Int, record: CheckInRecord?) {
            binding.tvCycleDay.text = cycleDay.toString()
            // 序号下方显示当日金币数量（已签到/未签到都显示）；签到状态由格子空心/实心底表达
            val bucks = record?.bucks
            binding.tvCycleState.text = bucks?.let { "+$it" } ?: ""
            binding.tvCycleState.setTextColor(
                if (record?.isCheckIn == true) ThemeManager.accentColor(binding.root.context)
                else ContextCompat.getColor(binding.root.context, R.color.text_secondary)
            )
            // 空心 = 未签到，实心 = 已签到
            binding.root.setBackgroundResource(
                if (record?.isCheckIn == true) R.drawable.bg_coin_cell_checked else R.drawable.bg_coin_cell
            )
        }
    }
}
