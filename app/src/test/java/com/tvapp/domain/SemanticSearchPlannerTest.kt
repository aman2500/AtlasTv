package com.tvapp.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticSearchPlannerTest {

    @Test
    fun animalDocumentariesExtractsDocumentaryGenreAndWildlifeConcepts() {
        val plan = SemanticSearchPlanner.plan("animal documentaries")
        assertTrue(plan.isSemantic)
        assertTrue(99 in plan.movieGenreIds)
        assertTrue(99 in plan.tvGenreIds)
        assertTrue("Documentary" in plan.genreLabels)
        assertTrue("wildlife" in plan.tmdbKeywordQueries)
        assertTrue("animal planet" in plan.liveChannelHints)
        assertTrue("nat geo wild" in plan.liveChannelHints)
        assertTrue("wildlife" in plan.topicTerms)
    }

    @Test
    fun decadeAndGenreQueryExtractsYearBoundsAndGenres() {
        val plan = SemanticSearchPlanner.plan("90s action movies")
        assertTrue(plan.isSemantic)
        assertTrue(28 in plan.movieGenreIds)
        assertTrue(10759 in plan.tvGenreIds)
        assertEquals(1990, plan.yearGte)
        assertEquals(1999, plan.yearLte)
    }

    @Test
    fun residualTopicWordFlowsIntoTmdbKeywords() {
        val plan = SemanticSearchPlanner.plan("volcano documentaries")
        assertTrue(plan.isSemantic)
        assertTrue(99 in plan.movieGenreIds)
        assertTrue("volcano" in plan.tmdbKeywordQueries)
        assertTrue("volcano" in plan.topicTerms)
    }

    @Test
    fun bollywoodComedySetsLanguageAndComedyGenre() {
        val plan = SemanticSearchPlanner.plan("bollywood comedy")
        assertTrue(plan.isSemantic)
        assertEquals("hi", plan.originalLanguage)
        assertTrue(35 in plan.movieGenreIds)
    }

    @Test
    fun typoInGenreTriggerStillMatchesSemanticPlan() {
        val plan = SemanticSearchPlanner.plan("documentaties")
        assertTrue(plan.isSemantic)
        assertTrue(99 in plan.movieGenreIds)
        assertTrue(99 in plan.tvGenreIds)
        assertTrue("Documentary" in plan.genreLabels)
    }

    @Test
    fun literalTitleSearchDoesNotTriggerFalseSemanticPlan() {
        val matrix = SemanticSearchPlanner.plan("Matrix")
        assertFalse(matrix.isSemantic)
        val cnn = SemanticSearchPlanner.plan("CNN")
        assertFalse(cnn.isSemantic)
    }
}
