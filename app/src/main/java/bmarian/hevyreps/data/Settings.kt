package bmarian.hevyreps.data

import android.content.Context
import androidx.core.content.edit

/** Labels and exercises typed in on the watch. Survives restarts. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Typed labels come first, since names get used on every set. */
    fun labels(): List<String> = (readList("labels") + DEFAULT_LABELS).distinctBy { it.lowercase() }

    fun addLabel(label: String) = appendTo("labels", label)

    fun exercises(): List<Exercise> =
        (DEFAULT_EXERCISES + readList("exercises").map { Exercise.custom(it) }).distinctBy { it.id }

    fun addExercise(name: String) = appendTo("exercises", name)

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
