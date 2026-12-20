package bmarian.hevyreps.data

import android.content.Context
import android.os.Build
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Saves each labeled set as a CSV, in a folder per exercise, under the app's external files folder:
 *   /sdcard/Android/data/bmarian.hevyreps/files/sets/<exercise>/
 * POC_README.md says how to copy them off the watch.
 */
class SetStorage(context: Context) {
    private val dir: File = File(context.getExternalFilesDir(null), "sets").apply { mkdirs() }

    fun savedCount(): Int = dir.walk().count { it.extension == "csv" }

    fun save(
        exercise: Exercise,
        labels: List<String>,
        actualReps: Int,
        estimate: RepCounter.Result,
        recording: Recording,
        startedAtMillis: Long,
    ): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAtMillis))
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(startedAtMillis))
        val folder = File(dir, exercise.id).apply { mkdirs() }
        val file = File(folder, "${stamp}_${exercise.id}_${actualReps}reps.csv")
        file.bufferedWriter().use { out ->
            out.appendLine("# exercise=${exercise.id}")
            out.appendLine("# exercise_name=${exercise.name}")
            out.appendLine("# labels=${labels.joinToString(";")}")
            out.appendLine("# actual_reps=$actualReps")
            out.appendLine("# estimated_reps=${estimate.reps}")
            out.appendLine("# estimate_source=${estimate.source}")
            out.appendLine("# estimate_period_sec=${"%.2f".format(Locale.US, estimate.periodSec)}")
            out.appendLine("# started_at=$iso")
            out.appendLine("# device=${Build.MANUFACTURER} ${Build.MODEL}")
            out.appendLine("# accel_hz=${"%.1f".format(Locale.US, recording.rateHz(recording.accel))}")
            out.appendLine("# gyro_hz=${"%.1f".format(Locale.US, recording.rateHz(recording.gyro))}")
            out.appendLine("sensor,t_ns,x,y,z")
            for (s in recording.accel) out.appendLine("a,${s.t},${s.x},${s.y},${s.z}")
            for (s in recording.gyro) out.appendLine("g,${s.t},${s.x},${s.y},${s.z}")
        }
        return file
    }
}
