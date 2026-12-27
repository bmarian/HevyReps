package bmarian.hevyreps.hevy

import android.content.Context
import bmarian.hevyreps.data.Settings
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.WorkExercise
import bmarian.hevyreps.workout.WorkSet
import bmarian.hevyreps.workout.Workout
import bmarian.hevyreps.workout.next
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private val PER_SIDE =
    Regex("split squat|unilateral|(single|one)[ -](arm|leg)|(per|each) (arm|leg|side)", RegexOption.IGNORE_CASE)

data class PlanExercise(
    val templateId: String,
    val title: String,
    val restSeconds: Int?,
    val supersetId: Int?,
    val notes: String?,
    val sets: List<WorkSet>,
)

data class Plan(
    val id: String,
    val title: String,
    val folderId: Int?,
    val routineId: String?,
    val startTime: String?,
    val exercises: List<PlanExercise>,
)

data class Shelf(val groups: List<Pair<String, List<Plan>>>, val recent: List<Plan>)

class Library(context: Context, private val api: HevyApi, private val settings: Settings) {
    private val dir = File(context.filesDir, "hevy").apply { mkdirs() }

    fun shelf(): Shelf? {
        val routines = read("routines")?.map(::plan)?.sortedBy { it.title.lowercase() } ?: return null
        val folders = read("folders").orEmpty().sortedBy { it.optInt("index") }
        val ids = folders.map { it.optInt("id") }
        val groups = folders.map { f -> f.optString("title") to routines.filter { it.folderId == f.optInt("id") } } +
            listOf("My routines" to routines.filter { it.folderId !in ids })
        return Shelf(groups.filter { it.second.isNotEmpty() }, read("recent").orEmpty().map(::plan))
    }

    suspend fun refresh(): Shelf = coroutineScope {
        val routines = async { api.all("/routines", "routines") }
        val folders = async { api.all("/routine_folders", "routine_folders") }
        val recent = async { api.get("/workouts?page=1&pageSize=5").objects("workouts") }
        val user = async { api.get("/user/info").optJSONObject("data") }
        write("routines", routines.await())
        write("folders", folders.await())
        write("recent", recent.await())
        user.await()?.let { u ->
            u.text("weight_unit")?.let { settings.weightUnit = it }
            u.text("distance_unit")?.let { settings.distanceUnit = it }
        }
        shelf()!!
    }

    suspend fun prepare(plan: Plan, repeat: Boolean): Workout = coroutineScope {
        val ids = plan.exercises.map { it.templateId }.distinct()
        val kinds = async { kinds(ids) }
        val history = if (repeat) emptyMap() else ids.associateWith { async { lastTime(it) } }
        val exercises = plan.exercises.map { e ->
            val last = if (repeat) e.sets else history[e.templateId]?.await().orEmpty()
            val kind = kinds.await()[e.templateId] ?: guess(e)
            WorkExercise(
                templateId = e.templateId,
                title = e.title,
                kind = kind,
                restSeconds = e.restSeconds,
                supersetId = e.supersetId,
                notes = e.notes,
                sets = e.sets.mapIndexed { i, s -> target(s, last.getOrNull(i) ?: last.lastOrNull()) },
                last = last,
                skipped = kind == Kind.OTHER,
                perSide = kind.reps && (settings.perSide(e.templateId) ?: PER_SIDE.containsMatchIn("${e.title} ${e.notes}")),
            )
        }
        Workout(plan.title, System.currentTimeMillis(), exercises, cursor = null).let { it.copy(cursor = it.next(0)) }
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private suspend fun kinds(ids: List<String>): Map<String, Kind> = coroutineScope {
        val cache = File(dir, "templates.json")
        val known = runCatching { JSONObject(cache.readText()) }.getOrElse { JSONObject() }
        ids.filter { !known.has(it) }.map { id ->
            async {
                try {
                    id to api.get("/exercise_templates/$id").optString("type")
                } catch (_: HevyException) {
                    null
                }
            }
        }.awaitAll().filterNotNull().forEach { (id, type) -> known.put(id, type) }
        cache.writeText(known.toString())
        ids.mapNotNull { id -> Kind.of(known.optString(id).ifEmpty { null })?.let { id to it } }.toMap()
    }

    private suspend fun lastTime(id: String): List<WorkSet> = try {
        val since = LocalDate.now().minusDays(180)
        val entries = api.get("/exercise_history/$id?start_date=$since").objects("exercise_history")
        val latest = entries.firstOrNull()?.text("workout_id")
        entries.filter { it.text("workout_id") == latest }.map {
            WorkSet(
                it.optString("set_type", "normal"),
                it.number("weight_kg"),
                it.int("reps"),
                it.int("duration_seconds"),
                it.int("distance_meters"),
            )
        }
    } catch (_: HevyException) {
        emptyList()
    }

    private fun guess(e: PlanExercise) = when {
        e.sets.any { (it.meters ?: 0) > 0 } -> if (e.sets.any { it.weightKg != null }) Kind.CARRY else Kind.DISTANCE
        e.sets.any { it.seconds != null } -> Kind.DURATION
        e.sets.any { (it.weightKg ?: 0.0) > 0 } -> Kind.WEIGHT_REPS
        else -> Kind.REPS
    }

    private fun target(s: WorkSet, last: WorkSet?) = s.copy(
        weightKg = s.weightKg?.takeIf { it > 0 } ?: last?.weightKg ?: s.weightKg,
        reps = if (s.repRange != null) null else s.reps ?: last?.reps,
        seconds = s.seconds ?: last?.seconds,
        meters = s.meters?.takeIf { it > 0 } ?: last?.meters,
    )

    private fun read(name: String) = try {
        File(dir, "$name.json").takeIf { it.exists() }?.let { JSONArray(it.readText()).objects() }
    } catch (_: JSONException) {
        null
    }

    private fun write(name: String, items: List<JSONObject>) = File(dir, "$name.json").writeText(JSONArray(items).toString())
}

private fun plan(j: JSONObject) = Plan(
    id = j.getString("id"),
    title = j.optString("title"),
    folderId = j.int("folder_id"),
    routineId = j.text("routine_id"),
    startTime = j.text("start_time"),
    exercises = j.objects("exercises").map { e ->
        PlanExercise(
            templateId = e.getString("exercise_template_id"),
            title = e.optString("title"),
            restSeconds = e.int("rest_seconds"),
            supersetId = e.int("superset_id"),
            notes = e.text("notes"),
            sets = e.objects("sets").map(::planSet),
        )
    },
)

private fun planSet(s: JSONObject): WorkSet {
    val range = s.optJSONObject("rep_range")?.let { listOfNotNull(it.int("start"), it.int("end")) }.orEmpty()
    return WorkSet(
        type = s.optString("type", "normal"),
        weightKg = s.number("weight_kg"),
        reps = s.int("reps") ?: range.firstOrNull(),
        seconds = s.int("duration_seconds"),
        meters = s.int("distance_meters"),
        repRange = range.takeIf { it.size == 2 && it[0] != it[1] }?.joinToString("–"),
    )
}
