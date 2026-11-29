package my.k.dharmax.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import java.util.TimeZone

/**
 * Новости (RSS/Atom) -> экран новостей на часах. Опрос раз в 30 мин и только пока часы подключены;
 * условные запросы (304 без тела); на часы уходят только НОВЫЕ новости; после сбоя - повтор через 10 мин.
 */
class NewsSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: suspend (String) -> Boolean,
) {
    private companion object {
        const val TAG = "NewsSync"
        const val INTERVAL_MS = 30 * 60 * 1000L
        const val RETRY_MS = 10 * 60 * 1000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val fetcher = NewsFetcher()
    private var running = false
    private var job: Job? = null

    // Разобранные ленты по ссылкам: нужны, когда сервер ответил 304 (тела нет, а новости остаются в плане)
    private val cache = HashMap<String, List<NewsItem>>()
    @Volatile private var delivered: Set<String>? = null     // id отправленных новостей; null - слать всё заново

    private val tick = Runnable { refresh() }

    fun start() {
        if (running) return
        running = true
        delivered = null
        refreshNow()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        job?.cancel()
        job = null
    }

    /** Обновить сейчас (например, после смены списка лент). */
    fun refreshNow() {
        if (!running) return
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun refresh() {
        if (!running) return
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            val feeds = NewsSettings.feeds(context)
            cache.keys.retainAll(feeds.toSet())
            var failed = false
            for (url in feeds) {
                try {
                    when (val r = fetcher.fetch(url)) {
                        is NewsFetcher.Result.NotModified -> Unit
                        is NewsFetcher.Result.Body -> cache[url] = NewsPlanner.parseFeed(r.bytes.inputStream()).items
                    }
                } catch (e: Exception) {
                    failed = true
                    Log.w(TAG, "Лента недоступна: $url (${e.message})")
                }
            }
            val planned = NewsPlanner.plan(cache.values.flatten(), TimeZone.getDefault())
            val known = delivered
            val fresh = if (known == null) planned else planned.filter { it.id !in known }

            var ok = true
            for (n in fresh) {                                   // от старых к новым
                val json = WatchText.fitText(n.text) {
                    BleProtocol.newsNew(id = n.id, source = n.source, title = n.title, text = it, ts = n.tsLocal, silent = true)
                }
                if (!send(json)) { ok = false; break }
            }
            delivered = if (ok) planned.map { it.id }.toSet() else null
            if (ok && fresh.isNotEmpty()) Log.i(TAG, "Новостей отправлено: ${fresh.size}")
            handler.post { if (running) handler.postDelayed(tick, if (failed || !ok) RETRY_MS else INTERVAL_MS) }
        }
    }
}
