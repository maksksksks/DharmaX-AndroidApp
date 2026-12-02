package my.k.dharmax.weather

/** Точка на карте, выбранная пользователем (GPS не используется). */
data class GeoPlace(val name: String, val lat: Double, val lon: Double) {
    /** Ключ для сравнения: две записи с одним городом (с точностью ~1 км) считаются одной. */
    val key: String get() = "%.2f,%.2f".format(java.util.Locale.US, lat, lon)
}

/** Время суток по терминологии Яндекс Погоды; порядок = хронологический порядок внутри суток. */
enum class PartOfDay(val code: Int) { NIGHT(0), MORNING(1), DAY(2), EVENING(3) }

/** Код погодных условий для часов (расшифровка - в ТЗ на прошивку). */
object Cond {
    const val CLEAR = 0
    const val PARTLY_CLOUDY = 1
    const val CLOUDY = 2
    const val OVERCAST = 3
    const val LIGHT_RAIN = 4
    const val RAIN = 5
    const val HEAVY_RAIN = 6
    const val SLEET = 7
    const val LIGHT_SNOW = 8
    const val SNOW = 9
    const val HAIL = 10
    const val THUNDERSTORM = 11

    fun fromYandex(c: String?): Int = when (c) {
        "clear" -> CLEAR
        "partly-cloudy" -> PARTLY_CLOUDY
        "cloudy" -> CLOUDY
        "overcast" -> OVERCAST
        "drizzle", "light-rain" -> LIGHT_RAIN
        "rain", "moderate-rain", "continuous-heavy-rain" -> RAIN
        "heavy-rain", "showers" -> HEAVY_RAIN
        "wet-snow" -> SLEET
        "light-snow" -> LIGHT_SNOW
        "snow", "snow-showers" -> SNOW
        "hail" -> HAIL
        "thunderstorm", "thunderstorm-with-rain", "thunderstorm-with-hail" -> THUNDERSTORM
        else -> OVERCAST
    }
}

/** Текущая погода ("факт"). */
data class WeatherNow(
    val tempC: Int,
    val feelsC: Int,
    val windMs: Double,
    val pressureMm: Int,
    val cloudPct: Int,        // облачность 0..100
    val precType: Int,        // 0 нет, 1 дождь, 2 дождь со снегом, 3 снег, 4 град
    val precStrengthPct: Int, // сила осадков 0..100
    val cond: Int,
)

/** Прогноз на часть суток. */
data class WeatherPart(
    val part: PartOfDay,
    val tempC: Int,
    val feelsC: Int,
    val windMs: Double,
    val pressureMm: Int,
    val cloudPct: Int,
    val precMm: Double,
    val precProbPct: Int,
    val cond: Int,
)

data class WeatherReport(val place: String, val tsUtcSec: Long, val now: WeatherNow, val next: List<WeatherPart>)
