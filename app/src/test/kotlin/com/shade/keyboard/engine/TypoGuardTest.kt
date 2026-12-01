package com.shade.keyboard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypoGuardTest {

    @Test fun adjacentTransposition_isExactlyOneSwap() {
        assertTrue(TypoGuard.isAdjacentTransposition("teh", "the"))
        assertTrue(TypoGuard.isAdjacentTransposition("recieve", "receive"))
        assertTrue(TypoGuard.isAdjacentTransposition("wierd", "weird"))
        assertFalse(TypoGuard.isAdjacentTransposition("the", "the"))
        assertFalse(TypoGuard.isAdjacentTransposition("teh", "thee"))
        assertFalse(TypoGuard.isAdjacentTransposition("abc", "cba"))      // two swaps
        assertFalse(TypoGuard.isAdjacentTransposition("a", "a"))
        assertFalse(TypoGuard.isAdjacentTransposition("ab", "abc"))
    }

    @Test fun inflections_areRecognisedBothWays() {
        assertTrue(TypoGuard.isInflection("walked", "walk"))
        assertTrue(TypoGuard.isInflection("walk", "walked"))
        assertTrue(TypoGuard.isInflection("making", "make"))
        assertTrue(TypoGuard.isInflection("cities", "city"))
        assertTrue(TypoGuard.isInflection("quickly", "quick"))
        assertFalse(TypoGuard.isInflection("teh", "the"))
        assertFalse(TypoGuard.isInflection("recieve", "receive"))
    }

    @Test fun rareRewrite_allowsFrequentTranspositionsOnly() {
        assertTrue(TypoGuard.rareRewriteAllowed("recieve", "receive", 1286))
        assertTrue(TypoGuard.rareRewriteAllowed("freind", "friend", 700))
        // Three-letter words need a very frequent target.
        assertTrue(TypoGuard.rareRewriteAllowed("teh", "the", 0))
        assertFalse(TypoGuard.rareRewriteAllowed("ppo", "pop", 5000))
        // Target too rare, or not a transposition at all.
        assertFalse(TypoGuard.rareRewriteAllowed("recieve", "receive", TypoGuard.RARE_REWRITE_RANK_CAP))
        assertFalse(TypoGuard.rareRewriteAllowed("recieve", "receive", -1))
        assertFalse(TypoGuard.rareRewriteAllowed("recive", "receive", 1286))
        assertFalse(TypoGuard.rareRewriteAllowed("ab", "ba", 1))
    }

    @Test fun editTier_dropsClearlyCostlierCandidates() {
        assertTrue(TypoGuard.withinEditTier(0.7f, 0.7f))
        assertTrue(TypoGuard.withinEditTier(1.2f, 0.7f))
        assertFalse(TypoGuard.withinEditTier(1.6f, 0.7f))   // "wierd" -> "were" loses to "weird"
        assertFalse(TypoGuard.withinEditTier(2.0f, 1.0f))   // "buget" -> "but" loses to "budget"
    }

    @Test fun typoShaped_needsACommonSingleEditTarget() {
        assertTrue(TypoGuard.typoShaped("teh", "the", 0, 0.7f))
        assertTrue(TypoGuard.typoShaped("definately", "definitely", 9000, 0.6f))
        assertFalse(TypoGuard.typoShaped("definately", "definitely", 50_000, 0.6f))   // target too rare
        assertFalse(TypoGuard.typoShaped("walked", "walk", 500, 1.0f))                // inflection
        assertFalse(TypoGuard.typoShaped("abcdef", "abcdxyz", 10, 2.0f))              // too far
        assertEquals(false, TypoGuard.typoShaped("ab", "abc", 1, 1.0f))               // too short
    }
}
