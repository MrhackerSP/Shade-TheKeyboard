package com.shade.keyboard

import com.shade.keyboard.engine.CandidateRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateRankerTest {
    @Test
    fun mergeNextWordDeduplicatesAndLimits() {
        assertEquals(
            listOf("hello", "hi"),
            CandidateRanker.mergeNextWord(
                neural = listOf("hello", "hi", "hey"),
                dictionary = listOf("hello", "hola"),
                limit = 2
            )
        )
    }

    @Test
    fun mergeNextWordDeduplicatesIgnoringCaseAndKeepsFirstSpelling() {
        assertEquals(
            listOf("The", "a"),
            CandidateRanker.mergeNextWord(listOf("The"), listOf("the", "a"), 3)
        )
    }

    @Test
    fun mergeNextWordHandlesEmptyBlankAndZeroLimit() {
        assertTrue(CandidateRanker.mergeNextWord(emptyList(), emptyList(), 3).isEmpty())
        assertTrue(CandidateRanker.mergeNextWord(listOf("a"), emptyList(), 0).isEmpty())
        assertEquals(listOf("hi"), CandidateRanker.mergeNextWord(listOf(" ", "hi"), emptyList(), 3))
    }

    @Test
    fun neuralConfidenceOutranksDictionary() {
        val out = CandidateRanker.mergeNextWordScored(
            neural = listOf("x" to 1f),
            dictionary = listOf("y" to 1f),
            limit = 2
        )
        assertEquals(listOf("x", "y"), out)
    }

    @Test
    fun heuristicAgreementOutranksASingleSourceMention() {
        // "b" is proposed by three heuristic tables (0.6 each), "a" by one (0.7). With max() the
        // lone stronger entry won; independent agreement is better evidence than one mention.
        val out = CandidateRanker.mergeNextWordScored(
            neural = emptyList(),
            heuristics = listOf("c" to 1f, "a" to 0.7f, "b" to 0.6f, "b" to 0.6f, "b" to 0.6f),
            limit = 3
        )
        assertEquals(listOf("c", "b", "a"), out)
    }

    @Test
    fun neuralProbabilitiesDecideBetweenCloseRanks() {
        // The pipeline now passes real probabilities instead of 1, 1/2, 1/4 by position: a
        // near-tie must stay a near-tie so the dictionary/heuristic evidence can break it.
        val out = CandidateRanker.mergeNextWordScored(
            neural = listOf("x" to 0.101f, "y" to 0.100f),
            dictionary = listOf("y" to 1f),
            limit = 2
        )
        assertEquals("y", out.first())
    }

    @Test
    fun nonFiniteScoresDoNotBreakRanking() {
        val out = CandidateRanker.mergeNextWordScored(
            neural = listOf("x" to Float.NaN, "y" to Float.POSITIVE_INFINITY),
            limit = 3
        )
        assertEquals(setOf("x", "y"), out.toSet())
    }

    @Test
    fun emojiFallbackFillsOnlyFreeSlotsWithoutDuplicates() {
        assertEquals(
            listOf("a", "😀", "😂"),
            CandidateRanker.withEmojiFallback(listOf("a"), listOf("😀", "😂", "a"), 3)
        )
        assertEquals(
            listOf("a", "b", "c"),
            CandidateRanker.withEmojiFallback(listOf("a", "b", "c"), listOf("😀"), 3)
        )
    }

    @Test
    fun rankContextualPrefersHigherNeuralScoreAndKeepsCase() {
        val out = CandidateRanker.rankContextual(
            candidates = listOf("Alpha", "Beta"),
            neuralScores = mapOf("beta" to 1f, "alpha" to 0.1f)
        )
        assertEquals(listOf("Beta", "Alpha"), out)
    }

    @Test
    fun rankContextualEmptyInputGivesEmpty() {
        assertTrue(CandidateRanker.rankContextual(emptyList(), emptyMap()).isEmpty())
    }

    @Test
    fun scoredByPositionGivesMonotonicPositionalPrior() {
        assertEquals(
            listOf("a" to 1f, "b" to 0.5f, "c" to 0.25f),
            CandidateRanker.scoredByPosition(listOf("a", "b", "c"))
        )
    }

    @Test
    fun scoredSourcesTieOnTheirOwnLeadersNotConcatenationOrder() {
        // Each source's leader carries the same normalized confidence; the
        // merge breaks the tie by first-seen order. Under the old positional
        // concatenation the second source's leader could never catch up.
        val merged = CandidateRanker.mergeNextWordScored(
            neural = CandidateRanker.scoredByPosition(listOf("alpha")) +
                CandidateRanker.scoredByPosition(listOf("beta")),
            limit = 3
        )
        assertEquals(listOf("alpha", "beta"), merged)
    }
}
