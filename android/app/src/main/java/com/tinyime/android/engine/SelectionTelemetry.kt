package com.tinyime.android.engine

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.pm.PackageInfoCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class PickSource { TOP1, ROW1_VISIBLE, SCROLLED_OR_EXPANDED }

/**
 * Persistent, screen-visibility-accurate selection, rolling-100 stability,
 * and length-bucketed accuracy telemetry (auto-resets per app versionCode).
 */
class SelectionTelemetry(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("booboard_telemetry", Context.MODE_PRIVATE)
    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-telemetry").apply { isDaemon = true }
    }
    private val ringLock = Any()
    private val ring100 = StringBuilder(104)

    val top1Commits = AtomicInteger(0)
    val row1VisibleCommits = AtomicInteger(0)
    val expandedOrScrolledCommits = AtomicInteger(0)
    val segmentedCommits = AtomicInteger(0)
    val assocCommits = AtomicInteger(0)
    val undoBackspaceCount = AtomicInteger(0)
    val nnFlipCount = AtomicInteger(0)

    private val shortRow1 = AtomicInteger(0)
    private val shortTotal = AtomicInteger(0)
    private val midRow1 = AtomicInteger(0)
    private val midTotal = AtomicInteger(0)
    private val longRow1 = AtomicInteger(0)
    private val longTotal = AtomicInteger(0)

    private val currentVerCode: Long = runCatching {
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    }.getOrDefault(0L)

    init {
        val savedVer = prefs.getLong("ver_code", -1L)
        if (savedVer != currentVerCode) {
            prefs.edit().clear().putLong("ver_code", currentVerCode).apply()
        } else {
            top1Commits.set(prefs.getInt("top1", 0))
            row1VisibleCommits.set(prefs.getInt("row1_vis", 0))
            expandedOrScrolledCommits.set(prefs.getInt("exp_scr", 0))
            segmentedCommits.set(prefs.getInt("seg", 0))
            assocCommits.set(prefs.getInt("assoc", 0))
            undoBackspaceCount.set(prefs.getInt("undo", 0))
            nnFlipCount.set(prefs.getInt("nn_flip", 0))
            shortRow1.set(prefs.getInt("s_r1", 0)); shortTotal.set(prefs.getInt("s_tot", 0))
            midRow1.set(prefs.getInt("m_r1", 0)); midTotal.set(prefs.getInt("m_tot", 0))
            longRow1.set(prefs.getInt("l_r1", 0)); longTotal.set(prefs.getInt("l_tot", 0))
            ring100.append(prefs.getString("ring100", "").orEmpty().takeLast(100))
        }
    }

    fun recordSingleCommit(source: PickSource, charLen: Int = 2) {
        when (source) {
            PickSource.TOP1 -> bump("top1", top1Commits)
            PickSource.ROW1_VISIBLE -> bump("row1_vis", row1VisibleCommits)
            PickSource.SCROLLED_OR_EXPANDED -> bump("exp_scr", expandedOrScrolledCommits)
        }
        val row1Hit = source == PickSource.TOP1 || source == PickSource.ROW1_VISIBLE
        recordLengthBucket(charLen, row1Hit)
        appendRing(when (source) { PickSource.TOP1 -> '1'; PickSource.ROW1_VISIBLE -> '2'; PickSource.SCROLLED_OR_EXPANDED -> '0' })
    }

    fun recordSegmentedCommit(charLen: Int = 4) {
        bump("seg", segmentedCommits)
        recordLengthBucket(charLen, row1Hit = false)
        appendRing('0')
    }

    fun recordAssocCommit() = bump("assoc", assocCommits)
    fun recordUndoBackspace() = bump("undo", undoBackspaceCount)
    fun recordNnFlip() = bump("nn_flip", nnFlipCount)

    fun reset() {
        top1Commits.set(0); row1VisibleCommits.set(0); expandedOrScrolledCommits.set(0)
        segmentedCommits.set(0); assocCommits.set(0); undoBackspaceCount.set(0); nnFlipCount.set(0)
        shortRow1.set(0); shortTotal.set(0); midRow1.set(0); midTotal.set(0); longRow1.set(0); longTotal.set(0)
        synchronized(ringLock) { ring100.setLength(0) }
        ioExec.execute { prefs.edit().clear().putLong("ver_code", currentVerCode).apply() }
    }

    fun formatSummary(): String {
        val t1 = top1Commits.get(); val r1v = row1VisibleCommits.get()
        val exp = expandedOrScrolledCommits.get(); val seg = segmentedCommits.get()
        val assoc = assocCommits.get(); val undo = undoBackspaceCount.get(); val flips = nnFlipCount.get()
        val total = t1 + r1v + exp + seg
        if (total == 0 && assoc == 0 && undo == 0 && flips == 0) return "暂无选词样本"
        val denom = total.coerceAtLeast(1)
        val p1 = t1 * 100 / denom
        val pNet1 = (t1 - undo).coerceAtLeast(0) * 100 / denom
        val pRow1Total = (t1 + r1v) * 100 / denom
        val pRow1Rest = r1v * 100 / denom
        val pExp = exp * 100 / denom
        val rSnap = synchronized(ringLock) { ring100.toString() }
        val rText = if (rSnap.isEmpty()) "近100次首排=--" else {
            val rDen = rSnap.length
            val r1 = rSnap.count { it == '1' }
            val r2 = rSnap.count { it == '2' }
            "近100次首排=${(r1 + r2) * 100 / rDen}%(首选=${r1 * 100 / rDen}%)"
        }
        val bLine = "1-3字=${fmtBucket(shortRow1.get(), shortTotal.get())} | 4-5字=${fmtBucket(midRow1.get(), midTotal.get())} | 6+字=${fmtBucket(longRow1.get(), longTotal.get())}"
        return "首选=$p1% (净$pNet1%, $t1/$total) | 首排可见=$pRow1Total% (第2+位=$pRow1Rest%) | $rText | 展开=$pExp% | 拆词=$seg | 联想=$assoc | 回删=$undo | 神经改首=$flips\n长度首排:   $bLine"
    }

    private fun fmtBucket(hit: Int, tot: Int): String = if (tot > 0) "${hit * 100 / tot}%($hit/$tot)" else "--"

    private fun recordLengthBucket(charLen: Int, row1Hit: Boolean) {
        when {
            charLen <= 3 -> {
                bump("s_tot", shortTotal)
                if (row1Hit) bump("s_r1", shortRow1)
            }
            charLen <= 5 -> {
                bump("m_tot", midTotal)
                if (row1Hit) bump("m_r1", midRow1)
            }
            else -> {
                bump("l_tot", longTotal)
                if (row1Hit) bump("l_r1", longRow1)
            }
        }
    }

    private fun appendRing(ch: Char) {
        val snap = synchronized(ringLock) {
            ring100.append(ch)
            if (ring100.length > 100) ring100.delete(0, ring100.length - 100)
            ring100.toString()
        }
        ioExec.execute { prefs.edit().putString("ring100", snap).apply() }
    }

    private fun bump(key: String, counter: AtomicInteger) {
        val next = counter.incrementAndGet()
        ioExec.execute { prefs.edit().putInt(key, next).apply() }
    }
}