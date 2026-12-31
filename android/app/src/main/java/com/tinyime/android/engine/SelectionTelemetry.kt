package com.tinyime.android.engine

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.pm.PackageInfoCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class PickSource { TOP1, ROW1_VISIBLE, SCROLLED_OR_EXPANDED }

/**
 * Persistent, screen-visibility-accurate selection & accuracy telemetry (auto-resets per app versionCode).
 */
class SelectionTelemetry(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("booboard_telemetry", Context.MODE_PRIVATE)
    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-telemetry").apply { isDaemon = true }
    }

    val top1Commits = AtomicInteger(0)
    val row1VisibleCommits = AtomicInteger(0)
    val expandedOrScrolledCommits = AtomicInteger(0)
    val segmentedCommits = AtomicInteger(0)
    val assocCommits = AtomicInteger(0)
    val undoBackspaceCount = AtomicInteger(0)
    val nnFlipCount = AtomicInteger(0)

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
        }
    }

    fun recordSingleCommit(source: PickSource) {
        when (source) {
            PickSource.TOP1 -> bump("top1", top1Commits)
            PickSource.ROW1_VISIBLE -> bump("row1_vis", row1VisibleCommits)
            PickSource.SCROLLED_OR_EXPANDED -> bump("exp_scr", expandedOrScrolledCommits)
        }
    }

    fun recordSegmentedCommit() = bump("seg", segmentedCommits)
    fun recordAssocCommit() = bump("assoc", assocCommits)
    fun recordUndoBackspace() = bump("undo", undoBackspaceCount)
    fun recordNnFlip() = bump("nn_flip", nnFlipCount)

    fun reset() {
        top1Commits.set(0); row1VisibleCommits.set(0); expandedOrScrolledCommits.set(0)
        segmentedCommits.set(0); assocCommits.set(0); undoBackspaceCount.set(0); nnFlipCount.set(0)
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
        val pRow1Total = (t1 + r1v) * 100 / denom
        val pRow1Rest = r1v * 100 / denom
        val pExp = exp * 100 / denom
        val pSeg = seg * 100 / denom
        return "首选=$p1% ($t1/$total) | 首排可见=$pRow1Total% (第2+位=$pRow1Rest%) | 翻页/展开=$pExp% | 分段拆词=$seg($pSeg%) | 联想=$assoc | 2s回删=$undo | 神经改首=$flips"
    }

    private fun bump(key: String, counter: AtomicInteger) {
        val next = counter.incrementAndGet()
        ioExec.execute { prefs.edit().putInt(key, next).apply() }
    }
}
