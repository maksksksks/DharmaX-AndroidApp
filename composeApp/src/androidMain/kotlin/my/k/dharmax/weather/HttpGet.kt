package my.k.dharmax.weather

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Минимальный GET для JSON (чистый java.net): только https, лимит размера, таймауты. */
class HttpGet(
    private val allowCleartext: Boolean = false,     // только для тестов
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxBytes: Int = 512_000,
) {
    @Throws(IOException::class)
    fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val u = URL(url)
        if (u.protocol != "https" && !(allowCleartext && u.protocol == "http")) throw IOException("Только https: $url")
        val conn = u.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "DharmaX/1.0")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw IOException("Ответ больше $maxBytes байт")
                    out.write(buf, 0, n)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }
}
