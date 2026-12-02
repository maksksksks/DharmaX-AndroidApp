package my.k.dharmax.sync

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.media.MediaControlHandler

/**
 * Данные плеера на часы автоматически.
 *  - смена трека / паузы / исчезновение плеера -> пакет сразу (в нём уже есть позиция);
 *  - позиция отдельно - ТОЛЬКО пока на часах открыт экран плеера (часы сообщают об этом кодами
 *    0x20/0x21): при открытии экрана - сразу, затем раз в [DRIFT_SYNC_MS] для коррекции дрейфа
 *    (между пакетами часы двигают позицию сами), и после перемотки.
 * Пока экран плеера закрыт, периодического радиообмена нет вообще.
 */
class MediaSync(
    context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (String) -> Boolean,
) {
    private companion object {
        const val DRIFT_SYNC_MS = 15_000L
        const val SEEK_SETTLE_MS = 400L
    }

    private data class Key(val active: Boolean, val title: String, val artist: String, val durationSec: Int, val playing: Boolean)

    private val media = MediaControlHandler.getInstance(context)
    private val watch = WatchTimeSync.getInstance(context)
    private val jobs = ArrayList<Job>()
    private var ticker: Job? = null
    @Volatile private var playerOpen = false

    fun start() {
        playerOpen = false
        jobs += scope.launch {
            media.snapshot
                .map { Key(it.hasActiveSession, it.title, it.artist, it.durationSec, it.isPlaying) }
                .distinctUntilChanged()
                .collect { pushNow() }                      // первое значение - состояние при подключении
        }
        jobs += scope.launch {
            watch.actionEvents.collect { code ->
                when (code) {
                    BleProtocol.ACTION_SCREEN_PLAYER_OPENED -> { playerOpen = true; pushNow(); startTicker() }
                    BleProtocol.ACTION_SCREEN_PLAYER_CLOSED -> { playerOpen = false; ticker?.cancel(); ticker = null }
                    BleProtocol.ACTION_MEDIA_SEEK_BACK, BleProtocol.ACTION_MEDIA_SEEK_FWD ->
                        if (playerOpen) { delay(SEEK_SETTLE_MS); pushNow() }
                }
            }
        }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        ticker?.cancel()
        ticker = null
        playerOpen = false
    }

    private suspend fun pushNow() { send(media.livePacket()) }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive && playerOpen) {
                delay(DRIFT_SYNC_MS)
                if (playerOpen && media.snapshot.value.isPlaying) pushNow()   // на паузе позиция не меняется
            }
        }
    }
}
