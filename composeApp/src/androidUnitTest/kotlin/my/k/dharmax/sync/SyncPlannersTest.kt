package my.k.dharmax.sync

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncPlannersTest {
    private val msk = TimeZone.getTimeZone("Europe/Moscow")
    private val utc = TimeZone.getTimeZone("UTC")
    private fun row(id: Long, begin: Long, title: String? = "T$id", end: Long = begin + 3_600_000, allDay: Boolean = false, loc: String? = null) =
        CalendarRow(id, title, begin, end, allDay, loc)

    // ---- WatchText ----
    @Test fun truncateNeverSplitsCharsAndRespectsBudget() {
        val src = "Звезда по имени Солнце и ещё много слов"
        for (max in 4..40) {
            val t = WatchText.truncateUtf8(src, max)
            assertTrue(WatchText.utf8Size(t) <= max, "max=$max")
            assertTrue(t.endsWith("..."))
        }
        assertEquals("Привет", WatchText.truncateUtf8("Привет", 12))
    }

    @Test fun truncateHandlesSurrogatePairs() {
        val t = WatchText.truncateUtf8("😀😀😀😀😀😀", 14)
        assertTrue(WatchText.utf8Size(t) <= 14)
        assertEquals(t, String(t.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
    }

    @Test fun fitTextShrinksUntilPacketFits() {
        // "упаковщик" удваивает каждую кавычку, как JSON-экранирование
        val build: (String) -> String = { "{" + it.replace("\"", "\\\"") + "}" }
        val json = WatchText.fitText("\"".repeat(400), build)
        assertTrue(WatchText.utf8Size(json) <= WatchText.MAX_PACKET_BYTES)
    }

    @Test fun localSecondsAddsZoneOffset() {
        assertEquals(1_700_000_000L + 3 * 3600, WatchText.localSeconds(1_700_000_000_000L, msk))
    }

    // ---- CalendarPlanner ----
    @Test fun calendarSortedLimitedAndUniqueIds() {
        val rows = (1..40).map { row(it.toLong(), 1_700_000_000_000L + (41 - it) * 86_400_000L) } + row(5, 1_700_000_000_000L + 36 * 86_400_000L)
        val p = CalendarPlanner.plan(rows, utc)
        assertEquals(30, p.size)
        assertEquals(p.map { it.tsLocal }.sorted(), p.map { it.tsLocal })
        assertEquals(30, p.map { it.id }.toSet().size)
    }

    @Test fun timedEventUsesZoneAndShowsRange() {
        val begin = 1_700_000_000_000L
        val e = CalendarPlanner.plan(listOf(row(1, begin, "Встреча", begin + 5_400_000, loc = "Офис")), msk).single()
        assertEquals(1_700_000_000L + 3 * 3600, e.tsLocal)
        assertEquals("01:13–02:43 · Офис", e.text)
    }

    @Test fun allDayKeepsUtcMidnight() {
        val m = 1_700_006_400_000L
        val e = CalendarPlanner.plan(listOf(row(2, m, "Праздник", m + 86_400_000, allDay = true)), msk).single()
        assertEquals(1_700_006_400L, e.tsLocal)
        assertEquals("Весь день", e.text)
    }

    @Test fun blankTitleAndLongFieldsAreHandled() {
        assertEquals("(без названия)", CalendarPlanner.plan(listOf(row(3, 1L, title = "  ")), utc).single().title)
        val e = CalendarPlanner.plan(listOf(row(4, 1L, title = "x".repeat(300), loc = "y".repeat(500))), utc).single()
        assertTrue(WatchText.utf8Size(e.title) <= WatchText.MAX_TITLE && WatchText.utf8Size(e.text) <= WatchText.MAX_TEXT)
    }

    @Test fun diffLogic() {
        val a = CalendarPlanner.plan(listOf(row(1, 1L), row(2, 2L)), utc)
        assertTrue(CalendarPlanner.diff(null, a).changed)
        val delivered = a.associate { it.id to it.hashCode() }
        assertFalse(CalendarPlanner.diff(delivered, a).changed)
        assertTrue(CalendarPlanner.diff(delivered, CalendarPlanner.plan(listOf(row(1, 1L, title = "Новое"), row(2, 2L)), utc)).changed)
        val d = CalendarPlanner.diff(delivered, CalendarPlanner.plan(listOf(row(1, 1L)), utc))
        assertTrue(d.changed)
        assertEquals(listOf("2:2"), d.removedIds)
    }
}
