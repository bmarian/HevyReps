package bmarian.hevyreps.data

import android.content.Context
import androidx.core.content.edit
import bmarian.hevyreps.BuildConfig

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var countReps: Boolean
        get() = prefs.getBoolean("count_reps", true)
        set(value) = prefs.edit { putBoolean("count_reps", value) }

    var saveSensorData: Boolean
        get() = BuildConfig.DEBUG && prefs.getBoolean("save_sensor_data", true)
        set(value) = prefs.edit { putBoolean("save_sensor_data", value) }

    var rest: Int
        get() = prefs.getInt("rest", 90)
        set(value) = prefs.edit { putInt("rest", value) }

    var weightUnit: String
        get() = prefs.getString("weight_unit", null) ?: "kg"
        set(value) = prefs.edit { putString("weight_unit", value) }

    var distanceUnit: String
        get() = prefs.getString("distance_unit", null) ?: "kilometers"
        set(value) = prefs.edit { putString("distance_unit", value) }

    fun perSide(templateId: String): Boolean? =
        if (prefs.contains("per_side_$templateId")) prefs.getBoolean("per_side_$templateId", false) else null

    fun setPerSide(templateId: String, on: Boolean) = prefs.edit { putBoolean("per_side_$templateId", on) }

    fun stride(templateId: String): Double? = prefs.getFloat("stride_$templateId", 0f).toDouble().takeIf { it > 0 }

    fun learnStride(templateId: String, stride: Double) {
        if (stride !in 0.3..2.0) return
        val average = stride(templateId)?.let { (it + stride) / 2 } ?: stride
        prefs.edit { putFloat("stride_$templateId", average.toFloat()) }
    }

    var askedNotifications: Boolean
        get() = prefs.getBoolean("asked_notifications", false)
        set(value) = prefs.edit { putBoolean("asked_notifications", value) }
}
