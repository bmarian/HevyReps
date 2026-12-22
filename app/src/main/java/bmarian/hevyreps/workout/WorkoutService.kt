package bmarian.hevyreps.workout

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import bmarian.hevyreps.R
import bmarian.hevyreps.app
import bmarian.hevyreps.presentation.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WorkoutService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null
    private var restEnds: Long? = null
    private val alarms by lazy { getSystemService(AlarmManager::class.java) }
    private val onRestOver = AlarmManager.OnAlarmListener { restOver() }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val workout = app.workouts.current.value
        if (workout == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, ONGOING_ID, ongoing(workout), ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        if (watching == null) {
            watching = scope.launch {
                app.workouts.current.collect { if (it == null) stopSelf() else watchRest(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        alarms.cancel(onRestOver)
        super.onDestroy()
    }

    private fun watchRest(workout: Workout) {
        val ends = workout.restEndsAt.takeIf { workout.phase == Phase.REST }
        if (ends == restEnds) return
        val ranOut = ends == null && System.currentTimeMillis() >= (restEnds ?: Long.MAX_VALUE)
        restEnds = ends
        if (ranOut) return
        alarms.cancel(onRestOver)
        // Coroutine delays pause while the watch sleeps
        if (ends != null) alarms.setExact(AlarmManager.RTC_WAKEUP, ends, "rest", onRestOver, null)
    }

    private fun restOver() {
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1), alarm)
        app.workouts.update { it.endRest() }
        if (!MainActivity.visible) app.workouts.current.value?.let(::notifyRestOver)
    }

    private fun ongoing(workout: Workout): Notification {
        val builder = NotificationCompat.Builder(this, WORKOUT_CHANNEL)
            .setSmallIcon(R.drawable.ic_workout)
            .setContentTitle(workout.title)
            .setContentText("In progress")
            .setContentIntent(openApp(this))
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setOngoing(true)
            .setSilent(true)
        val zero = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - workout.startedAt)
        OngoingActivity.Builder(this, ONGOING_ID, builder)
            .setStaticIcon(R.drawable.ic_workout)
            .setTouchIntent(openApp(this))
            .setStatus(
                Status.Builder()
                    .addTemplate("#title# · #time#")
                    .addPart("title", Status.TextPart(workout.title))
                    .addPart("time", Status.StopwatchPart(zero))
                    .build()
            )
            .build()
            .apply(this)
        return builder.build()
    }

    private fun notifyRestOver(workout: Workout) {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
        if (granted != PackageManager.PERMISSION_GRANTED) return
        val next = workout.cursor?.let { "${workout.exercises[it.ex].title} · Set ${it.set + 1}" }
        val notification = NotificationCompat.Builder(this, REST_CHANNEL)
            .setSmallIcon(R.drawable.ic_workout)
            .setContentTitle("Rest over")
            .setContentText(next)
            .setContentIntent(openApp(this))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(REST_ID, notification)
    }

    companion object {
        private const val WORKOUT_CHANNEL = "workout"
        private const val REST_CHANNEL = "rest"
        private const val ONGOING_ID = 1
        const val REST_ID = 2

        fun channels(context: Context) = NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(WORKOUT_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Workout")
                    .build(),
                NotificationChannelCompat.Builder(REST_CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName("Rest over")
                    .setVibrationEnabled(false)
                    .setSound(null, null)
                    .build(),
            )
        )

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, WorkoutService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, WorkoutService::class.java))

        private fun openApp(context: Context) = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.OPEN_WORKOUT, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
