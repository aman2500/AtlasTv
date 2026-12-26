package com.tvapp.domain

import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.MediaItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsAndSearchUxTest {

    @Test
    fun testSportsChannelAndCategoryDetection() {
        assertTrue(SportsMatcher.isSportsCategory("US | Sports HD"))
        assertTrue(SportsMatcher.isSportsChannel("US| ESPN 1 FHD [60FPS]"))
        assertTrue(SportsMatcher.isSportsChannel("INT| Willow Cricket HD"))
        assertTrue(SportsMatcher.isSportsChannel("US| UFC PPV 1 FHD"))
        assertTrue(SportsMatcher.isSportsChannel("US| NFL RedZone FHD"))
        assertTrue(SportsMatcher.isSportsChannel("STAR 4K"))
        assertTrue(SportsMatcher.isSportsChannel("SONY SPORTS TEN 1"))
        assertTrue(SportsMatcher.isSportsChannel("FOX CRICKET"))
        assertTrue(SportsMatcher.isSportsChannel("ASTRO CRICKET"))
        assertFalse(SportsMatcher.isSportsChannel("US| CNN International FHD", "US | News 24/7"))
        assertFalse(SportsMatcher.isSportsChannel("US| HBO East FHD", "Cinema"))
        assertFalse(SportsMatcher.isSportsChannel("US| Cartoon Network HD", "Kids & Family"))
    }

    @Test
    fun testLeagueClassificationPrefersLiveEpg() {
        assertEquals(SportLeague.BASKETBALL, SportsMatcher.classifyLeague("ESPN 1", "Sports", "NBA Countdown"))
        assertEquals(SportLeague.FOOTBALL, SportsMatcher.classifyLeague("ESPN 2", "Sports", "NFL Live"))
        assertEquals(SportLeague.SOCCER, SportsMatcher.classifyLeague("Sky Sports Premier League", "Sports"))
        assertEquals(SportLeague.CRICKET, SportsMatcher.classifyLeague("Willow Cricket", "Cricket"))
        assertEquals(SportLeague.CRICKET, SportsMatcher.classifyLeague("STAR 4K", "SPORTS | CRICKET"))
        assertEquals(SportLeague.CRICKET, SportsMatcher.classifyLeague("SONY SIX", "Cricket"))
        assertEquals(SportLeague.COMBAT, SportsMatcher.classifyLeague("UFC PPV 1", "PPV"))
        assertEquals(SportLeague.RACING, SportsMatcher.classifyLeague("Sky Sports F1 4K", "Sports"))
        assertEquals(SportLeague.OTHER, SportsMatcher.classifyLeague("Fox Sports 1", "Sports", "MLB Primetime"))
    }

    @Test
    fun testAutocompleteSuggestsPrefixesAndDeduplicates() {
        val vocab = listOf(
            "ESPN 1",
            "ESPN 2",
            "espn 1",
            "Sky Sports Premier League",
            "NFL RedZone",
            "Dune: Part Two",
            "Discovery Channel"
        )
        val hits = SearchAutocomplete.suggestCompletions("es", vocab, maxSuggestions = 5)
        assertEquals(listOf("ESPN 1", "ESPN 2"), hits)

        val dHits = SearchAutocomplete.suggestCompletions("d", vocab, maxSuggestions = 5)
        assertTrue(dHits.contains("Dune: Part Two"))
        assertTrue(dHits.contains("Discovery Channel"))

        val typoHits = SearchAutocomplete.suggestCompletions("esnp", vocab, maxSuggestions = 5)
        assertTrue("Typo autocomplete should still surface ESPN", typoHits.any { it.startsWith("ESPN") })
    }

    @Test
    fun testRecencySorterPrioritizesMostRecentlyWatchedThenPinned() {
        val ch1 = ChannelEntity(1, 1, "1", "A", "A", 101, "", "s", "", false)
        val ch2 = ChannelEntity(2, 1, "2", "B", "B", 102, "", "s", "", false)
        val ch3 = ChannelEntity(3, 1, "3", "C", "C", 103, "", "s", "", false)
        val sorted = RecencySorter.sortChannels(
            channels = listOf(ch1, ch2, ch3),
            recentPlayTimestamps = mapOf("3" to 5000L, "1" to 1000L),
            pinnedIds = setOf("2"),
            mode = ChannelSortMode.RECENT
        )
        assertEquals(listOf("3", "1", "2"), sorted.map { it.id })

        val m1 = MediaItemEntity(1, 1, "VOD", "m1", "c", "Ford v Ferrari", "Ford v Ferrari", "", "2019", "8.1", 153, "", "", false, "", 100L)
        val m2 = MediaItemEntity(2, 1, "VOD", "m2", "c", "Barbie", "Barbie", "", "2023", "6.9", 114, "", "", false, "", 200L)
        val sortedMovies = RecencySorter.sortMedia(
            items = listOf(m1, m2),
            recentPlayTimestamps = mapOf("m1" to 9999L),
            pinnedIds = emptySet(),
            mode = MediaSortMode.RECENT
        )
        assertEquals(listOf("m1", "m2"), sortedMovies.map { it.id })
    }

    @Test
    fun testRecencySorterOrdersSportLeaguesAndCategoriesByMostRecent() {
        val sortedLeagues = RecencySorter.sortSportLeagues(
            leagues = listOf(SportLeague.ALL, SportLeague.SOCCER, SportLeague.FOOTBALL, SportLeague.CRICKET, SportLeague.BASKETBALL),
            recentLeagueTimestamps = mapOf(
                SportLeague.CRICKET to 9000L,
                SportLeague.BASKETBALL to 4000L
            ),
            leagueCounts = mapOf(
                SportLeague.SOCCER to 500,
                SportLeague.FOOTBALL to 200,
                SportLeague.CRICKET to 40,
                SportLeague.BASKETBALL to 30
            )
        )
        assertEquals(
            listOf(SportLeague.ALL, SportLeague.CRICKET, SportLeague.BASKETBALL, SportLeague.SOCCER, SportLeague.FOOTBALL),
            sortedLeagues
        )

        val c1 = CategoryEntity(1, "LIVE", "news", "News", "News", sortOrder = 0)
        val c2 = CategoryEntity(1, "LIVE", "sports", "Sports", "Sports", sortOrder = 1)
        val c3 = CategoryEntity(1, "LIVE", "cricket", "Cricket", "Cricket", sortOrder = 2)
        val sortedCats = RecencySorter.sortCategories(
            categories = listOf(c1, c2, c3),
            recentCategoryTimestamps = mapOf("cricket" to 8000L),
            pinnedCategoryIds = setOf("sports")
        )
        assertEquals(listOf("cricket", "sports", "news"), sortedCats.map { it.id })
    }
}
