package my.k.dharmax.sync

import java.util.TimeZone

/** Лимиты полей прошивки и текстовые утилиты. Чистый Kotlin - покрыт юнит-тестами. */
object WatchText {
    // Размеры буферов notify_data в прошивке минус NUL
    const val MAX_ID = 63
    const val MAX_APP = 49
    const val MAX_TITLE = 63
    const val MAX_TEXT = 159
    const val MAX_PACKET_BYTES = 500          // прошивка читает до 512

    /** Время в формате часов: UTC-секунды + смещение пояса (так же, как при синхронизации времени). */
    fun localSeconds(utcMs: Long, tz: TimeZone = TimeZone.getDefault()): Long =
        utcMs / 1000L + tz.getOffset(utcMs) / 1000L

    fun utf8Size(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            n += utf8Size(cp)
            i += Character.charCount(cp)
        }
        return n
    }

    private fun utf8Size(cp: Int) = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }

    /** Обрезает до [maxBytes] байт UTF-8, не разрывая символ; при обрезке дописывает "..." (шрифт часов не имеет "…"). */
    fun truncateUtf8(s: String, maxBytes: Int): String {
        if (utf8Size(s) <= maxBytes) return s
        val budget = maxBytes - 3
        if (budget <= 0) return "...".take(maxBytes)
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = utf8Size(cp)
            if (used + n > budget) break
            sb.appendCodePoint(cp)
            used += n
            i += Character.charCount(cp)
        }
        return sb.append("...").toString()
    }

    /**
     * Строит пакет [build] из текста, сокращая текст, пока пакет (после JSON-экранирования, которое
     * удлиняет строку) не уложится в [MAX_PACKET_BYTES].
     */
    fun fitText(text: String, build: (String) -> String): String {
        var budget = MAX_TEXT
        while (true) {
            val json = build(truncateUtf8(text, budget))
            if (utf8Size(json) <= MAX_PACKET_BYTES || budget <= 8) return json
            budget = budget * 3 / 4
        }
    }
}
