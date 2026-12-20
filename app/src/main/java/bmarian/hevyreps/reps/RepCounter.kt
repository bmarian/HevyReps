package bmarian.hevyreps.reps

import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.Sample
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Rep counter. Keep it in step with analysis/analyze.py, which runs the same steps offline so
 * recordings can be scored and the algorithm tuned on a laptop.
 *
 * For each sensor:
 *  1. Resample to 50 Hz, remove the mean, smooth each axis (0.25 s moving average, twice).
 *  2. Find the lifting part: the stretch whose main axis of motion repeats best. This keeps
 *     setup and racking, which are often bigger than the reps, from drowning them out.
 *  3. Project everything onto the main axis of that part and get the rep period from it.
 *  4. Count peaks inside it, then outwards while they keep the same size and rhythm.
 * The sensor with the more regular reps wins.
 */
object RepCounter {
    private const val FS = 50.0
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

    data class Result(
        val reps: Int,
        val periodSec: Double,
        val source: String,
        val quality: Double,
    ) {
        companion object {
            val NONE = Result(0, 0.0, "none", 0.0)
        }
    }

    private class Period(val sec: Double, val strength: Double)

    fun count(recording: Recording): Result {
        val candidates = listOfNotNull(
            analyze(recording.gyro, "gyro"),
            analyze(recording.accel, "accel"),
        )
        return candidates.maxByOrNull { it.quality } ?: Result.NONE
    }

    fun analyze(samples: List<Sample>, source: String): Result? {
        if (samples.size < 10) return null
        val durationSec = (samples.last().t - samples.first().t) / 1e9
        if (durationSec < MIN_SEGMENT_SEC) return null
        val axes = resample(samples, (durationSec * FS).toInt() + 1)
        val n = axes[0].size
        val w = (SMOOTH_SEC * FS).toInt()
        for (k in 0 until 3) {
            val mean = axes[k].average()
            for (i in 0 until n) axes[k][i] -= mean
            axes[k] = smooth(smooth(axes[k], w), w)
        }

        val (start, end) = findLifting(axes) ?: return null
        val v = mainAxis(axes, start, end) ?: return null
        val s = project(axes, v, 0, n)
        val mean = mean(s, start, end)
        for (i in 0 until n) s[i] -= mean
        val sd = sqrt((start until end).sumOf { s[it] * s[it] } / (end - start))
        if (sd < 1e-9) return null
        for (i in 0 until n) s[i] /= sd
        val period = findPeriod(s.copyOfRange(start, end), FS)
        if (period.sec <= 0) return null

        // Try both ways up and keep the one with the most even peak heights.
        var bestEvenness = Double.NEGATIVE_INFINITY
        var result: Result? = null
        for (sign in intArrayOf(1, -1)) {
            val z = DoubleArray(n) { sign * s[it] }
            val peaks = countPeaks(z, start, end, period.sec * FS)
            if (peaks.isEmpty()) continue
            val heights = DoubleArray(peaks.size) { z[peaks[it]] }
            val evenness = heights.average() / (sd(heights) + 0.3)
            if (evenness > bestEvenness) {
                bestEvenness = evenness
                val quality = period.strength * regularity(heights, peaks, period.sec * FS)
                result = Result(peaks.size, period.sec, source, quality)
            }
        }
        return result
    }

    /** Uniform 50 Hz grid with linear interpolation. */
    private fun resample(samples: List<Sample>, n: Int): Array<DoubleArray> {
        val t0 = samples.first().t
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
        return axes
    }

    /** Finds the stretch that repeats best, as start (inclusive) and end (exclusive) indexes. */
    private fun findLifting(axes: Array<DoubleArray>): Pair<Int, Int>? {
        val total = axes[0].size
        val step = FS.toInt() / SEARCH_HZ
        val n = (total + step - 1) / step
        val thin = Array(3) { k -> DoubleArray(n) { axes[k][it * step] } }
        // 1 s, coarser for recordings over a minute.
        val move = SEARCH_HZ * (n / (60 * SEARCH_HZ) + 1)
        val minLength = MIN_SEGMENT_SEC * SEARCH_HZ
        var best = 0.0
        var found: Pair<Int, Int>? = null
        for (a in 0 until n step move) {
            var b = a + minLength
            while (b < n + move) {
                val stop = min(b, n)
                b += move
                if (stop - a < minLength) continue
                val v = mainAxis(thin, a, stop) ?: continue
                val s = project(thin, v, a, stop)
                val mean = s.average()
                for (i in s.indices) s[i] -= mean
                val strength = findPeriod(s, SEARCH_HZ.toDouble()).strength
                val score = strength * (s.size / SEARCH_HZ.toDouble()).pow(LENGTH_POWER)
                if (score > best) {
                    best = score
                    found = a * step to min(stop * step, total)
                }
            }
        }
        return found
    }

    /** Direction of most movement: first principal component, by power iteration. */
    private fun mainAxis(axes: Array<DoubleArray>, start: Int, end: Int): DoubleArray? {
        val n = end - start
        val means = DoubleArray(3) { mean(axes[it], start, end) }
        val cov = Array(3) { r ->
            DoubleArray(3) { c ->
                var acc = 0.0
                for (i in start until end) acc += (axes[r][i] - means[r]) * (axes[c][i] - means[c])
                acc / n
            }
        }
        var v = doubleArrayOf(1.0, 1.0, 1.0)
        repeat(50) {
            val nv = DoubleArray(3) { r -> cov[r][0] * v[0] + cov[r][1] * v[1] + cov[r][2] * v[2] }
            val norm = sqrt(nv[0] * nv[0] + nv[1] * nv[1] + nv[2] * nv[2])
            if (norm < 1e-12) return null
            v = DoubleArray(3) { nv[it] / norm }
        }
        return v
    }

    private fun project(axes: Array<DoubleArray>, v: DoubleArray, start: Int, end: Int) =
        DoubleArray(end - start) {
            val i = start + it
            axes[0][i] * v[0] + axes[1][i] * v[1] + axes[2][i] * v[2]
        }

    /** Seconds per rep, and how well the signal repeats from 0 to 1. Both 0 if it doesn't. */
    private fun findPeriod(s: DoubleArray, fs: Double): Period {
        val n = s.size
        val lo = (MIN_PERIOD_SEC * fs).toInt()
        val hi = min((MAX_PERIOD_SEC * fs).toInt(), n / 2)
        if (hi <= lo + 1) return Period(0.0, 0.0)
        val r = DoubleArray(hi + 2)
        for (l in lo - 1..hi + 1) {
            var xy = 0.0
            var xx = 0.0
            var yy = 0.0
            for (i in 0 until n - l) {
                val x = s[i]
                val y = s[i + l]
                xy += x * y
                xx += x * x
                yy += y * y
            }
            r[l] = xy / sqrt(xx * yy + 1e-12)
        }
        val localMax = (lo..hi).filter { r[it] > r[it - 1] && r[it] >= r[it + 1] }
        val best = localMax.maxOfOrNull { r[it] } ?: 0.0
        if (best <= 0) return Period(0.0, 0.0)
        val lag = localMax.first { r[it] >= FIRST_PEAK_FRACTION * best }
        return Period(lag / fs, r[lag])
    }

    /** Counts reps inside the lifting part, then outwards while peaks keep the same size and rhythm. */
    private fun countPeaks(s: DoubleArray, start: Int, end: Int, period: Double): List<Int> {
        val minDist = (PEAK_DIST_FRACTION * period).toInt()
        val candidates = (1 until s.size - 1)
            .filter { s[it] > PEAK_THRESHOLD_SD && s[it] > s[it - 1] && s[it] >= s[it + 1] }
        val inside = ArrayList<Int>()
        for (c in candidates.filter { it in start until end }.sortedByDescending { s[it] }) {
            if (inside.all { abs(it - c) >= minDist }) inside.add(c)
        }
        if (inside.isEmpty()) return emptyList()
        val typical = median(inside.map { s[it] })
        val lowest = MIN_PEAK_FRACTION * typical
        val highest = MAX_PEAK_FRACTION * typical
        val kept = ArrayDeque(inside.filter { s[it] >= lowest }.sorted())
        for (d in intArrayOf(1, -1)) {
            while (true) {
                val edge = if (d > 0) kept.last() else kept.first()
                val next = candidates.filter {
                    val gap = d * (it - edge)
                    gap >= minDist && gap <= MAX_GAP_PERIODS * period && s[it] in lowest..highest
                }.maxByOrNull { s[it] } ?: break
                if (d > 0) kept.addLast(next) else kept.addFirst(next)
            }
        }
        return kept
    }

    /** 0 to 1: how even the peaks are in height and spacing. */
    private fun regularity(heights: DoubleArray, peaks: List<Int>, period: Double): Double {
        if (peaks.size < 2) return 0.0
        val gaps = DoubleArray(peaks.size - 1) { (peaks[it + 1] - peaks[it]) / period }
        val spacing = 1 / (1 + sd(gaps) + abs(median(gaps.toList()) - 1))
        return spacing / (1 + sd(heights) / heights.average())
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

    private fun mean(x: DoubleArray, start: Int, end: Int): Double {
        var acc = 0.0
        for (i in start until end) acc += x[i]
        return acc / (end - start)
    }

    private fun sd(x: DoubleArray): Double {
        val mean = x.average()
        return sqrt(x.sumOf { (it - mean) * (it - mean) } / x.size)
    }

    private fun median(x: List<Double>): Double {
        val sorted = x.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}
