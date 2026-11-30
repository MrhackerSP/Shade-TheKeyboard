package com.shade.keyboard.engine

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Per-source acceptance weighting. The multiplier used to jump to its x1.3 maximum for any
 * source with little data (fixed Beta(1,2) prior, mean 0.33, vs real acceptance ~0.1) — the
 * opposite of its documented "no history = exactly 1.0".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SuggestionSourceWeightsTest {

    private fun store() = SuggestionSourceWeights(RuntimeEnvironment.getApplication() as Context)

    /** Global baseline: 1000 impressions at a 10% acceptance rate, attributed to "ml". */
    private fun SuggestionSourceWeights.withBaseline(): SuggestionSourceWeights {
        repeat(1000) { recordShown("ml") }
        repeat(100) { recordAccepted("ml") }
        return this
    }

    private fun SuggestionSourceWeights.feed(source: String, shown: Int, accepted: Int) {
        repeat(shown) { recordShown(source) }
        repeat(accepted) { recordAccepted(source) }
    }

    @Test fun noHistoryIsExactlyOne() {
        val w = store()
        assertEquals(1f, w.multiplier("emoji"), 0f)
        w.withBaseline()
        assertEquals(1f, w.multiplier("emoji"), 0f)          // global data, but none for THIS source
    }

    @Test fun sparseSourceStaysAtOneEvenWithGlobalData() {
        val w = store().withBaseline()
        w.feed("numbers", shown = 5, accepted = 0)
        assertEquals(1f, w.multiplier("numbers"), 0f)
        w.feed("time", shown = 19, accepted = 3)
        assertEquals(1f, w.multiplier("time"), 0f)            // still below the per-source minimum
    }

    @Test fun averageSourceStaysNearOneAtAnySampleSize() {
        for (n in listOf(20, 50, 200, 1000)) {
            val w = store().also { it.clear() }.withBaseline()
            w.feed("phrase", shown = n, accepted = n / 10)    // same 10% as the baseline
            val m = w.multiplier("phrase")
            assertTrue("n=$n multiplier=$m", m in 0.93f..1.07f)
        }
    }

    @Test fun clearlyBetterSourceIsBoosted_andClearlyWorseIsDamped() {
        val good = store().also { it.clear() }.withBaseline()
        good.feed("appvocab", shown = 300, accepted = 90)     // 30% vs 10%
        assertTrue(good.multiplier("appvocab") > 1.15f)

        val bad = store().also { it.clear() }.withBaseline()
        bad.feed("starters", shown = 300, accepted = 3)       // 1% vs 10%
        assertTrue(bad.multiplier("starters") < 0.85f)
    }

    @Test fun multiplierIsAlwaysWithinTheDocumentedClamp() {
        val w = store().also { it.clear() }.withBaseline()
        w.feed("x", shown = 500, accepted = 500)
        assertEquals(1.3f, w.multiplier("x"), 0f)
        w.feed("y", shown = 500, accepted = 0)
        assertEquals(0.7f, w.multiplier("y"), 0f)
    }

    @Test fun reloadRestoresPersistedCountersAndDropsInMemoryOnes() {
        val w = store().also { it.clear() }
        w.feed("a", shown = 30, accepted = 3)
        w.flush()
        w.feed("a", shown = 100, accepted = 0)                 // in-memory only, never flushed
        w.reload()
        // After reload the counters equal the flushed state again.
        val fresh = store()
        assertEquals(fresh.multiplier("a"), w.multiplier("a"), 1e-6f)
    }
}
