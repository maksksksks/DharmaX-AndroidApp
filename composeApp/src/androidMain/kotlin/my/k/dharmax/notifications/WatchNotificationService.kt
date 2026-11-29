package my.k.dharmax.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.media.MediaControlHandler

class WatchNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "WatchNLS"
        private fun shortenKey(key: String): String = if (key.length > 30) key.substring(0, 30) else key
    }

    // Android подключает слушатель после (пере)установки и после выдачи доступа: с этого момента
    // доступны медиасессии, поэтому именно здесь надёжнее всего (пере)запустить слежение за плеером.
    override fun onListenerConnected() {
        MediaControlHandler.getInstance(this).apply {
            start()
            bindToWatch(WatchTimeSync.getInstance(this@WatchNotificationService))
        }
    }

    // Уведомление плеера - не сообщение: при паузе оно перестаёт быть ongoing, и раньше уходило на часы как обычное.
    private fun isMediaNotification(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (n.category == android.app.Notification.CATEGORY_TRANSPORT) return true
        val extras = n.extras ?: return false
        if (extras.containsKey("android.mediaSession")) return true
        return extras.getString("android.template")?.endsWith("MediaStyle") == true
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.isOngoing) return
        if (isMediaNotification(sbn)) return
        val packageName = sbn.packageName
        if (packageName == "android" || packageName == "com.android.systemui") return

        // Игнорируем сводное уведомление группы - оно не содержит текста конкретного сообщения.
        if ((sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = sbn.notification.extras ?: return
        val appName = getApplicationName(packageName)
        val notifId = shortenKey(sbn.key)
        val groupKey = shortenKey(sbn.groupKey ?: packageName)
        val timestamp = sbn.postTime / 1000

        var title = extras.getCharSequence("android.title")?.toString()?.trim() ?: appName
        var text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""

        val messages = extras.getParcelableArray("android.messages")
        if (!messages.isNullOrEmpty()) {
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
            if (!textLines.isNullOrEmpty()) text = textLines.last().toString().trim()
        }
        if (text.isEmpty()) return

        val safeText = if (text.length > 100) text.substring(0, 100) + "..." else text
        val safeTitle = if (title.length > 30) title.substring(0, 30) + "..." else title

        sendToWatch(BleProtocol.notificationNew(notifId, appName, safeTitle, safeText, groupKey, timestamp))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val isGroupSummary = (sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0
        val payload = if (isGroupSummary) {
            BleProtocol.notificationDelete(group = shortenKey(sbn.groupKey ?: sbn.packageName))
        } else {
            BleProtocol.notificationDelete(id = shortenKey(sbn.key))
        }
        sendToWatch(payload)
    }

    private fun sendToWatch(payload: String) {
        Log.d(TAG, "Отправка: $payload")
        val bleSync = WatchTimeSync.getInstance(this)
        CoroutineScope(Dispatchers.IO).launch { bleSync.sendJson(payload) }
    }

    private fun getApplicationName(packageName: String): String = try {
        val appInfo = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(appInfo).toString()
    } catch (e: Exception) {
        packageName.substringAfterLast(".")
    }
}
