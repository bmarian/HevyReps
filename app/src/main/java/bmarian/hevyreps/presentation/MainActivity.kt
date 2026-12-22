package bmarian.hevyreps.presentation

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationManagerCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import bmarian.hevyreps.app
import bmarian.hevyreps.workout.WorkoutService

class MainActivity : ComponentActivity() {
    private val openWorkout = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (app.workouts.current.value != null) WorkoutService.start(this)
        openWorkout.value = intent.getBooleanExtra(OPEN_WORKOUT, false)
        setContent {
            MaterialTheme {
                AppScaffold { HevyRepsNav(app, openWorkout.value) { openWorkout.value = false } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(OPEN_WORKOUT, false)) openWorkout.value = true
    }

    override fun onStart() {
        super.onStart()
        visible = true
        NotificationManagerCompat.from(this).cancel(WorkoutService.REST_ID)
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    companion object {
        const val OPEN_WORKOUT = "open_workout"
        var visible = false
    }
}
