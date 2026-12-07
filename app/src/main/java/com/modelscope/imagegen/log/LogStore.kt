package com.modelscope.imagegen.log

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局日志：内存环形缓冲 + 落盘文件，支持导出排查。
 * 所有网络请求/响应、登录、任务状态变化都会写入。
 */
object LogStore {

    data class Entry(val seq: Long, val time: Long, val level: String, val tag: String, val msg: String)

    private const val MAX_ENTRIES = 3000
    private const val MAX_LINE_CHARS = 4000

    private val entries = ArrayDeque<Entry>()
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var seqCounter = 0L

    @Volatile
    private var file: File? = null

    @Volatile
    var listener: ((List<Entry>) -> Unit)? = null

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        if (file != null) return
        synchronized(lock) {
            if (file != null) return
            val dir = File(context.filesDir, "logs").apply { mkdirs() }
            val f = File(dir, "modelscope_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".log")
            file = f
            f.appendText("=== log session start ${Date()} ===\n")
        }
        d("LogStore", "日志初始化: ${file?.absolutePath}")
    }

    fun d(tag: String, msg: String) = log("D", tag, msg, null)
    fun i(tag: String, msg: String) = log("I", tag, msg, null)
    fun w(tag: String, msg: String) = log("W", tag, msg, null)
    fun e(tag: String, msg: String, tr: Throwable? = null) = log("E", tag, msg, tr)

    private fun log(level: String, tag: String, msg: String, tr: Throwable?) {
        var text = msg
        if (tr != null) {
            text += "\n" + (tr.stackTraceToString().lines().take(12).joinToString("\n"))
        }
        if (text.length > MAX_LINE_CHARS) {
            text = text.substring(0, MAX_LINE_CHARS) + "...[truncated ${msg.length - MAX_LINE_CHARS}]"
        }
        val entry = Entry(seqCounter++, System.currentTimeMillis(), level, tag, text)
        synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
            try {
                file?.appendText("${timeFmt.format(Date(entry.time))} [$level] $tag: $text\n")
            } catch (_: Exception) {
                // 落盘失败不影响运行
            }
        }
        android.util.Log.println(
            if (level == "E") android.util.Log.ERROR else if (level == "W") android.util.Log.WARN else android.util.Log.DEBUG,
            "MS/$tag", text
        )
        val l = listener ?: return
        mainHandler.post { l(snapshot()) }
    }

    fun snapshot(): List<Entry> = synchronized(lock) { entries.toList() }

    /** 合并所有会话日志文件用于导出 */
    fun exportAll(context: Context): File? {
        val dir = File(context.filesDir, "logs")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }?.sortedBy { it.name }
            ?: return null
        if (files.isEmpty()) return null
        val outDir = File(context.cacheDir, "log_share").apply { mkdirs() }
        val out = File(outDir, "modelscope_logs_export.txt")
        return try {
            out.writeText(files.joinToString("\n") { "########## ${it.name} ##########\n" + it.readText() })
            d("LogStore", "导出日志: ${out.absolutePath} (${out.length()} bytes, ${files.size} files)")
            out
        } catch (t: Exception) {
            e("LogStore", "导出日志失败", t)
            null
        }
    }
}
