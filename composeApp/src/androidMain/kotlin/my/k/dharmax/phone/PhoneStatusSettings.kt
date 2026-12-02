package my.k.dharmax.phone

import android.content.Context

/** Автоотправка статуса телефона на часы: по умолчанию ВКЛЮЧЕНА. */
object PhoneStatusSettings {
    private const val PREFS = "phone_status"
    private const val KEY_AUTO = "auto_send"

    fun autoSend(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true)
    fun setAutoSend(c: Context, v: Boolean) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, v).apply() }
}
