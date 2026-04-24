package my.k.dharmax

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BleForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "ble_watch_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, BleForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BleForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.stopService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ★ FIX 1: volatile для безопасного доступа из разных потоков
    @Volatile
    private var isRunning = false

    // ★ FIX 2: Явное хранение джоба коллекции для отмены
    private var stateCollectionJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    @OptIn(FlowPreview::class)
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // ★ FIX 3: Атомарная проверка-установка
        if (!isRunning) {
            isRunning = true

            // Начальное уведомление
            startForeground(NOTIFICATION_ID, buildNotification("Подключение...", "INIT"))

            // ★ FIX 4: Отменяем предыдущую коллекцию перед запуском новой
            stateCollectionJob?.cancel()

            stateCollectionJob = serviceScope.launch {
                // ★ FIX 5: collect + debounce вместо collectLatest
                WatchTimeSync.getInstance(this@BleForegroundService)
                    .state
                    .debounce(100)  // Ждём 100мс без изменений перед обновлением
                    .collect { state ->
                        val notificationManager =
                            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

                        // ★ FIX 6: Передаём код состояния для отладки
                        val stateCode = when (state) {
                            is WatchTimeSync.BleState.Idle -> "IDLE"
                            is WatchTimeSync.BleState.Scanning -> "SCAN"
                            is WatchTimeSync.BleState.Connecting -> "CONN"
                            is WatchTimeSync.BleState.Connected -> "OK"
                            is WatchTimeSync.BleState.Syncing -> "SYNC"
                            is WatchTimeSync.BleState.SyncComplete -> "DONE"
                            is WatchTimeSync.BleState.Error -> "ERR"
                        }

                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildNotification(state.displayMessage, stateCode)
                        )
                    }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        // ★ FIX 7: Отменяем коллекцию перед отменой скоупа
        stateCollectionJob?.cancel()
        serviceScope.cancel()
        isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ★ FIX 8: Добавлен параметр stateCode для отладки
    private fun buildNotification(text: String, stateCode: String = ""): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, BleForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // ★ FIX 9: Таймстамп для отладки времени обновления
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DharmaX Watch")
            .setContentText(text)
            .setSubText(if (stateCode.isNotEmpty()) "[$stateCode] $timestamp" else timestamp)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentIntent(pendingIntent)
            .addAction(0, "Отключить", stopPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)  // ★ Не звенеть при каждом обновлении
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Статус часов",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Отображает статус подключения к часам DharmaX"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }
}