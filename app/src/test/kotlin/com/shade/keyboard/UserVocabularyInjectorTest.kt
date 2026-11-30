package com.shade.keyboard

import com.shade.keyboard.engine.UserVocabularyInjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserVocabularyInjectorTest {

    @Test fun learnedWordDoesNotOverrideAConfidentContextualPrediction() {
        // Softmax probabilities are small; the old flat +0.7 boost put "thanks" first regardless.
        val neural = listOf("then" to 0.30f, "that" to 0.20f, "thanks" to 0.02f)
        val out = UserVocabularyInjector.inject(neural, mapOf("thanks" to 1f), "th", 5).map { it.first }
        assertEquals("then", out.first())
        assertTrue(out.contains("thanks"))
    }

    @Test fun heavilyUsedWordStillOutranksAWeakNeuralTail() {
        val neural = listOf("then" to 0.30f, "thus" to 0.01f)
        val out = UserVocabularyInjector.inject(neural, mapOf("thanks" to 1f), "th", 5).map { it.first }
        assertEquals(listOf("then", "thanks", "thus"), out)
    }

    @Test fun userWordsFillInWhenThereAreNoNeuralPredictions() {
        val out = UserVocabularyInjector.inject(emptyList(), mapOf("shreya" to 0.2f, "shruti" to 0.9f), "sh", 5)
        assertEquals(listOf("shruti", "shreya"), out.map { it.first })
    }

    @Test fun prefixMismatchAndLimitAreRespected() {
        val out = UserVocabularyInjector.inject(
            listOf("then" to 0.3f), mapOf("apple" to 1f, "thanks" to 1f), "th", 1
        )
        assertEquals(1, out.size)
        assertTrue(out.none { it.first == "apple" })
    }

    @Test fun nonFiniteNeuralScoresDoNotPoisonTheScale() {
        val out = UserVocabularyInjector.inject(
            listOf("then" to Float.NaN), mapOf("thanks" to 1f), "th", 3
        )
        assertTrue(out.all { it.second.isFinite() || it.first == "then" })
        assertTrue(out.any { it.first == "thanks" })
    }
}
