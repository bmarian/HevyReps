package bmarian.hevyreps.workout

import bmarian.hevyreps.hevy.int
import bmarian.hevyreps.hevy.number
import bmarian.hevyreps.hevy.objects
import bmarian.hevyreps.hevy.text
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

enum class Kind(val weight: Boolean, val reps: Boolean, val timed: Boolean) {
    WEIGHT_REPS(true, true, false),
    REPS(false, true, false),
    ADDED_WEIGHT(true, true, false),
    ASSISTED(true, true, false),
    DURATION(false, false, true),
    WEIGHT_DURATION(true, false, true),
    OTHER(false, false, false);

    companion object {
        fun of(type: String?) = when (type) {
            null -> null
            "weight_reps" -> WEIGHT_REPS
            "reps_only" -> REPS
            "bodyweight_reps" -> ADDED_WEIGHT
            "bodyweight_assisted_reps" -> ASSISTED
            "duration" -> DURATION
            "weight_duration" -> WEIGHT_DURATION
            else -> OTHER
        }
    }
}

data class WorkSet(
    val type: String = "normal",
    val weightKg: Double? = null,
    val reps: Int? = null,
    val seconds: Int? = null,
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
    val counted get() = exercises.flatMap { it.sets }.filter { it.done && it.counted != null }
}

fun Workout.setAt(c: Cursor) = exercises[c.ex].sets[c.set]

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
    val c = cursor
    val fine = c != null && exercises.getOrNull(c.ex)?.open == true &&
        exercises[c.ex].sets.getOrNull(c.set)?.done == false
    return if (fine) this else copy(cursor = next(c?.ex ?: 0))
}

fun Workout.log(set: WorkSet, now: Long, defaultRest: Int): Workout {
    val c = cursor ?: return this
    val logged = withSet(c, set.copy(done = true)).copy(phase = Phase.READY, draft = null, setStartedAt = null)
    val next = logged.next(c.ex, after = c.ex)
    val sameRound = next != null && next.ex in group(c.ex) && next.ex > c.ex
    val rest = exercises[c.ex].restSeconds ?: defaultRest
    return if (next == null || sameRound || rest <= 0) logged.copy(cursor = next)
    else logged.copy(cursor = next, phase = Phase.REST, restSeconds = rest, restEndsAt = now + rest * 1000L)
}

fun Workout.endRest() = if (phase == Phase.REST) copy(phase = Phase.READY, restEndsAt = null) else this

fun Workout.focus(i: Int) = exercises[i].sets.indexOfFirst { !it.done }
    .takeIf { it >= 0 && exercises[i].open }
    ?.let { copy(cursor = Cursor(i, it), phase = Phase.READY, restEndsAt = null) } ?: this

fun Workout.addSet(i: Int) = withExercise(i) { e ->
    val copy = (e.sets.lastOrNull() ?: WorkSet()).copy(done = false, counted = null)
    e.copy(sets = e.sets + copy, skipped = false)
}.fixCursor()

fun Workout.removeSet(c: Cursor) = withExercise(c.ex) { e ->
    e.copy(sets = e.sets.filterIndexed { i, _ -> i != c.set })
}.let { if (cursor?.ex == c.ex) it.copy(cursor = null) else it }.fixCursor()

fun Workout.toggleSkip(i: Int) = withExercise(i) { it.copy(skipped = !it.skipped) }.fixCursor()

fun Workout.toHevy(endedAt: Long): JSONObject {
    val list = JSONArray()
    for (e in exercises) {
        val sets = e.sets.filter { it.done }
        if (sets.isEmpty()) continue
        list.put(
            JSONObject()
                .put("exercise_template_id", e.templateId)
                .put("superset_id", e.supersetId ?: JSONObject.NULL)
                .put("notes", e.notes ?: JSONObject.NULL)
                .put("sets", JSONArray(sets.map { s ->
                    JSONObject()
                        .put("type", s.type)
                        .put("weight_kg", if (e.kind.weight) s.weightKg ?: 0.0 else JSONObject.NULL)
                        .put("reps", if (e.kind.reps) s.reps ?: 0 else JSONObject.NULL)
                        .put("duration_seconds", if (e.kind.timed) s.seconds ?: 0 else JSONObject.NULL)
                }))
        )
    }
    return JSONObject().put(
        "workout", JSONObject()
            .put("title", title)
            .put("start_time", iso(startedAt))
            .put("end_time", iso(endedAt))
            .put("is_private", hidden)
            .put("exercises", list)
    )
}

private fun iso(ms: Long) = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

fun Workout.json(): JSONObject = JSONObject()
    .put("title", title)
    .put("startedAt", startedAt)
    .put("exercises", JSONArray(exercises.map { it.json() }))
    .putOpt("cursor", cursor?.let { JSONObject().put("ex", it.ex).put("set", it.set) })
    .put("phase", phase.name)
    .putOpt("setStartedAt", setStartedAt)
    .putOpt("draft", draft?.json())
    .putOpt("restEndsAt", restEndsAt)
    .put("restSeconds", restSeconds)
    .put("countReps", countReps)
    .put("hidden", hidden)

fun workout(j: JSONObject) = Workout(
    title = j.getString("title"),
    startedAt = j.getLong("startedAt"),
    exercises = j.objects("exercises").map(::workExercise),
    cursor = j.optJSONObject("cursor")?.let { Cursor(it.getInt("ex"), it.getInt("set")) },
    phase = Phase.valueOf(j.getString("phase")),
    setStartedAt = if (j.isNull("setStartedAt")) null else j.getLong("setStartedAt"),
    draft = j.optJSONObject("draft")?.let(::workSet),
    restEndsAt = if (j.isNull("restEndsAt")) null else j.getLong("restEndsAt"),
    restSeconds = j.optInt("restSeconds"),
    countReps = j.optBoolean("countReps", true),
    hidden = j.optBoolean("hidden"),
)

private fun WorkExercise.json() = JSONObject()
    .put("templateId", templateId)
    .put("title", title)
    .put("kind", kind.name)
    .putOpt("rest", restSeconds)
    .putOpt("superset", supersetId)
    .putOpt("notes", notes)
    .put("sets", JSONArray(sets.map { it.json() }))
    .put("last", JSONArray(last.map { it.json() }))
    .put("skipped", skipped)

private fun workExercise(j: JSONObject) = WorkExercise(
    templateId = j.getString("templateId"),
    title = j.getString("title"),
    kind = Kind.valueOf(j.getString("kind")),
    restSeconds = j.int("rest"),
    supersetId = j.int("superset"),
    notes = j.text("notes"),
    sets = j.objects("sets").map(::workSet),
    last = j.objects("last").map(::workSet),
    skipped = j.optBoolean("skipped"),
)

private fun WorkSet.json() = JSONObject()
    .put("type", type)
    .putOpt("weight", weightKg)
    .putOpt("reps", reps)
    .putOpt("seconds", seconds)
    .putOpt("range", repRange)
    .put("done", done)
    .putOpt("counted", counted)

private fun workSet(j: JSONObject) = WorkSet(
    type = j.optString("type", "normal"),
    weightKg = j.number("weight"),
    reps = j.int("reps"),
    seconds = j.int("seconds"),
    repRange = j.text("range"),
    done = j.optBoolean("done"),
    counted = j.int("counted"),
)
