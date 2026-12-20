package bmarian.hevyreps.presentation

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.wear.input.RemoteInputIntentHelper
import bmarian.hevyreps.data.Settings

private const val KEY = "text"

/**
 * Returns a function that opens the watch's own text input (keyboard or voice) with the given
 * title. [onText] gets the cleaned text, and isn't called if nothing was entered.
 */
@Composable
fun rememberTextInput(onText: (String) -> Unit): (String) -> Unit {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val text = RemoteInput.getResultsFromIntent(data)?.getCharSequence(KEY)?.toString().orEmpty()
            Settings.clean(text).takeIf { it.isNotEmpty() }?.let(onText)
        }
    }
    return { title ->
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putTitleExtra(intent, title)
        RemoteInputIntentHelper.putRemoteInputsExtra(
            intent,
            listOf(RemoteInput.Builder(KEY).setLabel(title).build()),
        )
        launcher.launch(intent)
    }
}
