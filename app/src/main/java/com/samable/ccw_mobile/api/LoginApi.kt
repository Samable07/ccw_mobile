package com.samable.ccw_mobile.api

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

interface LoginApi {
    @POST("web/auth/login-by-password")
    fun login(@Body body: RequestBody): Call<ResponseBody>
}