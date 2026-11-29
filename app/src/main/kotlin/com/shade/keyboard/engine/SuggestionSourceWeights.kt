package com.shade.keyboard.engine

import android.content.Context
import android.content.SharedPreferences

/**
 * Per-source suggestion acceptance learning.
 *
 * The injection sources in the suggestion merge (phrase completions, smart
 * responses, sentence starters, time-aware words, numbers, emoji, next-word
 * LM, sentence completions, per-app vocabulary) each carry a hand-set prior
 * weight. This store learns each source's actual acceptance rate online:
 * every episode-end impression and every acceptance is attributed to the
 * source that produced the shown/accepted candidate, and
 * [multiplier] turns the source's Beta-smoothed rate relative to the global
 * rate into a clamp on its prior weight.
 *
 * Counters live in memory and are flushed by [StatsFlush] — no per-keystroke
 * disk writes.
 */
class SuggestionSourceWeights(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("shade_source_weights", Context.MODE_PRIVATE)

    // source -> [shown, accepted]; GLOBAL aggregates every shown candidate.
    private val shown = HashMap<String, Int>()
    private val accepted = HashMap<String, Int>()

    init {
        load()
        StatsFlush.register { flush() }
    }

    @Synchronized
    fun recordShown(source: String) {
        bump(shown, source)
        bump(shown, GLOBAL)
    }

    @Synchronized
    fun recordAccepted(source: String) {
        bump(accepted, source)
        bump(accepted, GLOBAL)
    }

    /**
     * Prior multiplier for [source] in roughly [0.7, 1.3]: the ratio of the
     * source's Beta-smoothed acceptance rate to the global one. Sources with
     * no history get exactly 1.0 — the hand-set prior stands until evidence
     * accumulates.
     */
    @Synchronized
    fun multiplier(source: String): Float {
        val srcShown = shown[source] ?: 0
        if (srcShown + (shown[GLOBAL] ?: 0) < MIN_SAMPLES) return 1f
        val srcRate = (accepted[source] ?: 0) + ALPHA
        val srcDen = srcShown + ALPHA + BETA
        val gRate = (accepted[GLOBAL] ?: 0) + ALPHA
        val gDen = (shown[GLOBAL] ?: 0) + ALPHA + BETA
        if (srcDen <= 0f || gDen <= 0f || gRate <= 0f) return 1f
        return ((srcRate / srcDen) / (gRate / gDen)).coerceIn(0.7f, 1.3f)
    }

    @Synchronized
    fun clear() {
        shown.clear()
        accepted.clear()
        prefs.edit().clear().apply()
    }

    @Synchronized
    fun flush() {
        val editor = prefs.edit()
        for ((source, n) in shown) editor.putInt("${KEY_SHOWN}$source", n)
        for ((source, n) in accepted) editor.putInt("${KEY_ACCEPTED}$source", n)
        editor.apply()
    }

    private fun load() {
        for ((key, value) in prefs.all) {
            if (value !is Int) continue
            when {
                key.startsWith(KEY_SHOWN) -> shown[key.removePrefix(KEY_SHOWN)] = value
                key.startsWith(KEY_ACCEPTED) -> accepted[key.removePrefix(KEY_ACCEPTED)] = value
            }
        }
    }

    private fun bump(map: HashMap<String, Int>, source: String) {
        map[source] = (map[source] ?: 0) + 1
    }

    companion object {
        private const val KEY_SHOWN = "shown_"
        private const val KEY_ACCEPTED = "accepted_"
        private const val GLOBAL = "__global__"
        private const val ALPHA = 1f
        private const val BETA = 2f
        private const val MIN_SAMPLES = 40
    }
}
