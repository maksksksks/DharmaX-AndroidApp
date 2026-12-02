package my.k.dharmax.sync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances as I
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import java.util.Calendar
import java.util.TimeZone

/**
 * События календаря -> экран событий и календарь на часах.
 * Источник - системный Calendar Provider: в нём уже лежат календари Google-аккаунта (их синхронизирует
 * штатное приложение), поэтому не нужны ни OAuth, ни сеть, ни Google Play Services.
 *
 * Без опросов: запрос при подключении, при изменении календаря (ContentObserver, склейка 3 с) и раз в 6 ч.
 * Если ничего не изменилось, в эфир не уходит ни байта.
 */
class CalendarSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (String) -> Boolean,
) {
    private companion object {
        const val TAG = "CalendarSync"
        const val WINDOW_DAYS = 45
        const val DEBOUNCE_MS = 3_000L
        const val RETRY_MS = 60_000L
        const val REFRESH_MS = 6 * 60 * 60 * 1000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var job: Job? = null

    // id -> хэш доставленного на часы набора; null - слать всё (новое соединение / сбой доставки)
    @Volatile private var delivered: Map<String, Int>? = null
    // id, которые часы когда-либо получали: чтобы удалить события, пропавшие, пока связи не было
    @Volatile private var everSent: Set<String> = emptySet()

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = schedule(DEBOUNCE_MS)
    }
    private val syncRunnable = Runnable { sync() }
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            sync()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    fun start() {
        if (running) return
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Нет разрешения READ_CALENDAR: события не синхронизируются")
            return
        }
        running = true
        delivered = null                                    // часы могли перезагрузиться
        context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        schedule(0)
        handler.postDelayed(refreshRunnable, REFRESH_MS)
    }

    /** Часы сообщили, что у них пусто (перезагрузка): отправить всё заново. */
    fun forceResend() {
        delivered = null
        schedule(0)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(syncRunnable)
        handler.removeCallbacks(refreshRunnable)
        runCatching { context.contentResolver.unregisterContentObserver(observer) }
        job?.cancel()
        job = null
    }

    private fun schedule(delayMs: Long) {
        if (!running) return
        handler.removeCallbacks(syncRunnable)
        handler.postDelayed(syncRunnable, delayMs)
    }

    private fun sync() {
        if (!running) return
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            val planned = try {
                CalendarPlanner.plan(queryRows(System.currentTimeMillis()), TimeZone.getDefault())
            } catch (e: SecurityException) {
                Log.w(TAG, "Доступ к календарю отозван"); return@launch
            }
            val diff = CalendarPlanner.diff(delivered, planned)
            if (!diff.changed) return@launch

            val plannedIds = planned.map { it.id }.toSet()
            val toDelete = (diff.removedIds + everSent.filter { it !in plannedIds }).toSet()
            var ok = true
            for (id in toDelete) if (!send(BleProtocol.eventDelete(id = id))) { ok = false; break }
            if (ok) for (e in planned) {
                val json = WatchText.fitText(e.text) {
                    BleProtocol.eventNew(id = e.id, calendarName = CalendarPlanner.SOURCE_NAME, title = e.title, text = it, ts = e.tsLocal, silent = true)
                }
                if (!send(json)) { ok = false; break }
            }
            if (ok) {
                delivered = planned.associate { it.id to it.hashCode() }
                everSent = plannedIds
                Log.i(TAG, "Календарь: ${planned.size} событий, удалено ${toDelete.size}")
            } else {
                delivered = null
                handler.post { schedule(RETRY_MS) }
            }
        }
    }

    private fun queryRows(nowMs: Long): List<CalendarRow> {
        val start = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, start + WINDOW_DAYS * 24L * 60 * 60 * 1000)
        }.build()
        val projection = arrayOf(I.EVENT_ID, I.TITLE, I.BEGIN, I.END, I.ALL_DAY, I.EVENT_LOCATION, I.SELF_ATTENDEE_STATUS)
        val rows = ArrayList<CalendarRow>()
        context.contentResolver.query(uri, projection, null, null, "${I.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue   // отклонённые не нужны
                rows += CalendarRow(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3), c.getInt(4) == 1, c.getString(5))
            }
        }
        return rows
    }
}
