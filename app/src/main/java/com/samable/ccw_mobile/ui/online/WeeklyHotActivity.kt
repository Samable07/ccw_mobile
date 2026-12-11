package com.samable.ccw_mobile.ui.online

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.potential.PotentialAdapter
import com.samable.ccw_mobile.utils.BackToTopController
import kotlin.concurrent.thread

/**
 * 本周热门页：tags 频道专题运营位作品，滚动分页加载，普通作品卡片网格展示
 */
class WeeklyHotActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyHint: TextView
    private var adapter: PotentialAdapter? = null

    // 跨页去重：专题翻页时同一作品可能重复出现在运营位里
    private val fetchedOids = LinkedHashSet<String>()
    private var currentPage = 0
    private var totalPages = 1
    private var isLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_weekly_hot)

        // 顶部返回按钮 + 状态栏避让
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            v.setPadding(0, top, 0, 0)
            insets
        }

        recyclerView = findViewById(R.id.rv_weekly_list)
        progressBar = findViewById(R.id.progress_bar)
        emptyHint = findViewById(R.id.empty_hint)

        BackToTopController.attach(recyclerView, findViewById(R.id.back_to_top))

        adapter = PotentialAdapter(
            onItemClick = { item -> openCreationDetail(item) },
            onAvatarClick = { oid -> openHomepage(oid) }
        )
        recyclerView.layoutManager = GridLayoutManager(this, 2)
        recyclerView.adapter = adapter

        setupScrollListener()
        loadNextPage(isRefresh = true)
    }

    private fun setupScrollListener() {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (isLoading || currentPage >= totalPages) return

                val layoutManager = recyclerView.layoutManager as GridLayoutManager
                val lastVisibleItem = layoutManager.findLastVisibleItemPosition()
                val totalItemCount = layoutManager.itemCount

                if (lastVisibleItem >= totalItemCount - 1 && totalItemCount > 0) {
                    loadNextPage(isRefresh = false)
                }
            }
        })
    }

    private fun loadNextPage(isRefresh: Boolean) {
        if (isLoading) return
        val page = currentPage + 1
        if (page > totalPages) return
        isLoading = true

        if (isRefresh) {
            progressBar.visibility = View.VISIBLE
            emptyHint.visibility = View.GONE
            recyclerView.visibility = View.GONE
        }

        thread {
            try {
                val (dataList, tp) = OnlineWorksApi.fetchWeeklyHotPage(page, fetchedOids)
                currentPage = page
                totalPages = tp
                Log.d("WeeklyHot", "加载第${page}页，新增作品：${dataList.size}，总页数：$totalPages")

                runOnUiThread {
                    isLoading = false
                    progressBar.visibility = View.GONE

                    if (dataList.isNotEmpty()) {
                        if (isRefresh) adapter?.submitData(dataList) else adapter?.addData(dataList)
                        recyclerView.visibility = View.VISIBLE
                    } else if (isRefresh || (adapter?.itemCount ?: 0) == 0) {
                        emptyHint.visibility = View.VISIBLE
                    }
                }
            } catch (e: Exception) {
                Log.e("WeeklyHot", "加载本周热门失败：${e.message}")
                runOnUiThread {
                    isLoading = false
                    progressBar.visibility = View.GONE
                    if (isRefresh || (adapter?.itemCount ?: 0) == 0) {
                        emptyHint.visibility = View.VISIBLE
                        emptyHint.text = "加载失败：${e.message}"
                    }
                }
            }
        }
    }

    /** 跳转个人主页 */
    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(Intent(this, HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid))
    }

    /** 打开作品详情页 */
    private fun openCreationDetail(item: CreationSimple) {
        val oid = item.oid
        if (oid.isBlank()) return
        val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
            item.featuredCoverLink
        } else {
            item.latestCoverLink ?: ""
        }
        startActivity(Intent(this, CreationDetailActivity::class.java)
            .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
            .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl))
    }
}
