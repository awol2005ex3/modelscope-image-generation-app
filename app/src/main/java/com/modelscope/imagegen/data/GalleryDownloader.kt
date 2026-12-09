package com.modelscope.imagegen.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.modelscope.imagegen.log.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/** 下载进度回调：已完成张数、总张数、当前文件名 */
typealias GalleryDownloadProgress = (done: Int, total: Int, fileName: String) -> Unit

/**
 * 图库勾选图片打包下载。
 *
 * 实测（2026-12）：网页「生图历史」里的下载按钮点击后不发任何接口，直接用 queryHistoryList
 * 返回的 image.imageUrl（OSS 原图直链）交给浏览器下载；该直链带浏览器 UA + Referer 即可匿名访问，
 * 无需登录 Cookie（curl 实测 HTTP 200 / image/jpeg）。因此 App 端自己下载原图 + 打成 zip 即可，
 * 不依赖任何服务端接口。
 */
object GalleryDownloader {

    private const val TAG = "Download"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * 把选中的图片原图下载到 [outDir] 并打成 zip，返回 zip 文件。
     * 单张失败不影响整体，成功张数为 0 时抛异常。全程在 IO 线程执行。
     */
    suspend fun downloadAndZip(
        items: List<GalleryItem>,
        outDir: File,
        onProgress: GalleryDownloadProgress? = null
    ): ZipResult = withContext(Dispatchers.IO) {
        if (!outDir.exists()) outDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val zipFile = File(outDir, "modelscope_图库_$stamp.zip")
        var okCount = 0
        var failCount = 0
        val failedNames = ArrayList<String>()

        LogStore.i(TAG, "打包下载开始: 共 ${items.size} 张, 输出=${zipFile.name}")
        ZipOutputStream(FileOutputStream(zipFile)).use { zip ->
            items.forEachIndexed { index, item ->
                coroutineContext.ensureActive()
                val name = displayName(item, index)
                val url = item.url
                if (url.isBlank()) {
                    failCount++
                    failedNames.add(name)
                    LogStore.w(TAG, "跳过无 URL 的图片: $name")
                    onProgress?.invoke(index + 1, items.size, name)
                    return@forEachIndexed
                }
                try {
                    // OSS 原图直链：带浏览器 UA / Referer 即可，无需 Cookie
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", BROWSER_UA)
                        .header("Referer", "https://www.modelscope.cn/")
                        .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                        .build()
                    LogStore.d(TAG, ">>> 下载原图 $name GET $url")
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body
                        LogStore.d(TAG, "<<< 下载原图 $name http=${resp.code} type=${body?.contentType()} len=${body?.contentLength()}")
                        if (!resp.isSuccessful || body == null) {
                            failCount++
                            failedNames.add(name)
                            LogStore.w(TAG, "下载失败 $name: http=${resp.code}")
                        } else {
                            val ext = extOf(url, body.contentType()?.toString())
                            val entryName = "第${String.format(Locale.getDefault(), "%02d", index + 1)}_${safeFileBase(name)}_${item.imageId.ifBlank { index.toString() }}.$ext"
                            zip.putNextEntry(ZipEntry(entryName))
                            body.byteStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                            okCount++
                            LogStore.i(TAG, "已加入压缩包: $entryName")
                        }
                    }
                } catch (t: Throwable) {
                    coroutineContext.ensureActive()
                    failCount++
                    failedNames.add(name)
                    LogStore.w(TAG, "下载异常 $name: ${t.javaClass.simpleName}: ${t.message}")
                }
                onProgress?.invoke(index + 1, items.size, name)
            }
        }

        if (okCount == 0) {
            zipFile.delete()
            throw IllegalStateException("所有图片下载失败，请检查网络或查看日志导出")
        }
        LogStore.i(TAG, "打包完成: ${zipFile.name} 成功=$okCount 失败=$failCount 大小=${zipFile.length()}B")
        ZipResult(zipFile, okCount, failCount, failedNames)
    }

    /** 把 zip 复制到系统「下载」目录（MediaStore，Android 10+ 无需存储权限），失败返回 null */
    fun saveToDownloads(context: Context, zip: File, displayName: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            LogStore.w(TAG, "Android 9 及以下不支持 MediaStore 下载目录，改用系统分享")
            return null
        }
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: run {
                    LogStore.w(TAG, "MediaStore 插入失败，改用系统分享")
                    return null
                }
            context.contentResolver.openOutputStream(uri)?.use { out ->
                zip.inputStream().use { it.copyTo(out) }
            } ?: run {
                LogStore.w(TAG, "MediaStore 打开输出流失败，清理记录并改用系统分享")
                context.contentResolver.delete(uri, null, null)
                return null
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            LogStore.i(TAG, "压缩包已保存到下载目录: $displayName uri=$uri")
            uri
        } catch (t: Throwable) {
            LogStore.w(TAG, "保存到下载目录失败: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** 用系统分享把 zip 交给用户自己保存（文件在 app 缓存目录，需 FileProvider） */
    fun shareZip(context: Context, zip: File) {
        try {
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
            LogStore.i(TAG, "分享压缩包: ${zip.name} uri=$uri")
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                android.content.Intent.createChooser(intent, "保存压缩包到")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            LogStore.w(TAG, "分享压缩包失败: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    data class ZipResult(
        val file: File,
        val successCount: Int,
        val failCount: Int,
        val failedNames: List<String>
    )

    private fun displayName(item: GalleryItem, index: Int): String =
        item.createTime.ifBlank { "历史图片 #${index + 1}" }

    /** 文件名里不允许 / \ : * ? " < > |，时间如 2026-12-09 10:22:11 需要清洗 */
    private fun safeFileBase(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\s]"), "_").take(32).ifBlank { "img" }

    private fun extOf(url: String, contentType: String?): String {
        val fromUrl = url.substringBefore('?').substringAfterLast('.', "")
        if (fromUrl.length in 3..5 && fromUrl.all { it.isLetter() }) return fromUrl.lowercase(Locale.getDefault())
        return if (contentType?.contains("png") == true) "png" else "jpg"
    }
}
