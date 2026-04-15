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
import android.location.LocationManager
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
        const val DEVICE_NAME = "WristWatch"

        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val WRITE_TIMEOUT_MS = 3_000L

        // Код ошибки сканирования для API 31+ (если выключена геолокация)
        private const val SCAN_FAILED_LOCATION_SERVICE_DISABLED = 5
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

    private val gattCallback = object : BluetoothGattCallback() {

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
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
            _state.value = BleState.Scanning

            val adapter = BluetoothAdapter.getDefaultAdapter()
                ?: return updateError("Bluetooth недоступен")

            if (!adapter.isEnabled) return updateError("Включите Bluetooth!")

            // КРИТИЧЕСКАЯ ПРОВЕРКА: геолокация должна быть включена для BLE сканирования
            if (!isLocationEnabled()) return updateError("Включите геолокацию (Location)!")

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
            Log.d(TAG, "Payload: ${payload.toHexString()}")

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
                            // В новом API имя часто лежит в скан-рекорде, а не в кэше устройства!
                            val name = device.name ?: result.scanRecord?.deviceName

                            if (name?.equals(DEVICE_NAME, ignoreCase = true) == true && cont.isActive) {
                                Log.i(TAG, "Найдено: $name (${device.address})")
                                cont.resume(device)
                            }
                        }

                        override fun onScanFailed(errorCode: Int) {
                            val msg = when (errorCode) {
                                SCAN_FAILED_ALREADY_STARTED -> "Сканирование уже запущено"
                                SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "Ошибка регистрации приложения"
                                SCAN_FAILED_INTERNAL_ERROR -> "Внутренняя ошибка"
                                SCAN_FAILED_FEATURE_UNSUPPORTED -> "Не поддерживается"
                                SCAN_FAILED_LOCATION_SERVICE_DISABLED -> "Включите геолокацию (Location)"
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

    // ==================== Characteristic ====================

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

    // ==================== Write ====================

    @SuppressLint("MissingPermission")
    private suspend fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray
    ): Boolean {
        drainGattEvents()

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
        // 1. Базовое время по Гринвичу (UTC) в секундах
        val utcEpochSec = timestampMs / 1000L

        // 2. Получаем смещение часового пояса телефона в секундах
        // Для московского времени (UTC+3) это будет 10800 секунд
        val offsetSec = TimeZone.getDefault().getOffset(timestampMs) / 1000L

        // 3. Прибавляем смещение к UTC, чтобы часы получили локальное время
        val localEpochSec = (utcEpochSec + offsetSec).toInt()

        Log.i(TAG, "Отправляем локальное время: $localEpochSec сек (смещение часового пояса: $offsetSec)")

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

    private fun isLocationEnabled(): Boolean {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        return locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true ||
                locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
    }

    private fun drainGattEvents() {
        while (gattEvents.tryReceive().isSuccess) { /* очистка */ }
    }

    private fun updateError(message: String) {
        Log.e(TAG, message)
        _state.value = BleState.Error(message)
    }

    private fun ByteArray.toHexString(): String =
        joinToString(", ") { "0x%02X".format(it) }
}