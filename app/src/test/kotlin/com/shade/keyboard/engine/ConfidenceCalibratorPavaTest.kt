package com.shade.keyboard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The isotonic (pool-adjacent-violators) curve behind ConfidenceCalibrator.calibrated().
 * The previous inline version removed from its weight/length lists using the already-shrunk
 * value-list size and so pooled with the wrong blocks' weights; these tests compare the pure
 * implementation against an independent reference.
 */
class ConfidenceCalibratorPavaTest {

    private val alpha = 2f
    private val beta = 4f

    /** Straightforward reference PAVA (repeat until no adjacent violation) — deliberately different code. */
    private fun reference(shown: IntArray, accepted: IntArray): FloatArray {
        val values = ArrayList<Double>()
        val weights = ArrayList<Double>()
        val lens = ArrayList<Int>()
        for (b in shown.indices) {
            val mass = (shown[b] + alpha + beta).toDouble()
            values.add((accepted[b] + alpha) / mass); weights.add(mass); lens.add(1)
        }
        var changed = true
        while (changed) {
            changed = false
            var i = 0
            while (i < values.size - 1) {
                if (values[i] > values[i + 1]) {
                    val w = weights[i] + weights[i + 1]
                    values[i] = (values[i] * weights[i] + values[i + 1] * weights[i + 1]) / w
                    weights[i] = w
                    lens[i] = lens[i] + lens[i + 1]
                    values.removeAt(i + 1); weights.removeAt(i + 1); lens.removeAt(i + 1)
                    changed = true
                } else i++
            }
        }
        val out = ArrayList<Float>()
        for (k in values.indices) repeat(lens[k]) { out.add(values[k].toFloat()) }
        return out.toFloatArray()
    }

    @Test fun matchesReferenceOnRandomHistograms() {
        val rnd = Random(42)
        repeat(300) {
            val shown = IntArray(20) { rnd.nextInt(60) }
            val accepted = IntArray(20) { b -> if (shown[b] == 0) 0 else rnd.nextInt(shown[b] + 1) }
            val got = ConfidenceCalibrator.pavaRates(shown, accepted)
            val want = reference(shown, accepted)
            assertEquals(20, got.size)
            for (i in got.indices) assertEquals("bucket $i", want[i], got[i], 1e-5f)
        }
    }

    @Test fun outputIsNonDecreasing() {
        val rnd = Random(7)
        repeat(100) {
            val shown = IntArray(20) { rnd.nextInt(80) }
            val accepted = IntArray(20) { b -> if (shown[b] == 0) 0 else rnd.nextInt(shown[b] + 1) }
            val out = ConfidenceCalibrator.pavaRates(shown, accepted)
            for (i in 0 until out.size - 1) assertTrue(out[i] <= out[i + 1] + 1e-6f)
        }
    }

    @Test fun emptyHistoryIsTheFlatPrior() {
        val out = ConfidenceCalibrator.pavaRates(IntArray(20), IntArray(20))
        out.forEach { assertEquals(alpha / (alpha + beta), it, 1e-6f) }
    }

    @Test fun heavilySampledBucketOutweighsASparseNeighbour() {
        // bucket 0: 200 shown / 100 accepted (≈0.50, big mass); bucket 1: 1 shown / 0 accepted
        // (≈0.29, tiny mass). The pool must stay close to the well-sampled bucket (≈0.488),
        // not the unweighted midpoint (≈0.39). Buckets 2.. are well sampled at the same ≈0.50
        // rate so the curve keeps rising — with prior-only buckets after the dip (0.33 each),
        // isotonic regression would correctly pool the whole histogram into one block.
        val shown = IntArray(20) { if (it == 1) 1 else 200 }
        val accepted = IntArray(20) { if (it == 1) 0 else 100 }
        val out = ConfidenceCalibrator.pavaRates(shown, accepted)
        assertTrue("pooled=${out[0]}", out[0] > 0.45f)
        assertEquals(out[0], out[1], 1e-6f)
        assertEquals(102f / 206f, out[2], 1e-5f)
    }
}
