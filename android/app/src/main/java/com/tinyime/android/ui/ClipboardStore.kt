package com.tinyime.android.ui

import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class ClipEntry(val id: Long, val text: String, val pinned: Boolean, val ts: Long)

/**
 * Gboard-style local clipboard store (max 25 unpinned entries + unlimited pinned, skips sensitive clips).
 */
class ClipboardStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "booboard_clipboard.json")
    private val lock = Any()
    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-clip").apply { isDaemon = true }
    }
    private val items = ArrayList<ClipEntry>(32)
    private var nextId = 1L

    init {
        loadFromDisk()
    }

    fun entries(): List<ClipEntry> = synchronized(lock) {
        val pinned = items.filter { it.pinned }.sortedByDescending { it.ts }
        val unpinned = items.filter { !it.pinned }.sortedByDescending { it.ts }
        pinned + unpinned
    }

    fun captureFromManager(cm: ClipboardManager?) {
        val clip = runCatching { cm?.primaryClip }.getOrNull() ?: return
        val desc = clip.description ?: return
        val isSensitive = desc.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        if (isSensitive || clip.itemCount <= 0) return
        val text = runCatching { clip.getItemAt(0).coerceToText(appContext)?.toString() }
            .getOrNull()?.trim().orEmpty()
        if (text.isEmpty() || text.length > 2000) return

        synchronized(lock) {
            val now = System.currentTimeMillis()
            val idx = items.indexOfFirst { it.text == text }
            if (idx >= 0) {
                val existing = items.removeAt(idx)
                items.add(0, existing.copy(ts = now))
            } else {
                items.add(0, ClipEntry(nextId++, text, pinned = false, ts = now))
                trimUnpinnedLocked()
            }
        }
        persistAsync()
    }

    fun togglePin(id: Long) {
        synchronized(lock) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = items[idx]
                items[idx] = cur.copy(pinned = !cur.pinned, ts = System.currentTimeMillis())
                trimUnpinnedLocked()
            }
        }
        persistAsync()
    }

    fun delete(id: Long) {
        synchronized(lock) { items.removeAll { it.id == id } }
        persistAsync()
    }

    fun clearUnpinned() {
        synchronized(lock) { items.removeAll { !it.pinned } }
        persistAsync()
    }

    private fun trimUnpinnedLocked() {
        var unpinnedCount = 0
        val it = items.iterator()
        while (it.hasNext()) {
            if (!it.next().pinned) {
                unpinnedCount++
                if (unpinnedCount > 25) it.remove()
            }
        }
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            if (!file.exists()) return
            runCatching {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                items.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optLong("id", nextId)
                    if (id >= nextId) nextId = id + 1
                    items.add(ClipEntry(id, obj.getString("text"), obj.optBoolean("pinned", false), obj.optLong("ts", 0L)))
                }
            }
        }
    }

    private fun persistAsync() {
        val snap = synchronized(lock) { items.toList() }
        ioExec.execute {
            runCatching {
                val arr = JSONArray()
                for (e in snap) {
                    arr.put(JSONObject().apply {
                        put("id", e.id); put("text", e.text); put("pinned", e.pinned); put("ts", e.ts)
                    })
                }
                file.writeText(arr.toString(), Charsets.UTF_8)
            }
        }
    }
}
