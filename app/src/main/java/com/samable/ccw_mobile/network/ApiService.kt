package com.samable.ccw_mobile.network

import com.samable.ccw_mobile.model.PagesResponse
import com.samable.ccw_mobile.model.CreationSimple
import retrofit2.http.GET
import retrofit2.http.Query

interface ApiService {
    @GET("creation/search/page")
    suspend fun searchCreations(
        @Query("tag") tag: String,
        @Query("page") page: Int = 1,
        @Query("perPage") perPage: Int = 20
    ): PagesResponse<CreationSimple>
}