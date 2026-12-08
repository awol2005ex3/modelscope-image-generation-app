package com.modelscope.imagegen.data

import android.content.Context
import android.content.SharedPreferences
import com.modelscope.imagegen.log.LogStore
import org.json.JSONObject

/**
 * LoRA 元数据磁盘缓存（中文名 + 封面 + 各版本名，10 天过期）。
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
            // 旧版缓存没有版本名/SD 版本字段，直接作废避免历史参数一直显示「版本未知」
            if (json.optInt("v", 1) < CACHE_VERSION) {
                prefs.edit().remove(key).apply()
                LogStore.d("LoraMeta", "$key 缓存版本过旧，删除")
                return null
            }
            val age = System.currentTimeMillis() - json.optLong("time")
            if (age > TTL_MS) {
                prefs.edit().remove(key).apply()
                LogStore.d("LoraMeta", "$key 缓存已过期，删除")
                return null
            }
            fun mapOf(name: String): Map<Long, String> {
                val result = HashMap<Long, String>()
                val arr = json.optJSONObject(name) ?: JSONObject()
                val it = arr.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val id = k.toLongOrNull() ?: continue
                    val value = arr.optString(k)
                    if (value.isNotBlank()) result[id] = value
                }
                return result
            }
            LoraMeta(
                chineseName = json.optString("cn"),
                covers = mapOf("covers"),
                versionNames = mapOf("versions"),
                sdVersions = mapOf("sd")
            )
        } catch (t: Exception) {
            LogStore.e("LoraMeta", "缓存解析失败 $key", t)
            null
        }
    }

    fun save(key: String, meta: LoraMeta) {
        fun toJson(map: Map<Long, String>) = JSONObject().apply {
            map.forEach { (id, value) -> put(id.toString(), value) }
        }
        val json = JSONObject()
            .put("v", CACHE_VERSION)
            .put("time", System.currentTimeMillis())
            .put("cn", meta.chineseName)
            .put("covers", toJson(meta.covers))
            .put("versions", toJson(meta.versionNames))
            .put("sd", toJson(meta.sdVersions))
        prefs.edit().putString(key, json.toString()).apply()
        LogStore.d("LoraMeta", "缓存 $key: 中文名=${meta.chineseName} 封面=${meta.covers.size} 版本=${meta.versionNames.size}")
    }

    companion object {
        private const val TTL_MS = 10 * 24 * 60 * 60 * 1000L
        // 缓存结构版本号：2 起带版本名与 SD 版本
        private const val CACHE_VERSION = 2
    }
}
