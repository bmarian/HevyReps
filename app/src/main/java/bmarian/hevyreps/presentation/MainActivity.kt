package bmarian.hevyreps.presentation

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import bmarian.hevyreps.data.Exercise
import bmarian.hevyreps.data.NOT_LIFTING
import bmarian.hevyreps.data.SetStorage
import bmarian.hevyreps.data.Settings
import bmarian.hevyreps.data.TRAINING_DAYS
import bmarian.hevyreps.data.TrainingDay
import bmarian.hevyreps.presentation.theme.HevyRepsTheme
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.SensorRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var recorder: SensorRecorder

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Keep the screen on for as long as the app is open, so the watch doesn't go back to the
        // clock between sets and sensor events keep arriving during them.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recorder = SensorRecorder(this)
        val storage = SetStorage(this)
        val settings = Settings(this)
        setContent {
            HevyRepsTheme {
                PocApp(recorder, storage, settings)
            }
        }
    }

    override fun onDestroy() {
        recorder.stop()
        super.onDestroy()
    }
}

private sealed interface Screen {
    data object Days : Screen
    data class Pick(val day: TrainingDay) : Screen
    data class Record(val day: TrainingDay, val exercise: Exercise) : Screen
    data class Label(
        val day: TrainingDay,
        val exercise: Exercise,
        val recording: Recording,
        val estimate: RepCounter.Result,
        val startedAtMillis: Long,
    ) : Screen
}

@Composable
fun PocApp(recorder: SensorRecorder, storage: SetStorage, settings: Settings) {
    var screen by remember { mutableStateOf<Screen>(Screen.Days) }
    var savedCount by remember { mutableIntStateOf(storage.savedCount()) }
    var labels by remember { mutableStateOf(settings.labels()) }
    val scope = rememberCoroutineScope()

    AppScaffold {
        when (val s = screen) {
            Screen.Days -> DaysScreen(
                savedCount = savedCount,
                hasGyro = recorder.gyroSensor != null,
                onPick = { screen = Screen.Pick(it) },
            )

            is Screen.Pick -> {
                var exercises by remember(s.day) { mutableStateOf(settings.exercises(s.day)) }
                PickScreen(
                    title = s.day.name,
                    exercises = exercises,
                    onPick = { screen = Screen.Record(s.day, it) },
                    onAddExercise = {
                        settings.addExercise(s.day, it)
                        exercises = settings.exercises(s.day)
                    },
                    onBack = { screen = Screen.Days },
                )
            }

            is Screen.Record -> RecordScreen(
                exercise = s.exercise,
                stickyLabels = settings.stickyLabels,
                recorder = recorder,
                onCancel = {
                    recorder.stop()
                    screen = Screen.Pick(s.day)
                },
                onFinished = { recording, estimate, startedAt ->
                    screen = Screen.Label(s.day, s.exercise, recording, estimate, startedAt)
                },
            )

            // Saving or discarding returns to the same exercise, ready for the next set.
            is Screen.Label -> LabelScreen(
                exercise = s.exercise,
                durationSec = s.recording.durationSec,
                labels = labels,
                stickyLabels = settings.stickyLabels,
                onSelectionChange = { settings.stickyLabels = it },
                onAddLabel = {
                    settings.addLabel(it)
                    labels = settings.labels()
                },
                onSave = { actual, setLabels ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            storage.save(
                                s.exercise, setLabels, actual,
                                s.estimate, s.recording, s.startedAtMillis,
                            )
                        }
                        savedCount = storage.savedCount()
                        screen = Screen.Record(s.day, s.exercise)
                    }
                },
                onDiscard = { screen = Screen.Record(s.day, s.exercise) },
            )
        }
    }
}

@Composable
private fun DaysScreen(savedCount: Int, hasGyro: Boolean, onPick: (TrainingDay) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text("Today's training") }
            }
            items(TRAINING_DAYS.size) { i ->
                val day = TRAINING_DAYS[i]
                Button(onClick = { onPick(day) }, modifier = Modifier.fillMaxWidth()) { Text(day.name) }
            }
            item {
                Text(
                    text = "$savedCount sets saved" + if (hasGyro) "" else "\nNo gyroscope found",
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PickScreen(
    title: String,
    exercises: List<Exercise>,
    onPick: (Exercise) -> Unit,
    onAddExercise: (String) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val askExercise = rememberTextInput(onAddExercise)
    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text(title) }
            }
            items(exercises.size) { i ->
                val exercise = exercises[i]
                Button(onClick = { onPick(exercise) }, modifier = Modifier.fillMaxWidth()) {
                    Text(exercise.name)
                }
            }
            item { SecondaryButton(NOT_LIFTING.name) { onPick(NOT_LIFTING) } }
            item { SecondaryButton("Add exercise") { askExercise("New exercise") } }
        }
    }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.filledTonalButtonColors(),
    ) { Text(text) }
}

@Composable
private fun RecordScreen(
    exercise: Exercise,
    stickyLabels: Set<String>,
    recorder: SensorRecorder,
    onCancel: () -> Unit,
    onFinished: (Recording, RepCounter.Result, Long) -> Unit,
) {
    var recording by remember { mutableStateOf(false) }
    var startedAtMillis by remember { mutableLongStateOf(0L) }
    var startedElapsed by remember { mutableLongStateOf(0L) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var estimate by remember { mutableStateOf(RepCounter.Result.NONE) }
    val scope = rememberCoroutineScope()

    var confirming by remember { mutableStateOf(false) }
    BackHandler { if (recording) confirming = true else onCancel() }
    ConfirmDiscard(visible = confirming, onDismiss = { confirming = false }, onDiscard = onCancel)

    // Live estimate, recomputed once a second over the whole set so far.
    LaunchedEffect(recording) {
        while (recording) {
            delay(1000)
            elapsedSec = ((SystemClock.elapsedRealtime() - startedElapsed) / 1000).toInt()
            val snapshot = recorder.snapshot()
            estimate = withContext(Dispatchers.Default) { RepCounter.count(snapshot) }
        }
    }

    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(
                onClick = {
                    if (!recording) {
                        startedAtMillis = System.currentTimeMillis()
                        startedElapsed = SystemClock.elapsedRealtime()
                        elapsedSec = 0
                        estimate = RepCounter.Result.NONE
                        recorder.start()
                        recording = true
                    } else {
                        recording = false
                        val result = recorder.stop()
                        scope.launch {
                            val final = withContext(Dispatchers.Default) { RepCounter.count(result) }
                            onFinished(result, final, startedAtMillis)
                        }
                    }
                },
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
    ) { contentPadding ->
        TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text(exercise.name) }
            }
            item {
                Text(
                    text = if (recording) "${elapsedSec}s" else (stickyLabels + "Tap Start, then lift").joinToString("\n"),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (recording) {
                item {
                    Text(
                        text = "${estimate.reps}",
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.displayLarge,
                    )
                }
                item {
                    Text(
                        text = "estimated reps (${estimate.source})",
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun LabelScreen(
    exercise: Exercise,
    durationSec: Double,
    labels: List<String>,
    stickyLabels: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onAddLabel: (String) -> Unit,
    onSave: (Int, List<String>) -> Unit,
    onDiscard: () -> Unit,
) {
    // Starts at 0, with the watch's estimate hidden, so the label stays independent of it.
    var actual by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(stickyLabels) }
    var confirming by remember { mutableStateOf(false) }
    val select = { new: Set<String> ->
        selected = new
        onSelectionChange(new)
    }
    val askLabel = rememberTextInput { text ->
        onAddLabel(text)
        // Select it, matching an existing label that differs only in case.
        select(selected + (labels.firstOrNull { it.equals(text, ignoreCase = true) } ?: text))
    }
    val listState = rememberTransformingLazyColumnState()
    val canSave = !saving && (actual > 0 || exercise.allowZeroReps)
    val save = {
        saving = true
        onSave(actual, labels.filter { it in selected })
    }

    BackHandler { confirming = true }
    ConfirmDiscard(visible = confirming, onDismiss = { confirming = false }, onDiscard = onDiscard)

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(
            contentPadding = contentPadding,
            state = listState,
            // The bezel sets the count here, so the list scrolls by touch only.
            rotaryScrollableBehavior = null,
            modifier = Modifier.bezelSteps(active = !confirming) { actual = (actual + it).coerceAtLeast(0) },
        ) {
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text("How many reps?") }
            }
            item {
                Text(
                    text = "${exercise.name}, ${durationSec.toInt()}s",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { if (actual > 0) actual-- }) { Text("−") }
                    Text("$actual", style = MaterialTheme.typography.displayMedium)
                    TextButton(onClick = { actual++ }) { Text("+") }
                }
            }
            item { SaveButton(canSave, save) }
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text("Labels (optional)") }
            }
            items(labels.size) { i ->
                val label = labels[i]
                CheckboxButton(
                    checked = label in selected,
                    onCheckedChange = { select(if (it) selected + label else selected - label) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            }
            item { SecondaryButton("Add label") { askLabel("New label") } }
            // Repeated here so there's no need to scroll back up after picking labels.
            item { SaveButton(canSave, save) }
            item { SecondaryButton("Discard") { confirming = true } }
        }
    }
}

/** Asks before throwing a set away. A recording keeps running while this is open. */
@Composable
private fun ConfirmDiscard(visible: Boolean, onDismiss: () -> Unit, onDiscard: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = { Text("Discard this set?") },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onDiscard) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
}

@Composable
private fun SaveButton(enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Save set") }
}
