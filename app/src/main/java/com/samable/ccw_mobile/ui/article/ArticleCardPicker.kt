package com.samable.ccw_mobile.ui.article

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.UserSimple
import com.samable.ccw_mobile.ui.search.SearchAdapter
import com.samable.ccw_mobile.ui.search.UserAdapter
import com.samable.ccw_mobile.utils.CookieManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 插入作品卡片 / 用户卡片的底部弹层。
 *
 * 结果列表与搜索页同款：作品走 `SearchAdapter`（`item_work_card`）+ 两列 GridLayoutManager，
 * 用户走 `UserAdapter`（`item_user_card`）单列。
 *
 * 搜索接口沿用搜索页那一套（这两个接口不需要 a/b 签名，只带 Cookie token）：
 * - 作品：POST /creation/search/page
 * - 用户：POST /es_student/search
 */
class ArticleCardPicker(
    private val activity: Activity,
    private val kind: String,
    private val onPick: (oid: String, label: String, cover: String) -> Unit
) {

    private companion object {
        const val BASE = "https://community-web.ccw.site"
        const val SEARCH_DEBOUNCE = 400L
    }

    // 未登录时沿用搜索页的游客 token：自定义按键页离线登录态下也要能搜作品
    private val token: String = CookieManager.getToken(activity).orEmpty()
        .ifEmpty { "JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536" }
    private val handler = Handler(Looper.getMainLooper())
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private var searchTask: Runnable? = null
    private var sheet: BottomSheetDialog? = null
    private var loading = false

    fun show() {
        val dialog = BottomSheetDialog(activity)
        sheet = dialog
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_article_card_picker, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_sheet_title)
        val etSearch = view.findViewById<EditText>(R.id.et_card_search)
        val rv = view.findViewById<RecyclerView>(R.id.rv_card_picker)

        val isWork = kind == ArticleCards.WORK
        tvTitle.setText(if (isWork) R.string.article_card_pick_work else R.string.article_card_pick_user)
        etSearch.setHint(
            if (isWork) R.string.article_card_search_work else R.string.article_card_search_user
        )

        if (isWork) {
            // 与搜索页「作品」栏目完全一致：同款 item_work_card + 两列 GridLayoutManager，
            // 空结果那一条跨两列铺满（SearchAdapter.isEmptyHintPosition）
            val adapter = SearchAdapter(
                onItemClick = { item: CreationSimple ->
                    val cover = item.featuredCoverLink?.takeIf { it.isNotEmpty() }
                        ?: item.latestCoverLink.orEmpty()
                    onPick(item.oid, item.title.orEmpty(), cover)
                    dialog.dismiss()
                },
                onAvatarClick = {},
                onMentalHelpClick = {}
            )
            val grid = GridLayoutManager(activity, 2)
            grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isEmptyHintPosition(position)) 2 else 1
            }
            rv.layoutManager = grid
            rv.adapter = adapter
            bindSearch(etSearch) { keyword -> loadWorks(adapter, keyword) }
            loadWorks(adapter, "")
        } else {
            rv.layoutManager = LinearLayoutManager(activity)
            val adapter = UserAdapter(
                onItemClick = { oid: String ->
                    onPick(oid, "", "")
                    dialog.dismiss()
                },
                onAvatarClick = {},
                onMentalHelpClick = {}
            )
            rv.adapter = adapter
            bindSearch(etSearch) { keyword -> loadUsers(adapter, keyword) }
            loadUsers(adapter, "")
        }

        dialog.setContentView(view)
        dialog.show()
    }

    /** 输入防抖（400ms），避免每个字符都打一次搜索 */
    private fun bindSearch(et: EditText, onQuery: (String) -> Unit) {
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchTask?.let { handler.removeCallbacks(it) }
                val keyword = s?.toString()?.trim().orEmpty()
                val task = Runnable { onQuery(keyword) }
                searchTask = task
                handler.postDelayed(task, SEARCH_DEBOUNCE)
            }
        })
    }

    private fun loadWorks(adapter: SearchAdapter, keyword: String) {
        if (loading || token.isEmpty()) return
        loading = true
        thread {
            val list = runCatching { requestWorks(keyword) }.getOrDefault(emptyList())
            handler.post {
                loading = false
                adapter.emptyHintText = activity.getString(R.string.article_card_empty)
                adapter.submitData(list)
            }
        }
    }

    private fun loadUsers(adapter: UserAdapter, keyword: String) {
        if (loading || token.isEmpty()) return
        loading = true
        thread {
            val list = runCatching { requestUsers(keyword) }.getOrDefault(emptyList())
            handler.post {
                loading = false
                adapter.emptyHintText = activity.getString(R.string.article_card_empty)
                adapter.submitData(list)
            }
        }
    }

    private fun requestWorks(keyword: String): List<CreationSimple> {
        val payload = JSONObject().apply {
            put("page", 1)
            put("forEveryone", true)
            if (keyword.isNotEmpty()) put("keyword", keyword)
        }
        val json = post("$BASE/creation/search/page?page=1&sortType=DESC", payload.toString())
        val data = JSONObject(json).optJSONObject("body")?.optJSONArray("data") ?: return emptyList()
        val type = object : TypeToken<List<CreationSimple>>() {}.type
        return gson.fromJson(data.toString(), type) ?: emptyList()
    }

    private fun requestUsers(keyword: String): List<UserSimple> {
        val payload = JSONObject().apply {
            put("page", 1)
            if (keyword.isNotEmpty()) put("keyword", keyword)
        }
        val json = post("$BASE/es_student/search?page=1&sortType=DESC", payload.toString())
        val data = JSONObject(json).optJSONObject("body")?.optJSONArray("data") ?: return emptyList()
        val type = object : TypeToken<List<UserSimple>>() {}.type
        return gson.fromJson(data.toString(), type) ?: emptyList()
    }

    private fun post(url: String, body: String): String {
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$token")
            .build()
        return client.newCall(request).execute().use { it.body?.string().orEmpty() }
    }
}
