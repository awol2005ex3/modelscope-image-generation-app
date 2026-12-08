package com.modelscope.imagegen.data

import com.modelscope.imagegen.log.LogStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, message: String) : Exception(message)

/**
 * 魔搭 HTTP 客户端。
 *
 * 站点约定（从 image-generation 页面 JS 逆向，2026-12 实测）:
 *  - 所有接口同域 https://www.modelscope.cn
 *  - 页面请求 /api/v1/xxx 会被拦截器改写为 /api/v1/muse/xxx
 *  - 登录态靠 Cookie（核心 m_session_id）；POST 需带 X-CSRF-TOKEN（csrf_token 解码）
 *  - 响应外层 {Code, Data, Success, Message}，内层 {code, data, success, message, requestId}
 */
object ApiClient {

    const val HOST = "https://www.modelscope.cn"
    private const val PREFIX = "/api/v1/muse"
    private const val TAG = "Api"

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 拼出完整 URL，并把查询参数追加进去 */
    fun fullUrl(path: String, params: Map<String, String> = emptyMap()): String {
        val base = when {
            path.startsWith("http") -> path
            path.startsWith(PREFIX) -> HOST + path
            path.startsWith("/api/") -> HOST + path
            else -> HOST + PREFIX + if (path.startsWith("/")) path else "/$path"
        }
        if (params.isEmpty()) return base
        val builder = base.toHttpUrlOrNull()?.newBuilder() ?: return base
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    /** GET，返回内层响应包络 {success, data, message, code, requestId} */
    fun get(path: String, params: Map<String, String> = emptyMap(), session: SessionStore): JSONObject {
        val url = fullUrl(path, params)
        val req = baseBuilder(url, session).get().build()
        return execute("GET", url, null, req)
    }

    /** POST JSON，返回内层响应包络 */
    fun post(path: String, body: JSONObject, session: SessionStore): JSONObject {
        val url = fullUrl(path)
        val bodyStr = body.toString()
        val req = baseBuilder(url, session)
            .post(bodyStr.toRequestBody(jsonType))
            .build()
        return execute("POST", url, bodyStr, req)
    }

    /** PUT JSON（页面 dolphin 模型库搜索接口用 PUT） */
    fun put(path: String, body: JSONObject, session: SessionStore): JSONObject {
        val url = fullUrl(path)
        val bodyStr = body.toString()
        val req = baseBuilder(url, session)
            .put(bodyStr.toRequestBody(jsonType))
            .build()
        return execute("PUT", url, bodyStr, req)
    }

    private fun baseBuilder(url: String, session: SessionStore): Request.Builder {
        val b = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", HOST)
            .header("Referer", "$HOST/")
            .header("User-Agent", BROWSER_UA)
            .header("X-ModelScope-Accept-Language", "zh-CN")
        if (session.cookie.isNotBlank()) b.header("Cookie", session.cookie)
        val csrf = session.csrfToken()
        if (csrf.isNotBlank()) b.header("X-CSRF-TOKEN", csrf)
        return b
    }

    private fun execute(method: String, url: String, body: String?, request: Request): JSONObject {
        LogStore.d(TAG, ">>> $method $url")
        if (body != null) LogStore.d(TAG, "    body=${truncate(body, 1500)}")

        val response = try {
            client.newCall(request).execute()
        } catch (io: IOException) {
            LogStore.e(TAG, "!!! 网络异常 $method $url: ${io.message}", io)
            throw IOException("网络异常: ${io.message}")
        }

        response.use { resp ->
            val respBody = resp.body?.string() ?: ""
            LogStore.d(TAG, "<<< $method ${resp.request.url} http=${resp.code} len=${respBody.length}")
            LogStore.d(TAG, "    resp=${truncate(respBody, 3000)}")

            if (resp.code == 401) throw ApiException(401, "登录失效(http 401)，请重新登录")
            if (respBody.isBlank()) throw ApiException(resp.code, "响应为空 (http ${resp.code})")

            val outer = try {
                JSONObject(respBody)
            } catch (e: Exception) {
                LogStore.e(TAG, "响应非 JSON: ${truncate(respBody, 500)}", e)
                throw ApiException(resp.code, "响应解析失败: ${truncate(respBody, 200)}")
            }

            // 外层：{Code, Message, Success, Data}
            val success = if (outer.has("Success")) outer.optBoolean("Success") else true
            if (!success) {
                val code = outer.optInt("Code")
                val msg = outer.optString("Message", "未知错误")
                LogStore.w(TAG, "业务错误 Code=$code Message=$msg url=$url")
                if (code.toLong() == 10010101003L || msg.contains("未登录")) {
                    throw ApiException(401, "登录失效，请重新登录")
                }
                throw ApiException(code, msg)
            }

            val inner = outer.optJSONObject("Data") ?: outer
            if (inner.has("success") && !inner.optBoolean("success")) {
                val msg = inner.optString("message", "未知错误")
                throw ApiException(inner.optInt("code"), msg)
            }
            return inner
        }
    }

    fun truncate(s: String, max: Int): String =
        if (s.length <= max) s else s.substring(0, max) + "...[+${s.length - max}chars]"

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
}
