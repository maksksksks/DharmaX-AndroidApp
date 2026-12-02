package my.k.dharmax.sync

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory

data class NewsItem(val guid: String, val title: String, val summary: String, val tsMs: Long, val source: String) {
    /**
     * Короткий стабильный id (поле id на часах - 63 байта). Считается по ЗАГОЛОВКУ, а не по guid: одну и ту же
     * новость разные ленты публикуют с разными guid, и раньше она приходила на часы несколько раз.
     */
    val id: String get() = "n" + Integer.toHexString(NewsPlanner.normalizeTitle(title).hashCode())
}

data class ParsedFeed(val title: String, val items: List<NewsItem>)

/** Новость, готовая к отправке (поля уже уложены в лимиты прошивки). */
data class PlannedNews(val id: String, val source: String, val title: String, val text: String, val tsLocal: Long)

/** Разбор RSS 2.0 / Atom потоковым SAX (без дерева в памяти) и подготовка новостей. Без Android API. */
object NewsPlanner {
    const val MAX_NEWS = 15
    const val MAX_AGE_MS = 24 * 60 * 60 * 1000L       // старше суток - не новость

    /** Заголовок без регистра, знаков препинания и разметки: "Foo!  bar" и "foo bar" - одна новость. */
    fun normalizeTitle(title: String): String =
        cleanText(title).lowercase().filter { it.isLetterOrDigit() }

    fun parseFeed(input: InputStream, nowMs: Long = System.currentTimeMillis()): ParsedFeed {
        val h = FeedHandler(nowMs)
        SAXParserFactory.newInstance().apply { isNamespaceAware = false }.newSAXParser().parse(InputSource(input), h)
        return ParsedFeed(h.channelTitle, h.items.map { it.copy(source = h.channelTitle) })
    }

    private class FeedHandler(private val nowMs: Long) : DefaultHandler() {
        var channelTitle = ""
        val items = ArrayList<NewsItem>()
        private val buf = StringBuilder()
        private var inItem = false
        private var title = ""; private var summary = ""; private var date = ""; private var guid = ""; private var link = ""

        override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
            val name = qName.lowercase()
            if (name == "item" || name == "entry") { inItem = true; title = ""; summary = ""; date = ""; guid = ""; link = "" }
            if (inItem && name == "link") {                       // Atom: ссылка в атрибуте href
                val href = attrs.getValue("href"); val rel = attrs.getValue("rel")
                if (href != null && (rel == null || rel == "alternate") && link.isEmpty()) link = href
            }
            buf.setLength(0)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (buf.length < 64 * 1024) buf.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            val name = qName.lowercase()
            val text = buf.toString().trim()
            if (inItem) {
                when (name) {
                    "title" -> title = text
                    "description", "summary" -> if (summary.isEmpty()) summary = text
                    "pubdate", "published", "updated", "dc:date" -> if (date.isEmpty()) date = text
                    "guid", "id" -> guid = text
                    "link" -> if (link.isEmpty()) link = text
                    "item", "entry" -> {
                        inItem = false
                        val key = guid.ifEmpty { link.ifEmpty { title } }
                        if (key.isNotEmpty() && title.isNotEmpty()) items += NewsItem(key, title, summary, parseDate(date) ?: nowMs, "")
                    }
                }
            } else if (name == "title" && channelTitle.isEmpty()) channelTitle = text
            buf.setLength(0)
        }
    }

    private val RFC822 = arrayOf(
        "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z",
    )

    /** RFC-822 (RSS) и ISO-8601 (Atom); null - не распознано. */
    fun parseDate(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.length >= 10 && s[0].isDigit() && s[4] == '-') {
            var t = s.replace(Regex("\\.\\d+"), "")       // шаблон "X" есть только с API 24, поэтому приводим к виду +0300
            t = if (t.endsWith("Z") || t.endsWith("z")) t.dropLast(1) + "+0000" else t.replace(Regex("([+-]\\d\\d):(\\d\\d)$"), "$1$2")
            if (t.length == 10) t += "T00:00:00+0000"
            return runCatching { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).parse(t)?.time }.getOrNull()
        }
        for (p in RFC822) runCatching { SimpleDateFormat(p, Locale.US).parse(s) }.getOrNull()?.let { return it.time }
        return null
    }

    private val TAGS = Regex("<[^>]*>")
    private val SPACES = Regex("\\s+")
    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);")

    /** Убирает HTML-разметку и сущности из описания, схлопывает пробелы. */
    fun cleanText(html: String): String {
        val decoded = ENTITY.replace(TAGS.replace(html, " ")) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: " "
                e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: " "
                else -> when (e) {
                    "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                    "laquo" -> "«"; "raquo" -> "»"; "mdash" -> "—"; "ndash" -> "–"; else -> " "
                }
            }
        }
        return SPACES.replace(decoded, " ").trim()
    }

    /**
     * Свежие [max] новостей ОТ СТАРЫХ К НОВЫМ (самая свежая оказывается внизу ленты на часах).
     * Заголовок прошивки - 63 байта (~31 русская буква): если не влезает, он целиком уходит в текст
     * (159 байт), а заголовок остаётся пустым - так читается вся новость, а не обрубок.
     */
    fun plan(items: List<NewsItem>, tz: TimeZone, max: Int = MAX_NEWS, nowMs: Long = System.currentTimeMillis()): List<PlannedNews> =
        items.filter { it.tsMs >= nowMs - MAX_AGE_MS }.distinctBy { it.id }.sortedByDescending { it.tsMs }.take(max).sortedBy { it.tsMs }.map { n ->
            val headline = cleanText(n.title)
            val summary = cleanText(n.summary)
            val fits = WatchText.utf8Size(headline) <= WatchText.MAX_TITLE
            PlannedNews(
                id = n.id,
                source = WatchText.truncateUtf8(n.source, WatchText.MAX_APP),
                title = if (fits) headline else "",
                text = WatchText.truncateUtf8(if (fits) summary else headline, WatchText.MAX_TEXT),
                tsLocal = WatchText.localSeconds(n.tsMs, tz),
            )
        }
}
