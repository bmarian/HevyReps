package bmarian.hevyreps.data

import java.util.Locale

/**
 * `id` goes into each recording's file name.
 * `allowZeroReps` is for recordings where nothing should be counted.
 */
data class Exercise(val id: String, val name: String, val allowZeroReps: Boolean = false) {
    companion object {
        /** An exercise typed in on the watch. */
        fun custom(name: String): Exercise {
            val id = name.lowercase(Locale.ROOT)
                .map { if (it.isLetterOrDigit()) it else '_' }
                .joinToString("")
                .trim('_')
            return Exercise(id.ifEmpty { "custom" }, name)
        }
    }
}

/** Built-in exercises. Add a line here, or use "Add exercise" on the watch. */
val DEFAULT_EXERCISES = listOf(
    Exercise("lat_pulldown", "Lat pulldown"),
    Exercise("face_pull", "Face pull"),
    Exercise("overhead_press", "Overhead press"),
    Exercise("bench_press", "Bench press"),
    Exercise("chest_press_machine", "Chest press machine"),
    Exercise("romanian_deadlift", "Romanian deadlift"),
    Exercise("hack_squat", "Hack squat"),
    Exercise("seated_leg_curl", "Seated leg curl"),
    Exercise("not_lifting", "Not lifting", allowZeroReps = true),
)

/** Built-in set labels. Add a line here, or use "Add label" on the watch. */
val DEFAULT_LABELS = listOf(
    "Uneven pace",
    "Mid-set pause",
    "Messy start/end",
    "Bad recording",
)
