package com.shade.keyboard.engine

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlin.math.exp

/**
 * Converts raw model scores into calibrated acceptance probabilities via a
 * bucketed histogram of historical accept/reject outcomes.
 *
 * Measurement fixes:
 *  - Bucket counters live in MEMORY, flushed by [StatsFlush] (30s timer) —
 *    no SharedPreferences write on the per-keystroke show path.
 *  - [recordShown] is called once per word-typing episode (final list before
 *    commit), not three times per keystroke.
 *  - [calibrated] is Beta-smoothed per bucket, (acc+α)/(shown+α+β), and the
 *    bucket curve is pooled into a monotone (isotonic / PAVA) sequence:
 *    sparse buckets now pull toward the Beta prior instead of the old flat
 *    0.5 fallback, so a sparse bucket can no longer outscore a well-sampled
 *    neighbor and the calibration is non-decreasing in the raw score.
 *  - [clear] is exposed for the user-facing "Reset learned data" action.
 */
class ConfidenceCalibrator(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("shade_confidence_calibrator", Context.MODE_PRIVATE)

    private val shown = IntArray(BUCKET_COUNT)
    private val accepted = IntArray(BUCKET_COUNT)

    init {
        for (b in 0 until BUCKET_COUNT) {
            shown[b] = prefs.getInt(shownKey(b), 0)
            accepted[b] = prefs.getInt(acceptedKey(b), 0)
        }
        StatsFlush.register { flush() }
    }

    @Synchronized
    fun recordShown(rawScore: Float) {
        shown[bucket(rawScore)]++
    }

    @Synchronized
    fun recordAcceptance(rawScore: Float) {
        accepted[bucket(rawScore)]++
    }

    @Synchronized
    fun calibrated(rawScore: Float): Float {
        val sig = sigmoid(rawScore)
        val empirical = isotonicRates()[bucket(sig)]
        return (PRIOR_WEIGHT * sig + EMPIRICAL_WEIGHT * empirical).coerceIn(0f, 1f)
    }

    /**
     * Beta-smoothed per-bucket acceptance rates pooled to be non-decreasing
     * with the bucket index (isotonic regression via pool-adjacent-violators,
     * weighted by effective sample mass = shown + prior mass). The prior mass
     * (α=2, β=4, mean 0.33) keeps empty/sparse buckets near a sensible prior
     * instead of the hard 0.5 fallback that made the curve non-monotonic.
     */
    private fun isotonicRates(): FloatArray = pavaRates(shown, accepted)

    private fun bucket(raw: Float): Int {
        val sig = sigmoid(raw)
        return (sig * BUCKET_COUNT).toInt().coerceIn(0, BUCKET_COUNT - 1)
    }

    private fun shownKey(b: Int) = "b_${b}_shown"
    private fun acceptedKey(b: Int) = "b_${b}_accepted"

    private fun sigmoid(x: Float): Float = (1f / (1f + exp(-x))).toFloat()

    @Synchronized
    fun flush() {
        try {
            val editor = prefs.edit()
            for (b in 0 until BUCKET_COUNT) {
                editor.putInt(shownKey(b), shown[b])
                editor.putInt(acceptedKey(b), accepted[b])
            }
            editor.apply()
        } catch (e: Exception) {
            Log.w(TAG, "flush failed", e)
        }
    }

    /** Re-reads the persisted counters (after a backup restore replaced the prefs file). */
    @Synchronized
    fun reload() {
        for (b in 0 until BUCKET_COUNT) {
            shown[b] = prefs.getInt(shownKey(b), 0)
            accepted[b] = prefs.getInt(acceptedKey(b), 0)
        }
    }

    @Synchronized
    fun clear() {
        shown.fill(0)
        accepted.fill(0)
        prefs.edit().clear().apply()
    }

    companion object {
        /**
         * Beta-smoothed per-bucket rates pooled to be non-decreasing (pool-adjacent-violators).
         *
         * The earlier inline version kept value / weight / length in three parallel lists and
         * removed from the weight and length lists with `blockVal.size - 1` AFTER shrinking
         * blockVal, so it pooled with the wrong blocks' weights (up to ~0.3 error in a bucket).
         * One block type keeps the three fields together.
         */
        internal fun pavaRates(shown: IntArray, accepted: IntArray): FloatArray {
            class Block(var value: Float, var weight: Float, var len: Int)
            val blocks = ArrayList<Block>(shown.size)
            for (b in shown.indices) {
                val mass = shown[b] + PRIOR_ALPHA + PRIOR_BETA
                blocks.add(Block((accepted[b] + PRIOR_ALPHA) / mass, mass, 1))
                while (blocks.size >= 2 && blocks[blocks.size - 2].value > blocks[blocks.size - 1].value) {
                    val hi = blocks.removeAt(blocks.size - 1)
                    val lo = blocks[blocks.size - 1]
                    val w = lo.weight + hi.weight
                    lo.value = (lo.value * lo.weight + hi.value * hi.weight) / w
                    lo.weight = w
                    lo.len += hi.len
                }
            }
            val out = FloatArray(shown.size)
            var i = 0
            for (blk in blocks) repeat(blk.len) { out[i++] = blk.value }
            return out
        }

        private const val TAG = "ConfidenceCalibrator"
        private const val BUCKET_COUNT = 20
        private const val PRIOR_ALPHA = 2f
        private const val PRIOR_BETA = 4f
        private const val PRIOR_WEIGHT = 0.35f
        private const val EMPIRICAL_WEIGHT = 0.65f
    }
}
