package com.modelscope.imagegen.data

import android.content.Context
import android.content.SharedPreferences
import com.modelscope.imagegen.log.LogStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 上次绘图参数持久化：进程被杀/切走回来都不会丢（解决"回来要重填"的痛点）。
 */
class ParamsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("generate_params", Context.MODE_PRIVATE)

    fun save(p: GenerateParams) {
        val json = JSONObject()
            .put("prompt", p.prompt)
            .put("negativePrompt", p.negativePrompt)
            .put("checkpointVersionId", p.checkpointVersionId)
            .put("checkpointName", p.checkpointName)
            .put("checkpointModelUrl", p.checkpointModelUrl)
            .put("sdVersion", p.sdVersion)
            .put("width", p.width)
            .put("height", p.height)
            .put("steps", p.steps)
            .put("cfgScale", p.cfgScale)
            .put("seed", p.seed)
            .put("sampler", p.sampler)
            .put("imgCount", p.imgCount)
            .put("basicExtras", p.basicExtras.toString())
            .put("adetailerArgsMap", p.adetailerArgsMap.toString())
            .put("addWaterMark", p.addWaterMark)
            .put("advanced", p.advanced)
            .put("hiresFixFrontArgs", p.hiresFixFrontArgs?.toString() ?: "")
            .put("loras", JSONArray().apply {
                p.loras.forEach { l ->
                    put(JSONObject()
                        .put("versionId", l.versionId)
                        .put("name", l.name)
                        .put("versionName", l.versionName)
                        .put("weight", l.weight.toDouble())
                        .put("triggerWords", l.triggerWords)
                        .put("cover", l.cover)
                        .put("modelUrl", l.modelUrl)
                        .put("sdVersion", l.sdVersion))
                }
            })
        prefs.edit().putString(KEY, json.toString()).apply()
        // 输入框高频变化时不打日志，避免刷屏
    }

    fun load(): GenerateParams? {
        val s = prefs.getString(KEY, null) ?: return null
        return try {
            fromJson(JSONObject(s)).also {
                LogStore.d("ParamsStore", "恢复本地参数: ckpt=${it.checkpointVersionId} loras=${it.loras.size}")
            }
        } catch (t: Exception) {
            LogStore.e("ParamsStore", "参数解析失败", t)
            null
        }
    }

    fun hasSaved(): Boolean = prefs.contains(KEY)

    var lastTaskId: String
        get() = prefs.getString(KEY_TASK, "") ?: ""
        set(v) = prefs.edit().putString(KEY_TASK, v).apply()

    companion object {
        private const val KEY = "last_params"
        private const val KEY_TASK = "last_task_id"

        fun fromJson(o: JSONObject): GenerateParams {
            val loras = ArrayList<LoraItem>()
            val arr = o.optJSONArray("loras") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val l = arr.optJSONObject(i) ?: continue
                loras.add(
                    LoraItem(
                        versionId = l.optLong("versionId"),
                        name = l.optString("name"),
                        versionName = l.optString("versionName"),
                        weight = when (val w = l.opt("weight")) {
                            is Number -> w.toFloat()
                            else -> 1f
                        },
                        triggerWords = l.optString("triggerWords"),
                        cover = l.optString("cover"),
                        modelUrl = l.optString("modelUrl"),
                        sdVersion = l.optString("sdVersion")
                    )
                )
            }
            return GenerateParams(
                prompt = o.optString("prompt"),
                negativePrompt = o.optString("negativePrompt"),
                checkpointVersionId = o.optLong("checkpointVersionId"),
                checkpointName = o.optString("checkpointName"),
                checkpointModelUrl = o.optString("checkpointModelUrl"),
                sdVersion = o.optString("sdVersion"),
                width = o.optInt("width", 1024),
                height = o.optInt("height", 1024),
                steps = o.optInt("steps", 30),
                cfgScale = when (val c = o.opt("cfgScale")) {
                    is Number -> c.toDouble()
                    else -> 3.5
                },
                seed = when (val s = o.opt("seed")) {
                    is Number -> s.toLong()
                    else -> -1L
                },
                sampler = o.optString("sampler", "Euler"),
                imgCount = o.optInt("imgCount", 1),
                loras = loras,
                basicExtras = parseObject(o.optString("basicExtras")),
                adetailerArgsMap = parseObject(o.optString("adetailerArgsMap")),
                hiresFixFrontArgs = o.optString("hiresFixFrontArgs").takeIf { it.isNotBlank() }
                    ?.let { parseObject(it) },
                addWaterMark = o.optBoolean("addWaterMark", false),
                advanced = o.optBoolean("advanced", false)
            )
        }

        private fun parseObject(s: String): JSONObject = try {
            if (s.isBlank()) JSONObject() else JSONObject(s)
        } catch (_: Exception) {
            JSONObject()
        }
    }
}
