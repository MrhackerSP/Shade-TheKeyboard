package com.shade.keyboard.engine

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Bounded top-N / prefix queries that replaced "copy the whole map, then sort/filter" per keystroke. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserWordMemoryTopTest {

    private fun memory(): UserWordMemory {
        val m = UserWordMemory(RuntimeEnvironment.getApplication() as Context)
        m.clear()   // State is process-wide
        return m
    }

    private fun UserWordMemory.use(word: String, times: Int) = repeat(times) { bump(word) }

    @Test fun topWordsAreBestFirstAndBounded() {
        val m = memory()
        m.use("alpha", 5); m.use("bravo", 9); m.use("charlie", 2); m.use("delta", 7)
        assertEquals(listOf("bravo", "delta", "alpha"), m.topWords(3))
        assertEquals(listOf("bravo"), m.topWords(1))
        assertTrue(m.topWords(0).isEmpty())
    }

    @Test fun prefixQueryFiltersAndScoresInZeroToOne() {
        val m = memory()
        m.use("thanks", 25); m.use("thing", 5); m.use("apple", 30)
        val out = m.scoresWithPrefix("th", 10)
        assertEquals(listOf("thanks", "thing"), out.keys.toList())
        assertEquals(1f, out["thanks"]!!, 1e-6f)
        assertEquals(0.2f, out["thing"]!!, 1e-6f)
        assertTrue("apple" !in out)
    }

    @Test fun penalizedAndForgottenWordsAreExcluded() {
        val m = memory()
        m.use("keep", 4); m.use("gone", 4); m.use("bad", 1)
        m.forget("gone"); m.penalize("bad")
        assertEquals(listOf("keep"), m.topWords(5))
    }
}
