package my.k.dharmax.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Скачивание ленты (чистый java.net). Условный GET (ETag / Last-Modified): неизменившаяся лента
 * отвечает 304 без тела, ничего не разбирается. Размер ответа ограничен, http запрещён.
 */
class NewsFetcher(
    private val allowCleartext: Boolean = false,      // только для тестов
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxBytes: Int = 1_000_000,
) {
    sealed class Result {
        object NotModified : Result()
        class Body(val bytes: ByteArray) : Result()
    }

    private data class Validators(val etag: String?, val lastModified: String?)
    private val validators = HashMap<String, Validators>()

    @Throws(IOException::class)
    fun fetch(url: String): Result {
        val u = URL(url)
        if (u.protocol != "https" && !(allowCleartext && u.protocol == "http")) throw IOException("Разрешены только https-ленты: $url")
        val conn = u.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
            conn.setRequestProperty("User-Agent", "DharmaX/1.0")
            validators[url]?.let { v ->
                v.etag?.let { conn.setRequestProperty("If-None-Match", it) }
                v.lastModified?.let { conn.setRequestProperty("If-Modified-Since", it) }
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) return Result.NotModified
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code для $url")

            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw IOException("Лента больше $maxBytes байт: $url")
                    out.write(buf, 0, n)
                }
            }
            validators[url] = Validators(conn.getHeaderField("ETag"), conn.getHeaderField("Last-Modified"))
            return Result.Body(out.toByteArray())
        } finally {
            conn.disconnect()
        }
    }
}
