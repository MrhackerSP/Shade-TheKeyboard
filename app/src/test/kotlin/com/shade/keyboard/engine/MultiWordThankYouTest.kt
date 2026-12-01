package com.shade.keyboard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MultiWordThankYouTest {
    @Test fun thankyou_becomesTwoWords_andKeepsCase() {
        assertEquals("thank you", MultiWordCorrector.correct("thankyou"))
        assertEquals("Thank you", MultiWordCorrector.correct("Thankyou"))
        assertEquals("THANK YOU", MultiWordCorrector.correct("THANKYOU"))
    }

    @Test fun realWordsAreLeftAlone() {
        // A dictionary word is not rewritten unless it is a contraction typo.
        assertNull(MultiWordCorrector.correct("thankyou", isDictionaryWord = true))
    }
}
