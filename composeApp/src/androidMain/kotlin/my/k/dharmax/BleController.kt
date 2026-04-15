//package my.k.dharmax
//
//import com.juul.kable.FilterAdvertisement
//import com.juul.kable.Scanner
//import com.juul.kable.filter
//import com.juul.kable.write
//import kotlinx.coroutines.flow.first
//import java.nio.ByteBuffer
//import java.nio.ByteOrder
//import java.util.Scanner
//import kotlin.coroutines.cancellation.CancellationException
//
//class WatchTimeSync {
//
//    // UUID должны быть в формате строк. Kable умеет работать с 16-битными UUID,
//    // дополняя их базовым Bluetooth UUID: 0000XXXX-0000-1000-8000-00805f9b34fb
//    companion object {
//        const val SERVICE_UUID = "00001234-0000-1000-8000-00805f9b34fb"
//        const val CHAR_UUID = "00005678-0000-1000-8000-00805f9b34fb"
//        const val DEVICE_NAME = "WristWatch"
//    }
//
//    /**
//     * Функция для синхронизации времени по нажатию кнопки
//     */
//    suspend fun syncCurrentTime(): Result<Unit> {
//        return try {
//            // 1. Ищем часы
//            val scanner = Scanner {
//                filters {
//                    match {
//                        name = DEVICE_NAME
//                        // Или можно фильтровать по сервису:
//                        // service = uuidFrom(SERVICE_UUID)
//                    }
//                }
//            }
//
//            // Ждем первое найденное устройство
//            val advertisement = scanner.first()
//            val peripheral = advertisement.peripheral
//
//            // 2. Подключаемся
//            peripheral.connect()
//
//            // 3. Готовим данные (4 байта текущего времени)
//            val epochSeconds = (System.currentTimeMillis() / 1000).toInt()
//
//            // ВАЖНО: ESP32 использует Little-Endian! Обязательно меняем порядок байтов.
//            val bytes = ByteBuffer.allocate(4)
//                .order(ByteOrder.LITTLE_ENDIAN)
//                .putInt(epochSeconds)
//                .array()
//
//            // 4. Записываем в характеристику
//            // Kable автоматически определит, что характеристика поддерживает Write без ответа
//            // (BLE_GATT_CHR_F_WRITE_NO_RSP), если это прописано на ESP32
//            peripheral.write(CHAR_UUID, bytes)
//
//            // 5. Отключаемся
//            peripheral.disconnect()
//
//            Result.success(Unit)
//        } catch (e: CancellationException) {
//            // Корутина была отменена (пользователь вышел из экрана)
//            throw e
//        } catch (e: Exception) {
//            Result.failure(e)
//        }
//    }
//}