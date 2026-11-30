package com.shade.keyboard

/**
 * When does a word the user typed become part of the vocabulary?
 *
 * [WordDictionary.learn] records every committed word, typos included. If one
 * sighting were enough, a single "teh" that slipped past the autocorrect gate
 * would turn into a "known word": autocorrect would then refuse to touch it
 * forever (the dictionary never rewrites a genuine word) and the suggestion bar
 * would offer it with the learned-word bonus. Requiring a second sighting makes
 * a one-off slip harmless while names, slang and jargon are still adopted after
 * the second use.
 *
 * [WordDictionary.learn] scores a word `old * 0.99 + 1`, so two sightings score
 * 1.99 and one sighting scores exactly 1.0 — [KNOWN_MIN] sits between them.
 */
object LearnedWordPolicy {
    const val KNOWN_MIN = 1.5f

    fun isKnown(score: Float?): Boolean = score != null && score >= KNOWN_MIN
}
