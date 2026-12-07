# AGENTS.md — 开发规范与 API 参考

改动接口相关代码前，必读「API 参考」章节。

## 1. 技术栈与约定

- Kotlin 1.9.22 + Jetpack Compose (Material3), AGP 8.2.2, compileSdk 34, minSdk 26
- 单 Activity + `GenerateViewModel`（StateFlow）+ data 层对象；不引入 Hilt/Ktor/Retrofit
- 网络：OkHttp 直连 + `org.json`；所有网络调用在 data 层 `withContext(Dispatchers.IO)`
- 导航：状态式 `enum class Screen`，不引入 Navigation-Compose
- 全局服务：`AppServices` 单例（`session` / `params`）
- 注释与日志文案一律中文
- UI 触控：主按钮 ≥52dp，LoRA 每条独立成行、权重滑条单独一行（针对误触痛点）

## 2. 强制规范

1. 所有网络请求写日志（URL、body 截断 1500、响应截断 3000），用户依赖日志导出排障
2. 登录 Cookie 只存 `SessionStore`（EncryptedSharedPreferences），日志中 token 脱敏
3. 任何影响生成的表单变更都要调用 `vm.persistParams()` —— "切走回来不丢参数"的核心
4. 输入框高频变化路径不打日志，避免刷屏
5. 改 payload 结构后必须跑 `.\gradlew.bat :app:assembleDebug`，并真机验证一次提交

## 3. API 参考（modelscope.cn 专业生图，2026-12 JS 逆向）

分析来源：`https://www.modelscope.cn/aigc/image-generation?tab=advanced` 的 route chunk
`index-B3m15rbx.js` 动态加载的 `esm-Dc9WyQFu.js`（2.4MB），以及公开接口实测。

### 3.1 域名 / 请求约定

| 项 | 值 |
|---|---|
| 域名 | `https://www.modelscope.cn`（全部接口同域） |
| 路径改写 | 页面拦截器把 `/api/v1/xxx` 改成 `/api/v1/muse/xxx`，本 app 直接写最终路径 |
| 登录态 | Cookie，核心 `m_session_id`；`csrf_token` 需 URL 解码后作为 `X-CSRF-TOKEN` 头（POST/DELETE/PUT） |
| 响应包络 | 外层 `{Code, Data, Success, Message}`；内层 `{code, data, success, message, requestId}` |
| 登录失效 | 外层 `Code=10010101003` / Message 含「未登录」/ HTTP 401 |

### 3.2 端点清单

| 功能 | 方法 / 路径 | 请求 | 响应 `data` |
|---|---|---|---|
| 默认配置 | GET `/api/v1/muse/predict/defaultTemplateV2` | — | `{IMAGE:{defaultRequest, supportSDVersionList:[...], ...}}`（公开可访问） |
| 模型列表 | POST `/api/v1/muse/model/list` | 见 3.3 | `{records:[ModelRecord], pageNumber, totalRow}` |
| 提交生图 | POST `/api/v1/muse/predict/task/submit` | 见 3.4 | `{taskId}` |
| 任务状态 | GET `/api/v1/muse/predict/task/status?taskId=xxx` | — | `{status, progress:{percent,detail}, predictResult:{images:[{imageUrl}]}}`（页面 5s 轮询） |
| 历史列表 | POST `/api/v1/muse/predict/queryHistoryList` | `{pageNumber, pageSize, predictMode:"PROFESSIONAL"}` | `{records:[{url,imageId,id,historyId,width,height,createTime}], totalPage}` |
| 历史参数详情 | GET `/api/v1/muse/predict/queryImagePredictDetail?imageId=xxx`（或 `historyId`） | — | `{submitPredictTaskRequest, submitQuickPredictTaskRequest, imageUrl, modelVersionDtoList}` |

状态值：`DEFAULT / PENDING / PROCESSING / UNDER_REVIEW / SUCCEED / FAILED / CANCELED`。
`SUCCEED/FAILED/CANCELED` 为终态；成功时 `predictResult.images[].imageUrl` 即结果图。

### 3.3 模型列表请求体

```jsonc
{
  "modelType": "Checkpoint" | "LoRA" | "VAE",
  "modelName": "搜索关键词",
  "modelHubType": "",
  "stableDiffusionVersions": ["all"],
  "syncStatus": "MUSE_FINISHED",
  "canAccess": false,
  "pageQuery": { "pageNumber": 1, "pageSize": 30 }
}
```

`records[]` 结构：`{model:{id,modelName,showName,modelType}, modelVersion:{id,modelUrl,name,
stableDiffusionVersion,stableDiffusionSubVersion,triggerWords,firstCoverImage:[{url}]}}`。
**提交用的是 `modelVersion.id`，不是 `model.id`。**

### 3.4 提交生图 payload（核心）

来自页面 `SE` hook 的 `start()` + `Hm()` 触发词处理：

```jsonc
{
  "paintingParams": { "predictType": "TXT_2_IMG" },
  "controlNetFullArgs": [],
  "modelArgs": {
    "checkpointModelVersionId": 275167,
    "checkpointShowInfo": "Qwen-Image",
    "loraArgs": [{ "modelVersionId": 123456, "scale": 0.6 }]
  },
  "promptArgs": { "prompt": "正向提示词,LoRA触发词", "negativePrompt": "反向提示词" },
  "basicDiffusionArgs": {
    "guidanceScale": 4, "height": 1472, "width": 1104,
    "numInferenceSteps": 30, "sampler": "Euler", "seed": -1,
    "numImagesPerPrompt": 1
  },
  "adetailerArgsMap": {},
  "hiresFixFrontArgs": null,
  "addWaterMark": false,
  "advanced": false
}
```

- LoRA 触发词拼进 `promptArgs.prompt`（页面 `Hm` 函数），`loraArgs` 里只留 `modelVersionId + scale`
- 历史参数还原时，以详情里的 `basicDiffusionArgs` 全量 JSON 为底，只覆盖 UI 暴露字段，
  避免 clipSkip / quality 等未展示字段丢失（正好解决"历史参数加载不全"的痛点）

### 3.5 历史参数加载

页面「加载历史参数」走 `queryImagePredictDetail`，把返回的 `submitPredictTaskRequest`
交给 `setInferenceParams` 事件回填表单，`modelVersionDtoList` 用于补全 LoRA 名称/封面。
本 app 在 `ModelScopeApi.paramsFromDetail()` 里做同样的事。

## 4. 排障

| 症状 | 排查 |
|---|---|
| 提交失败 | 日志搜 `POST /api/v1/muse/predict/task/submit`，看 body 与完整响应 |
| 提示未登录 | 日志搜 Cookie 名单是否含 `m_session_id`；重新登录 |
| 模型列表空 | 看 `model/list` 响应，确认 `pageQuery/syncStatus` 参数齐全 |
| 进度卡住 | 看 `/task/status` 的 `status/progress` |
| 历史参数没带全 | 看 `queryImagePredictDetail` 响应是否含 `submitPredictTaskRequest` |
| 日志导出 | 顶栏 ☰ → 导出 → 系统分享 txt（token 已脱敏） |
