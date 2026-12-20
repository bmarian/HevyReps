package bmarian.hevyreps.reps

import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.Sample
import bmarian.hevyreps.sensors.durationSec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

// Keep in sync with analysis/analyze.py
object RepCounter {
    private const val FS = 50
    private const val SEARCH_HZ = 10
    private const val SMOOTH_SEC = 0.25
    private const val MIN_PERIOD_SEC = 0.7
    private const val MAX_PERIOD_SEC = 8.0
    private const val FIRST_PEAK_FRACTION = 0.8
    private const val MIN_SEGMENT_SEC = 4
    private const val LENGTH_POWER = 0.3
    private const val PEAK_DIST_FRACTION = 0.6
    private const val PEAK_THRESHOLD_SD = 0.3
    private const val MIN_PEAK_FRACTION = 0.5
    private const val MAX_PEAK_FRACTION = 2.0
    private const val MAX_GAP_PERIODS = 1.6

    data class Result(val reps: Int, val periodSec: Double, val source: String, val quality: Double) {
        companion object {
            val NONE = Result(0, 0.0, "none", 0.0)
        }
    }

    private class Period(val sec: Double, val strength: Double)

    fun count(recording: Recording): Result =
        listOfNotNull(analyze(recording.gyro, "gyro"), analyze(recording.accel, "accel"))
            .maxByOrNull { it.quality } ?: Result.NONE

    private fun analyze(samples: List<Sample>, source: String): Result? {
        if (samples.size < 10 || samples.durationSec < MIN_SEGMENT_SEC) return null
        val window = (SMOOTH_SEC * FS).toInt()
        val axes = resample(samples).map { smooth(smooth(centered(it), window), window) }

        val lifting = findLifting(axes) ?: return null
        val axis = mainAxis(axes, lifting) ?: return null
        val projected = project(axes, axis, axes[0].indices)
        val part = projected.sliceArray(lifting)
        val mean = part.average()
        val sd = sd(part)
        if (sd < 1e-9) return null
        val signal = DoubleArray(projected.size) { (projected[it] - mean) / sd }
        val period = findPeriod(signal.sliceArray(lifting), FS)
        if (period.sec <= 0) return null

        // Reps can point up or down, so keep the side with the more even peaks.
        val flipped = DoubleArray(signal.size) { -signal[it] }
        val (heights, peaks) = listOf(signal, flipped).mapNotNull { s ->
            val peaks = countPeaks(s, lifting, period.sec * FS)
            if (peaks.isEmpty()) null else s.sliceArray(peaks) to peaks
        }.maxByOrNull { (heights, _) -> heights.average() / (sd(heights) + 0.3) } ?: return null

        val quality = period.strength * regularity(heights, peaks, period.sec * FS)
        return Result(peaks.size, period.sec, source, quality)
    }

    private fun resample(samples: List<Sample>): List<DoubleArray> {
        val n = (samples.durationSec * FS).toInt() + 1
        val axes = List(3) { DoubleArray(n) }
        var j = 0
        for (i in 0 until n) {
            val t = samples[0].t + (i * 1e9 / FS).toLong()
            while (j < samples.size - 2 && samples[j + 1].t < t) j++
            val a = samples[j]
            val b = samples[j + 1]
            val f = if (b.t <= a.t) 0.0 else ((t - a.t).toDouble() / (b.t - a.t)).coerceIn(0.0, 1.0)
            axes[0][i] = a.x + (b.x - a.x) * f
            axes[1][i] = a.y + (b.y - a.y) * f
            axes[2][i] = a.z + (b.z - a.z) * f
        }
        return axes
    }

    // Setup and racking often move the wrist more than the reps do,
    // so find the stretch that repeats best and work from there.
    private fun findLifting(axes: List<DoubleArray>): IntRange? {
        val total = axes[0].size
        val step = FS / SEARCH_HZ
        val n = (total + step - 1) / step
        val thin = axes.map { axis -> DoubleArray(n) { axis[it * step] } }
        val stride = SEARCH_HZ * (n / (60 * SEARCH_HZ) + 1)
        val minLength = MIN_SEGMENT_SEC * SEARCH_HZ
        var best = 0.0
        var found: IntRange? = null
        for (start in 0..n - minLength step stride) {
            for (stop in start + minLength until n + stride step stride) {
                val end = min(stop, n)
                val axis = mainAxis(thin, start until end) ?: continue
                val s = centered(project(thin, axis, start until end))
                val seconds = s.size.toDouble() / SEARCH_HZ
                val score = findPeriod(s, SEARCH_HZ).strength * seconds.pow(LENGTH_POWER)
                if (score > best) {
                    best = score
                    found = start * step until min(end * step, total)
                }
            }
        }
        return found
    }

    // First principal component, by power iteration
    private fun mainAxis(axes: List<DoubleArray>, range: IntRange): DoubleArray? {
        val parts = axes.map { centered(it.sliceArray(range)) }
        val cov = parts.map { a ->
            DoubleArray(3) { c -> a.indices.sumOf { a[it] * parts[c][it] } / a.size }
        }
        var v = doubleArrayOf(1.0, 1.0, 1.0)
        repeat(50) {
            val next = DoubleArray(3) { cov[it][0] * v[0] + cov[it][1] * v[1] + cov[it][2] * v[2] }
            val norm = sqrt(next.sumOf { it * it })
            if (norm < 1e-12) return null
            v = DoubleArray(3) { next[it] / norm }
        }
        return v
    }

    private fun project(axes: List<DoubleArray>, v: DoubleArray, range: IntRange) =
        DoubleArray(range.last - range.first + 1) {
            val i = range.first + it
            axes[0][i] * v[0] + axes[1][i] * v[1] + axes[2][i] * v[2]
        }

    private fun findPeriod(s: DoubleArray, fs: Int): Period {
        val none = Period(0.0, 0.0)
        val lo = (MIN_PERIOD_SEC * fs).toInt()
        val hi = min((MAX_PERIOD_SEC * fs).toInt(), s.size / 2)
        if (hi <= lo + 1) return none
        val r = DoubleArray(hi + 2)
        for (lag in lo - 1..hi + 1) r[lag] = autocorrelation(s, lag)
        val peaks = (lo..hi).filter { r[it] > r[it - 1] && r[it] >= r[it + 1] }
        val best = peaks.maxOfOrNull { r[it] } ?: return none
        if (best <= 0) return none
        val lag = peaks.first { r[it] >= FIRST_PEAK_FRACTION * best }
        return Period(lag.toDouble() / fs, r[lag])
    }

    private fun autocorrelation(s: DoubleArray, lag: Int): Double {
        var xy = 0.0
        var xx = 0.0
        var yy = 0.0
        for (i in 0 until s.size - lag) {
            val x = s[i]
            val y = s[i + lag]
            xy += x * y
            xx += x * x
            yy += y * y
        }
        return xy / sqrt(xx * yy + 1e-12)
    }

    private fun countPeaks(s: DoubleArray, lifting: IntRange, period: Double): List<Int> {
        val minGap = (PEAK_DIST_FRACTION * period).toInt()
        val candidates = (1 until s.size - 1)
            .filter { s[it] > PEAK_THRESHOLD_SD && s[it] > s[it - 1] && s[it] >= s[it + 1] }
        val inside = ArrayList<Int>()
        for (c in candidates.filter { it in lifting }.sortedByDescending { s[it] }) {
            if (inside.all { abs(it - c) >= minGap }) inside.add(c)
        }
        if (inside.isEmpty()) return emptyList()

        val typical = median(inside.map { s[it] })
        val heights = MIN_PEAK_FRACTION * typical..MAX_PEAK_FRACTION * typical
        val peaks = ArrayDeque(inside.filter { s[it] >= heights.start }.sorted())

        // Pick up the reps on either side that keep the same size and rhythm.
        fun next(gap: (Int) -> Int) = candidates
            .filter { gap(it) >= minGap && gap(it) <= MAX_GAP_PERIODS * period && s[it] in heights }
            .maxByOrNull { s[it] }
        while (true) peaks.addLast(next { it - peaks.last() } ?: break)
        while (true) peaks.addFirst(next { peaks.first() - it } ?: break)
        return peaks
    }

    private fun regularity(heights: DoubleArray, peaks: List<Int>, period: Double): Double {
        if (peaks.size < 2) return 0.0
        val gaps = peaks.zipWithNext { a, b -> (b - a) / period }
        val spacing = 1 / (1 + sd(gaps.toDoubleArray()) + abs(median(gaps) - 1))
        return spacing / (1 + sd(heights) / heights.average())
    }

    private fun smooth(x: DoubleArray, window: Int): DoubleArray {
        val half = window / 2
        val sums = DoubleArray(x.size + 1)
        for (i in x.indices) sums[i + 1] = sums[i] + x[i]
        return DoubleArray(x.size) {
            val lo = max(0, it - half)
            val hi = min(x.size, it + half + 1)
            (sums[hi] - sums[lo]) / (hi - lo)
        }
    }

    private fun centered(x: DoubleArray): DoubleArray {
        val mean = x.average()
        return DoubleArray(x.size) { x[it] - mean }
    }

    private fun sd(x: DoubleArray) = sqrt(centered(x).sumOf { it * it } / x.size)

    private fun median(x: List<Double>): Double {
        val sorted = x.sorted()
        return (sorted[(x.size - 1) / 2] + sorted[x.size / 2]) / 2
    }
}
