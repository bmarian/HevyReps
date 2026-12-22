package bmarian.hevyreps.presentation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OpenOnPhoneDialog
import androidx.wear.compose.material3.OpenOnPhoneDialogDefaults
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.openOnPhoneDialogCurvedText
import bmarian.hevyreps.R
import bmarian.hevyreps.hevy.HevyAuth
import bmarian.hevyreps.hevy.HevyException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun SignInScreen(auth: HevyAuth, onSignedIn: () -> Unit) {
    var job by remember { mutableStateOf<Job?>(null) }
    var phone by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val waiting = job?.isActive == true

    fun signIn() {
        error = null
        phone = true
        job = scope.launch {
            try {
                auth.connect()
                done = true
            } catch (e: HevyException) {
                error = e.message
            } finally {
                phone = false
                job = null
            }
        }
    }

    val phoneText = OpenOnPhoneDialogDefaults.text
    val phoneStyle = OpenOnPhoneDialogDefaults.curvedTextStyle
    OpenOnPhoneDialog(phone, { phone = false }, { openOnPhoneDialogCurvedText(phoneText, phoneStyle) })
    val doneStyle = ConfirmationDialogDefaults.curvedTextStyle
    SuccessConfirmationDialog(done, onSignedIn, { confirmationDialogCurvedText("Signed in", doneStyle) })

    Panel(
        backdrop = { if (waiting) CircularProgressIndicator(Modifier.fillMaxSize()) },
        button = {
            EdgeButton(
                onClick = { if (waiting) job?.cancel() else signIn() },
                colors = if (waiting) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
            ) { Text(if (waiting) "Cancel" else if (error != null) "Try again" else "Sign in") }
        },
    ) {
        when {
            waiting -> Text("Continue on your phone", style = MaterialTheme.typography.titleMedium)
            error != null -> Text(error.orEmpty(), style = MaterialTheme.typography.titleMedium)
            else -> {
                Icon(painterResource(R.drawable.ic_workout), null, Modifier.size(32.dp), MaterialTheme.colorScheme.primary)
                Text("HevyReps", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
