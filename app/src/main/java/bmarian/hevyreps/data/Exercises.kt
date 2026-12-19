package bmarian.hevyreps.data

/** Exercises baked into the proof of concept. `id` goes into each recording's file name. */
data class Exercise(val id: String, val name: String)

val POC_EXERCISES = listOf(
    Exercise("bicep_curl", "Bicep curl"),
    Exercise("shoulder_press", "Shoulder press"),
    Exercise("bench_press", "Bench press"),
    Exercise("squat", "Squat"),
    Exercise("bent_over_row", "Bent-over row"),
    Exercise("lateral_raise", "Lateral raise"),
)
