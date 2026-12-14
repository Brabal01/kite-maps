package app.kite.core

/** I3 hard memory/cache ceilings shared by the long-trip stress tests and production caches. */
object CacheLimits {
    const val MAX_WAYS = 4_000
    const val MAX_CAMERAS = 2_000
    const val MAX_SIGNALS = 4_000
    const val MAX_CACHED_ROUTES = 12

    /** Deterministic oldest-eviction for insertion-ordered maps. */
    fun <K, V> trimOldest(map: LinkedHashMap<K, V>, max: Int): Int {
        var removed = 0
        while (map.size > max) {
            val key = map.keys.firstOrNull() ?: break
            map.remove(key)
            removed++
        }
        return removed
    }
}
