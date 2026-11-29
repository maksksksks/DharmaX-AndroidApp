package my.k.dharmax.sync

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Один экземпляр события из Calendar Provider (у повторяющегося события - по строке на каждое вхождение). */
data class CalendarRow(
    val eventId: Long, val title: String?, val beginMs: Long, val endMs: Long, val allDay: Boolean, val location: String?,
)

/** Событие, готовое к отправке (поля уже уложены в лимиты прошивки). */
data class PlannedEvent(val id: String, val title: String, val text: String, val tsLocal: Long)

/** Какие события отправить и что удалить. Чистая логика, без Android API. */
object CalendarPlanner {
    /** Столько событий держит кольцо на часах: больше слать незачем. */
    const val MAX_EVENTS = 30
    const val SOURCE_NAME = "Календарь"

    /** Ближайшие события по возрастанию начала: кольцо на часах хранит порядок прихода. */
    fun plan(rows: List<CalendarRow>, tz: TimeZone, max: Int = MAX_EVENTS): List<PlannedEvent> =
        rows.sortedBy { it.beginMs }.take(max).map { r ->
            PlannedEvent(
                id = WatchText.truncateUtf8("${r.eventId}:${r.beginMs}", WatchText.MAX_ID),
                title = WatchText.truncateUtf8(r.title?.takeIf { it.isNotBlank() } ?: "(без названия)", WatchText.MAX_TITLE),
                text = WatchText.truncateUtf8(describe(r, tz), WatchText.MAX_TEXT),
                // Событие "на весь день" хранится как полночь UTC: пояс прибавлять нельзя, иначе уедет дата
                tsLocal = if (r.allDay) r.beginMs / 1000L else WatchText.localSeconds(r.beginMs, tz),
            )
        }

    private fun describe(r: CalendarRow, tz: TimeZone): String {
        val loc = r.location?.trim().orEmpty()
        val time = if (r.allDay) "Весь день" else {
            val f = SimpleDateFormat("HH:mm", Locale.getDefault()).apply { timeZone = tz }
            "${f.format(r.beginMs)}–${f.format(r.endMs)}"
        }
        return if (loc.isEmpty()) time else "$time · $loc"
    }

    data class Diff(val removedIds: List<String>, val changed: Boolean)

    /**
     * [delivered]: id -> хэш доставленного набора (null - слать всё, например после переподключения).
     * При любом изменении переотправляется ВЕСЬ набор по порядку: часы при повторе id переносят запись
     * в конец кольца, и порядок остаётся хронологическим.
     */
    fun diff(delivered: Map<String, Int>?, planned: List<PlannedEvent>): Diff {
        if (delivered == null) return Diff(emptyList(), true)
        val now = planned.associate { it.id to it.hashCode() }
        val removed = delivered.keys.filter { it !in now }
        return Diff(removed, removed.isNotEmpty() || now != delivered)
    }
}
