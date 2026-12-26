package com.samable.ccw_mobile.ui.login

import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityLoginBinding
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.LoginAccount
import com.samable.ccw_mobile.utils.LoginAccountManager
import com.samable.ccw_mobile.utils.RetrofitClient
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.SmsLoginApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import kotlin.math.max

class LoginActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    /** 登录方式：账号密码（原有方式）/ 手机验证码 */
    private enum class Mode { PASSWORD, SMS }

    private companion object {
        private const val STATE_MODE = "mode"
        private const val STATE_SMS_COUNTDOWN_END = "sms_countdown_end"
        private const val STATE_SMS_SENT_TO = "sms_sent_to"

        /** 与网页端一致：验证码发出后 60 秒才能重新获取 */
        private const val SMS_COUNTDOWN_MILLIS = 60_000L

        /** 中国大陆手机号（网页端 86 区号下的校验规则） */
        private val MAINLAND_PHONE = Regex("^1\\d{10}$")

        /** 短信验证码：一般 6 位，部分场景 4 位 */
        private val SMS_CODE = Regex("^\\d{4,6}$")

        private const val DISABLED_ALPHA = 0.5f

        /** 验证码登录前必须同意的三份协议（与网页端登录弹窗相同） */
        private val AGREEMENTS = listOf(
            R.string.login_agreement_user to "https://www.ccw.site/agreement/user",
            R.string.login_agreement_privacy to "https://www.ccw.site/agreement/privacy",
            R.string.login_agreement_kids to "https://www.ccw.site/agreement/kidprivacy"
        )
    }

    private lateinit var binding: ActivityLoginBinding
    private var avatarAdapter: AvatarAdapter? = null
    private var selectedAccount: LoginAccount? = null
    private var isDeleteMode = false
    /** 用户点了「添加账号」在手动输入，切登录方式时不要自动带出其他账号 */
    private var manualEntry = false

    private var mode = Mode.PASSWORD

    // ===================== 手机验证码登录的状态 =====================
    private var countdownJob: Job? = null
    /** 「重新获取」倒计时的截止时刻（elapsedRealtime），随页面重建保存；0 表示还没发过 */
    private var countdownEndAt = 0L
    private var smsSending = false
    /** 最近一次成功发送验证码的手机号，用来在用户改号后隐藏「已发送至」提示 */
    private var smsSentTo: String? = null
    private var captchaDialog: SliderCaptchaDialog? = null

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

        // 键盘弹出时把滚动区垫高（edge-to-edge 下 adjustResize 不会自动缩内容），表单能滚到键盘上方
        val scrollBottom = binding.scrollLogin.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollLogin) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, scrollBottom + max(ime, nav))
            insets
        }

        setupModeSwitch()
        setupSmsForm()

        // 初始化头像列表
        setupAvatarList()

        // 加载记住密码状态
        val remember = LoginAccountManager.isRememberPassword(this)
        binding.cbRememberPassword.isChecked = remember

        binding.cbRememberPassword.setOnCheckedChangeListener { _, isChecked ->
            LoginAccountManager.setRememberPassword(this, isChecked)
            if (!isChecked) {
                // 取消记住密码时，清空所有保存的密码
                val accounts = LoginAccountManager.getAccounts(this).map { it.copy(password = "") }
                LoginAccountManager.saveAccounts(this, accounts)
            }
        }

        binding.btnLogin.setOnClickListener {
            if (mode == Mode.PASSWORD) doLogin() else doLoginByPhone()
        }

        // 恢复登录方式与倒计时；没有可恢复的默认看上次登录的账号：验证码登录且没存密码的直接进验证码模式
        val accounts = LoginAccountManager.getAccounts(this)
        val lastUid = LoginAccountManager.getLastAccountUid(this)
        val lastAccount = accounts.lastOrNull { it.uid == lastUid } ?: accounts.lastOrNull()
        val prefersSms = lastAccount != null &&
            lastAccount.password.isEmpty() && !lastAccount.phone.isNullOrEmpty()
        mode = savedInstanceState?.getString(STATE_MODE)
            ?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
            ?: if (prefersSms) Mode.SMS else Mode.PASSWORD
        countdownEndAt = savedInstanceState?.getLong(STATE_SMS_COUNTDOWN_END) ?: 0L
        smsSentTo = savedInstanceState?.getString(STATE_SMS_SENT_TO)
        renderMode()
        runCountdown()
        // 「已发送至」是否还对得上号，由手机号输入框恢复文字时的监听再判断一次
        smsSentTo?.let { showSmsSentTo(it) }

        // 自动填充上次登录的账号（当前方式用不了它就不选中、不填充）
        val prefillAccount = lastAccount?.takeIf { isAccountCompatible(it, mode) }
        if (prefillAccount != null) {
            selectedAccount = prefillAccount
            avatarAdapter?.selectUid(prefillAccount.uid)
            fillFormForAccount(prefillAccount)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MODE, mode.name)
        outState.putLong(STATE_SMS_COUNTDOWN_END, countdownEndAt)
        outState.putString(STATE_SMS_SENT_TO, smsSentTo)
    }

    override fun onDestroy() {
        captchaDialog?.dismiss()
        captchaDialog = null
        countdownJob?.cancel()
        super.onDestroy()
    }

    // ===================== 登录方式切换 =====================

    private fun setupModeSwitch() {
        binding.segModePassword.setOnClickListener { switchMode(Mode.PASSWORD) }
        binding.segModeSms.setOnClickListener { switchMode(Mode.SMS) }
    }

    private fun switchMode(target: Mode) {
        if (mode == target) return
        mode = target
        syncAvatarSelectionWithMode()
        renderMode()
    }

    /**
     * 账号是否适用于指定登录方式：验证码方式需要账号存有手机号，密码方式需要
     * 存有密码（或本就没留手机号、只能走密码）。与点击头像时的分流规则一致。
     */
    private fun isAccountCompatible(account: LoginAccount, target: Mode): Boolean =
        if (target == Mode.SMS) {
            !account.phone.isNullOrEmpty()
        } else {
            account.password.isNotEmpty() || account.phone.isNullOrEmpty()
        }

    /**
     * 切换登录方式后同步头像选中态与表单：
     * 当前账号在新方式下用得了就保持选中并带出对应信息（手机号或 UID+密码）；
     * 用不了就取消选中并清空预填内容，不自动改选其他账号。
     */
    private fun syncAvatarSelectionWithMode() {
        val account = selectedAccount
        if (account != null && isAccountCompatible(account, mode)) {
            fillFormForAccount(account)
            return
        }
        // 「添加账号」时用户是自己输入，切换登录方式不清空也不自动带出
        if (account == null && manualEntry) return
        if (account != null) {
            selectedAccount = null
            avatarAdapter?.clearSelection()
        }
        clearPrefilledFields()
    }

    /** 按当前登录方式把账号信息填进对应输入框（密码仅在勾选记住密码时带出） */
    private fun fillFormForAccount(account: LoginAccount) {
        if (mode == Mode.SMS) {
            binding.etPhone.setText(account.phone ?: "")
            binding.etCode.setText("")
        } else {
            binding.etUid.setText(account.uid)
            if (LoginAccountManager.isRememberPassword(this) && account.password.isNotEmpty()) {
                binding.etPassword.setText(account.password)
            } else {
                binding.etPassword.setText("")
            }
        }
    }

    /** 取消选中账号时清掉所有预填内容，避免头像未选中却还留着上一个账号的信息 */
    private fun clearPrefilledFields() {
        binding.etUid.setText("")
        binding.etPassword.setText("")
        binding.etPhone.setText("")
        binding.etCode.setText("")
    }

    /** 按当前登录方式切换表单显隐与分段控件选中态，并清掉上一套表单留下的报错 */
    private fun renderMode() {
        val sms = mode == Mode.SMS
        binding.containerPassword.visibility = if (sms) android.view.View.GONE else android.view.View.VISIBLE
        binding.containerSms.visibility = if (sms) android.view.View.VISIBLE else android.view.View.GONE
        styleSegment(binding.segModePassword, !sms)
        styleSegment(binding.segModeSms, sms)
        clearErrors()
    }

    /** 分段控件选中态：选中项白底滑块 + 加粗主文字色，未选中次色（与游玩时长页一致） */
    private fun styleSegment(view: TextView, selected: Boolean) {
        view.setBackgroundResource(if (selected) R.drawable.bg_playtime_seg_selected else 0)
        view.setTextColor(getColor(if (selected) R.color.text_primary else R.color.text_secondary))
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun clearErrors() {
        binding.tilUid.error = null
        binding.tilPassword.error = null
        binding.tilPhone.error = null
        binding.tilCode.error = null
        binding.etUid.error = null
        binding.etPassword.error = null
        binding.tvLoginError.visibility = android.view.View.GONE
    }

    private fun setLoading(loading: Boolean) {
        binding.btnLogin.isEnabled = !loading
        binding.progressBar.visibility = if (loading) android.view.View.VISIBLE else android.view.View.GONE
        if (loading) binding.tvLoginError.visibility = android.view.View.GONE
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
                manualEntry = false
                selectedAccount = account
                if (account.password.isNotEmpty() || account.phone.isNullOrEmpty()) {
                    // 有密码（或没留手机号）：走账号密码
                    switchMode(Mode.PASSWORD)
                    binding.etUid.setText(account.uid)
                    if (LoginAccountManager.isRememberPassword(this) && account.password.isNotEmpty()) {
                        binding.etPassword.setText(account.password)
                    } else {
                        binding.etPassword.setText("")
                    }
                } else {
                    // 验证码登录过的账号没存密码：切到验证码模式并带出手机号
                    switchMode(Mode.SMS)
                    binding.etPhone.setText(account.phone)
                    binding.etCode.setText("")
                }
            },
            onDeleteAccount = { account ->
                // 删除该账号登录记录
                LoginAccountManager.removeAccount(this, account.uid)
                isDeleteMode = false
                setupAvatarList()
                if (selectedAccount?.uid == account.uid) {
                    selectedAccount = null
                    clearPrefilledFields()
                }
            },
            onAddAccount = {
                // 添加账号：清空预填的账号、密码和手机号
                clearPrefilledFields()
                manualEntry = true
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

    // ===================== 账号密码登录（原有方式） =====================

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

        setLoading(true)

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
                                completeLogin(uid, token, parseCookieValue(cookieHeader, "cookie-user-id"))

                                // 保存账号
                                val account = LoginAccount(uid, password)
                                LoginAccountManager.saveAccount(this@LoginActivity, account)
                                LoginAccountManager.setLastAccountUid(this@LoginActivity, uid)

                                // 保存记住密码状态
                                LoginAccountManager.setRememberPassword(
                                    this@LoginActivity,
                                    binding.cbRememberPassword.isChecked
                                )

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
                    setLoading(false)
                }
            }
        }
    }

    /**
     * 两种登录方式共用：落盘登录态（token / UID / cookie-user-id），
     * 并异步抓取头像昵称缓存到账号列表与「我的」页
     */
    private fun completeLogin(uid: String, token: String, cookieUserId: String?) {
        CookieManager.saveToken(this, token)
        CookieManager.saveUid(this, uid)
        // 顺带保存 cookie-user-id（OSS 上传凭证解密需要）
        cookieUserId?.let { CookieManager.saveCookieUserId(this, it) }
        fetchAndSaveProfile(uid)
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

    // ===================== 手机验证码登录 =====================

    private fun setupSmsForm() {
        binding.btnSendCode.setOnClickListener { requestSmsCode() }
        binding.etCode.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                doLoginByPhone()
                true
            } else {
                false
            }
        }
        // 改了手机号，「已发送至 xxx」就不再对得上，隐藏掉
        binding.etPhone.doAfterTextChanged { text ->
            if (text?.toString()?.trim() != smsSentTo) binding.tvSmsStatus.visibility = android.view.View.GONE
        }
        // 描边/基线级别的对齐：TextInputLayout 顶部含浮动标签留白，纯 XML 约束会对不齐
        binding.etCode.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSendCodeButtonBounds() }
        binding.etPhone.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncPhonePrefixBaseline() }
        binding.tilPhone.prefixTextView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncPhonePrefixBaseline()
        }
        binding.etCode.post { syncSendCodeButtonBounds() }
        binding.etPhone.post { syncPhonePrefixBaseline() }
        setupAgreement()
        renderSendCodeButton()
    }

    /** 获取验证码按钮跟随验证码输入框的实际描边高度与位置，上下边与输入框对齐 */
    private fun syncSendCodeButtonBounds() {
        val et = binding.etCode
        val til = binding.tilCode
        val btn = binding.btnSendCode
        if (!et.isAttachedToWindow || !til.isAttachedToWindow || et.height <= 0 || til.height <= 0) return
        val etLoc = IntArray(2)
        val tilLoc = IntArray(2)
        et.getLocationInWindow(etLoc)
        til.getLocationInWindow(tilLoc)
        val topOffset = etLoc[1] - tilLoc[1]
        val lp = btn.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (lp.height != et.height || lp.topMargin != topOffset) {
            lp.height = et.height
            lp.topMargin = topOffset
            btn.layoutParams = lp
        }
    }

    /** 「+86」与手机号文字基线对齐（字幕/行高差异导致默认基线略有高低） */
    private fun syncPhonePrefixBaseline() {
        val et = binding.etPhone
        val prefix = binding.tilPhone.prefixTextView
        if (!et.isAttachedToWindow || !prefix.isAttachedToWindow || et.height <= 0 || prefix.height <= 0) return
        val etLoc = IntArray(2)
        val prefixLoc = IntArray(2)
        et.getLocationInWindow(etLoc)
        prefix.getLocationInWindow(prefixLoc)
        val dy = (etLoc[1] + et.baseline) - (prefixLoc[1] + prefix.baseline)
        if (dy != 0 && kotlin.math.abs(dy) < 40) {
            prefix.translationY += dy.toFloat()
        }
    }

    /**
     * 协议文字：三个协议名可点击（站内链接走原生页，否则浏览器打开），
     * 点在空白处切换勾选
     */
    private fun setupAgreement() {
        val links = getString(
            R.string.login_agree_format,
            *AGREEMENTS.map { getString(it.first) }.toTypedArray()
        )
        val text = SpannableString(getString(R.string.login_agree_prefix) + " " + links)
        val plain = text.toString()
        var from = 0
        AGREEMENTS.forEach { (titleRes, url) ->
            // 从上一段之后找，避免「隐私政策」命中「儿童隐私政策」这类包含关系
            val start = plain.indexOf(getString(titleRes), from)
            if (start < 0) return@forEach
            val end = start + getString(titleRes).length
            from = end
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    SiteLinkRouter.openOrBrowser(widget.context, url)
                }
            }, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        binding.tvSmsAgreement.text = text
        binding.tvSmsAgreement.movementMethod = AgreementMovementMethod()
        binding.tvSmsAgreement.setOnClickListener { binding.cbSmsAgree.toggle() }
    }

    /**
     * 获取验证码：先不带人机验证直接发；服务端要求验证（sendResult=2）时弹滑块，
     * 通过后带着验证凭据重发
     */
    private fun requestSmsCode(captcha: JSONObject? = null) {
        if (smsSending || isCountingDown()) return
        val phone = binding.etPhone.text.toString().trim()
        if (!MAINLAND_PHONE.matches(phone)) {
            binding.tilPhone.error = getString(R.string.login_phone_invalid)
            return
        }
        if (!binding.cbSmsAgree.isChecked) {
            showError(getString(R.string.login_agree_required))
            return
        }

        smsSending = true
        binding.tilPhone.error = null
        binding.tvLoginError.visibility = android.view.View.GONE
        renderSendCodeButton()

        lifecycleScope.launch {
            val result = ioCatching { SmsLoginApi.sendCode(phone, captcha) }
            smsSending = false
            when (result) {
                SmsLoginApi.SendResult.Sent -> {
                    smsSentTo = phone
                    showSmsSentTo(phone)
                    startCountdown()
                }

                SmsLoginApi.SendResult.NeedCaptcha -> showCaptchaDialog()

                is SmsLoginApi.SendResult.Rejected -> showError(
                    result.message.ifBlank { getString(R.string.login_sms_send_failed) }
                )

                // 网络异常
                null -> showError(getString(R.string.login_network_error))
            }
            renderSendCodeButton()
        }
    }

    private fun showSmsSentTo(phone: String) {
        binding.tvSmsStatus.text = getString(R.string.login_sms_sent, SmsLoginApi.COUNTRY_CODE, phone)
        binding.tvSmsStatus.visibility = android.view.View.VISIBLE
    }

    private fun showCaptchaDialog() {
        val dialog = captchaDialog ?: SliderCaptchaDialog(this).also { captchaDialog = it }
        dialog.show { captcha -> requestSmsCode(captcha) }
    }

    private fun isCountingDown() = countdownEndAt > SystemClock.elapsedRealtime()

    private fun startCountdown() {
        countdownEndAt = SystemClock.elapsedRealtime() + SMS_COUNTDOWN_MILLIS
        runCountdown()
    }

    /** 每秒刷新「Ns后重试」，到点恢复成「重新获取验证码」；倒计时已过期时只恢复按钮 */
    private fun runCountdown() {
        countdownJob?.cancel()
        countdownJob = lifecycleScope.launch {
            while (true) {
                val left = countdownEndAt - SystemClock.elapsedRealtime()
                if (left <= 0) break
                val seconds = (left + 999) / 1000
                binding.btnSendCode.text = getString(R.string.login_sms_countdown, seconds)
                binding.btnSendCode.isEnabled = false
                binding.btnSendCode.alpha = DISABLED_ALPHA
                // 睡到下一个整秒边界，固定 delay(1000) 会积累误差导致跳秒
                delay(left - (seconds - 1) * 1000 + 1)
            }
            renderSendCodeButton()
        }
    }

    /** 发送中 / 倒计时中禁用，没发过时是「获取验证码」，发过之后是「重新获取验证码」 */
    private fun renderSendCodeButton() {
        val enabled = !smsSending && !isCountingDown()
        when {
            smsSending -> binding.btnSendCode.text = getString(R.string.login_sms_sending)
            enabled -> binding.btnSendCode.text =
                getString(if (countdownEndAt == 0L) R.string.login_sms_send else R.string.login_sms_resend)
            // 倒计时进行中，文字由 runCountdown 每秒刷新
        }
        binding.btnSendCode.isEnabled = enabled
        binding.btnSendCode.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    private fun doLoginByPhone() {
        val phone = binding.etPhone.text.toString().trim()
        val code = binding.etCode.text.toString().trim()
        if (!MAINLAND_PHONE.matches(phone)) {
            binding.tilPhone.error = getString(R.string.login_phone_invalid)
            return
        }
        if (!SMS_CODE.matches(code)) {
            binding.tilCode.error = getString(R.string.login_sms_code_invalid)
            return
        }
        if (!binding.cbSmsAgree.isChecked) {
            showError(getString(R.string.login_agree_required))
            return
        }

        setLoading(true)
        lifecycleScope.launch {
            val result = ioCatching { SmsLoginApi.login(phone, code) }
            when (result) {
                is SmsLoginApi.LoginResult.Success -> onPhoneLoginSuccess(result.session, phone)

                is SmsLoginApi.LoginResult.Rejected -> {
                    setLoading(false)
                    // 与网页端一致：失败提示挂在验证码输入框下面
                    binding.tilCode.error = result.message.ifBlank { getString(R.string.login_sms_wrong) }
                }

                // 网络异常
                null -> {
                    setLoading(false)
                    showError(getString(R.string.login_network_error))
                }
            }
        }
    }

    private fun onPhoneLoginSuccess(session: SmsLoginApi.LoggedIn, phone: String) {
        val uid = session.accountObjectId
        val token = session.token
        if (token.isNullOrBlank() || uid.isBlank()) {
            setLoading(false)
            showError("获取Token失败")
            return
        }
        completeLogin(uid, token, session.cookieUserId)
        LoginAccountManager.savePhoneAccount(this, uid, phone)
        LoginAccountManager.setLastAccountUid(this, uid)

        Toast.makeText(
            this,
            getString(if (session.isNewAccount) R.string.login_sms_registered else R.string.toast_login_success),
            Toast.LENGTH_SHORT
        ).show()
        setResult(RESULT_OK)
        finish()
    }

    /**
     * 协议文字上的点击分发：落在链接上走 ClickableSpan，落在空白处交给 TextView 自己的点击（切换勾选）。
     * [LinkMovementMethod] 会吞掉全部触摸，不这么处理的话 OnClickListener 永远收不到。
     */
    private class AgreementMovementMethod : LinkMovementMethod() {
        override fun onTouchEvent(widget: TextView, buffer: Spannable, event: MotionEvent): Boolean {
            val handled = super.onTouchEvent(widget, buffer, event)
            if (event.actionMasked == MotionEvent.ACTION_UP && !isOnLink(widget, event)) {
                widget.performClick()
            }
            return handled
        }

        private fun isOnLink(widget: TextView, event: MotionEvent): Boolean {
            val layout: Layout = widget.layout ?: return false
            val x = event.x - widget.totalPaddingLeft + widget.scrollX
            val y = event.y - widget.totalPaddingTop + widget.scrollY
            val line = layout.getLineForVertical(y.toInt())
            val offset = layout.getOffsetForHorizontal(line, x)
            val text = widget.text as? Spanned ?: return false
            return text.getSpans(offset, offset, ClickableSpan::class.java).isNotEmpty()
        }
    }
}
