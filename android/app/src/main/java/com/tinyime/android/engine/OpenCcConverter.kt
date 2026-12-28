package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog
import kotlin.system.measureTimeMillis

/**
 * Thread-safe OpenCC s2tw converter using immutable map swap and forward maximum matching.
 */
class OpenCcConverter {
    @Volatile
    private var map: Map<String, String> = emptyMap()

    @Volatile
    private var maxKeyLen: Int = 1

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var entryCount: Int = 0
        private set

    @Volatile
    var loadError: String = ""
        private set

    fun loadFromAssets(context: Context, assetBase: String = "tinyime/opencc_s2tw.tsv") {
        val localMap = HashMap<String, String>(16384)
        var localMaxLen = 1
        var usedPath = ""
        val result = runCatching {
            val elapsedMs = measureTimeMillis {
                val opened = AssetStreamHelper.openTextAsset(context, assetBase)
                usedPath = opened.path
                opened.reader.use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        val tab = line.indexOf('\t')
                        if (tab > 0 && tab < line.length - 1) {
                            val simp = line.substring(0, tab)
                            val trad = line.substring(tab + 1)
                            localMap[simp] = trad
                            if (simp.length > localMaxLen) localMaxLen = simp.length
                        }
                        line = reader.readLine()
                    }
                }
            }
            elapsedMs
        }

        result.onSuccess { elapsedMs ->
            if (localMap.isNotEmpty()) {
                map = localMap
                maxKeyLen = localMaxLen
                entryCount = localMap.size
                loadError = ""
                isLoaded = true
                TinyLog.i("OpenCC", "Loaded ${localMap.size} rules from $usedPath in ${elapsedMs}ms")
            } else {
                isLoaded = false
                loadError = "OpenCC empty file: $usedPath"
                TinyLog.e("OpenCC", loadError)
            }
        }.onFailure { err ->
            isLoaded = false
            loadError = "OpenCC: ${err.javaClass.simpleName}: ${err.message}"
            TinyLog.e("OpenCC", "Failed loading $assetBase", err)
        }
    }

    fun convert(text: String): String {
        val curMap = map
        if (!isLoaded || text.isEmpty() || curMap.isEmpty()) return text
        val curMax = maxKeyLen
        val sb = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            var matched = false
            val limit = minOf(curMax, n - i)
            for (len in limit downTo 1) {
                val sub = text.substring(i, i + len)
                val repl = curMap[sub]
                if (repl != null) {
                    sb.append(repl)
                    i += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                sb.append(text[i])
                i++
            }
        }
        return sb.toString()
    }
}
