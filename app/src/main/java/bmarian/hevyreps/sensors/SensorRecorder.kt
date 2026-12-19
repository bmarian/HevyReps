package bmarian.hevyreps.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread

/** One sensor reading. `t` is the event timestamp in nanoseconds (elapsed realtime). */
data class Sample(val t: Long, val x: Float, val y: Float, val z: Float)

/** Everything recorded during one set. Accelerometer in m/s², gyroscope in rad/s. */
data class Recording(val accel: List<Sample>, val gyro: List<Sample>) {
    val durationSec: Double
        get() {
            val all = accel + gyro
            if (all.size < 2) return 0.0
            return (all.maxOf { it.t } - all.minOf { it.t }) / 1e9
        }

    fun rateHz(samples: List<Sample>): Double {
        if (samples.size < 2) return 0.0
        return (samples.size - 1) / ((samples.last().t - samples.first().t) / 1e9)
    }
}

/**
 * Records raw accelerometer and gyroscope data on a background thread.
 * The screen must stay on while recording: most watches stop delivering
 * non-wakeup sensor events when the display turns off.
 */
class SensorRecorder(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(SensorManager::class.java)
    val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val lock = Any()
    private val accel = ArrayList<Sample>(20_000)
    private val gyro = ArrayList<Sample>(20_000)
    private var thread: HandlerThread? = null

    @Volatile
    var isRecording = false
        private set

    fun start() {
        if (isRecording) return
        synchronized(lock) {
            accel.clear()
            gyro.clear()
        }
        val t = HandlerThread("hevyreps-sensors").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        accelSensor?.let { sensorManager.registerListener(this, it, SAMPLING_PERIOD_US, handler) }
        gyroSensor?.let { sensorManager.registerListener(this, it, SAMPLING_PERIOD_US, handler) }
        isRecording = true
    }

    fun stop(): Recording {
        if (isRecording) {
            sensorManager.unregisterListener(this)
            thread?.quitSafely()
            thread = null
            isRecording = false
        }
        return snapshot()
    }

    fun snapshot(): Recording = synchronized(lock) { Recording(accel.toList(), gyro.toList()) }

    override fun onSensorChanged(event: SensorEvent) {
        val sample = Sample(event.timestamp, event.values[0], event.values[1], event.values[2])
        synchronized(lock) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> accel.add(sample)
                Sensor.TYPE_GYROSCOPE -> gyro.add(sample)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        /** 100 Hz. Rates up to 200 Hz need no extra permission. */
        const val SAMPLING_PERIOD_US = 10_000
    }
}
