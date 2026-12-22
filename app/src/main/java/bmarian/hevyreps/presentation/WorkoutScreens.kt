package bmarian.hevyreps.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.timeTextCurvedText
import bmarian.hevyreps.HevyRepsApp
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.workout.Cursor
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.Phase
import bmarian.hevyreps.workout.Workout
import bmarian.hevyreps.workout.addSet
import bmarian.hevyreps.workout.endRest
import bmarian.hevyreps.workout.log
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun WorkoutScreen(
    app: HevyRepsApp,
    onExercise: (Int) -> Unit,
    onPick: (String, Cursor) -> Unit,
    onFinish: () -> Unit,
    onLeave: () -> Unit,
) {
    val w = app.workouts.current.collectAsState().value
    if (w == null) {
        LaunchedEffect(Unit) { onLeave() }
        return
    }
    val units = remember { Units(app.settings.weightUnit) }
    when (w.phase) {
        Phase.LIFTING -> Lifting(app, w)
        Phase.LOGGING -> LogSet(app, w, units, onPick, onFinish)
        else -> Pages(app, w, units, onExercise, onPick, onFinish, onLeave)
    }
}

@Composable
private fun Pages(
    app: HevyRepsApp,
    w: Workout,
    units: Units,
    onExercise: (Int) -> Unit,
    onPick: (String, Cursor) -> Unit,
    onFinish: () -> Unit,
    onLeave: () -> Unit,
) {
    val pager = rememberPagerState(initialPage = 1) { 3 }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        if (app.workouts.showReady) {
            app.workouts.showReady = false
            pager.scrollToPage(1)
        }
    }
    BackHandler {
        if (pager.currentPage == 2) scope.launch { pager.animateScrollToPage(1) } else onLeave()
    }
    HorizontalPagerScaffold(pagerState = pager) {
        HorizontalPager(state = pager, rotaryScrollableBehavior = null) { page ->
            AnimatedPage(pageIndex = page, pagerState = pager) {
                when (page) {
                    0 -> Controls(app, w, units, onFinish, onLeave)
                    1 -> if (w.phase == Phase.REST) Rest(app, w, units) else Ready(app, w, units, onPick, onFinish)
                    else -> Exercises(w, onExercise)
                }
            }
        }
    }
}

@Composable
private fun WorkoutClock(startedAt: Long) {
    Clock(clock((rememberNow().value - startedAt) / 1000))
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit) {
    CompactButton(onClick = onClick, colors = ButtonDefaults.filledTonalButtonColors(), label = { Text(text) })
}

@Composable
private fun ValueButton(value: String, unit: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold)) { append(value) }
            if (unit.isNotEmpty()) append(" $unit")
        })
    }
}

@Composable
private fun Ready(app: HevyRepsApp, w: Workout, units: Units, onPick: (String, Cursor) -> Unit, onFinish: () -> Unit) {
    val c = w.cursor
    if (c == null) {
        Panel(
            timeText = { WorkoutClock(w.startedAt) },
            button = { EdgeButton(onClick = onFinish) { Text("Finish") } },
        ) {
            Text("All sets done", style = MaterialTheme.typography.titleMedium)
            val last = w.exercises.indexOfLast { it.doneCount > 0 }
            if (last >= 0) SmallButton("Add set") { app.workouts.update { it.addSet(last) } }
        }
        return
    }
    val ex = w.exercises[c.ex]
    val set = ex.sets[c.set]
    Panel(
        timeText = { WorkoutClock(w.startedAt) },
        button = {
            EdgeButton(onClick = {
                app.workouts.update { it.copy(phase = Phase.LIFTING, setStartedAt = System.currentTimeMillis()) }
            }) { Text("Start") }
        },
    ) {
        Caption(ex.title)
        Text("${setName(set.type, c.set)} of ${ex.sets.size}", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ex.kind.weight) ValueButton(set.weightKg?.let { number(units.show(it)) } ?: "–", units.label) { onPick("weight", c) }
            if (ex.kind.reps) ValueButton(set.repText, "reps") { onPick("reps", c) }
            if (ex.kind.timed) ValueButton(clock((set.seconds ?: 0).toLong()), "") { onPick("seconds", c) }
        }
        ex.last.getOrNull(c.set)?.let { Caption("Last: ${it.summary(ex.kind, units)}") }
    }
}

@Composable
private fun Rest(app: HevyRepsApp, w: Workout, units: Units) {
    val now = rememberNow(200).value
    val ends = w.restEndsAt ?: now
    val left = ceil((ends - now) / 1000.0).toLong().coerceAtLeast(0)
    LaunchedEffect(left == 0L) {
        if (left == 0L) app.workouts.update { it.endRest() }
    }

    fun add(seconds: Int) = app.workouts.update {
        val end = (it.restEndsAt ?: System.currentTimeMillis()) + seconds * 1000L
        it.copy(restEndsAt = end, restSeconds = maxOf(it.restSeconds + seconds, 1))
    }

    Panel(
        modifier = Modifier.bezelSteps(active = true) { add(it * 5) },
        timeText = { Clock("Rest") },
        backdrop = { Ring(left.toFloat() / maxOf(w.restSeconds, 1)) },
        button = {
            EdgeButton(onClick = { app.workouts.update { it.endRest() } }) { Text("Skip") }
        },
    ) {
        Text(clock(left), style = MaterialTheme.typography.displayMedium)
        w.cursor?.let { c ->
            val ex = w.exercises[c.ex]
            val set = ex.sets[c.set]
            Caption(ex.title)
            Caption("${setName(set.type, c.set)} · ${set.summary(ex.kind, units)}")
        }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallButton("−15 s") { add(-15) }
            SmallButton("+15 s") { add(15) }
        }
    }
}

@Composable
private fun Lifting(app: HevyRepsApp, w: Workout) {
    val c = w.cursor ?: return
    val ex = w.exercises[c.ex]
    val set = ex.sets[c.set]
    val counting = ex.kind.reps && w.countReps
    val start = w.setStartedAt ?: System.currentTimeMillis()
    val elapsed = (rememberNow().value - start) / 1000
    val recorder = app.recorder
    var reps by remember { mutableIntStateOf(0) }
    var stopping by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    KeepScreenOn()
    DisposableEffect(Unit) {
        recorder.start()
        onDispose { recorder.stop() }
    }
    LaunchedEffect(counting) {
        while (counting) {
            delay(1000)
            val counted = withContext(Dispatchers.Default) { RepCounter.count(recorder.snapshot()).reps }
            reps = maxOf(reps, counted)
        }
    }

    fun done() {
        if (stopping) return
        stopping = true
        val recording = recorder.stop()
        scope.launch {
            val result = withContext(Dispatchers.Default) { RepCounter.count(recording) }
            app.workouts.lastSet = recording to result
            val seconds = ((System.currentTimeMillis() - start) / 1000).toInt()
            val draft = set.copy(
                reps = if (counting) result.reps else set.targetReps,
                seconds = if (ex.kind.timed) seconds else set.seconds,
                counted = if (counting) result.reps else null,
            )
            app.workouts.update { it.copy(phase = Phase.LOGGING, draft = draft) }
        }
    }

    BackHandler { cancelling = true }
    Confirm("Cancel set?", cancelling, onDismiss = { cancelling = false }) {
        cancelling = false
        app.workouts.update { it.copy(phase = Phase.READY, setStartedAt = null) }
    }

    val target = (if (ex.kind.timed) set.seconds else set.targetReps)?.takeIf { it > 0 }
    val progress = when {
        target == null -> null
        ex.kind.timed -> elapsed.toFloat() / target
        counting -> reps.toFloat() / target
        else -> null
    }
    Panel(
        timeText = { TimeText { timeTextCurvedText(clock(elapsed)) } },
        backdrop = { if (progress != null) Ring(progress) },
        button = { EdgeButton(onClick = ::done, enabled = !stopping) { Text("Done") } },
    ) {
        Caption(ex.title)
        when {
            ex.kind.timed -> {
                Text(clock(elapsed), style = MaterialTheme.typography.displayLarge)
                target?.let { Caption("of ${clock(it.toLong())}") }
            }
            counting -> {
                Text("$reps", style = MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp))
                if (target != null) Caption("of ${set.repText}")
            }
            else -> Text(clock(elapsed), style = MaterialTheme.typography.displayMedium)
        }
    }
}

@Composable
private fun LogSet(app: HevyRepsApp, w: Workout, units: Units, onPick: (String, Cursor) -> Unit, onFinish: () -> Unit) {
    val c = w.cursor ?: return
    val ex = w.exercises[c.ex]
    val draft = w.draft ?: ex.sets[c.set]
    var discarding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun change(by: Int) = app.workouts.update {
        val d = it.draft ?: return@update it
        it.copy(
            draft = if (ex.kind.timed) d.copy(seconds = maxOf((d.seconds ?: 0) + by * 5, 0))
            else d.copy(reps = maxOf((d.reps ?: 0) + by, 0))
        )
    }

    fun log() {
        val now = System.currentTimeMillis()
        val started = w.setStartedAt ?: now
        val logged = w.log(draft, now, app.settings.rest)
        app.workouts.update { logged }
        val sensors = app.workouts.lastSet
        app.workouts.lastSet = null
        if (sensors != null && app.settings.saveSensorData && ex.kind.reps) {
            val user = app.auth.username
            scope.launch(Dispatchers.IO) {
                app.storage.save(ex.title, user, draft.reps ?: 0, sensors.second, sensors.first, Instant.ofEpochMilli(started))
            }
        }
        if (logged.cursor == null) onFinish()
    }

    BackHandler { discarding = true }
    Confirm("Discard set?", discarding, onDismiss = { discarding = false }) {
        discarding = false
        app.workouts.update { it.copy(phase = Phase.READY, draft = null, setStartedAt = null) }
    }

    Panel(
        modifier = Modifier.bezelSteps(active = !discarding) { change(it) },
        timeText = { Clock(setName(draft.type, c.set)) },
        button = {
            EdgeButton(onClick = ::log) {
                Icon(Icons.Filled.Check, contentDescription = null)
                Text("Log")
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalIconButton(onClick = { change(-1) }) { Icon(Icons.Filled.Minus, contentDescription = "Less") }
            Text(
                if (ex.kind.timed) clock((draft.seconds ?: 0).toLong()) else "${draft.reps ?: 0}",
                style = MaterialTheme.typography.displayMedium,
            )
            FilledTonalIconButton(onClick = { change(1) }) { Icon(Icons.Filled.Add, contentDescription = "More") }
        }
        if (!ex.kind.timed) Caption("reps")
        if (ex.kind.weight) SmallButton(units.format(draft.weightKg)) { onPick("draft", c) }
    }
}

@Composable
private fun Controls(app: HevyRepsApp, w: Workout, units: Units, onFinish: () -> Unit, onLeave: () -> Unit) {
    var discarding by remember { mutableStateOf(false) }
    Confirm("Discard workout?", discarding, onDismiss = { discarding = false }) {
        discarding = false
        app.workouts.discard()
        onLeave()
    }
    ListScreen(timeText = { WorkoutClock(w.startedAt) }) {
        item { Title(w.title) }
        item { Note("${count(w.doneSets, "set")} · ${units.format(w.volumeKg)}") }
        item { Item("Finish", primary = true, onClick = onFinish) }
        item { Toggle("Count reps", w.countReps) { on -> app.workouts.update { it.copy(countReps = on) } } }
        item { Item("Discard", danger = true) { discarding = true } }
    }
}

@Composable
private fun Exercises(w: Workout, onExercise: (Int) -> Unit) {
    val state = rememberTransformingLazyColumnState(initialAnchorItemIndex = (w.cursor?.ex ?: 0) + 1)
    ListScreen(state = state) {
        item { Title("Exercises") }
        items(w.exercises.size) { i ->
            val e = w.exercises[i]
            val status = when {
                e.kind == Kind.OTHER -> "Not supported"
                e.skipped -> "Skipped"
                e.supersetId != null -> "${e.doneCount}/${e.sets.size} · superset"
                else -> "${e.doneCount}/${e.sets.size}"
            }
            Button(
                onClick = { onExercise(i) },
                modifier = Modifier.fillMaxWidth(),
                secondaryLabel = { Text(status) },
                icon = if (!e.open && e.doneCount > 0) {
                    { Icon(Icons.Filled.Check, contentDescription = null) }
                } else null,
                colors = if (i == w.cursor?.ex) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                label = { Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}
