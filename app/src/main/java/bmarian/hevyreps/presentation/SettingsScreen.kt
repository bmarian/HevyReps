package bmarian.hevyreps.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import bmarian.hevyreps.BuildConfig
import bmarian.hevyreps.HevyRepsApp

private val RESTS = listOf(60, 90, 120, 150, 180, 240)

@Composable
fun SettingsScreen(app: HevyRepsApp, onSignedOut: () -> Unit) {
    val s = app.settings
    var countReps by remember { mutableStateOf(s.countReps) }
    var saveData by remember { mutableStateOf(s.saveSensorData) }
    var rest by remember { mutableIntStateOf(s.rest) }
    var signingOut by remember { mutableStateOf(false) }

    val unsent = app.workouts.waiting + if (app.workouts.current.value != null) 1 else 0
    val warning = if (unsent > 0) "${count(unsent, "workout")} not uploaded yet will be deleted." else null
    Confirm("Sign out?", signingOut, onDismiss = { signingOut = false }, text = warning) {
        app.auth.disconnect()
        app.library.clear()
        app.workouts.clear()
        onSignedOut()
    }

    ListScreen {
        item { Title("Settings") }
        item {
            Toggle("Count reps", countReps) {
                countReps = it
                s.countReps = it
            }
        }
        item {
            Item("Rest", clock(rest)) {
                rest = RESTS[(RESTS.indexOf(rest) + 1) % RESTS.size]
                s.rest = rest
            }
        }
        if (BuildConfig.DEBUG) {
            item {
                Toggle("Save sensor data", saveData) {
                    saveData = it
                    s.saveSensorData = it
                }
            }
        }
        item { Item("Sign out", app.auth.username) { signingOut = true } }
    }
}
