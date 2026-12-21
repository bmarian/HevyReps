package bmarian.hevyreps.presentation

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import bmarian.hevyreps.data.Exercise
import bmarian.hevyreps.data.SetStorage
import bmarian.hevyreps.data.Settings
import bmarian.hevyreps.data.TrainingDay
import bmarian.hevyreps.reps.RepCounter
import bmarian.hevyreps.sensors.Recording
import bmarian.hevyreps.sensors.SensorRecorder
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var recorder: SensorRecorder

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Most watches stop sending sensor events once the screen turns off.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recorder = SensorRecorder(this)
        val storage = SetStorage(this)
        val settings = Settings(this)
        setContent {
            MaterialTheme {
                HevyRepsApp(recorder, storage, settings)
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
    data class Exercises(val day: TrainingDay) : Screen
    data class Record(val day: TrainingDay, val exercise: Exercise) : Screen
    data class Save(
        val day: TrainingDay,
        val exercise: Exercise,
        val recording: Recording,
        val estimate: RepCounter.Result,
        val startedAt: Instant,
    ) : Screen
}

@Composable
private fun HevyRepsApp(recorder: SensorRecorder, storage: SetStorage, settings: Settings) {
    var screen by remember { mutableStateOf<Screen>(Screen.Days) }
    var testMode by remember { mutableStateOf(settings.testMode) }
    val scope = rememberCoroutineScope()

    AppScaffold {
        when (val s = screen) {
            Screen.Days -> DaysScreen(
                savedCount = remember { storage.savedCount() },
                hasGyro = recorder.hasGyro,
                testMode = testMode,
                onTestModeChange = {
                    testMode = it
                    settings.testMode = it
                },
                onPick = { screen = Screen.Exercises(it) },
            )

            is Screen.Exercises -> {
                var exercises by remember { mutableStateOf(settings.exercises(s.day)) }
                ExercisesScreen(
                    title = s.day.name,
                    exercises = exercises,
                    onPick = { screen = Screen.Record(s.day, it) },
                    onAdd = {
                        settings.addExercise(s.day, it)
                        exercises = settings.exercises(s.day)
                    },
                    onBack = { screen = Screen.Days },
                )
            }

            is Screen.Record -> RecordScreen(
                exercise = s.exercise,
                stickyLabels = remember { settings.stickyLabels },
                recorder = recorder,
                live = !testMode,
                onCancel = {
                    recorder.stop()
                    screen = Screen.Exercises(s.day)
                },
                onFinish = { recording, estimate, startedAt ->
                    screen = Screen.Save(s.day, s.exercise, recording, estimate, startedAt)
                },
            )

            is Screen.Save -> {
                var labels by remember { mutableStateOf(settings.labels) }
                SaveScreen(
                    exercise = s.exercise,
                    durationSec = s.recording.durationSec.toInt(),
                    estimatedReps = s.estimate.reps.takeUnless { testMode },
                    labels = labels,
                    stickyLabels = remember { settings.stickyLabels },
                    onSelect = { settings.stickyLabels = it },
                    onAddLabel = {
                        settings.addLabel(it)
                        labels = settings.labels
                    },
                    onSave = { reps, selected ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                storage.save(s.exercise, selected, reps, s.estimate, s.recording, s.startedAt, !testMode)
                            }
                            screen = Screen.Record(s.day, s.exercise)
                        }
                    },
                    onDiscard = { screen = Screen.Record(s.day, s.exercise) },
                )
            }
        }
    }
}
