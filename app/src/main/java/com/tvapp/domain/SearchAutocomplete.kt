package com.tvapp.domain

/**
 * Generates crisp 1-click predictive autocomplete chips from the user's indexed
 * channels, live EPG programs, movies, and series so TV remote users rarely have
 * to type more than 2–3 letters.
 */
object SearchAutocomplete {

    fun suggestCompletions(
        rawQuery: String,
        vocabulary: List<String>,
        maxSuggestions: Int = 6
    ): List<String> {
        val q = NameNormalizer.searchKey(rawQuery)
        if (q.isEmpty()) return emptyList()

        val seen = LinkedHashSet<String>()
        val scored = mutableListOf<Pair<String, Int>>()

        val allowFuzzy = vocabulary.size <= 500
        for (raw in vocabulary) {
            val clean = raw.trim()
            if (clean.isBlank()) continue
            val key = NameNormalizer.searchKey(clean)
            if (key.isBlank() || key == q) continue
            if (!seen.add(key)) continue

            val score = when {
                key.startsWith(q) -> 1000 - clean.length
                key.split(' ').any { it.startsWith(q) } -> 750 - clean.length
                allowFuzzy && FuzzyScorer.score(q, clean) >= 260 -> 500 - clean.length
                else -> 0
            }
            if (score > 0) {
                scored.add(clean to score)
            }
        }

        return scored
            .sortedByDescending { it.second }
            .take(maxSuggestions)
            .map { it.first }
    }
}
