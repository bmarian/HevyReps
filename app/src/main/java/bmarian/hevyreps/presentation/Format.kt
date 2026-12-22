package bmarian.hevyreps.presentation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.WorkSet
import java.text.DecimalFormat
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

val Icons.Filled.Minus by lazy {
    materialIcon(name = "Filled.Minus") {
        materialPath {
            moveTo(19f, 13f)
            horizontalLineTo(5f)
            verticalLineToRelative(-2f)
            horizontalLineToRelative(14f)
            close()
        }
    }
}

private const val LB_PER_KG = 2.20462262

class Units(unit: String) {
    private val lb = unit == "lbs"
    val label = if (lb) "lb" else "kg"
    val step = if (lb) 5.0 else 1.0

    fun show(kg: Double) = if (lb) kg * LB_PER_KG else kg

    fun kg(value: Double) = if (lb) value / LB_PER_KG else value

    fun format(kg: Double?) = "${kg?.let { number(show(it)) } ?: "–"} $label"
}

fun count(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"

fun number(x: Double): String = DecimalFormat("0.##").format(x)

fun clock(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun clock(seconds: Int?) = clock((seconds ?: 0).toLong())

fun WorkSet.summary(kind: Kind, units: Units): String {
    val weight = units.format(weightKg)
    val reps = "× $repText"
    val loaded = (weightKg ?: 0.0) > 0
    return when (kind) {
        Kind.WEIGHT_REPS -> "$weight $reps"
        Kind.REPS -> reps
        Kind.ADDED_WEIGHT -> if (loaded) "+$weight $reps" else reps
        Kind.ASSISTED -> if (loaded) "−$weight $reps" else reps
        Kind.DURATION -> clock(seconds)
        Kind.WEIGHT_DURATION -> "$weight · ${clock(seconds)}"
        Kind.OTHER -> "Not supported"
    }
}

fun typeName(type: String) = when (type) {
    "warmup" -> "Warm-up"
    "failure" -> "Failure"
    "dropset" -> "Drop set"
    else -> "Normal"
}

fun nextType(type: String) = when (type) {
    "normal" -> "warmup"
    "warmup" -> "failure"
    "failure" -> "dropset"
    else -> "normal"
}

fun setName(type: String, index: Int) = "${if (type == "normal") "Set" else typeName(type)} ${index + 1}"

fun day(iso: String?): String? {
    val start = runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()) }.getOrNull()
        ?: return null
    val days = ChronoUnit.DAYS.between(start.toLocalDate(), LocalDate.now())
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> start.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
        else -> start.format(DateTimeFormatter.ofPattern("d MMM"))
    }
}
