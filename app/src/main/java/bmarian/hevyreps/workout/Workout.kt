package bmarian.hevyreps.workout

enum class Kind(
    val weight: Boolean = false,
    val reps: Boolean = false,
    val timed: Boolean = false,
    val distance: Boolean = false,
) {
    WEIGHT_REPS(weight = true, reps = true),
    REPS(reps = true),
    ADDED_WEIGHT(weight = true, reps = true),
    ASSISTED(weight = true, reps = true),
    DURATION(timed = true),
    WEIGHT_DURATION(weight = true, timed = true),
    DISTANCE(timed = true, distance = true),
    CARRY(weight = true, distance = true),
    OTHER;

    companion object {
        fun of(type: String?) = when (type) {
            null -> null
            "weight_reps" -> WEIGHT_REPS
            "reps_only" -> REPS
            "bodyweight_reps" -> ADDED_WEIGHT
            "bodyweight_assisted_reps" -> ASSISTED
            "duration" -> DURATION
            "weight_duration" -> WEIGHT_DURATION
            "distance_duration" -> DISTANCE
            "short_distance_weight" -> CARRY
            else -> OTHER
        }
    }
}

data class WorkSet(
    val type: String = "normal",
    val weightKg: Double? = null,
    val reps: Int? = null,
    val seconds: Int? = null,
    val meters: Int? = null,
    val repRange: String? = null,
    val done: Boolean = false,
    val counted: Int? = null,
) {
    val targetReps get() = reps ?: repRange?.substringAfter('–')?.toIntOrNull()
    val repText get() = reps?.toString() ?: repRange ?: "–"
}

data class WorkExercise(
    val templateId: String,
    val title: String,
    val kind: Kind,
    val restSeconds: Int?,
    val supersetId: Int?,
    val notes: String?,
    val sets: List<WorkSet>,
    val last: List<WorkSet> = emptyList(),
    val skipped: Boolean = false,
    val perSide: Boolean = false,
) {
    val doneCount get() = sets.count { it.done }
    val open get() = !skipped && kind != Kind.OTHER && sets.any { !it.done }
}

data class Cursor(val ex: Int, val set: Int)

enum class Phase { READY, LIFTING, LOGGING, REST }

data class Workout(
    val title: String,
    val startedAt: Long,
    val exercises: List<WorkExercise>,
    val cursor: Cursor?,
    val phase: Phase = Phase.READY,
    val setStartedAt: Long? = null,
    val draft: WorkSet? = null,
    val restEndsAt: Long? = null,
    val restSeconds: Int = 0,
    val countReps: Boolean = true,
    val hidden: Boolean = false,
) {
    val doneSets get() = exercises.sumOf { it.doneCount }
    val totalSets get() = exercises.filter { !it.skipped }.sumOf { it.sets.size }
    val skippedSets get() = exercises.filter { !it.skipped && it.kind != Kind.OTHER }.sumOf { e -> e.sets.count { !it.done } }
    val volumeKg get() = exercises.filter { it.kind == Kind.WEIGHT_REPS || it.kind == Kind.ADDED_WEIGHT }
        .sumOf { e -> e.sets.filter { it.done }.sumOf { (it.weightKg ?: 0.0) * (it.reps ?: 0) } }
    val buzzAt: Long? get() = when (phase) {
        Phase.REST -> restEndsAt
        Phase.LIFTING -> cursor?.let { c ->
            val set = exercises[c.ex].sets[c.set]
            val seconds = set.seconds.takeIf { exercises[c.ex].kind.timed && (set.meters ?: 0) == 0 } ?: 0
            setStartedAt?.plus(seconds * 1000L).takeIf { seconds > 0 }
        }
        else -> null
    }
    val counted get() = exercises.flatMap { it.sets }.filter { it.done && it.counted != null }
}

fun Workout.withExercise(i: Int, change: (WorkExercise) -> WorkExercise) =
    copy(exercises = exercises.toMutableList().also { it[i] = change(it[i]) })

fun Workout.withSet(c: Cursor, set: WorkSet) =
    withExercise(c.ex) { e -> e.copy(sets = e.sets.toMutableList().also { it[c.set] = set }) }

fun Workout.group(i: Int): IntRange {
    val id = exercises[i].supersetId ?: return i..i
    var from = i
    var to = i
    while (from > 0 && exercises[from - 1].supersetId == id) from--
    while (to < exercises.lastIndex && exercises[to + 1].supersetId == id) to++
    return from..to
}

// Supersets take turns: the exercise with the fewest sets done goes next
fun Workout.next(from: Int, after: Int? = null): Cursor? {
    for (k in (from until exercises.size) + (0 until from)) {
        val open = group(k).filter { exercises[it].open }
        if (open.isEmpty()) continue
        val fewest = open.minOf { exercises[it].doneCount }
        val tied = open.filter { exercises[it].doneCount == fewest }
        val pick = tied.firstOrNull { after != null && it > after } ?: tied.first()
        return Cursor(pick, exercises[pick].sets.indexOfFirst { !it.done })
    }
    return null
}

fun Workout.fixCursor(): Workout {
    val c = cursor ?: return copy(cursor = next(0))
    val e = exercises[c.ex]
    return if (e.open && e.sets.getOrNull(c.set)?.done == false) this else copy(cursor = next(c.ex))
}

fun Workout.log(set: WorkSet, now: Long, defaultRest: Int): Workout {
    val c = cursor ?: return this
    val logged = withSet(c, set.copy(done = true)).copy(phase = Phase.READY, draft = null, setStartedAt = null)
    val next = logged.next(c.ex, after = c.ex)
    val rest = exercises[c.ex].restSeconds ?: defaultRest
    val midSuperset = next != null && next.ex > c.ex && next.ex in group(c.ex)
    if (next == null || midSuperset || rest <= 0) return logged.copy(cursor = next)
    return logged.copy(cursor = next, phase = Phase.REST, restSeconds = rest, restEndsAt = now + rest * 1000L)
}

fun Workout.endRest() = if (phase == Phase.REST) copy(phase = Phase.READY, restEndsAt = null) else this

fun Workout.focus(i: Int): Workout {
    val e = exercises[i]
    if (!e.open) return this
    return copy(cursor = Cursor(i, e.sets.indexOfFirst { !it.done }), phase = Phase.READY, restEndsAt = null)
}

fun Workout.addSet(i: Int) = withExercise(i) { e ->
    val last = e.sets.lastOrNull() ?: WorkSet()
    e.copy(sets = e.sets + last.copy(done = false, counted = null), skipped = false)
}.fixCursor()

fun Workout.removeSet(c: Cursor): Workout {
    val left = withExercise(c.ex) { e -> e.copy(sets = e.sets.filterIndexed { i, _ -> i != c.set }) }
    return if (cursor?.ex == c.ex) left.copy(cursor = left.next(c.ex)) else left
}

fun Workout.toggleSkip(i: Int) = withExercise(i) { it.copy(skipped = !it.skipped) }.fixCursor()
