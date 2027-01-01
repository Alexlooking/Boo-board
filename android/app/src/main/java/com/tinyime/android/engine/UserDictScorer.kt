package com.tinyime.android.engine

import kotlin.math.exp
import kotlin.math.ln

/**
 * Decayed scoring, OOV/manual-hit gating for strong pinning, and calibrated DP priors
 * for local personal dictionary entries.
 */
internal object UserDictScorer {

    fun decayedScore(freq: Int, lastTs: Long, nowMs: Long, scale: Double = 1.2, maxVal: Float = 3.5f): Float {
        val ageDays = ((nowMs - lastTs).coerceAtLeast(0L)) / 86_400_000.0
        return (scale * ln(1.0 + freq) * exp(-0.02 * ageDays)).toFloat().coerceAtMost(maxVal)
    }

    fun scoreBucket(bucket: Map<String, UserWordEntry>?, nowMs: Long): List<Pair<String, Float>> {
        if (bucket.isNullOrEmpty()) return emptyList()
        return bucket.values.map { e -> e.word to decayedScore(e.freq, e.lastTs, nowMs) }
            .sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
    }

    fun pickStrongPin(
        bucket: Map<String, UserWordEntry>?,
        dictHits: List<Pair<String, Float>>?,
        knownMultiWords: Set<String>?,
        nowMs: Long
    ): Pair<String, Float>? {
        if (bucket.isNullOrEmpty()) return null
        val l1Top = dictHits?.firstOrNull()
        val hasStrongL1 = l1Top != null && l1Top.second >= -6.8f
        if (hasStrongL1) return null
        var best: Triple<String, Float, Float>? = null
        for (e in bucket.values) {
            if (e.word.length < 2) continue
            val dictSc = dictHits?.firstOrNull { it.first == e.word }?.second
            val inThisPyDict = dictSc != null
            val isKnownOther = !inThisPyDict && knownMultiWords?.contains(e.word) == true
            if (e.manualHits == 0 && isKnownOther) continue
            val eligible = e.manualHits >= 2 || (e.manualHits == 0 && !inThisPyDict && !isKnownOther && e.freq >= 3)
            if (!eligible) continue
            val sc = decayedScore(if (e.manualHits > 0) e.manualHits + 2 else e.freq, e.lastTs, nowMs)
            val tieSc = dictSc ?: -9.0f
            val better = best == null || sc > best.second + 0.001f ||
                (kotlin.math.abs(sc - best.second) <= 0.001f && (tieSc > best.third + 0.001f ||
                    (kotlin.math.abs(tieSc - best.third) <= 0.001f && e.word < best.first)))
            if (better) best = Triple(e.word, sc, tieSc)
        }
        return best?.let { it.first to it.second }
    }

    fun scoreDpCandidates(
        bucket: Map<String, UserWordEntry>?,
        dictHits: List<Pair<String, Float>>?,
        knownMultiWords: Set<String>?,
        isFullSpan: Boolean = false,
        nowMs: Long
    ): List<Pair<String, Float>> {
        if (bucket.isNullOrEmpty()) return emptyList()
        val l1Top = dictHits?.firstOrNull()
        val out = ArrayList<Pair<String, Float>>(bucket.size)
        for (e in bucket.values) {
            val dictSc = dictHits?.firstOrNull { it.first == e.word }?.second
            if (e.word.length >= 2) {
                if (e.manualHits == 0 && dictSc == null && knownMultiWords?.contains(e.word) == true) continue
                val base = dictSc ?: (-7.2f - 0.3f * e.word.length)
                val scored = if (e.manualHits > 0) {
                    val bon = decayedScore(e.manualHits, e.lastTs, nowMs, scale = 0.55, maxVal = 2.2f)
                    val cap = if (e.manualHits < 3 && l1Top != null && l1Top.first != e.word && l1Top.second >= -6.0f) {
                        l1Top.second - 0.10f
                    } else -3.4f
                    minOf(base + bon, cap)
                } else {
                    val priorBon = (0.28 * ln(1.0 + e.freq)).toFloat().coerceAtMost(0.65f)
                    val capped = if (l1Top != null && l1Top.first != e.word && l1Top.second >= -6.2f) l1Top.second - 0.18f else -3.6f
                    minOf(base + priorBon, capped)
                }
                out.add(e.word to scored)
            } else if (isFullSpan && e.manualHits >= 2) {
                val base = dictSc ?: -9.8f
                val bon = decayedScore(e.manualHits - 1, e.lastTs, nowMs, scale = 0.50, maxVal = 1.6f)
                out.add(e.word to (base + bon).coerceAtMost(-4.2f))
            }
        }
        return out.sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
    }

    fun scoreAbbrBucket(
        bucket: Map<String, UserWordEntry>?,
        knownMultiWords: Set<String>?,
        nowMs: Long
    ): List<Pair<String, Float>> {
        if (bucket.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Pair<String, Float>>(bucket.size)
        for (e in bucket.values) {
            if (e.word.length < 2) continue
            if (e.manualHits == 0 && knownMultiWords?.contains(e.word) == true) continue
            val bon = if (e.manualHits > 0) decayedScore(e.manualHits, e.lastTs, nowMs, scale = 0.55, maxVal = 1.8f)
            else (0.22 * ln(1.0 + e.freq)).toFloat().coerceAtMost(0.50f)
            val sc = (-6.6f - 0.15f * e.word.length + bon).coerceAtMost(-4.6f)
            out.add(e.word to sc)
        }
        return out.sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
    }

    fun scoreBigramBonus(entry: UserBigramEntry?, nowMs: Long): Float {
        if (entry == null || entry.freq < 2) return 0f
        return decayedScore(entry.freq - 1, entry.lastTs, nowMs, scale = 0.50, maxVal = 1.4f)
    }
}
