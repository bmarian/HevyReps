package bmarian.hevyreps.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import bmarian.hevyreps.HevyRepsApp
import bmarian.hevyreps.workout.Cursor
import bmarian.hevyreps.workout.Kind
import bmarian.hevyreps.workout.addSet
import bmarian.hevyreps.workout.fixCursor
import bmarian.hevyreps.workout.focus
import bmarian.hevyreps.workout.removeSet
import bmarian.hevyreps.workout.toggleSkip
import bmarian.hevyreps.workout.withSet
import kotlin.math.roundToInt

@Composable
fun ExerciseScreen(app: HevyRepsApp, i: Int, onSet: (Cursor) -> Unit, onBack: () -> Unit) {
    val w = app.workouts.current.collectAsState().value
    val e = w?.exercises?.getOrNull(i)
    if (e == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val units = remember { Units(app.settings.weightUnit) }
    val canFocus = e.open && w.cursor?.ex != i
    ListScreen(
        edgeButton = if (canFocus) {
            {
                EdgeButton(onClick = {
                    app.workouts.update { it.focus(i) }
                    app.workouts.showReady = true
                    onBack()
                }) { Text("Do next") }
            }
        } else null,
    ) {
        item { Title(e.title) }
        e.notes?.let { item { Note(it) } }
        items(e.sets.size) { j ->
            val s = e.sets[j]
            val isNext = w.cursor == Cursor(i, j)
            val tags = listOfNotNull(typeName(s.type).takeIf { s.type != "normal" }, "Next".takeIf { isNext })
            Button(
                onClick = { onSet(Cursor(i, j)) },
                modifier = Modifier.fillMaxWidth(),
                secondaryLabel = if (tags.isEmpty()) null else {
                    { Text(tags.joinToString(" · ")) }
                },
                icon = if (s.done) {
                    { Icon(Icons.Filled.Check, contentDescription = "Done") }
                } else null,
                colors = when {
                    isNext -> ButtonDefaults.buttonColors()
                    s.done -> ButtonDefaults.filledTonalButtonColors()
                    else -> ButtonDefaults.childButtonColors()
                },
                label = { Text("${j + 1} · ${s.summary(e.kind, units)}") },
            )
        }
        if (e.kind != Kind.OTHER) {
            item { Item("Add set") { app.workouts.update { it.addSet(i) } } }
            item { Item(if (e.skipped) "Unskip" else "Skip") { app.workouts.update { it.toggleSkip(i) } } }
        }
    }
}

@Composable
fun SetScreen(app: HevyRepsApp, c: Cursor, onPick: (String, Cursor) -> Unit, onBack: () -> Unit) {
    val w = app.workouts.current.collectAsState().value
    val e = w?.exercises?.getOrNull(c.ex)
    val s = e?.sets?.getOrNull(c.set)
    if (s == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val units = remember { Units(app.settings.weightUnit) }
    var removing by remember { mutableStateOf(false) }
    Confirm("Remove set?", removing, onDismiss = { removing = false }) {
        removing = false
        app.workouts.update { it.removeSet(c) }
        onBack()
    }
    ListScreen(edgeButton = { EdgeButton(onClick = onBack) { Text("Done") } }) {
        item { Title("Set ${c.set + 1}") }
        if (e.kind.weight) item { Item("Weight", units.format(s.weightKg)) { onPick("weight", c) } }
        if (e.kind.reps) item { Item("Reps", s.repText) { onPick("reps", c) } }
        if (e.kind.timed) item { Item("Time", clock((s.seconds ?: 0).toLong())) { onPick("seconds", c) } }
        item { Item("Type", typeName(s.type)) { app.workouts.update { it.withSet(c, s.copy(type = nextType(s.type))) } } }
        item {
            Toggle("Done", s.done) { on ->
                app.workouts.update { it.withSet(c, s.copy(done = on, reps = if (on) s.targetReps else s.reps)).fixCursor() }
            }
        }
        item { Item("Remove", danger = true) { removing = true } }
    }
}

@Composable
fun PickScreen(app: HevyRepsApp, field: String, c: Cursor, onBack: () -> Unit) {
    val w = app.workouts.current.collectAsState().value
    val set = if (field == "draft") w?.draft else w?.exercises?.getOrNull(c.ex)?.sets?.getOrNull(c.set)
    if (set == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val units = remember { Units(app.settings.weightUnit) }
    when (field) {
        "reps" -> NumberPicker(set.targetReps ?: 0, 1, 200, { "$it" }, "reps", onBack) { v ->
            app.workouts.update { it.withSet(c, set.copy(reps = v)) }
        }
        "seconds" -> NumberPicker(set.seconds ?: 0, 5, 3600, { clock(it.toLong()) }, "", onBack) { v ->
            app.workouts.update { it.withSet(c, set.copy(seconds = v)) }
        }
        else -> NumberPicker(
            ((set.weightKg?.let(units::show) ?: 0.0) * 100).roundToInt(),
            (units.step * 100).roundToInt(),
            100_000,
            { number(it / 100.0) },
            units.label,
            onBack,
        ) { v ->
            val kg = units.kg(v / 100.0)
            app.workouts.update {
                if (field == "draft") it.copy(draft = it.draft?.copy(weightKg = kg)) else it.withSet(c, set.copy(weightKg = kg))
            }
        }
    }
}

@Composable
private fun NumberPicker(
    initial: Int,
    step: Int,
    max: Int,
    show: (Int) -> String,
    unit: String,
    onDone: () -> Unit,
    onChange: (Int) -> Unit,
) {
    var value by remember { mutableIntStateOf(initial) }

    fun change(by: Int) {
        value = (value + by * step).coerceIn(0, max)
        onChange(value)
    }

    Panel(
        modifier = Modifier.bezelSteps(active = true) { change(it) },
        button = {
            EdgeButton(onClick = onDone) {
                Icon(Icons.Filled.Check, contentDescription = null)
                Text("Done")
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalIconButton(onClick = { change(-1) }) { Icon(Icons.Filled.Minus, contentDescription = "Less") }
            Text(show(value), style = MaterialTheme.typography.displayMedium)
            FilledTonalIconButton(onClick = { change(1) }) { Icon(Icons.Filled.Add, contentDescription = "More") }
        }
        if (unit.isNotEmpty()) Caption(unit)
    }
}
