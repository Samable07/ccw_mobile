package com.samable.ccw_mobile.ui.feed

import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.KcComment
import com.samable.ccw_mobile.model.KcPost
import com.samable.ccw_mobile.utils.KukeChatApi
import com.samable.ccw_mobile.utils.TextCopyHelper
import com.samable.ccw_mobile.utils.ThemePlaceholder
import kotlin.concurrent.thread

/**
 * KukeChat 帖子评论面板（底部弹层）：拉取评论、发评论，并把评论数回写给列表。
 * 对应脚本里 buildCard 的评论展开区（脚本是行内展开，这里换成移动端更顺手的底部弹层）。
 */
class KukeChatCommentsSheet(
    private val context: Context,
    private val post: KcPost,
    private val onCountChanged: (Int) -> Unit
) {
    private val dialog = BottomSheetDialog(context)
    private val comments = ArrayList<KcComment>()
    private val adapter = CommentAdapter(comments)
    private lateinit var input: EditText
    private lateinit var send: TextView
    private lateinit var title: TextView
    private lateinit var empty: TextView
    private lateinit var progress: View

    fun show() {
        val root = LayoutInflater.from(context).inflate(R.layout.sheet_kc_comments, null)
        title = root.findViewById(R.id.tv_kc_comments_title)
        title.text = if (post.commentCount > 0) "评论 ${post.commentCount}" else "评论"

        val list = root.findViewById<RecyclerView>(R.id.rv_kc_comments)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter

        empty = root.findViewById(R.id.tv_kc_comments_empty)
        progress = root.findViewById(R.id.pb_kc_comments)

        input = root.findViewById(R.id.et_kc_comment)
        send = root.findViewById(R.id.btn_kc_comment_send)
        send.setOnClickListener { submit() }

        val metrics = context.resources.displayMetrics
        val density = metrics.density

        // 面板高度按内容自身的自然高度定死。库默认把内容视图设成 MATCH_PARENT，
        // 面板高度反过来取决于窗口测量；弹层入场动画 / 系统栏 inset 期间窗口偶尔会测出
        // 很矮的高度，内容就被压成一条几十像素的窄带（打开后整块面板是白的）。
        // 高度固定成内容自身高度后，只与内容有关，不会再被窗口的测量时序带偏。
        val basePaddingBottom = (12 * density).toInt()
        val maxListHeight = (320 * density).toInt()
        val minListHeight = (140 * density).toInt()
        val listBox = list.parent as View

        // 面板高度 = 内容自身的自然高度（已包含底部内边距）。
        // 只按「未加系统栏内边距」时量到的自然高度定死是不行的：insets 监听随后会把根布局
        // 的底边距改成 12dp + 导航栏，LinearLayout 可用的高度就少了这一截，最后一个子 View
        // （输入行）只能分到剩下的十几 dp —— 输入框里连提示文字都放不下，看着是一条空的
        // 细条，发送按钮也被压扁。所以这里按当前的内边距重新量一次再定高度。
        fun fitSheetHeight() {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST)
            )
            val target = root.measuredHeight
                .coerceIn((160 * density).toInt(), metrics.heightPixels)
            if (root.layoutParams?.height == target) return
            root.updateLayoutParams { height = target }
        }

        root.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        // 首帧先按系统导航栏的常规高度让一次位，免得面板先矮一截再被 insets 撑起来
        root.updatePadding(bottom = basePaddingBottom + navigationBarHeight(context))
        fitSheetHeight()

        dialog.setContentView(root)

        var appliedListHeight = maxListHeight
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val navBar = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            // 只有键盘真的弹出来才算 ime，否则用系统栏高度
            val ime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                insets.isVisible(WindowInsetsCompat.Type.ime())
            ) {
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            } else {
                0
            }
            // 键盘顶起来时列表同步让出高度，否则整块面板会被撑到屏幕外、顶部标题被裁掉
            val listHeight = (maxListHeight - max(0, ime - navBar)).coerceAtLeast(minListHeight)
            if (listHeight != appliedListHeight) {
                appliedListHeight = listHeight
                listBox.updateLayoutParams { height = listHeight }
            }
            view.updatePadding(bottom = basePaddingBottom + max(navBar, ime))
            fitSheetHeight()
            insets
        }

        // 输入多行时输入框自己会长高，面板跟着长；否则又会被定死的高度挤回去
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = fitSheetHeight()
        })

        // 窗口铺满屏幕 + 面板底边铺到手势条区域。这些必须放在 onShow 里：
        // 库的 onAttachedToWindow 会把 container / coordinator 的 fitsSystemWindows 改回 true，
        // 并把 decorFitsSystemWindows 改回 true（于是面板底边停在手势条上沿、下面漏出动态列表），
        // 在 show() 之前设的都会被它覆盖掉。
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.container)
                ?.fitsSystemWindows = false
            dialog.findViewById<View>(com.google.android.material.R.id.coordinator)
                ?.fitsSystemWindows = false
            // 面板自身也铺一层同色圆角底色：它比内容视图高出一两个像素时不会漏出白边
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundResource(R.drawable.bg_sheet_kc)
            dialog.window?.let { window ->
                WindowCompat.setDecorFitsSystemWindows(window, false)
                // 手势条区域直接涂成面板底色：即使窗口没真的铺到屏幕底边，
                // 下面那一截也是同一个颜色，不会再透出后面的动态列表
                @Suppress("DEPRECATION")
                window.navigationBarColor = ContextCompat.getColor(context, R.color.feed_bg)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // 别让系统在导航栏区域再压一层对比度遮罩，否则面板底部会发灰
                    window.isNavigationBarContrastEnforced = false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // 键盘高度由上面的 insets 监听让出来，窗口本身不要再被压缩，
                    // 否则两处叠加会让输入栏浮空
                    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                }
            }
        }

        dialog.show()
        loadComments()
    }

    /**
     * 系统导航栏的常规高度（dp 对应的像素）。只在弹层还没 attach、拿不到 WindowInsets 的
     * 首帧里用一次，之后一律以真实的 insets 为准。
     */
    private fun navigationBarHeight(context: Context): Int {
        val res = context.resources
        val id = res.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    private fun loadComments() {
        thread {
            val result = runCatching { KukeChatApi.comments(context, post.id) }
            val data = result.getOrNull()
            if (data != null) {
                comments.clear()
                comments.addAll(data)
            }
            android.os.Handler(context.mainLooper).post {
                if (data == null) {
                    Toast.makeText(context, "评论加载失败", Toast.LENGTH_SHORT).show()
                }
                adapter.notifyDataSetChanged()
                title.text = if (comments.isNotEmpty()) "评论 ${comments.size}" else "评论"
                progress.visibility = View.GONE
                empty.visibility = if (comments.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun submit() {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || !send.isEnabled) return
        send.isEnabled = false
        send.alpha = 0.6f
        thread {
            val result = runCatching { KukeChatApi.sendComment(context, post.id, text) }
            android.os.Handler(context.mainLooper).post {
                send.isEnabled = true
                send.alpha = 1f
                val comment = result.getOrNull()
                if (comment != null) {
                    comments.add(comment)
                    adapter.notifyItemInserted(comments.size - 1)
                    empty.visibility = View.GONE
                    input.setText("")
                    title.text = "评论 ${comments.size}"
                    onCountChanged(comments.size)
                } else {
                    val message = result.exceptionOrNull()?.message ?: "发送失败"
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private class CommentAdapter(private val items: List<KcComment>) :
        RecyclerView.Adapter<CommentAdapter.Holder>() {

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val avatar: ImageView = view.findViewById(R.id.iv_kc_comment_avatar)
            val name: TextView = view.findViewById(R.id.tv_kc_comment_name)
            val time: TextView = view.findViewById(R.id.tv_kc_comment_time)
            val content: TextView = view.findViewById(R.id.tv_kc_comment_content)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_kc_comment, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val comment = items[position]
            val author = comment.author
            Glide.with(holder.itemView.context)
                .load(author?.displayAvatar)
                .placeholder(ThemePlaceholder.drawable(holder.itemView.context, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(holder.avatar)
            holder.name.text = author?.displayName ?: "KukeChat 用户"
            holder.time.text = relativeTime(KukeChatApi.parseTime(comment.createdAt))
            holder.content.text = comment.content.orEmpty()
            // 长按评论正文：复制该条评论全文
            holder.content.setOnLongClickListener {
                TextCopyHelper.copyComment(holder.content.context, comment.content)
                true
            }
        }

        private fun relativeTime(timestamp: Long): String {
            if (timestamp <= 0) return ""
            val diff = System.currentTimeMillis() - timestamp
            val minute = 60_000L
            val hour = 60 * minute
            val day = 24 * hour
            return when {
                diff < minute -> "刚刚"
                diff < hour -> "${diff / minute}分钟前"
                diff < day -> "${diff / hour}小时前"
                diff < 7 * day -> "${diff / day}天前"
                else -> {
                    val cal = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
                    "${cal.get(java.util.Calendar.MONTH) + 1}月${cal.get(java.util.Calendar.DAY_OF_MONTH)}日"
                }
            }
        }
    }
}
