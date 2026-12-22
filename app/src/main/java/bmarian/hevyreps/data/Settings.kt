package bmarian.hevyreps.data

import android.content.Context
import androidx.core.content.edit

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var countReps: Boolean
        get() = prefs.getBoolean("count_reps", true)
        set(value) = prefs.edit { putBoolean("count_reps", value) }

    var saveSensorData: Boolean
        get() = prefs.getBoolean("save_sensor_data", true)
        set(value) = prefs.edit { putBoolean("save_sensor_data", value) }

    var rest: Int
        get() = prefs.getInt("rest", 90)
        set(value) = prefs.edit { putInt("rest", value) }

    var weightUnit: String
        get() = prefs.getString("weight_unit", null) ?: "kg"
        set(value) = prefs.edit { putString("weight_unit", value) }

    var askedNotifications: Boolean
        get() = prefs.getBoolean("asked_notifications", false)
        set(value) = prefs.edit { putBoolean("asked_notifications", value) }
}
