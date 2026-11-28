package my.k.dharmax.notifications

import android.content.Context

fun isNotificationListenerEnabled(context: Context): Boolean {
    val packageName = context.packageName
    val flat = android.provider.Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners",
    ) ?: return false
    return flat.contains(packageName)
}
