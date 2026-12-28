package com.tinyime.android.engine

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Lightweight OpenCC s2tw converter using forward maximum matching (< 0.2 ms per candidate).
 */
class OpenCcConverter {
    private val map = HashMap<String, String>(16384)
    private var maxKeyLen = 1

    @Volatile
    var isLoaded: Boolean = false
        private set

    fun loadFromAssets(context: Context, assetPath: String = "tinyime/opencc_s2tw.tsv.gz") {
        val loaded = runCatching {
            context.assets.open(assetPath).use { raw ->
                GZIPInputStream(raw).use { gz ->
                    BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
                        var line: String? = reader.readLine()
                        while (line != null) {
                            val tab = line.indexOf('\t')
                            if (tab > 0 && tab < line.length - 1) {
                                val simp = line.substring(0, tab)
                                val trad = line.substring(tab + 1)
                                map[simp] = trad
                                if (simp.length > maxKeyLen) {
                                    maxKeyLen = simp.length
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                }
            }
            map.isNotEmpty()
        }.getOrDefault(false)
        isLoaded = loaded
    }

    fun convert(text: String): String {
        if (!isLoaded || text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            var matched = false
            val maxLen = minOf(maxKeyLen, n - i)
            for (len in maxLen downTo 1) {
                val sub = text.substring(i, i + len)
                val repl = map[sub]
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
