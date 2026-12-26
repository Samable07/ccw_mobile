package com.samable.ccw_mobile.ui.profile

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.samable.ccw_mobile.ui.widget.AppDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ScrollToTopFragment
import com.samable.ccw_mobile.databinding.FragmentProfileBinding
import com.samable.ccw_mobile.ui.settings.SettingsActivity
import com.samable.ccw_mobile.ui.playtime.PlaytimeActivity
import com.samable.ccw_mobile.ui.creation.CreationCenterActivity
import com.samable.ccw_mobile.ui.customkeys.CustomKeysActivity
import com.samable.ccw_mobile.model.StudentProfileResponse
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.login.LoginActivity
import com.samable.ccw_mobile.ui.personalinfo.PersonalInfoActivity
import com.samable.ccw_mobile.utils.AuthSessionManager
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import com.samable.ccw_mobile.utils.UpdateManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

class ProfileFragment : Fragment(), ScrollToTopFragment {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!

    private val gson = Gson()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    companion object {
        private const val REQUEST_LOGIN = 1001
    }

    /** 重复点击底部「我的」时由 MainActivity 调用：NestedScrollView 滚回顶部 */
    override fun scrollToTop() {
        view?.findViewById<androidx.core.widget.NestedScrollView>(R.id.profile_scroll)
            ?.smoothScrollTo(0, 0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // 登录/登出入口点击
        binding.btnLoginEntry.setOnClickListener {
            if (CookieManager.isLoggedIn(requireContext())) {
                showLogoutDialog()
            } else {
                val intent = Intent(requireContext(), LoginActivity::class.java)
                startActivityForResult(intent, REQUEST_LOGIN)
            }
        }

        // 我的主页
        binding.btnMyHomepage.setOnClickListener {
            if (CookieManager.isLoggedIn(requireContext())) {
                startActivity(Intent(requireContext(), HomepageActivity::class.java))
            } else {
                Toast.makeText(requireContext(), "请先登录", Toast.LENGTH_SHORT).show()
            }
        }

        // 设置
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }

        // 检查更新：以飞书云盘文件夹为更新源，详见 utils/UpdateManager
        binding.tvUpdateVersion.text = getString(
            R.string.settings_check_update_desc,
            UpdateManager.currentVersion(requireContext())
        )
        binding.btnCheckUpdate.setOnClickListener { checkUpdate() }

        // 游玩时长
        binding.btnPlaytime.setOnClickListener {
            startActivity(Intent(requireContext(), PlaytimeActivity::class.java))
        }

        // 创作中心
        binding.btnCreationCenter.setOnClickListener {
            startActivity(Intent(requireContext(), CreationCenterActivity::class.java))
        }

        // 自定义按键：按作品设置按键布局与键位映射
        binding.btnCustomKeys.setOnClickListener {
            startActivity(Intent(requireContext(), CustomKeysActivity::class.java))
        }

        // 个人信息：签名 / 个人简介编辑（需登录）
        binding.btnPersonalInfo.setOnClickListener {
            if (CookieManager.isLoggedIn(requireContext())) {
                startActivity(
                    Intent(requireContext(), PersonalInfoActivity::class.java)
                )
            } else {
                Toast.makeText(requireContext(), "请先登录", Toast.LENGTH_SHORT).show()
            }
        }

        updateLoginState()
    }

    override fun onResume() {
        super.onResume()
        updateLoginState()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_LOGIN && resultCode == android.app.Activity.RESULT_OK) {
            updateLoginState()
        }
    }

    // ===================== 检查更新 =====================

    private var checkingUpdate = false

    /**
     * 手动检查更新（「我的」页点击）：对“无更新/失败”给出提示；
     * 启动时静默检查走 MainActivity，仅在发现新版本时弹窗。
     */
    private fun checkUpdate() {
        if (checkingUpdate) return
        checkingUpdate = true
        // 用 Application Context 做网络与取版本号，避免 Fragment 视图销毁后仍持有 Activity
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            var failed = false
            val info = try {
                UpdateManager.checkForUpdate(appContext)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                null
            } finally {
                checkingUpdate = false
            }
            val host = activity ?: return@launch
            if (!isAdded || _binding == null || host.isFinishing || host.isDestroyed) return@launch
            when {
                info != null -> UpdateManager.showUpdateDialog(host, info)
                failed -> Toast.makeText(host, R.string.update_check_failed, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(host, R.string.update_already_latest, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateLoginState() {
        val isLoggedIn = CookieManager.isLoggedIn(requireContext())
        if (isLoggedIn) {
            val uid = CookieManager.getUid(requireContext())
            binding.tvLoginText.text = "登出账号"
            binding.ivLoginIcon.setImageResource(R.drawable.ic_logout)
            // 登出是就地动作，没有下一页，隐藏右侧箭头
            binding.ivLoginChevron.visibility = android.view.View.GONE
            binding.nickname.text = "用户"
            binding.tvUid.text = "UID: $uid"
            // 拉取个人资料（头像、昵称、UID、背景图）
            loadProfile()
        } else {
            binding.tvLoginText.text = "登录账号"
            binding.ivLoginIcon.setImageResource(R.drawable.ic_login)
            binding.ivLoginChevron.visibility = android.view.View.VISIBLE
            binding.nickname.text = "游客"
            binding.tvUid.text = "UID: "
            binding.avatar.setImageResource(R.drawable.bg_avatar_placeholder)
            binding.ivBackground.setImageResource(R.drawable.polina_kondrashova_unsplash)
        }
    }

    /**
     * 调用 POST /students/profile 拉取个人资料：
     * 先用缓存立即渲染（避免闪烁），再后台刷新并更新缓存
     */
    private fun loadProfile() {
        val context = requireContext()

        // 第一步：用缓存立即渲染
        applyProfile(
            avatar = CookieManager.getProfileAvatar(context),
            name = CookieManager.getProfileName(context),
            number = CookieManager.getProfileNumber(context),
            cover = CookieManager.getProfileCover(context)
        )

        val token = CookieManager.getToken(context)
        val studentOid = CookieManager.getStudentOid(context) ?: CookieManager.getUid(context)
        if (token == null || studentOid.isNullOrEmpty()) return

        // 第二步：后台拉取最新资料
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
                    val profileResponse = gson.fromJson(json, StudentProfileResponse::class.java)
                    val profile = profileResponse.body
                    if (profile != null) {
                        val avatar = profile.avatar
                        val name = profile.name
                        val number = profile.studentNumber
                        val cover = profile.memberArchive?.homepageCover

                        // 更新缓存
                        CookieManager.saveProfile(context, avatar, name, number, cover)

                        activity?.runOnUiThread {
                            if (_binding == null) return@runOnUiThread
                            applyProfile(avatar, name, number, cover)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("Profile", "加载个人资料失败：${e.message}")
            }
        }
    }

    /**
     * 将个人资料渲染到界面（头像/昵称/UID/背景图）
     */
    private fun applyProfile(avatar: String?, name: String?, number: String?, cover: String?) {
        // 昵称
        name?.takeIf { it.isNotBlank() }?.let {
            binding.nickname.text = it
        }
        // UID（学号）
        number?.takeIf { it.isNotBlank() }?.let {
            binding.tvUid.text = "UID: $it"
        }
        // 头像
        if (!avatar.isNullOrEmpty()) {
            Glide.with(binding.avatar)
                .load(avatar)
                .placeholder(ThemePlaceholder.drawable(binding.avatar.context, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(binding.avatar)
        }
        // 背景图
        if (!cover.isNullOrEmpty()) {
            Glide.with(binding.ivBackground)
                .load(cover)
                .placeholder(R.drawable.polina_kondrashova_unsplash)
                .centerCrop()
                .into(binding.ivBackground)
        }
    }

    private fun showLogoutDialog() {
        AppDialog.Builder(requireContext())
            .title(R.string.dialog_logout_title)
            .message(R.string.dialog_logout_message)
            .negative(R.string.cancel)
            .positive(R.string.dialog_ok) { performLogout() }
            .show()
    }

    /** 服务端注销进行中：忽略重复点击的「登出」 */
    private var loggingOut = false

    /**
     * 退出登录。与网页端一致：先让服务端作废 token，再清本机登录态。
     * 服务端注销不了（断网等）时不悄悄退出，交给用户决定是否仍要在这台设备上退出。
     */
    private fun performLogout() {
        if (loggingOut) return
        loggingOut = true
        // 请求期间用户可能离开「我的」页，清理本机登录态不能因此半途而废，所以不挂在视图生命周期上
        val appContext = requireContext().applicationContext
        val token = CookieManager.getToken(appContext)
        CoroutineScope(Dispatchers.IO).launch {
            val revoked = try {
                AuthSessionManager.logoutFromServer(token.orEmpty())
                true
            } catch (e: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                loggingOut = false
                if (revoked) {
                    clearLocalSession(appContext)
                } else if (_binding != null && isAdded) {
                    // 页面已经离开就保持登录，不做提示，下次再退
                    showLogoutFailedDialog()
                }
            }
        }
    }

    private fun showLogoutFailedDialog() {
        AppDialog.Builder(requireContext())
            .title(R.string.logout_failed_title)
            .message(R.string.logout_failed_message)
            .negative(R.string.cancel)
            .positive(R.string.logout_anyway) { clearLocalSession(requireContext().applicationContext) }
            .show()
    }

    /** 只清本机登录态，不影响服务端的 token */
    private fun clearLocalSession(context: android.content.Context) {
        CookieManager.clearSession(context)
        // 退出登录时一并清掉动态页的 KukeChat 会话和保存的自动登录密码
        com.samable.ccw_mobile.utils.KukeChatApi.logoutAndForget(context)
        if (_binding != null && isAdded) {
            updateLoginState()
            Toast.makeText(context, "已登出", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
