package com.samable.ccw_mobile.ui.online

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import kotlin.concurrent.thread

class OnlineActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyHint: TextView
    private var adapter: OnlineAdapter? = null

    private var currentPage = 0
    private var isLoading = false
    private var hasMoreData = true
    private var totalPages = 1
    private var headerLoaded = false // 第一页是否已加载描述+大卡片

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_online)

        // 顶部返回按钮 + 状态栏避让
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            v.setPadding(0, top, 0, 0)
            insets
        }

        recyclerView = findViewById(R.id.rv_online_list)
        progressBar = findViewById(R.id.progress_bar)
        emptyHint = findViewById(R.id.empty_hint)

        BackToTopController.attach(recyclerView, findViewById(R.id.back_to_top))
        setupRecyclerView()
        setupScrollListener()
        loadOnlineWorks(page = 1, isRefresh = true)
    }

    private fun setupRecyclerView() {
        adapter = OnlineAdapter(
            onItemClick = { item -> openCreationDetail(item) },
            onAvatarClick = { oid -> openHomepage(oid) }
        )
        val layoutManager = GridLayoutManager(this, 2)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return adapter?.spanSizeOf(position) ?: 1
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter
    }

    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(
            Intent(this, HomepageActivity::class.java)
                .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid)
        )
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
        startActivity(
            Intent(this, CreationDetailActivity::class.java)
                .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
                .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl)
        )
    }

    private fun setupScrollListener() {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (isLoading || !hasMoreData) return
                val layoutManager = recyclerView.layoutManager as GridLayoutManager
                val lastVisibleItem = layoutManager.findLastVisibleItemPosition()
                val totalItemCount = layoutManager.itemCount
                if (lastVisibleItem >= totalItemCount - 1 && totalItemCount > 0) {
                    loadOnlineWorks(page = currentPage + 1, isRefresh = false)
                }
            }
        })
    }

    private fun loadOnlineWorks(page: Int, isRefresh: Boolean) {
        if (isLoading) return
        if (!isRefresh && page == currentPage) return
        isLoading = true

        if (isRefresh) {
            currentPage = 0
            hasMoreData = true
            totalPages = 1
            headerLoaded = false
            progressBar.visibility = View.VISIBLE
            emptyHint.visibility = View.GONE
            recyclerView.visibility = View.GONE
        }

        thread {
            try {
                val subjectPage = OnlineWorksApi.fetchSubjectPage(page)
                val allOids = subjectPage.creationOids
                val dataList = OnlineWorksApi.fetchCreationsByOids(allOids)

                // 按 playAreaOids 顺序分出特殊作品
                val playAreaSet = subjectPage.playAreaOids.toSet()
                val largeCreations = dataList.filter { it.oid in playAreaSet }
                val gridCreations = dataList.filter { it.oid !in playAreaSet }

                runOnUiThread {
                    isLoading = false
                    progressBar.visibility = View.GONE
                    currentPage = subjectPage.page
                    totalPages = subjectPage.totalPages
                    hasMoreData = page < totalPages

                    if (dataList.isNotEmpty()) {
                        if (isRefresh) {
                            // 第一页：每个大卡片前插入对应模块描述 + 大卡片 + 网格
                            adapter?.submitFirstPage(
                                largeCreations = largeCreations,
                                largeTitles = subjectPage.headerTitles,
                                largeSubtitles = subjectPage.headerSubtitles,
                                gridCreations = gridCreations
                            )
                            headerLoaded = true
                        } else {
                            // 后续页：只追加网格
                            adapter?.addGridItems(dataList)
                        }
                        recyclerView.visibility = View.VISIBLE
                    } else if (isRefresh) {
                        emptyHint.visibility = View.VISIBLE
                        emptyHint.text = getString(R.string.online_empty)
                    }
                    Log.d("Online", "加载第${page}页，作品：${dataList.size}（大${largeCreations.size} 格${gridCreations.size}），总页：$totalPages")
                }
            } catch (e: Exception) {
                Log.e("Online", "加载联机作品失败：${e.message}", e)
                runOnUiThread {
                    isLoading = false
                    progressBar.visibility = View.GONE
                    if (isRefresh) {
                        emptyHint.visibility = View.VISIBLE
                        emptyHint.text = "加载失败：${e.message}"
                    }
                }
            }
        }
    }
}