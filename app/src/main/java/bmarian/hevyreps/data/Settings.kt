package bmarian.hevyreps.data

import android.content.Context
import androidx.core.content.edit

/** Labels and exercises typed in on the watch. Survives restarts. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Typed labels come first, since names get used on every set. */
    fun labels(): List<String> = (readList("labels") + DEFAULT_LABELS).distinctBy { it.lowercase() }

    /** Typed labels, mostly names, stay ticked from set to set. Built-in ones start unticked. */
    var stickyLabels: Set<String>
        get() = readList("sticky_labels").toSet()
        set(value) = prefs.edit { putString("sticky_labels", (value - DEFAULT_LABELS.toSet()).joinToString("\n")) }

    fun addLabel(label: String) = appendTo("labels", label)

    fun exercises(day: TrainingDay): List<Exercise> =
        (day.exercises + readList("exercises_${day.id}").map { Exercise.custom(it) }).distinctBy { it.id }

    fun addExercise(day: TrainingDay, name: String) = appendTo("exercises_${day.id}", name)

    private fun readList(key: String): List<String> =
        prefs.getString(key, null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    private fun appendTo(key: String, value: String) =
        prefs.edit { putString(key, (readList(key) + value).joinToString("\n")) }

    companion object {
        /** Keeps typed text safe for the one-line CSV headers, where ";" separates labels. */
        fun clean(text: String): String =
            text.replace(Regex("[;\\s]+"), " ").trim().take(30).trim()
    }
}
