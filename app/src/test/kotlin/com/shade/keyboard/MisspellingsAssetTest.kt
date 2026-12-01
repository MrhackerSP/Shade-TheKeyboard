package com.shade.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the curated misspelling map: a bad entry would silently rewrite a real word, so the
 * rules are enforced on the data itself.
 */
class MisspellingsAssetTest {

    private fun asset(rel: String): File =
        listOf(File("src/main/assets/$rel"), File("app/src/main/assets/$rel")).first { it.exists() }

    private val entries: List<Pair<String, String>> by lazy {
        asset("dicts/misspellings_en.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val p = line.split('\t')
                assertEquals("expected typo<TAB>fix: $line", 2, p.size)
                p[0] to p[1]
            }
    }

    /** word -> rank (line order of the frequency-sorted dictionary). */
    private val rank: Map<String, Int> by lazy {
        val m = HashMap<String, Int>()
        asset("languages/en/dictionary.txt").useLines { lines ->
            var i = 0
            for (l in lines) {
                val w = l.trim().split(' ', '\t').firstOrNull().orEmpty().lowercase()
                if (w.isNotEmpty() && w !in m) m[w] = i++
            }
        }
        m
    }

    @Test fun fileIsNotEmpty_andEntriesAreUnique() {
        assertTrue(entries.size > 200)
        assertEquals(entries.size, entries.map { it.first }.toSet().size)
    }

    @Test fun entriesAreLowercaseWords_andNeverIdentity() {
        for ((t, f) in entries) {
            assertTrue(t, t.all { it.isLetter() && it.isLowerCase() })
            assertTrue(f, f.all { it.isLetter() && it.isLowerCase() })
            assertTrue(t, t.length >= 3)
            assertFalse("identity: $t", t == f)
        }
    }

    @Test fun everyFixIsInTheDictionary() {
        for ((t, f) in entries) assertTrue("$t -> $f: fix not in dictionary", f in rank)
    }

    @Test fun aTypedFormIsNeverACommonWord() {
        // Rewriting "form" or "their" would break real text; the map is for non-words and junk-tail forms.
        for ((t, _) in entries) {
            val r = rank[t]
            assertTrue("$t is a common word (rank $r)", r == null || r >= 30_000)
        }
    }

    @Test fun fixesAreSingleWordsUnlessAContractionMapOwnsThem() {
        for ((t, f) in entries) assertFalse("$t -> $f", f.contains(' '))
    }
}
