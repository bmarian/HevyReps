package bmarian.hevyreps.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.placeholder
import androidx.wear.compose.material3.placeholderShimmer
import androidx.wear.compose.material3.rememberPlaceholderState
import bmarian.hevyreps.HevyRepsApp
import bmarian.hevyreps.hevy.HevyException
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.Workout
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    app: HevyRepsApp,
    onOpen: (String) -> Unit,
    onResume: () -> Unit,
    onSettings: () -> Unit,
    onSignedOut: () -> Unit,
) {
    var shelf by remember { mutableStateOf(app.library.shelf()) }
    var loading by remember { mutableStateOf(true) }
    var offline by remember { mutableStateOf(false) }
    var waiting by remember { mutableIntStateOf(app.workouts.waiting) }
    val workout by app.workouts.current.collectAsState()
    val scope = rememberCoroutineScope()

    suspend fun load() {
        loading = true
        try {
            shelf = app.library.refresh()
            offline = false
            app.workouts.sendWaiting()
        } catch (e: HevyException) {
            if (e.status == 401) onSignedOut() else offline = true
        }
        waiting = app.workouts.waiting
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    ListScreen {
        item { Title("Start") }
        workout?.let { w ->
            item { Item("Resume ${w.title}", "${w.doneSets}/${w.totalSets} sets", primary = true, onClick = onResume) }
        }
        if (waiting > 0) {
            item { Item("Upload ${count(waiting, "workout")}") { scope.launch { load() } } }
        }
        val s = shelf
        when {
            s == null && loading -> items(3) { Placeholder() }
            s == null -> item { Item("Offline", "Tap to retry") { scope.launch { load() } } }
            else -> {
                if (s.groups.isEmpty()) item { Note("No routines in Hevy") }
                for ((folder, plans) in s.groups) {
                    item { ListSubHeader { Text(folder) } }
                    items(plans.size) { i ->
                        val plan = plans[i]
                        Item(plan.title, count(plan.exercises.size, "exercise")) { onOpen("routine:${plan.id}") }
                    }
                }
                if (s.recent.isNotEmpty()) {
                    item { ListSubHeader { Text("Recent") } }
                    items(minOf(3, s.recent.size)) { i ->
                        val plan = s.recent[i]
                        Item(plan.title, day(plan.startTime)) { onOpen("recent:${plan.id}") }
                    }
                }
                if (offline) item { Note("Offline") }
            }
        }
        item {
            Button(
                onClick = onSettings,
                modifier = Modifier.fillMaxWidth(),
                icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                colors = ButtonDefaults.filledTonalButtonColors(),
                label = { Text("Settings") },
            )
        }
    }
}

@Composable
private fun Placeholder() {
    val state = rememberPlaceholderState(isVisible = true)
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .placeholderShimmer(state, CircleShape)
            .placeholder(state, CircleShape)
    )
}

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
                val prepped = ready?.exercises?.getOrNull(i)
                val sets = count(e.sets.size, "set")
                val detail = when {
                    prepped == null -> sets
                    prepped.kind == Kind.OTHER -> "Not supported"
                    else -> {
                        val main = prepped.sets.firstOrNull { it.type == "normal" } ?: prepped.sets.firstOrNull()
                        listOfNotNull(sets, main?.summary(prepped.kind, units)).joinToString(" · ")
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Text(e.title, style = MaterialTheme.typography.titleSmall)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
