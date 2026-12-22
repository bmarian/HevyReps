package bmarian.hevyreps.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import bmarian.hevyreps.HevyRepsApp

private val RESTS = listOf(60, 90, 120, 150, 180, 240)

@Composable
fun SettingsScreen(app: HevyRepsApp, onSignedOut: () -> Unit) {
    val s = app.settings
    var countReps by remember { mutableStateOf(s.countReps) }
    var saveData by remember { mutableStateOf(s.saveSensorData) }
    var rest by remember { mutableIntStateOf(s.rest) }
    var signingOut by remember { mutableStateOf(false) }

    Confirm("Sign out?", signingOut, onDismiss = { signingOut = false }) {
        signingOut = false
        app.auth.disconnect()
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
            Item("Rest", clock(rest.toLong())) {
                rest = RESTS[(RESTS.indexOf(rest) + 1) % RESTS.size]
                s.rest = rest
            }
        }
        item {
            Toggle("Save sensor data", saveData) {
                saveData = it
                s.saveSensorData = it
            }
        }
        item { Item("Sign out", app.auth.username) { signingOut = true } }
    }
}
