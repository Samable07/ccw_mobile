package com.samable.ccw_mobile.ui.home

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.samable.ccw_mobile.ScrollToTopFragment
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.NotificationSummaryResponse
import com.samable.ccw_mobile.model.StudentOverview
import com.samable.ccw_mobile.model.StudentProfileResponse
import com.samable.ccw_mobile.ui.coins.CoinsActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.creation.CreationPlayActivity
import com.samable.ccw_mobile.ui.featured.FeaturedActivity
import com.samable.ccw_mobile.ui.featured.FeaturedWorksApi
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.login.LoginActivity
import com.samable.ccw_mobile.ui.message.MessageActivity
import com.samable.ccw_mobile.ui.online.OnlineActivity
import com.samable.ccw_mobile.ui.online.OnlineWorksApi
import com.samable.ccw_mobile.ui.online.WeeklyHotActivity
import com.samable.ccw_mobile.ui.potential.PotentialActivity
import com.samable.ccw_mobile.ui.search.SearchActivity
import com.samable.ccw_mobile.utils.BadgeHelper
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.LunarCalendar
import com.samable.ccw_mobile.utils.PinnedWork
import com.samable.ccw_mobile.utils.PinnedWorksManager
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

class HomeFragment : Fragment(), ScrollToTopFragment {

    // 栏目列表（第 0 项为黄历/人品卡片行，其后各栏目可长按标题区拖动排序）
    private lateinit var rvSections: RecyclerView
    private lateinit var sectionsAdapter: HomeSectionsAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper

    // 程序员黄历 & 今日人品
    private lateinit var layoutYi: LinearLayout
    private lateinit var layoutBuYi: LinearLayout
    private lateinit var tvSolarDate: TextView
    private lateinit var tvLunarDate: TextView
    private lateinit var cardFortune: LinearLayout
    private lateinit var tvFortuneScore: TextView
    private lateinit var tvFortuneUnit: TextView
    private lateinit var tvFortuneLabel: TextView

    // 加入共创天数
    private lateinit var tvJoinDays: TextView

    /** 已加入天数（接口返回）；点击卡片在「第xxx天」「第x年x天」两种格式间切换 */
    private var joinDays = 0
    private var joinDaysYearFormat = false

    /** 本次启动是否已随机过初始显示格式（满 1 年时随机，之后由用户点击切换） */
    private var joinFormatPicked = false

    /** 加入天数接口是否已请求过（顶卡随列表 Holder 重建重绑，接口每次进程只调一次） */
    private var joinDaysRequested = false

    private val gson = GsonBuilder().setLenient().create()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    // ===== 缓存（每次进程只加载一次，之后直接读缓存，减少 API 调用） =====
    @Volatile
    private var excellentCache: List<CreationSimple>? = null

    @Volatile
    private var potentialCache: List<CreationSimple>? = null

    @Volatile
    private var favoritesCache: List<CreationSimple>? = null

    // ===== 首屏加载状态（栏目保活，onViewCreated 只跑一次，失败需在 onResume 补载） =====
    // loadedSections：已成功上屏的栏目（含空数据）；inFlightSections：请求进行中的栏目。
    // 冷启动时若首次请求失败或结果被丢弃（View 未就绪），切回本页时据此自动补载。
    private val loadedSections: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val inFlightSections: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 重复点击底部「首页」时由 MainActivity 调用：栏目列表滚回顶部 */
    override fun scrollToTop() {
        if (!isAdded || view == null || !::rvSections.isInitialized) return
        rvSections.smoothScrollToPosition(0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        rvSections = view.findViewById(R.id.rv_home_sections)
        BackToTopController.attach(rvSections, view.findViewById(R.id.back_to_top))

        // 栏目列表：第 0 项为黄历/人品卡片行（固定），其后各栏目按持久化顺序排列
        sectionsAdapter = HomeSectionsAdapter(
            savedOrderIds = SettingsManager.homeSectionOrder(requireContext()),
            topCardsBinder = ::bindTopCards,
            onMoreClick = ::openSectionMore,
            onWorkClick = { item -> openCreationDetail(item) },
            onAvatarClick = { oid -> openHomepage(oid) },
            onPinnedClick = { pinned -> openPinnedPlay(pinned) },
            onPinnedUnpin = { pinned -> unpinWork(pinned) },
            onDragHandleLongPress = { holder -> itemTouchHelper.startDrag(holder) }
        )
        rvSections.adapter = sectionsAdapter
        // Pin 小栏：内容来自本机 Pin 记录（受设置开关控制），随列表首帧一起上屏
        refreshPinnedStrip()
        setupPinnedOutsideDismiss(view)
        itemTouchHelper = ItemTouchHelper(createSectionDragCallback())
            .also { it.attachToRecyclerView(rvSections) }

        loadExcellentCreations()
        loadPotentialCreations()
        loadWeeklyHotCreations()
        loadFeaturedCreations()
        loadOnlineCreations()

        view.findViewById<ImageView>(R.id.iv_avatar_home).setOnClickListener {
            if (CookieManager.isLoggedIn(requireContext())) {
                startActivity(Intent(requireContext(), HomepageActivity::class.java))
            } else {
                startActivity(Intent(requireContext(), LoginActivity::class.java))
            }
        }

        view.findViewById<ImageView>(R.id.iv_message).setOnClickListener {
            startActivity(Intent(requireContext(), MessageActivity::class.java))
        }

        view.findViewById<ImageView>(R.id.iv_search).setOnClickListener {
            startActivity(Intent(requireContext(), SearchActivity::class.java))
        }

        view.findViewById<ImageView>(R.id.iv_checkin).setOnClickListener {
            if (!CookieManager.isLoggedIn(requireContext())) {
                startActivity(Intent(requireContext(), LoginActivity::class.java))
            } else {
                insertCheckIn()
            }
        }
    }

    /**
     * 绑定黄历/人品/加入天数卡片行（item_home_top_cards 随列表 ViewHolder
     * 创建时调用）。卡片内容按当天确定、绑定可重复执行；加入天数接口每次
     * 进程只请求一次，Holder 重建后直接用缓存值重渲。
     */
    private fun bindTopCards(root: View) {
        layoutYi = root.findViewById(R.id.layout_yi)
        layoutBuYi = root.findViewById(R.id.layout_buyi)
        tvSolarDate = root.findViewById(R.id.tv_solar_date)
        tvLunarDate = root.findViewById(R.id.tv_lunar_date)
        cardFortune = root.findViewById(R.id.card_fortune)
        tvFortuneScore = root.findViewById(R.id.tv_fortune_score)
        tvFortuneUnit = root.findViewById(R.id.tv_fortune_unit)
        tvFortuneLabel = root.findViewById(R.id.tv_fortune_label)
        tvJoinDays = root.findViewById(R.id.tv_join_days)

        setupDailyAlmanac()
        setupTodayFortune()
        renderJoinDays()
        if (!joinDaysRequested) {
            joinDaysRequested = true
            loadJoinDays()
        }

        // 点击「您已加入」卡片切换天数显示格式（入站不足 1 年时只有一种格式，不切换）
        root.findViewById<View>(R.id.card_join).setOnClickListener {
            if (joinDays < 365) return@setOnClickListener
            joinDaysYearFormat = !joinDaysYearFormat
            renderJoinDays()
        }
    }

    /** 各栏目「更多」入口按栏目分发 */
    private fun openSectionMore(section: HomeSectionsAdapter.SectionType) {
        val intent = when (section) {
            HomeSectionsAdapter.SectionType.FAVORITES ->
                // 跳转用户自己的个人主页，并直达「收藏」Tab（不传 studentOid 即为自己）
                Intent(requireContext(), HomepageActivity::class.java)
                    .putExtra(HomepageActivity.KEY_INIT_TAB, HomepageActivity.INIT_TAB_FAVORITES)
            HomeSectionsAdapter.SectionType.EXCELLENT ->
                // 跳搜索页作品栏，并预置筛选：精选 / 全部 / 最近7天 / 默认排序
                Intent(requireContext(), SearchActivity::class.java)
                    .putExtra(SearchActivity.EXTRA_PRESET_EXCELLENT_FILTERS, true)
            HomeSectionsAdapter.SectionType.POTENTIAL ->
                Intent(requireContext(), PotentialActivity::class.java)
            HomeSectionsAdapter.SectionType.WEEKLY ->
                Intent(requireContext(), WeeklyHotActivity::class.java)
            HomeSectionsAdapter.SectionType.FEATURED ->
                Intent(requireContext(), FeaturedActivity::class.java)
            HomeSectionsAdapter.SectionType.ONLINE ->
                Intent(requireContext(), OnlineActivity::class.java)
        }
        startActivity(intent)
    }

    /**
     * 栏目拖动排序：长按标题/小标题区抬起（圆角卡片背景 + 放大 + 阴影），
     * 拖动过程中其余栏目平滑让位，松手回弹并持久化新顺序。
     */
    private fun createSectionDragCallback(): ItemTouchHelper.Callback =
        object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                // 前若干项为黄历/人品卡片行与 Pin 小栏，固定不参与排序
                return if (viewHolder.bindingAdapterPosition < sectionsAdapter.sectionOffset()) 0
                else makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
            }

            // 拖动只由标题区长按触发（见 HomeSectionsAdapter），关闭整项长按拖动
            override fun isLongPressDragEnabled(): Boolean = false

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = sectionsAdapter.moveSection(
                viewHolder.bindingAdapterPosition,
                target.bindingAdapterPosition
            )

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    val item = viewHolder.itemView
                    // 叠加半透明卡片背景（约 85% 不透明）提供阴影轮廓
                    item.background = ContextCompat.getDrawable(requireContext(), R.drawable.bg_home_section_drag)
                        ?.also { it.alpha = (255 * 0.85f).toInt() }
                    // 悬浮：基础 8dp，随放大动画再抬 translationZ 到总高 28dp，
                    // 阴影同步展开，形成「漂浮在上层」的观感
                    item.elevation = dp(8).toFloat()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        // 9+ 显式加深阴影颜色，默认阴影太淡撑不起悬浮感
                        item.outlineAmbientShadowColor = 0x33000000 // 环境光阴影：约 20% 黑
                        item.outlineSpotShadowColor = 0x4D000000    // 主投影：约 30% 黑
                    }
                    item.animate().cancel()
                    item.animate()
                        .scaleX(1.03f).scaleY(1.03f)
                        .translationZ(dp(20).toFloat())
                        .setDuration(160L).start()
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                val item = viewHolder.itemView
                item.background = null
                item.animate().cancel()
                item.animate()
                    .scaleX(1f).scaleY(1f).translationZ(0f)
                    .setDuration(200L).start()
                // 拖动结束：持久化栏目顺序
                SettingsManager.setHomeSectionOrder(requireContext(), sectionsAdapter.currentOrderIds())
            }
        }

    private fun insertCheckIn() {
        val cookie = CookieManager.getCookieString(requireContext()) ?: return
        thread {
            try {
                val jsonBody = gson.toJson(mapOf("scene" to "HOMEPAGE"))
                // 签名与请求须用同一份 Cookie
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/check_in_record/insert")
                    .post(jsonBody
                        .toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                }
                activity?.runOnUiThread {
                    Toast.makeText(requireContext(), R.string.coins_checkin_success, Toast.LENGTH_SHORT).show()
                    startActivity(Intent(requireContext(), CoinsActivity::class.java))
                }
            } catch (_: Exception) {
                activity?.runOnUiThread { Toast.makeText(requireContext(), R.string.coins_checkin_failed, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateHomeAvatar()
        loadMessageStats()
        refreshPinnedStrip()
        refreshFavoritesSection()
        retryMissingLoads()
    }

    override fun onPause() {
        super.onPause()
        // 离开首页时收起 Pin 的「管理态」，回来时不会留着一排取消按钮
        if (::sectionsAdapter.isInitialized) sectionsAdapter.exitPinnedActionMode()
    }

    /** Pin 小栏随详情页里的 Pin/取消 Pin 变化，回到首页时重新读取本机记录 */
    private fun refreshPinnedStrip() {
        if (!isAdded || view == null || !::sectionsAdapter.isInitialized) return
        // 设置关闭 Pin 功能时不展示 Pin 小栏
        if (!SettingsManager.isPinEnabled(requireContext())) {
            sectionsAdapter.setPinnedWorks(emptyList())
            return
        }
        sectionsAdapter.setPinnedWorks(PinnedWorksManager.list(requireContext()))
    }

    /** 收藏栏仅登录时可见；登录态变化时同步显隐，未成功上屏时自动补载 */
    private fun refreshFavoritesSection() {
        val loggedIn = CookieManager.isLoggedIn(requireContext())
        sectionsAdapter.setFavoritesVisible(loggedIn)
        if (loggedIn && !loadedSections.contains("favorites") && !inFlightSections.contains("favorites")) {
            loadFavoritesCreations()
        }
    }

    /** 首次进入时加载失败或结果被丢弃的栏目，切回本页时自动补载（成功上屏过的不重复请求） */
    private fun retryMissingLoads() {
        if (!loadedSections.contains("excellent") && !inFlightSections.contains("excellent")) loadExcellentCreations()
        if (!loadedSections.contains("potential") && !inFlightSections.contains("potential")) loadPotentialCreations()
        if (!loadedSections.contains("weekly") && !inFlightSections.contains("weekly")) loadWeeklyHotCreations()
        if (!loadedSections.contains("featured") && !inFlightSections.contains("featured")) loadFeaturedCreations()
        if (!loadedSections.contains("online") && !inFlightSections.contains("online")) loadOnlineCreations()
    }

    // ===================== 程序员黄历 & 今日人品 =====================

    private val almanacPool = listOf(
        "爆肝", "试玩", "迭代", "开新坑", "更新", "休息",
        "修BUG", "评论", "社交", "联机", "单机", "搞抽象",
        "动画"
    )

    private fun setupDailyAlmanac() {
        val now = Calendar.getInstance()
        val y = now.get(Calendar.YEAR)
        val m = now.get(Calendar.MONTH) + 1
        val d = now.get(Calendar.DAY_OF_MONTH)

        // 公历日期：8月19日 · 周三
        val weekDays = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
        val week = weekDays[now.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY]
        tvSolarDate.text = getString(R.string.home_solar_date, m, d, week)

        // 农历日期：农历七月初七
        val lunar = LunarCalendar.solarToLunar(y, m, d)
        tvLunarDate.text = if (lunar != null) getString(R.string.home_lunar_date, lunar.monthText, lunar.dayText) else ""

        // 宜 / 不宜：以公历日期为种子做确定性哈希，同一天所有用户看到的内容一致
        val seed = y * 10000L + m * 100L + d
        val rnd = java.util.Random(seed)
        val shuffled = almanacPool.shuffled(rnd)
        addAlmanacChips(layoutYi, shuffled.take(3), isYi = true)
        addAlmanacChips(layoutBuYi, shuffled.subList(3, 6), isYi = false)
    }

    private fun addAlmanacChips(container: LinearLayout, items: List<String>, isYi: Boolean) {
        container.removeAllViews()
        items.forEach { item ->
            val chip = TextView(requireContext()).apply {
                text = item
                textSize = 11f
                if (isYi) {
                    // "宜"chip：文字/底色/边框跟随当前配色
                    val accent = ThemeManager.accentColor(requireContext())
                    setTextColor(accent)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * resources.displayMetrics.density
                        setColor((accent and 0x00FFFFFF) or 0x14000000)
                        setStroke(dp(1), (accent and 0x00FFFFFF) or 0x4D000000)
                    }
                } else {
                    setTextColor(
                        ContextCompat.getColor(requireContext(), R.color.almanac_buyi_text)
                    )
                    background = ContextCompat.getDrawable(
                        requireContext(), R.drawable.bg_chip_buyi
                    )
                }
                setPadding(dp(7), dp(3), dp(7), dp(3))
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
            container.addView(chip, lp)
        }
    }

    private fun setupTodayFortune() {
        val prefs = requireContext().getSharedPreferences("home_fortune", Context.MODE_PRIVATE)
        val now = Calendar.getInstance()
        val dateKey = String.format(
            Locale.US, "%04d-%02d-%02d",
            now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH)
        )
        val saved = prefs.getInt("value_$dateKey", -1)

        if (saved in 0..100) {
            // 今日已测过：直接显示人品值
            showFortune(saved)
        } else {
            // 今日未测：显示问号 + 提示，点击后随机生成并持久化
            tvFortuneScore.text = getString(R.string.home_fortune_untested)
            tvFortuneScore.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.fortune_untested_text)
            )
            tvFortuneUnit.visibility = View.GONE
            tvFortuneLabel.text = getString(R.string.home_fortune_hint)
            cardFortune.setOnClickListener {
                val value = java.util.Random().nextInt(101)
                prefs.edit().putInt("value_$dateKey", value).apply()
                showFortune(value)
                cardFortune.setOnClickListener(null)
            }
        }
    }

    private fun showFortune(score: Int) {
        tvFortuneScore.text = score.toString()
        tvFortuneScore.setTextColor(
            ThemeManager.accentColor(requireContext())
        )
        tvFortuneUnit.visibility = View.VISIBLE
        tvFortuneLabel.text = when {
            score >= 95 -> getString(R.string.home_fortune_label_lucky)
            score >= 80 -> getString(R.string.home_fortune_label_great)
            score >= 60 -> getString(R.string.home_fortune_label_good)
            score >= 40 -> getString(R.string.home_fortune_label_fair)
            else -> getString(R.string.home_fortune_label_bad)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun loadMessageStats() {
        val tvBadge = view?.findViewById<TextView>(R.id.tv_message_badge) ?: return
        if (!CookieManager.isLoggedIn(requireContext())) {
            tvBadge.visibility = View.GONE
            return
        }
        val token = CookieManager.getToken(requireContext()) ?: return
        thread {
            try {
                val cookie = "token=$token"
                val jsonBody = """{"includePreview": true}""".trimIndent()
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/notification/v3/summary")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val summary = gson.fromJson(json, NotificationSummaryResponse::class.java).body
                    val total = summary?.totalUnread ?: 0
                    activity?.runOnUiThread {
                        if (!isAdded || view == null) return@runOnUiThread
                        BadgeHelper.setBadge(tvBadge, total)
                    }
                }
            } catch (e: Exception) {
                Log.e("Home", "加载消息未读数失败：${e.message}")
            }
        }
    }

    private fun updateHomeAvatar() {
        val ivAvatar = view?.findViewById<ImageView>(R.id.iv_avatar_home) ?: return
        if (CookieManager.isLoggedIn(requireContext())) {
            val avatarUrl = CookieManager.getProfileAvatar(requireContext())
            if (!avatarUrl.isNullOrEmpty()) {
                Glide.with(ivAvatar)
                    .load(avatarUrl)
                    .placeholder(ThemePlaceholder.drawable(ivAvatar.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(ivAvatar)
            } else {
                ivAvatar.setImageDrawable(null)
            }
        } else {
            ivAvatar.setImageDrawable(null)
        }
    }

    /**
     * 拉取“加入共创”天数：POST /students/profile → body.studentCreatedDays
     */
    private fun loadJoinDays() {
        val context = requireContext()
        if (!CookieManager.isLoggedIn(context)) return
        val token = CookieManager.getToken(context) ?: return
        val studentOid = CookieManager.getStudentOid(context) ?: CookieManager.getUid(context)
        if (studentOid.isNullOrEmpty()) return

        thread {
            try {
                val url = "https://community-web.ccw.site/students/profile"
                val jsonBody = """{"studentOid": "$studentOid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val days = gson.fromJson(json, StudentProfileResponse::class.java)
                        .body?.studentCreatedDays
                    if (days != null) {
                        activity?.runOnUiThread {
                            if (!isAdded || view == null) return@runOnUiThread
                            joinDays = days
                            // 每次启动随机挑一种格式；入站不足 1 年只有天数格式，直接固定
                            if (!joinFormatPicked) {
                                joinFormatPicked = true
                                joinDaysYearFormat = days >= 365 && (0..1).random() == 1
                            }
                            renderJoinDays()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("Home", "加载加入共创天数失败：${e.message}")
            }
        }
    }

    /**
     * 按当前格式渲染加入天数：
     * - 入站不足 1 年：固定「第xxx天」；
     * - 满 1 年：可切换「第xxx天」/「第x年x天」（按 365 天折算，余数为天数）。
     */
    private fun renderJoinDays() {
        val days = joinDays
        tvJoinDays.text = if (joinDaysYearFormat && days >= 365) {
            getString(R.string.common_year_day_number, days / 365, days % 365)
        } else {
            getString(R.string.common_day_number, days)
        }
    }

    private fun loadExcellentCreations() {
        // 命中缓存：直接上屏，减少 API 调用
        excellentCache?.let { cached ->
            activity?.runOnUiThread {
                if (!isAdded || view == null) return@runOnUiThread
                loadedSections.add("excellent")
                // 各栏目上屏时随机打乱展示顺序，避免每次打开首页顺序相同（缓存本身不打乱）
                sectionsAdapter.setSectionData(
                    HomeSectionsAdapter.SectionType.EXCELLENT, cached.shuffled()
                )
            }
            return
        }
        // 已有同栏目请求在途时跳过（onResume 补载时去重）
        if (!inFlightSections.add("excellent")) return
        thread {
            try {
                val url = "https://community-web.ccw.site/creation/excellent/list"
                val jsonBody = """{"num": 10}""".trimIndent()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    val dataList = parseCreationListFromResponse(json)

                    Log.d("Home", "精选数据量：${dataList.size}")
                    excellentCache = dataList
                    activity?.runOnUiThread {
                        if (!isAdded || view == null) return@runOnUiThread
                        loadedSections.add("excellent")
                        sectionsAdapter.setSectionData(
                            HomeSectionsAdapter.SectionType.EXCELLENT, dataList.shuffled()
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("Home", "加载精选失败：${e.message}", e)
            } finally {
                inFlightSections.remove("excellent")
            }
        }
    }

    private fun loadPotentialCreations() {
        // 命中缓存：直接上屏，减少 API 调用
        potentialCache?.let { cached ->
            activity?.runOnUiThread {
                if (!isAdded || view == null) return@runOnUiThread
                loadedSections.add("potential")
                sectionsAdapter.setSectionData(
                    HomeSectionsAdapter.SectionType.POTENTIAL, cached.shuffled()
                )
            }
            return
        }
        if (!inFlightSections.add("potential")) return
        thread {
            try {
                val url = "https://community-web.ccw.site/creation/potential/list"
                val jsonBody = """{"num": 10}""".trimIndent()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    val dataList = parseCreationListFromResponse(json)

                    Log.d("Home", "潜力数据量：${dataList.size}")
                    potentialCache = dataList
                    activity?.runOnUiThread {
                        if (!isAdded || view == null) return@runOnUiThread
                        loadedSections.add("potential")
                        sectionsAdapter.setSectionData(
                            HomeSectionsAdapter.SectionType.POTENTIAL, dataList.shuffled()
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("Home", "加载潜力失败：${e.message}", e)
            } finally {
                inFlightSections.remove("potential")
            }
        }
    }

    /** 本周热门：tags 频道专题页运营位作品（缓存收敛在 OnlineWorksApi 内） */
    private fun loadWeeklyHotCreations() {
        if (!inFlightSections.add("weekly")) return
        thread {
            try {
                val dataList = OnlineWorksApi.fetchHomeWeeklyHotCreations(8)
                Log.d("Home", "本周热门数据量：${dataList.size}")
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    loadedSections.add("weekly")
                    sectionsAdapter.setSectionData(
                        HomeSectionsAdapter.SectionType.WEEKLY, dataList.shuffled()
                    )
                }
            } catch (e: Exception) {
                Log.e("Home", "加载本周热门失败：${e.message}", e)
            } finally {
                inFlightSections.remove("weekly")
            }
        }
    }

    /** 墙裂推荐：精选评论 + 作品信息（缓存收敛在 FeaturedWorksApi 内） */
    private fun loadFeaturedCreations() {
        if (!inFlightSections.add("featured")) return
        thread {
            try {
                val featuredList = FeaturedWorksApi.fetchFeaturedWorks()
                Log.d("Home", "墙裂推荐数据量：${featuredList.size}")
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    loadedSections.add("featured")
                    // 同一作品可能对应多条精选评论；首页普通卡片每个作品只显示一次
                    sectionsAdapter.setSectionData(
                        HomeSectionsAdapter.SectionType.FEATURED,
                        featuredList.map { it.creation }.distinctBy { it.oid }.shuffled()
                    )
                }
            } catch (e: Exception) {
                Log.e("Home", "加载墙裂推荐失败：${e.message}", e)
            } finally {
                inFlightSections.remove("featured")
            }
        }
    }

    private fun loadOnlineCreations() {
        if (!inFlightSections.add("online")) return
        thread {
            try {
                val dataList = OnlineWorksApi.fetchHomeOnlineCreations(8)
                Log.d("Home", "联机数据量：${dataList.size}")
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    loadedSections.add("online")
                    sectionsAdapter.setSectionData(
                        HomeSectionsAdapter.SectionType.ONLINE, dataList.shuffled()
                    )
                }
            } catch (e: Exception) {
                Log.e("Home", "加载联机失败：${e.message}", e)
            } finally {
                inFlightSections.remove("online")
            }
        }
    }

    /**
     * 收藏：POST creation_favorite/page —— 读取当前登录用户收藏的作品。
     * 仅登录时调用（见 refreshFavoritesSection），沿用接口默认的收藏时间倒序。
     */
    private fun loadFavoritesCreations() {
        // 命中缓存：直接上屏，减少 API 调用
        favoritesCache?.let { cached ->
            activity?.runOnUiThread {
                if (!isAdded || view == null) return@runOnUiThread
                loadedSections.add("favorites")
                sectionsAdapter.setSectionData(HomeSectionsAdapter.SectionType.FAVORITES, cached)
            }
            return
        }
        if (!inFlightSections.add("favorites")) return

        // Cookie 在主线程读取（后台线程不可访问 Fragment 状态）
        val context = requireContext()
        val token = CookieManager.getToken(context)
        val studentOid = CookieManager.getStudentOid(context) ?: CookieManager.getUid(context)
        if (token.isNullOrEmpty() || studentOid.isNullOrEmpty()) {
            inFlightSections.remove("favorites")
            return
        }
        thread {
            try {
                val url = "https://community-web.ccw.site/creation_favorite/page?page=1&perPage=8&sortType=DESC"
                val jsonBody = """{"perPage": 8, "page": 1, "studentOid": "$studentOid"}""".trimIndent()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    val dataList = parseFavoriteCreationsFromResponse(json)

                    Log.d("Home", "收藏数据量：${dataList.size}")
                    favoritesCache = dataList
                    activity?.runOnUiThread {
                        if (!isAdded || view == null) return@runOnUiThread
                        loadedSections.add("favorites")
                        sectionsAdapter.setSectionData(HomeSectionsAdapter.SectionType.FAVORITES, dataList)
                    }
                }
            } catch (e: Exception) {
                Log.e("Home", "加载收藏失败：${e.message}", e)
            } finally {
                inFlightSections.remove("favorites")
            }
        }
    }

    /**
     * 解析收藏分页响应（body.data）：条目可能是作品对象本身，
     * 也可能包在 creation 字段里，两种都兼容（与个人主页收藏列表一致）。
     */
    private fun parseFavoriteCreationsFromResponse(json: String): List<CreationSimple> {
        val jsonObject = gson.fromJson(json, JsonObject::class.java) ?: return emptyList()
        val bodyElement = jsonObject.get("body") ?: return emptyList()
        if (bodyElement.isJsonNull || !bodyElement.isJsonObject) return emptyList()
        val dataElement = bodyElement.asJsonObject.get("data") ?: return emptyList()
        if (dataElement.isJsonNull || !dataElement.isJsonArray) return emptyList()

        val items = JsonArray()
        for (element in dataElement.asJsonArray) {
            if (element.isJsonNull || !element.isJsonObject) continue
            val obj = element.asJsonObject
            val creation = if (obj.has("oid")) obj
            else obj.getAsJsonObject("creation")?.takeIf { it.has("oid") }
            if (creation != null) items.add(creation)
        }
        return parseCreationList(items)
    }

    private fun parseCreationListFromResponse(json: String): List<CreationSimple> {
        val jsonObject = gson.fromJson(json, JsonObject::class.java) ?: return emptyList()
        val bodyElement = jsonObject.get("body") ?: return emptyList()
        if (bodyElement.isJsonNull) return emptyList()

        return when {
            bodyElement.isJsonArray -> parseCreationList(bodyElement.asJsonArray)
            bodyElement.isJsonObject -> {
                val bodyObject = bodyElement.asJsonObject
                val dataElement = bodyObject.get("data") ?: return emptyList()
                if (dataElement.isJsonNull || !dataElement.isJsonArray) emptyList()
                else parseCreationList(dataElement.asJsonArray)
            }
            else -> emptyList()
        }
    }

    private fun parseCreationList(bodyArray: JsonArray): List<CreationSimple> {
        val list = mutableListOf<CreationSimple>()
        for (element in bodyArray) {
            if (element.isJsonNull || !element.isJsonObject) continue
            val obj = element.asJsonObject

            val oid = obj.stringOrNull("oid").orEmpty()
            val title = obj.stringOrNull("title")
            val featuredCoverLink = obj.stringOrNull("featuredCoverLink")
            val latestCoverLink = obj.stringOrNull("latestCoverLink")
            val viewCount = obj.intOrZero("viewCount")
            val likeCount = obj.intOrZero("likeCount")
            val commentCount = obj.intOrZero("commentCount")
            val favoriteCount = obj.intOrZero("favoriteCount")
            val studentOid = obj.stringOrNull("studentOid").orEmpty()
            val createdAt = obj.longOrZero("createdAt")
            val updatedAt = obj.longOrZero("updatedAt")
            val description = obj.stringOrNull("description")
            val status = obj.stringOrNull("status")
            val type = obj.stringOrNull("type")
            val rank = obj.stringOrNull("rank")

            val studentElement = obj.get("student")
            val student = if (studentElement != null && !studentElement.isJsonNull && studentElement.isJsonObject) {
                val studentObj = studentElement.asJsonObject
                StudentOverview(
                    oid = studentObj.stringOrNull("oid"),
                    name = studentObj.stringOrNull("name"),
                    avatar = studentObj.stringOrNull("avatar"),
                    bio = studentObj.stringOrNull("bio")
                )
            } else null

            list.add(
                CreationSimple(
                    oid = oid,
                    title = title,
                    featuredCoverLink = featuredCoverLink,
                    latestCoverLink = latestCoverLink,
                    viewCount = viewCount,
                    likeCount = likeCount,
                    commentCount = commentCount,
                    favoriteCount = favoriteCount,
                    student = student,
                    studentOid = studentOid,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                    description = description,
                    status = status,
                    type = type,
                    rank = rank
                )
            )
        }
        return list
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val value = get(key) ?: return null
        return if (value.isJsonNull) null else value.asString
    }

    private fun JsonObject.intOrZero(key: String): Int {
        return try {
            val value = get(key) ?: return 0
            if (value.isJsonNull) 0 else value.asInt
        } catch (e: Exception) {
            0
        }
    }

    private fun JsonObject.longOrZero(key: String): Long {
        return try {
            val value = get(key) ?: return 0L
            if (value.isJsonNull) 0L else value.asLong
        } catch (e: Exception) {
            0L
        }
    }
    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(Intent(requireContext(), HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid))
    }

    /** 打开作品详情页（附带封面 URL，供详情页立即渲染封面） */
    private fun openCreationDetail(item: CreationSimple) {
        val oid = item.oid
        if (oid.isBlank()) return
        val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
            item.featuredCoverLink
        } else {
            item.latestCoverLink ?: ""
        }
        startActivity(Intent(requireContext(), CreationDetailActivity::class.java)
            .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
            .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl))
    }

    /** Pin 小栏卡片：直接进入该作品的试玩页（跳过详情页） */
    private fun openPinnedPlay(pinned: PinnedWork) {
        if (pinned.oid.isBlank()) return
        startActivity(Intent(requireContext(), CreationPlayActivity::class.java)
            .putExtra(CreationDetailActivity.KEY_CREATION_OID, pinned.oid))
    }

    /** Pin 小栏长按右上角的取消 Pin：移除本机记录并刷新整栏 */
    private fun unpinWork(pinned: PinnedWork) {
        if (pinned.oid.isBlank()) return
        PinnedWorksManager.unpin(requireContext(), pinned.oid)
        refreshPinnedStrip()
        Toast.makeText(requireContext(), R.string.detail_pin_undo, Toast.LENGTH_SHORT).show()
    }

    /**
     * Pin 小栏处于「管理态」时，点小栏（卡片）以外的任何地方即退出管理态。
     *
     * 栏目列表占满顶栏以下区域，所以把监听挂在列表的触摸分发上（卡片会被子 View
     * 消费，但 OnItemTouchListener 在分发前就能拿到事件，据此判断落点是否在卡片上）；
     * 顶栏另外单独挂一个触摸监听，避免点顶栏按钮后按钮仍挂在封面上。
     */
    private fun setupPinnedOutsideDismiss(root: View) {
        rvSections.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN &&
                    sectionsAdapter.isPinnedActionMode() &&
                    !isTouchOnPinnedCard(e)
                ) {
                    sectionsAdapter.exitPinnedActionMode()
                }
                return false
            }
        })
        root.findViewById<View>(R.id.top_bar)?.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && sectionsAdapter.isPinnedActionMode()) {
                sectionsAdapter.exitPinnedActionMode()
            }
            false
        }
    }

    /** 触点是否落在 Pin 小栏的某张封面卡片内（栏头文字、卡片间隙都算「栏外」） */
    private fun isTouchOnPinnedCard(e: MotionEvent): Boolean {
        val strip = rvSections.layoutManager?.findViewByPosition(PINNED_STRIP_POSITION)
            ?: return false
        val stripLoc = IntArray(2)
        strip.getLocationOnScreen(stripLoc)
        val x = e.rawX
        val y = e.rawY
        val insideStrip = x >= stripLoc[0] && x <= stripLoc[0] + strip.width &&
            y >= stripLoc[1] && y <= stripLoc[1] + strip.height
        if (!insideStrip) return false
        val cards = strip.findViewById<RecyclerView>(R.id.rv_pinned_works) ?: return true
        for (i in 0 until cards.childCount) {
            val card = cards.getChildAt(i)
            val loc = IntArray(2)
            card.getLocationOnScreen(loc)
            if (x >= loc[0] && x <= loc[0] + card.width &&
                y >= loc[1] && y <= loc[1] + card.height
            ) {
                return true
            }
        }
        return false
    }

    private companion object {
        /** Pin 小栏在栏目列表中的位置：0 为黄历/人品卡片行 */
        const val PINNED_STRIP_POSITION = 1
    }
}

// ===================== 适配器 =====================
class HomeWorkAdapter(
    private val onItemClick: (CreationSimple) -> Unit,
    private val onAvatarClick: (String) -> Unit
) :
    RecyclerView.Adapter<HomeWorkAdapter.ViewHolder>() {

    private var data: List<CreationSimple> = emptyList()

    /** 替换列表数据（同一引用直接忽略），栏目数据加载完成后上屏 */
    fun submit(list: List<CreationSimple>) {
        if (list === data) return
        data = list
        notifyDataSetChanged()
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.iv_cover)
        val title: TextView = view.findViewById(R.id.tv_title)
        val views: TextView = view.findViewById(R.id.tv_views)
        val likes: TextView = view.findViewById(R.id.tv_likes)
        val comments: TextView = view.findViewById(R.id.tv_comments)
        val avatar: ImageView = view.findViewById(R.id.iv_avatar)
        val author: TextView = view.findViewById(R.id.tv_author)
        val featured: ImageView = view.findViewById(R.id.iv_featured)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_work_card, parent, false)

        // 栏目数据早于 Holder 就绪时（如收藏栏缓存命中后随登录态插入），
        // 卡片会在 RecyclerView 首次布局前创建，此时 parent.width 为 0，
        // 不收窄宽度会保持 match_parent 占满整行，故按屏幕宽度兜底。
        applyCardWidth(view, parent)
        return ViewHolder(view)
    }

    override fun onViewAttachedToWindow(holder: ViewHolder) {
        super.onViewAttachedToWindow(holder)
        // 卡片若在列表首次布局前创建，宽度只能按屏幕宽度估算（可能与真实可用宽度
        // 有偏差，导致这一栏的卡片比其它栏偏大/偏小）。挂载后父宽已就绪，按列表
        // 真实可用宽度再校正一次，保证所有栏目卡片尺寸完全一致。
        // 放到下一个消息里做，避免在自己的 layout 过程中触发 requestLayout。
        val parent = holder.itemView.parent as? ViewGroup ?: return
        val target = cardWidth(holder.itemView, parent)
        if (holder.itemView.layoutParams?.width == target) return
        holder.itemView.post {
            if (holder.itemView.parent === parent) applyCardWidth(holder.itemView, parent)
        }
    }

    /** 卡片宽度 = 列表可用宽度 / 1.8（扣卡片自身左右外边距）；父宽未知时按屏幕宽度估算 */
    private fun applyCardWidth(view: View, parent: ViewGroup) {
        val params = view.layoutParams
        val target = cardWidth(view, parent)
        if (params.width == target) return
        params.width = target
        view.layoutParams = params
    }

    /**
     * 计算卡片目标宽度。
     *
     * 两条路径必须用同一套留白基准，否则「列表已布局」和「列表未布局」两种情况会
     * 算出不同宽度，同一屏里不同栏目的卡片大小就会不一致（收藏栏命中缓存先上屏，
     * 最容易走到兜底路径）。
     */
    private fun cardWidth(view: View, parent: ViewGroup): Int {
        val params = view.layoutParams
        val horizontalMargin = if (params is ViewGroup.MarginLayoutParams) {
            params.leftMargin + params.rightMargin
        } else {
            0
        }
        val availableWidth = parent.width - parent.paddingStart - parent.paddingEnd
        val baseWidth = if (availableWidth > 0) {
            availableWidth
        } else {
            // 与 rv_section_list 的实际留白对齐：列表内边距 20dp×2
            // （item_home_section 的外边距只加在标题行上，不影响列表宽度）
            view.context.resources.displayMetrics.widthPixels - dp(view.context, SECTION_LIST_INSET_DP)
        }
        return (baseWidth / CARDS_PER_SCREEN - horizontalMargin).toInt().coerceAtLeast(1)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = data[position]

        // 点击卡片进入作品详情页
        holder.itemView.setOnClickListener { onItemClick(item) }

        holder.title.text = item.title ?: holder.itemView.context.getString(R.string.common_unknown_title)
        holder.views.text = formatCount(item.viewCount)
        holder.likes.text = formatCount(item.likeCount)
        holder.comments.text = formatCount(item.commentCount)
        holder.featured.visibility = if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(holder.itemView.context)) View.VISIBLE else View.GONE

        val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
            item.featuredCoverLink
        } else {
            item.latestCoverLink ?: ""
        }
        val context = holder.itemView.context
        Glide.with(context)
            .load(coverUrl)
            .placeholder(ThemePlaceholder.color(context, R.color.surface_raised))
            .into(holder.cover)

        val student = item.student
        if (student != null) {
            holder.author.text = student.name ?: context.getString(R.string.common_unknown_author)
            Glide.with(context)
                .load(student.avatar)
                .placeholder(ThemePlaceholder.drawable(context, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(holder.avatar)
        } else {
            holder.author.text = context.getString(R.string.common_unknown_author)
            holder.avatar.setImageResource(R.drawable.bg_avatar_placeholder)
        }
        val authorOid = item.studentOid.ifBlank { item.student?.oid.orEmpty() }
        holder.avatar.setOnClickListener { onAvatarClick(authorOid) }
        holder.author.setOnClickListener { onAvatarClick(authorOid) }
    }

    override fun getItemCount(): Int = data.size

    private companion object {
        /** 一屏可见的卡片数（右侧留出下一张的露出部分） */
        const val CARDS_PER_SCREEN = 1.8f

        /** 栏目横向列表的左右内边距之和：item_home_section 里 rv_section_list 的 20dp×2 */
        const val SECTION_LIST_INSET_DP = 40
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun formatCount(count: Int): String {
        return when {
            count >= 1_000_000 -> "${decimal(count / 1_000_000.0)}m"
            count >= 10_000 -> "${decimal(count / 10_000.0)}w"
            count >= 1_000 -> "${decimal(count / 1_000.0)}k"
            else -> count.toString()
        }
    }

    private fun decimal(value: Double): String {
        val rounded = Math.round(value * 10) / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }
}
