package com.samable.ccw_mobile.ui.potential

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.SearchResponse
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.concurrent.thread

class PotentialActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyHint: TextView
    private var adapter: PotentialAdapter? = null

    private val gson = Gson()
    private var currentPage = 1
    private var isLoading = false
    private var hasMoreData = true
    private var totalPages = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_potential)

        // 顶部返回按钮 + 状态栏避让
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            v.setPadding(0, top, 0, 0)
            insets
        }

        recyclerView = findViewById(R.id.rv_potential_list)
        progressBar = findViewById(R.id.progress_bar)
        emptyHint = findViewById(R.id.empty_hint)

        BackToTopController.attach(recyclerView, findViewById(R.id.back_to_top))
        setupRecyclerView()
        setupScrollListener()
        loadPotential(page = 1, isRefresh = true)
    }

    private fun setupRecyclerView() {
        adapter = PotentialAdapter(
            onItemClick = { item -> openCreationDetail(item) },
            onAvatarClick = { oid -> openHomepage(oid) }
        )
        recyclerView.layoutManager = GridLayoutManager(this, 2)
        recyclerView.adapter = adapter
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

    private fun setupScrollListener() {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)

                if (isLoading || !hasMoreData) return

                val layoutManager = recyclerView.layoutManager as GridLayoutManager
                val lastVisibleItem = layoutManager.findLastVisibleItemPosition()
                val totalItemCount = layoutManager.itemCount

                if (lastVisibleItem >= totalItemCount - 1 && totalItemCount > 0) {
                    loadPotential(page = currentPage + 1, isRefresh = false)
                }
            }
        })
    }

    private fun loadPotential(page: Int, isRefresh: Boolean) {
        if (isLoading) return
        if (!isRefresh && page == currentPage) return
        isLoading = true

        if (isRefresh) {
            currentPage = 1
            hasMoreData = true
            totalPages = 0
            progressBar.visibility = View.VISIBLE
            emptyHint.visibility = View.GONE
            recyclerView.visibility = View.GONE
        }

        thread {
            try {
                val url = "https://community-web.ccw.site/creation/recommend/subject/page?page=$page&sortType=DESC"
                val jsonBody = """
                    {
                        "subjectType": "POTENTIAL",
                        "page": $page
                    }
                """.trimIndent()

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    try {
                        val type = object : TypeToken<SearchResponse<CreationSimple>>() {}.type
                        val result: SearchResponse<CreationSimple> = gson.fromJson(json, type)

                        runOnUiThread {
                            isLoading = false
                            progressBar.visibility = View.GONE

                            val dataList = result.body?.data
                            totalPages = result.body?.totalPages ?: 1

                            if (dataList != null && dataList.isNotEmpty()) {
                                currentPage = page
                                hasMoreData = page < totalPages
                                Log.d("Potential", "加载第${page}页，数据量：${dataList.size}，总页数：$totalPages")

                                if (isRefresh) {
                                    adapter?.submitData(dataList)
                                } else {
                                    adapter?.addData(dataList)
                                }
                                recyclerView.visibility = View.VISIBLE
                            } else {
                                hasMoreData = false
                                if (isRefresh) {
                                    emptyHint.visibility = View.VISIBLE
                                    emptyHint.text = "暂无潜力作品"
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("Potential", "解析错误：${e.message}")
                        runOnUiThread {
                            isLoading = false
                            progressBar.visibility = View.GONE
                            if (isRefresh) {
                                emptyHint.visibility = View.VISIBLE
                                emptyHint.text = "数据解析失败：${e.message}"
                            }
                        }
                    }
                } else {
                    runOnUiThread {
                        isLoading = false
                        progressBar.visibility = View.GONE
                        if (isRefresh) {
                            emptyHint.visibility = View.VISIBLE
                            emptyHint.text = "请求失败：${response.code}"
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("Potential", "网络错误：${e.message}")
                runOnUiThread {
                    isLoading = false
                    progressBar.visibility = View.GONE
                    if (isRefresh) {
                        emptyHint.visibility = View.VISIBLE
                        emptyHint.text = "网络错误：${e.message}"
                    }
                }
            }
        }
    }
}