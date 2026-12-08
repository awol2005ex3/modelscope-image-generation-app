package com.modelscope.imagegen.data

import android.content.Context
import android.content.SharedPreferences
import com.modelscope.imagegen.log.LogStore
import org.json.JSONObject

/**
 * LoRA 元数据磁盘缓存（中文名 + 封面，10 天过期）。
 * 每个 org/name 只查一次模型详情接口，避免每次启动/加载历史都重复请求。
 */
class LoraMetaStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("lora_meta", Context.MODE_PRIVATE)

    /** 命中 10 天内的缓存返回元数据，过期或无缓存返回 null（过期顺手删掉） */
    fun load(key: String): LoraMeta? {
        val s = prefs.getString(key, null) ?: return null
        return try {
            val json = JSONObject(s)
            val age = System.currentTimeMillis() - json.optLong("time")
            if (age > TTL_MS) {
                prefs.edit().remove(key).apply()
                LogStore.d("LoraMeta", "$key 缓存已过期，删除")
                return null
            }
            val covers = HashMap<Long, String>()
            val arr = json.optJSONObject("covers") ?: JSONObject()
            val it = arr.keys()
            while (it.hasNext()) {
                val k = it.next()
                val id = k.toLongOrNull() ?: continue
                val url = arr.optString(k)
                if (url.isNotBlank()) covers[id] = url
            }
            LoraMeta(chineseName = json.optString("cn"), covers = covers)
        } catch (t: Exception) {
            LogStore.e("LoraMeta", "缓存解析失败 $key", t)
            null
        }
    }

    fun save(key: String, meta: LoraMeta) {
        val covers = JSONObject()
        meta.covers.forEach { (id, url) -> covers.put(id.toString(), url) }
        val json = JSONObject()
            .put("time", System.currentTimeMillis())
            .put("cn", meta.chineseName)
            .put("covers", covers)
        prefs.edit().putString(key, json.toString()).apply()
        LogStore.d("LoraMeta", "缓存 $key: 中文名=${meta.chineseName} 封面=${meta.covers.size}")
    }

    companion object {
        private const val TTL_MS = 10 * 24 * 60 * 60 * 1000L
    }
}
