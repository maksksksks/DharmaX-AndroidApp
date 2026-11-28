package my.k.dharmax.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Центральный BLE-менеджер связи с часами DharmaX.
 *
 * Отвечает ТОЛЬКО за транспорт (сканирование/подключение/запись/подписки/
 * реконнект). Сборка самих JSON-пакетов вынесена в [BleProtocol];
 * интеграции с плеером и статусом телефона живут отдельно
 * ([my.k.dharmax.media.MediaControlHandler], [my.k.dharmax.phone.PhoneStatusProvider])
 * и используют этот класс только через его публичный API.
 */
class WatchTimeSync private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var autoReconnectEnabled = false
    private var isReceiverRegistered = false
    private var isBluetoothOn = true

    companion object {
        private const val TAG = "WatchTimeSync"

        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val WRITE_TIMEOUT_MS = 3_000L

        private const val PREFS_NAME = "ble_prefs"
        private const val KEY_MAC_ADDRESS = "device_mac"

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var INSTANCE: WatchTimeSync? = null

        fun getInstance(context: Context): WatchTimeSync {
            return INSTANCE ?: synchronized(this) {
                val instance = WatchTimeSync(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }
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
                Idle -> "Ожидание"
                Scanning -> "Поиск часов..."
                Connecting -> "Подключение..."
                Connected -> "Подключено"
                Syncing -> "Отправка времени..."
                SyncComplete -> "Время синхронизировано"
                is Error -> message
            }

        val connectButtonText: String
            get() = when (this) {
                Idle -> "Найти часы"
                is Error -> "Попробовать снова"
                Scanning -> "Поиск..."
                Connecting -> "Подключение..."
                Connected -> "Переподключить"
                Syncing -> "Отправка..."
                SyncComplete -> "Готово"
            }

        val isActive: Boolean
            get() = this is Scanning || this is Connecting || this is Syncing
    }

    private sealed interface GattEvent {
        data class ServicesDiscovered(val gatt: BluetoothGatt) : GattEvent
        data class Disconnected(val status: Int) : GattEvent
        data class WriteResult(val success: Boolean) : GattEvent

        data class DescriptorWritten(val success: Boolean) : GattEvent
    }

    enum class LogLevel(val code: Int, val label: String) {
        ERROR(0, "E"),
        WARN(1, "W"),
        INFO(2, "I"),
        DEBUG(3, "D");

        companion object {
            fun fromCode(code: Int) = entries.find { it.code == code } ?: INFO
        }
    }

    data class LogEntry(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val rawTimestamp: Long = System.currentTimeMillis(),
        val uniqueId: Long = System.nanoTime() + (logEntryCounter.getAndIncrement() shl 20),
    ) {
        companion object {
            private val logEntryCounter = AtomicLong(0)
        }

        val displayTime: String
            get() = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(rawTimestamp))
    }

    private val _state = MutableStateFlow<BleState>(BleState.Idle)
    val state: StateFlow<BleState> = _state.asStateFlow()

    private val _logEntries = MutableStateFlow<List<LogEntry>>(emptyList())
    val logEntries: StateFlow<List<LogEntry>> = _logEntries.asStateFlow()

    // Байтовые команды "часы -> телефон" на CHAR_ACTION (авто-яркость, плеер и т.д.).
    private val _actionEvents = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    val actionEvents: SharedFlow<Int> = _actionEvents.asSharedFlow()

    private var bluetoothGatt: BluetoothGatt? = null
    private var timeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var actionCharacteristic: BluetoothGattCharacteristic? = null
    private var logCharacteristic: BluetoothGattCharacteristic? = null

    private val gattEvents = Channel<GattEvent>(Channel.UNLIMITED)
    private val writeMutex = Mutex()

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_OFF -> {
                        isBluetoothOn = false
                        bluetoothGatt?.close()
                        bluetoothGatt = null
                    }
                    BluetoothAdapter.STATE_ON -> {
                        isBluetoothOn = true
                        if (autoReconnectEnabled) {
                            scope.launch {
                                delay(1500)
                                startAutoConnect()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun enableAutoReconnect() {
        autoReconnectEnabled = true
        if (!isReceiverRegistered) {
            context.registerReceiver(bluetoothStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
            isReceiverRegistered = true
        }
    }

    private fun disableAutoReconnect() {
        autoReconnectEnabled = false
        if (isReceiverRegistered) {
            try {
                context.unregisterReceiver(bluetoothStateReceiver)
            } catch (_: Exception) {
            }
            isReceiverRegistered = false
        }
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val gattCallback = object : BluetoothGattCallback() {

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    saveMac(gatt.device.address)
                    Log.i(TAG, "GATT подключено, обнаруживаем сервисы...")
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.w(TAG, "GATT отключено (status=$status, reason=${gattErrorToString(status)})")
                    timeCharacteristic = null
                    notifyCharacteristic = null
                    actionCharacteristic = null
                    logCharacteristic = null
                    try { gatt.close() } catch (_: Exception) {}
                    bluetoothGatt = null

                    // ★ УВЕДОМЛЯЕМ connectToDevice() об ошибке!
                    gattEvents.trySend(GattEvent.Disconnected(status))

                    if (autoReconnectEnabled) {
                        _state.value = BleState.Connecting
                        scope.launch { delay(800); startAutoConnect() }
                    } else {
                        _state.value = BleState.Idle
                    }
                }
            }
        }

        private fun gattErrorToString(status: Int): String = when (status) {
            BluetoothGatt.GATT_SUCCESS -> "SUCCESS"
            0x05 -> "AUTHENTICATION_FAILURE"
            0x08 -> "CONNECTION_TIMEOUT"
            0x13 -> "UNLIKELY_ERROR"
            0x101 -> "GATT_CONN_TERMINATE_PEER"
            0x102 -> "GATT_CONN_TERMINATE_LOCAL"
            0x103 -> "GATT_CONN_CANCEL"
            else -> "UNKNOWN($status)"
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, if (status == BluetoothGatt.GATT_SUCCESS) "MTU изменён на $mtu" else "Ошибка изменения MTU: $status")
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == BleProtocol.CCCD_UUID) {
                Log.i(TAG, "CCCD ${descriptor.characteristic.uuid} write status=$status")
                gattEvents.trySend(GattEvent.DescriptorWritten(status == BluetoothGatt.GATT_SUCCESS))
            }
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                gattEvents.trySend(GattEvent.Disconnected(status))
                updateError("Ошибка обнаружения сервисов")
                return
            }
            if (!findCharacteristics(gatt)) {
                updateError("Сервис или характеристика не найдены")
                gatt.disconnect()
                return
            }
            bluetoothGatt = gatt

            // ★ СРАЗУ отправляем событие — connectToDevice() получает его мгновенно
            gattEvents.trySend(GattEvent.ServicesDiscovered(gatt))

            // Подписки и MTU — в фоне, НЕ блокируя connectToDevice
            scope.launch {
                gatt.requestMtu(512)
                delay(600)

                // ★ Проверяем, нужно ли сопряжение
                val device = gatt.device
                if (device.bondState != BluetoothDevice.BOND_BONDED) {
                    Log.i(TAG, "Устройство не сопряжено, инициируем bonding...")
                    device.createBond()
                    // Даём время на завершение bonding (PIN-диалог)
                    var retries = 20
                    while (retries > 0 && device.bondState != BluetoothDevice.BOND_BONDED) {
                        delay(500)
                        retries--
                    }
                    if (device.bondState != BluetoothDevice.BOND_BONDED) {
                        Log.w(TAG, "Bonding не завершился за 10 сек, продолжаем без шифрования")
                    }
                }

                subscribeToNotifyCharacteristic(gatt, logCharacteristic, "логов")
                subscribeToNotifyCharacteristic(gatt, actionCharacteristic, "действий")

                _state.value = BleState.Connected
                enableAutoReconnect()
            }
        }

        @SuppressLint("MissingPermission")
        private suspend fun subscribeToNotifyCharacteristic(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic?,
            label: String,
        ): Boolean {
            if (characteristic == null) {
                Log.w(TAG, "Характеристика $label недоступна, подписка пропущена")
                return true
            }
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                Log.e(TAG, "Не удалось включить notify для $label")
                return false
            }
            val cccd = characteristic.descriptors.find { it.uuid == BleProtocol.CCCD_UUID } ?: run {
                Log.e(TAG, "CCCD дескриптор не найден для $label")
                return false
            }
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(cccd)
            // ← ЖДЁМ onDescriptorWrite перед следующей операцией
            return withTimeoutOrNull(3_000) {
                for (event in gattEvents) {
                    if (event is GattEvent.DescriptorWritten) return@withTimeoutOrNull event.success
                }
                false
            } ?: false
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid == BleProtocol.CHAR_TIME_SYNC || characteristic.uuid == BleProtocol.CHAR_NOTIFY) {
                gattEvents.trySend(GattEvent.WriteResult(status == BluetoothGatt.GATT_SUCCESS))
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            when (characteristic.uuid) {
                BleProtocol.CHAR_LOG_STREAM -> parseAndAddLog(characteristic.value)
                BleProtocol.CHAR_ACTION -> {
                    val code = characteristic.value?.firstOrNull()?.toInt()?.and(0xFF) ?: return
                    Log.i(TAG, "Получена команда с часов: 0x%02X".format(code))
                    _actionEvents.tryEmit(code)
                }
            }
        }

        private fun parseAndAddLog(data: ByteArray?) {
            if (data == null || data.size < 6) return
            try {
                val levelCode = data[0].toInt() and 0xFF
                val stringStart = 5
                val fullString = String(data, stringStart, data.size - stringStart, Charsets.UTF_8)
                    .trimEnd('\u0000', ' ', '\n', '\r')
                val colonIndex = fullString.indexOf(':')
                val (tag, message) = if (colonIndex > 0) {
                    fullString.substring(0, colonIndex) to fullString.substring(colonIndex + 1)
                } else {
                    "APP" to fullString
                }

                val entry = LogEntry(level = LogLevel.fromCode(levelCode), tag = tag.take(12), message = message)
                _logEntries.update { (listOf(entry) + it).take(200) }
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка разбора пакета лога", e)
            }
        }
    }

    fun clearLogs() {
        _logEntries.value = emptyList()
    }

    // ==================== Публичный API подключения ====================

    @SuppressLint("MissingPermission")
    fun startAutoConnect() {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        if (!adapter.isEnabled) return
        val savedMac = getSavedMac() ?: return

        _state.value = BleState.Connecting
        bluetoothGatt?.close()
        bluetoothGatt = null

        val device = adapter.getRemoteDevice(savedMac)
        autoReconnectEnabled = true
        bluetoothGatt = device.connectGatt(context, true, gattCallback, BluetoothDevice.TRANSPORT_LE)

        scope.launch {
            delay(45_000)
            if (autoReconnectEnabled && _state.value is BleState.Connecting) {
                Log.w(TAG, "Таймаут автоконнекта, пробуем прямое подключение...")
                bluetoothGatt?.close()
                bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun scanAndConnect() {
        try {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return updateError("Bluetooth недоступен")
            if (!adapter.isEnabled) return updateError("Включите Bluetooth")

            val savedMac = getSavedMac()
            if (savedMac != null) {
                _state.value = BleState.Connecting
                try {
                    val device = adapter.getRemoteDevice(savedMac)
                    val gatt = connectToDevice(device, autoConnect = false)
                    if (gatt != null) {
                        bluetoothGatt = gatt
                        _state.value = BleState.Connected
                        return
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Прямое подключение не удалось", e)
                }
                clearMac()
            }

            _state.value = BleState.Scanning
            val device = scanForDevice(adapter) ?: return updateError("Устройство не найдено (${SCAN_TIMEOUT_MS / 1000} сек)")

            _state.value = BleState.Connecting
            val gatt = connectToDevice(device, autoConnect = false) ?: return updateError("Не удалось подключиться")

            bluetoothGatt = gatt
            _state.value = BleState.Connected
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка подключения", e)
            updateError(e.message ?: "Неизвестная ошибка")
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendJson(jsonString: String): Boolean = writeMutex.withLock {
        val gatt = bluetoothGatt
        val characteristic = notifyCharacteristic
        if (gatt == null || characteristic == null) {
            Log.e(TAG, "Не удалось отправить JSON: BLE не подключён")
            return@withLock false
        }
        val bytes = jsonString.toByteArray(Charsets.UTF_8)
        if (bytes.size > 200) {
            Log.w(TAG, "JSON длиной ${bytes.size} байт превышает рекомендованный лимит 200 байт")
        }
        writeCharacteristic(gatt, characteristic, bytes)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun syncTime() = writeMutex.withLock {
        val gatt = bluetoothGatt ?: return updateError("Нет подключения")
        val characteristic = timeCharacteristic ?: return updateError("Нет подключения")

        // ★ Ждём шифрования перед записью
        if (!waitForEncryption(gatt)) {
            return updateError("Шифрование не установлено")
        }

        try {
            _state.value = BleState.Syncing
            val payload = encodeTimePayload()
            val success = writeCharacteristic(gatt, characteristic, payload)
            if (success) {
                _state.value = BleState.SyncComplete
                delay(2000)
                if (_state.value is BleState.SyncComplete) _state.value = BleState.Connected
            } else {
                updateError("Ошибка записи в характеристику времени")
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { updateError("Ошибка синхронизации: ${e.message}") }
    }

    // ★ Новая вспомогательная функция
    @SuppressLint("MissingPermission")
    private suspend fun waitForEncryption(gatt: BluetoothGatt, timeoutMs: Long = 10_000): Boolean {
        val device = gatt.device
        if (device.bondState == BluetoothDevice.BOND_BONDED) return true
        // Если не bonded, ждём
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (device.bondState == BluetoothDevice.BOND_BONDED) return true
            delay(300)
        }
        return device.bondState == BluetoothDevice.BOND_BONDED
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        disableAutoReconnect()
        try {
            bluetoothGatt?.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка отключения", e)
            bluetoothGatt?.close()
        } finally {
            bluetoothGatt = null
            timeCharacteristic = null
            notifyCharacteristic = null
            actionCharacteristic = null
            logCharacteristic = null
            drainGattEvents()
            _state.value = BleState.Idle
        }
    }

    val isConnected: Boolean
        get() = _state.value is BleState.Connected || _state.value is BleState.SyncComplete

    // ==================== Сканирование / подключение (детали) ====================

    @SuppressLint("MissingPermission")
    private suspend fun scanForDevice(adapter: BluetoothAdapter): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        return try {
            withTimeoutOrNull(SCAN_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val callback = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            // ★ Пробуем несколько способов получить имя
                            val name = result.scanRecord?.deviceName
                                ?: result.device.name
                                ?: result.scanRecord?.getServiceData(null)?.let { null }

                            // ★ Также проверяем по UUID сервиса (более надёжно)
                            val hasOurService = result.scanRecord?.serviceUuids?.any {
                                it.uuid == BleProtocol.SERVICE_UUID
                            } ?: false

                            val nameMatch = name?.equals(BleProtocol.DEVICE_NAME, ignoreCase = true) == true

                            if ((nameMatch || hasOurService) && cont.isActive) {
                                Log.i(TAG, "Найдено устройство: name=$name, addr=${result.device.address}")
                                cont.resume(result.device)
                            }
                        }
                        override fun onScanFailed(errorCode: Int) {
                            Log.e(TAG, "Сканирование не удалось: код $errorCode")
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    // ★ Фильтр по имени (если поддерживается)
                    val filter = ScanFilter.Builder()
                        .setDeviceName(BleProtocol.DEVICE_NAME)
                        .build()
                    val settings = ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build()
                    scanner.startScan(listOf(filter), settings, callback)
                    cont.invokeOnCancellation { scanner.stopScan(callback) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка сканирования", e)
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectToDevice(device: BluetoothDevice, autoConnect: Boolean): BluetoothGatt? {
        drainGattEvents()
        val gatt = device.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
        val timeout = if (autoConnect) 30_000L else CONNECT_TIMEOUT_MS

        return withTimeoutOrNull(timeout) {
            for (event in gattEvents) {
                when (event) {
                    is GattEvent.ServicesDiscovered -> return@withTimeoutOrNull event.gatt
                    is GattEvent.Disconnected -> {
                        gatt.close()
                        return@withTimeoutOrNull null
                    }
                    is GattEvent.WriteResult,
                    is GattEvent.DescriptorWritten -> continue  // игнорируем
                }
            }
            null
        } ?: run {
            Log.w(TAG, "Таймаут подключения")
            if (!autoConnect) {
                gatt.disconnect()
                gatt.close()
            }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun findCharacteristics(gatt: BluetoothGatt): Boolean {
        val service = gatt.getService(BleProtocol.SERVICE_UUID) ?: run {
            Log.e(TAG, "Сервис ${BleProtocol.SERVICE_UUID} не найден")
            return false
        }
        timeCharacteristic = service.getCharacteristic(BleProtocol.CHAR_TIME_SYNC)
        notifyCharacteristic = service.getCharacteristic(BleProtocol.CHAR_NOTIFY)
        actionCharacteristic = service.getCharacteristic(BleProtocol.CHAR_ACTION)
        logCharacteristic = service.getCharacteristic(BleProtocol.CHAR_LOG_STREAM)

        if (timeCharacteristic == null) Log.e(TAG, "Характеристика времени не найдена")
        if (notifyCharacteristic == null) Log.e(TAG, "Характеристика уведомлений не найдена")
        if (actionCharacteristic == null) {
            Log.w(TAG, "Характеристика действий не найдена — команды с часов (плеер и т.д.) работать не будут")
        }
        if (logCharacteristic == null) Log.w(TAG, "Характеристика логов не найдена")

        return timeCharacteristic != null && notifyCharacteristic != null
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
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
                    is GattEvent.DescriptorWritten -> continue  // игнорируем
                }
            }
            false
        } ?: false
    }

    private fun encodeTimePayload(timestampMs: Long = System.currentTimeMillis()): ByteArray {
        val utcEpochSec = timestampMs / 1000L
        val offsetSec = TimeZone.getDefault().getOffset(timestampMs) / 1000L
        val localEpochSec = (utcEpochSec + offsetSec).toInt()
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(localEpochSec).array()
    }

    private fun updateError(message: String) {
        Log.e(TAG, message)
        _state.value = BleState.Error(message)
    }

    private fun saveMac(mac: String) = prefs.edit().putString(KEY_MAC_ADDRESS, mac).apply()
    private fun getSavedMac(): String? = prefs.getString(KEY_MAC_ADDRESS, null)
    private fun clearMac() = prefs.edit().remove(KEY_MAC_ADDRESS).apply()
    private fun drainGattEvents() {
        while (gattEvents.tryReceive().isSuccess) {
        }
    }
}