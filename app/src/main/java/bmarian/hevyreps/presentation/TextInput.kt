package bmarian.hevyreps.presentation

import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.wear.input.RemoteInputIntentHelper

private const val KEY = "text"
private const val MAX_LENGTH = 30

@Composable
fun rememberTextInput(title: String, onText: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val text = result.data
            ?.let { RemoteInput.getResultsFromIntent(it) }
            ?.getCharSequence(KEY)
            ?.let { clean(it) }
        if (!text.isNullOrEmpty()) onText(text)
    }
    return {
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        val input = RemoteInput.Builder(KEY).setLabel(title).build()
        RemoteInputIntentHelper.putTitleExtra(intent, title)
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
        launcher.launch(intent)
    }
}

// Labels are saved on one line, separated by semicolons.
private fun clean(text: CharSequence) =
    text.replace(Regex("[;\\s]+"), " ").trim().take(MAX_LENGTH).trim()
