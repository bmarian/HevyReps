package bmarian.hevyreps.hevy

import org.json.JSONArray
import org.json.JSONObject

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

fun JSONObject.objects(key: String) = optJSONArray(key)?.objects().orEmpty()

fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifEmpty { null }

fun JSONObject.int(key: String) = if (isNull(key)) null else optInt(key)

fun JSONObject.long(key: String) = if (isNull(key)) null else optLong(key)

fun JSONObject.number(key: String) = if (isNull(key)) null else optDouble(key).takeUnless { it.isNaN() }
