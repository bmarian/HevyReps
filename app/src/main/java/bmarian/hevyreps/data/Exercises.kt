package bmarian.hevyreps.data

import java.util.Locale

data class Exercise(val name: String) {
    val id = name.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{Nd}]+"), "_")
        .trim('_')
        .ifEmpty { "custom" }
}

class TrainingDay(val id: String, val name: String, vararg exercises: String) {
    val exercises = exercises.map { Exercise(it) }
}

val TRAINING_DAYS = listOf(
    TrainingDay("custom", "Custom"),
    TrainingDay(
        "bench", "1 · Bench",
        "Chest press machine",
        "Chest supported row",
        "Incline dumbbell press",
        "Face pull",
        "Bench press",
        "Pec fly",
    ),
    TrainingDay(
        "squat", "2 · Squat",
        "Hack squat",
        "Seated leg curl",
        "Calf press",
        "Crunch machine",
    ),
    TrainingDay(
        "overhead", "3 · Overhead",
        "Military press",
        "Lat pulldown",
        "Triceps pushdown",
        "Preacher curl",
    ),
    TrainingDay(
        "hinge", "4 · Hinge",
        "Romanian deadlift",
        "Bulgarian split squat",
    ),
)

val NOT_LIFTING = Exercise("Not lifting")

val DEFAULT_LABELS = listOf(
    "High effort",
    "Uneven pace",
    "Mid-set pause",
    "Messy start/end",
    "Bad recording",
)
