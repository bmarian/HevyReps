package bmarian.hevyreps.reps

import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.Sample
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * First-pass rep counter. Keep it in step with analysis/analyze.py, which runs the
 * same steps offline so recordings can be scored and the algorithm tuned on a laptop.
 *
 * For each sensor:
 *  1. Resample to 50 Hz, remove the mean, smooth each axis (0.25 s moving average, twice).
 *  2. Project onto the main axis of motion (first principal component).
 *  3. Estimate the rep period from the autocorrelation (lags 1 to 8 s).
 *  4. Count peaks at least 0.6 periods apart and above 0.3 standard deviations,
 *     on whichever polarity gives taller peaks.
 * The sensor whose signal is more periodic wins.
 */
object RepCounter {
    const val FS = 50.0
    private const val SMOOTH_SEC = 0.25
    private const val MIN_PERIOD_SEC = 1.0
    private const val MAX_PERIOD_SEC = 8.0
    private const val PEAK_DIST_FRACTION = 0.6
    private const val PEAK_THRESHOLD_SD = 0.3
    private const val FIRST_PEAK_FRACTION = 0.8

    data class Result(
        val reps: Int,
        val periodSec: Double,
        val source: String,
        val periodicity: Double,
    ) {
        companion object {
            val NONE = Result(0, 0.0, "none", 0.0)
        }
    }

    fun count(recording: Recording): Result {
        val candidates = listOfNotNull(
            analyze(recording.gyro, "gyro"),
            analyze(recording.accel, "accel"),
        )
        return candidates.maxByOrNull { it.periodicity } ?: Result.NONE
    }

    fun analyze(samples: List<Sample>, source: String): Result? {
        if (samples.size < 10) return null
        val t0 = samples.first().t
        val durationSec = (samples.last().t - t0) / 1e9
        if (durationSec < 3.0) return null
        val n = (durationSec * FS).toInt() + 1

        // 1. Resample to a uniform grid with linear interpolation.
        val axes = Array(3) { DoubleArray(n) }
        var j = 0
        for (i in 0 until n) {
            val t = t0 + (i / FS * 1e9).toLong()
            while (j < samples.size - 2 && samples[j + 1].t < t) j++
            val a = samples[j]
            val b = samples[j + 1]
            val span = (b.t - a.t).toDouble()
            val f = if (span <= 0) 0.0 else ((t - a.t) / span).coerceIn(0.0, 1.0)
            axes[0][i] = a.x + (b.x - a.x) * f
            axes[1][i] = a.y + (b.y - a.y) * f
            axes[2][i] = a.z + (b.z - a.z) * f
        }
        val w = (SMOOTH_SEC * FS).toInt()
        for (k in 0 until 3) {
            val mean = axes[k].average()
            for (i in 0 until n) axes[k][i] -= mean
            axes[k] = smooth(smooth(axes[k], w), w)
        }

        // 2. Principal axis by power iteration on the 3x3 covariance.
        val cov = Array(3) { r -> DoubleArray(3) { c -> dot(axes[r], axes[c]) / n } }
        var v = doubleArrayOf(1.0, 1.0, 1.0)
        repeat(50) {
            val nv = DoubleArray(3) { r -> cov[r][0] * v[0] + cov[r][1] * v[1] + cov[r][2] * v[2] }
            val norm = sqrt(nv[0] * nv[0] + nv[1] * nv[1] + nv[2] * nv[2])
            if (norm < 1e-12) return null
            v = DoubleArray(3) { nv[it] / norm }
        }
        val s = DoubleArray(n) { axes[0][it] * v[0] + axes[1][it] * v[1] + axes[2][it] * v[2] }
        val mean = s.average()
        val sd = sqrt(s.sumOf { (it - mean) * (it - mean) } / n)
        if (sd < 1e-6) return null
        for (i in 0 until n) s[i] = (s[i] - mean) / sd

        // 3. Rep period from the autocorrelation.
        val minLag = (MIN_PERIOD_SEC * FS).toInt()
        val maxLag = min((MAX_PERIOD_SEC * FS).toInt(), n / 2)
        var lag = (2.0 * FS).toInt()
        var periodicity = 0.0
        if (maxLag > minLag + 2) {
            val r = DoubleArray(maxLag + 2)
            for (l in (minLag - 1)..(maxLag + 1)) {
                var acc = 0.0
                for (i in 0 until n - l) acc += s[i] * s[i + l]
                r[l] = acc / (n - l)
            }
            val localMax = (minLag..maxLag).filter { r[it] > r[it - 1] && r[it] >= r[it + 1] }
            val best = localMax.maxOfOrNull { r[it] }
            if (best != null && best > 0) {
                lag = localMax.first { r[it] >= FIRST_PEAK_FRACTION * best }
                periodicity = r[lag]
            }
        }

        // 4. Peaks on both polarities; keep the one with taller peaks.
        val minDist = (PEAK_DIST_FRACTION * lag).toInt().coerceAtLeast(1)
        val pos = countPeaks(s, minDist)
        val neg = countPeaks(DoubleArray(n) { -s[it] }, minDist)
        val chosen = if (pos.second >= neg.second) pos else neg
        return Result(chosen.first, lag / FS, source, periodicity)
    }

    /** Greedy peak picking: tallest first, dropping any within minDist of a kept peak. */
    private fun countPeaks(s: DoubleArray, minDist: Int): Pair<Int, Double> {
        val candidates = (1 until s.size - 1)
            .filter { s[it] > PEAK_THRESHOLD_SD && s[it] > s[it - 1] && s[it] >= s[it + 1] }
            .sortedByDescending { s[it] }
        val kept = ArrayList<Int>()
        for (c in candidates) if (kept.none { abs(it - c) < minDist }) kept.add(c)
        val meanHeight = if (kept.isEmpty()) 0.0 else kept.sumOf { s[it] } / kept.size
        return kept.size to meanHeight
    }

    /** Centered moving average; the window shrinks at the edges. */
    private fun smooth(x: DoubleArray, window: Int): DoubleArray {
        if (window <= 1) return x
        val half = window / 2
        val prefix = DoubleArray(x.size + 1)
        for (i in x.indices) prefix[i + 1] = prefix[i] + x[i]
        return DoubleArray(x.size) { i ->
            val lo = maxOf(0, i - half)
            val hi = minOf(x.size - 1, i + half)
            (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)
        }
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var acc = 0.0
        for (i in a.indices) acc += a[i] * b[i]
        return acc
    }
}
