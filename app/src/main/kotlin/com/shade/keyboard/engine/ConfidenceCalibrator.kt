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
    private fun isotonicRates(): FloatArray {
        val blockVal = ArrayList<Float>(BUCKET_COUNT)
        val blockW = ArrayList<Float>(BUCKET_COUNT)
        val blockLen = ArrayList<Int>(BUCKET_COUNT)
        for (b in 0 until BUCKET_COUNT) {
            val mass = shown[b] + PRIOR_ALPHA + PRIOR_BETA
            blockVal.add((accepted[b] + PRIOR_ALPHA) / mass)
            blockW.add(mass)
            blockLen.add(1)
            while (blockVal.size >= 2 && blockVal[blockVal.size - 2] > blockVal[blockVal.size - 1]) {
                val v2 = blockVal.removeAt(blockVal.size - 1)
                val w2 = blockW.removeAt(blockVal.size - 1)
                val l2 = blockLen.removeAt(blockVal.size - 1)
                val v1 = blockVal.removeAt(blockVal.size - 1)
                val w1 = blockW.removeAt(blockVal.size - 1)
                val l1 = blockLen.removeAt(blockVal.size - 1)
                val tw = w1 + w2
                blockVal.add((v1 * w1 + v2 * w2) / tw)
                blockW.add(tw)
                blockLen.add(l1 + l2)
            }
        }
        val out = FloatArray(BUCKET_COUNT)
        var i = 0
        for (k in blockVal.indices) {
            repeat(blockLen[k]) { out[i++] = blockVal[k] }
        }
        return out
    }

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

    @Synchronized
    fun clear() {
        shown.fill(0)
        accepted.fill(0)
        prefs.edit().clear().apply()
    }

    companion object {
        private const val TAG = "ConfidenceCalibrator"
        private const val BUCKET_COUNT = 20
        private const val PRIOR_ALPHA = 2f
        private const val PRIOR_BETA = 4f
        private const val PRIOR_WEIGHT = 0.35f
        private const val EMPIRICAL_WEIGHT = 0.65f
    }
}
