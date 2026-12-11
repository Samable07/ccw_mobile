package com.samable.ccw_mobile.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.samable.ccw_mobile.ui.widget.AppDialog
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CheckInDetail
import com.samable.ccw_mobile.model.CoinApiResponse
import com.samable.ccw_mobile.ui.coins.CoinsActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 每日自动签到弹窗：用户已登录时，每天第一次进入软件弹出签到提示。
 *
 * 判定「今天是否已签到」复用金币页的 check_in_record/detail 接口：
 * 用 todayIndex 定位今日格子，isCheckIn 为 true 即已签到。
 * 「当天已弹过」记录在 SharedPreferences，按自然日失效。
 */
object CheckInPromptHelper {
    private const val TAG = "CheckInPrompt"
    private const val PREF_NAME = "checkin_prompt"
    private const val KEY_LAST_PROMPT_DATE = "last_prompt_date"
    private const val BASE_URL = "https://community-web.ccw.site/"
    private val gson = Gson()
    private val client = OkHttpClient()

    /** 在主界面进入时调用；已登录且今天尚未弹过时，后台查询签到状态并决定是否弹窗 */
    fun maybeShowPrompt(activity: Activity) {
        val context = activity.applicationContext
        if (!CookieManager.isLoggedIn(context)) return
        if (hasPromptedToday(context)) return
        val cookie = CookieManager.getCookieString(context) ?: return
        // 先记下「今天已处理」，无论查询结果如何今天都不再弹，避免弹窗重复打扰
        markPromptedToday(context)

        thread {
            try {
                if (isCheckedInToday(cookie)) return@thread
                activity.runOnUiThread { showPromptDialog(activity) }
            } catch (e: Exception) {
                Log.e(TAG, "查询签到状态失败", e)
            }
        }
    }

    private fun hasPromptedToday(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_PROMPT_DATE, null) == todayString()
    }

    private fun markPromptedToday(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_PROMPT_DATE, todayString()).apply()
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** 请求签到详情，判断今天是否已签到（异常一律视为未签到，让用户可手动补签） */
    private fun isCheckedInToday(cookie: String): Boolean {
        val body = gson.toJson(mapOf("scene" to "HOMEPAGE"))
        val response = post("check_in_record/detail", body, cookie)
        val parsed: CoinApiResponse<CheckInDetail> = gson.fromJson(
            response,
            object : TypeToken<CoinApiResponse<CheckInDetail>>() {}.type
        )
        val detail = parsed.body ?: return false
        val index = detail.todayIndex ?: return false
        val records = detail.records ?: return false
        return index in records.indices && records[index].isCheckIn == true
    }

    private fun showPromptDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        AppDialog.Builder(activity)
            .title(R.string.checkin_prompt_title)
            .message(R.string.checkin_prompt_message)
            .negative(R.string.checkin_prompt_cancel)
            .positive(R.string.checkin_prompt_confirm) { insertCheckIn(activity) }
            .show()
    }

    /** 复用首页手动签到的插入接口（含 a/b 签名） */
    private fun insertCheckIn(activity: Activity) {
        val cookie = CookieManager.getCookieString(activity.applicationContext) ?: return
        thread {
            var success = false
            try {
                val jsonBody = gson.toJson(mapOf("scene" to "HOMEPAGE"))
                post("check_in_record/insert", jsonBody, cookie)
                success = true
            } catch (e: Exception) {
                Log.e(TAG, "自动签到失败", e)
            }
            activity.runOnUiThread {
                if (success) {
                    Toast.makeText(activity, R.string.coins_checkin_success, Toast.LENGTH_SHORT).show()
                    activity.startActivity(Intent(activity, CoinsActivity::class.java))
                } else {
                    Toast.makeText(activity, R.string.coins_checkin_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** 网关要求 a/b 签名标头，且签名与请求须用同一份 Cookie */
    private fun post(path: String, body: String, cookie: String): String {
        val (a, b) = AbSigner.sign(body, cookie)
        val request = Request.Builder()
            .url(BASE_URL + path)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .addHeader("Cookie", cookie)
            .addHeader("a", a)
            .addHeader("b", b)
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            response.body?.string() ?: error("empty response")
        }
    }
}
