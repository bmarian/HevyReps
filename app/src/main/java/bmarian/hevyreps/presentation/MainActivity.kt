package bmarian.hevyreps.presentation

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import bmarian.hevyreps.data.Exercise
import bmarian.hevyreps.data.POC_EXERCISES
import bmarian.hevyreps.data.SetStorage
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
        recorder = SensorRecorder(this)
        val storage = SetStorage(this)
        setContent {
            HevyRepsTheme {
                PocApp(recorder, storage)
            }
        }
    }

    override fun onDestroy() {
        recorder.stop()
        super.onDestroy()
    }
}

private sealed interface Screen {
    data object Pick : Screen
    data class Record(val exercise: Exercise) : Screen
    data class Label(
        val exercise: Exercise,
        val recording: Recording,
        val estimate: RepCounter.Result,
        val startedAtMillis: Long,
    ) : Screen
}

@Composable
fun PocApp(recorder: SensorRecorder, storage: SetStorage) {
    var screen by remember { mutableStateOf<Screen>(Screen.Pick) }
    var savedCount by remember { mutableIntStateOf(storage.savedCount()) }
    val scope = rememberCoroutineScope()

    AppScaffold {
        when (val s = screen) {
            Screen.Pick -> PickScreen(
                savedCount = savedCount,
                hasGyro = recorder.gyroSensor != null,
                onPick = { screen = Screen.Record(it) },
            )

            is Screen.Record -> RecordScreen(
                exercise = s.exercise,
                recorder = recorder,
                onCancel = {
                    recorder.stop()
                    screen = Screen.Pick
                },
                onFinished = { recording, estimate, startedAt ->
                    screen = Screen.Label(s.exercise, recording, estimate, startedAt)
                },
            )

            is Screen.Label -> LabelScreen(
                exercise = s.exercise,
                durationSec = s.recording.durationSec,
                onSave = { actual ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            storage.save(s.exercise, actual, s.estimate, s.recording, s.startedAtMillis)
                        }
                        savedCount = storage.savedCount()
                        screen = Screen.Pick
                    }
                },
                onDiscard = { screen = Screen.Pick },
            )
        }
    }
}

@Composable
private fun PickScreen(savedCount: Int, hasGyro: Boolean, onPick: (Exercise) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
            item {
                ListHeader(modifier = Modifier.fillMaxWidth()) { Text("Record a set") }
            }
            items(POC_EXERCISES.size) { i ->
                val exercise = POC_EXERCISES[i]
                Button(onClick = { onPick(exercise) }, modifier = Modifier.fillMaxWidth()) {
                    Text(exercise.name)
                }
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
private fun RecordScreen(
    exercise: Exercise,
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

    // Keep the screen on while this screen is showing, so sensor events keep arriving.
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    BackHandler(onBack = onCancel)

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
                    text = if (recording) "${elapsedSec}s" else "Tap Start, then lift",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item {
                Text(
                    text = if (recording) "${estimate.reps}" else "",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.displayLarge,
                )
            }
            if (recording) {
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
    onSave: (Int) -> Unit,
    onDiscard: () -> Unit,
) {
    // Starts at 0, with the watch's estimate hidden, so the label stays independent of it.
    var actual by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    BackHandler(onBack = onDiscard)

    val listState = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(contentPadding = contentPadding, state = listState) {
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
            item {
                Button(
                    onClick = {
                        saving = true
                        onSave(actual)
                    },
                    enabled = !saving && actual > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save set") }
            }
            item {
                Button(
                    onClick = onDiscard,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) { Text("Discard") }
            }
        }
    }
}
