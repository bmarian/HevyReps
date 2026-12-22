package bmarian.hevyreps.hevy

import org.json.JSONObject

class HevyApi(private val auth: HevyAuth) {
    suspend fun get(path: String) = call(path, null)

    suspend fun post(path: String, body: JSONObject) = call(path, body)

    suspend fun all(path: String, key: String): List<JSONObject> {
        val items = mutableListOf<JSONObject>()
        var page = 1
        while (true) {
            val json = try {
                get("$path?page=$page&pageSize=10")
            } catch (e: HevyException) {
                if (e.status == 404) break else throw e
            }
            items += json.objects(key)
            if (++page > json.optInt("page_count", 1)) break
        }
        return items
    }

    private suspend fun call(path: String, body: JSONObject?): JSONObject = try {
        http("https://api.hevyapp.com/v1$path", body, auth.accessToken())
    } catch (e: HevyException) {
        if (e.status == 401) auth.disconnect()
        throw e
    }
}
