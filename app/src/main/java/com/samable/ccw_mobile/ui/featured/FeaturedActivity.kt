package com.samable.ccw_mobile.ui.featured

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.utils.BackToTopController
import kotlin.concurrent.thread

/**
 * 墙裂推荐页：玩家赞不绝口的作品，大作品卡片展示精选评论
 */
class FeaturedActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyHint: TextView
    private var adapter: FeaturedAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_featured)

        // 顶部返回按钮 + 状态栏避让
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            v.setPadding(0, top, 0, 0)
            insets
        }

        recyclerView = findViewById(R.id.rv_featured_list)
        progressBar = findViewById(R.id.progress_bar)
        emptyHint = findViewById(R.id.empty_hint)

        BackToTopController.attach(recyclerView, findViewById(R.id.back_to_top))

        adapter = FeaturedAdapter(
            onViewClick = { item ->
                val oid = item.creation.oid
                if (oid.isNotBlank()) {
                    val coverUrl = if (!item.creation.featuredCoverLink.isNullOrEmpty()) {
                        item.creation.featuredCoverLink
                    } else {
                        item.creation.latestCoverLink ?: ""
                    }
                    startActivity(Intent(this, CreationDetailActivity::class.java)
                        .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
                        .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl))
                }
            },
            onCommenterClick = { oid ->
                startActivity(Intent(this, HomepageActivity::class.java)
                    .putExtra(HomepageActivity.KEY_STUDENT_OID, oid))
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        loadFeaturedWorks()
    }

    private fun loadFeaturedWorks() {
        progressBar.visibility = View.VISIBLE
        emptyHint.visibility = View.GONE
        recyclerView.visibility = View.GONE

        thread {
            try {
                val dataList = FeaturedWorksApi.fetchFeaturedWorks()
                runOnUiThread {
                    progressBar.visibility = View.GONE
                    if (dataList.isNotEmpty()) {
                        adapter?.submitData(dataList)
                        recyclerView.visibility = View.VISIBLE
                    } else {
                        emptyHint.visibility = View.VISIBLE
                    }
                }
            } catch (e: Exception) {
                Log.e("Featured", "加载墙裂推荐失败：${e.message}")
                runOnUiThread {
                    progressBar.visibility = View.GONE
                    emptyHint.visibility = View.VISIBLE
                    emptyHint.text = getString(R.string.featured_load_failed)
                }
            }
        }
    }
}
