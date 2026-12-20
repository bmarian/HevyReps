package bmarian.hevyreps.presentation

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign

/**
 * Calls [onStep] with 1 or -1 as the bezel or crown turns. A clicking bezel gives one step per
 * click; a smooth crown gives one per [CROWN_STEP] of scrolling. Takes focus when [active] turns
 * true, so it works again after a dialog or the text input closes.
 */
@Composable
fun Modifier.bezelSteps(active: Boolean, onStep: (Int) -> Unit): Modifier {
    val step by rememberUpdatedState(onStep)
    val focus = remember { FocusRequester() }
    val view = LocalView.current
    val context = LocalContext.current
    val clicks = remember { context.packageManager.hasSystemFeature("android.hardware.rotaryencoder.lowres") }
    val crownStep = with(LocalDensity.current) { CROWN_STEP.toPx() }
    var travelled by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(active) { if (active) focus.requestFocus() }

    return this
        .onRotaryScrollEvent { event ->
            travelled += event.verticalScrollPixels
            if (travelled != 0f && (clicks || abs(travelled) >= crownStep)) {
                step(sign(travelled).toInt())
                travelled = 0f
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            true
        }
        .focusRequester(focus)
        .focusable()
}

private val CROWN_STEP = 24.dp
