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

    // ---------- 魔粒余额 ----------
    /**
     * 页面右上角 Magic Cube 的余额：GET /openapi/v1/magicubes/balance。
     * 两点与本项目其它接口不同：
     *  1. 路径不在 /api/v1/muse 前缀下，fullUrl 会误拼，这里必须传完整 URL；
     *  2. 响应是 {success, request_id, data:{...}}，没有站点常见的 {Code, Data} 外层，
     *     ApiClient 拆包后 data 仍在内层。
     * 未登录返回 HTTP 401 / InvalidAuthentication，由调用方静默处理。
     */
    fun magicCubeBalance(session: SessionStore): MagicBalance {
        val url = ApiClient.HOST + "/openapi/v1/magicubes/balance"
        val env = ApiClient.get(url, session = session)
        val data = env.optJSONObject("data")
            ?: throw ApiException(-1, "余额响应缺少 data: ${ApiClient.truncate(env.toString(), 300)}")
        LogStore.d(
            TAG, "魔粒余额: 总=${data.optLong("total_balance")} " +
                "可用=${data.optLong("available_balance")} 冻结=${data.optLong("frozen_amount")} " +
                "禁用=${data.optBoolean("is_disabled")}"
        )
        return MagicBalance.fromJson(data)
    }

    // ---------- 模型列表 ----------
    /**
     * 从公开默认配置取所有 SD 版本枚举值。
     * 页面 UI 的 "all" 只是「全部版本」选项，发 model/list 前会替换成具体枚举列表。
     */
    fun sdVersionValues(session: SessionStore): List<String> {
        val image = defaultTemplate(session) ?: return emptyList()
        val arr = image.optJSONArray("supportSDVersionList") ?: JSONArray()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i)?.optString("value").orEmpty()
            if (v.isNotBlank()) out.add(v)
        }
        return out.toList()
    }

    /**
     * 模型列表（带降级链，网站接口变动时不至于整体挂掉）：
     * 1. 主：dolphin 模型库搜索（页面「选择模型」弹窗 2026-12 当前实际调用的接口，
     *    PUT /api/v1/dolphin/models，请求体只有 aigc_type 等稳定字段，不依赖易变枚举）
     * 2. 降级：muse/model/list（去掉 modelHubType —— 服务端对 ALL/MY 报 40218）
     * 两者都失败才抛出，由 ViewModel 回退本地缓存。
     */
    fun modelList(
        keyword: String,
        modelType: String,
        session: SessionStore,
        sdVersions: List<String> = emptyList(),
        page: Int = 1
    ): List<ModelItem> {
        try {
            val list = dolphinModelList(keyword, modelType, session, page)
            LogStore.d(TAG, "modelList(dolphin $modelType, '$keyword') -> ${list.size}")
            return list
        } catch (t: Exception) {
            LogStore.w(TAG, "dolphin 模型列表失败，降级 muse/model/list: ${t.message}")
        }
        val list = museModelList(keyword, modelType, session, sdVersions, page)
        LogStore.d(TAG, "modelList(muse $modelType, '$keyword') -> ${list.size}")
        return list
    }

    /**
     * 主接口：页面模型选择弹窗的模型库搜索。
     * 页面 utils chunk 的构造函数：SingleCriterion 固定 aigc_type + vision_foundation(all)，
     * Criterion 留空即可（SD 版本过滤是可选的）。响应 Data.Model.Models[]，
     * 每个模型带 MuseInfo.versions[]（id 即提交用的 modelVersionId）。
     */
    private fun dolphinModelList(
        keyword: String,
        modelType: String,
        session: SessionStore,
        page: Int
    ): List<ModelItem> {
        val single = JSONArray()
            .put(JSONObject()
                .put("category", "aigc_type")
                .put("DateType", "string")
                .put("predicate", "equal")
                .put("StringValue", modelType))
            .put(JSONObject()
                .put("category", "vision_foundation")
                .put("DateType", "string")
                .put("predicate", "equal")
                .put("StringValue", "all"))
        val body = JSONObject()
            .put("PageSize", 30)
            .put("PageNumber", page)
            .put("SortBy", "AigcDefault")
            .put("Target", "")
            .put("IsAigc", true)
            .put("Name", keyword)
            .put("SingleCriterion", single)
            .put("Criterion", JSONArray())
            .put("IsStar", false)
        val env = ApiClient.put("/api/v1/dolphin/models", body, session)
        val models = env.optJSONObject("Model")?.optJSONArray("Models") ?: JSONArray()
        val out = ArrayList<ModelItem>()
        for (i in 0 until models.length()) {
            val m = models.optJSONObject(i) ?: continue
            val muse = m.optJSONObject("MuseInfo") ?: continue
            val versions = muse.optJSONArray("versions") ?: continue
            // 模型全名：MuseInfo.model.modelName（org/name 形式），兜底 Path/Name 拼接
            val fullName = muse.optJSONObject("model")?.optString("modelName")
                ?.ifBlank { null }
                ?: listOf(m.optString("Path"), m.optString("Name"))
                    .filter { it.isNotBlank() }.joinToString("/")
            val modelCover = m.optJSONArray("CoverImages")?.optJSONObject(0)?.optString("url") ?: ""
            val modelTriggers = ModelItem.triggerWordsOf(m.opt("TriggerWords"))
            for (j in 0 until versions.length()) {
                val v = versions.optJSONObject(j) ?: continue
                val mv = v.optJSONObject("modelVersion") ?: JSONObject()
                val cover = v.optJSONArray("coverImages")?.optJSONObject(0)?.optString("url")
                    ?: modelCover
                out.add(
                    ModelItem(
                        versionId = v.optLong("id"),
                        modelId = m.optLong("Id"),
                        name = fullName,
                        // showName 是可读版本名（如 c1-st10000），versionName 是时间戳，优先展示前者
                        versionName = mv.optString("showName").ifBlank { mv.optString("versionName") },
                        modelUrl = mv.optString("modelUrl"),
                        cover = cover,
                        triggerWords = ModelItem.triggerWordsOf(mv.opt("triggerWords"))
                            .ifBlank { modelTriggers },
                        sdVersion = v.optString("stableDiffusionVersion"),
                        sdSubVersion = v.optString("stableDiffusionSubVersion")
                    )
                )
            }
        }
        return out
    }

    /**
     * 降级接口：POST model/list。
     * 页面专业生图请求体（页面 fe 函数构造）：
     * {modelType:["Checkpoint"], modelName, stableDiffusionVersions:["FLUX_1",...],
     *  stableDiffusionSubVersions:[...], syncStatus:"MUSE_FINISHED", canAccess:false,
     *  supportAigcInference:true, pageQuery:{pageNumber,pageSize}}
     * 服务端 ModelListRequest.modelType 是 List<ModelType>，必须传数组；
     * modelHubType 不能传空串（枚举反序列化失败），也不能传 ALL/MY（业务错误 40218），
     * 实测省略该字段可通过；
     * stableDiffusionVersions 是枚举数组，"all" 只是 UI 占位符，不能直接发。
     */
    private fun museModelList(
        keyword: String,
        modelType: String,
        session: SessionStore,
        sdVersions: List<String>,
        page: Int
    ): List<ModelItem> {
        // 未提前加载默认配置时兜底查一次，避免 "all" 触发服务端反序列化失败
        val versions = sdVersions.ifEmpty { sdVersionValues(session) }
        val versionArray = JSONArray()
        versions.forEach { versionArray.put(it) }
        val body = JSONObject()
            .put("modelType", JSONArray().put(modelType))
            .put("modelName", keyword)
            .put("stableDiffusionVersions", versionArray)
            .put("stableDiffusionSubVersions", versionArray)
            .put("syncStatus", "MUSE_FINISHED")
            .put("canAccess", false)
            // 页面 fe 函数：训练场景传 supportAigcTrain，生图场景传 supportAigcInference
            .put("supportAigcInference", true)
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
        return out
    }

    // ---------- 模型详情（中文名 / 封面补全） ----------
    /**
     * 从模型地址提取 org/name（详情接口的路径部分）。
     * `modelscope://awol2005ex/qianxia?revision=x` -> `awol2005ex/qianxia`
     */
    fun modelKey(modelUrl: String): String =
        modelUrl.substringAfter("://", modelUrl).substringBefore("?").trim('/')

    /**
     * 模型详情：GET /api/v1/models/{org}/{name}（页面模型卡片同源的公开接口）。
     * 历史参数还原出来的 LoRA 只有 modelUrl，没有中文名和封面，用这个接口补：
     *  - Data.ChineseName：模型中文名（如「千夏」）
     *  - Data.MuseInfo.versions[]：每个版本的 id（即 modelVersionId）与 coverImages 封面
     */
    fun modelMeta(modelUrl: String, session: SessionStore): LoraMeta? {
        val key = modelKey(modelUrl)
        if (!key.contains("/")) return null
        val env = ApiClient.get("/api/v1/models/$key", session = session)
        // ApiClient 返回内层 Data，这里就是模型详情对象；拿不到版本信息说明路径不对
        val muse = env.optJSONObject("MuseInfo") ?: return null
        val covers = HashMap<Long, String>()
        val versionNames = HashMap<Long, String>()
        val sdVersions = HashMap<Long, String>()
        val versions = muse.optJSONArray("versions") ?: JSONArray()
        for (i in 0 until versions.length()) {
            val v = versions.optJSONObject(i) ?: continue
            val id = v.optLong("id")
            val mv = v.optJSONObject("modelVersion") ?: JSONObject()
            val url = v.optJSONArray("coverImages")?.optJSONObject(0)?.optString("url") ?: ""
            if (url.isNotBlank()) covers[id] = url
            // 版本名优先 showName（如 c1-st10000），兜底时间戳 versionName
            val versionName = mv.optString("showName").ifBlank { mv.optString("versionName") }
            if (versionName.isNotBlank()) versionNames[id] = versionName
            val sdVersion = v.optString("stableDiffusionSubVersion")
                .ifBlank { mv.optString("stableDiffusionSubVersion") }
            if (sdVersion.isNotBlank()) sdVersions[id] = sdVersion
        }
        LogStore.d(TAG, "modelMeta($key) 中文名=${env.optString("ChineseName")} 封面=${covers.size} 版本=${versionNames.size}")
        return LoraMeta(
            chineseName = env.optString("ChineseName"),
            covers = covers,
            versionNames = versionNames,
            sdVersions = sdVersions
        )
    }

    // ---------- 提交生图 ----------
    /**
     * 页面提交体（视频/图片同构）：
     * {
     *   predictMode: "PROFESSIONAL", predictType: "TXT_2_IMG",   // 顶层必填，缺了报 40100「任务类型不能为空」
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
            .put("predictMode", "PROFESSIONAL")
            .put("predictType", "TXT_2_IMG")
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
     * 批量删除历史图片：POST /api/v1/muse/image/batchDelete
     * 页面 index-BUFIszW_.js 的 batchDeleteImage 把选中项的 id（即 imageId）组成数组提交，
     * 单次最多 50 张；响应 Data.data.isDeleted=true 视为成功（页面同时兼容旧包络）。
     */
    fun deleteImages(imageIds: List<Long>, session: SessionStore): Boolean {
        if (imageIds.isEmpty()) return false
        val arr = JSONArray()
        imageIds.forEach { arr.put(it) }
        val env = ApiClient.post("/api/v1/muse/image/batchDelete", JSONObject().put("imageIdList", arr), session)
        // ApiClient 已拆掉外层，返回的是 Data；两种包络都兼容，避免站点改版后误报失败
        val deleted = env.optJSONObject("data")?.optBoolean("isDeleted") == true ||
            env.optBoolean("isDeleted")
        if (!deleted) LogStore.w(TAG, "删除响应未确认 isDeleted: ${ApiClient.truncate(env.toString(), 500)}")
        return deleted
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
            // 历史 DTO 字段名可能随页面调整，打原始结构便于一次定位短名/封面字段
            LogStore.d(TAG, "历史 LoRA DTO id=$id: ${dto?.toString()?.take(1200)}")
            loras.add(
                LoraItem(
                    versionId = id,
                    // 历史接口的 modelVersionDtoList 只有 modelUrl/versionId，没有模型名，
                    // 从 modelscope://org/name?revision=x 提取 org/name 兜底
                    name = DtoParser.nameOf(dto).ifBlank {
                        dtoDtoModelUrl(dto).substringAfter("://", "").substringBefore("?")
                    },
                    versionName = DtoParser.versionNameOf(dto),
                    weight = weight,
                    triggerWords = triggerWordsOf(l.opt("triggerWords")),
                    cover = DtoParser.coverOf(dto),
                    modelUrl = dtoDtoModelUrl(dto),
                    // 历史 DTO 通常没有 SD 版本，为空时由 ViewModel 补详情
                    sdVersion = DtoParser.sdVersionOf(dto)
                )
            )
        }

        return GenerateParams(
            prompt = promptArgs.optString("prompt"),
            negativePrompt = promptArgs.optString("negativePrompt"),
            checkpointVersionId = ckptId,
            // 详情里没有 checkpointShowInfo，dto 也是扁平的没有 model 对象，
            // 兜底从 baseModelUrl（modelscope://org/name?revision=x）提取 org/name
            checkpointName = modelArgs.optString("checkpointShowInfo")
                .ifBlank { DtoParser.nameOf(ckptDto) }
                .ifBlank { ckptUrl.substringAfter("://", "").substringBefore("?") },
            checkpointModelUrl = ckptUrl,
            sdVersion = ckptDto?.optJSONObject("version")?.optString("stableDiffusionVersion")
                ?.ifBlank { modelArgs.optString("stableDiffusionVersion") }
                ?: modelArgs.optString("stableDiffusionVersion"),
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

    private fun dtoDtoModelUrl(dto: JSONObject?): String {
        if (dto == null) return ""
        // 历史详情扁平结构 modelUrl 在顶层；模型列表结构在 version 里
        return dto.optString("modelUrl").ifBlank {
            dto.optJSONObject("version")?.optString("modelUrl") ?: ""
        }
    }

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
