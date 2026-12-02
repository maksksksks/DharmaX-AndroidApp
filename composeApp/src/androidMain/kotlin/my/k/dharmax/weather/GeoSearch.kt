package my.k.dharmax.weather

import org.json.JSONObject
import java.net.URLEncoder

/**
 * Поиск города по названию (Open-Meteo Geocoding: бесплатно, без ключа). Яндекс Погода принимает только
 * координаты, а GPS по условию не используется - координаты берутся из выбранного пользователем места.
 */
object GeoSearch {
    fun url(query: String, count: Int = 5): String =
        "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(query.trim(), "UTF-8")}&count=$count&language=ru&format=json"

    fun parse(json: String): List<GeoPlace> {
        val arr = JSONObject(json).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<GeoPlace>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("name")
            if (name.isEmpty() || !o.has("latitude") || !o.has("longitude")) continue
            val region = listOf(o.optString("admin1"), o.optString("country")).filter { it.isNotEmpty() && it != name }
            out += GeoPlace(if (region.isEmpty()) name else "$name, ${region.joinToString(", ")}", o.getDouble("latitude"), o.getDouble("longitude"))
        }
        return out
    }

    fun search(query: String, http: HttpGet = HttpGet()): List<GeoPlace> {
        if (query.isBlank()) return emptyList()
        return parse(http.get(url(query)))
    }
}
