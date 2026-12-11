package com.samable.ccw_mobile.ui.coins

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityCoinsBinding
import com.samable.ccw_mobile.model.CheckInDetail
import com.samable.ccw_mobile.model.CoinApiResponse
import com.samable.ccw_mobile.model.CurrencyAccount
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.AbSigner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class CoinsActivity : BaseActivity() {
    private lateinit var binding: ActivityCoinsBinding
    private val adapter = CoinsAdapter()
    private val gson = Gson()
    private val client = OkHttpClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCoinsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.tvMonth.text = getString(R.string.my_coins)
        binding.rvCoinCycle.layoutManager = GridLayoutManager(this, 6)
        binding.rvCoinCycle.adapter = adapter
        loadData()
    }

    private fun loadData() {
        val cookie = CookieManager.getCookieString(this)
        if (cookie == null) { finish(); return }
        thread {
            try {
                val account = get("currency/account/personal", cookie, null)
                val detail = get("check_in_record/detail", cookie, gson.toJson(mapOf("scene" to "HOMEPAGE")))
                val accountResponse: CoinApiResponse<CurrencyAccount> = gson.fromJson(
                    account,
                    object : TypeToken<CoinApiResponse<CurrencyAccount>>() {}.type
                )
                val balance = accountResponse.body?.internalCurrencyBalance ?: 0.0
                val detailResponse: CoinApiResponse<CheckInDetail> = gson.fromJson(
                    detail,
                    object : TypeToken<CoinApiResponse<CheckInDetail>>() {}.type
                )
                val detailBody = detailResponse.body ?: CheckInDetail()
                if (detailResponse.code != "200") {
                    Log.e("Coins", "签到详情接口异常：code=${detailResponse.code} msg=${detailResponse.message}")
                }
                val records = detailBody.resolvedRecords()
                runOnUiThread {
                    binding.tvBalance.text = getString(R.string.coins_balance, balance)
                    adapter.submitRecords(records)
                }
            } catch (_: Exception) { runOnUiThread { Toast.makeText(this, R.string.coins_load_failed, Toast.LENGTH_SHORT).show() } }
        }
    }

    private fun get(path: String, cookie: String, body: String?): String {
        val rawBody = body ?: ""
        // 社区网关要求标头 a/b 签名（Cookie 须与签名用的一致）
        val (a, b) = AbSigner.sign(rawBody, cookie)
        val request = Request.Builder().url("https://community-web.ccw.site/$path")
            .post(rawBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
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
