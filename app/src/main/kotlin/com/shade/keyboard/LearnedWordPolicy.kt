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

    /**
     * A word that looks like a typo of a far more common word ("teh", "recieve") needs a third
     * sighting: [WordDictionary.learn] scores three sightings 2.97, two sightings 1.99.
     */
    const val KNOWN_MIN_TYPO_SHAPED = 2.5f

    fun isKnown(score: Float?): Boolean = score != null && score >= KNOWN_MIN

    /** [isKnown] with the stricter bar for typo-shaped words. */
    fun isKnown(score: Float?, typoShaped: Boolean): Boolean =
        score != null && score >= (if (typoShaped) KNOWN_MIN_TYPO_SHAPED else KNOWN_MIN)
}
