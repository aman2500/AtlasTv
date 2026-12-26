package com.tvapp.domain

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin fuzzy scorer for fast, typo-tolerant search ranking over IPTV names.
 * Rewards exact matches, prefix matches, word-prefix matches, substring hits, and
 * close Levenshtein similarity (so "esnp" finds "ESPN" and "discovry" finds "Discovery").
 */
object FuzzyScorer {

    /**
     * Returns a relevance score in [0..1000], or 0 when the candidate is not a reasonable match.
     */
    fun score(rawQuery: String, candidateClean: String, candidateRaw: String = candidateClean): Int {
        val q = NameNormalizer.searchKey(rawQuery)
        if (q.isEmpty()) return 0

        val clean = NameNormalizer.searchKey(candidateClean)
        val raw = NameNormalizer.searchKey(candidateRaw)
        if (clean.isEmpty() && raw.isEmpty()) return 0

        // 1. Exact match
        if (clean == q) return 1000
        if (raw == q) return 960

        // 2. Starts with query
        if (clean.startsWith(q)) return 900 - min(80, clean.length - q.length)
        if (raw.startsWith(q)) return 850 - min(80, raw.length - q.length)

        // 3. Word-prefix match (every query token matches the start of some candidate word)
        val qTokens = q.split(' ').filter { it.isNotBlank() }
        val cWords = clean.split(' ').filter { it.isNotBlank() }
        if (qTokens.isNotEmpty() && cWords.isNotEmpty()) {
            val allWordsPrefix = qTokens.all { qt -> cWords.any { cw -> cw.startsWith(qt) } }
            if (allWordsPrefix) return 800 - min(80, max(0, cWords.size - qTokens.size) * 10)
        }

        // 4. Substring match on clean/raw name
        val cleanIdx = clean.indexOf(q)
        if (cleanIdx >= 0) return 720 - min(100, cleanIdx * 4)

        val rawIdx = raw.indexOf(q)
        if (rawIdx >= 0) return 650 - min(100, rawIdx * 4)

        // 5. All tokens appear somewhere inside candidate
        if (qTokens.size > 1 && qTokens.all { clean.contains(it) || raw.contains(it) }) {
            return 600
        }

        // 6. Typo-tolerant similarity (bounded Levenshtein)
        if (q.length >= 3) {
            val bestSim = max(
                bestTokenSimilarity(q, cWords),
                similarity(q, clean.take(q.length + 3))
            )
            // Also check single-query-token transposition/typo against candidate words
            val multiTokenSim = if (qTokens.size > 1) {
                qTokens.map { qt -> bestTokenSimilarity(qt, cWords) }.average()
            } else 0.0

            val effectiveSim = max(bestSim, multiTokenSim)
            val threshold = if (q.length <= 4) 0.50 else 0.62
            if (effectiveSim >= threshold) {
                return (effectiveSim * 520).toInt()
            }
        }

        return 0
    }

    private fun bestTokenSimilarity(queryToken: String, words: List<String>): Double {
        if (words.isEmpty()) return 0.0
        var best = 0.0
        for (w in words) {
            val s = similarity(queryToken, w)
            if (s > best) best = s
            // Prefix comparison for long words (e.g. "discovry" vs "discovery")
            if (w.length > queryToken.length + 1) {
                val ps = similarity(queryToken, w.take(queryToken.length + 1))
                if (ps > best) best = ps
            }
        }
        return best
    }

    /**
     * Normalized Damerau-Levenshtein similarity in [0.0..1.0] (handles single-char transpositions
     * like "esnp" <-> "espn" as distance 1 instead of 2).
     */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val maxLen = max(a.length, b.length)
        if (abs(a.length - b.length) > max(2, maxLen / 2)) return 0.0
        val dist = damerauLevenshtein(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val d = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) d[i][0] = i
        for (j in 0..n) d[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = min(
                    min(d[i - 1][j] + 1, d[i][j - 1] + 1),
                    d[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = min(v, d[i - 2][j - 2] + 1)
                }
                d[i][j] = v
            }
        }
        return d[m][n]
    }
}
