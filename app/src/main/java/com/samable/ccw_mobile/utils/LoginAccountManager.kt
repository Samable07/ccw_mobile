package com.samable.ccw_mobile.utils

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class LoginAccount(
    val uid: String,
    val password: String,
    val avatarUrl: String? = null,
    val nickname: String? = null,
    /** 验证码登录过的账号记下手机号；没存密码的账号只能走验证码登录 */
    val phone: String? = null
)

object LoginAccountManager {
    private const val PREF_NAME = "login_accounts"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_REMEMBER_PASSWORD = "remember_password"
    private const val KEY_LAST_ACCOUNT_UID = "last_account_uid"
    private const val MAX_ACCOUNTS = 10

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
                it.phone?.let { put("phone", it) }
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
                nickname = if (obj.has("nickname")) obj.optString("nickname") else null,
                phone = if (obj.has("phone")) obj.optString("phone").takeIf { it.isNotBlank() } else null
            ))
        }
        return list
    }

    fun saveAccount(context: Context, account: LoginAccount) {
        upsert(context, account)
    }

    /**
     * 记录一个验证码登录的账号：同 UID 已有记录（曾用密码登录过）时保留密码 / 头像 / 昵称，
     * 只补手机号；否则新建一条没有密码的记录，这类账号在登录页只能走验证码登录。
     */
    fun savePhoneAccount(context: Context, uid: String, phone: String) {
        val existing = getAccounts(context).lastOrNull { it.uid == uid }
        upsert(context, existing?.copy(phone = phone) ?: LoginAccount(uid, "", phone = phone))
    }

    /** 写入或替换同 UID 的记录；新账号追加到末尾，最多保留 [MAX_ACCOUNTS] 个 */
    private fun upsert(context: Context, account: LoginAccount) {
        val accounts = getAccounts(context).toMutableList()
        val index = accounts.indexOfFirst { it.uid == account.uid }
        if (index >= 0) {
            // 重新登录时传入的新记录不带缓存字段，沿用旧记录的手机号
            accounts[index] = account.copy(phone = account.phone ?: accounts[index].phone)
        } else {
            accounts.add(account)
            if (accounts.size > MAX_ACCOUNTS) {
                accounts.removeAt(0)
            }
        }
        saveAccounts(context, accounts)
    }

    fun removeAccount(context: Context, uid: String) {
        val accounts = getAccounts(context).toMutableList()
        accounts.removeAll { it.uid == uid }
        saveAccounts(context, accounts)
        if (getLastAccountUid(context) == uid) {
            getPrefs(context).edit().remove(KEY_LAST_ACCOUNT_UID).apply()
        }
    }

    /** 记录上次成功登录的账号 UID（登录页据此自动填充，而不是取列表最后一项） */
    fun setLastAccountUid(context: Context, uid: String) {
        getPrefs(context).edit().putString(KEY_LAST_ACCOUNT_UID, uid).apply()
    }

    fun getLastAccountUid(context: Context): String? {
        return getPrefs(context).getString(KEY_LAST_ACCOUNT_UID, null)
    }

    fun setRememberPassword(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REMEMBER_PASSWORD, enabled).apply()
    }

    fun isRememberPassword(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_REMEMBER_PASSWORD, false)
    }
}
