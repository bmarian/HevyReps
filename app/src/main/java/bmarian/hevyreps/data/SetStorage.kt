package bmarian.hevyreps.data

import android.content.Context
import android.os.Build
import bmarian.hevyreps.sensors.rateHz
import bmarian.hevyreps.workout.Measured
import bmarian.hevyreps.workout.WorkExercise
import bmarian.hevyreps.workout.WorkSet
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

class SetStorage(context: Context) {
    private val dir = File(context.getExternalFilesDir(null), "sets")

    fun save(exercise: WorkExercise, set: WorkSet, measured: Measured, user: String?, startedAt: Instant) {
        val recording = measured.recording
        val counted = measured.reps
        val amount = if (exercise.kind.distance) "${set.meters ?: 0}m" else "${set.reps ?: 0}reps"
        val id = exercise.title.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{Nd}]+"), "_").trim('_')
        val folder = File(dir, id).apply { mkdirs() }
        val stamp = FILE_TIME.format(startedAt.atZone(ZoneId.systemDefault()))
        File(folder, "${stamp}_${id}_$amount.csv").bufferedWriter().use { out ->
            out.appendLine("# exercise=$id")
            out.appendLine("# exercise_name=${exercise.title}")
            out.appendLine("# labels=${user.orEmpty()}")
            if (exercise.kind.distance) {
                out.appendLine("# distance_m=${set.meters ?: 0}")
                out.appendLine("# estimated_m=${measured.meters}")
                out.appendLine("# estimated_steps=${measured.steps}")
            } else {
                out.appendLine("# actual_reps=${set.reps ?: 0}")
                if (exercise.perSide) out.appendLine("# per_side=true")
                out.appendLine("# estimated_reps=${counted.reps}")
                if (exercise.perSide) out.appendLine("# estimated_sides=${counted.sides.joinToString("+")}")
                out.appendLine("# estimate_source=${counted.source}")
                out.appendLine("# estimate_period_sec=${"%.2f".format(Locale.US, counted.periodSec)}")
            }
            out.appendLine("# started_at=${startedAt.truncatedTo(ChronoUnit.SECONDS)}")
            out.appendLine("# device=${Build.MANUFACTURER} ${Build.MODEL}")
            out.appendLine("# accel_hz=${"%.1f".format(Locale.US, recording.accel.rateHz)}")
            out.appendLine("# gyro_hz=${"%.1f".format(Locale.US, recording.gyro.rateHz)}")
            out.appendLine("sensor,t_ns,x,y,z")
            for (s in recording.accel) out.appendLine("a,${s.t},${s.x},${s.y},${s.z}")
            for (s in recording.gyro) out.appendLine("g,${s.t},${s.x},${s.y},${s.z}")
        }
    }
}
