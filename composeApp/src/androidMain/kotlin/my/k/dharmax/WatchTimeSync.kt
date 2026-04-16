package my.k.dharmax

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume

class WatchTimeSync(private val context: Context) {

    companion object {
        private const val TAG = "WatchTimeSync"
        val SERVICE_UUID: UUID = UUID.fromString("00001234-0000-1000-8000-00805f9b34fb")
        val CHAR_UUID: UUID = UUID.fromString("00005678-0000-1000-8000-00805f9b34fb")
        const val DEVICE_NAME = "DharmaX"

        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val WRITE_TIMEOUT_MS = 3_000L

        private const val PREFS_NAME = "ble_prefs"
        private const val KEY_MAC_ADDRESS = "device_mac"
    }

    sealed class BleState {
        object Idle : BleState()
        object Scanning : BleState()
        object Connecting : BleState()
        object Connected : BleState()
        object Syncing : BleState()
        object SyncComplete : BleState()
        data class Error(val message: String) : BleState()

        val displayMessage: String
            get() = when (this) {
                Idle -> "Ожидание..."
                Scanning -> "🔍 Поиск часов..."
                Connecting -> "⏳ Подключение..."
                Connected -> "✅ Подключено!"
                Syncing -> "🕐 Отправка времени..."
                SyncComplete -> "✓ Время синхронизировано!"
                is Error -> "❌ $message"
            }

        val connectButtonText: String
            get() = when (this) {
                Idle -> "🔍 Найти часы"
                is Error -> "🔄 Попробовать снова"
                Scanning -> "⏳ Поиск..."
                Connecting -> "⏳ Подключение..."
                Connected -> "🔄 Переподключить"
                Syncing -> "⏳ Отправка..."
                SyncComplete -> "✓ Готово!"
            }

        val isActive: Boolean
            get() = this is Scanning || this is Connecting || this is Syncing
    }

    private sealed interface GattEvent {
        data class ServicesDiscovered(val gatt: BluetoothGatt) : GattEvent
        data class Disconnected(val status: Int) : GattEvent
        data class WriteResult(val success: Boolean) : GattEvent
    }

    private val _state = MutableStateFlow<BleState>(BleState.Idle)
    val state: StateFlow<BleState> = _state.asStateFlow()

    private var bluetoothGatt: BluetoothGatt? = null
    private var targetCharacteristic: BluetoothGattCharacteristic? = null
    private val gattEvents = Channel<GattEvent>(Channel.UNLIMITED)

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val gattCallback = object : BluetoothGattCallback() {

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    // ★ Сохраняем MAC при успешном подключении
                    saveMac(gatt.device.address)
                    Log.i(TAG, "GATT подключено, обнаруживаем сервисы...")
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.w(TAG, "GATT отключено (status=$status)")
                    handleUnexpectedDisconnect()
                    gattEvents.trySend(GattEvent.Disconnected(status))
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "Сервисы обнаружены")
                gattEvents.trySend(GattEvent.ServicesDiscovered(gatt))
            } else {
                Log.e(TAG, "Ошибка обнаружения сервисов: $status")
                gattEvents.trySend(GattEvent.Disconnected(status))
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == CHAR_UUID) {
                val success = status == BluetoothGatt.GATT_SUCCESS
                Log.i(TAG, "Запись завершена: success=$success, status=$status")
                gattEvents.trySend(GattEvent.WriteResult(success))
            }
        }
    }

    // ==================== Public API ====================

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun scanAndConnect() {
        try {
            val adapter = BluetoothAdapter.getDefaultAdapter()
                ?: return updateError("Bluetooth недоступен")

            if (!adapter.isEnabled) return updateError("Включите Bluetooth!")

            // ★★★ АВТОКОННЕКТ ПО MAC ★★★
            val savedMac = getSavedMac()
            if (savedMac != null) {
                Log.i(TAG, "Найден сохраненный MAC: $savedMac. Пробуем быстрое подключение...")
                _state.value = BleState.Connecting

                try {
                    val device = adapter.getRemoteDevice(savedMac)
                    val gatt = connectToDevice(device)
                    if (gatt != null) {
                        val characteristic = findCharacteristic(gatt)
                        if (characteristic != null) {
                            bluetoothGatt = gatt
                            targetCharacteristic = characteristic
                            _state.value = BleState.Connected
                            return // Успешный автоподключение!
                        } else {
                            // Сервис не найден (редко), переподключаемся
                            gatt.disconnect()
                            gatt.close()
                        }
                    }
                } catch (e: Exception) {
                    // Устройство не в зоне досягаемости или MAC изменился
                    Log.w(TAG, "Быстрое подключение не удалось, запускаем сканирование", e)
                }

                // Если быстрое подключение провалилось - сбрасываем MAC и идем сканировать
                clearMac()
            }

            // ★★★ ОБЫЧНОЕ СКАНИРОВАНИЕ ★★★
            _state.value = BleState.Scanning
            val device = scanForDevice(adapter)
                ?: return updateError("Устройство не найдено (${SCAN_TIMEOUT_MS / 1000} сек)")

            _state.value = BleState.Connecting
            val gatt = connectToDevice(device)
                ?: return updateError("Не удалось подключиться к устройству")

            val characteristic = findCharacteristic(gatt)
                ?: return updateError("Сервис или характеристика не найдены")

            bluetoothGatt = gatt
            targetCharacteristic = characteristic

            Log.i(TAG, "Характеристика готова к записи!")
            _state.value = BleState.Connected

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка подключения", e)
            updateError(e.message ?: "Неизвестная ошибка")
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun syncTime() {
        val gatt = bluetoothGatt ?: return updateError("Нет подключения")
        val characteristic = targetCharacteristic ?: return updateError("Нет подключения")

        try {
            _state.value = BleState.Syncing

            val payload = encodeTimePayload()
            val epochSec = (System.currentTimeMillis() / 1000L).toInt()
            Log.i(TAG, "Отправляем время: $epochSec сек")

            val success = writeCharacteristic(gatt, characteristic, payload)

            if (success) {
                _state.value = BleState.SyncComplete
                Log.i(TAG, "✅ Время успешно отправлено!")
                delay(2000)
                if (_state.value is BleState.SyncComplete) {
                    _state.value = BleState.Connected
                }
            } else {
                updateError("Ошибка записи в характеристику")
            }

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка синхронизации", e)
            updateError("Ошибка: ${e.message}")
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка отключения", e)
        } finally {
            bluetoothGatt = null
            targetCharacteristic = null
            drainGattEvents()
            _state.value = BleState.Idle
        }
    }

    val isConnected: Boolean
        get() = _state.value is BleState.Connected || _state.value is BleState.SyncComplete

    // ==================== Scan ====================

    @SuppressLint("MissingPermission")
    private suspend fun scanForDevice(adapter: BluetoothAdapter): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner
            ?: return null.also { Log.e(TAG, "BluetoothLeScanner недоступен") }

        return try {
            withTimeoutOrNull(SCAN_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val callback = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val device = result.device
                            // ★ ВАЖНО: Приоритет имени из рекламного пакета!
                            // device.name берется из кэша Android и может быть старым (WristWatch).
                            // result.scanRecord?.deviceName берется прямо из эфира.
                            val name = result.scanRecord?.deviceName ?: device.name

                            if (name?.equals(DEVICE_NAME, ignoreCase = true) == true && cont.isActive) {
                                Log.i(TAG, "Найдено: $name (${device.address})")
                                cont.resume(device)
                            }
                        }

                        override fun onScanFailed(errorCode: Int) {
                            val msg = when (errorCode) {
                                1 -> "Сканирование уже запущено"
                                2 -> "Ошибка регистрации приложения"
                                3 -> "Внутренняя ошибка"
                                4 -> "Не поддерживается"
                                5 -> "Включите геолокацию (для Android 11 и ниже)"
                                else -> "Код ошибки: $errorCode"
                            }
                            Log.e(TAG, "Сканирование не удалось: $msg")
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    scanner.startScan(callback)
                    cont.invokeOnCancellation { scanner.stopScan(callback) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка сканирования", e)
            null
        }
    }

    // ==================== Connect ====================

    @SuppressLint("MissingPermission")
    private suspend fun connectToDevice(device: BluetoothDevice): BluetoothGatt? {
        drainGattEvents()

        // ★ ВАЖНО: Используем autoConnect = false для прямого подключения.
        // Если использовать true, подключение повиснет в фоне на 30+ секунд, если устройства нет рядом.
        val gatt = device.connectGatt(context, false, gattCallback)

        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            for (event in gattEvents) {
                when (event) {
                    is GattEvent.ServicesDiscovered -> return@withTimeoutOrNull event.gatt
                    is GattEvent.Disconnected -> {
                        gatt.close()
                        return@withTimeoutOrNull null
                    }
                    is GattEvent.WriteResult -> continue
                }
            }
            null
        } ?: run {
            Log.w(TAG, "Таймаут подключения")
            gatt.disconnect()
            gatt.close()
            null
        }
    }

    // ==================== Characteristic & Write ====================

    @SuppressLint("MissingPermission")
    private fun findCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? {
        val service = gatt.getService(SERVICE_UUID)
            ?: run {
                Log.e(TAG, "Сервис $SERVICE_UUID не найден")
                return null
            }

        return service.getCharacteristic(CHAR_UUID)
            ?: run {
                Log.e(TAG, "Характеристика $CHAR_UUID не найдена")
                return null
            }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray
    ): Boolean {
        drainGattEvents()

        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

        characteristic.value = payload
        if (!gatt.writeCharacteristic(characteristic)) {
            Log.e(TAG, "writeCharacteristic() вернул false")
            return false
        }

        return withTimeoutOrNull(WRITE_TIMEOUT_MS) {
            for (event in gattEvents) {
                when (event) {
                    is GattEvent.WriteResult -> return@withTimeoutOrNull event.success
                    is GattEvent.Disconnected -> return@withTimeoutOrNull false
                    is GattEvent.ServicesDiscovered -> continue
                }
            }
            false
        } ?: false
    }

    // ==================== Helpers ====================

    private fun encodeTimePayload(timestampMs: Long = System.currentTimeMillis()): ByteArray {
        val utcEpochSec = timestampMs / 1000L
        val offsetSec = TimeZone.getDefault().getOffset(timestampMs) / 1000L
        val localEpochSec = (utcEpochSec + offsetSec).toInt()
        return ByteBuffer.allocate(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(localEpochSec)
            .array()
    }

    private fun handleUnexpectedDisconnect() {
        if (_state.value is BleState.Connected ||
            _state.value is BleState.SyncComplete ||
            _state.value is BleState.Syncing
        ) {
            _state.value = BleState.Error("Соединение потеряно")
            bluetoothGatt = null
            targetCharacteristic = null
        }
    }

    private fun updateError(message: String) {
        Log.e(TAG, message)
        _state.value = BleState.Error(message)
    }

    private fun ByteArray.toHexString(): String =
        joinToString(", ") { "0x%02X".format(it) }

    // ★★★ Preferences for MAC ★★★

    private fun saveMac(mac: String) {
        prefs.edit().putString(KEY_MAC_ADDRESS, mac).apply()
    }

    private fun getSavedMac(): String? {
        return prefs.getString(KEY_MAC_ADDRESS, null)
    }

    private fun clearMac() {
        prefs.edit().remove(KEY_MAC_ADDRESS).apply()
    }

    private fun drainGattEvents() {
        while (gattEvents.tryReceive().isSuccess) { /* очистка */ }
    }
}