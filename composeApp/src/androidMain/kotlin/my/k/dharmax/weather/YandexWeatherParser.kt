package my.k.dharmax.weather

import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Разбор ответа Яндекс Погоды (API v2, /v2/forecast). Поля: fact{temp, feels_like, wind_speed, pressure_mm,
 * cloudness 0..1, prec_type, prec_strength 0..1, condition}, forecasts[]{parts{night,morning,day,evening{
 * temp_avg, feels_like, wind_speed, pressure_mm, cloudness, prec_mm, prec_prob, condition}}}.
 */
object YandexWeatherParser {
    const val NEXT_PARTS = 4

    fun partOfHour(hour: Int): PartOfDay = when (hour) {
        in 6..11 -> PartOfDay.MORNING
        in 12..17 -> PartOfDay.DAY
        in 18..23 -> PartOfDay.EVENING
        else -> PartOfDay.NIGHT
    }

    fun parse(json: String, place: String, nowMs: Long, tz: TimeZone): WeatherReport {
        val root = JSONObject(json)
        val f = root.getJSONObject("fact")
        val now = WeatherNow(
            tempC = f.getInt("temp"),
            feelsC = f.optInt("feels_like", f.getInt("temp")),
            windMs = f.optDouble("wind_speed", 0.0),
            pressureMm = f.optInt("pressure_mm", 0),
            cloudPct = (f.optDouble("cloudness", 0.0) * 100).roundToInt(),
            precType = f.optInt("prec_type", 0),
            precStrengthPct = (f.optDouble("prec_strength", 0.0) * 100).roundToInt(),
            cond = Cond.fromYandex(f.optString("condition")),
        )

        // Все части всех суток по порядку: ночь, утро, день, вечер, ночь следующих суток, ...
        val forecasts = root.optJSONArray("forecasts")
        val all = ArrayList<WeatherPart>()
        if (forecasts != null) for (i in 0 until forecasts.length()) {
            val parts = forecasts.getJSONObject(i).optJSONObject("parts") ?: continue
            for (p in PartOfDay.entries) {
                val o = parts.optJSONObject(p.name.lowercase()) ?: continue
                val t = o.optDouble("temp_avg", Double.NaN).takeUnless { it.isNaN() } ?: o.optDouble("temp", 0.0)
                all += WeatherPart(
                    part = p,
                    tempC = t.roundToInt(),
                    feelsC = o.optInt("feels_like", t.roundToInt()),
                    windMs = o.optDouble("wind_speed", 0.0),
                    pressureMm = o.optInt("pressure_mm", 0),
                    cloudPct = (o.optDouble("cloudness", 0.0) * 100).roundToInt(),
                    precMm = o.optDouble("prec_mm", 0.0),
                    precProbPct = o.optInt("prec_prob", 0),
                    cond = Cond.fromYandex(o.optString("condition")),
                )
            }
        }

        // Текущая часть суток по местному времени места: берём ровно 4 следующие за ней
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        val current = partOfHour(cal.get(Calendar.HOUR_OF_DAY))
        val firstDay = all.take(PartOfDay.entries.size)               // части сегодняшних суток
        val idx = firstDay.indexOfFirst { it.part == current }
        val start = if (idx >= 0) idx + 1 else 0
        // ts = время наблюдения: пока Яндекс не обновил данные, пакет не меняется и повторно не отправляется
        return WeatherReport(place, f.optLong("obs_time", nowMs / 1000), now, all.drop(start).take(NEXT_PARTS))
    }
}
