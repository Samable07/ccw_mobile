package com.samable.ccw_mobile.api

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST

interface LoginApi {
    @POST("web/auth/login-by-password")
    fun login(@Body body: RequestBody): Call<ResponseBody>

    /**
     * 退出登录：让服务端作废当前 token，token 放在 Cookie 里、body 为空对象即可
     * （网页端右上角「退出登录」发的就是这个请求）。token 已失效时同样返回 200。
     */
    @POST("web/auth/logout")
    fun logout(@Header("Cookie") cookie: String, @Body body: RequestBody): Call<ResponseBody>

    // 手机验证码登录的两个请求在网页端都是 www.ccw.site 页面发出的跨站请求，浏览器会自动带上来源头。
    // 其中 by_phone 会按 Referer 区分调用方：不带就落到另一条分支，验证码对了也只回「注册失败」
    // （code 1092123），带上才会正常校验验证码并登录，所以 OkHttp 这边必须手动补上。

    /** 手机号验证码登录：{phone, clientCode, code, countryCode, ruleCode, scene, extra} */
    @Headers(
        "Referer: https://www.ccw.site/",
        "Origin: https://www.ccw.site"
    )
    @POST("web/auth/v3/login/by_phone")
    fun loginByPhone(@Body body: RequestBody): Call<ResponseBody>

    /** 发送登录短信验证码：{recipient, countryCode, scene, ruleCode, captcha?} */
    @Headers(
        "Referer: https://www.ccw.site/",
        "Origin: https://www.ccw.site"
    )
    @POST("web/auth/assistant/captcha/v2/create")
    fun sendSmsCode(@Body body: RequestBody): Call<ResponseBody>
}
