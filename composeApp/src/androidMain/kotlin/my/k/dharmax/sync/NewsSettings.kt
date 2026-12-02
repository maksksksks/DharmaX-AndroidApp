package my.k.dharmax.sync

import android.content.Context

/** Список RSS/Atom-лент (по одной https-ссылке в строке) в SharedPreferences. */
object NewsSettings {
    private const val PREFS = "news"
    private const val KEY_FEEDS = "feeds"
    const val MAX_FEEDS = 5

    /** Лента по умолчанию (нейтральный пример); меняется на экране управления. */
    const val DEFAULT_FEEDS = "https://feeds.bbci.co.uk/russian/rss.xml"

    fun feedsText(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FEEDS, DEFAULT_FEEDS) ?: DEFAULT_FEEDS

    fun setFeedsText(context: Context, text: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FEEDS, text).apply()
    }

    fun feeds(context: Context): List<String> = parse(feedsText(context))

    // ---- Что уже отправлено на часы: хранится НА ДИСКЕ, переживает переподключение и перезапуск ----
    private const val KEY_DELIVERED = "delivered"

    /** null - ни разу не сохраняли (первый запуск). */
    fun loadDelivered(context: Context): List<String>? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DELIVERED, null)?.lines()?.filter { it.isNotEmpty() }

    fun saveDelivered(context: Context, ids: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DELIVERED, ids.joinToString("\n")).apply()
    }

    fun clearDelivered(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_DELIVERED).apply()
    }

    /** Только https, без повторов, не больше [MAX_FEEDS] (каждая лента - отдельный запрос). */
    fun parse(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.startsWith("https://") && it.length > 12 }.distinct().take(MAX_FEEDS)
}
