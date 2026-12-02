package my.k.dharmax.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import my.k.dharmax.phone.PhoneStatusProvider
import my.k.dharmax.phone.PhoneStatusSettings

/**
 * Статус телефона (сигнал, батарея, оператор) на часы - сам, пока часы подключены и автоотправка включена
 * (по умолчанию включена). По событиям, без опроса: изменение уровня сигнала, батареи или зарядки; склейка 2 с;
 * неизменившийся пакет не отправляется.
 */
class PhoneStatusSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (String) -> Boolean,
) {
    private val provider = PhoneStatusProvider.getInstance(context)
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    @Volatile private var lastSent: String? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = schedule()
    }
    private val push = Runnable {
        if (!running || !PhoneStatusSettings.autoSend(context)) return@Runnable
        val packet = provider.buildStatusPacket()
        if (packet == lastSent) return@Runnable
        scope.launch { if (send(packet)) lastSent = packet }
    }

    fun start() {
        if (running) return
        running = true
        lastSent = null
        provider.start()
        provider.onSignalChanged = { handler.post { schedule() } }
        context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))   // липкий: первый вызов сразу
        schedule()
    }

    fun stop() {
        if (!running) return
        running = false
        provider.onSignalChanged = null
        runCatching { context.unregisterReceiver(batteryReceiver) }
        handler.removeCallbacks(push)
    }

    /** Переключатель на экране статуса: включили - отправить сразу. */
    fun refreshNow() {
        lastSent = null
        schedule()
    }

    private fun schedule() {
        if (!running) return
        handler.removeCallbacks(push)
        handler.postDelayed(push, 2_000L)
    }
}
