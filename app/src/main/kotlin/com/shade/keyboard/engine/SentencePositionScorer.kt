package com.shade.keyboard.engine

import android.content.Context
import android.content.SharedPreferences

/**
 * #10 — Sentence-position scorer.
 *
 * Tracks acceptance rates by sentence position (start, middle, end) so we
 * can learn which suggestions work best where.
 *
 * Counters live in memory, flushed by [StatsFlush] (30s timer) — the old
 * per-call SharedPreferences writes landed on the word-commit path.
 *
 * Position is derived from the trailing context words. If the last word
 * ends with `.`, `!`, or `?` (or there is no context at all), we're at
 * START. Otherwise MIDDLE. We don't currently track END explicitly — it's
 * folded into MIDDLE.
 */
class SentencePositionScorer(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("shade_sentence_position", Context.MODE_PRIVATE)

    enum class Position { START, MIDDLE, END }

    private val shown = HashMap<Position, Int>()
    private val accepted = HashMap<Position, Int>()

    init {
        for (p in Position.entries) {
            shown[p] = prefs.getInt(keyShown(p), 0)
            accepted[p] = prefs.getInt(keyAccepted(p), 0)
        }
        StatsFlush.register { flush() }
    }

    fun currentPosition(contextWords: List<String>): Position {
        if (contextWords.isEmpty()) return Position.START
        val last = contextWords.last()
        return when {
            last.endsWith('.') || last.endsWith('!') || last.endsWith('?') -> Position.START
            else -> Position.MIDDLE
        }
    }

    @Synchronized
    fun recordAcceptance(position: Position) {
        if ((shown[position] ?: 0) == 0) return  // Don't pollute acceptance stats before any shown.
        accepted[position] = (accepted[position] ?: 0) + 1
    }

    @Synchronized
    fun recordShown(position: Position) {
        shown[position] = (shown[position] ?: 0) + 1
    }

    @Synchronized
    fun acceptanceRate(position: Position): Float {
        val n = shown[position] ?: 0
        if (n == 0) return 0f
        return (((accepted[position] ?: 0).toFloat()) / n.toFloat()).coerceIn(0f, 1f)
    }

    @Synchronized
    fun clear() {
        for (p in Position.entries) {
            shown[p] = 0
            accepted[p] = 0
        }
        prefs.edit().clear().apply()
    }

    /** Re-reads the persisted counters (after a backup restore replaced the prefs file). */
    @Synchronized
    fun reload() {
        for (p in Position.entries) {
            shown[p] = prefs.getInt(keyShown(p), 0)
            accepted[p] = prefs.getInt(keyAccepted(p), 0)
        }
    }

    @Synchronized
    fun flush() {
        val editor = prefs.edit()
        for (p in Position.entries) {
            editor.putInt(keyShown(p), shown[p] ?: 0)
            editor.putInt(keyAccepted(p), accepted[p] ?: 0)
        }
        editor.apply()
    }

    private fun keyShown(p: Position) = "shown_${p.name}"
    private fun keyAccepted(p: Position) = "accepted_${p.name}"
}
