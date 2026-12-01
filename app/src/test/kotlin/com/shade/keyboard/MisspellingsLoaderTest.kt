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
 * [MisspellingsAssetTest] validates the DATA by reading the file directly, so it kept passing while
 * [WordDictionary] looked for `misspellings_en.txt` (the asset is `.tsv`) and the whole map loaded
 * empty. These tests go through the real loader.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MisspellingsLoaderTest {

    private fun dictionary(): WordDictionary {
        val d = WordDictionary(RuntimeEnvironment.getApplication() as Context)
        runBlocking { d.configure("en") }
        d.clearLearnedInPlace()   // learned words are process-wide state
        return d
    }

    private fun asset(rel: String): File =
        listOf(File("src/main/assets/$rel"), File("app/src/main/assets/$rel")).first { it.exists() }

    private fun shippedEntries(): List<Pair<String, String>> =
        asset("dicts/misspellings_en.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t').let { p -> p[0] to p[1] } }

    @Test fun curatedMapReachesTheCorrectionPath() {
        val d = dictionary()
        assertEquals("definitely", d.correctionDetailed("definately", true)?.word)
        assertFalse("a listed misspelling is not a real word", d.isRealWord("definately"))
    }

    @Test fun everyShippedEntryIsReachableThroughTheLoader() {
        val d = dictionary()
        val unreachable = shippedEntries().filter { (typo, fix) ->
            d.correctionDetailed(typo, true)?.word?.lowercase() != fix
        }
        assertTrue("entries the loader does not apply: $unreachable", unreachable.isEmpty())
    }

    @Test fun curatedMapIsEnglishOnly() {
        val d = dictionary()
        // Same typed form, non-English locale: the map must not fire (Hinglish words stay as typed).
        assertNull(d.correctionDetailed("definately", false))
    }
}
