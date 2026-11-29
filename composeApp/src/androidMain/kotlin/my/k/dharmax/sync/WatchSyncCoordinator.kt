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
    }

    private val watch = WatchTimeSync.getInstance(context)
    private val send: suspend (String) -> Boolean = { watch.sendJson(it) }
    private val calendar = CalendarSync(context, scope, send)
    private val news = NewsSync(context, scope, send)
    private val jobs = ArrayList<Job>()

    fun start() {
        jobs += scope.launch {
            // Syncing (синхронизация времени) - тоже "связь есть". Раньше isConnected мигал на ней:
            // синхронизация останавливалась и перезапускалась, пакеты шли заново.
            watch.state.map { it is WatchTimeSync.BleState.Connected || it is WatchTimeSync.BleState.Syncing ||
                it is WatchTimeSync.BleState.SyncComplete }.distinctUntilChanged().collect { connected ->
                if (connected) { calendar.start(); news.start() } else { calendar.stop(); news.stop() }
            }
        }
        jobs += scope.launch { newsRefresh.collect { news.refreshNow() } }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        calendar.stop()
        news.stop()
    }
}
