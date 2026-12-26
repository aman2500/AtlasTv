package com.tvapp.data.tmdb

import com.tvapp.data.local.MediaEnrichmentEntity

enum class StreamingPlatform(
    val label: String,
    val usProviderIds: List<Int> = emptyList(),
    val inProviderIds: List<Int> = emptyList(),
    val networkIds: List<Int> = emptyList(),
    val matchTokens: List<String> = emptyList()
) {
    ALL("All"),
    NETFLIX(
        label = "Netflix",
        usProviderIds = listOf(8),
        inProviderIds = listOf(8),
        networkIds = listOf(213),
        matchTokens = listOf("netflix")
    ),
    HBO_MAX(
        label = "HBO / Max",
        usProviderIds = listOf(1899, 384),
        networkIds = listOf(49),
        matchTokens = listOf("hbo", "max")
    ),
    HULU(
        label = "Hulu",
        usProviderIds = listOf(15),
        networkIds = listOf(453),
        matchTokens = listOf("hulu")
    ),
    PRIME(
        label = "Prime",
        usProviderIds = listOf(9, 119),
        inProviderIds = listOf(119),
        networkIds = listOf(1024),
        matchTokens = listOf("prime video", "amazon prime", "prime")
    ),
    APPLE_TV(
        label = "Apple TV",
        usProviderIds = listOf(350),
        networkIds = listOf(2552),
        matchTokens = listOf("apple tv")
    ),
    DISNEY_PLUS(
        label = "Disney+",
        usProviderIds = listOf(337),
        networkIds = listOf(2739),
        matchTokens = listOf("disney+")
    ),
    PEACOCK(
        label = "Peacock",
        usProviderIds = listOf(386, 387),
        networkIds = listOf(3353),
        matchTokens = listOf("peacock")
    ),
    PARAMOUNT_PLUS(
        label = "Paramount+",
        usProviderIds = listOf(531, 1853),
        networkIds = listOf(4330),
        matchTokens = listOf("paramount+")
    ),
    HOTSTAR_STARPLUS(
        label = "Hotstar / StarPlus",
        inProviderIds = listOf(122, 2336),
        networkIds = listOf(254),
        matchTokens = listOf("jiohotstar", "hotstar", "starplus", "star plus")
    ),
    SONYLIV(
        label = "SonyLIV",
        inProviderIds = listOf(237),
        networkIds = listOf(116),
        matchTokens = listOf("sonyliv", "sony liv", "sony set", "set india")
    ),
    ZEE5(
        label = "ZEE5",
        inProviderIds = listOf(232),
        networkIds = listOf(156),
        matchTokens = listOf("zee5", "zee tv")
    ),
    COLORS(
        label = "Colors",
        inProviderIds = listOf(220),
        networkIds = listOf(248),
        matchTokens = listOf("colors", "jiocinema", "jio cinema")
    );

    val primaryWatchRegion: String
        get() = if (usProviderIds.isNotEmpty()) "US" else "IN"

    val watchProviderIds: List<Int>
        get() = if (usProviderIds.isNotEmpty()) usProviderIds else inProviderIds
}

data class ResolvedPlatforms(
    val primaryPlatform: String,
    val allPlatforms: List<String>,
    val originalNetwork: String
)

object TmdbPlatformNormalizer {
    private val indianNetworks = setOf("StarPlus", "Sony SET", "Zee TV", "Colors", "SAB TV", "Star Bharat", "Colors Rishtey")

    fun normalizeProviderName(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val l = t.lowercase()
        // Ignore third-party add-on/reseller channels (e.g. "Apple TV Amazon Channel",
        // "Max Amazon Channel", "Roku Premium Channel") and "with Ads" duplicates.
        if ("channel" in l || "with ads" in l) return ""
        return when {
            "netflix" in l -> "Netflix"
            "amazon prime" in l || "prime video" in l -> "Prime Video"
            "apple tv" in l -> "Apple TV"
            "disney+ hotstar" in l || "disney plus hotstar" in l || "jiohotstar" in l || "hotstar" in l -> "JioHotstar"
            "disney+" in l || "disney plus" in l -> "Disney+"
            "hbo max" in l || l == "max" || l.startsWith("max ") || l.contains(" max ") -> "Max"
            "hulu" in l -> "Hulu"
            "peacock" in l -> "Peacock"
            "paramount+" in l || "paramount plus" in l -> "Paramount+"
            "sony liv" in l || "sonyliv" in l -> "SonyLIV"
            "zee5" in l || "zee 5" in l -> "ZEE5"
            "jiocinema" in l || "jio cinema" in l -> "JioCinema"
            "colors" in l -> "Colors"
            else -> t
        }
    }

    fun normalizeNetworkName(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val l = t.lowercase()
        return when {
            l == "hbo" || l == "hbo max" -> "HBO"
            "star plus" in l || "starplus" in l -> "StarPlus"
            l == "set" || "sony entertainment" in l || "sony set" in l -> "Sony SET"
            "zee tv" in l -> "Zee TV"
            l == "colors" || "colors tv" in l -> "Colors"
            "netflix" in l -> "Netflix"
            "apple tv" in l -> "Apple TV"
            "prime video" in l || "amazon" in l -> "Prime Video"
            "hulu" in l -> "Hulu"
            "disney+" in l || "disney plus" in l -> "Disney+"
            "peacock" in l -> "Peacock"
            "paramount+" in l || "paramount plus" in l -> "Paramount+"
            else -> t
        }
    }

    /**
     * Resolves platforms with priority:
     *   1. US `flatrate` streaming providers
     *   2. Global original TV `networks`
     *   3. India `IN` `flatrate` fallback (also kept alongside US when the original network is Indian)
     */
    fun resolvePlatforms(
        usFlatrate: List<String>,
        networks: List<String>,
        inFlatrate: List<String>
    ): ResolvedPlatforms {
        val usClean = usFlatrate.map(::normalizeProviderName).filter { it.isNotBlank() }.distinct()
        val netClean = networks.map(::normalizeNetworkName).filter { it.isNotBlank() }.distinct()
        val inClean = inFlatrate.map(::normalizeProviderName).filter { it.isNotBlank() }.distinct()

        val origNet = netClean.firstOrNull().orEmpty()
        val isIndianOrigin = netClean.any { it in indianNetworks }

        val merged = LinkedHashSet<String>()
        if (usClean.isNotEmpty()) {
            merged.addAll(usClean)
            if (isIndianOrigin) {
                merged.addAll(inClean)
            }
        } else if (netClean.isNotEmpty()) {
            merged.addAll(inClean)
        } else {
            merged.addAll(inClean)
        }

        val allPlatforms = merged.toList()
        val primary = when {
            usClean.isNotEmpty() -> usClean.first()
            origNet.isNotBlank() -> origNet
            inClean.isNotEmpty() -> inClean.first()
            else -> ""
        }
        return ResolvedPlatforms(
            primaryPlatform = primary,
            allPlatforms = allPlatforms,
            originalNetwork = origNet
        )
    }

    fun formatBadge(enrichment: MediaEnrichmentEntity?): String {
        if (enrichment == null || enrichment.tmdbId <= 0) return ""
        val net = enrichment.originalNetwork.trim()
        val platforms = enrichment.allPlatformsCsv
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        if (net.isBlank() && platforms.isEmpty()) return enrichment.primaryPlatform
        if (platforms.isEmpty()) return net
        val uniqueSecondary = platforms.filterNot { it.equals(net, ignoreCase = true) }
        val platformText = uniqueSecondary.take(2).joinToString(" / ")

        return when {
            net.isBlank() -> platforms.take(2).joinToString(" / ")
            platformText.isBlank() -> net
            net in indianNetworks || net.equals("HBO", ignoreCase = true) -> "$net • $platformText"
            else -> "$net • ${platforms.first()}"
        }
    }

    fun formatRowBadge(
        enrichment: MediaEnrichmentEntity?,
        selectedPlatform: StreamingPlatform
    ): String {
        if (enrichment == null || enrichment.tmdbId <= 0) return ""
        if (selectedPlatform == StreamingPlatform.ALL) return enrichment.primaryPlatform
        val others = enrichment.allPlatformsCsv
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .filterNot { entry -> matchesToken(selectedPlatform, entry.lowercase()) }
        return if (others.isNotEmpty()) {
            "${selectedPlatform.label} · ${others.first()}"
        } else {
            selectedPlatform.label
        }
    }

    fun matchesFilter(platform: StreamingPlatform, enrichment: MediaEnrichmentEntity?): Boolean {
        if (platform == StreamingPlatform.ALL) return true
        if (enrichment == null || enrichment.tmdbId <= 0) return false
        val haystack = buildString {
            append(enrichment.primaryPlatform)
            append(' ')
            append(enrichment.originalNetwork)
            append(' ')
            append(enrichment.allPlatformsCsv)
        }.lowercase()
        return matchesToken(platform, haystack)
    }

    private fun matchesToken(platform: StreamingPlatform, haystackLower: String): Boolean {
        return platform.matchTokens.any { token ->
            if (token == "max") {
                // Avoid matching "imax" or "cinemax" when filtering HBO / Max
                Regex("\\bmax\\b").containsMatchIn(haystackLower)
            } else {
                haystackLower.contains(token)
            }
        }
    }
}
