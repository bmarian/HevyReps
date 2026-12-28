package bmarian.hevyreps.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.timeTextCurvedText
import androidx.wear.compose.material3.timeTextSeparator
import bmarian.hevyreps.workout.Workouts
import kotlinx.coroutines.delay

@Composable
fun ListScreen(
    state: TransformingLazyColumnState = rememberTransformingLazyColumnState(),
    timeText: (@Composable () -> Unit)? = null,
    edgeButton: (@Composable BoxScope.() -> Unit)? = null,
    content: TransformingLazyColumnScope.() -> Unit,
) {
    val list = @Composable { padding: PaddingValues ->
        TransformingLazyColumn(state = state, contentPadding = padding, content = content)
    }
    if (edgeButton == null) {
        ScreenScaffold(scrollState = state, timeText = timeText) { list(it) }
    } else {
        ScreenScaffold(scrollState = state, edgeButton = edgeButton, timeText = timeText) { list(it) }
    }
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    timeText: (@Composable () -> Unit)? = null,
    backdrop: @Composable BoxScope.() -> Unit = {},
    button: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    ScreenScaffold(timeText = timeText) { _ ->
        Box(modifier.fillMaxSize()) {
            backdrop()
            Column(
                modifier = Modifier.align(Alignment.Center).padding(start = 22.dp, end = 22.dp, bottom = 34.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = content,
            )
            Box(Modifier.align(Alignment.BottomCenter)) { button() }
        }
    }
}

@Composable
fun Title(text: String) {
    ListHeader(Modifier.fillMaxWidth()) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
fun Note(text: String, color: Color = Color.Unspecified) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth(),
        color = color,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun Caption(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Item(
    text: String,
    detail: String? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        secondaryLabel = detail?.let { { Text(it) } },
        colors = when {
            primary -> ButtonDefaults.buttonColors()
            danger -> ButtonDefaults.filledTonalButtonColors(contentColor = MaterialTheme.colorScheme.error)
            else -> ButtonDefaults.filledTonalButtonColors()
        },
        label = { Text(text) },
    )
}

@Composable
fun Toggle(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    SwitchButton(checked = on, onCheckedChange = onChange, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

@Composable
fun MinusPlus(value: String, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalIconButton(onClick = { onChange(-1) }) { Icon(Icons.Filled.Minus, contentDescription = "Less") }
        Text(value, style = MaterialTheme.typography.displayMedium)
        FilledTonalIconButton(onClick = { onChange(1) }) { Icon(Icons.Filled.Add, contentDescription = "More") }
    }
}

@Composable
fun Confirm(title: String, visible: Boolean, onDismiss: () -> Unit, text: String? = null, onConfirm: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(onClick = {
                onDismiss()
                onConfirm()
            })
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
}

@Composable
fun Ring(progress: Float) {
    // The indicator only follows state read inside its lambda
    val current by rememberUpdatedState(progress.coerceIn(0f, 1f))
    CircularProgressIndicator({ current }, Modifier.fillMaxSize())
}

@Composable
fun Clock(label: String) {
    val style = TimeTextDefaults.timeTextStyle(color = MaterialTheme.colorScheme.primary)
    TimeText { time ->
        timeTextCurvedText(label, style)
        timeTextSeparator()
        timeTextCurvedText(time)
    }
}

@Composable
fun rememberNow(periodMs: Long = 1000): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        value = System.currentTimeMillis()
        delay(periodMs - value % periodMs)
    }
}

@Composable
fun KeepScreenOn(workouts: Workouts) {
    val view = LocalView.current
    val active = workouts.current.collectAsState().value != null
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}
