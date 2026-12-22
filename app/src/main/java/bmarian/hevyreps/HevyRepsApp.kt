package bmarian.hevyreps

import android.app.Application
import android.content.Context
import bmarian.hevyreps.data.SetStorage
import bmarian.hevyreps.data.Settings
import bmarian.hevyreps.hevy.HevyApi
import bmarian.hevyreps.hevy.HevyAuth
import bmarian.hevyreps.hevy.Library
import bmarian.hevyreps.sensors.SensorRecorder
import bmarian.hevyreps.workout.WorkoutService
import bmarian.hevyreps.workout.Workouts

class HevyRepsApp : Application() {
    val settings by lazy { Settings(this) }
    val auth by lazy { HevyAuth(this) }
    val api by lazy { HevyApi(auth) }
    val library by lazy { Library(this, api, settings) }
    val workouts by lazy { Workouts(this, api) }
    val recorder by lazy { SensorRecorder(this) }
    val storage by lazy { SetStorage(this) }

    override fun onCreate() {
        super.onCreate()
        WorkoutService.channels(this)
    }
}

val Context.app get() = applicationContext as HevyRepsApp
