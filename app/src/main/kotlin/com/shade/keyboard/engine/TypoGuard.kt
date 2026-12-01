package com.shade.keyboard.engine

/**
 * Pure rules for telling a misspelling from a real word, shared by [com.shade.keyboard.WordDictionary]
 * (autocorrect), the suggestion bar and the benchmark mirror.
 *
 * Background: the bundled rare-word list and the dictionary's long tail contain many common
 * misspellings ("teh", "recieve", "definately"). Treating every listed word as real made autocorrect
 * and the bar's spelling rescue skip them completely. These rules re-open exactly the cases that are
 * safe to rewrite, while ordinary rare words (names, jargon, inflections) stay untouched.
 */
object TypoGuard {

    /** A rare-list word may only be rewritten to a word ranked better than this. */
    const val RARE_REWRITE_RANK_CAP = 30_000

    /** Three-letter words ("teh") need a much more convincing, i.e. very frequent, target. */
    const val SHORT_WORD_RANK_CAP = 200

    /** Candidates costlier than the cheapest one by more than this are not considered. */
    const val EDIT_TIER = 0.5f

    /** Target words of a typo-shape check must be at least this common. */
    const val TYPO_SHAPE_RANK_CAP = 20_000

    /** True when [a] and [b] differ only by one swapped pair of adjacent letters. */
    fun isAdjacentTransposition(a: String, b: String): Boolean {
        if (a.length != b.length || a.length < 2 || a == b) return false
        var i = 0
        while (i < a.length && a[i] == b[i]) i++
        if (i + 1 >= a.length) return false
        return a[i] == b[i + 1] && a[i + 1] == b[i] && a.substring(i + 2) == b.substring(i + 2)
    }

    private val SUFFIXES = listOf(
        "s", "es", "d", "ed", "ing", "er", "ers", "ly", "est", "ies", "y", "ness", "ment",
        "al", "ion", "ions", "ish", "able", "ity", "en", "ize", "ise", "ic", "ive"
    )

    /** True when one word is a plain suffix inflection/derivation of the other. */
    fun isInflection(a: String, b: String): Boolean {
        fun check(r: String, c: String): Boolean {
            for (s in SUFFIXES) {
                if (r == c + s) return true
                if (c.endsWith("e") && r == c.dropLast(1) + s) return true
                if (s == "ies" && c.endsWith("y") && r == c.dropLast(1) + s) return true
            }
            return false
        }
        return check(a, b) || check(b, a)
    }

    /**
     * May a word that only the rare list knows be rewritten to [candidate]? Only a single adjacent
     * swap of a frequent word, never an inflection.
     */
    fun rareRewriteAllowed(typed: String, candidate: String, candidateRank: Int): Boolean {
        if (typed.length < 3) return false
        if (candidateRank < 0 || candidateRank >= RARE_REWRITE_RANK_CAP) return false
        if (typed.length < 4 && candidateRank >= SHORT_WORD_RANK_CAP) return false
        return isAdjacentTransposition(typed, candidate) && !isInflection(typed, candidate)
    }

    /** Is [cost] within the cheapest edit tier of the candidate pool? */
    fun withinEditTier(cost: Float, minCost: Float): Boolean = cost <= minCost + EDIT_TIER

    /**
     * Would a single edit turn [typed] into the much more common [candidate]? Used to ask for a
     * third sighting before such a word is learned as vocabulary.
     */
    fun typoShaped(typed: String, candidate: String, candidateRank: Int, editCost: Float): Boolean =
        typed.length >= 3 &&
            candidateRank in 0 until TYPO_SHAPE_RANK_CAP &&
            kotlin.math.abs(typed.length - candidate.length) <= 1 &&
            editCost <= 1.0f &&
            !isInflection(typed, candidate)
}
