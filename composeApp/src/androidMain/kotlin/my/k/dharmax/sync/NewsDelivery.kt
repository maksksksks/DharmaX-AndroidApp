package my.k.dharmax.sync

/**
 * Решает, какие новости отправить на часы. Чистая логика.
 * Защита от потока: на часы за один цикл уходит не больше [MAX_PER_CYCLE] новых новостей
 * (самые свежие), при первом запуске - не больше [FIRST_RUN_LIMIT]; остальные помечаются "доставленными" без отправки.
 */
object NewsDelivery {
    const val MAX_PER_CYCLE = 5
    const val FIRST_RUN_LIMIT = 5
    const val MAX_REMEMBERED = 300

    data class Decision(val toSend: List<PlannedNews>, val skipped: List<String>)

    /** [planned] - от старых к новым; [delivered] - null на первом запуске. */
    fun decide(planned: List<PlannedNews>, delivered: List<String>?): Decision {
        val limit = if (delivered == null) FIRST_RUN_LIMIT else MAX_PER_CYCLE
        val fresh = if (delivered == null) planned else planned.filter { it.id !in delivered.toSet() }
        val send = fresh.takeLast(limit)
        return Decision(send, (fresh - send.toSet()).map { it.id })
    }

    /** Добавляет id (без повторов), хранит последние [MAX_REMEMBERED]. */
    fun remember(delivered: List<String>?, add: List<String>): List<String> =
        ((delivered ?: emptyList()) + add).distinct().takeLast(MAX_REMEMBERED)
}
