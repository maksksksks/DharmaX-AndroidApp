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

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Игнорируем системные и постоянные уведомления (плееры, звонки, VPN)
        if (sbn.isOngoing) return
        val packageName = sbn.packageName
        if (packageName == "android" || packageName == "com.android.systemui") return

        val extras = sbn.notification.extras ?: return
        val appName = getApplicationName(packageName)

        // 1. Пытаемся получить текст из стиля переписки (MessagingStyle)
        // Используется в WhatsApp, Telegram, SMS и т.д.
        val messages = extras.getParcelableArray("android.messages")
        if (messages != null && messages.isNotEmpty()) {
            val lastMessage = messages.last()
            if (lastMessage is android.os.Bundle) {
                val text = lastMessage.getCharSequence("text")?.toString()?.trim() ?: ""
                val sender = lastMessage.getCharSequence("sender")?.toString()?.trim() ?: ""
                if (text.isNotEmpty()) {
                    val payload = if (sender.isNotEmpty()) "$appName: $sender - $text" else "$appName: $text"
                    sendToWatch(payload)
                    return
                }
            }
        }

        // 2. Стандартный парсинг (для обычных приложений, почты, соцсетей)
        val title = extras.getCharSequence("android.title")?.toString()?.trim() ?: appName

        // android.text может быть как String, так и SpannableString
        var text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""

        // Если текст пустой, пробуем достать большой текст (развернутое уведомление)
        if (text.isEmpty()) {
            text = extras.getCharSequence("android.bigText")?.toString()?.trim() ?: ""
        }

        // Если и тут пусто, пробуем достать массив строк (InboxStyle - "У вас 3 сообщения...")
        if (text.isEmpty()) {
            val textLines = extras.getCharSequenceArray("android.textLines")
            if (textLines != null && textLines.isNotEmpty()) {
                text = textLines.last().toString().trim()
            }
        }

        // Если после всего текст остался пустым, игнорируем уведомление (например, группа без текста)
        if (text.isEmpty()) return

        val payload = if (title == appName || title.isEmpty()) {
            "$appName: $text"
        } else {
            "$appName: $title - $text"
        }

        sendToWatch(payload)
    }

    private fun sendToWatch(payload: String) {
        // Ограничиваем длину, чтобы не превысить MTU BLE (оставляем запас от 200 байт)
        val safePayload = if (payload.length > 150) payload.substring(0, 150) + "..." else payload
        Log.d(TAG, "Поймано: $safePayload")

        val bleSync = WatchTimeSync.getInstance(this)
        CoroutineScope(Dispatchers.IO).launch {
            bleSync.sendNotificationText(safePayload)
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