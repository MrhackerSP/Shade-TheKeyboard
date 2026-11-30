package com.shade.keyboard.engine

/**
 * #6 — User vocabulary injector.
 *
 * Merges the user's learned words (with their scores) into the neural
 * engine's predictions. User words that match the typed prefix get a score
 * boost proportional to how often the user types them.
 *
 * The result is sorted by score descending and capped to `limit`.
 */
object UserVocabularyInjector {

    fun inject(
        neuralPredictions: List<Pair<String, Float>>,
        userWords: Map<String, Float>,
        prefix: String,
        limit: Int
    ): List<Pair<String, Float>> {
        if (limit <= 0) return emptyList()
        val merged = LinkedHashMap<String, Float>()
        val neuralScale = neuralPredictions
            .maxOfOrNull { it.second.takeIf { v -> v.isFinite() } ?: 0f }
            ?.takeIf { it > 0f } ?: 1f

        // Seed with neural predictions.
        for ((word, score) in neuralPredictions) {
            if (word.isEmpty()) continue
            merged[word.lowercase()] = score
        }

        // Boost existing entries and inject new ones for user words matching the prefix.
        for ((word, userScore) in userWords) {
            if (word.isEmpty()) continue
            val w = word.lowercase()
            if (prefix.isNotEmpty() && !w.startsWith(prefix.lowercase(), ignoreCase = true)) continue
            // User-score is in [0, 1]. The boost must live on the NEURAL scale: these are softmax
            // probabilities (the top word is often 0.05-0.4), so the old flat +0.7 put every
            // learned word that matched the prefix above every contextual prediction, whatever
            // the context. Scaling by the best neural probability lets a heavily used word
            // gain up to half of the leader's score — a strong prior, not an override.
            val boost = userScore.coerceIn(0f, 1f) * USER_BOOST_FRACTION * neuralScale
            val existing = merged[w] ?: 0f
            merged[w] = existing + boost
        }

        return merged.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    /** Max extra score a fully-trusted learned word gets, as a fraction of the top neural score. */
    private const val USER_BOOST_FRACTION = 0.5f
}
