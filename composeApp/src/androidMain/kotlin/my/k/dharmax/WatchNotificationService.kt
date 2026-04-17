package my.k.dharmax

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WatchNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "WatchNLS"
    }

    private val scope = CoroutineScope(Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        Log.d(TAG, "Новое уведомление получено")
        if (sbn.isOngoing) return
        val packageName = sbn.packageName
        if (packageName == "android" || packageName == "com.android.systemui") return

        val extras = sbn.notification.extras ?: return

        val messages = extras.getParcelableArray("android.messages")
        Log.d(TAG, messages.contentToString())
        Log.d(TAG, messages.toString())
        if (messages != null && messages.isNotEmpty()) {
            val lastMessage = messages.last()
            if (lastMessage is android.os.Bundle) {
                val text = lastMessage.getCharSequence("text")?.toString() ?: return
                val sender = lastMessage.getCharSequence("sender")?.toString() ?: ""
                val appName = getApplicationName(packageName)
                val payload = "$appName: $sender - $text"

                sendToWatch(payload)
                return
            }
        }

        val title = extras.getString("android.title") ?: "Уведомление"
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        if (text.isEmpty()) return

        val appName = getApplicationName(packageName)
        val payload = "$appName: $title - $text"
        sendToWatch(payload)
    }

    private fun sendToWatch(payload: String) {
        Log.d("WatchNLS", "Поймано: $payload")
        val bleSync = WatchTimeSync.getInstance(this)
        CoroutineScope(Dispatchers.IO).launch {
            bleSync.sendNotificationText(payload)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {}

    private fun getApplicationName(packageName: String): String {
        return try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            packageName.substringAfterLast(".")
        }
    }
}