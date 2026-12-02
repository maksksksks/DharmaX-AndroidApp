package my.k.dharmax.ble

import org.json.JSONObject
import java.util.UUID

/**
 * Единый источник правды по BLE-протоколу связи с часами DharmaX (ESP32-S3, NimBLE).
 *
 * Должен оставаться в 1:1 соответствии с `svc_ble_sync.c` на стороне часов —
 * см. также ble_protocol_additions.md / svc_ble_sync_patch.md, приложенные к
 * проекту. Раньше сборка JSON-пакетов была продублирована в трёх местах
 * (MainActivity, WatchNotificationService, NotificationActionReceiver) —
 * теперь один источник правды.
 */
object BleProtocol {

    // ---- GATT UUID-ы (совпадают с svc_ble_sync.c: BLE_SVC_UUID_TIME_SYNC = 0x1234 и т.д.) ----
    val SERVICE_UUID: UUID = UUID.fromString("00001234-0000-1000-8000-00805f9b34fb")

    /** WRITE: телефон -> часы, epoch-время (4 байта, little-endian). */
    val CHAR_TIME_SYNC: UUID = UUID.fromString("00005678-0000-1000-8000-00805f9b34fb")

    /** WRITE: телефон -> часы, JSON-пакет {"t": "...", "d": {...}}. */
    val CHAR_NOTIFY: UUID = UUID.fromString("00005679-0000-1000-8000-00805f9b34fb")

    /** NOTIFY: часы -> телефон, 1 байт кода действия (авто-яркость, плеер). */
    val CHAR_ACTION: UUID = UUID.fromString("00005680-0000-1000-8000-00805f9b34fb")

    /** NOTIFY: часы -> телефон, бинарный лог-стрим. */
    val CHAR_LOG_STREAM: UUID = UUID.fromString("00005681-0000-1000-8000-00805f9b34fb")

    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val DEVICE_NAME = "DharmaX"

    // ---- Коды действий "часы -> телефон" на характеристике CHAR_ACTION ----
    // 0x01/0x02 уже существуют на прошивке (авто-яркость, см. svc_auto_brightness);
    // 0x10-0x12 добавлены в ble_protocol_additions.md для плеера.
    const val ACTION_AUTO_BRIGHTNESS_ON = 0x01
    const val ACTION_AUTO_BRIGHTNESS_OFF = 0x02
    const val ACTION_MEDIA_PLAY_PAUSE = 0x10
    const val ACTION_MEDIA_NEXT = 0x11
    const val ACTION_MEDIA_PREV = 0x12
    const val ACTION_MEDIA_SEEK_BACK = 0x13   // -15 с
    const val ACTION_MEDIA_SEEK_FWD = 0x14    // +15 с
    const val ACTION_MEDIA_VOL_UP = 0x15
    const val ACTION_MEDIA_VOL_DOWN = 0x16

    // Часы -> телефон: служебные сигналы (см. ТЗ на прошивку)
    const val ACTION_SCREEN_PLAYER_OPENED = 0x20   // на часах открылся экран плеера
    const val ACTION_SCREEN_PLAYER_CLOSED = 0x21   // экран плеера закрылся
    const val ACTION_WATCH_STORE_EMPTY = 0x22      // после подключения: на часах нет новостей/событий (после перезагрузки) - прислать заново

    // ---- Типы JSON-пакетов "t" (телефон -> часы) на характеристике CHAR_NOTIFY ----
    private const val TYPE_NOTIFY_NEW = "n_new"
    private const val TYPE_NOTIFY_DEL = "n_del"
    private const val TYPE_EVENT_NEW = "e_new"
    private const val TYPE_EVENT_DEL = "e_del"
    private const val TYPE_NEWS_NEW = "news_new"
    private const val TYPE_MEDIA = "media"
    private const val TYPE_PHONE_STATUS = "phone_status"
    private const val TYPE_WEATHER = "weather"

    // -- Уведомления (n_new/n_del) --
    fun notificationNew(
        id: String,
        app: String,
        title: String,
        text: String,
        group: String = "",
        ts: Long = nowSec(),
    ): String = packet(TYPE_NOTIFY_NEW, feedItem(id, app, title, text, group, ts))

    fun notificationDelete(id: String? = null, group: String? = null): String =
        packet(TYPE_NOTIFY_DEL, deleteItem(id, group))

    // -- События календаря (e_new/e_del) - тот же формат, что n_new/n_del --
    fun eventNew(
        id: String,
        calendarName: String,
        title: String,
        text: String,
        group: String = "",
        ts: Long = nowSec(),
        silent: Boolean = false,
    ): String = packet(TYPE_EVENT_NEW, feedItem(id, calendarName, title, text, group, ts, silent))

    fun eventDelete(id: String? = null, group: String? = null): String =
        packet(TYPE_EVENT_DEL, deleteItem(id, group))

    // -- Новости (news_new) - у часов нет обработчика удаления новости --
    fun newsNew(id: String, source: String, title: String, text: String, ts: Long = nowSec(), silent: Boolean = false): String =
        packet(
            TYPE_NEWS_NEW,
            JSONObject().apply {
                put("id", id)
                put("app", source)
                put("title", title)
                put("txt", text)
                put("ts", ts)
                if (silent) put("sil", 1)
            },
        )

    // -- Плеер (media): телефон шлёт текущее состояние при каждом изменении --
    fun mediaState(title: String, artist: String, positionSec: Int, durationSec: Int, isPlaying: Boolean): String =
        packet(
            TYPE_MEDIA,
            JSONObject().apply {
                put("title", title)
                put("artist", artist)
                put("pos", positionSec)
                put("dur", durationSec)
                put("playing", isPlaying)
            },
        )

    // -- Статус телефона (phone_status): связь/батарея/оператор --
    fun phoneStatus(signalPercent: Int?, batteryPercent: Int?, charging: Boolean, carrier: String): String =
        packet(
            TYPE_PHONE_STATUS,
            JSONObject().apply {
                put("signal", signalPercent ?: -1)
                put("battery", batteryPercent ?: -1)
                put("charging", charging)
                put("carrier", carrier)
            },
        )

    /** Погода: состав полей - в weather/WeatherPacket.kt. */
    fun weatherPacket(data: JSONObject): String = packet(TYPE_WEATHER, data)

    private fun packet(type: String, data: JSONObject): String =
        JSONObject().put("t", type).put("d", data).toString()

    // silent = фоновая синхронизация: часы не вибрируют (иначе 30 событий при подключении = 30 вибраций)
    private fun feedItem(id: String, app: String, title: String, text: String, group: String, ts: Long, silent: Boolean = false) =
        JSONObject().apply {
            put("id", id)
            put("app", app)
            put("title", title)
            put("txt", text)
            put("ts", ts)
            if (group.isNotEmpty()) put("grp", group)
            if (silent) put("sil", 1)
        }

    private fun deleteItem(id: String?, group: String?) =
        JSONObject().apply {
            if (!group.isNullOrEmpty()) put("grp", group)
            if (!id.isNullOrEmpty()) put("id", id)
        }

    private fun nowSec() = System.currentTimeMillis() / 1000
}
