# 魔搭文生图 App

魔搭（ModelScope）「专业生图」的 Android 客户端。网页版在手机上很难用，本项目把它的文生图流程复刻成原生 App：

> 页面地址：<https://www.modelscope.cn/aigc/image-generation?tab=advanced>

## 背景（解决了什么痛点）

1. 网页一次要挂 6 个 LoRA，按钮太小经常误触 → App 里 LoRA 一行一个、权重滑条单独一行
2. 切到别的 App 回来页面自动刷新，参数全丢 → 参数本地持久化，切走回来不丢
3. 网页「加载历史参数」有 bug，部分参数没带全 → 以服务端 `basicDiffusionArgs` 全量为底，只覆盖 UI 暴露的字段
4. 手机模式下界面在 PC 模式上错乱 → 单 Activity + Jetpack Compose 原生实现

## 功能

- **短信登录**：内嵌魔搭登录页，登录态（Cookie）加密保存在本地
- **底模 / LoRA 选择**：模型库搜索（dolphin 主接口 + muse/model/list 降级 + 磁盘缓存兜底）
- **LoRA 管理**：已选 LoRA 平铺展示，中文名 + 封面缩略图 + 权重滑条（单独一行防误触），可增删
- **文生图参数**：提示词、反向提示词、宽高、步数、CFG、种子、采样器、张数
- **提交与轮询**：提交任务后 5s 轮询进度，完成后直接展示结果图
- **参数自动带入**：启动时恢复上次参数；无本地参数时从服务端历史自动还原
- **图库**：历史生成记录，点图片可加载该次的完整参数；右侧删除按钮经二次确认后调用服务端批量删除接口，删完即时从列表移除
- **运行日志**：所有网络请求（URL / body / 响应）落盘，可一键导出分享（token 自动脱敏）

## 技术栈

- Kotlin 1.9.22 + Jetpack Compose（Material3），AGP 8.2.2，compileSdk 34 / minSdk 26
- 单 Activity + `GenerateViewModel`（StateFlow），状态式导航，不引入 Hilt / Navigation / Retrofit
- 网络：OkHttp 直连 + `org.json` 解析，请求统一封装在 `ApiClient`
- 图片加载：Coil（带浏览器 UA / Referer 防盗链）
- 加密存储：EncryptedSharedPreferences（登录 Cookie）

## 构建与运行

```powershell
# 需要 JDK 17+ 与 Android SDK（local.properties 里配置 sdk.dir）
.\gradlew.bat :app:assembleDebug
# 产物：app\build\outputs\apk\debug\app-debug.apk
```

真机安装：

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

> 改动提交 payload 结构后，必须重新构建并真机提交一次验证。

## 使用说明

1. 首次打开点右上角「登录」，在内嵌页面完成短信登录，返回后自动带回登录态
2. 选择底模（不选时会默认取模型列表第一个），按 SD 版本自动套用官方默认参数
3. 「添加 LoRA」搜索并选择，权重按需调整；LoRA 触发词提交时会自动拼进正向提示词
4. 填写提示词 →「生成图片」，进度条实时更新
5. 顶栏相册图标进入图库：点图片/文字加载当时的参数；点右侧红色删除图标 →「删除」确认后从服务端删除该图（不可恢复）；日志图标可导出排障日志

## 项目结构

```
app/src/main/java/com/modelscope/imagegen/
├── MainActivity.kt              # 单 Activity + 状态式导航（Main/Login/Logs/Gallery）
├── data/
│   ├── ApiClient.kt             # OkHttp 封装：域名、Cookie、CSRF、响应包络、日志
│   ├── ModelScopeApi.kt         # 全部业务接口与 payload 构造
│   ├── SessionStore.kt          # 登录 Cookie（EncryptedSharedPreferences）
│   ├── ParamsStore.kt           # 绘图参数持久化
│   ├── ModelCacheStore.kt       # 模型列表磁盘缓存（24 小时）
│   ├── LoraMetaStore.kt         # LoRA 中文名/封面缓存（10 天）
│   ├── Models.kt                # 数据结构（ModelItem / LoraItem / GenerateParams …）
│   └── AppServices.kt           # 全局服务单例
├── vm/GenerateViewModel.kt      # UI 状态、提交、轮询、参数还原、LoRA 元数据补全
├── ui/                          # GenerateScreen / GalleryScreen / LogScreen / LoginScreen
└── log/LogStore.kt              # 日志落盘与导出
```

## 数据与缓存

| 数据 | 存储 | 有效期 |
|---|---|---|
| 登录 Cookie | EncryptedSharedPreferences | 直到退出登录 |
| 上次绘图参数 | SharedPreferences `generate_params` | 长期（每次改动即写入） |
| 模型列表 | SharedPreferences `model_cache` | 24 小时（仅无关键词的完整列表） |
| LoRA 中文名 / 封面 | SharedPreferences `lora_meta` | 10 天（按 org/name，缺封面或缺中文名才请求） |

LoRA 中文名与封面来自公开的模型详情接口 `GET /api/v1/models/{org}/{name}`（`ChineseName` + `MuseInfo.versions[].coverImages`），历史参数还原出来的 LoRA 只有 `modelUrl`，靠这个接口补全。

## 接口参考

接口全部来自网页版 JS 逆向，完整端点清单、请求体结构与踩坑记录见 **[AGENTS.md](AGENTS.md)**，改动接口相关代码前必读。核心端点：

| 功能 | 方法 / 路径 |
|---|---|
| 默认配置 | GET `/api/v1/muse/predict/defaultTemplateV2` |
| 模型列表 | PUT `/api/v1/dolphin/models`（降级 POST `/api/v1/muse/model/list`） |
| 模型详情（中文名/封面） | GET `/api/v1/models/{org}/{name}` |
| 提交生图 | POST `/api/v1/muse/predict/task/submit` |
| 任务状态 | GET `/api/v1/muse/predict/task/status?taskId=xxx` |
| 历史列表 | POST `/api/v1/muse/predict/queryHistoryList` |
| 历史参数详情 | GET `/api/v1/muse/predict/queryImagePredictDetail` |
| 删除历史图 | POST `/api/v1/muse/image/batchDelete`（body `{imageIdList:[...]}`） |

## 排障

- 提交失败 / 未登录 / 模型列表为空 / 进度卡住 / 删除失败 → 见 [AGENTS.md](AGENTS.md) 第 4 节排障表（删除搜日志 `batchDelete` / `删除历史图片`）
- 顶栏日志图标 → 「导出」，生成 txt 通过系统分享导出（token 已脱敏），发给维护者即可定位问题

## 已知限制

- 只实现文生图基础功能，ControlNet / 高清修复 / ADetailer 等高级项未在 UI 暴露（但历史参数里的对应字段会原样带回并提交）
- 模型本身没有中文名时（`ChineseName` 为空），LoRA 名称保持英文
- 历史 LoRA 的 `modelUrl` 为空时无法补全名称与封面
- 图库只支持逐张删除（复用服务端批量删除接口），未做多选批量删除；删除不可恢复
