package bmarian.hevyreps.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread

private const val SAMPLING_PERIOD_US = 10_000

data class Sample(val t: Long, val x: Float, val y: Float, val z: Float)

data class Recording(val accel: List<Sample>, val gyro: List<Sample>) {
    val durationSec get() = maxOf(accel.durationSec, gyro.durationSec)
}

val List<Sample>.durationSec get() = if (size < 2) 0.0 else (last().t - first().t) / 1e9
val List<Sample>.rateHz get() = if (size < 2) 0.0 else (size - 1) / durationSec

class SensorRecorder(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val accelSensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel = ArrayList<Sample>()
    private val gyro = ArrayList<Sample>()
    private var thread: HandlerThread? = null

    val hasGyro = gyroSensor != null

    fun start() {
        if (thread != null) return
        synchronized(this) {
            accel.clear()
            gyro.clear()
        }
        val newThread = HandlerThread("sensors").apply { start() }
        val handler = Handler(newThread.looper)
        for (sensor in listOfNotNull(accelSensor, gyroSensor)) {
            manager.registerListener(this, sensor, SAMPLING_PERIOD_US, handler)
        }
        thread = newThread
    }

    fun stop(): Recording {
        manager.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        return snapshot()
    }

    @Synchronized
    fun snapshot() = Recording(accel.toList(), gyro.toList())

    @Synchronized
    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        val samples = if (event.sensor.type == Sensor.TYPE_GYROSCOPE) gyro else accel
        samples.add(Sample(event.timestamp, x, y, z))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
