package com.tinyime.android

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe persistent ring logger & uncaught crash recorder (zero adb required).
 */
object TinyLog {
    private const val MAX_RING_LINES = 250
    private const val MAX_LOG_BYTES = 180L * 1024L
    private const val TRIM_KEEP_BYTES = 90 * 1024
    private const val LOG_FILE = "booboard_debug.log"
    private const val CRASH_FILE = "last_crash.txt"

    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_RING_LINES + 4)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fullTimeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileTimeFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val crashHookInstalled = AtomicBoolean(false)
    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tinyime-log").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        synchronized(lock) {
            if (ring.isEmpty()) {
                val f = File(ctx.filesDir, LOG_FILE)
                if (f.exists()) {
                    runCatching {
                        val tail = f.readLines(Charsets.UTF_8).takeLast(MAX_RING_LINES)
                        ring.addAll(tail)
                    }
                }
            }
        }
        if (crashHookInstalled.compareAndSet(false, true)) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                writeCrashSync(ctx, thread, throwable)
                prev?.uncaughtException(thread, throwable)
            }
        }
    }

    fun i(tag: String, msg: String) = log("I", tag, msg, null)
    fun w(tag: String, msg: String) = log("W", tag, msg, null)
    fun e(tag: String, msg: String, t: Throwable? = null) = log("E", tag, msg, t)

    private fun log(level: String, tag: String, msg: String, t: Throwable?) {
        val line = synchronized(lock) {
            val ts = timeFmt.format(Date())
            val fullMsg = if (t == null) msg else "$msg | ${t.javaClass.simpleName}: ${t.message}"
            val formatted = "$ts [$level/$tag] $fullMsg"
            if (ring.size >= MAX_RING_LINES) ring.removeFirst()
            ring.addLast(formatted)
            formatted
        }
        when (level) {
            "E" -> Log.e("Boo-board/$tag", msg, t)
            "W" -> Log.w("Boo-board/$tag", msg)
            else -> Log.i("Boo-board/$tag", msg)
        }
        val ctx = appContext ?: return
        val extra = if (t != null) "\n" + Log.getStackTraceString(t).trimEnd() else ""
        ioExec.execute {
            runCatching {
                val f = File(ctx.filesDir, LOG_FILE)
                f.appendText(line + extra + "\n", Charsets.UTF_8)
                trimIfNeeded(f)
            }
        }
    }

    private fun writeCrashSync(ctx: Context, thread: Thread, t: Throwable) {
        runCatching {
            val now = synchronized(lock) { fullTimeFmt.format(Date()) }
            val report = buildString {
                appendLine("=== Boo-board Crash ===")
                appendLine("Time: $now")
                appendLine("App: ${getVersionString(ctx)}")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
                appendLine("Thread: ${thread.name}")
                appendLine(Log.getStackTraceString(t))
            }
            File(ctx.filesDir, CRASH_FILE).writeText(report, Charsets.UTF_8)
            val logFile = File(ctx.filesDir, LOG_FILE)
            logFile.appendText(report + "\n", Charsets.UTF_8)
            trimIfNeeded(logFile)
        }
    }

    private fun trimIfNeeded(f: File) {
        if (!f.exists() || f.length() <= MAX_LOG_BYTES) return
        val bytes = f.readBytes()
        if (bytes.size <= TRIM_KEEP_BYTES) return
        val start = bytes.size - TRIM_KEEP_BYTES
        val nl = bytes.indexOfFrom('\n'.code.toByte(), start)
        val cut = if (nl in start until bytes.size - 1) nl + 1 else start
        f.writeBytes(bytes.copyOfRange(cut, bytes.size))
    }

    private fun ByteArray.indexOfFrom(target: Byte, fromIndex: Int): Int {
        for (i in fromIndex until size) if (this[i] == target) return i
        return -1
    }

    fun getVersionString(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = PackageInfoCompat.getLongVersionCode(info)
        "${info.versionName ?: "unknown"} ($code)"
    }.getOrDefault("unknown")

    fun readLastCrash(context: Context): String = runCatching {
        val f = File(context.filesDir, CRASH_FILE)
        if (!f.exists()) "" else f.readText(Charsets.UTF_8).trim()
    }.getOrDefault("")

    fun readRecentLines(context: Context, maxLines: Int = 120): String {
        val fromRing = synchronized(lock) {
            if (ring.isEmpty()) null else ring.toList().takeLast(maxLines).joinToString("\n")
        }
        if (!fromRing.isNullOrEmpty()) return fromRing
        return runCatching {
            val f = File(context.filesDir, LOG_FILE)
            if (!f.exists()) "" else f.readLines(Charsets.UTF_8).takeLast(maxLines).joinToString("\n")
        }.getOrDefault("")
    }

    fun buildFullReport(context: Context, metricsSummary: String): String = buildString {
        appendLine("=== Boo-board Diagnostic Report ===")
        appendLine("App: ${getVersionString(context)}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT}, ABI=${Build.SUPPORTED_ABIS.joinToString(",")})")
        appendLine()
        appendLine("--- Metrics ---")
        appendLine(metricsSummary.trim())
        appendLine()
        val crash = readLastCrash(context)
        if (crash.isNotEmpty()) {
            appendLine("--- Last Crash ---")
            appendLine(crash)
            appendLine()
        }
        appendLine("--- Recent Log (last 120 lines) ---")
        appendLine(readRecentLines(context, 120).ifEmpty { "(empty)" })
    }

    fun suggestedMarkdownFileName(): String = synchronized(lock) {
        "booboard_log_${fileTimeFmt.format(Date())}.md"
    }

    fun buildMarkdownReport(context: Context, metricsSummary: String): String = buildString {
        val now = synchronized(lock) { fullTimeFmt.format(Date()) }
        appendLine("# Boo-board 诊断报告")
        appendLine()
        appendLine("- **生成时间**：`$now`")
        appendLine("- **应用版本**：`${getVersionString(context)}`")
        appendLine("- **设备信息**：`${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT}, ABI=${Build.SUPPORTED_ABIS.joinToString(",")})`")
        appendLine()
        appendLine("## 运行指标")
        appendLine()
        appendLine("```text")
        appendLine(metricsSummary.trim())
        appendLine("```")
        val crash = readLastCrash(context)
        if (crash.isNotEmpty()) {
            appendLine()
            appendLine("## 最近崩溃记录")
            appendLine()
            appendLine("```text")
            appendLine(crash)
            appendLine("```")
        }
        appendLine()
        appendLine("## 最近运行日志（最多 200 行）")
        appendLine()
        appendLine("```text")
        appendLine(readRecentLines(context, 200).ifEmpty { "(empty)" })
        appendLine("```")
    }

    fun writeMarkdownCacheFile(context: Context, markdown: String): File {
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.filter { it.name.startsWith("booboard_log_") && it.name.endsWith(".md") }
            ?.forEach { it.delete() }
        val out = File(dir, suggestedMarkdownFileName())
        out.writeText(markdown, Charsets.UTF_8)
        return out
    }

    fun clearAll(context: Context) {
        synchronized(lock) { ring.clear() }
        runCatching { File(context.filesDir, CRASH_FILE).delete() }
        ioExec.execute {
            runCatching { File(context.filesDir, LOG_FILE).delete() }
        }
        i("Log", "Logs & crash history cleared by user")
    }
}
