package com.shade.keyboard

/**
 * Word-level context before the cursor, optionally cut at the last sentence boundary.
 *
 * The word tokenizer only keeps letters/digits/apostrophes, so punctuation is gone by the
 * time anything downstream sees the words. Everything that consumed those words therefore
 * treated "...going home. I" as the bigram (home -> I): learned bigrams and next-word
 * statistics were polluted by pairs that span a sentence break, and
 * `SentencePositionScorer.currentPosition` (which looks for a trailing '.', '!' or '?' on the
 * last word) could never see a sentence start.
 *
 * With [sentenceBounded] the list holds only the current sentence, so at a sentence start it
 * is empty — which is exactly what "no previous word" means to bigram models and position
 * scorers. Pure Kotlin so it can be unit-tested on the JVM.
 */
object SentenceContext {

    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}'_-]+")
    private val TERMINATORS = charArrayOf('.', '!', '?', '\u2026', '\u0964', '\u061F')

    fun words(rawBefore: String, typedWord: String, sentenceBounded: Boolean = false): List<String> {
        val context = if (typedWord.isNotEmpty() && rawBefore.endsWith(typedWord, ignoreCase = true)) {
            rawBefore.dropLast(typedWord.length)
        } else rawBefore
        val scoped = if (sentenceBounded) afterLastBoundary(context) else context
        return WORD.findAll(scoped).map { it.value.lowercase() }.toList()
    }

    /**
     * Text after the last sentence boundary: a newline, or a terminator that is followed by
     * whitespace or the end of the text ("5.99", "example.com" and "e.g.x" are not boundaries).
     */
    fun afterLastBoundary(text: String): String {
        var cut = -1
        for (i in text.indices) {
            val c = text[i]
            if (c == '\n') {
                cut = i
            } else if (c in TERMINATORS && (i + 1 >= text.length || text[i + 1].isWhitespace())) {
                cut = i
            }
        }
        return if (cut < 0) text else text.substring(cut + 1)
    }
}
