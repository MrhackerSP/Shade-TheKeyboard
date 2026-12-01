package com.shade.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedWordPolicyTest {

    @Test fun oneSightingIsNotKnown_twoAre() {
        // WordDictionary.learn scores a word old * 0.99 + 1.
        val once = 0f * 0.99f + 1f
        val twice = once * 0.99f + 1f
        assertFalse(LearnedWordPolicy.isKnown(once))
        assertTrue(LearnedWordPolicy.isKnown(twice))
    }

    @Test fun missingWordIsNotKnown() {
        assertFalse(LearnedWordPolicy.isKnown(null))
        assertFalse(LearnedWordPolicy.isKnown(0f))
    }

    @Test fun typoShapedWordsNeedAThirdSighting() {
        val once = 1f
        val twice = once * 0.99f + 1f
        val thrice = twice * 0.99f + 1f
        assertTrue(LearnedWordPolicy.isKnown(twice, typoShaped = false))
        assertFalse(LearnedWordPolicy.isKnown(twice, typoShaped = true))
        assertTrue(LearnedWordPolicy.isKnown(thrice, typoShaped = true))
        assertFalse(LearnedWordPolicy.isKnown(null, typoShaped = true))
    }
}
