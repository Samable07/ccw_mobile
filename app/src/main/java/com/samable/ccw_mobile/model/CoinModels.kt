package com.samable.ccw_mobile.model

import com.google.gson.annotations.SerializedName

/** Common envelope returned by the community API. */
data class CoinApiResponse<T>(
    @SerializedName("body") val body: T? = null,
    @SerializedName("code") val code: String? = null,
    @SerializedName("msg") val message: String? = null,
    @SerializedName("status") val status: Int? = null,
)

data class CurrencyAccount(
    @SerializedName("internalCurrencyBalance") val internalCurrencyBalance: Double? = null,
)

data class CheckInRecord(
    @SerializedName("bucks") val bucks: Int? = null,
    @SerializedName("isCheckIn") val isCheckIn: Boolean? = null,
)

data class CheckInDetail(
    @SerializedName("checkInRecordResps") val records: List<CheckInRecord>? = null,
    @SerializedName("checkInTimes") val checkInTimes: Int? = null,
    @SerializedName("todayIndex") val todayIndex: Int? = null,
) {
    fun resolvedRecords(): List<CheckInRecord> = records ?: emptyList()
    fun resolvedCount(): Int = checkInTimes ?: resolvedRecords().count { it.isCheckIn == true }
}

data class CheckInRequest(@SerializedName("scene") val scene: String = "HOMEPAGE")

