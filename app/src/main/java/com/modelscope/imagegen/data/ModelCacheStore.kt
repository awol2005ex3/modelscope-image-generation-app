package com.modelscope.imagegen.data

import android.content.Context
import android.content.SharedPreferences
import com.modelscope.imagegen.log.LogStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 模型列表磁盘缓存（24 小时过期）。
 * 网站接口随时可能变动，加载失败时回退上次成功的列表，弹窗不至于空白。
 */
class ModelCacheStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("model_cache", Context.MODE_PRIVATE)

    fun save(type: String, items: List<ModelItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        val json = JSONObject()
            .put("time", System.currentTimeMillis())
            .put("items", arr)
        prefs.edit().putString(type, json.toString()).apply()
        LogStore.d("ModelCache", "缓存 $type: ${items.size} 条")
    }

    /** 返回 24 小时内的缓存；过期或无缓存返回 null */
    fun load(type: String): List<ModelItem>? {
        val s = prefs.getString(type, null) ?: return null
        return try {
            val json = JSONObject(s)
            val age = System.currentTimeMillis() - json.optLong("time")
            if (age > TTL_MS) {
                prefs.edit().remove(type).apply()
                LogStore.d("ModelCache", "$type 缓存已过期，删除")
                return null
            }
            val arr = json.optJSONArray("items") ?: return null
            val out = ArrayList<ModelItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(ModelItem.fromJson(o))
            }
            LogStore.d("ModelCache", "命中 $type 缓存: ${out.size} 条（${age / 60000} 分钟前）")
            out
        } catch (t: Exception) {
            LogStore.e("ModelCache", "缓存解析失败", t)
            null
        }
    }

    companion object {
        private const val TTL_MS = 24 * 60 * 60 * 1000L
    }
}
