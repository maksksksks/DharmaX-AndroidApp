package my.k.dharmax.weather

import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.sync.WatchText
import org.json.JSONArray
import org.json.JSONObject

/**
 * Пакет погоды для часов (тип "weather"), ключи короткие: в пакет входит текущая погода и 4 следующих части суток,
 * а предел пакета - 512 байт.
 *
 * d: { loc, ts, c:{t,f,w,p,cl,cd,pt,ps}, f:[ {n,t,f,w,p,cl,cd,m,r} x4 ] }
 *   c  - сейчас: t температура, f ощущается, w ветер м/с, p давление мм рт.ст., cl облачность %,
 *        cd код условий, pt тип осадков (0/1 дождь/2 дождь со снегом/3 снег/4 град), ps сила осадков %
 *   f  - прогноз: n часть суток (0 ночь, 1 утро, 2 день, 3 вечер), m осадки мм, r вероятность осадков %
 */
object WeatherPacket {
    fun build(r: WeatherReport): String {
        val c = JSONObject().apply {
            put("t", r.now.tempC); put("f", r.now.feelsC); put("w", round1(r.now.windMs))
            put("p", r.now.pressureMm); put("cl", r.now.cloudPct); put("cd", r.now.cond)
            put("pt", r.now.precType); put("ps", r.now.precStrengthPct)
        }
        val f = JSONArray()
        for (p in r.next) f.put(
            JSONObject().apply {
                put("n", p.part.code); put("t", p.tempC); put("f", p.feelsC); put("w", round1(p.windMs))
                put("p", p.pressureMm); put("cl", p.cloudPct); put("cd", p.cond)
                put("m", round1(p.precMm)); put("r", p.precProbPct)
            },
        )
        val data = JSONObject().apply {
            put("loc", WatchText.truncateUtf8(r.place, 40))
            put("ts", WatchText.localSeconds(r.tsUtcSec * 1000))
            put("c", c); put("f", f)
        }
        return BleProtocol.weatherPacket(data)
    }

    private fun round1(v: Double): Double = Math.round(v * 10) / 10.0
}
