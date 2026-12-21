package bmarian.hevyreps.presentation

import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import bmarian.hevyreps.data.Exercise
import bmarian.hevyreps.data.NOT_LIFTING
import bmarian.hevyreps.data.TRAINING_DAYS
import bmarian.hevyreps.data.TrainingDay
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.SensorRecorder
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DaysScreen(
    savedCount: Int,
    hasGyro: Boolean,
    testMode: Boolean,
    hevyUser: String?,
    hevyStatus: String?,
    connecting: Boolean,
    onTestModeChange: (Boolean) -> Unit,
    onPick: (TrainingDay) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    var disconnecting by remember { mutableStateOf(false) }
    Confirm("Disconnect Hevy?", disconnecting, onDismiss = { disconnecting = false }) {
        disconnecting = false
        onDisconnect()
    }

    ListScreen {
        item { Header("Today's training") }
        items(TRAINING_DAYS.size) {
            val day = TRAINING_DAYS[it]
            WideButton(day.name) { onPick(day) }
        }
        item {
            if (hevyUser != null) WideButton("Hevy: $hevyUser", tonal = true) { disconnecting = true }
            else WideButton(if (connecting) "Check your phone" else "Connect Hevy", tonal = true, enabled = !connecting, onClick = onConnect)
        }
        if (hevyStatus != null) {
            item { CenteredText(hevyStatus, MaterialTheme.typography.bodySmall) }
        }
        item {
            SwitchButton(
                checked = testMode,
                onCheckedChange = onTestModeChange,
                modifier = Modifier.fillMaxWidth(),
                secondaryLabel = { Text(if (testMode) "Counts hidden" else "Live count") },
            ) { Text("Test mode") }
        }
        item { CenteredText("$savedCount sets saved", MaterialTheme.typography.bodySmall) }
        if (!hasGyro) {
            item { CenteredText("No gyroscope found", MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun ExercisesScreen(
    title: String,
    exercises: List<Exercise>,
    onPick: (Exercise) -> Unit,
    onAdd: (String) -> Unit,
    onBack: () -> Unit,
) {
    val askName = rememberTextInput("New exercise", onAdd)
    BackHandler(onBack = onBack)

    ListScreen {
        item { Header(title) }
        items(exercises.size) {
            val exercise = exercises[it]
            WideButton(exercise.name) { onPick(exercise) }
        }
        item { WideButton(NOT_LIFTING.name, tonal = true) { onPick(NOT_LIFTING) } }
        item { WideButton("Add exercise", tonal = true, onClick = askName) }
    }
}

@Composable
fun RecordScreen(
    exercise: Exercise,
    stickyLabels: Set<String>,
    recorder: SensorRecorder,
    live: Boolean,
    onCancel: () -> Unit,
    onFinish: (Recording, RepCounter.Result, Instant) -> Unit,
) {
    var startedAt by remember { mutableStateOf<Instant?>(null) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var counting by remember { mutableStateOf(false) }
    var liveReps by remember { mutableIntStateOf(0) }
    var confirming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val recording = startedAt != null

    BackHandler { if (recording || counting) confirming = true else onCancel() }
    Confirm("Discard this set?", confirming, onDismiss = { confirming = false }, onConfirm = onCancel)

    LaunchedEffect(startedAt) {
        val start = startedAt ?: return@LaunchedEffect
        while (true) {
            delay(1000)
            elapsedSec = Duration.between(start, Instant.now()).seconds.toInt()
        }
    }

    val vibrator = LocalContext.current.getSystemService(Vibrator::class.java)
    LaunchedEffect(startedAt, live) {
        if (startedAt == null || !live) return@LaunchedEffect
        while (true) {
            delay(1000)
            val reps = withContext(Dispatchers.Default) { RepCounter.count(recorder.snapshot()).reps }
            // Recounting can drop a rep it already showed; the final count fixes it after Stop.
            if (reps > liveReps) {
                liveReps = reps
                vibrator?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    fun start() {
        elapsedSec = 0
        liveReps = 0
        recorder.start()
        startedAt = Instant.now()
    }

    fun stop(start: Instant) {
        startedAt = null
        counting = true
        val result = recorder.stop()
        scope.launch {
            onFinish(result, withContext(Dispatchers.Default) { RepCounter.count(result) }, start)
        }
    }

    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(
                onClick = { startedAt?.let { stop(it) } ?: start() },
                enabled = !counting,
                colors = if (recording) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(if (recording) "Stop" else "Start")
            }
        },
    ) { padding ->
        TransformingLazyColumn(contentPadding = padding, state = listState) {
            item { Header(exercise.name) }
            if (recording && live) {
                item {
                    CenteredText(if (liveReps > 0) "$liveReps" else "…", MaterialTheme.typography.displayLarge)
                }
                item { CenteredText("${elapsedSec}s", MaterialTheme.typography.bodyMedium) }
            } else if (recording) {
                item { CenteredText("${elapsedSec}s", MaterialTheme.typography.displayLarge) }
            } else if (counting) {
                item { CenteredText("Counting reps…", MaterialTheme.typography.bodyMedium) }
            } else {
                val lines = stickyLabels + "Tap Start, then lift"
                item { CenteredText(lines.joinToString("\n"), MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

@Composable
fun SaveScreen(
    exercise: Exercise,
    durationSec: Int,
    estimatedReps: Int?,
    labels: List<String>,
    stickyLabels: Set<String>,
    onSelect: (Set<String>) -> Unit,
    onAddLabel: (String) -> Unit,
    onSave: (Int, List<String>) -> Unit,
    onDiscard: () -> Unit,
) {
    var reps by remember { mutableIntStateOf(estimatedReps ?: 0) }
    var selected by remember { mutableStateOf(stickyLabels) }
    var saving by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }

    fun changeReps(by: Int) {
        reps = (reps + by).coerceAtLeast(0)
    }

    fun select(new: Set<String>) {
        selected = new
        onSelect(new)
    }

    val askLabel = rememberTextInput("New label") { text ->
        onAddLabel(text)
        select(selected + (labels.find { it.equals(text, ignoreCase = true) } ?: text))
    }

    BackHandler { confirming = true }
    Confirm("Discard this set?", confirming, onDismiss = { confirming = false }, onConfirm = onDiscard)

    val saveButton = @Composable {
        WideButton("Save set", enabled = !saving && (reps > 0 || exercise == NOT_LIFTING)) {
            saving = true
            onSave(reps, labels.filter { it in selected })
        }
    }

    ListScreen(
        modifier = Modifier.bezelSteps(active = !confirming) { changeReps(it) },
        bezelScrolls = false,
    ) {
        item { Header("How many reps?") }
        item { CenteredText("${exercise.name}, ${durationSec}s", MaterialTheme.typography.bodySmall) }
        if (estimatedReps != null) {
            item { CenteredText("Watch counted $estimatedReps", MaterialTheme.typography.bodySmall) }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { changeReps(-1) }) { Text("−") }
                Text("$reps", style = MaterialTheme.typography.displayMedium)
                TextButton(onClick = { changeReps(1) }) { Text("+") }
            }
        }
        item { saveButton() }
        item { Header("Labels (optional)") }
        items(labels.size) {
            val label = labels[it]
            CheckboxButton(
                checked = label in selected,
                onCheckedChange = { checked -> select(if (checked) selected + label else selected - label) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(label) }
        }
        item { WideButton("Add label", tonal = true, onClick = askLabel) }
        item { saveButton() }
        item { WideButton("Discard", tonal = true) { confirming = true } }
    }
}

@Composable
private fun ListScreen(
    modifier: Modifier = Modifier,
    bezelScrolls: Boolean = true,
    content: TransformingLazyColumnScope.() -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(
            modifier = modifier,
            state = state,
            contentPadding = padding,
            rotaryScrollableBehavior = if (bezelScrolls) RotaryScrollableDefaults.behavior(state) else null,
            content = content,
        )
    }
}

@Composable
private fun Header(text: String) {
    ListHeader(modifier = Modifier.fillMaxWidth()) { Text(text) }
}

@Composable
private fun CenteredText(text: String, style: TextStyle) {
    Text(text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = style)
}

@Composable
private fun WideButton(
    text: String,
    tonal: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        colors = if (tonal) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
    ) { Text(text) }
}

@Composable
private fun Confirm(title: String, visible: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onConfirm) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
}
