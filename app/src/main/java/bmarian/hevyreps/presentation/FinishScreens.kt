package bmarian.hevyreps.presentation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.confirmationDialogCurvedText
import bmarian.hevyreps.HevyRepsApp
import kotlinx.coroutines.launch

private enum class Save { NOT_YET, SAVING, SAVED, OFFLINE }

@Composable
fun FinishScreen(app: HevyRepsApp, onResume: () -> Unit, onHome: () -> Unit) {
    val w = app.workouts.current.collectAsState().value
    var save by remember { mutableStateOf(Save.NOT_YET) }
    var discarding by remember { mutableStateOf(false) }
    val units = remember { Units(app.settings.weightUnit) }
    val now = rememberNow().value
    val scope = rememberCoroutineScope()

    val style = ConfirmationDialogDefaults.curvedTextStyle
    SuccessConfirmationDialog(save == Save.SAVED, onHome, { confirmationDialogCurvedText("Saved", style) })

    if (save == Save.SAVING || save == Save.SAVED) {
        Panel(backdrop = { CircularProgressIndicator(Modifier.fillMaxSize()) }) {
            Text("Saving…", style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    if (save == Save.OFFLINE) {
        Panel(button = { EdgeButton(onClick = onHome) { Text("OK") } }) {
            Text("Saved on watch", style = MaterialTheme.typography.titleMedium)
            Caption("Uploads when online")
        }
        return
    }
    if (w == null) {
        LaunchedEffect(Unit) { onHome() }
        return
    }

    Confirm("Discard workout?", discarding, onDismiss = { discarding = false }) {
        discarding = false
        app.workouts.discard()
        onHome()
    }

    ListScreen(
        edgeButton = {
            EdgeButton(
                onClick = {
                    save = Save.SAVING
                    scope.launch { save = if (app.workouts.save()) Save.SAVED else Save.OFFLINE }
                },
                enabled = w.doneSets > 0,
            ) { Text("Save") }
        },
    ) {
        item { Title(w.title) }
        item {
            Text(
                clock((now - w.startedAt) / 1000),
                style = MaterialTheme.typography.displaySmall,
            )
        }
        item { Note("${count(w.doneSets, "set")} · ${units.format(w.volumeKg)}") }
        if (w.counted.isNotEmpty()) {
            item { Note("Reps counted right: ${w.counted.count { it.counted == it.reps }}/${w.counted.size}") }
        }
        if (w.doneSets == 0) item { Note("No sets logged") }
        else if (w.skippedSets > 0) item { Note("${count(w.skippedSets, "set")} skipped", MaterialTheme.colorScheme.tertiary) }
        item { Toggle("Private", w.hidden) { on -> app.workouts.update { it.copy(hidden = on) } } }
        item { Item("Resume", onClick = onResume) }
        item { Item("Discard", danger = true) { discarding = true } }
    }
}
