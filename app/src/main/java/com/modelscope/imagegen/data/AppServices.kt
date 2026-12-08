package com.modelscope.imagegen.data

import android.annotation.SuppressLint
import android.content.Context
import coil.ImageLoader
import coil.request.ImageRequest
import com.modelscope.imagegen.log.LogStore
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 全局服务入口（避免引入 DI 框架） */
object AppServices {

    @SuppressLint("StaticFieldLeak")
    lateinit var appContext: Context

    lateinit var session: SessionStore
        private set

    lateinit var params: ParamsStore
        private set

    lateinit var modelCache: ModelCacheStore
        private set

    lateinit var loraMeta: LoraMetaStore
        private set

    lateinit var imageLoader: ImageLoader
        private set

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        LogStore.init(appContext)
        session = SessionStore(appContext)
        params = ParamsStore(appContext)
        modelCache = ModelCacheStore(appContext)
        loraMeta = LoraMetaStore(appContext)
        imageLoader = buildImageLoader()
        LogStore.i("App", "服务初始化完成, isLoggedIn=${session.isLoggedIn}")
    }

    /** 图片 CDN 需要带浏览器 UA / Referer，否则可能被防盗链拦截 */
    private fun buildImageLoader(): ImageLoader {
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("User-Agent", BROWSER_UA)
                        .header("Referer", "https://www.modelscope.cn/")
                        .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                        .build()
                )
            }
            .build()
        return ImageLoader.Builder(appContext).okHttpClient(http).build()
    }

    fun imageRequest(data: Any): ImageRequest =
        ImageRequest.Builder(appContext)
            .data(data)
            .listener(onError = { request, result ->
                LogStore.w(
                    "Coil",
                    "图片加载失败: ${request.data} | ${result.throwable.javaClass.simpleName}: ${result.throwable.message}"
                )
            })
            .build()
}
