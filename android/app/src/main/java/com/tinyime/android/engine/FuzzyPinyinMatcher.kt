package com.tinyime.android.engine

import android.util.LruCache

/**
 * Syllable-aware fuzzy Pinyin normalizer (zh/z, ch/c, sh/s, an/ang, en/eng, in/ing,
 * optional l/n/f/h/r) and Mandarin initials extractor for 简拼 abbreviations.
 */
object FuzzyPinyinMatcher {

    val VALID_SYLLABLES: Set<String> = (
        "a ai an ang ao " +
            "ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu " +
            "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo " +
            "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo " +
            "e ei en eng er fa fan fang fei fen feng fo fou fu " +
            "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo " +
            "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
            "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun " +
            "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo " +
            "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve " +
            "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu " +
            "na nai nan nang nao ne nei nen neng ni nia nian niang niao nie nin ning niu nong nou nu nuan nun nuo nv nve " +
            "o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu " +
            "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun " +
            "ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo " +
            "sa sai san sang sao se sei sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo " +
            "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
            "wa wai wan wang wei wen weng wo wu " +
            "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun " +
            "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun " +
            "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi cong? zou zu zuan zui zun zuo"
        ).replace("cong?", "zong").split(' ').toHashSet()

    private val FUZZY_EXTRA_SYLLABLES: Set<String> = VALID_SYLLABLES + setOf("din", "tin")
    private val FUZZY_FALLBACK_ENDINGS = Regex("(ang|eng|ing)(?=$|[^aeiou])")
    private val fuzzyKeyCache = LruCache<String, String>(512)
    private val splitCache = LruCache<String, List<String>>(256)

    fun splitSyllables(
        py: String,
        expectedCount: Int = -1,
        vocab: Set<String> = VALID_SYLLABLES
    ): List<String> {
        val n = py.length
        if (n == 0) return emptyList()
        if (expectedCount > 0) {
            if (n < expectedCount || n > expectedCount * 6) return emptyList()
            val prev = Array(expectedCount + 1) { IntArray(n + 1) { -1 } }
            prev[0][0] = 0
            for (k in 0 until expectedCount) {
                for (i in 0 until n) {
                    if (prev[k][i] < 0) continue
                    for (j in minOf(n, i + 6) downTo (i + 1)) {
                        if (prev[k + 1][j] < 0 && vocab.contains(py.substring(i, j))) {
                            prev[k + 1][j] = i
                        }
                    }
                }
            }
            if (prev[expectedCount][n] < 0) return emptyList()
            val out = ArrayList<String>(expectedCount)
            var cur = n
            for (k in expectedCount downTo 1) {
                val p = prev[k][cur]
                out.add(py.substring(p, cur))
                cur = p
            }
            out.reverse()
            return out
        }

        val bestLen = IntArray(n + 1) { Int.MAX_VALUE }
        val parent = IntArray(n + 1) { -1 }
        bestLen[0] = 0
        for (i in 0 until n) {
            if (bestLen[i] == Int.MAX_VALUE) continue
            for (j in minOf(n, i + 6) downTo (i + 1)) {
                if (vocab.contains(py.substring(i, j)) && bestLen[i] + 1 < bestLen[j]) {
                    bestLen[j] = bestLen[i] + 1
                    parent[j] = i
                }
            }
        }
        if (parent[n] < 0) return emptyList()
        val out = ArrayList<String>(bestLen[n])
        var cur = n
        while (cur > 0) {
            val p = parent[cur]
            out.add(py.substring(p, cur))
            cur = p
        }
        out.reverse()
        return out
    }

    fun extractInitials(py: String, wordLen: Int): String? {
        if (wordLen !in 2..6 || py.length < wordLen) return null
        val syls = splitSyllables(py, wordLen)
        if (syls.size != wordLen) return null
        return buildString(wordLen) {
            for (s in syls) append(s[0])
        }
    }

    fun normalizeFuzzyKey(py: String): String {
        val low = py.lowercase()
        if (!low.contains('h') && !low.contains('g') && !low.contains('\'')) return low
        fuzzyKeyCache.get(low)?.let { return it }
        val res = if (low.contains('\'')) {
            low.split('\'').filter { it.isNotEmpty() }.joinToString("") { normalizeFuzzyKey(it) }
        } else {
            val syls = splitBest(low)
            if (syls.isNotEmpty()) {
                buildString(low.length) { for (s in syls) append(normalizeSyllable(s)) }
            } else {
                low.replace("zh", "z").replace("ch", "c").replace("sh", "s")
                    .replace(FUZZY_FALLBACK_ENDINGS) { it.value.dropLast(1) }
            }
        }
        if (low.length <= 32) fuzzyKeyCache.put(low, res)
        return res
    }

    fun splitBest(py: String): List<String> {
        val low = py.lowercase()
        if (low.contains('\'')) {
            val out = ArrayList<String>(6)
            for (seg in low.split('\'')) {
                if (seg.isEmpty()) continue
                val parts = splitBest(seg)
                if (parts.isEmpty()) return emptyList()
                out.addAll(parts)
            }
            return out
        }
        splitCache.get(low)?.let { return it }
        val res = splitSyllables(low, -1, VALID_SYLLABLES).ifEmpty { splitSyllables(low, -1, FUZZY_EXTRA_SYLLABLES) }
        if (low.length <= 32) splitCache.put(low, res)
        return res
    }

    fun minSyllableCount(sub: String): Int =
        if (VALID_SYLLABLES.contains(sub)) 1 else splitBest(sub).size

    fun effectiveSyllableLen(word: String, subPy: String): Int =
        if (word.length >= 2 && word.endsWith("儿") && !subPy.endsWith("er")) word.length - 1 else word.length

    fun zeroInitialSplitPenalty(word: String, subPy: String, isL2: Boolean = false): Float {
        val effLen = effectiveSyllableLen(word, subPy)
        if (effLen <= 1) return 0f
        val minSyl = minSyllableCount(subPy)
        if (minSyl <= 0 || effLen <= minSyl) return 0f
        return if (minSyl == 1) (if (isL2) -4.20f else -3.60f) else -1.80f * (effLen - minSyl)
    }

    fun expandWordLnFhVariants(py: String, maxVariants: Int = 6): List<String> {
        val syls = splitBest(py)
        if (syls.size !in 2..5) return emptyList()
        val out = LinkedHashSet<String>(maxVariants)
        for (idx in syls.indices) {
            val base = syls[idx]
            for (alt in expandLnFhVariants(base)) {
                val cand = buildString(py.length) {
                    for (k in syls.indices) append(if (k == idx) alt else syls[k])
                }
                if (cand != py) {
                    out.add(cand)
                    if (out.size >= maxVariants) return out.toList()
                }
            }
        }
        return out.toList()
    }

    private fun normalizeSyllable(syl: String): String {
        var r = when {
            syl.startsWith("zh") -> "z" + syl.substring(2)
            syl.startsWith("ch") -> "c" + syl.substring(2)
            syl.startsWith("sh") -> "s" + syl.substring(2)
            else -> syl
        }
        if (r.endsWith("ang") || r.endsWith("eng") || r.endsWith("ing")) {
            r = r.dropLast(1)
        }
        return r
    }

    fun expandLnFhVariants(syl: String): List<String> {
        if (syl.length < 2) return emptyList()
        val swaps = when (syl[0]) {
            'l' -> charArrayOf('n', 'r')
            'n' -> charArrayOf('l')
            'f' -> charArrayOf('h')
            'h' -> charArrayOf('f')
            'r' -> charArrayOf('l')
            else -> return emptyList()
        }
        val tail = syl.substring(1)
        val out = ArrayList<String>(2)
        for (alt in swaps) {
            val cand = alt + tail
            if (VALID_SYLLABLES.contains(cand)) out.add(cand)
        }
        return out
    }

    fun formatPinyinWithSpaces(raw: String): String {
        val cleaned = raw.lowercase().filter { it in 'a'..'z' || it == '\'' }
        if (cleaned.isEmpty()) return raw
        if (cleaned.contains('\'')) {
            return cleaned.split('\'').filter { it.isNotEmpty() }.joinToString(" ") { formatPinyinWithSpaces(it) }
        }
        val s = cleaned
        val exact = splitSyllables(s, -1, VALID_SYLLABLES)
            .ifEmpty { splitSyllables(s, -1, FUZZY_EXTRA_SYLLABLES) }
        if (exact.isNotEmpty()) return exact.joinToString(" ")

        val parts = ArrayList<String>(8)
        var i = 0
        while (i < s.length) {
            var matched = ""
            for (j in minOf(s.length, i + 6) downTo (i + 1)) {
                val sub = s.substring(i, j)
                if (VALID_SYLLABLES.contains(sub) || FUZZY_EXTRA_SYLLABLES.contains(sub)) {
                    matched = sub
                    break
                }
            }
            if (matched.isNotEmpty()) {
                parts.add(matched)
                i += matched.length
            } else {
                parts.add(s.substring(i))
                break
            }
        }
        return parts.joinToString(" ")
    }
}
