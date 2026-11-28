package my.k.dharmax.notifications

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import my.k.dharmax.R
import my.k.dharmax.ble.BleForegroundService
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.ui.MainActivity

/**
 * Обработчик действий из уведомления сервиса часов.
 * Вынесен в отдельный класс для корректной работы с PendingIntent.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "NotifAction"
        const val ACTION_SYNC_TIME = "my.k.dharmax.ACTION_SYNC_TIME"
        const val ACTION_SEND_TEST = "my.k.dharmax.ACTION_SEND_TEST"
    }

    @android.annotation.SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "onReceive: action=${intent.action}")

        if (!hasBlePermissions(context)) {
            Log.w(TAG, "Нет разрешений BLE")
            showPermissionErrorNotification(context)
            return
        }

        when (intent.action) {
            ACTION_SYNC_TIME -> CoroutineScope(Dispatchers.IO).launch {
                try {
                    WatchTimeSync.getInstance(context).syncTime()
                    Log.i(TAG, "syncTime completed")
                } catch (e: SecurityException) {
                    Log.e(TAG, "SecurityException in syncTime", e)
                    showPermissionErrorNotification(context)
                } catch (e: Exception) {
                    Log.e(TAG, "Exception in syncTime", e)
                }
            }

            ACTION_SEND_TEST -> CoroutineScope(Dispatchers.IO).launch {
                try {
                    val payload = BleProtocol.notificationNew(
                        id = "notif_${System.currentTimeMillis()}",
                        app = "DharmaX",
                        title = "Уведомление",
                        text = "Отправлено из шторки",
                    )
                    WatchTimeSync.getInstance(context).sendJson(payload)
                    Log.i(TAG, "sendTest completed")
                } catch (e: SecurityException) {
                    Log.e(TAG, "SecurityException in sendTest", e)
                    showPermissionErrorNotification(context)
                } catch (e: Exception) {
                    Log.e(TAG, "Exception in sendTest", e)
                }
            }

            else -> Log.w(TAG, "Неизвестное действие: ${intent.action}")
        }
    }

    private fun hasBlePermissions(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connect = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            val scan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            connect && scan
        } else {
            true
        }

    private fun showPermissionErrorNotification(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, BleForegroundService.CHANNEL_ID)
            .setContentTitle("DharmaX")
            .setContentText("Требуется разрешение Bluetooth. Нажмите, чтобы открыть приложение.")
            .setSmallIcon(R.drawable.ic_watch)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(9999, notification)
    }
}
