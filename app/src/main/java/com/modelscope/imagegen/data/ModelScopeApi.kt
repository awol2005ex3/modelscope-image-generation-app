package com.modelscope.imagegen.data

import com.modelscope.imagegen.log.LogStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 魔搭「专业生图」接口封装。
 *
 * 接口来自页面 JS（esm-Dc9WyQFu.js chunk）逆向，路径都会被页面拦截器
 * 从 /api/v1/xxx 改写成 /api/v1/muse/xxx，这里直接写最终路径。
 */
object ModelScopeApi {

    private const val TAG = "Api"

    // ---------- 默认参数 ----------
    /** GET defaultTemplateV2 -> {IMAGE: {...}}（公开接口，无需登录） */
    fun defaultTemplate(session: SessionStore): JSONObject? {
        val env = ApiClient.get("/api/v1/muse/predict/defaultTemplateV2", session = session)
        val data = env.optJSONObject("data") ?: return null
        return data.optJSONObject("IMAGE")
    }

    // ---------- 模型列表 ----------
    /**
     * POST model/list。
     * 页面请求体：{modelType, modelName, modelHubType, stableDiffusionVersions:["all"],
     *              syncStatus:"MUSE_FINISHED", canAccess:false, pageQuery:{pageNumber,pageSize}}
     */
    fun modelList(keyword: String, modelType: String, session: SessionStore, page: Int = 1): List<ModelItem> {
        val body = JSONObject()
            .put("modelType", modelType)
            .put("modelName", keyword)
            .put("modelHubType", "")
            .put("stableDiffusionVersions", JSONArray().put("all"))
            .put("syncStatus", "MUSE_FINISHED")
            .put("canAccess", false)
            .put(
                "pageQuery", JSONObject()
                    .put("pageNumber", page)
                    .put("pageSize", 30)
            )
        val env = ApiClient.post("/api/v1/muse/model/list", body, session)
        val records = env.optJSONObject("data")?.optJSONArray("records") ?: JSONArray()
        val out = ArrayList<ModelItem>()
        for (i in 0 until records.length()) {
            val o = records.optJSONObject(i) ?: continue
            out.add(ModelItem.fromJson(o))
        }
        LogStore.d(TAG, "modelList($modelType, '$keyword') -> ${out.size}")
        return out
    }

    // ---------- 提交生图 ----------
    /**
     * 页面提交体（视频/图片同构）：
     * {
     *   paintingParams: {predictType:"TXT_2_IMG"},
     *   controlNetFullArgs: [],
     *   modelArgs: {checkpointModelVersionId, vaeModelVersionId, loraArgs:[{modelVersionId,scale}], checkpointShowInfo},
     *   promptArgs: {prompt, negativePrompt},
     *   basicDiffusionArgs: {...},
     *   adetailerArgsMap: {},
     *   hiresFixFrontArgs: null,
     *   addWaterMark: false,
     *   advanced: false
     * }
     */
    fun buildTxt2ImgPayload(p: GenerateParams): JSONObject {
        val basic = copy(p.basicExtras)
        basic.put("guidanceScale", p.cfgScale)
        basic.put("height", p.height)
        basic.put("width", p.width)
        basic.put("numInferenceSteps", p.steps)
        basic.put("sampler", p.sampler)
        basic.put("seed", p.seed)
        basic.put("numImagesPerPrompt", p.imgCount)

        // 触发词拼进正向提示词（页面 Hm 函数行为），LoRA 参数里只留 versionId + scale
        val triggerWords = ArrayList<String>()
        val loraArgs = JSONArray()
        p.loras.forEach { l ->
            l.triggerWords.split(',').map { it.trim() }.filter { it.isNotBlank() }
                .forEach { triggerWords.add(it) }
            loraArgs.put(JSONObject().put("modelVersionId", l.versionId).put("scale", l.weight.toDouble()))
        }
        val withTriggers = if (triggerWords.isEmpty()) p.prompt else {
            p.prompt + (if (p.prompt.endsWith(",")) "" else ",") + triggerWords.joinToString(",")
        }

        val modelArgs = JSONObject()
            .put("checkpointModelVersionId", p.checkpointVersionId)
            .put("checkpointShowInfo", p.checkpointName)
            .put("loraArgs", loraArgs)

        return JSONObject()
            .put("paintingParams", JSONObject().put("predictType", "TXT_2_IMG"))
            .put("controlNetFullArgs", JSONArray())
            .put("modelArgs", modelArgs)
            .put("promptArgs", JSONObject()
                .put("prompt", withTriggers)
                .put("negativePrompt", p.negativePrompt))
            .put("basicDiffusionArgs", basic)
            .put("adetailerArgsMap", copy(p.adetailerArgsMap))
            .put("hiresFixFrontArgs", p.hiresFixFrontArgs?.let { copy(it) })
            .put("addWaterMark", p.addWaterMark)
            .put("advanced", p.advanced)
    }

    fun submit(payload: JSONObject, session: SessionStore): String {
        val env = ApiClient.post("/api/v1/muse/predict/task/submit", payload, session)
        val data = env.optJSONObject("data")
        val taskId = data?.optString("taskId")?.ifBlank { data.optString("id") } ?: ""
        if (taskId.isBlank()) {
            LogStore.w(TAG, "提交响应未含 taskId: ${ApiClient.truncate(env.toString(), 500)}")
            throw ApiException(-1, "提交成功但未返回任务ID，请查看日志")
        }
        return taskId
    }

    /** GET status?taskId=xxx（页面 5s 轮询） */
    fun taskStatus(taskId: String, session: SessionStore): TaskInfo {
        val env = ApiClient.get(
            "/api/v1/muse/predict/task/status",
            mapOf("taskId" to taskId),
            session
        )
        val data = env.optJSONObject("data") ?: JSONObject()
        return TaskInfo.fromJson(taskId, data)
    }

    // ---------- 历史 / 参数加载 ----------
    /** POST queryHistoryList，返回 {records, totalPage, ...} */
    fun history(page: Int, pageSize: Int = 10, session: SessionStore): Pair<List<GalleryItem>, Int> {
        val body = JSONObject()
            .put("pageNumber", page)
            .put("pageSize", pageSize)
            .put("predictMode", "PROFESSIONAL")
        val env = ApiClient.post("/api/v1/muse/predict/queryHistoryList", body, session)
        val data = env.optJSONObject("data") ?: JSONObject()
        val records = data.optJSONArray("records") ?: JSONArray()
        val out = ArrayList<GalleryItem>()
        for (i in 0 until records.length()) {
            val o = records.optJSONObject(i) ?: continue
            out.add(GalleryItem.fromJson(o))
        }
        return out to data.optInt("totalPage", 0)
    }

    /**
     * GET queryImagePredictDetail?imageId=xxx（或 historyId=xxx）
     * 返回 {submitPredictTaskRequest, submitQuickPredictTaskRequest, imageUrl, modelVersionDtoList}
     * —— 这是页面「加载历史参数」用的接口，字段比图库列表全。
     */
    fun imageDetail(item: GalleryItem, session: SessionStore): JSONObject? {
        val params = if (item.imageId.isNotBlank()) {
            mapOf("imageId" to item.imageId.filter { it.isDigit() })
        } else if (item.historyId.isNotBlank()) {
            mapOf("historyId" to item.historyId)
        } else {
            mapOf("imageId" to item.id.filter { it.isDigit() })
        }
        if (params.values.first().isBlank()) return null
        val env = ApiClient.get("/api/v1/muse/predict/queryImagePredictDetail", params, session)
        return env.optJSONObject("data")
    }

    /** 把历史详情解析成可编辑参数（含全部 LoRA 权重） */
    fun paramsFromDetail(detail: JSONObject): GenerateParams? {
        val req = detail.optJSONObject("submitPredictTaskRequest")
            ?: detail.optJSONObject("submitQuickPredictTaskRequest")
            ?: return null
        val promptArgs = req.optJSONObject("promptArgs") ?: JSONObject()
        val basic = req.optJSONObject("basicDiffusionArgs") ?: JSONObject()
        val modelArgs = req.optJSONObject("modelArgs") ?: JSONObject()
        val dtoList = detail.optJSONArray("modelVersionDtoList")

        val ckptId = modelArgs.optLong("checkpointModelVersionId")
        val ckptDto = DtoParser.findVersion(dtoList, ckptId)
        val ckptUrl = dtoDtoModelUrl(ckptDto)

        val loras = ArrayList<LoraItem>()
        val arr = modelArgs.optJSONArray("loraArgs") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val id = l.optLong("modelVersionId")
            val dto = DtoParser.findVersion(dtoList, id)
            val weight = when (val w = l.opt("scale")) {
                is Number -> w.toFloat()
                else -> 1f
            }
            loras.add(
                LoraItem(
                    versionId = id,
                    name = DtoParser.nameOf(dto),
                    versionName = dto?.optJSONObject("version")?.optString("name") ?: "",
                    weight = weight,
                    triggerWords = triggerWordsOf(l.opt("triggerWords")),
                    cover = DtoParser.coverOf(dto),
                    modelUrl = dtoDtoModelUrl(dto)
                )
            )
        }

        return GenerateParams(
            prompt = promptArgs.optString("prompt"),
            negativePrompt = promptArgs.optString("negativePrompt"),
            checkpointVersionId = ckptId,
            checkpointName = modelArgs.optString("checkpointShowInfo").ifBlank { DtoParser.nameOf(ckptDto) },
            checkpointModelUrl = ckptUrl,
            sdVersion = ckptDto?.optJSONObject("version")?.optString("stableDiffusionVersion") ?: "",
            width = basic.optInt("width", 1024),
            height = basic.optInt("height", 1024),
            steps = basic.optInt("numInferenceSteps", 30),
            cfgScale = numberDouble(basic.opt("guidanceScale"), 3.5),
            seed = numberLong(basic.opt("seed"), -1),
            sampler = basic.optString("sampler", "Euler"),
            imgCount = basic.optInt("numImagesPerPrompt", 1),
            loras = loras,
            basicExtras = copy(basic),
            adetailerArgsMap = copy(req.optJSONObject("adetailerArgsMap") ?: JSONObject()),
            hiresFixFrontArgs = req.optJSONObject("hiresFixFrontArgs")?.let { copy(it) },
            addWaterMark = req.optBoolean("addWaterMark", false),
            advanced = req.optBoolean("advanced", false)
        )
    }

    private fun dtoDtoModelUrl(dto: JSONObject?): String =
        dto?.optJSONObject("version")?.optString("modelUrl") ?: ""

    private fun triggerWordsOf(v: Any?): String = when (v) {
        is String -> v
        is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.toString() }
            .filter { it.isNotBlank() }.joinToString(",")
        else -> ""
    }

    private fun numberDouble(v: Any?, def: Double): Double = when (v) {
        is Number -> v.toDouble()
        else -> def
    }

    private fun numberLong(v: Any?, def: Long): Long = when (v) {
        is Number -> v.toLong()
        else -> def
    }

    /** org.json 没有深拷贝，手动复制一层（值都是基本类型/JSONObject/JSONArray，够用） */
    fun copy(o: JSONObject): JSONObject {
        val out = JSONObject()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = o.opt(k)
            when (v) {
                is JSONObject -> out.put(k, copy(v))
                is JSONArray -> out.put(k, JSONArray(v.toString()))
                null -> out.put(k, JSONObject.NULL)
                else -> out.put(k, v)
            }
        }
        return out
    }
}
