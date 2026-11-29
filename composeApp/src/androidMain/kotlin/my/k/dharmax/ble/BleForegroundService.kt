package my.k.dharmax.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import my.k.dharmax.R
import my.k.dharmax.notifications.NotificationActionReceiver
import my.k.dharmax.notifications.NotificationActionReceiver.Companion.ACTION_SEND_TEST
import my.k.dharmax.notifications.NotificationActionReceiver.Companion.ACTION_SYNC_TIME
import my.k.dharmax.media.MediaControlHandler
import my.k.dharmax.sync.WatchSyncCoordinator
import my.k.dharmax.ui.MainActivity

class BleForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "ble_watch_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, BleForegroundService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BleForegroundService::class.java).apply { action = ACTION_STOP })
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var actionReceiver: NotificationActionReceiver? = null

    @Volatile
    private var isRunning = false
    private var stateCollectionJob: Job? = null
    private var syncCoordinator: WatchSyncCoordinator? = null   // календарь и новости, пока часы подключены

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val filter = IntentFilter().apply {
            addAction(ACTION_SYNC_TIME)
            addAction(ACTION_SEND_TEST)
        }
        actionReceiver = NotificationActionReceiver()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(actionReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(actionReceiver, filter)
        }
        Log.d("BleService", "Receiver registered")
    }

    @OptIn(FlowPreview::class)
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SYNC_TIME, ACTION_SEND_TEST -> return START_STICKY // уже обработано в NotificationActionReceiver
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!isRunning) {
            isRunning = true
            startForeground(NOTIFICATION_ID, buildNotification("Подключение...", isConnected = false))

            // Плеер должен работать и без открытого экрана приложения (кнопки часов -> медиасессия)
            MediaControlHandler.getInstance(this).apply {
                start()
                bindToWatch(WatchTimeSync.getInstance(this@BleForegroundService))
            }

            syncCoordinator = WatchSyncCoordinator(this, serviceScope).also { it.start() }

            stateCollectionJob?.cancel()
            stateCollectionJob = serviceScope.launch {
                WatchTimeSync.getInstance(this@BleForegroundService)
                    .state
                    .debounce(100)
                    .collect { state ->
                        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        val isConnected = state is WatchTimeSync.BleState.Connected ||
                                state is WatchTimeSync.BleState.SyncComplete ||
                                state is WatchTimeSync.BleState.Syncing
                        manager.notify(NOTIFICATION_ID, buildNotification(state.displayMessage, isConnected))
                    }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        actionReceiver?.let {
            try {
                unregisterReceiver(it)
                Log.d("BleService", "Receiver unregistered")
            } catch (e: IllegalArgumentException) {
                Log.w("BleService", "Receiver already unregistered", e)
            }
        }
        actionReceiver = null
        stateCollectionJob?.cancel()
        syncCoordinator?.stop()
        syncCoordinator = null
        serviceScope.cancel()
        isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(text: String, isConnected: Boolean): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, BleForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val syncIntent = PendingIntent.getBroadcast(
            this, 2,
            Intent(this, NotificationActionReceiver::class.java).apply {
                action = ACTION_SYNC_TIME
                setPackage(packageName)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val testIntent = PendingIntent.getBroadcast(
            this, 3,
            Intent(this, NotificationActionReceiver::class.java).apply {
                action = ACTION_SEND_TEST
                setPackage(packageName)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DharmaX")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_recent_history, "Отключить", stopIntent)

        if (isConnected) {
            builder.addAction(android.R.drawable.ic_menu_recent_history, "Время", syncIntent)
            builder.addAction(android.R.drawable.ic_menu_recent_history, "Тест", testIntent)
        }

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Статус часов", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Отображает статус подключения к часам DharmaX"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }
}
