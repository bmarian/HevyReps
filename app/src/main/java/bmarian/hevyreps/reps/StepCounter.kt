package bmarian.hevyreps.reps

import bmarian.hevyreps.sensors.Sample
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Counts steps from the bounce in the size of the acceleration, whatever way the wrist is turned.
// Keep in sync with analysis/analyze.py.
object StepCounter {
    private const val FS = 50
    private const val WINDOW = 4 * FS
    private const val HOP = FS / 2
    private val LAGS = 14 until 71
    private const val MAX_STEP_LAG = 38 // longer is a full stride, two steps
    private const val STEP_MATCH = 0.2
    private const val MIN_BOUNCE = 0.4

    fun count(accel: List<Sample>): Int {
        if (accel.size < 10) return 0
        val size = resample(accel)
        val fast = smooth(size, 5)
        val slow = smooth(size, FS)
        val bounce = DoubleArray(size.size) { fast[it] - slow[it] }
        if (bounce.size < WINDOW) return 0
        return (0..bounce.size - HOP step HOP).sumOf { now ->
            val near = centered(bounce.copyOfRange(max(0, now - HOP / 2), min(bounce.size, now + HOP + HOP / 2)))
            if (sqrt(autocorrelation(near, 0)) < MIN_BOUNCE) return@sumOf 0.0
            val start = (now + HOP / 2 - WINDOW / 2).coerceIn(0, bounce.size - WINDOW)
            stepsPerSecond(centered(bounce.copyOfRange(start, start + WINDOW))) * HOP / FS
        }.roundToInt()
    }

    private fun stepsPerSecond(part: DoubleArray): Double {
        val power = autocorrelation(part, 0)
        val r = LAGS.map { autocorrelation(part, it) / (power + 1e-12) }
        val peaks = (1 until r.lastIndex).filter { r[it - 1] < r[it] && r[it] >= r[it + 1] }
        val top = peaks.maxOfOrNull { r[it] } ?: return 0.0
        if (top < STEP_MATCH) return 0.0
        val lag = LAGS.first + peaks.first { r[it] >= 0.5 * top }
        return if (lag <= MAX_STEP_LAG) FS.toDouble() / lag else 2.0 * FS / lag
    }

    private fun resample(accel: List<Sample>): DoubleArray {
        val from = accel.first().t
        val n = ((accel.last().t - from) * FS / 1_000_000_000L).toInt()
        var j = 0
        return DoubleArray(n) { i ->
            val t = from + i * 1_000_000_000L / FS
            while (j < accel.size - 2 && accel[j + 1].t < t) j++
            val a = accel[j]
            val b = accel[j + 1]
            val f = if (b.t <= a.t) 0.0 else ((t - a.t).toDouble() / (b.t - a.t)).coerceIn(0.0, 1.0)
            norm(a) + (norm(b) - norm(a)) * f
        }
    }

    private fun norm(s: Sample) = sqrt(s.x.toDouble() * s.x + s.y.toDouble() * s.y + s.z.toDouble() * s.z)
}
