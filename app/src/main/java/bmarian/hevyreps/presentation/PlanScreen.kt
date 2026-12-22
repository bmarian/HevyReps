package bmarian.hevyreps.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import bmarian.hevyreps.HevyRepsApp
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.WorkExercise
import bmarian.hevyreps.workout.Workout
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

@Composable
fun PlanScreen(app: HevyRepsApp, key: String, onStart: () -> Unit) {
    val repeat = key.startsWith("recent:")
    val shelf = remember { app.library.shelf() }
    val plan = remember {
        val plans = if (repeat) shelf?.recent else shelf?.groups?.flatMap { it.second }
        plans?.find { it.id == key.substringAfter(':') }
    }
    if (plan == null) {
        ListScreen { item { Note("Not found") } }
        return
    }
    val context = LocalContext.current
    val units = remember { Units(app.settings.weightUnit) }
    val scope = rememberCoroutineScope()
    val prepared = remember { scope.async { app.library.prepare(plan, repeat) } }
    var ready by remember { mutableStateOf<Workout?>(null) }
    var starting by remember { mutableStateOf(false) }
    LaunchedEffect(prepared) { ready = prepared.await() }

    fun start() {
        starting = true
        scope.launch {
            app.workouts.start(prepared.await().copy(countReps = app.settings.countReps))
            onStart()
        }
    }

    val notifications = rememberLauncherForActivityResult(RequestPermission()) { start() }

    fun askThenStart() {
        val granted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted || app.settings.askedNotifications) return start()
        app.settings.askedNotifications = true
        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val lastDone = if (repeat) null else shelf?.recent?.firstOrNull { it.routineId == plan.id }?.let { day(it.startTime) }

    ListScreen(edgeButton = { EdgeButton(onClick = ::askThenStart, enabled = !starting) { Text("Start") } }) {
        item { Title(plan.title) }
        lastDone?.let { item { Note("Last done $it") } }
        plan.exercises.forEachIndexed { i, e ->
            if (e.supersetId != null && plan.exercises.getOrNull(i - 1)?.supersetId != e.supersetId) {
                item { ListSubHeader { Text("Superset") } }
            }
            item {
                val detail = ready?.exercises?.get(i)?.outline(units) ?: count(e.sets.size, "set")
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Text(e.title, style = MaterialTheme.typography.titleSmall)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun WorkExercise.outline(units: Units): String {
    if (kind == Kind.OTHER) return "Not supported"
    val main = sets.firstOrNull { it.type == "normal" } ?: sets.firstOrNull()
    return listOfNotNull(count(sets.size, "set"), main?.summary(kind, units)).joinToString(" · ")
}
