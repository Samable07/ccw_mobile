package com.samable.ccw_mobile.utils

import android.content.Context
import android.content.SharedPreferences

object CookieManager {
    private const val PREF_NAME = "user_session"
    private const val KEY_TOKEN = "token"
    private const val KEY_UID = "uid"
    private const val KEY_IS_LOGGED_IN = "is_logged_in"

    // 网页端的 cookie-user-id Cookie（OSS 上传凭证解密的密钥来源）
    private const val KEY_COOKIE_USER_ID = "cookie_user_id"

    // 个人资料缓存（"我的"页与首页头像用，避免加载时闪烁）
    private const val KEY_PROFILE_AVATAR = "profile_avatar"
    private const val KEY_PROFILE_NAME = "profile_name"
    private const val KEY_PROFILE_NUMBER = "profile_number"
    private const val KEY_PROFILE_COVER = "profile_cover"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun saveToken(context: Context, token: String) {
        getPrefs(context).edit().apply {
            putString(KEY_TOKEN, token)
            putBoolean(KEY_IS_LOGGED_IN, true)
            apply()
        }
    }

    fun getToken(context: Context): String? {
        return getPrefs(context).getString(KEY_TOKEN, null)
    }

    fun saveUid(context: Context, uid: String) {
        getPrefs(context).edit().putString(KEY_UID, uid).apply()
    }

    fun getUid(context: Context): String? {
        return getPrefs(context).getString(KEY_UID, null)
    }

    fun saveCookieUserId(context: Context, value: String) {
        getPrefs(context).edit().putString(KEY_COOKIE_USER_ID, value).apply()
    }

    fun getCookieUserId(context: Context): String? {
        return getPrefs(context).getString(KEY_COOKIE_USER_ID, null)
    }

    fun isLoggedIn(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_IS_LOGGED_IN, false)
    }

    // 添加 clearSession 方法
    fun clearSession(context: Context) {
        getPrefs(context).edit().apply {
            clear()
            apply()
        }
    }

    fun getCookieString(context: Context): String? {
        val token = getToken(context) ?: return null
        return "token=$token"
    }

    /**
     * 从 token 中提取 studentOid（token 的后 24 位）
     * 例如: JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536 -> 5cdbeed3b73fd835074af536
     */
    fun getStudentOid(context: Context): String? {
        val token = getToken(context) ?: return null
        return if (token.length >= 24) token.takeLast(24) else null
    }

    // ===================== 个人资料缓存 =====================

    fun saveProfile(context: Context, avatar: String?, name: String?, studentNumber: String?, cover: String?) {
        getPrefs(context).edit().apply {
            putString(KEY_PROFILE_AVATAR, avatar)
            putString(KEY_PROFILE_NAME, name)
            putString(KEY_PROFILE_NUMBER, studentNumber)
            putString(KEY_PROFILE_COVER, cover)
            apply()
        }
    }

    fun getProfileAvatar(context: Context): String? {
        return getPrefs(context).getString(KEY_PROFILE_AVATAR, null)
    }

    fun getProfileName(context: Context): String? {
        return getPrefs(context).getString(KEY_PROFILE_NAME, null)
    }

    fun getProfileNumber(context: Context): String? {
        return getPrefs(context).getString(KEY_PROFILE_NUMBER, null)
    }

    fun getProfileCover(context: Context): String? {
        return getPrefs(context).getString(KEY_PROFILE_COVER, null)
    }
}
