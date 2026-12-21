package bmarian.hevyreps.hevy

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.core.net.toUri
import androidx.wear.phone.interactions.authentication.CodeChallenge
import androidx.wear.phone.interactions.authentication.CodeVerifier
import androidx.wear.phone.interactions.authentication.OAuthRequest
import androidx.wear.phone.interactions.authentication.OAuthResponse
import androidx.wear.phone.interactions.authentication.RemoteAuthClient
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

class HevyException(message: String, val status: Int = 0) : Exception(message)

class HevyAuth(private val context: Context) {
    private val file = File(context.noBackupFilesDir, "hevy_tokens.json")
    private val lock = Mutex()

    val username: String? get() = load()?.optString("username")?.ifEmpty { null }

    suspend fun connect() {
        val state = randomState()
        val verifier = CodeVerifier()
        val url = askPhone(
            OAuthRequest.Builder(context)
                .setAuthProviderUrl("$AUTHORIZE_URL?state=$state".toUri())
                .setClientId(CLIENT_ID)
                .setCodeChallenge(CodeChallenge(verifier))
                .build()
        )
        if (url.getQueryParameter("state") != state) throw HevyException("Sign-in didn't match")
        url.getQueryParameter("error")?.let {
            throw HevyException(if (it == "access_denied") "Access denied" else "Sign-in failed: $it")
        }
        val code = url.getQueryParameter("code") ?: throw HevyException("No code from Hevy")
        val body = JSONObject().put("code", code).put("code_verifier", verifier.value)
        lock.withLock { save(post("/oauth/token", body)) }
    }

    suspend fun accessToken(): String? = lock.withLock {
        val tokens = load() ?: return null
        if (System.currentTimeMillis() < tokens.getLong("expires_at") - 60_000) {
            return tokens.getString("access_token")
        }
        val fresh = try {
            post("/oauth/refresh", JSONObject().put("refresh_token", tokens.getString("refresh_token")))
        } catch (e: HevyException) {
            if (e.status in 400..499) file.delete()
            throw e
        }
        save(fresh.put("username", tokens.optString("username")).put("user_id", tokens.optString("user_id")))
        fresh.getString("access_token")
    }

    fun disconnect() {
        file.delete()
    }

    private suspend fun askPhone(request: OAuthRequest): Uri {
        val client = RemoteAuthClient.create(context)
        try {
            return suspendCancellableCoroutine { cont ->
                client.sendAuthorizationRequest(request, Runnable::run, object : RemoteAuthClient.Callback() {
                    override fun onAuthorizationResponse(request: OAuthRequest, response: OAuthResponse) {
                        val url = response.responseUrl
                        if (url != null) cont.resume(url)
                        else cont.resumeWithException(authError(response.errorCode))
                    }

                    override fun onAuthorizationError(request: OAuthRequest, errorCode: Int) {
                        cont.resumeWithException(authError(errorCode))
                    }
                })
            }
        } finally {
            client.close()
        }
    }

    private fun authError(code: Int) = HevyException(
        if (code == RemoteAuthClient.ERROR_PHONE_UNAVAILABLE) "Phone not connected" else "Sign-in failed ($code)"
    )

    private suspend fun post(path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val conn = URL(SERVER + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            val text = (if (status < 400) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status != 200) throw HevyException("Hevy said no ($status)", status)
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun load() = if (file.exists()) JSONObject(file.readText()) else null

    private fun save(tokens: JSONObject) {
        val expiresAt = System.currentTimeMillis() + tokens.getLong("expires_in") * 1000
        file.writeText(tokens.put("expires_at", expiresAt).toString())
    }

    private fun randomState(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private companion object {
        const val AUTHORIZE_URL = "https://hevy.com/oauth/authorize"
        const val SERVER = "https://hevy.ionuthada.online"
        const val CLIENT_ID = "c9ee8ea2e6e7b3a9fb7581322df4786e"
    }
}
