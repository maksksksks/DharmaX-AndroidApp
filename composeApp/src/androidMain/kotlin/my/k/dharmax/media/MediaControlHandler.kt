package my.k.dharmax.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import kotlinx.coroutines.CoroutineScope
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
    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = refreshSnapshot()
        override fun onPlaybackStateChanged(state: PlaybackState?) = refreshSnapshot()
        override fun onSessionDestroyed() {
            activeController = null
            _snapshot.value = MediaSnapshot(hasActiveSession = false)
        }
    }

    private val _snapshot = MutableStateFlow(MediaSnapshot(hasActiveSession = false))
    val snapshot: StateFlow<MediaSnapshot> = _snapshot.asStateFlow()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindTo(controllers?.firstOrNull())
    }

    /** Начать слежение за активными медиасессиями. Вызывать один раз после выдачи доступа к уведомлениям. */
    fun start() {
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            bindTo(sessionManager.getActiveSessions(listenerComponent).firstOrNull())
        } catch (e: SecurityException) {
            Log.w(TAG, "Нет доступа к медиасессиям — включите доступ к уведомлениям", e)
        }
    }

    fun stop() {
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
    }

    /** Слушать команды с часов и применять их к активной медиасессии. */
    fun bindToWatch(watchSync: WatchTimeSync) {
        scope.launch {
            watchSync.actionEvents.collect { code ->
                when (code) {
                    BleProtocol.ACTION_MEDIA_PLAY_PAUSE -> togglePlayPause()
                    BleProtocol.ACTION_MEDIA_NEXT -> skipNext()
                    BleProtocol.ACTION_MEDIA_PREV -> skipPrevious()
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

    /** JSON для ручной отправки на часы (кнопка "Отправить состояние" на экране плеера). */
    fun buildStatePacket(): String {
        val snap = _snapshot.value
        return if (snap.hasActiveSession) {
            BleProtocol.mediaState(snap.title, snap.artist, snap.positionSec, snap.durationSec, snap.isPlaying)
        } else {
            BleProtocol.mediaState("Тестовый трек", "DharmaX", 42, 210, isPlaying = true)
        }
    }

    private fun bindTo(controller: MediaController?) {
        activeController?.unregisterCallback(controllerCallback)
        activeController = controller
        controller?.registerCallback(controllerCallback)
        refreshSnapshot()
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
