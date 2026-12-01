package com.shade.keyboard

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The rare-word list holds many real typos ("wtih", "oyu", "ofr"). The rescue for them was switched
 * off by `user[w] == null`, which is false after ONE uncorrected sighting — so a single slip made the
 * typo permanent, contradicting [LearnedWordPolicy] (2 sightings, 3 for a typo-shaped word). The
 * curated map hid this in the benchmark (every rare-list typo in the sample corpus is in the map).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RareListSlipTest {

    private val typo = "wtih"      // rare-list-only adjacent swap of "with"; NOT in the curated map
    private val fix = "with"

    private fun asset(rel: String): File =
        listOf(File("src/main/assets/$rel"), File("app/src/main/assets/$rel")).first { it.exists() }

    private fun dictionary(): WordDictionary {
        val d = WordDictionary(RuntimeEnvironment.getApplication() as Context)
        runBlocking { d.configure("en") }
        d.clearLearnedInPlace()
        return d
    }

    @Test fun oneOrTwoUncorrectedSlipsKeepTheFix_aThirdAdoptsTheWord() {
        val inMap = asset("dicts/misspellings_en.tsv").readLines().any { it.substringBefore('\t') == typo }
        assertFalse("$typo must not be in the curated map or this test proves nothing", inMap)

        val d = dictionary()
        assertFalse("precondition: $typo is treated as a typo", d.isRealWord(typo))
        assertEquals(fix, d.correctionDetailed(typo, true)?.word)

        d.learn(typo)                                   // first uncorrected slip
        assertFalse(d.isRealWord(typo))
        assertEquals("one slip must not disable the rescue", fix, d.correctionDetailed(typo, true)?.word)

        d.learn(typo)                                   // second: typo-shaped words need a third
        assertFalse(d.isRealWord(typo))
        assertEquals(fix, d.correctionDetailed(typo, true)?.word)

        d.learn(typo)                                   // third sighting: the user really means it
        assertTrue(d.isRealWord(typo))
        assertNull(d.correctionDetailed(typo, true))
        d.clearLearnedInPlace()
    }

    @Test fun aCapitalisedWordIsNeverRescued() {
        // Unchanged behaviour the fix must preserve: "Wtih" could be a name.
        val d = dictionary()
        assertNull(d.correctionDetailed("Wtih", true))
    }
}
