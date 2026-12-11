package com.samable.ccw_mobile.ui.search

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.samable.ccw_mobile.R

class FilterDialog(
    context: Context,
    private val currentTab: String,
    private val onApply: (Map<String, Any>) -> Unit
) : Dialog(context) {

    private lateinit var tvWorkRank: TextView
    private lateinit var tvWorkType: TextView
    private lateinit var tvWorkTime: TextView
    private lateinit var tvWorkSort: TextView
    private lateinit var tvArticleTime: TextView
    private lateinit var tvArticleSort: TextView
    private lateinit var btnReset: Button
    private lateinit var btnApply: Button

    private var selectedWorkRank = "不限"
    private var selectedWorkType = "全部"
    private var selectedWorkTime = "所有时间"
    private var selectedWorkSort = "默认排序"

    private var selectedArticleTime = "所有时间"
    private var selectedArticleSort = "默认排序"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.dialog_filter)

        // 作品筛选
        tvWorkRank = findViewById(R.id.tv_work_rank)
        tvWorkType = findViewById(R.id.tv_work_type)
        tvWorkTime = findViewById(R.id.tv_work_time)
        tvWorkSort = findViewById(R.id.tv_work_sort)

        // 文章筛选
        tvArticleTime = findViewById(R.id.tv_article_time)
        tvArticleSort = findViewById(R.id.tv_article_sort)

        btnReset = findViewById(R.id.btn_reset)
        btnApply = findViewById(R.id.btn_apply)

        // 根据当前 Tab 显示/隐藏对应布局
        val workLayout = findViewById<View>(R.id.ll_work_filters)
        val articleLayout = findViewById<View>(R.id.ll_article_filters)

        if (currentTab == "work") {
            workLayout.visibility = View.VISIBLE
            articleLayout.visibility = View.GONE
            setupWorkFilters()
        } else if (currentTab == "article") {
            workLayout.visibility = View.GONE
            articleLayout.visibility = View.VISIBLE
            setupArticleFilters()
        } else {
            // 用户 Tab 没有筛选
            dismiss()
        }

        btnReset.setOnClickListener {
            resetFilters()
        }

        btnApply.setOnClickListener {
            applyFilters()
        }
    }

    private fun setupWorkFilters() {
        // 精选
        tvWorkRank.setOnClickListener {
            showSelectionDialog(
                "精选",
                listOf("不限", "精选"),
                selectedWorkRank
            ) { selected ->
                selectedWorkRank = selected
                tvWorkRank.text = if (selected == "不限") "精选" else "精选：$selected"
            }
        }

        // 原创性
        tvWorkType.setOnClickListener {
            showSelectionDialog(
                "原创性",
                listOf("全部", "原创", "改编", "转载"),
                selectedWorkType
            ) { selected ->
                selectedWorkType = selected
                tvWorkType.text = if (selected == "全部") "原创性" else "原创性：$selected"
            }
        }

        // 更新时间
        tvWorkTime.setOnClickListener {
            showSelectionDialog(
                "更新时间",
                listOf("所有时间", "最近7天"),
                selectedWorkTime
            ) { selected ->
                selectedWorkTime = selected
                tvWorkTime.text = if (selected == "所有时间") "更新时间" else "更新时间：$selected"
            }
        }

        // 排序方式
        tvWorkSort.setOnClickListener {
            showSelectionDialog(
                "排序方式",
                listOf("默认排序", "最新发布", "最多点赞", "最多被改编"),
                selectedWorkSort
            ) { selected ->
                selectedWorkSort = selected
                tvWorkSort.text = if (selected == "默认排序") "排序方式" else "排序方式：$selected"
            }
        }
    }

    private fun setupArticleFilters() {
        // 更新时间
        tvArticleTime.setOnClickListener {
            showSelectionDialog(
                "更新时间",
                listOf("所有时间", "最近7天"),
                selectedArticleTime
            ) { selected ->
                selectedArticleTime = selected
                tvArticleTime.text = if (selected == "所有时间") "更新时间" else "更新时间：$selected"
            }
        }

        // 排序方式
        tvArticleSort.setOnClickListener {
            showSelectionDialog(
                "排序方式",
                listOf("默认排序", "最新发布", "最多点赞", "最多评论"),
                selectedArticleSort
            ) { selected ->
                selectedArticleSort = selected
                tvArticleSort.text = if (selected == "默认排序") "排序方式" else "排序方式：$selected"
            }
        }
    }

    private fun showSelectionDialog(title: String, items: List<String>, current: String, onSelect: (String) -> Unit) {
        // OS 风格底部弹窗：自底部滑入、选项纵向排列、选中项带对勾
        val checked = items.indexOf(current).takeIf { it >= 0 } ?: 0
        com.samable.ccw_mobile.ui.widget.BottomSheetChooser.show(
            context, title, items, checked
        ) { index -> onSelect(items[index]) }
    }

    private fun resetFilters() {
        if (currentTab == "work") {
            selectedWorkRank = "不限"
            selectedWorkType = "全部"
            selectedWorkTime = "所有时间"
            selectedWorkSort = "默认排序"
            tvWorkRank.text = "精选"
            tvWorkType.text = "原创性"
            tvWorkTime.text = "更新时间"
            tvWorkSort.text = "排序方式"
        } else if (currentTab == "article") {
            selectedArticleTime = "所有时间"
            selectedArticleSort = "默认排序"
            tvArticleTime.text = "更新时间"
            tvArticleSort.text = "排序方式"
        }
    }

    private fun applyFilters() {
        val params = mutableMapOf<String, Any>()

        if (currentTab == "work") {
            // 精选
            if (selectedWorkRank == "精选") {
                params["ranks"] = listOf("EXCELLENT")
            }

            // 原创性
            when (selectedWorkType) {
                "原创" -> params["types"] = listOf("ORIGINAL")
                "改编" -> params["types"] = listOf("REMIXED")
                "转载" -> params["types"] = listOf("REPOSTED")
            }

            // 更新时间
            if (selectedWorkTime == "最近7天") {
                params["lastPassedAfter"] = getDate7DaysAgo()
            }

            // 排序方式
            when (selectedWorkSort) {
                "最新发布" -> params["sortField"] = "lastPassedAt"
                "最多点赞" -> params["sortField"] = "likeCount"
                "最多被改编" -> {
                    params["sortField"] = "remixedCount"
                    params["sourceOpenLevel"] = "PUBLIC"
                }
            }
        } else if (currentTab == "article") {
            // 更新时间
            if (selectedArticleTime == "最近7天") {
                params["publishedAfter"] = getDate7DaysAgo()
            }

            // 排序方式
            when (selectedArticleSort) {
                "最新发布" -> params["sortField"] = "lastPassedAt"
                "最多点赞" -> params["sortField"] = "likeCount"
                "最多评论" -> params["sortField"] = "commentCount"
            }
        }

        onApply(params)
        dismiss()
    }

    private fun getDate7DaysAgo(): String {
        val calendar = java.util.Calendar.getInstance()
        calendar.add(java.util.Calendar.DAY_OF_YEAR, -7)
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        return sdf.format(calendar.time)
    }
}