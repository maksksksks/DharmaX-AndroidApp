package my.k.dharmax.weather

/** Последние выбранные локации (свежие первыми), без повторов, не больше [MAX]. Чистая логика. */
object LocationHistory {
    const val MAX = 5

    fun push(history: List<GeoPlace>, place: GeoPlace): List<GeoPlace> =
        (listOf(place) + history.filter { it.key != place.key }).take(MAX)
}
