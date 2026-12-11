package com.samable.ccw_mobile.ui.login

import android.os.Bundle
import android.widget.Toast
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.samable.ccw_mobile.databinding.ActivityLoginBinding
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.LoginAccount
import com.samable.ccw_mobile.utils.LoginAccountManager
import com.samable.ccw_mobile.utils.RetrofitClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class LoginActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var binding: ActivityLoginBinding
    private var avatarAdapter: AvatarAdapter? = null
    private var selectedAccount: LoginAccount? = null
    private var isDeleteMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 返回按钮 + 状态栏避让（统一样式，与其它页面一致）
        binding.ivBack.setOnClickListener { finish() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.ivBack) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            (v.layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin = 16 + top
            v.requestLayout()
            insets
        }

        // 初始化头像列表
        setupAvatarList()

        // 加载记住密码状态
        val remember = LoginAccountManager.isRememberPassword(this)
        binding.cbRememberPassword.isChecked = remember

        binding.cbRememberPassword.setOnCheckedChangeListener { _, isChecked ->
            LoginAccountManager.setRememberPassword(this, isChecked)
            if (!isChecked) {
                // 取消记住密码时，清空所有保存的密码
                val accounts = LoginAccountManager.getAccounts(this).map {
                    LoginAccount(it.uid, "", it.avatarUrl)
                }
                LoginAccountManager.saveAccounts(this, accounts)
            }
        }

        binding.btnLogin.setOnClickListener {
            doLogin()
        }

        // 自动填充上次登录的账号
        val accounts = LoginAccountManager.getAccounts(this)
        if (accounts.isNotEmpty()) {
            val lastAccount = accounts.last()
            selectedAccount = lastAccount
            binding.etUid.setText(lastAccount.uid)
            if (remember && lastAccount.password.isNotEmpty()) {
                binding.etPassword.setText(lastAccount.password)
            }
        }
    }

    private fun setupAvatarList() {
        val accounts = LoginAccountManager.getAccounts(this)
        if (accounts.isEmpty()) {
            binding.rvAvatarList.visibility = android.view.View.GONE
            avatarAdapter = null
            return
        }
        binding.rvAvatarList.visibility = android.view.View.VISIBLE
        avatarAdapter = AvatarAdapter(
            accounts,
            onAvatarSelected = { account ->
                selectedAccount = account
                binding.etUid.setText(account.uid)
                if (LoginAccountManager.isRememberPassword(this) && account.password.isNotEmpty()) {
                    binding.etPassword.setText(account.password)
                } else {
                    binding.etPassword.setText("")
                }
            },
            onDeleteAccount = { account ->
                // 删除该账号登录记录
                LoginAccountManager.removeAccount(this, account.uid)
                isDeleteMode = false
                setupAvatarList()
                if (selectedAccount?.uid == account.uid) {
                    selectedAccount = null
                    binding.etUid.setText("")
                    binding.etPassword.setText("")
                }
            },
            onAddAccount = {
                // 添加账号：清空预填的账号和密码
                binding.etUid.setText("")
                binding.etPassword.setText("")
                selectedAccount = null
                isDeleteMode = false
                avatarAdapter?.setDeleteMode(false)
                avatarAdapter?.clearSelection()
            },
            onDeleteToggle = {
                // 切换删除模式
                isDeleteMode = !isDeleteMode
                avatarAdapter?.setDeleteMode(isDeleteMode)
            }
        )
        binding.rvAvatarList.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvAvatarList.adapter = avatarAdapter
    }

    private fun doLogin() {
        val uid = binding.etUid.text.toString().trim()
        val password = binding.etPassword.text.toString().trim()

        if (uid.isEmpty()) {
            binding.etUid.error = "请输入 UID"
            return
        }
        if (password.isEmpty()) {
            binding.etPassword.error = "请输入密码"
            return
        }

        binding.btnLogin.isEnabled = false
        binding.progressBar.visibility = android.view.View.VISIBLE
        binding.tvLoginError.visibility = android.view.View.GONE

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val json = JSONObject().apply {
                    put("loginKey", uid)
                    put("clientCode", "STUDY_COMMUNITY")
                    put("password", password)
                    put("extra", "{\"device\":\"Android\",\"browser\":\"CCW Mobile\"}")
                }.toString()

                val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())
                val response = RetrofitClient.api.login(body).execute()

                withContext(Dispatchers.Main) {
                    if (response.isSuccessful) {
                        val result = response.body()?.string() ?: ""
                        val obj = JSONObject(result)
                        val code = obj.optString("code")

                        if (code == "200") {
                            val cookieHeader = response.headers()["Set-Cookie"]
                            val token = parseToken(cookieHeader)

                            if (token != null) {
                                CookieManager.saveToken(this@LoginActivity, token)
                                CookieManager.saveUid(this@LoginActivity, uid)

                                // 顺带保存 cookie-user-id（OSS 上传凭证解密需要）
                                parseCookieValue(cookieHeader, "cookie-user-id")?.let {
                                    CookieManager.saveCookieUserId(this@LoginActivity, it)
                                }

                                // 保存账号
                                val account = LoginAccount(uid, password)
                                LoginAccountManager.saveAccount(this@LoginActivity, account)

                                // 保存记住密码状态
                                LoginAccountManager.setRememberPassword(
                                    this@LoginActivity,
                                    binding.cbRememberPassword.isChecked
                                )

                                // 异步抓取个人资料（头像/昵称）并缓存
                                fetchAndSaveProfile(uid)

                                Toast.makeText(this@LoginActivity, "登录成功", Toast.LENGTH_SHORT).show()
                                setResult(RESULT_OK)
                                finish()
                            } else {
                                showError("获取Token失败")
                            }
                        } else {
                            val msg = obj.optString("msg", "登录失败")
                            showError(msg)
                        }
                    } else {
                        showError("网络请求失败")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    showError(e.message ?: "未知错误")
                }
            } finally {
                withContext(Dispatchers.Main) {
                    binding.btnLogin.isEnabled = true
                    binding.progressBar.visibility = android.view.View.GONE
                }
            }
        }
    }

    private fun parseToken(cookie: String?): String? = parseCookieValue(cookie, "token")

    private fun parseCookieValue(cookie: String?, name: String): String? {
        if (cookie.isNullOrEmpty()) return null
        val regex = ("(?:^|;\\s*)" + Regex.escape(name) + "=([^;]+)").toRegex()
        return regex.find(cookie)?.groupValues?.get(1)
    }

    /**
     * 登录成功后异步抓取个人资料（头像/昵称/背景图），
     * 保存到账号列表并缓存，供登录页、"我的"页、首页展示
     */
    private fun fetchAndSaveProfile(uid: String) {
        val token = CookieManager.getToken(this) ?: return
        val studentOid = CookieManager.getStudentOid(this) ?: uid
        if (studentOid.isEmpty()) return

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val json = JSONObject().apply {
                    put("studentOid", studentOid)
                }.toString()
                val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/students/profile")
                    .post(body)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()
                val okClient = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val response = okClient.newCall(request).execute()
                val result = response.body?.string()
                if (response.isSuccessful && result != null) {
                    val body = JSONObject(result).optJSONObject("body")
                    val avatar = body?.optString("avatar")
                    val name = body?.optString("name")
                    val number = body?.optString("studentNumber")
                    val cover = body?.optJSONObject("memberArchive")?.optString("homepageCover")

                    // 更新账号记录（头像 + 昵称）
                    if (!avatar.isNullOrEmpty() || !name.isNullOrEmpty()) {
                        val accounts = LoginAccountManager.getAccounts(this@LoginActivity).toMutableList()
                        val index = accounts.indexOfFirst { it.uid == uid }
                        if (index >= 0) {
                            accounts[index] = accounts[index].copy(
                                avatarUrl = avatar,
                                nickname = name?.takeIf { it.isNotBlank() }
                            )
                            LoginAccountManager.saveAccounts(this@LoginActivity, accounts)
                        }
                    }
                    // 缓存完整资料，供"我的"页和首页头像使用
                    CookieManager.saveProfile(this@LoginActivity, avatar, name, number, cover)
                }
            } catch (_: Exception) {
                // 资料获取失败不阻塞登录流程
            }
        }
    }

    private fun showError(msg: String) {
        binding.tvLoginError.text = msg
        binding.tvLoginError.visibility = android.view.View.VISIBLE
    }
}