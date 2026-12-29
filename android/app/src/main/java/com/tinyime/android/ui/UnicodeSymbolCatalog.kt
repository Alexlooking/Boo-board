package com.tinyime.android.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface

data class SymbolGroup(val id: String, val title: String, val symbols: List<String>)

/**
 * Loads categorized Unicode symbols (math, currency, Greek, arrows, punctuation, etc.)
 * from assets, filters unsupported glyphs safely, and persists recent usage.
 */
class UnicodeSymbolCatalog(private val prefs: SharedPreferences) {

    private data class GroupMeta(val id: String, val title: String)

    companion object {
        private const val RECENT_SEP = "\u001F"
        private val GROUP_METAS = listOf(
            GroupMeta("math", "数学"),
            GroupMeta("currency", "货币"),
            GroupMeta("greek", "希腊"),
            GroupMeta("arrows", "箭头"),
            GroupMeta("punct", "标点"),
            GroupMeta("numbers", "序号"),
            GroupMeta("scripts", "上下标"),
            GroupMeta("shapes", "几何"),
            GroupMeta("units", "单位"),
            GroupMeta("phonetic", "音标"),
            GroupMeta("box", "制表")
        )
        private val DEFAULT_RECENT = listOf(
            "°", "±", "×", "÷", "≈", "≠", "≤", "≥", "∞", "√",
            "π", "α", "β", "→", "←", "↑", "↓", "¥", "$", "€",
            "£", "©", "®", "™", "·", "—", "…", "§", "✓", "✗"
        )

        @Volatile
        private var cachedGroups: List<SymbolGroup>? = null

        fun loadSymbolGroups(context: Context): List<SymbolGroup> {
            cachedGroups?.let { return it }
            synchronized(this) {
                cachedGroups?.let { return it }
                val loaded = parseAssetOrFallback(context)
                cachedGroups = loaded
                return loaded
            }
        }

        private fun parseAssetOrFallback(context: Context): List<SymbolGroup> {
            val rawMap = LinkedHashMap<String, List<String>>(12)
            val ok = runCatching {
                context.assets.open("emoji/unicode_symbols.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val gid = line.substring(0, tab)
                        val syms = line.substring(tab + 1).split(' ').filter { it.isNotEmpty() }.distinct()
                        rawMap[gid] = syms
                    }
                }
            }.isSuccess

            val totalRaw = rawMap.values.sumOf { it.size }
            if (!ok || totalRaw == 0) return fallbackGroups()

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT
                textSize = 30f
            }
            val filteredMap = LinkedHashMap<String, List<String>>(12)
            var keptTotal = 0
            for (meta in GROUP_METAS) {
                val kept = rawMap[meta.id].orEmpty().filter { paint.hasGlyph(it) }
                keptTotal += kept.size
                filteredMap[meta.id] = kept
            }
            val useFiltered = keptTotal >= totalRaw / 2
            return GROUP_METAS.map { meta ->
                val list = if (useFiltered) filteredMap[meta.id].orEmpty() else rawMap[meta.id].orEmpty()
                SymbolGroup(meta.id, meta.title, list)
            }.filter { it.symbols.isNotEmpty() }
        }

        private fun fallbackGroups(): List<SymbolGroup> =
            listOf(SymbolGroup("math", "数学", DEFAULT_RECENT))
    }

    fun buildAllGroups(context: Context): List<SymbolGroup> =
        listOf(SymbolGroup("recent", "常用", recentSymbols())) + loadSymbolGroups(context)

    fun recentSymbols(): List<String> {
        val raw = prefs.getString("recent_unicode_symbols", "").orEmpty()
        val saved = if (raw.isEmpty()) emptyList() else raw.split(RECENT_SEP).filter { it.isNotEmpty() }
        return if (saved.isNotEmpty()) saved else DEFAULT_RECENT
    }

    fun recordUse(sym: String) {
        val cur = recentSymbols().filter { it != sym }
        val updated = (listOf(sym) + cur).take(30)
        prefs.edit().putString("recent_unicode_symbols", updated.joinToString(RECENT_SEP)).apply()
    }
}
