package my.k.dharmax.weather

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.json.JSONObject

class WeatherTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun part(t: Int, cond: String) =
        """{"temp_avg":$t,"feels_like":${t - 3},"wind_speed":3.5,"pressure_mm":750,"cloudness":0.5,"prec_mm":0.4,"prec_prob":30,"condition":"$cond"}"""

    private fun day(base: Int) = """{"parts":{"night":${part(base, "clear")},"morning":${part(base + 1, "cloudy")},""" +
        """"day":${part(base + 2, "light-rain")},"evening":${part(base + 3, "snow")}}}"""

    private val body = """{"now":1700000000,"fact":{"temp":-3,"feels_like":-8,"wind_speed":4.4,"pressure_mm":752,
        "cloudness":0.75,"prec_type":3,"prec_strength":0.5,"condition":"light-snow","obs_time":1699999000},
        "forecasts":[${day(-5)},${day(0)}]}"""

    // 2023-11-14 22:13 UTC (вечер) и 2023-11-15 10:00 UTC (утро), 14:00 (день), 03:00 (ночь)
    private fun at(h: Int, d: Int = 14) = java.util.Calendar.getInstance(utc).apply { clear(); set(2023, 10, d, h, 0) }.timeInMillis

    @Test fun factIsParsed() {
        val r = YandexWeatherParser.parse(body, "Москва", at(22), utc)
        assertEquals(-3, r.now.tempC); assertEquals(-8, r.now.feelsC)
        assertEquals(752, r.now.pressureMm); assertEquals(75, r.now.cloudPct)
        assertEquals(3, r.now.precType); assertEquals(50, r.now.precStrengthPct)
        assertEquals(Cond.LIGHT_SNOW, r.now.cond)
        assertEquals(1699999000L, r.tsUtcSec)
    }

    @Test fun nextFourPartsFollowCurrentPart() {
        // вечер -> ночь, утро, день, вечер следующих суток
        val evening = YandexWeatherParser.parse(body, "X", at(22), utc)
        assertEquals(listOf(PartOfDay.NIGHT, PartOfDay.MORNING, PartOfDay.DAY, PartOfDay.EVENING), evening.next.map { it.part })
        assertEquals(listOf(0, 1, 2, 3), evening.next.map { it.tempC })           // вся вторая сутки (base = 0)
        // утро -> день, вечер (сегодня), ночь, утро (завтра)
        val morning = YandexWeatherParser.parse(body, "X", at(8), utc)
        assertEquals(listOf(PartOfDay.DAY, PartOfDay.EVENING, PartOfDay.NIGHT, PartOfDay.MORNING), morning.next.map { it.part })
        assertEquals(listOf(-3, -2, 0, 1), morning.next.map { it.tempC })
        // ночь -> утро, день, вечер, ночь
        val night = YandexWeatherParser.parse(body, "X", at(3), utc)
        assertEquals(PartOfDay.MORNING, night.next.first().part)
        assertEquals(4, night.next.size)
    }

    @Test fun partOfHourBoundaries() {
        assertEquals(PartOfDay.NIGHT, YandexWeatherParser.partOfHour(5)); assertEquals(PartOfDay.MORNING, YandexWeatherParser.partOfHour(6))
        assertEquals(PartOfDay.DAY, YandexWeatherParser.partOfHour(12)); assertEquals(PartOfDay.EVENING, YandexWeatherParser.partOfHour(18))
        assertEquals(PartOfDay.NIGHT, YandexWeatherParser.partOfHour(0))
    }

    @Test fun conditionMapping() {
        assertEquals(Cond.CLEAR, Cond.fromYandex("clear")); assertEquals(Cond.THUNDERSTORM, Cond.fromYandex("thunderstorm-with-rain"))
        assertEquals(Cond.SLEET, Cond.fromYandex("wet-snow")); assertEquals(Cond.OVERCAST, Cond.fromYandex("что-то новое"))
    }

    @Test fun packetShapeAndSize() {
        val r = YandexWeatherParser.parse(body, "Очень длинное название населённого пункта, Область, Страна", at(22), utc)
        val json = my.k.dharmax.ble.BleProtocol.let { WeatherPacket.build(r) }
        assertTrue(my.k.dharmax.sync.WatchText.utf8Size(json) <= my.k.dharmax.sync.WatchText.MAX_PACKET_BYTES, "size=${my.k.dharmax.sync.WatchText.utf8Size(json)}")
        val o = JSONObject(json)
        assertEquals("weather", o.getString("t"))
        val d = o.getJSONObject("d")
        assertEquals(-3, d.getJSONObject("c").getInt("t")); assertEquals(4, d.getJSONArray("f").length())
        assertEquals(0, d.getJSONArray("f").getJSONObject(0).getInt("n"))          // следующая часть - ночь
        assertTrue(d.getString("loc").endsWith("..."))
    }

    @Test fun packetIsStableUntilYandexUpdates() {
        val a = WeatherPacket.build(YandexWeatherParser.parse(body, "М", at(22), utc))
        val b = WeatherPacket.build(YandexWeatherParser.parse(body, "М", at(22) + 60_000, utc))
        assertEquals(a, b)                                                          // другой момент запроса, те же данные = тот же пакет
    }

    @Test fun geocodingParsing() {
        val json = """{"results":[{"name":"Москва","latitude":55.75,"longitude":37.62,"country":"Россия","admin1":"Москва"},
            {"name":"Москва","latitude":57.8,"longitude":-103.2,"country":"США","admin1":"Айдахо"},{"name":"","latitude":1,"longitude":2}]}"""
        val r = GeoSearch.parse(json)
        assertEquals(2, r.size)
        assertEquals("Москва, Россия", r[0].name)                                   // повтор названия региона не дублируется
        assertEquals("Москва, Айдахо, США", r[1].name)
        assertEquals(emptyList(), GeoSearch.parse("{}"))
        assertTrue(GeoSearch.url("Нижний Новгород").contains("name=%D0%9D"))
    }

    @Test fun locationHistoryKeepsFiveMostRecentWithoutDuplicates() {
        var h = emptyList<GeoPlace>()
        for (i in 1..7) h = LocationHistory.push(h, GeoPlace("C$i", 50.0 + i, 30.0))
        assertEquals(listOf("C7", "C6", "C5", "C4", "C3"), h.map { it.name })
        h = LocationHistory.push(h, GeoPlace("C5 again", 55.0, 30.0001))            // тот же город (в пределах ~1 км)
        assertEquals("C5 again", h.first().name)
        assertEquals(5, h.size)
        assertEquals(1, h.count { it.key == GeoPlace("x", 55.0, 30.0).key })
    }
}
