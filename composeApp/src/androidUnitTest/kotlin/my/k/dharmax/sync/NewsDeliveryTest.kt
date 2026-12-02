package my.k.dharmax.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewsDeliveryTest {
    private fun n(i: Int) = PlannedNews("id$i", "S", "T$i", "", i.toLong())
    private val planned = (1..12).map { n(it) }              // от старых к новым

    @Test fun firstRunSendsOnlyNewestFiveAndSkipsRest() {
        val d = NewsDelivery.decide(planned, null)
        assertEquals((8..12).map { "id$it" }, d.toSend.map { it.id })
        assertEquals(7, d.skipped.size)
    }

    @Test fun nothingNewMeansNothingSent_noRepeatsAfterReconnect() {
        val delivered = planned.map { it.id }
        val d = NewsDelivery.decide(planned, delivered)
        assertTrue(d.toSend.isEmpty() && d.skipped.isEmpty())
    }

    @Test fun onlyUndeliveredAreSentAndCappedPerCycle() {
        val delivered = (1..3).map { "id$it" }
        val d = NewsDelivery.decide(planned, delivered)
        assertEquals(NewsDelivery.MAX_PER_CYCLE, d.toSend.size)
        assertEquals("id12", d.toSend.last().id)                // самая свежая точно уходит
        assertEquals(4, d.skipped.size)                         // 9 непоказанных - 5 отправленных
    }

    @Test fun rememberKeepsLastAndNoDuplicates() {
        val r = NewsDelivery.remember((1..299).map { "x$it" }, listOf("x299", "x300", "x301", "x300"))
        assertEquals(NewsDelivery.MAX_REMEMBERED, r.size)
        assertEquals("x301", r.last())
        assertEquals(r.size, r.toSet().size)
    }
}
