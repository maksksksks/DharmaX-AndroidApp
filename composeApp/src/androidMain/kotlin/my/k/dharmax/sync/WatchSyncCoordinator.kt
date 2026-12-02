package my.k.dharmax.sync

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import my.k.dharmax.ble.WatchTimeSync

/**
 * Запускает синхронизацию календаря и новостей, пока часы подключены, и останавливает при потере связи.
 * Живёт в [my.k.dharmax.ble.BleForegroundService].
 */
class WatchSyncCoordinator(context: Context, private val scope: CoroutineScope) {

    companion object {
        private val _newsRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        private val newsRefresh: SharedFlow<Unit> = _newsRefresh.asSharedFlow()

        /** Просьба обновить новости сразу (после смены списка лент). */
        fun requestNewsRefresh() { _newsRefresh.tryEmit(Unit) }

        private val _weatherRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        private val weatherRefresh: SharedFlow<Unit> = _weatherRefresh.asSharedFlow()

        /** Просьба обновить погоду сразу (сменили локацию или ключ). */
        fun requestWeatherRefresh() { _weatherRefresh.tryEmit(Unit) }

        private val _phoneRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        private val phoneRefresh: SharedFlow<Unit> = _phoneRefresh.asSharedFlow()

        /** Включили автоотправку статуса телефона - отправить сразу. */
        fun requestPhoneStatusRefresh() { _phoneRefresh.tryEmit(Unit) }
    }

    private val watch = WatchTimeSync.getInstance(context)
    private val send: suspend (String) -> Boolean = { watch.sendJson(it) }
    private val calendar = CalendarSync(context, scope, send)
    private val news = NewsSync(context, scope, send)
    private val weather = WeatherSync(context, scope, send)
    private val phone = PhoneStatusSync(context, scope, send)
    private val media = MediaSync(context, scope, send)
    private val jobs = ArrayList<Job>()

    fun start() {
        jobs += scope.launch {
            // Syncing (синхронизация времени) - тоже "связь есть". Раньше isConnected мигал на ней:
            // синхронизация останавливалась и перезапускалась, пакеты шли заново.
            watch.state.map { it is WatchTimeSync.BleState.Connected || it is WatchTimeSync.BleState.Syncing ||
                it is WatchTimeSync.BleState.SyncComplete }.distinctUntilChanged().collect { connected ->
                if (connected) {
                    calendar.start(); news.start(); weather.start(); phone.start(); media.start()
                } else {
                    calendar.stop(); news.stop(); weather.stop(); phone.stop(); media.stop()
                }
            }
        }
        jobs += scope.launch { newsRefresh.collect { news.refreshNow() } }
        jobs += scope.launch { weatherRefresh.collect { weather.refreshNow() } }
        jobs += scope.launch { phoneRefresh.collect { phone.refreshNow() } }
        // Часы сообщают, что после (пере)загрузки у них пусто: новости и события нужно прислать заново
        jobs += scope.launch {
            watch.actionEvents.collect { code ->
                if (code == my.k.dharmax.ble.BleProtocol.ACTION_WATCH_STORE_EMPTY) { news.forceResend(); calendar.forceResend() }
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        calendar.stop()
        news.stop()
        weather.stop()
        phone.stop()
        media.stop()
    }
}
