package bmarian.hevyreps.reps

import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.Sample
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Counts the reps of a finished set: learns what one rep looks like from the most periodic
// stretch, then finds every place in the recording that looks like it.
// Keep in sync with analysis/template_count.py, which explains each step.
object RepCounter {
    private const val FS = 50
    private const val SMOOTH = FS / 4
    private const val DRIFT = 5 * FS
    private const val WINDOW = 7 * FS
    private const val HOP = FS / 4
    private const val MIN_PERIOD = FS * 4 / 5
    private const val MAX_PERIOD = 4 * FS
    private const val MIN_LENGTH = 4 * FS
    private const val FIRST_PEAK_FRACTION = 0.8
    private const val MATCH_MIN = 0.8
    private val SIZE_RANGE = 0.45..2.5
    private const val MIN_GAP = 0.6
    private const val MAX_GAP = 2.2
    private const val NOISE_SLACK = 6.0
    private const val EXTEND_MIN = 0.5
    private val EXTEND_GAP = 0.7..1.3
    private val EXTEND_SIZE = 0.5..2.0
    private const val PHASES = 8
    private const val EDGE = 0.4

    data class Result(val reps: Int, val periodSec: Double, val source: String) {
        companion object {
            val NONE = Result(0, 0.0, "none")
        }
    }

    private class Stretch(val start: Int, val period: Int)

    // How well the template fits at each position, and the size of the movement relative to it
    private class Match(val score: DoubleArray, val size: DoubleArray)

    fun count(recording: Recording): Result {
        val smoothed = clean(recording) ?: return Result.NONE
        val stretch = periodicStretch(removeDrift(smoothed, DRIFT)) ?: return Result.NONE
        val period = stretch.period
        // A window of one period keeps setup movement from leaking into the first and last reps.
        val axes = removeDrift(smoothed, period)
        val weights = axisWeights(axes, stretch)
        if (weights.all { it == 0.0 }) return Result.NONE

        // A rep cut off by the start or end of the recording still counts if most of it is there.
        val edge = (EDGE * period).toInt()
        val counts = phaseTemplates(axes, weights, stretch).map { template ->
            val match = match(axes, template, weights, edge)
            extend(chain(pick(match, period), period), match, period).size
        }.sortedDescending()
        // The second highest, so that one odd template cannot raise the count
        return Result(counts[min(1, counts.lastIndex)], period.toDouble() / FS, "template")
    }

    // Both sensors on one 50 Hz grid and smoothed: gyro xyz, then accel xyz
    private fun clean(recording: Recording): List<DoubleArray>? {
        val sensors = listOf(recording.gyro, recording.accel)
        val present = sensors.filter { it.size >= 10 }
        if (present.isEmpty()) return null
        val from = present.minOf { it.first().t }
        val to = present.minOf { it.last().t }
        val n = ceil((to - from) / 1e9 * FS).toInt()
        if (n < MIN_LENGTH) return null
        return sensors.flatMap { samples ->
            if (samples.size < 10) List(3) { DoubleArray(n) }
            else resample(samples, from, n).map { smooth(smooth(centered(it), SMOOTH), SMOOTH) }
        }
    }

    private fun resample(samples: List<Sample>, from: Long, n: Int): List<DoubleArray> {
        val axes = List(3) { DoubleArray(n) }
        var j = 0
        for (i in 0 until n) {
            val t = from + i * 1_000_000_000L / FS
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

    private fun removeDrift(axes: List<DoubleArray>, window: Int) = axes.map { axis ->
        val drift = smooth(axis, window)
        DoubleArray(axis.size) { axis[it] - drift[it] }
    }

    // The window that repeats best, and the rep period in it
    private fun periodicStretch(axes: List<DoubleArray>): Stretch? {
        val lags = MIN_PERIOD until min(MAX_PERIOD, WINDOW / 2)
        var best = 0.0
        var found: Stretch? = null
        for (start in 0..axes[0].size - WINDOW step HOP) {
            val r = DoubleArray(lags.count())
            for (axis in axes) {
                val part = centered(axis.copyOfRange(start, start + WINDOW))
                val power = autocorrelation(part, 0) + 1e-12
                for (i in r.indices) r[i] += autocorrelation(part, lags.first + i) / power
            }
            val peaks = (1 until r.lastIndex).filter { r[it - 1] < r[it] && r[it] >= r[it + 1] }
            val top = peaks.maxOfOrNull { r[it] } ?: continue
            if (top > best) {
                best = top
                // The first strong lag, not a multiple of it
                val lag = lags.first + peaks.first { r[it] >= FIRST_PEAK_FRACTION * top }
                found = Stretch(start, lag)
            }
        }
        return found
    }

    // Axes that repeat inside the stretch count, the rest fade out.
    private fun axisWeights(axes: List<DoubleArray>, stretch: Stretch) = DoubleArray(axes.size) {
        val part = centered(axes[it].copyOfRange(stretch.start, stretch.start + WINDOW))
        val r = autocorrelation(part, stretch.period) / (autocorrelation(part, 0) + 1e-12)
        max(0.0, r) * max(0.0, r)
    }

    private fun autocorrelation(x: DoubleArray, lag: Int): Double {
        var sum = 0.0
        for (i in 0 until x.size - lag) sum += x[i] * x[i + lag]
        return sum / (x.size - lag)
    }

    // Normalized cross-correlation of the template at every position, summed over the axes
    // With edge > 0 the template also slides that far past both ends, compared on the part that overlaps.
    private fun match(
        axes: List<DoubleArray>,
        template: List<DoubleArray>,
        weights: DoubleArray,
        edge: Int = 0,
    ): Match {
        val length = template[0].size
        val positions = axes[0].size - length + 1 + 2 * edge
        val dot = DoubleArray(positions)
        val energy = DoubleArray(positions)
        val templateEnergy = DoubleArray(positions)
        for (k in axes.indices) {
            val weight = weights[k]
            if (weight == 0.0) continue
            val x = axes[k]
            val t = template[k]
            for (p in 0 until positions) {
                val start = p - edge
                val from = max(0, -start)
                val to = min(length, x.size - start)
                var sumX = 0.0
                var sumT = 0.0
                var squaresX = 0.0
                var squaresT = 0.0
                var product = 0.0
                for (i in from until to) {
                    val v = x[start + i]
                    val u = t[i]
                    sumX += v
                    sumT += u
                    squaresX += v * v
                    squaresT += u * u
                    product += v * u
                }
                val m = (to - from).toDouble()
                dot[p] += weight * (product - sumX * sumT / m)
                energy[p] += weight * max(0.0, squaresX - sumX * sumX / m)
                templateEnergy[p] += weight * max(0.0, squaresT - sumT * sumT / m)
            }
        }
        return Match(
            score = DoubleArray(positions) { dot[it] / (sqrt(energy[it] * templateEnergy[it]) + 1e-12) },
            size = DoubleArray(positions) { sqrt(energy[it] / (templateEnergy[it] + 1e-12)) },
        )
    }

    // Best matches first, each at least MIN_GAP periods from any kept one
    private fun pick(
        match: Match,
        period: Int,
        threshold: Double = MATCH_MIN,
        anySize: Boolean = false,
    ): List<Int> {
        val gap = (MIN_GAP * period).toInt()
        val kept = ArrayList<Int>()
        match.score.indices
            .filter { match.score[it] >= threshold && (anySize || match.size[it] in SIZE_RANGE) }
            .sortedByDescending { match.score[it] }
            .forEach { i -> if (kept.all { abs(i - it) >= gap }) kept.add(i) }
        return kept.sorted()
    }

    // Averages the reps in the stretch into one, starting at the quietest point of the cycle.
    private fun learnTemplate(axes: List<DoubleArray>, weights: DoubleArray, stretch: Stretch): List<DoubleArray> {
        val period = stretch.period
        val core = axes.map { it.copyOfRange(stretch.start, stretch.start + WINDOW) }
        var rep = cut(core, 0, period)
        for (round in 1..2) {
            val hits = pick(match(core, rep, weights), period, threshold = 0.3, anySize = true)
            if (hits.size < 2) break
            rep = average(hits.map { cut(core, it, period) })
        }

        val activity = DoubleArray(period) { i ->
            rep.indices.sumOf { k ->
                val step = rep[k][(i + 1) % period] - rep[k][i]
                weights[k] * step * step
            }
        }
        val cycles = smooth(activity + activity + activity, max(3, period / 8))
        val anchor = stretch.start + (0 until period).minBy { cycles[period + it] }

        val from = max(0, anchor - period)
        val rest = axes.map { it.copyOfRange(from, it.size) }
        val hits = pick(match(rest, cut(axes, anchor, period), weights), period, threshold = 0.5, anySize = true)
            .map { it + from }
            .filter { it in stretch.start - period..stretch.start + WINDOW }
        return if (hits.isEmpty()) cut(axes, anchor, period) else average(hits.map { cut(axes, it, period) })
    }

    // The typical rep, cut at several points of the cycle: a set can start and end anywhere
    // in it, and a template cut elsewhere misses the first or last rep.
    private fun phaseTemplates(
        axes: List<DoubleArray>,
        weights: DoubleArray,
        stretch: Stretch,
    ): List<List<DoubleArray>> {
        val period = stretch.period
        val match = match(axes, learnTemplate(axes, weights, stretch), weights)
        val hits = pick(match, period, anySize = true)
            .filter { it in stretch.start - period..stretch.start + WINDOW }
            .ifEmpty { listOf(match.score.indices.maxBy { match.score[it] }) }
        return (0 until PHASES).mapNotNull { phase ->
            hits.map { it + phase * period / PHASES }
                .filter { it + period <= axes[0].size }
                .map { cut(axes, it, period) }
                .takeIf { it.isNotEmpty() }
                ?.let(::average)
        }
    }

    // The longest run without a long gap, so lone matches in setup and racking do not count
    private fun chain(hits: List<Int>, period: Int): List<Int> {
        val runs = ArrayList<ArrayList<Int>>()
        for (hit in hits) {
            if (runs.isEmpty() || hit - runs.last().last() > MAX_GAP * period) runs.add(ArrayList())
            runs.last().add(hit)
        }
        return runs.maxByOrNull { it.size } ?: emptyList()
    }

    // Adds reps at both ends while they keep the rhythm and size. The noisier the run's own
    // matches are, the weaker the added ones may be.
    private fun extend(run: List<Int>, match: Match, period: Int): List<Int> {
        if (run.isEmpty()) return run
        val typical = median(run.map { match.size[it] })
        val cutoff = (1 - NOISE_SLACK * (1 - median(run.map { match.score[it] }))).coerceIn(EXTEND_MIN, MATCH_MIN)
        val near = EXTEND_GAP.start * period
        val far = EXTEND_GAP.endInclusive * period

        fun next(from: Double, to: Double): Int? {
            val lo = max(0, from.toInt())
            val hi = min(match.score.size, max(0, to.toInt()))
            if (hi - lo < 3) return null
            val i = (lo until hi).maxBy { match.score[it] }
            val isPeak = i > lo && i < hi - 1
            return i.takeIf { isPeak && match.score[i] >= cutoff && match.size[i] / typical in EXTEND_SIZE }
        }

        val reps = ArrayDeque(run)
        while (true) reps.addFirst(next(reps.first() - far, reps.first() - near) ?: break)
        while (true) reps.addLast(next(reps.last() + near, reps.last() + far) ?: break)
        return reps
    }

    private fun cut(axes: List<DoubleArray>, start: Int, length: Int) =
        axes.map { it.copyOfRange(start, start + length) }

    private fun average(reps: List<List<DoubleArray>>) = reps[0].indices.map { k ->
        DoubleArray(reps[0][k].size) { i -> reps.sumOf { it[k][i] } / reps.size }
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

    private fun median(x: List<Double>): Double {
        val sorted = x.sorted()
        return (sorted[(x.size - 1) / 2] + sorted[x.size / 2]) / 2
    }
}
