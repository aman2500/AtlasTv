package com.tvapp.domain

enum class SportLeague(val label: String) {
    ALL("All Sports"),
    SOCCER("Soccer"),
    FOOTBALL("NFL"),
    BASKETBALL("NBA"),
    CRICKET("Cricket"),
    COMBAT("UFC / Combat"),
    RACING("F1 / Racing"),
    OTHER("More Sports")
}

/**
 * Classifies IPTV channels and categories into the dedicated Sports Hub and
 * detects the active league (prioritizing live EPG title so e.g. ESPN airing
 * "NBA Countdown" lands accurately under NBA).
 */
object SportsMatcher {

    private val sportsKeywords = listOf(
        "sport", "espn", "fox sports", "fs1", "fs2", "tnt sports", "sky sports",
        "bein", "dazn", "nfl", "redzone", "nba", "mlb", "nhl", "ufc", "ppv",
        "boxing", "mma", "f1", "formula", "premier league", "champions league",
        "la liga", "serie a", "bundesliga", "soccer", "football", "cricket",
        "willow", "willow extra", "willow canada", "willow sports",
        "star 4k", "star sports", "sony six", "sony sports", "ten sports", "sony ten",
        "rush sports", "flow sports", "fox cricket", "astro cricket",
        "golf", "tennis", "tsn", "sportsnet", "eurosport", "cbs sports", "nbc sports",
        "ncaa", "wwe", "aew", "motogp", "nascar"
    )

    private val soccerKeywords = listOf(
        "soccer", "premier league", "champions league", "uefa", "la liga",
        "serie a", "bundesliga", "mls", "bein", "fifa", "arsenal", "liverpool",
        "real madrid", "barcelona", "manchester", "chelsea", "goal", "epl"
    )
    private val footballKeywords = listOf(
        "nfl", "redzone", "ncaa football", "touchdown", "super bowl", "chiefs",
        "eagles", "cowboys", "bills", "packers", "49ers", "cfb"
    )
    private val basketballKeywords = listOf(
        "nba", "wnba", "hoops", "lakers", "celtics", "warriors", "march madness",
        "ncaa basketball", "euroleague"
    )
    private val cricketKeywords = listOf(
        "cricket", "willow", "willow extra", "willow canada", "willow sports",
        "ipl", "test match", "t20", "odi", "ashes", "star 4k", "star sports",
        "sony six", "sony sports", "ten sports", "sony ten", "rush sports",
        "flow sports", "fox cricket", "astro cricket", "bcci", "icc"
    )
    private val combatKeywords = listOf(
        "ufc", "ppv", "boxing", "mma", "bellator", "pfl", "fight night",
        "wwe", "aew", "main card"
    )
    private val racingKeywords = listOf(
        "f1", "formula 1", "formula one", "grand prix", "gp ", "qualifying",
        "motogp", "nascar", "indycar", "motorsport", "racing"
    )

    fun isSportsCategory(title: String): Boolean {
        val lower = title.lowercase()
        return sportsKeywords.any { lower.contains(it) }
    }

    fun isSportsChannel(
        channelName: String,
        categoryTitle: String = "",
        nowPlaying: String = ""
    ): Boolean {
        if (categoryTitle.isNotBlank() && isSportsCategory(categoryTitle)) return true
        val combined = "$channelName $nowPlaying".lowercase()
        return sportsKeywords.any { combined.contains(it) }
    }

    fun classifyLeague(
        channelName: String,
        categoryTitle: String = "",
        nowPlaying: String = ""
    ): SportLeague {
        // 1. Live EPG title wins so multi-sport networks (ESPN, TNT) reflect what's ON NOW
        if (nowPlaying.isNotBlank()) {
            matchLeague(nowPlaying.lowercase())?.let { return it }
        }
        // 2. Channel name next
        matchLeague(channelName.lowercase())?.let { return it }
        // 3. Category name fallback
        matchLeague(categoryTitle.lowercase())?.let { return it }
        return SportLeague.OTHER
    }

    private fun matchLeague(text: String): SportLeague? = when {
        combatKeywords.any { text.contains(it) } -> SportLeague.COMBAT
        racingKeywords.any { text.contains(it) } -> SportLeague.RACING
        cricketKeywords.any { text.contains(it) } -> SportLeague.CRICKET
        footballKeywords.any { text.contains(it) } -> SportLeague.FOOTBALL
        basketballKeywords.any { text.contains(it) } -> SportLeague.BASKETBALL
        soccerKeywords.any { text.contains(it) } -> SportLeague.SOCCER
        else -> null
    }
}
