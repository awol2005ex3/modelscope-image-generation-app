package com.modelscope.imagegen.data

import org.json.JSONArray
import org.json.JSONObject

/** 模型（底模/LoRA）列表项 —— 来自 /api/v1/muse/model/list */
data class ModelItem(
    val versionId: Long,
    val modelId: Long,
    val name: String,
    val versionName: String,
    val modelUrl: String,
    val cover: String,
    val triggerWords: String,
    val sdVersion: String,
    val sdSubVersion: String
) {
    val displayLabel: String get() = if (versionName.isBlank()) name else "$name ($versionName)"

    /** 序列化成 fromJson 能还原的结构（模型列表磁盘缓存用） */
    fun toJson(): JSONObject = JSONObject()
        .put("model", JSONObject()
            .put("id", modelId)
            .put("showName", name))
        .put("modelVersion", JSONObject()
            .put("id", versionId)
            .put("name", versionName)
            .put("modelUrl", modelUrl)
            .put("firstCoverImage", JSONArray().put(JSONObject().put("url", cover)))
            .put("triggerWords", triggerWords)
            .put("stableDiffusionVersion", sdVersion)
            .put("stableDiffusionSubVersion", sdSubVersion))

    companion object {
        fun fromJson(o: JSONObject): ModelItem {
            val m = o.optJSONObject("model") ?: JSONObject()
            val v = o.optJSONObject("modelVersion") ?: JSONObject()
            val covers = v.optJSONArray("firstCoverImage") ?: o.optJSONArray("coverImages")
            val cover = covers?.optJSONObject(0)?.optString("url") ?: ""
            return ModelItem(
                versionId = v.optLong("id"),
                modelId = m.optLong("id"),
                name = m.optString("showName").ifBlank { m.optString("modelName") },
                versionName = v.optString("name").ifBlank { v.optString("versionName") },
                modelUrl = v.optString("modelUrl"),
                cover = cover,
                triggerWords = triggerWordsOf(v.opt("triggerWords")),
                sdVersion = v.optString("stableDiffusionVersion"),
                sdSubVersion = v.optString("stableDiffusionSubVersion")
            )
        }

        fun triggerWordsOf(v: Any?): String = when (v) {
            is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.toString() }
                .filter { it.isNotBlank() }.joinToString(",")
            is String -> {
                // dolphin 接口把触发词序列化成字符串，可能是 "[]" 或 JSON 数组文本
                val s = v.trim()
                if (s.startsWith("[")) {
                    try {
                        triggerWordsOf(JSONArray(s))
                    } catch (_: Exception) {
                        ""
                    }
                } else s
            }
            else -> ""
        }
    }
}

/** 已选 LoRA：一行一个，权重单独一行，避免误触 */
data class LoraItem(
    val versionId: Long,
    val name: String,
    val versionName: String,
    val weight: Float,
    val triggerWords: String,
    val cover: String,
    val modelUrl: String,
    /** 适配的 SD 版本（如 FLUX1_DEV），历史参数还原时由模型详情接口补全 */
    val sdVersion: String = ""
) {
    /**
     * 展示名：历史参数接口的 modelVersionDtoList 只有 modelUrl/versionId，
     * name 会是空串——此时从 modelscope://org/name?revision=x 提取 org/name 兜底。
     */
    val displayName: String
        get() = name.ifBlank {
            modelUrl.substringAfter("://", "").substringBefore("?")
                .ifBlank { "LoRA #$versionId" }
        }
}

/** 模型详情补全用的元数据：中文名 + 各版本封面 / 版本名（key 为 modelVersionId） */
data class LoraMeta(
    val chineseName: String,
    val covers: Map<Long, String>,
    val versionNames: Map<Long, String> = emptyMap(),
    val sdVersions: Map<Long, String> = emptyMap()
)

/** 文生图参数（UI 状态 + 提交体全量字段） */
data class GenerateParams(
    val prompt: String = "",
    val negativePrompt: String = "",
    val checkpointVersionId: Long = 0,
    val checkpointName: String = "",
    val checkpointModelUrl: String = "",
    val sdVersion: String = "",
    val width: Int = 1024,
    val height: Int = 1024,
    val steps: Int = 30,
    val cfgScale: Double = 3.5,
    val seed: Long = -1,
    val sampler: String = "Euler",
    val imgCount: Int = 1,
    val loras: List<LoraItem> = emptyList(),
    /** 历史参数里的 basicDiffusionArgs 全量字段，提交时以其为底覆盖 UI 字段，防止参数丢失 */
    val basicExtras: JSONObject = JSONObject(),
    val adetailerArgsMap: JSONObject = JSONObject(),
    val hiresFixFrontArgs: JSONObject? = null,
    val addWaterMark: Boolean = false,
    val advanced: Boolean = false
)

/**
 * 魔粒余额 —— 来自 /openapi/v1/magicubes/balance，和页面右上角 Magic Cube 弹窗同源。
 * availableBalance 是真正可用来生图的额度，frozenAmount 为冻结中的部分。
 */
data class MagicBalance(
    val totalBalance: Long,
    val availableBalance: Long,
    val frozenAmount: Long,
    val isDisabled: Boolean
) {
    companion object {
        fun fromJson(o: JSONObject): MagicBalance = MagicBalance(
            totalBalance = o.optLong("total_balance"),
            availableBalance = o.optLong("available_balance"),
            frozenAmount = o.optLong("frozen_amount"),
            isDisabled = o.optBoolean("is_disabled")
        )
    }
}

/** 历史图片条目 —— 来自 /api/v1/muse/predict/queryHistoryList */
data class GalleryItem(
    val id: String,
    val imageId: String,
    val historyId: String,
    val url: String,
    val width: Int,
    val height: Int,
    val createTime: String
) {
    companion object {
        fun fromJson(o: JSONObject): GalleryItem {
            // 实测 records[] 根层只有 historyId 等，url/imageId/width/height 嵌在 image 子对象里
            val img = o.optJSONObject("image")
            fun pick(name: String): String =
                o.optString(name).ifBlank { img?.optString(name).orEmpty() }
            val url = pick("url").ifBlank {
                pick("imageUrl").ifBlank { pick("coverImageUrl") }
            }
            return GalleryItem(
                id = o.optString("id"),
                imageId = pick("imageId"),
                historyId = o.optString("historyId"),
                url = url,
                width = o.optInt("width").takeIf { it > 0 } ?: img?.optInt("width") ?: 0,
                height = o.optInt("height").takeIf { it > 0 } ?: img?.optInt("height") ?: 0,
                createTime = pick("createTime").ifBlank { o.optString("gmtCreate") }
            )
        }
    }
}

/** 任务状态 —— 来自 /api/v1/muse/predict/task/status */
data class TaskInfo(
    val taskId: String,
    val status: String,
    val percent: Int,
    val detail: String,
    val imageUrls: List<String>
) {
    val isFinished: Boolean get() = status in setOf("SUCCEED", "FAILED", "CANCELED")
    val isSucceed: Boolean get() = status == "SUCCEED"

    companion object {
        fun fromJson(taskId: String, o: JSONObject): TaskInfo {
            val progress = o.optJSONObject("progress") ?: JSONObject()
            val result = o.optJSONObject("predictResult") ?: JSONObject()
            val images = ArrayList<String>()
            val arr = result.optJSONArray("images")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val img = arr.optJSONObject(i) ?: continue
                    val url = img.optString("imageUrl").ifBlank { img.optString("url") }
                    if (url.isNotBlank()) images.add(url)
                }
            }
            return TaskInfo(
                taskId = taskId,
                status = o.optString("status", "PENDING"),
                percent = progress.optInt("percent", 0),
                detail = progress.optString("detail"),
                imageUrls = images
            )
        }
    }
}

/** 模型版本 DTO（历史参数加载时用，补全 LoRA 名称与封面） */
object DtoParser {
    fun findVersion(list: JSONArray?, versionId: Long): JSONObject? {
        if (list == null) return null
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            // 历史详情是扁平结构 {modelUrl, versionId}；模型列表是 {model:{}, version:{id}}，两种都要认
            val vid = if (o.has("versionId")) o.optLong("versionId")
            else (o.optJSONObject("version") ?: o).optLong("id")
            if (vid == versionId && versionId != 0L) return o
        }
        return null
    }

    fun nameOf(dto: JSONObject?): String {
        if (dto == null) return ""
        val m = dto.optJSONObject("model") ?: JSONObject()
        return m.optString("showName")
            .ifBlank { m.optString("modelName") }
            // 历史 DTO 的中文短名可能直接叫 shortName
            .ifBlank { dto.optString("shortName") }
    }

    fun coverOf(dto: JSONObject?): String {
        if (dto == null) return ""
        val v = dto.optJSONObject("version") ?: dto
        val arr = v.optJSONArray("firstCoverImage") ?: v.optJSONArray("coverImages")
        return arr?.optJSONObject(0)?.optString("url") ?: ""
    }

    /**
     * 版本名（短名）：历史详情 DTO 里带 shortName / versionShortName，
     * 优先取这类短名，再兜底 showName / versionName / name。
     * 扁平结构取顶层，「version」嵌套结构取 version 子对象。
     */
    fun versionNameOf(dto: JSONObject?): String {
        if (dto == null) return ""
        val v = dto.optJSONObject("version") ?: dto
        // 先顶层后 version 子对象，依次尝试常见的短名字段
        val candidates = listOf(
            v, dto,
            v.optJSONObject("model"), dto.optJSONObject("model")
        )
        for (key in listOf("shortName", "versionShortName", "showName", "versionName", "name")) {
            for (o in candidates) {
                val s = o?.optString(key).orEmpty()
                if (s.isNotBlank()) return s
            }
        }
        return ""
    }

    /** SD 版本：优先子版本（如 FLUX1_DEV），兜底主版本 */
    fun sdVersionOf(dto: JSONObject?): String {
        if (dto == null) return ""
        val v = dto.optJSONObject("version") ?: dto
        return v.optString("stableDiffusionSubVersion")
            .ifBlank { v.optString("stableDiffusionVersion") }
    }
}
