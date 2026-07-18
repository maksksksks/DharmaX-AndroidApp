package my.k.dharmax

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
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.intl.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date

class WatchTimeSync private constructor(private val context: Context) {

    // ★ Добавляем скоуп для фоновых корутин внутри синглтона
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ★ Флаг: нужно ли пытаться автоподключиться при обрыве
    private var autoReconnectEnabled = false
    private var isReceiverRegistered = false

    private var isBluetoothOn = true

    companion object {
        private const val TAG = "WatchTimeSync"
        val SERVICE_UUID: UUID = UUID.fromString("00001234-0000-1000-8000-00805f9b34fb")
        val CHAR_UUID: UUID = UUID.fromString("00005678-0000-1000-8000-00805f9b34fb")
        val CHAR_UUID_NOTIFY: UUID = UUID.fromString("00005679-0000-1000-8000-00805f9b34fb")
        val CHAR_UUID_ACTION: UUID = UUID.fromString("00005680-0000-1000-8000-00805f9b34fb") // кнопки
        val CHAR_UUID_LOGS: UUID = UUID.fromString("00005681-0000-1000-8000-00805f9b34fb")  // ★ НОВОЕ: логи

        const val DEVICE_NAME = "DharmaX"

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
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null

    private var logCharacteristic: BluetoothGattCharacteristic? = null
    private val _logEntries = MutableStateFlow<List<LogEntry>>(emptyList())
    val logEntries: StateFlow<List<LogEntry>> = _logEntries.asStateFlow()

    // ★ Структура для представления лога в UI:
    data class LogEntry(
        val timestamp: Long,
        val level: LogLevel,
        val tag: String,
        val message: String,
        val rawTimestamp: Long = System.currentTimeMillis(),
        val uniqueId: Long = System.nanoTime() + (logEntryCounter.getAndIncrement() shl 20)
    ) {
        companion object {
            private val logEntryCounter = java.util.concurrent.atomic.AtomicLong(0)
        }

        val displayTime: String
            get() = SimpleDateFormat("HH:mm:ss.SSS")
                .format(Date(rawTimestamp))
    }

    enum class LogLevel(val code: Int, val label: String, val color: Color) {
        ERROR(0, "E", Color(0xFFD32F2F)),   // красный
        WARN(1, "W", Color(0xFFFF9800)),    // оранжевый
        INFO(2, "I", Color(0xFF388E3C)),    // зелёный
        DEBUG(3, "D", Color(0xFF9E9E9E));   // серый

        companion object {
            fun fromCode(code: Int) = entries.find { it.code == code } ?: INFO
        }
    }
    private val gattEvents = Channel<GattEvent>(Channel.UNLIMITED)
    private val writeMutex = Mutex()

    // ★ Ресивер для отслеживания включения Bluetooth на телефоне
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (state) {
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
                                // ★ Когда BT включился, GATT объект убит системой.
                                // Создаем НОВЫЙ с autoConnect=true
                                startAutoConnect()
                            }
                        }
                    }
                }
            }
        }
    }

    // ★ Вызывай этот метод при успешном ручном подключении в scanAndConnect
    private fun enableAutoReconnect() {
        autoReconnectEnabled = true
        if (!isReceiverRegistered) {
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            context.registerReceiver(bluetoothStateReceiver, filter)
            isReceiverRegistered = true
        }
    }

    // ★ Очистка при ручном отключении
    private fun disableAutoReconnect() {
        autoReconnectEnabled = false
        if (isReceiverRegistered) {
            try { context.unregisterReceiver(bluetoothStateReceiver) } catch (e: Exception) {}
            isReceiverRegistered = false
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

                    // ★ FIX: единая стратегия реконнекта.
                    //
                    // Раньше сначала пытались gatt.connect() на том же объекте, а при неудаче
                    // создавали новый через startAutoConnect(). В реальности gatt.connect()
                    // после status!=0 часто возвращает true, но коллбэк никогда не приходит —
                    // это создавало "призрачный" Connecting, 45-секундные таймауты и гонку
                    // с SMP: Android отправлял LL_ENC_REQ на старом ACL-линке, часы
                    // видели этот линк уже как новый (после реконнекта) → сбой шифрования.
                    //
                    // Теперь: всегда закрываем старый GATT и запрашиваем свежий через
                    // connectGatt(autoConnect=true). Это гарантирует чистый state machine
                    // у Android и чистую пару ACL/SMP у часов.
                    targetCharacteristic = null
                    notifyCharacteristic = null
                    try { gatt.close() } catch (e: Exception) {}
                    bluetoothGatt = null
                    drainGattEvents()

                    if (autoReconnectEnabled) {
                        val device = gatt.device
                        if (device.bondState != BluetoothDevice.BOND_BONDED) {
                            Log.w(TAG, "⚠ Устройство не в состоянии BOND_BONDED, автоконнект может не сработать")
                        }
                        _state.value = BleState.Connecting
                        scope.launch {
                            // Короткая пауза, чтобы стек Android успел освободить ACL-линк
                            delay(800)
                            startAutoConnect()
                        }
                    } else {
                        // Пользователь явно отключился — чистим
                        _state.value = BleState.Idle
                    }
                }
            }
        }

        // ★ Хелпер для логирования кодов ошибок
        private fun gattErrorToString(status: Int): String = when (status) {
            BluetoothGatt.GATT_SUCCESS -> "SUCCESS"
            0x01 -> "INVALID_HANDLE"
            0x02 -> "READ_NOT_PERMITTED"
            0x03 -> "WRITE_NOT_PERMITTED"
            0x05 -> "AUTHENTICATION_FAILURE" // ← Частая причина повторного PIN!
            0x08 -> "CONNECTION_TIMEOUT"
            0x13 -> "UNLIKELY_ERROR"
            0x101 -> "GATT_CONN_TERMINATE_PEER"
            0x102 -> "GATT_CONN_TERMINATE_LOCAL"
            0x103 -> "GATT_CONN_CANCEL"
            else -> "UNKNOWN($status)"
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "MTU изменен на: $mtu")
            } else {
                Log.e(TAG, "Ошибка изменения MTU: $status")
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid == UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    Log.i(TAG, "✅ CCCD записан УСПЕШНО! Уведомления включены.")
                } else {
                    Log.e(TAG, "❌ Ошибка записи CCCD: status=$status")
                    when (status) {
                        BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ->
                            Log.e(TAG, "   → Требуется аутентификация (сопряжение)")
                        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION ->
                            Log.e(TAG, "   → Требуется шифрование")
                        else -> Log.e(TAG, "   → Неизвестная ошибка")
                    }
                }
            }
        }

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "✅ Сервисы обнаружены")

                if (findCharacteristics(gatt)) {
                    bluetoothGatt = gatt
                    gatt.requestMtu(512)

                    scope.launch {
                        delay(600)

                        // ★ Включаем уведомления для логов
                        logCharacteristic?.let { chr ->
                            Log.i(TAG, "📡 Попытка включить уведомления для логов...")
                            if (gatt.setCharacteristicNotification(chr, true)) {
                                Log.i(TAG, "✅ setCharacteristicNotification вернул true")

                                // Ищем CCCD дескриптор
                                val cccdDescriptor = chr.descriptors.find {
                                    it.uuid == UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
                                }

                                if (cccdDescriptor != null) {
                                    Log.i(TAG, "✅ CCCD дескриптор найден: ${cccdDescriptor.uuid}")
                                    cccdDescriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE

                                    val writeSuccess = gatt.writeDescriptor(cccdDescriptor)
                                    Log.i(TAG, "📝 writeDescriptor вернул: $writeSuccess")

                                    if (writeSuccess) {
                                        Log.i(TAG, "🎉 Подписка на логи УСПЕШНО активирована")
                                    } else {
                                        Log.e(TAG, "❌ Ошибка записи в CCCD дескриптор")
                                    }
                                } else {
                                    Log.e(TAG, "❌ CCCD дескриптор НЕ найден!")
                                    Log.e(TAG, "   Доступные дескрипторы:")
                                    chr.descriptors.forEach { desc ->
                                        Log.e(TAG, "   - ${desc.uuid}")
                                    }
                                }
                            } else {
                                Log.e(TAG, "❌ setCharacteristicNotification вернул false")
                            }
                        } ?: Log.e(TAG, "❌ logCharacteristic = null")

                        gattEvents.trySend(GattEvent.ServicesDiscovered(gatt))
                        _state.value = BleState.Connected
                        enableAutoReconnect()
                    }
                } else {
                    updateError("Сервис или характеристика не найдены")
                    gatt.disconnect()
                }
            } else {
                Log.e(TAG, "Ошибка обнаружения сервисов: $status")
                gattEvents.trySend(GattEvent.Disconnected(status))
                updateError("Ошибка обнаружения сервисов")
            }
        }


        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == CHAR_UUID || characteristic.uuid == CHAR_UUID_NOTIFY) {
                val success = status == BluetoothGatt.GATT_SUCCESS
                Log.i(TAG, "Запись завершена: success=$success, status=$status")
                gattEvents.trySend(GattEvent.WriteResult(success))
            }
        }


        // Добавляем новый метод в gattCallback:
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            // ★ Обработка логов
            if (characteristic.uuid == CHAR_UUID_LOGS) {
                Log.d(TAG, "📥 Получены данные логов: ${characteristic.value.size} байт")
                Log.d(TAG, "   Hex: ${characteristic.value.joinToString(" ") { "%02X".format(it) }}")
                parseAndAddLog(characteristic.value)
                return
            }

            // ★ Обработка уведомлений (существующий код)
            if (characteristic.uuid == CHAR_UUID_NOTIFY) {
                // ... ваш существующий код парсинга уведомлений ...
                return
            }
        }

        // ★ Метод парсинга бинарного пакета лога:
        private fun parseAndAddLog(data: ByteArray?) {
            if (data == null || data.size < 6) {  // минимум: 1B level + 4B ts + 1B string
                Log.w(TAG, "Log packet too short: ${data?.size ?: 0}")
                return
            }

            try {
                // Формат: [1B level][4B timestamp_ms LE][string "TAG:msg\0"]
                val levelCode = data[0].toInt() and 0xFF
                val timestampMs = ByteBuffer.wrap(data, 1, 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .int
                    .toLong()

                // Строка начинается с 5-го байта, ищем разделитель ":"
                val stringStart = 5
                val fullString = String(data, stringStart, data.size - stringStart, Charsets.UTF_8)
                    .trimEnd('\u0000', ' ', '\n', '\r')

                // Разделяем TAG и сообщение по первому ":"
                val colonIndex = fullString.indexOf(':')
                val (tag, message) = if (colonIndex > 0) {
                    fullString.substring(0, colonIndex) to fullString.substring(colonIndex + 1)
                } else {
                    "APP" to fullString
                }

                val entry = LogEntry(
                    timestamp = timestampMs,
                    level = LogLevel.fromCode(levelCode),
                    tag = tag.take(12),  // ограничиваем длину тега
                    message = message,
                    rawTimestamp = System.currentTimeMillis()
                )

                // Добавляем в начало списка (новые сверху), ограничиваем до 200 записей
                _logEntries.update { current ->
                    (listOf(entry) + current).take(200)
                }

                // Опционально: лог в Logcat для отладки
                Log.d("WatchLog", "[${entry.level.label}] ${entry.tag}: ${entry.message}")

            } catch (e: Exception) {
                Log.e(TAG, "Error parsing log packet", e)
            }
        }


    }

    fun clearLogs() {
        _logEntries.value = emptyList()
    }

    // ==================== Public API ====================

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

        // Создаём GATT с autoConnect=true
        bluetoothGatt = device.connectGatt(context, true, gattCallback, BluetoothDevice.TRANSPORT_LE)

        // ★ Фоллбэк: если за 45 секунд не подключилось — пробуем прямое подключение
        scope.launch {
            delay(45_000)
            if (autoReconnectEnabled && _state.value is BleState.Connecting) {
                Log.w(TAG, "⏱ Таймаут автоконнекта, пробуем прямое подключение...")
                bluetoothGatt?.close()
                bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun scanAndConnect() {
        try {
            val adapter = BluetoothAdapter.getDefaultAdapter()
                ?: return updateError("Bluetooth недоступен")

            if (!adapter.isEnabled) return updateError("Включите Bluetooth!")

            val savedMac = getSavedMac()
            if (savedMac != null) {
                _state.value = BleState.Connecting
                try {
                    val device = adapter.getRemoteDevice(savedMac)
                    // ★ autoConnect = false для быстрого прямого подключения!
                    val gatt = connectToDevice(device, autoConnect = false)
                    if (gatt != null && findCharacteristics(gatt)) {
                        bluetoothGatt = gatt
                        _state.value = BleState.Connected
                        return
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Прямое подключение не удалось", e)
                }
                // Если прямое не получилось (например, сменили MAC), чистим и идем сканировать
                clearMac()
            }

            _state.value = BleState.Scanning
            val device = scanForDevice(adapter)
                ?: return updateError("Устройство не найдено (${SCAN_TIMEOUT_MS / 1000} сек)")

            _state.value = BleState.Connecting
            val gatt = connectToDevice(device, autoConnect = false)
                ?: return updateError("Не удалось подключиться к устройству")

            if (!findCharacteristics(gatt)) {
                return updateError("Сервис или характеристика не найдены")
            }

            bluetoothGatt = gatt
            _state.value = BleState.Connected

            BleForegroundService.start(context)
            return

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка подключения", e)
            updateError(e.message ?: "Неизвестная ошибка")
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendJson(jsonString: String): Unit = writeMutex.withLock {
        val gatt = bluetoothGatt
        val characteristic = notifyCharacteristic

        if (gatt == null || characteristic == null) {
            Log.e(TAG, "НЕ УДАЛОСЬ ОТПРАВИТЬ JSON: BLE не подключен")
            return
        }

        try {
            val bytes = jsonString.toByteArray(Charsets.UTF_8)

            // Так как мы ограничили длину полей на этапе сбора JSON,
            // размер пакета должен быть около 150-200 байт.
            // Если вдруг он больше MTU, мы просто логируем ошибку,
            // но НЕ обрезаем байты, чтобы не сломать скобки JSON!
            if (bytes.size > 200) {
                Log.e(TAG, "JSON слишком большой (${bytes.size} байт). Уменьшите лимиты в WatchNotificationService!")
                // Можно либо не отправлять, либо отправить (если вы уверены, что MTU 512 работает стабильно)
                // Пока оставим отправку, так как запрос MTU 512 у вас есть
            }

            val success = writeCharacteristic(gatt, characteristic, bytes)
            if (!success) Log.e(TAG, "Ошибка записи JSON в характеристику")

        } catch (e: Exception) {
            Log.e(TAG, "Исключение при отправке JSON", e)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun syncTime() = writeMutex.withLock {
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
        disableAutoReconnect()
        try {
            bluetoothGatt?.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка отключения", e)
            bluetoothGatt?.close()
            bluetoothGatt = null
            _state.value = BleState.Idle
        } finally {
            bluetoothGatt = null
            targetCharacteristic = null
            notifyCharacteristic = null
            drainGattEvents()
            _state.value = BleState.Idle

            BleForegroundService.stop(context)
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
                    is GattEvent.WriteResult -> continue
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

    // ==================== Characteristic & Write ====================

    @SuppressLint("MissingPermission")
    private fun findCharacteristics(gatt: BluetoothGatt): Boolean {
        val service = gatt.getService(SERVICE_UUID)
            ?: run {
                Log.e(TAG, "Сервис $SERVICE_UUID не найден")
                return false
            }

        targetCharacteristic = service.getCharacteristic(CHAR_UUID)
        notifyCharacteristic = service.getCharacteristic(CHAR_UUID_NOTIFY)
        logCharacteristic = service.getCharacteristic(CHAR_UUID_LOGS)

        if (targetCharacteristic == null) Log.e(TAG, "Характеристика времени не найдена")
        if (notifyCharacteristic == null) Log.e(TAG, "Характеристика уведомлений не найдена")
        if (logCharacteristic == null) Log.w(TAG, "Характеристика логов не найдена")

        return targetCharacteristic != null && notifyCharacteristic != null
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
        while (gattEvents.tryReceive().isSuccess) {  }
    }
}