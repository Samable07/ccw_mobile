package com.samable.ccw_mobile.ui.search

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.StudentDetailResponse
import com.samable.ccw_mobile.model.UserSimple
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.FollowManager
import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class UserAdapter(
    private val onItemClick: (String) -> Unit,
    private val onAvatarClick: (String) -> Unit,
    private val onMentalHelpClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_MENTAL_HEALTH = 0
        private const val TYPE_ITEM = 1
        private const val TYPE_EMPTY = 2
    }

    private var data = listOf<UserSimple>()
    private var showMentalHealthCard = false
    var emptyHintText: String? = null

    val hasMentalHealthCard: Boolean
        get() = showMentalHealthCard

    fun setMentalHealthCardVisible(visible: Boolean) {
        if (showMentalHealthCard != visible) {
            showMentalHealthCard = visible
            notifyDataSetChanged()
        }
    }

    private fun dataPosition(position: Int): Int =
        position - nonDataItemCount

    private val nonDataItemCount: Int
        get() = (if (showMentalHealthCard) 1 else 0) +
                (if (data.isEmpty() && emptyHintText != null) 1 else 0)

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val likeCountCache = mutableMapOf<String, Int>()

    fun submitData(newData: List<UserSimple>) {
        data = newData
        likeCountCache.clear()
        notifyDataSetChanged()
    }

    fun addData(newData: List<UserSimple>) {
        val startPos = data.size + nonDataItemCount
        data = data + newData
        notifyItemRangeInserted(startPos, newData.size)
    }

    fun clearData() {
        data = emptyList()
        likeCountCache.clear()
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        if (showMentalHealthCard && position == 0) return TYPE_MENTAL_HEALTH
        if (data.isEmpty() && emptyHintText != null) {
            val emptyPos = if (showMentalHealthCard) 1 else 0
            if (position == emptyPos) return TYPE_EMPTY
        }
        return TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_MENTAL_HEALTH -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.search_mental_health, parent, false)
                SearchAdapter.MentalHealthViewHolder(view, onMentalHelpClick)
            }
            TYPE_EMPTY -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_search_empty, parent, false)
                SearchAdapter.EmptyViewHolder(view)
            }
            else -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_user_card, parent, false)
                ViewHolder(view)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is SearchAdapter.MentalHealthViewHolder -> holder.bind(true)
            is SearchAdapter.EmptyViewHolder -> holder.bind(emptyHintText ?: "")
            is ViewHolder -> {
                val vh = holder
                val item = data[dataPosition(position)]
                vh.bind(item)
                vh.itemView.setOnClickListener { onItemClick(item.oid) }
                vh.btnFollow.setOnClickListener { vh.toggleFollow(item) }

                if (item.likeCount == 0 && !likeCountCache.containsKey(item.oid)) {
                    fetchUserDetail(item, dataPosition(position), vh.itemView.context)
                } else if (likeCountCache.containsKey(item.oid)) {
                    val cached = likeCountCache[item.oid] ?: 0
                    if (item.likeCount != cached) {
                        item.likeCount = cached
                        vh.updateLikeCount(cached)
                    }
                }
            }
        }
    }

    override fun getItemCount(): Int = data.size + nonDataItemCount

    private fun fetchUserDetail(item: UserSimple, position: Int, context: android.content.Context) {
        likeCountCache[item.oid] = -1

        Thread {
            try {
                val url = "https://community-web.ccw.site/creation/student/detail"
                val jsonBody = gson.toJson(mapOf("studentOid" to item.oid))

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(context) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    try {
                        val detailResponse: StudentDetailResponse = gson.fromJson(json, StudentDetailResponse::class.java)
                        val detail = detailResponse.body

                        if (detail != null) {
                            item.likeCount = detail.likeCount
                            likeCountCache[item.oid] = detail.likeCount
                            // 顺带缓存最新关注状态（search 接口返回的可能为默认值）
                            item.followingStatus = FollowManager.applyFetchedStatus(
                                item.oid, detail.followingStatus, detail.isSelf
                            )
                            mainHandler.post {
                                if (position < data.size && data[position].oid == item.oid) {
                                    notifyItemChanged(position)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("UserAdapter", "解析详情失败: ${e.message}")
                        likeCountCache[item.oid] = 0
                    }
                } else {
                    likeCountCache[item.oid] = 0
                }
            } catch (e: Exception) {
                android.util.Log.e("UserAdapter", "网络请求失败: ${e.message}")
                likeCountCache[item.oid] = 0
            }
        }.start()
    }

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val avatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        private val avatarFrame: ImageView = itemView.findViewById(R.id.iv_avatar_frame)
        private val name: TextView = itemView.findViewById(R.id.tv_name)
        private val creationCount: TextView = itemView.findViewById(R.id.tv_creation_count)
        private val followerCount: TextView = itemView.findViewById(R.id.tv_follower_count)
        private val likeCount: TextView = itemView.findViewById(R.id.tv_like_count)
        private val bio: TextView = itemView.findViewById(R.id.tv_bio)
        val btnFollow: Button = itemView.findViewById(R.id.btn_follow)

        fun bind(item: UserSimple) {
            // 绑定逻辑统一收敛在 SearchCardBinder（正文内联卡片复用同一套），这里只补搜索特有行为
            SearchCardBinder.bindUserCard(itemView, item, nameHtml = highlightedName(item))

            avatar.setOnClickListener { onAvatarClick(item.oid) }
            name.setOnClickListener { onAvatarClick(item.oid) }

            updateFollowButton(item)
        }

        /** 搜索关键词高亮（<em> → 强调色 <font>） */
        private fun highlightedName(item: UserSimple): String? {
            val accentHex = String.format("#%06X", 0xFFFFFF and ThemeManager.accentColor(itemView.context))
            return item.name
                ?.replace("</em>", "</font>")
                ?.replace("<em>", "<font color=\"$accentHex\">")
        }

        /** 关注/取关：UNFOLLOWED → 关注，其余 → 取关；期间禁用按钮防连点 */
        fun toggleFollow(item: UserSimple) {
            if (item.isSelf) return
            val context = itemView.context
            btnFollow.isEnabled = false
            FollowManager.toggle(context, item.oid, item.followingStatus) { newStatus ->
                btnFollow.isEnabled = true
                if (newStatus != null) {
                    item.followingStatus = newStatus
                    FollowManager.applyToButton(btnFollow, newStatus)
                } else {
                    Toast.makeText(context, "操作失败，请稍后再试", Toast.LENGTH_SHORT).show()
                }
            }
        }

        private fun updateFollowButton(item: UserSimple) {
            if (item.isSelf) {
                btnFollow.visibility = View.GONE
                return
            }
            btnFollow.visibility = View.VISIBLE
            FollowManager.applyToButton(btnFollow, item.followingStatus)
        }

        fun updateLikeCount(count: Int) {
            likeCount.text = "获赞 $count"
        }
    }
}