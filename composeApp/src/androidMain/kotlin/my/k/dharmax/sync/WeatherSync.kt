package my.k.dharmax.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import my.k.dharmax.weather.HttpGet
import my.k.dharmax.weather.WeatherPacket
import my.k.dharmax.weather.WeatherSettings
import my.k.dharmax.weather.YandexWeatherParser
import java.util.Locale
import java.util.TimeZone

/**
 * Погода (Яндекс Погода, API v2) -> экраны погоды на часах. Запрос раз в час и только пока часы подключены;
 * на часы пакет уходит только если он изменился (Яндекс обновил наблюдение или сменилась часть суток).
 * Без ключа API или выбранной локации не делает ничего.
 */
class WeatherSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (String) -> Boolean,
) {
    private companion object {
        const val TAG = "WeatherSync"
        const val INTERVAL_MS = 60 * 60 * 1000L
        const val RETRY_MS = 10 * 60 * 1000L
        const val ENDPOINT = "https://api.weather.yandex.ru/v2/forecast"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val http = HttpGet()
    private var running = false
    private var job: Job? = null
    @Volatile private var lastSent: String? = null
    private val tick = Runnable { refresh() }

    fun start() {
        if (running) return
        running = true
        lastSent = null                    // часы могли перезагрузиться
        refreshNow()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        job?.cancel()
        job = null
    }

    /** Сразу обновить (сменили локацию или ключ). */
    fun refreshNow() {
        if (!running) return
        lastSent = null
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun refresh() {
        if (!running) return
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            val key = WeatherSettings.apiKey(context)
            val place = WeatherSettings.current(context)
            if (key.isEmpty() || place == null) {
                Log.i(TAG, "Погода не настроена (нужны ключ API и локация)")
                handler.post { if (running) handler.postDelayed(tick, INTERVAL_MS) }
                return@launch
            }
            var ok = false
            try {
                val url = "$ENDPOINT?lat=${"%.4f".format(Locale.US, place.lat)}&lon=${"%.4f".format(Locale.US, place.lon)}" +
                    "&lang=ru_RU&limit=2&hours=false&extra=false"
                val body = http.get(url, mapOf("X-Yandex-Weather-Key" to key))
                val report = YandexWeatherParser.parse(body, place.name, System.currentTimeMillis(), TimeZone.getDefault())
                val packet = WeatherPacket.build(report)
                ok = if (packet == lastSent) true else send(packet).also { if (it) lastSent = packet }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Погода недоступна: ${e.message}")
            }
            handler.post { if (running) handler.postDelayed(tick, if (ok) INTERVAL_MS else RETRY_MS) }
        }
    }
}
