package bmarian.hevyreps.reps

import kotlin.math.max
import kotlin.math.min

internal fun autocorrelation(x: DoubleArray, lag: Int): Double {
    var sum = 0.0
    for (i in 0 until x.size - lag) sum += x[i] * x[i + lag]
    return sum / (x.size - lag)
}

internal fun smooth(x: DoubleArray, window: Int): DoubleArray {
    val half = window / 2
    val sums = DoubleArray(x.size + 1)
    for (i in x.indices) sums[i + 1] = sums[i] + x[i]
    return DoubleArray(x.size) {
        val lo = max(0, it - half)
        val hi = min(x.size, it + half + 1)
        (sums[hi] - sums[lo]) / (hi - lo)
    }
}

internal fun centered(x: DoubleArray): DoubleArray {
    val mean = x.average()
    return DoubleArray(x.size) { x[it] - mean }
}
