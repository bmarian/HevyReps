package bmarian.hevyreps.workout

import bmarian.hevyreps.hevy.int
import bmarian.hevyreps.hevy.long
import bmarian.hevyreps.hevy.number
import bmarian.hevyreps.hevy.objects
import bmarian.hevyreps.hevy.text
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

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
                        .put("distance_meters", if (e.kind.distance) s.meters ?: 0 else JSONObject.NULL)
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
    setStartedAt = j.long("setStartedAt"),
    draft = j.optJSONObject("draft")?.let(::workSet),
    restEndsAt = j.long("restEndsAt"),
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
    .put("perSide", perSide)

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
    perSide = j.optBoolean("perSide"),
)

private fun WorkSet.json() = JSONObject()
    .put("type", type)
    .putOpt("weight", weightKg)
    .putOpt("reps", reps)
    .putOpt("seconds", seconds)
    .putOpt("meters", meters)
    .putOpt("range", repRange)
    .put("done", done)
    .putOpt("counted", counted)

private fun workSet(j: JSONObject) = WorkSet(
    type = j.optString("type", "normal"),
    weightKg = j.number("weight"),
    reps = j.int("reps"),
    seconds = j.int("seconds"),
    meters = j.int("meters"),
    repRange = j.text("range"),
    done = j.optBoolean("done"),
    counted = j.int("counted"),
)
