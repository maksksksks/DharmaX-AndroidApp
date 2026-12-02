package my.k.dharmax.weather

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Ключ API Яндекс Погоды, выбранная локация и последние 5 локаций (SharedPreferences). */
object WeatherSettings {
    private const val PREFS = "weather"
    private const val KEY_API = "api_key"
    private const val KEY_CURRENT = "current"
    private const val KEY_HISTORY = "history"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun apiKey(c: Context): String = prefs(c).getString(KEY_API, "").orEmpty()
    fun setApiKey(c: Context, key: String) { prefs(c).edit().putString(KEY_API, key.trim()).apply() }

    fun current(c: Context): GeoPlace? = prefs(c).getString(KEY_CURRENT, null)?.let { decode(it) }

    fun history(c: Context): List<GeoPlace> {
        val arr = runCatching { JSONArray(prefs(c).getString(KEY_HISTORY, "[]")) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { decode(arr.getString(it)) }
    }

    /** Выбор локации: становится текущей и попадает в историю (последние 5). */
    fun select(c: Context, place: GeoPlace) {
        val h = LocationHistory.push(history(c), place)
        val arr = JSONArray().also { a -> h.forEach { a.put(encode(it)) } }
        prefs(c).edit().putString(KEY_CURRENT, encode(place)).putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun encode(p: GeoPlace) = JSONObject().put("n", p.name).put("la", p.lat).put("lo", p.lon).toString()
    private fun decode(s: String): GeoPlace? = runCatching {
        val o = JSONObject(s); GeoPlace(o.getString("n"), o.getDouble("la"), o.getDouble("lo"))
    }.getOrNull()
}
