package my.k.dharmax.media

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.notifications.WatchNotificationService

/**
 * Мост между активной медиасессией Android (Spotify/YouTube Music/...) и
 * командами плеера с часов (CHAR_ACTION коды 0x10-0x12, см. ble_protocol_additions.md).
 *
 * Использует тот же компонент [WatchNotificationService], под который уже
 * запрашивается доступ к уведомлениям — этого достаточно, чтобы Android
 * разрешил читать активные медиасессии (без него getActiveSessions() бросает
 * SecurityException).
 */
class MediaControlHandler private constructor(private val context: Context) {

    companion object {
        private const val TAG = "MediaControlHandler"
        private const val SEEK_STEP_MS = 15_000L

        @Volatile
        private var INSTANCE: MediaControlHandler? = null

        fun getInstance(context: Context): MediaControlHandler =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: MediaControlHandler(context.applicationContext).also { INSTANCE = it }
            }
    }

    data class MediaSnapshot(
        val hasActiveSession: Boolean,
        val title: String = "",
        val artist: String = "",
        val positionSec: Int = 0,
        val durationSec: Int = 0,
        val isPlaying: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerComponent = ComponentName(context, WatchNotificationService::class.java)

    private var activeController: MediaController? = null
    private var controllers: List<MediaController> = emptyList()
    private var started = false
    private var bindJob: Job? = null

    // Колбэк висит на ВСЕХ активных сессиях: так видно, когда другой плеер начал играть
    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = refreshSnapshot()
        override fun onPlaybackStateChanged(state: PlaybackState?) { pickActive(); refreshSnapshot() }
        override fun onSessionDestroyed() = rebindAll(safeActiveSessions())
    }

    private val _snapshot = MutableStateFlow(MediaSnapshot(hasActiveSession = false))
    val snapshot: StateFlow<MediaSnapshot> = _snapshot.asStateFlow()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        rebindAll(list.orEmpty())
    }

    private fun safeActiveSessions(): List<MediaController> =
        try { sessionManager.getActiveSessions(listenerComponent) } catch (e: SecurityException) { emptyList() }

    /**
     * Начать слежение за медиасессиями. Идемпотентно: вызывается из Activity, из сервиса и из
     * [WatchNotificationService.onListenerConnected] (после обновления/переустановки приложения Android
     * заново подключает слушатель уведомлений - именно тогда сессии снова становятся доступны).
     */
    @Synchronized
    fun start() {
        if (started) return
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            started = true
            rebindAll(sessionManager.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            Log.w(TAG, "Нет доступа к медиасессиям - включите доступ к уведомлениям", e)
        }
    }

    @Synchronized
    fun stop() {
        started = false
        try { sessionManager.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        controllers.forEach { it.unregisterCallback(controllerCallback) }
        controllers = emptyList()
        activeController = null
        _snapshot.value = MediaSnapshot(hasActiveSession = false)
    }

    private fun rebindAll(list: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(controllerCallback) }
        controllers = list
        list.forEach { it.registerCallback(controllerCallback) }
        activeController = null
        pickActive()
        refreshSnapshot()
    }

    /** Играющая сессия важнее; иначе остаёмся на текущей (поставленный на паузу плеер НЕ теряется), иначе первая. */
    private fun pickActive() {
        activeController = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: activeController?.takeIf { it in controllers }
            ?: controllers.firstOrNull()
    }

    /** Слушать команды с часов и применять их к активной медиасессии. */
    @Synchronized
    fun bindToWatch(watchSync: WatchTimeSync) {
        if (bindJob?.isActive == true) return          // иначе после пересоздания Activity каждая кнопка выполнялась бы дважды
        bindJob = scope.launch {
            watchSync.actionEvents.collect { code ->
                when (code) {
                    BleProtocol.ACTION_MEDIA_PLAY_PAUSE -> togglePlayPause()
                    BleProtocol.ACTION_MEDIA_NEXT -> skipNext()
                    BleProtocol.ACTION_MEDIA_PREV -> skipPrevious()
                    BleProtocol.ACTION_MEDIA_SEEK_BACK -> seekBy(-SEEK_STEP_MS)
                    BleProtocol.ACTION_MEDIA_SEEK_FWD -> seekBy(SEEK_STEP_MS)
                    BleProtocol.ACTION_MEDIA_VOL_UP -> adjustVolume(AudioManager.ADJUST_RAISE)
                    BleProtocol.ACTION_MEDIA_VOL_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER)
                }
            }
        }
    }

    fun togglePlayPause() {
        val controller = activeController ?: return
        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing) controller.transportControls.pause() else controller.transportControls.play()
    }

    fun skipNext() {
        activeController?.transportControls?.skipToNext()
    }

    fun skipPrevious() {
        activeController?.transportControls?.skipToPrevious()
    }

    /** Перемотка на [deltaMs] от ТЕКУЩЕЙ позиции (система отдаёт точку отсчёта, поэтому позиция экстраполируется). */
    fun seekBy(deltaMs: Long) {
        val c = activeController ?: return
        val st = c.playbackState ?: return
        var pos = st.position
        if (pos == PlaybackState.PLAYBACK_POSITION_UNKNOWN) return
        if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var target = pos + deltaMs
        if (dur > 0) target = target.coerceAtMost(dur)
        c.transportControls.seekTo(target.coerceAtLeast(0))
    }

    /** Удалённое воспроизведение (Cast) регулирует сама сессия, локальное - громкость потока музыки. */
    fun adjustVolume(direction: Int) {
        val c = activeController
        if (c?.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            c.adjustVolume(direction, 0)
        } else {
            (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        }
    }

    /** Позиция с экстраполяцией: система отдаёт точку отсчёта, а не бегущее время. */
    private fun livePositionMs(c: MediaController): Long {
        val st = c.playbackState ?: return 0L
        var pos = st.position
        if (pos == PlaybackState.PLAYBACK_POSITION_UNKNOWN) return 0L
        if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        return pos.coerceAtLeast(0L)
    }

    /** Пакет с ТЕКУЩИМ состоянием плеера (позиция уже пересчитана) - для автоотправки на часы. Без плеера - пустой. */
    fun livePacket(): String {
        val c = activeController ?: return BleProtocol.mediaState("", "", 0, 0, false)
        val md = c.metadata
        val dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        return BleProtocol.mediaState(
            md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            (livePositionMs(c).coerceAtMost(if (dur > 0) dur else Long.MAX_VALUE) / 1000L).toInt(),
            (dur.coerceAtLeast(0L) / 1000L).toInt(),
            c.playbackState?.state == PlaybackState.STATE_PLAYING,
        )
    }

    /** JSON для ручной отправки на часы (кнопка "Отправить состояние" на экране плеера). */
    fun buildStatePacket(): String {
        val snap = _snapshot.value
        return if (snap.hasActiveSession) {
            BleProtocol.mediaState(snap.title, snap.artist, snap.positionSec, snap.durationSec, snap.isPlaying)
        } else {
            BleProtocol.mediaState("Тестовый трек", "DharmaX", 42, 210, isPlaying = true)
        }
    }

    private fun refreshSnapshot() {
        val controller = activeController
        if (controller == null) {
            _snapshot.value = MediaSnapshot(hasActiveSession = false)
            return
        }
        val metadata = controller.metadata
        val playback = controller.playbackState
        _snapshot.value = MediaSnapshot(
            hasActiveSession = true,
            title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
            artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
            positionSec = ((playback?.position ?: 0L) / 1000L).toInt(),
            durationSec = ((metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000L).toInt(),
            isPlaying = playback?.state == PlaybackState.STATE_PLAYING,
        )
    }
}
