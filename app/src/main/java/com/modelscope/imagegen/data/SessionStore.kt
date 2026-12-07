package com.modelscope.imagegen.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.modelscope.imagegen.log.LogStore

/**
 * 登录会话存储：WebView 登录后捕获的 Cookie。
 * 魔搭的登录态核心 Cookie 是 m_session_id，CSRF 用 csrf_token。
 * 使用 EncryptedSharedPreferences 加密存储。
 */
class SessionStore(context: Context) {

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "session_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (t: Throwable) {
        LogStore.e("SessionStore", "加密存储初始化失败，回退普通存储", t)
        context.getSharedPreferences("session_fallback", Context.MODE_PRIVATE)
    }

    var cookie: String
        get() = prefs.getString(KEY_COOKIE, "") ?: ""
        private set(v) = prefs.edit().putString(KEY_COOKIE, v).apply()

    val isLoggedIn: Boolean get() = cookieMap().containsKey("m_session_id")

    /** name -> value（已按域名合并去重） */
    fun cookieMap(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in cookie.split(";")) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val name = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (name.isNotEmpty()) map[name] = value
        }
        return map
    }

    fun csrfToken(): String {
        val raw = cookieMap()["csrf_token"] ?: return ""
        return try {
            java.net.URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
    }

    fun save(cookieMap: Map<String, String>) {
        val cookieStr = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
        this.cookie = cookieStr
        LogStore.d(
            "SessionStore",
            "保存登录会话: cookies=[${cookieMap.keys.joinToString(",")}], " +
                "session=${redact(cookieMap["m_session_id"] ?: "")}, cookieLen=${cookieStr.length}"
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
        LogStore.w("SessionStore", "清除登录会话")
    }

    companion object {
        private const val KEY_COOKIE = "cookie"

        fun redact(v: String): String = when {
            v.length <= 8 -> "***"
            else -> v.take(6) + "***" + v.takeLast(4)
        }

        /** 从 CookieManager 多域名抓取的 cookie 字符串合并为 name->value */
        fun mergeCookies(vararg cookieStrings: String?): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            for (s in cookieStrings) {
                if (s.isNullOrBlank()) continue
                for (pair in s.split(";")) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (name.isNotEmpty()) map[name] = value
                }
            }
            return map
        }
    }
}
