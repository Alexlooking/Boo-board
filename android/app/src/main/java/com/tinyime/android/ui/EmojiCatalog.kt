package com.tinyime.android.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap

data class EmojiEntry(val emoji: String, val variants: List<String> = emptyList())
data class EmojiGroup(val id: String, val title: String, val icon: String, val entries: List<EmojiEntry>)

/**
 * Loads the complete Unicode Emoji 16.0 catalog (with skin-tone variants) from assets,
 * safely filters unsupported OEM glyphs, and persists recently used emojis.
 */
class EmojiCatalog(private val prefs: SharedPreferences) {

    private data class GroupMeta(val id: String, val title: String, val icon: String)

    companion object {
        private val GROUP_METAS = listOf(
            GroupMeta("smileys", "表情与情感", "😀"),
            GroupMeta("people", "人物与手势", "👋"),
            GroupMeta("animals", "动物与自然", "🐻"),
            GroupMeta("food", "食物与饮品", "🍔"),
            GroupMeta("travel", "旅行与地点", "🚗"),
            GroupMeta("activities", "活动与运动", "⚽"),
            GroupMeta("objects", "物品", "💡"),
            GroupMeta("symbols", "符号", "❤️"),
            GroupMeta("flags", "旗帜", "🏳️")
        )
        private val DEFAULT_RECENT = listOf(
            "😂", "❤️", "😭", "👍", "🙏", "😊", "🔥", "✨",
            "🤣", "🥰", "😍", "🎉", "🥺", "😅", "👀", "💯"
        )

        @Volatile
        private var cachedGroups: List<EmojiGroup>? = null
        private val variantMap = ConcurrentHashMap<String, List<String>>()

        fun loadUnicodeGroups(context: Context): List<EmojiGroup> {
            cachedGroups?.let { return it }
            synchronized(this) {
                cachedGroups?.let { return it }
                val loaded = parseAssetOrFallback(context)
                cachedGroups = loaded
                return loaded
            }
        }

        private fun parseAssetOrFallback(context: Context): List<EmojiGroup> {
            val rawByGroup = LinkedHashMap<String, MutableList<EmojiEntry>>(10)
            GROUP_METAS.forEach { rawByGroup[it.id] = ArrayList() }

            val ok = runCatching {
                context.assets.open("emoji/unicode_emoji.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        val parts = line.split('\t')
                        if (parts.size < 2) continue
                        val gid = parts[0]
                        val base = parts[1]
                        val vars = if (parts.size >= 3 && parts[2].isNotBlank()) parts[2].split(' ') else emptyList()
                        rawByGroup[gid]?.add(EmojiEntry(base, vars))
                        if (vars.isNotEmpty()) variantMap[base] = vars
                    }
                }
            }.isSuccess

            val totalRaw = rawByGroup.values.sumOf { it.size }
            if (!ok || totalRaw == 0) return fallbackGroups()

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT
                textSize = 32f
            }
            val refW = paint.measureText("😀").coerceAtLeast(16f)
            val filteredByGroup = LinkedHashMap<String, List<EmojiEntry>>(10)
            var totalKept = 0
            for (meta in GROUP_METAS) {
                val kept = rawByGroup[meta.id].orEmpty().mapNotNull { entry ->
                    if (!safeCanRender(paint, refW, entry.emoji)) null
                    else EmojiEntry(entry.emoji, entry.variants.filter { safeCanRender(paint, refW, it) })
                }
                totalKept += kept.size
                filteredByGroup[meta.id] = kept
            }
            // Safety valve: if an OEM system font returns false negatives for >50% emojis, keep raw list.
            val useFiltered = totalKept >= totalRaw / 2
            return GROUP_METAS.map { meta ->
                val list = if (useFiltered) filteredByGroup[meta.id].orEmpty() else rawByGroup[meta.id].orEmpty()
                EmojiGroup(meta.id, meta.title, meta.icon, list)
            }
        }

        private fun safeCanRender(paint: Paint, refW: Float, emoji: String): Boolean {
            if (paint.hasGlyph(emoji)) return true
            val isKeycap = emoji.indexOf('\u20E3') >= 0
            if (isKeycap || isFlagPair(emoji)) {
                val w = paint.measureText(emoji)
                return w > 0f && w <= refW * 1.48f
            }
            return false
        }

        private fun isFlagPair(s: String): Boolean {
            if (Character.codePointCount(s, 0, s.length) != 2) return false
            val cp1 = Character.codePointAt(s, 0)
            val cp2 = Character.codePointAt(s, Character.charCount(cp1))
            return cp1 in 0x1F1E6..0x1F1FF && cp2 in 0x1F1E6..0x1F1FF
        }

        private fun fallbackGroups(): List<EmojiGroup> {
            val base = DEFAULT_RECENT.map { EmojiEntry(it) }
            return GROUP_METAS.map { EmojiGroup(it.id, it.title, it.icon, base) }
        }
    }

    val recentMetaTitle = "最近使用"
    val recentMetaIcon = "🕒"

    fun buildAllGroups(context: Context): List<EmojiGroup> {
        val unicode = loadUnicodeGroups(context)
        return listOf(EmojiGroup("recent", recentMetaTitle, recentMetaIcon, recentEntries())) + unicode
    }

    fun recentEntries(): List<EmojiEntry> {
        val raw = prefs.getString("recent_emojis", "").orEmpty()
        val saved = raw.split(',').filter { it.isNotBlank() }
        val list = if (saved.isNotEmpty()) saved else DEFAULT_RECENT
        return list.map { EmojiEntry(it, variantMap[it].orEmpty()) }
    }

    fun recordUse(emoji: String) {
        val cur = prefs.getString("recent_emojis", "").orEmpty()
            .split(',').filter { it.isNotBlank() && it != emoji }
        val base = if (cur.isEmpty() && !prefs.contains("recent_emojis")) DEFAULT_RECENT.filter { it != emoji } else cur
        val updated = (listOf(emoji) + base).take(36)
        prefs.edit().putString("recent_emojis", updated.joinToString(",")).apply()
    }
}
