package bmarian.hevyreps.data

import android.content.Context
import android.os.Build
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.rateHz
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

class SetStorage(context: Context) {
    private val dir = File(context.getExternalFilesDir(null), "sets")

    fun savedCount() = dir.walk().count { it.extension == "csv" }

    fun save(
        exercise: Exercise,
        labels: List<String>,
        actualReps: Int,
        estimate: RepCounter.Result,
        recording: Recording,
        startedAt: Instant,
        countShown: Boolean,
    ) {
        val folder = File(dir, exercise.id).apply { mkdirs() }
        val stamp = FILE_TIME.format(startedAt.atZone(ZoneId.systemDefault()))
        File(folder, "${stamp}_${exercise.id}_${actualReps}reps.csv").bufferedWriter().use { out ->
            out.appendLine("# exercise=${exercise.id}")
            out.appendLine("# exercise_name=${exercise.name}")
            out.appendLine("# labels=${labels.joinToString(";")}")
            out.appendLine("# actual_reps=$actualReps")
            out.appendLine("# estimated_reps=${estimate.reps}")
            out.appendLine("# estimate_source=${estimate.source}")
            out.appendLine("# estimate_period_sec=${"%.2f".format(Locale.US, estimate.periodSec)}")
            out.appendLine("# count_shown=$countShown")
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
