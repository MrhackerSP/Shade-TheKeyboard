package com.shade.keyboard.engine

import android.content.Context
import android.content.SharedPreferences

/**
 * #16 — Acceptance rate adapter.
 *
 * Tracks global suggestion acceptance rates (shown vs accepted) and turns
 * the running rate into a learning-rate multiplier for the online ranker.
 * High acceptance → bump the learning rate (the ranker's signal is good).
 * Low acceptance → back off (signal is noisy).
 *
 * Measurement fixes:
 *  - Counters live in MEMORY and are pushed to SharedPreferences by
 *    [StatsFlush] (30s timer) — the old per-call edit().apply() put disk
 *    writes on every candidate-list change.
 *  - [recordShown] is called once per word-typing episode (the final list
 *    just before commit), not on every keystroke — previously the
 *    denominator was inflated ~20x per accepted word and the rate sat near
 *    zero, pinning the learning-rate multiplier at its 0.5 floor.
 *  - [acceptanceRate] is Beta-smoothed, (acc+α)/(shown+α+β) with α=β=1, so
 *    small samples stay near the neutral prior instead of collapsing to
 *    the 0/1 extremes.
 */
class AcceptanceRateAdapter(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("shade_acceptance_rate", Context.MODE_PRIVATE)

    private var shown = prefs.getInt(KEY_SHOWN, 0)
    private var accepted = prefs.getInt(KEY_ACCEPTED, 0)

    init { StatsFlush.register { flush() } }

    @Synchronized
    fun recordShown() {
        shown++
    }

    @Synchronized
    fun recordAccepted() {
        accepted++
    }

    @Synchronized
    fun acceptanceRate(): Float = (accepted + 1f) / (shown + 2f)

    /**
     * Multiplier in roughly [0.5, 2.0]. A 50% acceptance rate maps to 1.0.
     */
    fun learningRateMultiplier(): Float {
        val rate = acceptanceRate()
        // Linear: 0% -> 0.5x, 50% -> 1.0x, 100% -> 1.5x
        return (0.5f + rate).coerceIn(0.5f, 2.0f)
    }

    @Synchronized
    fun flush() {
        prefs.edit()
            .putInt(KEY_SHOWN, shown)
            .putInt(KEY_ACCEPTED, accepted)
            .apply()
    }

    /** Re-reads the persisted counters (after a backup restore replaced the prefs file). */
    @Synchronized
    fun reload() {
        shown = prefs.getInt(KEY_SHOWN, 0)
        accepted = prefs.getInt(KEY_ACCEPTED, 0)
    }

    @Synchronized
    fun reset() {
        shown = 0
        accepted = 0
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_SHOWN = "shown"
        private const val KEY_ACCEPTED = "accepted"
    }
}
