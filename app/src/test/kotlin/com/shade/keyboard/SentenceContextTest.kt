package com.shade.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class SentenceContextTest {

    @Test fun unboundedKeepsTheOldBehaviour() {
        assertEquals(listOf("i", "went", "home"), SentenceContext.words("I went home. Then", "Then"))
    }

    @Test fun boundedStopsAtAFullStop() {
        // The learned bigram used to be (home -> then); bounded, there is no previous word.
        assertEquals(emptyList<String>(), SentenceContext.words("I went home. Then", "Then", sentenceBounded = true))
        assertEquals(listOf("i", "am"), SentenceContext.words("I went home. I am ", "", sentenceBounded = true))
    }

    @Test fun terminatorAtTheEndOfTheTextIsABoundary() {
        assertEquals(emptyList<String>(), SentenceContext.words("Really?", "", sentenceBounded = true))
        assertEquals(emptyList<String>(), SentenceContext.words("Stop!", "", sentenceBounded = true))
    }

    @Test fun decimalsAndDomainsAreNotBoundaries() {
        assertEquals(
            listOf("it", "costs", "5", "99", "total"),
            SentenceContext.words("It costs 5.99 total", "", sentenceBounded = true)
        )
        assertEquals(
            listOf("visit", "example", "com", "now"),
            SentenceContext.words("visit example.com now", "", sentenceBounded = true)
        )
    }

    @Test fun newlinesAndDevanagariDandaAreBoundaries() {
        assertEquals(listOf("second", "line"), SentenceContext.words("first line\nsecond line", "", sentenceBounded = true))
        assertEquals(listOf("अगला"), SentenceContext.words("यह पहला है। अगला", "", sentenceBounded = true))
    }

    @Test fun typedWordIsRemovedCaseInsensitively() {
        assertEquals(listOf("good"), SentenceContext.words("Good MORNING", "morning", sentenceBounded = true))
    }

    @Test fun afterLastBoundaryKeepsOnlyTheCurrentSentence() {
        assertEquals("  How are", SentenceContext.afterLastBoundary("Hello!  How are"))
        assertEquals("no boundary here", SentenceContext.afterLastBoundary("no boundary here"))
    }
}
