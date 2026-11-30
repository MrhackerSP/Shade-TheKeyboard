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
     * Prior multiplier for [source] in [0.7, 1.3]: the source's acceptance rate relative to
     * the global one, with the source's rate SHRUNK TOWARD the global rate by [SHRINK_K]
     * pseudo-impressions (empirical Bayes). A source with little data therefore stays near 1.0
     * and only a source with real evidence moves.
     *
     * The previous version smoothed with a fixed Beta(1, 2) prior (mean 0.33) while real
     * acceptance per shown candidate is roughly 0.05-0.15, and gated on `source + GLOBAL`
     * impressions instead of the source's own. Result: once ~40 candidates had been shown,
     * every rarely-shown source (emoji, time, numbers...) scored "3x better than average"
     * and was clamped to the maximum x1.3 boost — the opposite of "no history = exactly 1.0".
     */
    @Synchronized
    fun multiplier(source: String): Float {
        val globalShown = shown[GLOBAL] ?: 0
        val srcShown = shown[source] ?: 0
        if (globalShown < MIN_GLOBAL_SAMPLES || srcShown < MIN_SOURCE_SAMPLES) return 1f
        val globalRate = ((accepted[GLOBAL] ?: 0) + 1f) / (globalShown + 2f)
        if (globalRate <= 0f) return 1f
        val srcRate = ((accepted[source] ?: 0) + SHRINK_K * globalRate) / (srcShown + SHRINK_K)
        return (srcRate / globalRate).coerceIn(0.7f, 1.3f)
    }

    /** Re-reads the persisted counters (after a backup restore replaced the prefs file). */
    @Synchronized
    fun reload() {
        shown.clear()
        accepted.clear()
        load()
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
        private const val SHRINK_K = 30f
        private const val MIN_GLOBAL_SAMPLES = 40
        private const val MIN_SOURCE_SAMPLES = 20
    }
}
