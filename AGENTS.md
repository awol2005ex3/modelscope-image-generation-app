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
站点 2026-12 已重新部署，新 bundle 为 `aigc-CUy04m1j.js`（接口定义）、`index-BUFIszW_.js`（图库/删除调用方），
通过 Chrome DevTools 抓取 `manifest-782e45bf.js` + 逐个 fetch chunk 搜索端点确认；删除接口已真机验证通过。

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
| 模型列表（主） | PUT `/api/v1/dolphin/models` | 见 3.3a | `{Model:{Models:[...], TotalCount}}`（页面「选择模型」弹窗当前实际调用） |
| 模型列表（降级） | POST `/api/v1/muse/model/list` | 见 3.3b | `{records:[ModelRecord], pageNumber, totalRow}` |
| 提交生图 | POST `/api/v1/muse/predict/task/submit` | 见 3.4 | `{taskId}` |
| 任务状态 | GET `/api/v1/muse/predict/task/status?taskId=xxx` | — | `{status, progress:{percent,detail}, predictResult:{images:[{imageUrl}]}}`（页面 5s 轮询） |
| 历史列表 | POST `/api/v1/muse/predict/queryHistoryList` | `{pageNumber, pageSize, predictMode:"PROFESSIONAL"}` | `{records:[{historyId, image:{imageUrl,imageId,width,height,...}}], totalPage}`（url/imageId/width/height 在 `image` 子对象内） |
| 历史参数详情 | GET `/api/v1/muse/predict/queryImagePredictDetail?imageId=xxx`（或 `historyId`） | — | `{submitPredictTaskRequest, submitQuickPredictTaskRequest, imageUrl, modelVersionDtoList}`（实测 dto 是扁平 `{modelUrl, versionId}`，没有名字和封面） |
| 模型详情（中文名/封面） | GET `/api/v1/models/{org}/{name}` | — | `{ChineseName, MuseInfo:{versions:[{id(=modelVersionId), coverImages:[{url}]}]}}`（公开接口，页面模型卡片同源；从 `modelscope://org/name?revision=x` 取 org/name） |
| 批量删除历史图 | POST `/api/v1/muse/image/batchDelete` | `{imageIdList:[28789230,...]}`（单次≤50，需登录） | 内层 `data.isDeleted=true` 即成功（页面同时兼容外层 `Data.data.isDeleted`） |
| 魔粒余额 | GET `/openapi/v1/magicubes/balance` | —（需登录 Cookie） | `{success, request_id, data:{total_balance, available_balance, frozen_amount, is_disabled}}`（见 3.6） |

状态值：`DEFAULT / PENDING / PROCESSING / UNDER_REVIEW / SUCCEED / FAILED / CANCELED`。
`SUCCEED/FAILED/CANCELED` 为终态；成功时 `predictResult.images[].imageUrl` 即结果图。

已选 LoRA 的中文名/封面用「模型详情」接口补（`ModelScopeApi.modelMeta`），结果按 org/name 存
`LoraMetaStore`（SharedPreferences `lora_meta`，**10 天过期**），只在缺封面或名字里没有中文时才发请求。

### 3.3a 模型列表 —— 主接口 dolphin（2026-12 页面实测）

页面「选择模型」弹窗已改用模型库搜索接口（`utils-yef7UyZ6.js` 的 `D` 函数），**不再调 muse/model/list**：

```jsonc
// PUT /api/v1/dolphin/models
{
  "PageSize": 30, "PageNumber": 1, "SortBy": "AigcDefault",
  "Target": "", "IsAigc": true, "Name": "搜索关键词", "IsStar": false,
  "SingleCriterion": [
    { "category": "aigc_type", "DateType": "string", "predicate": "equal", "StringValue": "Checkpoint" },
    { "category": "vision_foundation", "DateType": "string", "predicate": "equal", "StringValue": "all" }
  ],
  "Criterion": []   // SD 版本过滤可选，留空即可
}
```

- `StringValue` 取 `Checkpoint` / `LoRA` / `VAE`
- 响应 `Data.Model.Models[]`，每个模型带 `MuseInfo.versions[]`：
  `{id(=提交用 modelVersionId), modelVersion:{modelUrl, versionName, triggerWords}, coverImages:[{url}], stableDiffusionVersion, stableDiffusionSubVersion}`
  以及模型全名 `MuseInfo.model.modelName`（org/name）
- `triggerWords` 可能是字符串 `"[]"` 或 JSON 数组文本，解析见 `ModelItem.triggerWordsOf()`
- 该接口请求体字段稳定（无易变枚举），作为模型列表的首选路径

**降级链**（`ModelScopeApi.modelList()`）：dolphin 失败 → muse/model/list → 都失败回退本地磁盘缓存
（`ModelCacheStore`，SharedPreferences `model_cache`，24 小时过期，只在无关键词时写入）。
缓存命中时 UI 用 info 提示，不报错。

### 3.3b 模型列表 —— 降级接口 muse/model/list

```jsonc
{
  "modelType": ["Checkpoint"] | ["LoRA"] | ["VAE"],
  "modelName": "搜索关键词",
  "stableDiffusionVersions": ["FLUX_1", "FLUX_2", "SD_XL", ...],
  "stableDiffusionSubVersions": ["FLUX_1", "FLUX_2", "SD_XL", ...],
  "syncStatus": "MUSE_FINISHED",
  "canAccess": false,
  "supportAigcInference": true,
  "pageQuery": { "pageNumber": 1, "pageSize": 30 }
}
```

**`modelType` 必须是数组**：服务端 `ModelListRequest.modelType` 类型为 `List<ModelType>`；传字符串会报
`MismatchedInputException: Cannot deserialize value of type ArrayList<ModelType> from String value`。

**`modelHubType` 不要传**：传空串报 `Cannot coerce empty String ("")`；传 `ALL`/`MY` 报业务错误
40218「模型类型错误」（2026-12 浏览器实测，与 defaultTemplate 枚举记录不符，以实测为准）；省略该字段可通过。

**`stableDiffusionVersions` 必须是枚举数组**：`"all"` 是页面 UI 的「全部版本」选项，发请求前会被替换为
具体枚举值。可取 `GET /api/v1/muse/predict/defaultTemplateV2` 的 `IMAGE.supportSDVersionList[].value`
（28 个，去重）全量传入；直接发 `["all"]` 会报 `Cannot deserialize value of type StableDiffusionVersion from String "all"`。

**场景标志必填**：生图传 `supportAigcInference:true`（训练传 `supportAigcTrain:true`），来自页面 `fe` 函数。
同时 `stableDiffusionSubVersions` 也要带上（与 `stableDiffusionVersions` 同值）。两者缺失会让服务端按错误场景校验，
报业务错误 `[Model Exception] 模型类型错误`（code 40218，注意这不是 JSON 反序列化错误）。

已知服务端 bug：全量版本查询可能撞上 `No enum constant StableDiffusionSubVersion.QWEN_IMAGE_EDIT_2512`
（iBATIS 结果映射错误），这是服务端数据问题，客户端无法修复——所以才需要 dolphin 主接口 + 磁盘缓存兜底。

`records[]` 结构：`{model:{id,modelName,showName,modelType}, modelVersion:{id,modelUrl,name,
stableDiffusionVersion,stableDiffusionSubVersion,triggerWords,firstCoverImage:[{url}]}}`。
**提交用的是 `modelVersion.id`，不是 `model.id`。**

### 3.4 提交生图 payload（核心）

来自页面 `SE` hook 的 `start()` + `Hm()` 触发词处理：

```jsonc
{
  "predictMode": "PROFESSIONAL",
  "predictType": "TXT_2_IMG",          // 顶层这两个必填，缺失报 40100「任务类型不能为空」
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

删除历史图（2026-12 页面 chunk `index-BUFIszW_.js` / `aigc-CUy04m1j.js` 实测）：
页面图库数据来自 `POST /api/v1/muse/image/list`（`Data.data.images.records[].id`，数值型），
批量删除把选中项的 `id` 组成 `imageIdList` 提交，单次最多 50 张，确认文案「删除后不可恢复，请谨慎操作」。
该 `id` 与 `queryHistoryList` 的 `image.imageId` 是同一个数值（实测均为 28789230），
所以本 app 用 `GalleryItem.imageId` 调 `batchDelete`（只删一张也走批量接口），
成功判定 `data.isDeleted=true`；响应包络可能随站点改版变化，日志搜 `batchDelete` 排查。

### 3.6 魔粒余额（2026-12 Chrome DevTools 实测）

页面右上方 Magic Cube 按钮上的数字来自 `aigc-zVfxej0z.js` 的 `C()`：
`GET https://www.modelscope.cn/openapi/v1/magicubes/balance`（baseURL `${c}/openapi`，路径 `/v1/magicubes/balance`）。
注意**不在 `/api/v1/muse` 前缀下**，`ApiClient.fullUrl` 会误拼，调用时必须传完整 URL。

实测响应（登录态 Cookie）：

```jsonc
{
  "success": true,
  "request_id": "...",
  "data": {
    "total_balance": 1304,        // 总额
    "available_balance": 1154,    // 可实际用于生图的额度（UI 显示这个）
    "frozen_amount": 150,         // 冻结中
    "is_disabled": false          // true = 账号违规，不能用魔粒
  }
}
```

响应没有站点常见的 `{Code, Data}` 外层，`ApiClient` 拆包后 `data` 仍在内层，
`ModelScopeApi.magicCubeBalance()` 取 `env.optJSONObject("data")` 解析。
未登录返回 HTTP 401 + `{success:false, code:"InvalidAuthentication"}`，不弹全局错误，只记日志。
其它相关接口（暂未接入）：`/openapi/v1/magicubes/earn/rules`（每日任务）、
`/openapi/v1/magicubes/spend/rates`（按模型/场景的消耗费率）、`/openapi/v1/magicubes/transactions`（流水）。

刷新时机：登录成功、进入生成页、提交生图成功、任务结束后，以及点击余额卡片手动刷新。
魔粒在**提交时**扣减，所以提交后立刻刷一次；任务结束再刷一次兜住延迟到账。

## 4. 排障

| 症状 | 排查 |
|---|---|
| 提交失败 | 日志搜 `POST /api/v1/muse/predict/task/submit`，看 body 与完整响应；40100「任务类型不能为空」= 顶层 `predictMode`/`predictType` 缺失 |
| 提示未登录 | 日志搜 Cookie 名单是否含 `m_session_id`；重新登录 |
| 模型列表空 | 先看 `PUT /api/v1/dolphin/models` 响应（主接口），失败会降级 `model/list`；再失败回退 24h 磁盘缓存并 info 提示。日志搜 `modelList(` |
| 进度卡住 | 看 `/task/status` 的 `status/progress` |
| 历史参数没带全 | 看 `queryImagePredictDetail` 响应是否含 `submitPredictTaskRequest` |
| 删除历史图失败 | 日志搜 `POST /api/v1/muse/image/batchDelete`（body `imageIdList`）与 `删除历史图片`；服务端返回 `data.isDeleted=true` 才视为成功；确认用的是 `image.imageId` 而不是 `historyId` |
| 魔粒余额不显示 | 日志搜 `魔粒余额`；确认请求 URL 是 `/openapi/v1/magicubes/balance`（不是 `/api/v1/muse/...`）；401 = 未登录或 Cookie 失效 |
| 日志导出 | 顶栏 ☰ → 导出 → 系统分享 txt（token 已脱敏） |
