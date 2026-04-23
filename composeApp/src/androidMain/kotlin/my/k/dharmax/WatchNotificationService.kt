package my.k.dharmax

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

class WatchNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "WatchNLS"
        private fun shortenKey(key: String): String {
            return if (key.length > 30) key.substring(0, 30) else key
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.isOngoing) return
        val packageName = sbn.packageName
        if (packageName == "android" || packageName == "com.android.systemui") return

        // Игнорируем сводное уведомление группы (оно не содержит текста конкретного сообщения)
        if ((sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = sbn.notification.extras ?: return
        val appName = getApplicationName(packageName)
        val notifId = shortenKey(sbn.key)
        val groupKey = shortenKey(sbn.groupKey ?: packageName) // ★ Ключ группы
        val timestamp = sbn.postTime / 1000

        var title = extras.getCharSequence("android.title")?.toString()?.trim() ?: appName
        var text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""

        val messages = extras.getParcelableArray("android.messages")
        if (messages != null && messages.isNotEmpty()) {
            val lastMessage = messages.last()
            if (lastMessage is android.os.Bundle) {
                text = lastMessage.getCharSequence("text")?.toString()?.trim() ?: text
                val sender = lastMessage.getCharSequence("sender")?.toString()?.trim()
                if (!sender.isNullOrEmpty()) title = sender
            }
        }

        if (text.isEmpty()) text = extras.getCharSequence("android.bigText")?.toString()?.trim() ?: ""
        if (text.isEmpty()) {
            val textLines = extras.getCharSequenceArray("android.textLines")
            if (textLines != null && textLines.isNotEmpty()) text = textLines.last().toString().trim()
        }
        if (text.isEmpty()) return

        val safeText = if (text.length > 100) text.substring(0, 100) + "..." else text
        val safeTitle = if (title.length > 30) title.substring(0, 30) + "..." else title

        val jsonData = JSONObject().apply {
            put("id", notifId)
            put("grp", groupKey) // ★ Передаем группу
            put("app", appName)
            put("title", safeTitle)
            put("txt", safeText)
            put("ts", timestamp)
        }

        val payload = JSONObject().apply {
            put("t", "n_new")
            put("d", jsonData)
        }
        sendToWatch(payload.toString())
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return

        val jsonData = JSONObject().apply {
            // Если удалили сводное уведомление (группу) - передаем grp
            if ((sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0) {
                put("grp", shortenKey(sbn.groupKey ?: sbn.packageName))
            } else {
                // Иначе удаляем конкретное по ID
                put("id", shortenKey(sbn.key))
            }
        }

        val payload = JSONObject().apply {
            put("t", "n_del")
            put("d", jsonData)
        }
        sendToWatch(payload.toString())
    }

    private fun sendToWatch(payload: String) {
        Log.d(TAG, "Отправка: $payload")
        val bleSync = WatchTimeSync.getInstance(this)
        CoroutineScope(Dispatchers.IO).launch { bleSync.sendJson(payload) }
    }

    private fun getApplicationName(packageName: String): String {
        return try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) { packageName.substringAfterLast(".") }
    }
}