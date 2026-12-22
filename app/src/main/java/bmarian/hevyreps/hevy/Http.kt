package bmarian.hevyreps.hevy

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class HevyException(message: String, val status: Int = 0) : Exception(message)

suspend fun http(url: String, body: JSONObject? = null, token: String? = null): JSONObject =
    withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val status = conn.responseCode
                val text = (if (status < 400) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) throw HevyException("Hevy error $status", status)
                if (text.isBlank()) JSONObject() else JSONObject(text)
            } finally {
                conn.disconnect()
            }
        } catch (_: IOException) {
            throw HevyException("No connection")
        } catch (_: JSONException) {
            throw HevyException("Bad reply from Hevy")
        }
    }

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifEmpty { null }

fun JSONObject.int(key: String) = if (isNull(key)) null else optInt(key)

fun JSONObject.number(key: String) = if (isNull(key)) null else optDouble(key).takeUnless { it.isNaN() }

fun JSONObject.objects(key: String) = optJSONArray(key)?.objects().orEmpty()
