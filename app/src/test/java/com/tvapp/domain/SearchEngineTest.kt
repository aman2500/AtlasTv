package com.tvapp.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineTest {

    @Test
    fun testNameNormalizerStripsNoisyTags() {
        assertEquals("ESPN 1", NameNormalizer.clean("US| ESPN 1 FHD [60FPS]"))
        assertEquals("Sky Sports Premier League", NameNormalizer.clean("UK: Sky Sports Premier League FHD"))
        assertEquals("Discovery Channel", NameNormalizer.clean("401 - US| VIP| Discovery Channel 4K HEVC"))
        assertEquals("espn* sports*", NameNormalizer.toFtsPrefixQuery("ESPN, Sports!"))
    }

    @Test
    fun testFuzzyScorerRanksExactPrefixAndHandlesTypos() {
        val exact = FuzzyScorer.score("espn", "ESPN")
        val prefix = FuzzyScorer.score("espn", "ESPN 2 Sports")
        val substr = FuzzyScorer.score("espn", "College ESPN Classic")
        val typo = FuzzyScorer.score("esnp", "ESPN 1")
        val unrelated = FuzzyScorer.score("espn", "Cartoon Network")

        assertTrue("Exact should beat prefix", exact > prefix)
        assertTrue("Prefix should beat substring", prefix > substr)
        assertTrue("Typo 'esnp' should match 'ESPN 1'", typo > 0)
        assertEquals("Unrelated should score 0", 0, unrelated)

        val discoveryTypo = FuzzyScorer.score("discovry", "Discovery Channel")
        assertTrue("Typo 'discovry' should match 'Discovery Channel'", discoveryTypo > 0)
    }

    @Test
    fun testDamerauLevenshteinTransposition() {
        assertEquals(1, FuzzyScorer.damerauLevenshtein("esnp", "espn"))
        assertEquals(1, FuzzyScorer.damerauLevenshtein("discovry", "discovery"))
    }
}
