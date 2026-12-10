package com.modelscope.imagegen.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modelscope.imagegen.data.ApiException
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.data.GalleryDownloader
import com.modelscope.imagegen.data.GalleryItem
import com.modelscope.imagegen.data.GenerateParams
import com.modelscope.imagegen.data.LoraItem
import com.modelscope.imagegen.data.LoraMeta
import com.modelscope.imagegen.data.MagicBalance
import com.modelscope.imagegen.data.ModelItem
import com.modelscope.imagegen.data.ModelScopeApi
import com.modelscope.imagegen.data.TaskInfo
import com.modelscope.imagegen.log.LogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class UiState(
    val loggedIn: Boolean = false,
    val params: GenerateParams = GenerateParams(),
    val ckptList: List<ModelItem> = emptyList(),
    val loraList: List<ModelItem> = emptyList(),
    val loadingModels: Boolean = false,
    val submitting: Boolean = false,
    val task: TaskInfo? = null,
    val resultImages: List<String> = emptyList(),
    val lastError: String? = null,
    val info: String? = null,
    val gallery: List<GalleryItem> = emptyList(),
    val galleryLoading: Boolean = false,
    val galleryDeleting: Boolean = false,
    val galleryHasMore: Boolean = false,
    // 勾选打包下载：进度文案 / 是否下载中 / 已生成的压缩包（供「再保存一次」「分享」）
    val galleryDownloading: Boolean = false,
    val galleryDownloadProgress: String = "",
    val lastZipPath: String = "",
    val lastZipSavedToDownloads: Boolean = false,
    val sdVersions: List<Pair<String, String>> = emptyList(),
    // 魔粒余额：登录后在生成页显示可用额度，提交生图后自动刷新
    val balance: MagicBalance? = null,
    val balanceLoading: Boolean = false
)

class GenerateViewModel : ViewModel() {

    private val session get() = AppServices.session
    private val paramsStore get() = AppServices.params

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var trackedTaskId: String? = null
    private var imageConfig: JSONObject? = null

    init {
        refreshLoginState()
        restoreParams()
        loadDefaultTemplate()
        if (session.isLoggedIn) {
            loadModels("Checkpoint", "")
            resumeRunningTask()
            loadBalance()
        }
    }

    fun refreshLoginState() {
        _state.update { it.copy(loggedIn = session.isLoggedIn) }
    }

    fun onLoginResult() {
        refreshLoginState()
        loadModels("Checkpoint", "")
        restoreFromHistoryIfNeeded()
        resumeRunningTask()
        loadBalance()
    }

    fun onLogout() {
        session.clear()
        _state.update { it.copy(loggedIn = false, balance = null) }
    }

    /**
     * 拉取魔粒余额。余额接口失败不影响生图主流程，只记日志，UI 保留上一次结果。
     * 登录入口、提交成功后和手动点击刷新都会走这里。
     */
    fun loadBalance() {
        if (!session.isLoggedIn) return
        viewModelScope.launch {
            _state.update { it.copy(balanceLoading = true) }
            try {
                val b = withContext(Dispatchers.IO) { ModelScopeApi.magicCubeBalance(session) }
                _state.update { it.copy(balance = b, balanceLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                LogStore.w(TAG, "魔粒余额获取失败: ${t.message}")
                _state.update { it.copy(balanceLoading = false) }
            }
        }
    }

    // ---------- 参数 ----------

    fun updateParams(transform: (GenerateParams) -> GenerateParams) {
        _state.update { it.copy(params = transform(it.params)) }
    }

    /** 任何影响生成的表单变更都要调用，保证「切走回来不丢参数」 */
    fun persistParams() = paramsStore.save(_state.value.params)

    private fun restoreParams() {
        val local = paramsStore.load()
        if (local != null) {
            _state.update { it.copy(params = local) }
            LogStore.i(TAG, "使用本地保存的上次参数")
            enrichLoraMeta()
        } else {
            LogStore.i(TAG, "本地无参数，登录后从历史记录还原")
            if (session.isLoggedIn) restoreFromHistoryIfNeeded()
        }
    }

    private fun restoreFromHistoryIfNeeded() {
        if (paramsStore.hasSaved() && _state.value.params.checkpointVersionId != 0L) return
        viewModelScope.launch {
            try {
                val (records, _) = withContext(Dispatchers.IO) { ModelScopeApi.history(1, 1, session) }
                val first = records.firstOrNull() ?: return@launch
                val detail = withContext(Dispatchers.IO) { ModelScopeApi.imageDetail(first, session) }
                if (detail == null) return@launch
                val p = ModelScopeApi.paramsFromDetail(detail) ?: return@launch
                _state.update { it.copy(params = p, info = "已自动带入上次绘图参数") }
                paramsStore.save(p)
                enrichLoraMeta()
                LogStore.i(TAG, "从服务端历史还原参数: ckpt=${p.checkpointVersionId} loras=${p.loras.size}")
            } catch (t: Exception) {
                LogStore.w(TAG, "服务端参数还原失败: ${t.message}")
            }
        }
    }

    /** 加载公开默认配置，得到各 SD 版本的默认参数与尺寸 */
    private fun loadDefaultTemplate() {
        viewModelScope.launch {
            try {
                val image = withContext(Dispatchers.IO) { ModelScopeApi.defaultTemplate(session) }
                if (image == null) return@launch
                imageConfig = image
                val versions = ArrayList<Pair<String, String>>()
                val arr = image.optJSONArray("supportSDVersionList") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val value = o.optString("value")
                    if (value.isNotBlank()) versions.add(value to o.optString("label"))
                }
                _state.update { it.copy(sdVersions = versions) }
                LogStore.i(TAG, "默认配置加载完成: ${versions.size} 个 SD 版本")
            } catch (t: Exception) {
                LogStore.w(TAG, "默认配置加载失败: ${t.message}")
            }
        }
    }

    /** 从默认配置中找 SD 版本对应的 basicDiffusionArgs */
    private fun defaultsFor(subVersion: String): JSONObject? {
        if (subVersion.isBlank()) return null
        val arr = imageConfig?.optJSONArray("supportSDVersionList") ?: return null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("value") == subVersion) {
                return o.optJSONObject("defaultParams")?.optJSONObject("basicDiffusionArgs")
            }
        }
        return null
    }

    /** 套用官方默认参数到当前 params（纯函数，不触碰 StateFlow） */
    private fun withSdDefaults(p: GenerateParams, subVersion: String): GenerateParams {
        val basic = defaultsFor(subVersion) ?: return p.copy(sdVersion = subVersion)
        return p.copy(
            sdVersion = subVersion,
            width = intOf(basic.opt("width"), p.width),
            height = intOf(basic.opt("height"), p.height),
            steps = intOf(basic.opt("numInferenceSteps"), p.steps),
            cfgScale = doubleOf(basic.opt("guidanceScale"), p.cfgScale),
            basicExtras = ModelScopeApi.copy(basic)
        )
    }

    /** 选择底模后按 SD 版本套用官方默认参数 */
    private fun applySdDefaults(subVersion: String) {
        updateParams { withSdDefaults(it, subVersion) }
        persistParams()
    }

    // ---------- 模型 ----------

    /** 清空指定类型的模型列表（打开 LoRA 面板时先清一次，避免展示上一次的搜索结果） */
    fun clearModelList(type: String) {
        _state.update {
            if (type == "Checkpoint") it.copy(ckptList = emptyList()) else it.copy(loraList = emptyList())
        }
    }

    fun loadModels(type: String, keyword: String) {
        if (!session.isLoggedIn) return
        viewModelScope.launch {
            _state.update { it.copy(loadingModels = true) }
            try {
                val list = withContext(Dispatchers.IO) {
                    // 默认配置和模型列表并发启动时，先确保 SD 版本枚举已就绪
                    val versions = _state.value.sdVersions.map { it.first }.distinct()
                        .ifEmpty { ModelScopeApi.sdVersionValues(session) }
                    ModelScopeApi.modelList(keyword, type, session, sdVersions = versions)
                }
                // 只缓存无关键词的完整列表，搜索结果不覆盖；磁盘存储，24 小时过期
                if (keyword.isBlank()) AppServices.modelCache.save(type, list)
                var defaultedParams: GenerateParams? = null
                if (type == "Checkpoint" && _state.value.params.checkpointVersionId == 0L && list.isNotEmpty()) {
                    val def = list.first()
                    var p = _state.value.params.copy(
                        checkpointVersionId = def.versionId,
                        checkpointName = def.displayLabel,
                        checkpointModelUrl = def.modelUrl
                    )
                    p = withSdDefaults(p, def.sdSubVersion.ifBlank { def.sdVersion })
                    paramsStore.save(p)
                    defaultedParams = p
                }
                _state.update { s ->
                    when {
                        type == "Checkpoint" && defaultedParams != null ->
                            s.copy(ckptList = list, params = defaultedParams, loadingModels = false)
                        type == "Checkpoint" -> s.copy(ckptList = list, loadingModels = false)
                        else -> s.copy(loraList = list, loadingModels = false)
                    }
                }
                LogStore.i(TAG, "模型列表 $type '$keyword' -> ${list.size}")
            } catch (t: Exception) {
                LogStore.e(TAG, "模型列表加载失败 $type", t)
                // 网站接口随时可能变：无关键词的整表请求有 24 小时磁盘缓存可回退；
                // 带关键词的搜索回退整表缓存会给出不相关结果，所以只报错
                val cached = if (keyword.isBlank()) {
                    withContext(Dispatchers.IO) { AppServices.modelCache.load(type) }
                } else null
                _state.update {
                    if (!cached.isNullOrEmpty()) {
                        if (type == "Checkpoint") {
                            it.copy(
                                ckptList = cached,
                                loadingModels = false,
                                info = "模型列表接口异常，已显示上次加载的 ${cached.size} 条（${t.message}）"
                            )
                        } else {
                            it.copy(
                                loraList = cached,
                                loadingModels = false,
                                info = "模型列表接口异常，已显示上次加载的 ${cached.size} 条（${t.message}）"
                            )
                        }
                    } else {
                        it.copy(loadingModels = false, lastError = "模型列表加载失败: ${t.message}")
                    }
                }
            }
        }
    }

    fun selectCheckpoint(item: ModelItem) {
        updateParams {
            it.copy(
                checkpointVersionId = item.versionId,
                checkpointName = item.displayLabel,
                checkpointModelUrl = item.modelUrl
            )
        }
        applySdDefaults(item.sdSubVersion.ifBlank { item.sdVersion })
        persistParams()
        LogStore.i(TAG, "选择底模 ${item.displayLabel} id=${item.versionId}")
    }

    fun addLora(item: ModelItem) {
        val cur = _state.value.params.loras
        if (cur.any { it.versionId == item.versionId }) {
            _state.update { it.copy(info = "LoRA 已存在: ${item.name}") }
            return
        }
        updateParams {
            it.copy(
                loras = cur + LoraItem(
                    versionId = item.versionId,
                    name = item.name,
                    versionName = item.versionName,
                    weight = 0.7f,
                    triggerWords = item.triggerWords,
                    cover = item.cover,
                    modelUrl = item.modelUrl,
                    sdVersion = item.sdSubVersion.ifBlank { item.sdVersion }
                )
            )
        }
        persistParams()
        enrichLoraMeta()
        LogStore.i(TAG, "添加 LoRA ${item.name} id=${item.versionId}")
    }

    fun removeLora(index: Int) {
        val cur = _state.value.params.loras.toMutableList()
        if (index in cur.indices) {
            val removed = cur.removeAt(index)
            updateParams { it.copy(loras = cur) }
            persistParams()
            LogStore.i(TAG, "移除 LoRA ${removed.name}")
        }
    }

    fun updateLoraWeight(index: Int, weight: Float) {
        val cur = _state.value.params.loras.toMutableList()
        if (index in cur.indices) {
            cur[index] = cur[index].copy(weight = weight)
            updateParams { it.copy(loras = cur) }
        }
    }

    // ---------- LoRA 中文名 / 封面补全 ----------

    private var metaJob: Job? = null

    /**
     * 已选 LoRA 补中文名、封面与版本：历史参数还原出来的只有 modelUrl（org/name，英文），
     * 从选择器添加的也只拿到英文全名。先查 10 天磁盘缓存，缓存缺字段时重新请求模型详情，
     * 同一个 org/name 只查一次，避免每次启动都重复获取。
     */
    private fun enrichLoraMeta() {
        val loras = _state.value.params.loras
        if (loras.isEmpty()) return
        val keys = loras.mapNotNull { l ->
            ModelScopeApi.modelKey(l.modelUrl).takeIf { it.contains("/") }
        }.distinct()
        if (keys.isEmpty()) {
            LogStore.w(TAG, "LoRA 补全跳过：没有可用的 modelUrl（${loras.map { it.versionId }}）")
            return
        }
        metaJob?.cancel()
        metaJob = viewModelScope.launch {
            for (key in keys) {
                val cached = withContext(Dispatchers.IO) { AppServices.loraMeta.load(key) }
                // 旧缓存只有中文名和封面，缺版本名时必须重新拉详情，否则历史参数一直显示「版本未知」
                val complete = cached != null && isMetaComplete(key, loras, cached)
                val meta = if (complete) cached
                else fetchLoraMeta(key, loras, force = true) ?: cached
                if (meta == null) {
                    LogStore.w(TAG, "LoRA 补全失败 $key：无缓存且详情请求失败")
                    continue
                }
                applyLoraMeta(key, meta)
            }
        }
    }

    /** 缓存能否补齐当前 LoRA 的全部展示字段 */
    private fun isMetaComplete(key: String, loras: List<LoraItem>, meta: LoraMeta): Boolean =
        loras.filter { ModelScopeApi.modelKey(it.modelUrl) == key }.all { l ->
            (l.cover.isNotBlank() || meta.covers[l.versionId].orEmpty().isNotBlank()) &&
                (hasChinese(l.name) || meta.chineseName.isNotBlank()) &&
                (l.versionName.isNotBlank() || meta.versionNames[l.versionId].orEmpty().isNotBlank()) &&
                (l.sdVersion.isNotBlank() || meta.sdVersions[l.versionId].orEmpty().isNotBlank())
        }

    /** 缓存未命中或字段不全才发请求；force 用于缓存命中但缺版本字段的场景 */
    private suspend fun fetchLoraMeta(
        key: String, loras: List<LoraItem>, force: Boolean = false
    ): LoraMeta? {
        if (!force) {
            val need = loras.any {
                ModelScopeApi.modelKey(it.modelUrl) == key &&
                    (it.cover.isBlank() || !hasChinese(it.name) || it.versionName.isBlank() || it.sdVersion.isBlank())
            }
            if (!need) return null
        }
        return withContext(Dispatchers.IO) {
            try {
                val meta = ModelScopeApi.modelMeta(key, session)
                if (meta != null) {
                    AppServices.loraMeta.save(key, meta)
                    LogStore.d(TAG, "LoRA 详情 $key: 版本名=${meta.versionNames.size} SD=${meta.sdVersions.size}")
                }
                meta
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                LogStore.w(TAG, "LoRA 元数据获取失败 $key: ${t.message}")
                null
            }
        }
    }

    /** 把元数据套回已选列表：补封面、中文名、版本名与 SD 版本 */
    private fun applyLoraMeta(key: String, meta: LoraMeta) {
        var changed = false
        val next = _state.value.params.loras.map { l ->
            if (ModelScopeApi.modelKey(l.modelUrl) != key) return@map l
            val cover = l.cover.ifBlank { meta.covers[l.versionId].orEmpty() }
            val name = if (meta.chineseName.isNotBlank() && meta.chineseName != l.name) {
                meta.chineseName
            } else l.name
            val versionName = l.versionName.ifBlank { meta.versionNames[l.versionId].orEmpty() }
            val sdVersion = l.sdVersion.ifBlank { meta.sdVersions[l.versionId].orEmpty() }
            if (cover == l.cover && name == l.name && versionName == l.versionName && sdVersion == l.sdVersion) l
            else {
                changed = true
                l.copy(name = name, cover = cover, versionName = versionName, sdVersion = sdVersion)
            }
        }
        if (!changed) return
        updateParams { it.copy(loras = next) }
        persistParams()
        LogStore.i(TAG, "LoRA 补全 $key: ${next.filter { ModelScopeApi.modelKey(it.modelUrl) == key }
            .joinToString { "${it.name} v=${it.versionName} sd=${it.sdVersion} cover=${it.cover.isNotBlank()}" }}")
        val stillMissing = next.filter {
            ModelScopeApi.modelKey(it.modelUrl) == key && it.versionName.isBlank()
        }
        if (stillMissing.isNotEmpty()) {
            LogStore.w(TAG, "LoRA 版本仍缺失 $key: ids=${stillMissing.map { it.versionId }} " +
                "详情可用版本=${meta.versionNames.keys}")
        }
    }

    private fun hasChinese(s: String): Boolean = s.any { it in '\u4e00'..'\u9fff' }

    // ---------- 提交 / 轮询 ----------

    fun submit() {
        val p = _state.value.params
        if (!session.isLoggedIn) {
            _state.update { it.copy(lastError = "请先登录魔搭") }
            return
        }
        if (p.prompt.isBlank()) {
            _state.update { it.copy(lastError = "请输入提示词") }
            return
        }
        if (p.checkpointVersionId == 0L) {
            _state.update { it.copy(lastError = "请选择底模") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, lastError = null, resultImages = emptyList()) }
            persistParams()
            try {
                val payload = ModelScopeApi.buildTxt2ImgPayload(p)
                LogStore.i(
                    TAG, "提交生图: ckpt=${p.checkpointVersionId} ${p.width}x${p.height} " +
                        "steps=${p.steps} cfg=${p.cfgScale} seed=${p.seed} count=${p.imgCount} loras=${p.loras.size}"
                )
                val taskId = withContext(Dispatchers.IO) { ModelScopeApi.submit(payload, session) }
                _state.update { it.copy(submitting = false, info = "任务已提交: $taskId") }
                paramsStore.lastTaskId = taskId
                // 魔粒在提交时扣减，立即刷新余额
                loadBalance()
                watchTask(taskId)
            } catch (t: Exception) {
                LogStore.e(TAG, "提交失败", t)
                _state.update { it.copy(submitting = false, lastError = "提交失败: ${t.message}") }
            }
        }
    }

    /** app 重启后恢复对进行中任务的跟踪 */
    fun resumeRunningTask() {
        val id = paramsStore.lastTaskId
        if (id.isBlank() || !session.isLoggedIn) return
        viewModelScope.launch {
            try {
                val task = withContext(Dispatchers.IO) { ModelScopeApi.taskStatus(id, session) }
                if (!task.isFinished) {
                    LogStore.i(TAG, "恢复任务跟踪 $id status=${task.status}")
                    watchTask(id)
                } else if (task.isSucceed && task.imageUrls.isNotEmpty()) {
                    _state.update { it.copy(resultImages = task.imageUrls) }
                }
            } catch (t: Exception) {
                LogStore.w(TAG, "恢复任务失败: ${t.message}")
            }
        }
    }

    fun watchTask(taskId: String) {
        pollJob?.cancel()
        trackedTaskId = taskId
        pollJob = viewModelScope.launch {
            LogStore.i(TAG, "开始轮询任务 $taskId (5s/次)")
            var failCount = 0
            while (trackedTaskId == taskId && isActive) {
                try {
                    val task = withContext(Dispatchers.IO) { ModelScopeApi.taskStatus(taskId, session) }
                    failCount = 0
                    _state.update { it.copy(task = task) }
                    if (task.isFinished) {
                        // 任务结束再刷一次，覆盖扣费延迟到账的情况
                        loadBalance()
                        if (task.isSucceed && task.imageUrls.isNotEmpty()) {
                            _state.update {
                                it.copy(
                                    task = null,
                                    resultImages = task.imageUrls,
                                    info = "生成完成，共 ${task.imageUrls.size} 张"
                                )
                            }
                            LogStore.i(TAG, "任务完成 $taskId 图片数=${task.imageUrls.size}")
                        } else {
                            _state.update {
                                it.copy(
                                    task = null,
                                    lastError = when (task.status) {
                                        "FAILED" -> "生成失败: ${task.detail.ifBlank { "请查看日志" }}"
                                        "CANCELED" -> "任务已取消"
                                        else -> "任务已结束但未返回图片"
                                    }
                                )
                            }
                        }
                        paramsStore.lastTaskId = ""
                        break
                    }
                } catch (e: ApiException) {
                    if (e.code == 401) {
                        _state.update {
                            it.copy(task = null, loggedIn = false, lastError = "登录失效，请重新登录")
                        }
                        break
                    }
                    failCount++
                    LogStore.w(TAG, "轮询失败($failCount): ${e.message}")
                    if (failCount >= 10) {
                        _state.update { it.copy(task = null, lastError = "进度查询失败: ${e.message}") }
                        break
                    }
                } catch (t: Exception) {
                    failCount++
                    LogStore.w(TAG, "轮询网络错误($failCount): ${t.message}")
                    if (failCount >= 10) {
                        _state.update { it.copy(task = null, lastError = "进度查询失败: ${t.message}") }
                        break
                    }
                }
                delay(5000)
            }
        }
    }

    // ---------- 图库 / 历史参数加载 ----------

    fun loadGallery(reset: Boolean = true) {
        if (!session.isLoggedIn) {
            _state.update { it.copy(lastError = "请先登录") }
            return
        }
        if (_state.value.galleryLoading) return
        val page = if (reset) 1 else _state.value.gallery.size / 10 + 1
        viewModelScope.launch {
            _state.update { it.copy(galleryLoading = true) }
            try {
                val (list, totalPage) = withContext(Dispatchers.IO) { ModelScopeApi.history(page, 10, session) }
                _state.update { s ->
                    s.copy(
                        gallery = if (reset) list else s.gallery + list,
                        galleryHasMore = page < totalPage,
                        galleryLoading = false
                    )
                }
                LogStore.i(TAG, "图库 page=$page -> ${list.size} 条")
            } catch (t: Exception) {
                LogStore.e(TAG, "图库加载失败", t)
                _state.update { it.copy(galleryLoading = false, lastError = "图库加载失败: ${t.message}") }
            }
        }
    }

    /**
     * 删除单张历史图片。页面批量删除接口的 imageIdList 用的就是 imageId
     * （与 queryHistoryList 的 image.imageId 同一数值），这里只删一张也走同一接口。
     */
    fun deleteGalleryImage(item: GalleryItem) {
        if (_state.value.galleryDeleting) return
        val id = item.imageId.ifBlank { item.id }.filter { it.isDigit() }.toLongOrNull()
        if (id == null || id == 0L) {
            _state.update { it.copy(lastError = "该记录没有可删除的图片ID") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(galleryDeleting = true, lastError = null, info = null) }
            try {
                val ok = withContext(Dispatchers.IO) { ModelScopeApi.deleteImages(listOf(id), session) }
                if (ok) {
                    _state.update { s ->
                        s.copy(
                            gallery = s.gallery.filterNot {
                                it.imageId == item.imageId && it.historyId == item.historyId
                            },
                            info = "已删除历史图片（ID=$id）"
                        )
                    }
                    LogStore.i(TAG, "删除历史图片成功 id=$id")
                } else {
                    _state.update { it.copy(lastError = "删除失败，服务端未确认，请查看日志") }
                }
            } catch (t: Exception) {
                LogStore.e(TAG, "删除历史图片失败 id=$id", t)
                _state.update { it.copy(lastError = "删除失败: ${t.message}") }
            } finally {
                _state.update { it.copy(galleryDeleting = false) }
            }
        }
    }

    /**
     * 勾选打包下载：把选中历史图的原图下载下来打成 zip，并存入系统「下载」目录。
     * 存不进去（低版本 Android / MediaStore 异常）时保留 zip 供 UI 走系统分享兜底。
     * 原图直链无需 Cookie，具体见 GalleryDownloader 注释。
     */
    fun downloadGalleryImages(items: List<GalleryItem>) {
        if (_state.value.galleryDownloading) return
        if (items.isEmpty()) {
            _state.update { it.copy(lastError = "请先勾选要下载的图片") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    galleryDownloading = true,
                    galleryDownloadProgress = "准备中 0/${items.size}",
                    lastError = null,
                    info = null,
                    lastZipPath = "",
                    lastZipSavedToDownloads = false
                )
            }
            try {
                val outDir = java.io.File(AppServices.appContext.cacheDir, "gallery_zip")
                val result = withContext(Dispatchers.IO) {
                    GalleryDownloader.downloadAndZip(items, outDir) { done, total, name ->
                        _state.update {
                            it.copy(galleryDownloadProgress = "$done/$total · $name")
                        }
                    }
                }
                // 先尝试直接落盘到系统下载目录；失败也不删 zip，UI 里还能分享
                val saved = withContext(Dispatchers.IO) {
                    GalleryDownloader.saveToDownloads(
                        AppServices.appContext, result.file, result.file.name
                    )
                }
                val failTip = if (result.failCount > 0) "，${result.failCount} 张失败" else ""
                _state.update {
                    it.copy(
                        galleryDownloading = false,
                        galleryDownloadProgress = "",
                        lastZipPath = result.file.absolutePath,
                        lastZipSavedToDownloads = saved != null,
                        info = if (saved != null) {
                            "已打包 ${result.successCount} 张存入「下载」目录${failTip}"
                        } else {
                            "已打包 ${result.successCount} 张${failTip}，点「分享压缩包」保存"
                        }
                    )
                }
                LogStore.i(TAG, "打包下载完成: 成功=${result.successCount} 失败=${result.failCount} 存下载目录=${saved != null}")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                LogStore.e(TAG, "勾选打包下载失败", t)
                _state.update {
                    it.copy(
                        galleryDownloading = false,
                        galleryDownloadProgress = "",
                        lastError = "打包下载失败: ${t.message}"
                    )
                }
            }
        }
    }

    /** 把某张历史图的完整参数灌回表单（含 6 个 LoRA 权重） */
    fun loadParamsFromHistory(item: GalleryItem) {
        viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) { ModelScopeApi.imageDetail(item, session) }
                if (detail == null) {
                    _state.update { it.copy(lastError = "该记录没有可加载的参数") }
                    return@launch
                }
                val p = ModelScopeApi.paramsFromDetail(detail)
                if (p == null) {
                    _state.update { it.copy(lastError = "参数解析失败，请查看日志") }
                    return@launch
                }
                _state.update {
                    it.copy(
                        params = p.copy(
                            checkpointName = p.checkpointName.ifBlank {
                                it.ckptList.firstOrNull { c -> c.versionId == p.checkpointVersionId }
                                    ?.displayLabel ?: ""
                            }
                        ),
                        info = "已加载历史参数（LoRA ${p.loras.size} 个）",
                        resultImages = listOfNotNull(item.url.ifBlank { null })
                    )
                }
                persistParams()
                enrichLoraMeta()
                LogStore.i(TAG, "历史参数已加载: ckpt=${p.checkpointVersionId} loras=${p.loras.size}")
            } catch (t: Exception) {
                LogStore.e(TAG, "历史参数加载失败", t)
                _state.update { it.copy(lastError = "参数加载失败: ${t.message}") }
            }
        }
    }

    fun clearError() = _state.update { it.copy(lastError = null, info = null) }

    /** 缓存压缩包被系统清理后，提示用户重新打包 */
    fun notifyZipExpired() = _state.update {
        it.copy(info = "压缩包已被系统清理，请重新勾选打包")
    }

    companion object {
        private const val TAG = "VM"

        private fun intOf(v: Any?, def: Int): Int = when (v) {
            is Number -> v.toInt()
            else -> def
        }

        private fun doubleOf(v: Any?, def: Double): Double = when (v) {
            is Number -> v.toDouble()
            else -> def
        }
    }
}
