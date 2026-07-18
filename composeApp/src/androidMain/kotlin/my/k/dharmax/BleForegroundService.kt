package my.k.dharmax

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import my.k.dharmax.NotificationActionReceiver.Companion.ACTION_SEND_TEST
import my.k.dharmax.NotificationActionReceiver.Companion.ACTION_SYNC_TIME
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.jvm.java
//import my.k.dharmax.MainActivity                          // ← Для Intent
//import my.k.dharmax.NotificationActionReceiver             // ← Для действий из уведомления
//import my.k.dharmax.WatchTimeSync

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

    private var actionReceiver: NotificationActionReceiver? = null

    // ★ FIX 1: volatile для безопасного доступа из разных потоков
    @Volatile
    private var isRunning = false

    // ★ FIX 2: Явное хранение джоба коллекции для отмены
    private var stateCollectionJob: Job? = null

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val filter = IntentFilter().apply {
            addAction(NotificationActionReceiver.ACTION_SYNC_TIME)
            addAction(NotificationActionReceiver.ACTION_SEND_TEST)
        }

        // ★ Создаём и сохраняем экземпляр
        actionReceiver = NotificationActionReceiver()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(actionReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(actionReceiver, filter)
        }
        Log.d("BleService", "✅ Receiver registered")
    }

    @OptIn(FlowPreview::class)
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ★ НОВЫЙ: Обработка действий из уведомления
        when (intent?.action) {
            ACTION_SYNC_TIME, ACTION_SEND_TEST -> {
                // Действия уже обработаны в BroadcastReceiver, просто возвращаем
                return START_STICKY
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!isRunning) {
            isRunning = true
            startForeground(NOTIFICATION_ID, buildNotification("Подключение...", "INIT", false))

            stateCollectionJob?.cancel()
            stateCollectionJob = serviceScope.launch {
                WatchTimeSync.getInstance(this@BleForegroundService)
                    .state
                    .debounce(100)
                    .collect { state ->
                        val notificationManager =
                            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

                        val stateCode = when (state) {
                            is WatchTimeSync.BleState.Idle -> "IDLE"
                            is WatchTimeSync.BleState.Scanning -> "SCAN"
                            is WatchTimeSync.BleState.Connecting -> "CONN"
                            is WatchTimeSync.BleState.Connected -> "OK"
                            is WatchTimeSync.BleState.Syncing -> "SYNC"
                            is WatchTimeSync.BleState.SyncComplete -> "DONE"
                            is WatchTimeSync.BleState.Error -> "ERR"
                        }

                        // ★ НОВЫЙ: Определяем, подключено ли устройство, для показа кнопок
                        val isConnected = state is WatchTimeSync.BleState.Connected ||
                                state is WatchTimeSync.BleState.SyncComplete ||
                                state is WatchTimeSync.BleState.Syncing

                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildNotification(state.displayMessage, stateCode, isConnected)
                        )
                    }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()

        // ★ Отписываем ТОТ ЖЕ экземпляр
        actionReceiver?.let {
            try {
                unregisterReceiver(it)
                Log.d("BleService", "✅ Receiver unregistered")
            } catch (e: IllegalArgumentException) {
                Log.w("BleService", "Receiver already unregistered", e)
            }
        }
        actionReceiver = null

        stateCollectionJob?.cancel()
        serviceScope.cancel()
        isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ★ FIX 8: Добавлен параметр stateCode для отладки
    private fun buildNotification(text: String, stateCode: String = "", isConnected: Boolean): Notification {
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

        val syncIntent = Intent(this, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_SYNC_TIME
            setPackage(packageName)
        }
        val syncPendingIntent = PendingIntent.getBroadcast(
            this, 2, syncIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val testIntent = Intent(this, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_SEND_TEST
            setPackage(packageName)  // ★ Критично для Android 12+
        }
        val testPendingIntent = PendingIntent.getBroadcast(
            this, 3, testIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // ★ FIX 9: Таймстамп для отладки времени обновления
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DharmaX")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)

        // ★ Кнопка "Отключить" — всегда доступна
        builder.addAction(
            android.R.drawable.ic_menu_recent_history,
            "Отключить",
            stopPendingIntent
        )

        // ★ НОВЫЕ: Кнопки действий — только когда подключено
        if (isConnected) {
            builder.addAction(
                android.R.drawable.ic_menu_recent_history,
                "Время",
                syncPendingIntent
            )
            builder.addAction(
                android.R.drawable.ic_menu_recent_history,
                "Тест",
                testPendingIntent
            )
        }

        return builder.build()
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