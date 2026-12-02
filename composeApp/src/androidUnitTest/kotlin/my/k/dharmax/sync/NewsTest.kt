package my.k.dharmax.sync

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class NewsTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private val rss = """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>Тест Новости</title>
<item><title>Первая &amp; главная</title><link>https://x/1</link><guid>g1</guid>
<pubDate>Tue, 14 Nov 2023 22:13:20 +0000</pubDate>
<description><![CDATA[<p>Описание <b>с тегами</b>&nbsp;и &laquo;кавычками&raquo;</p>]]></description></item>
<item><title>Вторая</title><link>https://x/2</link><pubDate>Wed, 15 Nov 2023 10:00:00 GMT</pubDate><description>Кратко</description></item>
<item><title></title><guid>empty</guid></item>
</channel></rss>"""

    private val atom = """<?xml version="1.0"?>
<feed xmlns="http://www.w3.org/2005/Atom"><title>Atom лента</title>
<entry><title>Запись</title><id>urn:1</id><link rel="alternate" href="https://a/1"/><updated>2023-11-15T01:13:20+03:00</updated><summary>Текст</summary></entry>
</feed>"""

    @Test fun parsesRss() {
        val f = NewsPlanner.parseFeed(rss.byteInputStream(), nowMs = 5)
        assertEquals("Тест Новости", f.title)
        assertEquals(2, f.items.size)                      // пустой заголовок отброшен
        assertEquals("Первая & главная", f.items[0].title)
        assertEquals("g1", f.items[0].guid)
        assertEquals("https://x/2", f.items[1].guid)       // нет guid -> ссылка
        assertEquals("Тест Новости", f.items[0].source)
        assertEquals(1_700_000_000_000L, f.items[0].tsMs)
    }

    @Test fun parsesAtomWithZoneAndLinkHref() {
        val f = NewsPlanner.parseFeed(atom.byteInputStream())
        assertEquals("Atom лента", f.title)
        assertEquals(1, f.items.size)
        assertEquals("urn:1", f.items[0].guid)
        assertEquals(1_700_000_000_000L, f.items[0].tsMs)
    }

    @Test fun dates() {
        assertEquals(1_700_000_000_000L, NewsPlanner.parseDate("Wed, 15 Nov 2023 01:13:20 +0300"))   // 22:13:20 UTC
        assertEquals(1_700_000_000_000L, NewsPlanner.parseDate("2023-11-14T22:13:20Z"))
        assertEquals(1_700_000_000_000L, NewsPlanner.parseDate("2023-11-14T22:13:20.456+00:00"))
        assertEquals(null, NewsPlanner.parseDate("вчера"))
        assertEquals(null, NewsPlanner.parseDate(""))
    }

    @Test fun cleansHtml() {
        assertEquals("Описание с тегами и «кавычками»", NewsPlanner.cleanText("<p>Описание <b>с тегами</b>&nbsp;и &laquo;кавычками&raquo;</p>"))
        assertEquals("a & b < c", NewsPlanner.cleanText("a &amp; b &lt; c"))
        assertEquals("A", NewsPlanner.cleanText("&#65;"))
        assertEquals("A", NewsPlanner.cleanText("&#x41;"))
    }

    @Test fun planKeepsNewestAscendingAndDedupes() {
        val items = (1..20).map { NewsItem("g$it", "T$it", "S$it", it * 1000L, "src") } + NewsItem("g20", "T20", "", 20_000L, "src")
        val p = NewsPlanner.plan(items, utc, nowMs = 30_000L)
        assertEquals(NewsPlanner.MAX_NEWS, p.size)
        assertEquals(p.map { it.tsLocal }.sorted(), p.map { it.tsLocal })
        assertEquals(20L, p.last().tsLocal)
        assertEquals(p.size, p.map { it.id }.toSet().size)
    }

    @Test fun longHeadlineMovesIntoTextShortStaysInTitle() {
        val short = NewsItem("a", "Коротко", "Описание", 1000, "S")
        val long = NewsItem("b", "Очень длинный заголовок новости, который точно не влезет в шестьдесят три байта", "Описание", 2000, "S")
        val p = NewsPlanner.plan(listOf(short, long), utc, nowMs = 3000L)
        assertEquals("Коротко", p[0].title); assertEquals("Описание", p[0].text)
        assertEquals("", p[1].title); assertTrue(p[1].text.startsWith("Очень длинный заголовок новости"))
    }

    @Test fun idIsShortAndSameForSameHeadlineFromDifferentFeeds() {
        val a = NewsItem("https://feed1/x?id=1", "В Москве  открыли «новую» станцию!", "", 0, "A")
        val b = NewsItem("urn:other-guid", "в москве открыли новую станцию", "", 5, "B")
        assertTrue(a.id.length <= 9)
        assertEquals(a.id, b.id)                                  // одна новость из двух лент = один id
        assertTrue(a.id != a.copy(title = "Совсем другая новость").id)
    }

    @Test fun oldNewsAreDropped() {
        val day = NewsPlanner.MAX_AGE_MS
        val now = 10 * day
        val p = NewsPlanner.plan(listOf(NewsItem("a", "Старая", "", now - day - 1, "S"), NewsItem("b", "Свежая", "", now - 1000, "S")), utc, nowMs = now)
        assertEquals(listOf("Свежая"), p.map { it.title })
    }

    @Test fun fetcherConditionalGetSizeCapAndHttpsOnly() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var hits = 0
        server.createContext("/feed") { ex ->
            hits++
            if (ex.requestHeaders.getFirst("If-None-Match") == "\"v1\"") {
                ex.sendResponseHeaders(304, -1)
            } else {
                val body = rss.toByteArray()
                ex.responseHeaders.add("ETag", "\"v1\"")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        server.createContext("/big") { ex ->
            val body = ByteArray(5000)
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }; ex.close()
        }
        server.createContext("/err") { ex -> ex.sendResponseHeaders(500, -1); ex.close() }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val f = NewsFetcher(allowCleartext = true, maxBytes = 4000)
            val first = f.fetch("$base/feed")
            assertTrue(first is NewsFetcher.Result.Body)
            assertEquals(2, NewsPlanner.parseFeed((first as NewsFetcher.Result.Body).bytes.inputStream()).items.size)
            assertTrue(f.fetch("$base/feed") is NewsFetcher.Result.NotModified, "второй запрос - 304 без тела")
            assertEquals(2, hits)
            assertFailsWith<IOException> { f.fetch("$base/big") }
            assertFailsWith<IOException> { f.fetch("$base/err") }
            assertFailsWith<IOException> { NewsFetcher().fetch("$base/feed") }       // по умолчанию http запрещён
        } finally {
            server.stop(0)
        }
    }

    @Test fun settingsKeepOnlyHttpsDedupedAndLimited() {
        val text = "http://insecure.example/rss\nhttps://a.example/rss \n\nhttps://a.example/rss\nмусор\n" +
            (1..8).joinToString("\n") { "https://f$it.example/rss" }
        val feeds = NewsSettings.parse(text)
        assertEquals("https://a.example/rss", feeds.first())
        assertEquals(NewsSettings.MAX_FEEDS, feeds.size)
        assertFalse(feeds.any { it.startsWith("http://") })
    }
}
