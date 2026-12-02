package my.k.dharmax.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import my.k.dharmax.ble.BleProtocol

/**
 * Собирает статус телефона (батарея/сигнал/оператор) для пакета "phone_status"
 * (см. ble_protocol_additions.md). Сигнал — best-effort: без разрешения
 * READ_PHONE_STATE возвращает null, часы уже трактуют -1 как "неизвестно".
 */
class PhoneStatusProvider private constructor(private val context: Context) {

    companion object {
        @Volatile
        private var INSTANCE: PhoneStatusProvider? = null

        fun getInstance(context: Context): PhoneStatusProvider =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: PhoneStatusProvider(context.applicationContext).also { INSTANCE = it }
            }
    }

    data class Snapshot(
        val signalPercent: Int?,
        val batteryPercent: Int,
        val charging: Boolean,
        val carrier: String,
    )

    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private var lastSignalLevel: Int? = null

    /** Вызывается при изменении уровня сигнала (для автоотправки на часы). */
    @Volatile var onSignalChanged: (() -> Unit)? = null

    @Suppress("DEPRECATION")
    private val phoneStateListener = object : PhoneStateListener() {
        @Suppress("DEPRECATION")
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
            val level = signalStrength.level // 0..4
            if (level != lastSignalLevel) {
                lastSignalLevel = level
                onSignalChanged?.invoke()
            }
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        if (hasReadPhoneState()) {
            try {
                // Начальное значение: колбэк сработает только при ИЗМЕНЕНИИ сигнала, а часы ждут данные сразу
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && lastSignalLevel == null) {
                    lastSignalLevel = telephonyManager.signalStrength?.level
                }
                telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            } catch (_: SecurityException) {
                // Разрешение отозвали между проверкой и вызовом — остаёмся с signal=null.
            }
        }
    }

    @Suppress("DEPRECATION")
    fun stop() {
        telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE)
    }

    fun currentSnapshot(): Snapshot {
        val (batteryPercent, charging) = readBattery()
        val signalPercent = lastSignalLevel?.let { it * 25 } // 0..4 -> 0/25/50/75/100
        return Snapshot(
            signalPercent = signalPercent,
            batteryPercent = batteryPercent,
            charging = charging,
            carrier = telephonyManager.networkOperatorName?.takeIf { it.isNotBlank() } ?: "—",
        )
    }

    fun buildStatusPacket(): String {
        val snap = currentSnapshot()
        return BleProtocol.phoneStatus(snap.signalPercent, snap.batteryPercent, snap.charging, snap.carrier)
    }

    private fun readBattery(): Pair<Int, Boolean> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1 to false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return percent to (plugged != 0)
    }

    private fun hasReadPhoneState(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
}
