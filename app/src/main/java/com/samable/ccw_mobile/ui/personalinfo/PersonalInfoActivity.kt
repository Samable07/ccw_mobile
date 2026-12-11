package com.samable.ccw_mobile.ui.personalinfo

import android.os.Bundle
import android.text.InputFilter
import android.text.Spanned
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.samable.ccw_mobile.ui.widget.AppDialog
import androidx.core.widget.doAfterTextChanged
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityPersonalInfoBinding
import com.samable.ccw_mobile.model.StudentProfileResponse
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.CommunityApi
import com.samable.ccw_mobile.utils.CookieManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 个人信息编辑页：签名（bio）与个人简介（selfIntroduction）。
 *
 * - 两者均以纯文本编辑（不提供 Markdown 语法工具），分别限制 50 / 2048 个字符，
 *   计数按 Unicode 码点算（emoji 记 1 个），超限输入直接截断。
 * - 进入时用 POST /students/profile 拉取当前值填充；保存走 POST /students/update，
 *   请求体仅含 selfIntroduction 与 bio，身份由 Cookie 里的 token 决定。
 * - 有未保存改动时返回会二次确认，避免误触丢失。
 */
class PersonalInfoActivity : BaseActivity() {

    private lateinit var binding: ActivityPersonalInfoBinding

    private val gson = Gson()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    /** 进入页面时服务端返回的原始值，用于判断是否有未保存改动 */
    private var originalSignature = ""
    private var originalIntro = ""

    private var loading = false
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPersonalInfoBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 纯文本 + 长度上限（按码点计数）
        binding.etSignature.filters = arrayOf(CodePointLengthFilter(MAX_SIGNATURE))
        binding.etIntro.filters = arrayOf(CodePointLengthFilter(MAX_INTRO))

        binding.etSignature.doAfterTextChanged { onTextChanged() }
        binding.etIntro.doAfterTextChanged { onTextChanged() }
        updateCounters()
        updateSaveVisibility()

        binding.btnBack.setOnClickListener { confirmDiscardOrFinish() }
        binding.btnSave.setOnClickListener { save() }

        // 系统返回键与标题栏返回一致：有未保存改动先确认
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = confirmDiscardOrFinish()
            }
        )

        load()
    }

    // ===================== 字数计数 =====================

    private fun updateCounters() {
        binding.tvSignatureCount.text = getString(
            R.string.personal_info_char_count,
            codePointLength(binding.etSignature.text),
            MAX_SIGNATURE
        )
        binding.tvIntroCount.text = getString(
            R.string.personal_info_char_count,
            codePointLength(binding.etIntro.text),
            MAX_INTRO
        )
    }

    private fun codePointLength(cs: CharSequence): Int =
        Character.codePointCount(cs, 0, cs.length)

    /** 输入变化：刷新计数 + 有无改动决定右上角勾是否出现 */
    private fun onTextChanged() {
        updateCounters()
        updateSaveVisibility()
    }

    /**
     * 右上角保存勾只在"有未保存改动"时出现：与进入页面时拉到的原始值逐字比对，
     * 改回原样就重新隐藏。用 INVISIBLE 而非 GONE，标题栏高度/间距保持不变。
     */
    private fun updateSaveVisibility() {
        val visible = !loading && hasChanges()
        binding.btnSave.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    /**
     * 按 Unicode 码点计数的输入上限过滤器（系统 LengthFilter 按 UTF-16 单元计数，
     * 一个 emoji 会被算成 2 个字符）。超出部分直接截断，保证输入框内始终不超限。
     */
    private class CodePointLengthFilter(private val max: Int) : InputFilter {
        override fun filter(
            source: CharSequence,
            start: Int,
            end: Int,
            dest: Spanned,
            dstart: Int,
            dend: Int
        ): CharSequence? {
            val kept = StringBuilder(dest).apply { replace(dstart, dend, "") }
            val room = max - Character.codePointCount(kept, 0, kept.length)
            if (room <= 0) return ""
            var used = 0
            var index = start
            while (index < end && used < room) {
                index += Character.charCount(Character.codePointAt(source, index))
                used++
            }
            return if (index >= end) null else source.subSequence(start, index)
        }
    }

    // ===================== 拉取当前资料 =====================

    private fun load() {
        if (loading) return
        loading = true
        val token = CookieManager.getToken(this)
        val studentOid = CookieManager.getStudentOid(this) ?: CookieManager.getUid(this)
        if (token.isNullOrEmpty() || studentOid.isNullOrEmpty()) {
            loading = false
            Toast.makeText(this, R.string.personal_info_load_failed, Toast.LENGTH_SHORT).show()
            return
        }

        thread {
            var message: String? = null
            var signature: String? = null
            var intro: String? = null
            try {
                val body = """{"studentOid": "$studentOid"}"""
                val request = Request.Builder()
                    .url(PROFILE_URL)
                    .post(body.toRequestBody(JSON_MEDIA_TYPE))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()
                client.newCall(request).execute().use { response ->
                    val json = response.body?.string()
                    if (!response.isSuccessful || json == null) {
                        message = getString(R.string.personal_info_load_failed)
                        return@use
                    }
                    val profile = gson.fromJson(json, StudentProfileResponse::class.java)?.body
                    if (profile == null) {
                        message = getString(R.string.personal_info_load_failed)
                        return@use
                    }
                    signature = profile.bio.orEmpty()
                    intro = profile.extraInfo?.selfIntroduction.orEmpty()
                }
            } catch (e: Exception) {
                message = e.message
            }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val sig = signature
                val bio = intro
                if (sig == null || bio == null) {
                    Toast.makeText(
                        this,
                        getString(R.string.personal_info_load_failed) +
                                (message?.let { "：$it" } ?: ""),
                        Toast.LENGTH_SHORT
                    ).show()
                    updateSaveVisibility()
                    return@runOnUiThread
                }
                originalSignature = sig
                originalIntro = bio
                // 用户可能在请求返回前已经开始输入，此时不覆盖
                if (binding.etSignature.text.isNullOrEmpty()) binding.etSignature.setText(sig)
                if (binding.etIntro.text.isNullOrEmpty()) binding.etIntro.setText(bio)
                // 光标归位到开头之外的末尾由 setText 处理，这里仅刷新计数与勾的显隐
                updateCounters()
                updateSaveVisibility()
            }
        }
    }

    // ===================== 保存 =====================

    private fun save() {
        if (saving) return
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            Toast.makeText(this, R.string.personal_info_load_failed, Toast.LENGTH_SHORT).show()
            return
        }

        val signature = binding.etSignature.text?.toString().orEmpty().trim()
        val intro = binding.etIntro.text?.toString().orEmpty()
        if (signature == originalSignature && intro == originalIntro) {
            finish()
            return
        }

        saving = true
        setSavingState(true)

        // JSONObject 负责引号、换行等转义；写操作必须带 a/b 签名头
        val payload = org.json.JSONObject().apply {
            put("selfIntroduction", intro)
            put("bio", signature)
        }

        thread {
            var error: String? = null
            try {
                // 走 CommunityApi：内部用 AbSigner 取 a/b 签名（health/check + base/dateTime）
                // 并统一处理 2xx + status==200 的成功判定，失败时抛出「步骤：原因」
                CommunityApi.signedPost(
                    token,
                    UPDATE_URL,
                    payload,
                    getString(R.string.personal_info_save)
                )
            } catch (e: CommunityApi.ApiError) {
                error = e.message
            } catch (e: Exception) {
                error = e.message
            }
            runOnUiThread {
                saving = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                setSavingState(false)
                if (error == null) {
                    toast(R.string.personal_info_saved)
                    finish()
                } else {
                    toast(
                        getString(R.string.personal_info_save_failed) + "：" +
                                error.orEmpty().ifBlank { "未知错误" }
                    )
                }
            }
        }
    }

    /** 保存中：勾按钮置灰不可点，避免重复提交 */
    private fun setSavingState(inFlight: Boolean) {
        binding.btnSave.isEnabled = !inFlight
        binding.btnSave.alpha = if (inFlight) 0.45f else 1f
    }

    // ===================== 未保存改动确认 =====================

    private fun hasChanges(): Boolean {
        val signature = binding.etSignature.text?.toString().orEmpty().trim()
        val intro = binding.etIntro.text?.toString().orEmpty()
        return signature != originalSignature || intro != originalIntro
    }

    private fun confirmDiscardOrFinish() {
        // 保存进行中不打断请求，避免请求回来时页面已销毁
        if (saving) return
        if (!hasChanges()) {
            finish()
            return
        }
        AppDialog.Builder(this)
            .title(R.string.personal_info_discard_title)
            .message(R.string.personal_info_discard_message)
            .negative(R.string.cancel)
            .positive(R.string.personal_info_discard_confirm) { finish() }
            .show()
    }

    private fun toast(resId: Int) = toast(getString(resId))

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val MAX_SIGNATURE = 50
        const val MAX_INTRO = 2048

        const val PROFILE_URL = "https://community-web.ccw.site/students/profile"
        const val UPDATE_URL = "https://community-web.ccw.site/students/update"

        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
