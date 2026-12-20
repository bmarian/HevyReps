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

/**
 * Built-in exercises, in the order of the Hevy routines 1 to 4. Add a line here, or use
 * "Add exercise" on the watch.
 */
val DEFAULT_EXERCISES = listOf(
    // 1 · Bench
    Exercise("chest_press_machine", "Chest press machine"),
    Exercise("chest_supported_row", "Chest supported row"),
    Exercise("incline_dumbbell_press", "Incline dumbbell press"),
    Exercise("face_pull", "Face pull"),
    Exercise("bench_press", "Bench press"),
    Exercise("pec_fly", "Pec fly"),
    // 2 · Squat
    Exercise("hack_squat", "Hack squat"),
    Exercise("seated_leg_curl", "Seated leg curl"),
    Exercise("calf_press", "Calf press"),
    Exercise("crunch_machine", "Crunch machine"),
    // 3 · Overhead
    Exercise("overhead_press", "Overhead press"),
    Exercise("lat_pulldown", "Lat pulldown"),
    Exercise("triceps_pushdown", "Triceps pushdown"),
    Exercise("preacher_curl", "Preacher curl"),
    // 4 · Hinge
    Exercise("romanian_deadlift", "Romanian deadlift"),
    Exercise("bulgarian_split_squat", "Bulgarian split squat"),
    Exercise("not_lifting", "Not lifting", allowZeroReps = true),
)

/** Built-in set labels. Add a line here, or use "Add label" on the watch. */
val DEFAULT_LABELS = listOf(
    "High effort",
    "Uneven pace",
    "Mid-set pause",
    "Messy start/end",
    "Bad recording",
)
