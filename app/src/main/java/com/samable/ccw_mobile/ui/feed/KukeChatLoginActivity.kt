package com.samable.ccw_mobile.ui.feed

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.KukeChatApi
import kotlin.concurrent.thread

/**
 * KukeChat 登录页。
 *
 * KukeChat 是独立账号体系（不是 CCW 账号），登录接口是脚本里用到的
 * POST /api/v1/auth/cookie-login，返回 access_token；这里保存 token 后供动态页使用。
 * 没有账号的可以点底部链接去网页注册（KukeChat 账号与 CCW 主页绑定在网页端完成）。
 */
class KukeChatLoginActivity : BaseActivity() {

    private lateinit var account: EditText
    private lateinit var password: EditText
    private lateinit var submit: TextView
    private lateinit var error: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_kuke_login)

        findViewById<ImageView>(R.id.iv_kc_back).setOnClickListener { finish() }
        account = findViewById(R.id.et_kc_account)
        password = findViewById(R.id.et_kc_password)
        submit = findViewById(R.id.btn_kc_submit)
        error = findViewById(R.id.tv_kc_error)

        submit.setOnClickListener { doLogin() }
        findViewById<TextView>(R.id.tv_kc_register).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KukeChatApi.WEB_REGISTER_URL)))
        }

        // 已经登录过就直接返回，避免重复登录
        if (KukeChatApi.isLoggedIn(this)) {
            setResult(RESULT_OK)
            finish()
            return
        }
        // 预填上次保存的账号密码，token 失效时方便直接重新登录
        KukeChatApi.savedAccount(this)?.let { account.setText(it) }
        KukeChatApi.savedPassword(this)?.let { password.setText(it) }
    }

    private fun doLogin() {
        val name = account.text?.toString()?.trim().orEmpty()
        val pwd = password.text?.toString().orEmpty()
        if (name.isEmpty() || pwd.isEmpty()) {
            showError("请填写用户名和密码")
            return
        }

        setLoading(true)
        val appContext = applicationContext
        thread {
            try {
                KukeChatApi.login(appContext, name, pwd)
                // 记住账号密码：KukeChat token 失效时自动重新登录
                KukeChatApi.saveCredentials(appContext, name, pwd)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setLoading(false)
                    showError(e.message ?: "登录失败，请稍后再试")
                }
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        submit.isEnabled = !loading
        submit.text = if (loading) "登录中…" else "登录"
        submit.alpha = if (loading) 0.6f else 1f
        if (loading) error.visibility = View.GONE
    }

    private fun showError(message: String) {
        error.text = message
        error.visibility = View.VISIBLE
    }
}
