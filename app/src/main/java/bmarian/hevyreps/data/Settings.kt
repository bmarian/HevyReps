package bmarian.hevyreps.data

import android.content.Context
import androidx.core.content.edit

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val labels get() = (read("labels") + DEFAULT_LABELS).distinctBy { it.lowercase() }

    // Custom labels are mostly names, so they stay ticked between sets.
    var stickyLabels: Set<String>
        get() = read("sticky_labels").toSet()
        set(value) = write("sticky_labels", value - DEFAULT_LABELS.toSet())

    // Hides the watch's count, so it can't sway the real one we type in.
    var testMode: Boolean
        get() = prefs.getBoolean("test_mode", true)
        set(value) = prefs.edit { putBoolean("test_mode", value) }

    fun addLabel(label: String) = write("labels", read("labels") + label)

    fun exercises(day: TrainingDay) =
        (day.exercises + read("exercises_${day.id}").map { Exercise(it) }).distinctBy { it.id }

    fun addExercise(day: TrainingDay, name: String) {
        val key = "exercises_${day.id}"
        write(key, read(key) + name)
    }

    private fun read(key: String) =
        prefs.getString(key, null).orEmpty().split("\n").filter { it.isNotBlank() }

    private fun write(key: String, values: Collection<String>) =
        prefs.edit { putString(key, values.joinToString("\n")) }
}
