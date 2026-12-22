package bmarian.hevyreps.hevy

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

class HevyException(message: String, val status: Int = 0) : Exception(message)

suspend fun http(url: String, body: JSONObject? = null, token: String? = null) = withContext(Dispatchers.IO) {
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
        if (status !in 200..299) throw HevyException("Hevy error $status", status)
        JSONObject(conn.inputStream.bufferedReader().use { it.readText() }.ifBlank { "{}" })
    } catch (_: IOException) {
        throw HevyException("No connection")
    } catch (_: JSONException) {
        throw HevyException("Bad reply from Hevy")
    } finally {
        conn.disconnect()
    }
}
