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

    @Test fun thankyou_expandsEvenAsListedWord() {
        // "thankyou" sits in the rare word list but always means "thank you" (SAFE_MULTIWORD).
        assertEquals("thank you", MultiWordCorrector.correct("thankyou", isDictionaryWord = true))
        assertEquals("Thank you", MultiWordCorrector.correct("Thankyou", isDictionaryWord = true))
    }

    @Test fun realWordsAreLeftAlone() {
        // Other real words are not rewritten even when a table entry exists.
        assertNull(MultiWordCorrector.correct("ill", isDictionaryWord = true))
    }
}
