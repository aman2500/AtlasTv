package com.tvapp.domain

data class SemanticQueryPlan(
    val rawQuery: String,
    val isSemantic: Boolean,
    val movieGenreIds: List<Int> = emptyList(),
    val tvGenreIds: List<Int> = emptyList(),
    val genreLabels: Set<String> = emptySet(),
    val tmdbKeywordQueries: List<String> = emptyList(),
    val topicTerms: Set<String> = emptySet(),
    val liveChannelHints: Set<String> = emptySet(),
    val originalLanguage: String? = null,
    val yearGte: Int? = null,
    val yearLte: Int? = null,
    val summaryLabel: String = ""
) {
    val allLocalTerms: Set<String>
        get() = (genreLabels.map { it.lowercase() } + topicTerms + liveChannelHints).toSet()
}

/**
 * Lightweight, zero-latency semantic intent & taxonomy planner for natural-language TV queries
 * (e.g. "animal documentaries", "90s action movies", "funny family shows", "space docuseries",
 * "true crime", "bollywood comedy").
 *
 * Powers both:
 *  - Tier 1 instant local search across descriptions, TMDB genres/keywords, categories, and Live TV channels
 *  - Tier 2 TMDB `/3/search/keyword` + `/3/discover/{movie|tv}` cross-matched live against the IPTV portal
 */
object SemanticSearchPlanner {

    private data class GenreSpec(
        val triggers: Set<String>,
        val label: String,
        val movieId: Int?,
        val tvId: Int?,
        val liveHints: Set<String> = emptySet()
    )

    private data class TopicSpec(
        val triggers: Set<String>,
        val label: String,
        val tmdbKeywords: List<String>,
        val expandedTerms: Set<String>,
        val liveHints: Set<String> = emptySet(),
        val impliedMovieGenreId: Int? = null,
        val impliedTvGenreId: Int? = null
    )

    private val genreSpecs = listOf(
        GenreSpec(
            triggers = setOf("documentary", "documentaries", "docuseries", "docu", "docs"),
            label = "Documentary",
            movieId = 99,
            tvId = 99,
            liveHints = setOf("documentary", "docu", "discovery", "national geographic", "nat geo", "bbc earth", "smithsonian", "history", "science", "curiosity")
        ),
        GenreSpec(
            triggers = setOf("comedy", "comedies", "funny", "hilarious", "sitcom", "sitcoms", "standup", "stand-up"),
            label = "Comedy",
            movieId = 35,
            tvId = 35,
            liveHints = setOf("comedy", "comedy central", "tbs", "trutv")
        ),
        GenreSpec(
            triggers = setOf("action", "superhero", "martial arts", "kung fu"),
            label = "Action",
            movieId = 28,
            tvId = 10759,
            liveHints = setOf("action")
        ),
        GenreSpec(
            triggers = setOf("adventure", "adventures"),
            label = "Adventure",
            movieId = 12,
            tvId = 10759
        ),
        GenreSpec(
            triggers = setOf("scifi", "sci-fi", "science fiction", "cyberpunk"),
            label = "Sci-Fi",
            movieId = 878,
            tvId = 10765,
            liveHints = setOf("syfy", "sci-fi", "science")
        ),
        GenreSpec(
            triggers = setOf("fantasy", "magic", "wizard", "dragon"),
            label = "Fantasy",
            movieId = 14,
            tvId = 10765
        ),
        GenreSpec(
            triggers = setOf("horror", "scary", "spooky", "slasher", "zombie", "zombies", "ghost", "paranormal"),
            label = "Horror",
            movieId = 27,
            tvId = 9648,
            liveHints = setOf("horror", "shudder", "chiller", "syfy")
        ),
        GenreSpec(
            triggers = setOf("thriller", "thrillers", "suspense", "psychological"),
            label = "Thriller",
            movieId = 53,
            tvId = 9648
        ),
        GenreSpec(
            triggers = setOf("crime", "detective", "police", "mafia", "gangster", "heist"),
            label = "Crime",
            movieId = 80,
            tvId = 80,
            liveHints = setOf("crime", "investigation discovery", "id", "oxygen", "a&e", "law")
        ),
        GenreSpec(
            triggers = setOf("mystery", "mysteries", "whodunit"),
            label = "Mystery",
            movieId = 9648,
            tvId = 9648
        ),
        GenreSpec(
            triggers = setOf("drama", "dramas"),
            label = "Drama",
            movieId = 18,
            tvId = 18
        ),
        GenreSpec(
            triggers = setOf("romance", "romantic", "romcom", "rom-com", "love story"),
            label = "Romance",
            movieId = 10749,
            tvId = 10749,
            liveHints = setOf("hallmark", "romance", "lifetime")
        ),
        GenreSpec(
            triggers = setOf("kids", "children", "family", "cartoon", "cartoons", "animated", "animation", "pixar"),
            label = "Family & Kids",
            movieId = 16,
            tvId = 10762,
            liveHints = setOf("kids", "disney", "nickelodeon", "nick", "cartoon", "boomerang", "pbs kids", "baby")
        ),
        GenreSpec(
            triggers = setOf("anime", "manga"),
            label = "Anime",
            movieId = 16,
            tvId = 16,
            liveHints = setOf("anime", "crunchyroll", "toonami")
        ),
        GenreSpec(
            triggers = setOf("history", "historical", "ww2", "wwii", "ancient", "civilization"),
            label = "History",
            movieId = 36,
            tvId = 99,
            liveHints = setOf("history", "smithsonian", "american heroes", "military")
        ),
        GenreSpec(
            triggers = setOf("war", "military", "battle"),
            label = "War",
            movieId = 10752,
            tvId = 10768
        ),
        GenreSpec(
            triggers = setOf("reality", "reality tv", "dating show", "competition"),
            label = "Reality",
            movieId = null,
            tvId = 10764,
            liveHints = setOf("tlc", "bravo", "mtv", "vh1", "hgtv", "e!")
        ),
        GenreSpec(
            triggers = setOf("western", "westerns", "cowboy", "cowboys"),
            label = "Western",
            movieId = 37,
            tvId = 37,
            liveHints = setOf("western", "grit", "insp")
        ),
        GenreSpec(
            triggers = setOf("music", "musical", "concert", "concerts"),
            label = "Music",
            movieId = 10402,
            tvId = 10402,
            liveHints = setOf("mtv", "music", "vh1", "cmt", "bet")
        )
    )

    private val topicSpecs = listOf(
        TopicSpec(
            triggers = setOf("animal", "animals", "wildlife", "nature", "safari", "zoo", "bird", "birds", "lion", "lions", "tiger", "tigers", "elephant", "elephants", "ocean", "oceans", "marine", "whale", "whales", "shark", "sharks", "dinosaur", "dinosaurs", "dog", "dogs", "cat", "cats", "pet", "pets", "jungle", "forest", "planet"),
            label = "Animal & Wildlife",
            tmdbKeywords = listOf("wildlife", "nature", "animal"),
            expandedTerms = setOf("animal", "animals", "wildlife", "nature", "wild", "planet earth", "our planet", "safari", "ocean", "sea", "marine", "mammal", "predator", "lion", "tiger", "elephant", "whale", "shark", "penguin", "bird", "forest", "jungle", "ecosystem", "species", "habitat", "earth", "creature", "zoo", "dinosaur"),
            liveHints = setOf("animal planet", "nat geo wild", "national geographic", "bbc earth", "love nature", "wild", "discovery", "nature", "smithsonian", "earth")
        ),
        TopicSpec(
            triggers = setOf("space", "cosmos", "universe", "astronomy", "nasa", "planets", "galaxy", "astronaut", "mars", "moon", "alien", "aliens"),
            label = "Space & Cosmos",
            tmdbKeywords = listOf("space", "astronomy", "universe"),
            expandedTerms = setOf("space", "cosmos", "universe", "astronomy", "nasa", "planet", "galaxy", "solar system", "astronaut", "mars", "moon", "star", "black hole", "rocket"),
            liveHints = setOf("science", "nasa", "discovery", "national geographic", "curiosity")
        ),
        TopicSpec(
            triggers = setOf("cooking", "cook", "food", "chef", "culinary", "baking", "bake", "recipe", "restaurant", "kitchen"),
            label = "Food & Cooking",
            tmdbKeywords = listOf("cooking", "chef", "food"),
            expandedTerms = setOf("cooking", "chef", "food", "culinary", "kitchen", "baking", "bake", "restaurant", "cuisine", "taste", "recipe", "bbq"),
            liveHints = setOf("food network", "cooking", "tastemade", "hgtv", "tlc")
        ),
        TopicSpec(
            triggers = setOf("true crime", "murder", "killer", "serial killer", "fbi", "forensic", "cold case", "investigation"),
            label = "True Crime",
            tmdbKeywords = listOf("true crime", "serial killer", "murder"),
            expandedTerms = setOf("crime", "murder", "killer", "detective", "investigation", "forensic", "fbi", "prison", "trial", "mystery", "homicide", "cold case"),
            liveHints = setOf("investigation discovery", "crime", "oxygen", "a&e", "hlN", "court tv"),
            impliedMovieGenreId = 99,
            impliedTvGenreId = 99
        ),
        TopicSpec(
            triggers = setOf("car", "cars", "racing", "motorsport", "f1", "formula 1", "nascar", "supercar", "automotive", "mechanic"),
            label = "Cars & Racing",
            tmdbKeywords = listOf("car racing", "automobile", "motorsport"),
            expandedTerms = setOf("car", "cars", "racing", "race", "formula", "f1", "nascar", "motor", "auto", "automotive", "top gear", "grand tour", "driver", "rally"),
            liveHints = setOf("motor", "motortrend", "f1", "racing", "mavtv", "speed", "espn")
        ),
        TopicSpec(
            triggers = setOf("travel", "world", "explore", "expedition", "adventure", "backpack", "culture"),
            label = "Travel & Exploration",
            tmdbKeywords = listOf("travel", "expedition", "exploration"),
            expandedTerms = setOf("travel", "world", "journey", "expedition", "explore", "culture", "country", "destination", "island", "mountain"),
            liveHints = setOf("travel", "national geographic", "discovery", "bbc", "smithsonian")
        ),
        TopicSpec(
            triggers = setOf("science", "physics", "biology", "tech", "technology", "ai", "robot", "engineering", "how it's made"),
            label = "Science & Tech",
            tmdbKeywords = listOf("science", "technology", "engineering"),
            expandedTerms = setOf("science", "scientific", "physics", "biology", "technology", "engineering", "experiment", "invention", "quantum", "earth", "climate"),
            liveHints = setOf("science", "discovery", "national geographic", "curiosity", "smithsonian")
        ),
        TopicSpec(
            triggers = setOf("sports", "sport", "football", "basketball", "soccer", "cricket", "baseball", "boxing", "mma", "ufc", "tennis", "golf", "olympics"),
            label = "Sports",
            tmdbKeywords = listOf("sports", "athlete"),
            expandedTerms = setOf("sport", "sports", "football", "nfl", "basketball", "nba", "soccer", "cricket", "baseball", "mlb", "boxing", "mma", "ufc", "tennis", "golf", "championship", "athlete", "coach"),
            liveHints = setOf("espn", "fox sports", "tnt", "nfl", "nba", "willow", "sky sports", "bein", "tsn", "sportsnet", "golf", "tennis")
        )
    )

    private val languageTriggers = mapOf(
        "hindi" to "hi",
        "bollywood" to "hi",
        "indian" to "hi",
        "punjabi" to "pa",
        "tamil" to "ta",
        "telugu" to "te",
        "korean" to "ko",
        "kdrama" to "ko",
        "k-drama" to "ko",
        "japanese" to "ja",
        "anime" to "ja",
        "spanish" to "es",
        "french" to "fr",
        "british" to "en",
        "uk" to "en"
    )

    private val fillerStopWords = setOf(
        "a", "an", "the", "of", "about", "with", "for", "on", "in", "to", "and", "or",
        "movie", "movies", "film", "films", "show", "shows", "series", "tv", "channel", "channels",
        "watch", "best", "top", "good", "great", "popular", "find", "me", "some", "like"
    )

    private val decadeRegex = Regex("""\b(19\d0|20\d0|\d0)s\b""")
    private val exactYearRegex = Regex("""\b(19\d{2}|20\d{2})\b""")

    fun plan(rawQuery: String): SemanticQueryPlan {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 3) {
            return SemanticQueryPlan(rawQuery = trimmed, isSemantic = false)
        }
        val lower = trimmed.lowercase()
        val tokens = lower.replace(Regex("[^a-z0-9\\s-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        val movieGenreIds = LinkedHashSet<Int>()
        val tvGenreIds = LinkedHashSet<Int>()
        val genreLabels = LinkedHashSet<String>()
        val tmdbKeywords = LinkedHashSet<String>()
        val topicTerms = LinkedHashSet<String>()
        val liveHints = LinkedHashSet<String>()
        val matchedTriggerTokens = HashSet<String>()
        val summaryParts = LinkedHashSet<String>()

        // 1. Match genres (phrase, exact token, or 1-char typo for words >= 6 chars like "documentaties")
        for (spec in genreSpecs) {
            val matched = spec.triggers.firstOrNull { trig ->
                if (' ' in trig || '-' in trig) lower.contains(trig)
                else tokens.any { tok -> tokenMatchesTrigger(tok, trig) }
            }
            if (matched != null) {
                spec.movieId?.let { movieGenreIds.add(it) }
                spec.tvId?.let { tvGenreIds.add(it) }
                genreLabels.add(spec.label)
                liveHints.addAll(spec.liveHints)
                matchedTriggerTokens.addAll(matched.split(" ", "-"))
                tokens.filter { tok -> spec.triggers.any { tokenMatchesTrigger(tok, it) } }
                    .forEach { matchedTriggerTokens.add(it) }
                summaryParts.add(spec.label)
            }
        }

        // 2. Match rich topic concepts
        for (spec in topicSpecs) {
            val matched = spec.triggers.firstOrNull { trig ->
                if (' ' in trig) lower.contains(trig)
                else tokens.any { tok -> tokenMatchesTrigger(tok, trig) }
            }
            if (matched != null) {
                tmdbKeywords.addAll(spec.tmdbKeywords)
                topicTerms.addAll(spec.expandedTerms)
                liveHints.addAll(spec.liveHints)
                spec.impliedMovieGenreId?.let { if (movieGenreIds.isEmpty()) movieGenreIds.add(it) }
                spec.impliedTvGenreId?.let { if (tvGenreIds.isEmpty()) tvGenreIds.add(it) }
                matchedTriggerTokens.addAll(matched.split(" ", "-"))
                tokens.filter { tok -> spec.triggers.any { tokenMatchesTrigger(tok, it) } }
                    .forEach { matchedTriggerTokens.add(it) }
                summaryParts.add(spec.label)
            }
        }

        // 3. Language / origin intent
        var origLang: String? = null
        for (tok in tokens) {
            val lang = languageTriggers[tok]
            if (lang != null) {
                if (origLang == null) origLang = lang
                matchedTriggerTokens.add(tok)
                if (tok != "uk" && tok != "british") {
                    summaryParts.add(tok.replaceFirstChar { it.uppercase() })
                }
            }
        }

        // 4. Era / decade hints
        var yearGte: Int? = null
        var yearLte: Int? = null
        val decadeMatch = decadeRegex.find(lower)
        if (decadeMatch != null) {
            val num = decadeMatch.groupValues[1].toIntOrNull()
            if (num != null) {
                val start = when {
                    num >= 1900 -> num
                    num >= 30 -> 1900 + num
                    else -> 2000 + num
                }
                yearGte = start
                yearLte = start + 9
                matchedTriggerTokens.add(decadeMatch.value)
                summaryParts.add("${start}s")
            }
        } else {
            val exactYear = exactYearRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()
            if (exactYear != null) {
                yearGte = exactYear
                yearLte = exactYear
                matchedTriggerTokens.add(exactYear.toString())
            } else if ("classic" in tokens || "classics" in tokens || "retro" in tokens) {
                yearLte = 1995
                matchedTriggerTokens.addAll(listOf("classic", "classics", "retro"))
                summaryParts.add("Classics")
            } else if ("new" in tokens || "recent" in tokens || "latest" in tokens) {
                yearGte = 2023
                matchedTriggerTokens.addAll(listOf("new", "recent", "latest"))
                summaryParts.add("Recent")
            }
        }

        // 5. Remaining meaningful content words become additional keyword/topic hints
        //    (e.g. "shark documentaries" -> genre=Documentary + tmdbKeyword="shark")
        val residualTokens = tokens.filter { tok ->
            tok.length >= 3 &&
                tok !in fillerStopWords &&
                tok !in matchedTriggerTokens &&
                tok.all { it.isLetter() }
        }
        val hasStructuredIntent = movieGenreIds.isNotEmpty() ||
            tvGenreIds.isNotEmpty() ||
            topicTerms.isNotEmpty() ||
            origLang != null ||
            yearGte != null ||
            yearLte != null

        if (hasStructuredIntent && residualTokens.isNotEmpty()) {
            residualTokens.take(3).forEach { tok ->
                val singular = singularize(tok)
                tmdbKeywords.add(singular)
                topicTerms.add(tok)
                if (singular != tok) topicTerms.add(singular)
            }
        }

        // Also treat explicit media-type requests like "funny movies" or "wildlife shows" as semantic
        val isSemantic = hasStructuredIntent && (
            movieGenreIds.isNotEmpty() ||
                tvGenreIds.isNotEmpty() ||
                topicTerms.isNotEmpty() ||
                origLang != null
            )

        return SemanticQueryPlan(
            rawQuery = trimmed,
            isSemantic = isSemantic,
            movieGenreIds = movieGenreIds.toList(),
            tvGenreIds = tvGenreIds.toList(),
            genreLabels = genreLabels,
            tmdbKeywordQueries = tmdbKeywords.toList().take(4),
            topicTerms = topicTerms,
            liveChannelHints = liveHints,
            originalLanguage = origLang,
            yearGte = yearGte,
            yearLte = yearLte,
            summaryLabel = summaryParts.take(3).joinToString(" • ")
        )
    }

    private fun tokenMatchesTrigger(token: String, trigger: String): Boolean {
        if (token == trigger) return true
        if (trigger.length < 6 || token.length < 5) return false
        if (kotlin.math.abs(token.length - trigger.length) > 1) return false
        if (token[0] != trigger[0]) return false
        return editDistanceAtMostOne(token, trigger)
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        val lenA = a.length
        val lenB = b.length
        if (kotlin.math.abs(lenA - lenB) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < lenA && j < lenB) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    lenA > lenB -> i++
                    lenB > lenA -> j++
                    else -> { i++; j++ }
                }
            }
        }
        if (i < lenA || j < lenB) edits++
        return edits <= 1
    }

    private fun singularize(word: String): String = when {
        word.endsWith("ies") && word.length > 4 -> word.dropLast(3) + "y"
        word.endsWith("es") && word.length > 4 && !word.endsWith("ses") -> word.dropLast(2)
        word.endsWith("s") && word.length > 3 && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }
}
