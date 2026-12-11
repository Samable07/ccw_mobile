package com.samable.ccw_mobile.utils

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class LoginAccount(
    val uid: String,
    val password: String,
    val avatarUrl: String? = null,
    val nickname: String? = null
)

object LoginAccountManager {
    private const val PREF_NAME = "login_accounts"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_REMEMBER_PASSWORD = "remember_password"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun saveAccounts(context: Context, accounts: List<LoginAccount>) {
        val jsonArray = JSONArray()
        accounts.forEach {
            val obj = JSONObject().apply {
                put("uid", it.uid)
                put("password", it.password)
                it.avatarUrl?.let { put("avatarUrl", it) }
                it.nickname?.let { put("nickname", it) }
            }
            jsonArray.put(obj)
        }
        getPrefs(context).edit().putString(KEY_ACCOUNTS, jsonArray.toString()).apply()
    }

    fun getAccounts(context: Context): List<LoginAccount> {
        val jsonString = getPrefs(context).getString(KEY_ACCOUNTS, "[]") ?: "[]"
        val jsonArray = JSONArray(jsonString)
        val list = mutableListOf<LoginAccount>()
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            list.add(LoginAccount(
                uid = obj.optString("uid"),
                password = obj.optString("password"),
                avatarUrl = if (obj.has("avatarUrl")) obj.optString("avatarUrl") else null,
                nickname = if (obj.has("nickname")) obj.optString("nickname") else null
            ))
        }
        return list
    }

    fun saveAccount(context: Context, account: LoginAccount) {
        val accounts = getAccounts(context).toMutableList()
        val index = accounts.indexOfFirst { it.uid == account.uid }
        if (index >= 0) {
            accounts[index] = account
        } else {
            accounts.add(account)
            if (accounts.size > 10) {
                accounts.removeAt(0)
            }
        }
        saveAccounts(context, accounts)
    }

    fun removeAccount(context: Context, uid: String) {
        val accounts = getAccounts(context).toMutableList()
        accounts.removeAll { it.uid == uid }
        saveAccounts(context, accounts)
    }

    fun setRememberPassword(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REMEMBER_PASSWORD, enabled).apply()
    }

    fun isRememberPassword(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_REMEMBER_PASSWORD, false)
    }
}
