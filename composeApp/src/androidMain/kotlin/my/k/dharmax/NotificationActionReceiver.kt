// File: NotificationActionReceiver.kt
package my.k.dharmax

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import android.os.Build
import android.app.NotificationManager
import androidx.core.app.NotificationCompat

//import my.k.dharmax.

/**
 * Обработчик действий из уведомления сервиса часов
 * Вынесен в отдельный класс для корректной работы с PendingIntent
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "NotifAction"
        const val ACTION_SYNC_TIME = "my.k.dharmax.ACTION_SYNC_TIME"
        const val ACTION_SEND_TEST = "my.k.dharmax.ACTION_SEND_TEST"
    }

    // ★ FIX: Аннотация на методе + явная проверка + try-catch
    @android.annotation.SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "📥 onReceive: action=${intent.action}")

        // 1. Явная проверка разрешений (требование Lint)
        if (!hasBlePermissions(context)) {
            Log.w(TAG, "❌ Нет разрешений BLE")
            showPermissionErrorNotification(context)
            return
        }

        // 2. Выполняем действие с двойной защитой
        when (intent.action) {
            ACTION_SYNC_TIME -> {
                Log.i(TAG, "🕐 Запуск синхронизации времени из уведомления")

                // ★ Безопасный запуск корутины из BroadcastReceiver
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        // ★ Вызов с подавлением предупреждения (мы уже проверили разрешения выше)
                        WatchTimeSync.getInstance(context).syncTime()
                        Log.i(TAG, "✅ syncTime completed successfully")
                    } catch (e: SecurityException) {
                        // ★ Защита на случай, если разрешения отозвали между проверкой и вызовом
                        Log.e(TAG, "❌ SecurityException in syncTime", e)
                        showPermissionErrorNotification(context)
                    } catch (e: Exception) {
                        // ★ Любые другие ошибки (нет подключения, таймаут и т.д.)
                        Log.e(TAG, "❌ Exception in syncTime", e)
                        // Не показываем уведомление — это может быть временная ошибка
                    }
                }
            }

            ACTION_SEND_TEST -> {
                Log.i(TAG, "🧪 Отправка тестового уведомления из уведомления")

                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        sendTestNotification(context)
                        Log.i(TAG, "✅ sendTest completed successfully")
                    } catch (e: SecurityException) {
                        Log.e(TAG, "❌ SecurityException in sendTest", e)
                        showPermissionErrorNotification(context)
                    } catch (e: Exception) {
                        Log.e(TAG, "❌ Exception in sendTest", e)
                    }
                }
            }

            else -> {
                Log.w(TAG, "⚠️ Неизвестное действие: ${intent.action}")
            }
        }
    }

    // ★ Хелпер для проверки разрешений (требование Lint)
    private fun hasBlePermissions(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connect = ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            val scan = ContextCompat.checkSelfPermission(
                context, Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
            connect && scan
        } else {
            // Pre-Android 12: разрешения выдаются при установке
            true
        }
    }

    // ★ Отправка тестового уведомления (выносится в отдельный метод для чистоты)
    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun sendTestNotification(context: Context) {
        val bleSync = WatchTimeSync.getInstance(context)
        val jsonData = JSONObject().apply {
            put("id", "notif_${System.currentTimeMillis()}")
            put("app", "DharmaX")
            put("title", "🔔 Уведомление")
            put("txt", "Отправлено из шторки!")
            put("ts", System.currentTimeMillis() / 1000)
        }
        val payload = JSONObject().apply {
            put("t", "n_new")
            put("d", jsonData)
        }
        bleSync.sendJson(payload.toString())
    }

    // ★ Показ уведомления об ошибке разрешений
    private fun showPermissionErrorNotification(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = android.app.PendingIntent.getActivity(
            context, 0, intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )

        NotificationCompat.Builder(context, BleForegroundService.CHANNEL_ID)
            .setContentTitle("DharmaX")
            .setContentText("❌ Требуется разрешение Bluetooth. Нажмите, чтобы открыть приложение.")
            .setSmallIcon(R.drawable.ic_watch)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
            .let { notification ->
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(9999, notification)
            }
    }
}