package com.tinyime.android.engine

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.FileNotFoundException
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream

data class OpenedAsset(val path: String, val reader: BufferedReader)

/**
 * Safely opens compressed (.gzbin / .gz) or AAPT-decompressed plain UTF-8 text assets
 * using gzip magic-byte auto-detection and detailed diagnostics on missing files.
 */
object AssetStreamHelper {

    fun listTinyImeAssets(context: Context): List<String> = runCatching {
        context.assets.list("tinyime")?.sorted().orEmpty()
    }.getOrDefault(emptyList())

    fun openTextAsset(context: Context, basePathWithoutGz: String): OpenedAsset {
        val candidates = listOf(
            "$basePathWithoutGz.gzbin",
            "$basePathWithoutGz.gz",
            basePathWithoutGz
        )
        val errors = ArrayList<String>(candidates.size)
        for (path in candidates) {
            try {
                val raw = context.assets.open(path)
                val pb = PushbackInputStream(BufferedInputStream(raw, 32 * 1024), 2)
                val hdr = ByteArray(2)
                val n = pb.read(hdr, 0, 2)
                if (n > 0) pb.unread(hdr, 0, n)
                val isGzip = n == 2 &&
                    (hdr[0].toInt() and 0xFF) == 0x1F &&
                    (hdr[1].toInt() and 0xFF) == 0x8B
                val stream = if (isGzip) GZIPInputStream(pb, 32 * 1024) else pb
                return OpenedAsset(path, BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 32 * 1024))
            } catch (t: Throwable) {
                errors.add("$path -> ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        val actual = listTinyImeAssets(context).joinToString(", ").ifEmpty { "(none)" }
        throw FileNotFoundException(
            "Missing asset for $basePathWithoutGz | tried=${errors.joinToString("; ")} | assets/tinyime=[$actual]"
        )
    }
}
