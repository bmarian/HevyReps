package bmarian.hevyreps.workout

import android.content.Context
import bmarian.hevyreps.hevy.HevyApi
import bmarian.hevyreps.hevy.HevyException
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONException
import org.json.JSONObject

class Measured(val recording: Recording, val reps: RepCounter.Result, val steps: Int, val meters: Int)

class Workouts(private val context: Context, private val api: HevyApi) {
    private val file = File(context.filesDir, "workout.json")
    private val waitingDir = File(context.filesDir, "waiting").apply { mkdirs() }
    private val state = MutableStateFlow(load())

    val current: StateFlow<Workout?> = state

    var lastSet: Measured? = null

    var showReady = false

    val waiting get() = waitingDir.listFiles()?.size ?: 0

    fun start(workout: Workout) {
        set(workout.copy(startedAt = System.currentTimeMillis()))
        WorkoutService.start(context)
    }

    fun update(change: (Workout) -> Workout) {
        state.value?.let { set(change(it)) }
    }

    fun discard() {
        set(null)
        WorkoutService.stop(context)
    }

    fun clear() {
        discard()
        waitingDir.listFiles()?.forEach { it.delete() }
    }

    suspend fun save(): Boolean {
        val workout = state.value ?: return false
        val upload = File(waitingDir, "${workout.startedAt}.json")
        upload.writeText(workout.toHevy(System.currentTimeMillis()).toString())
        discard()
        return send(upload)
    }

    suspend fun sendWaiting() {
        waitingDir.listFiles()?.forEach { send(it) }
    }

    private suspend fun send(upload: File) = try {
        api.post("/workouts", JSONObject(upload.readText()))
        upload.delete()
        true
    } catch (_: HevyException) {
        false
    }

    private fun set(workout: Workout?) {
        state.value = workout
        if (workout == null) file.delete() else file.writeText(workout.json().toString())
    }

    private fun load() = try {
        if (file.exists()) workout(JSONObject(file.readText())) else null
    } catch (_: JSONException) {
        null
    }
}
