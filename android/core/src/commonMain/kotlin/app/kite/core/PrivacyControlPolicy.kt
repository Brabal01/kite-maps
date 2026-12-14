package app.kite.core

/** H5: every destructive privacy clear action, with explicit consequences. */
enum class PrivacyClearAction(val key: String) {
    TRIP_HISTORY("trip_history"),
    RECENTS("recents"),
    SAVED_PLACES_AND_COLLECTIONS("saved_places_and_collections"),
    MAP_AND_OFFLINE_CACHE("map_and_offline_cache"),
}

/** Pure snapshot of what each clear action would remove. */
data class PrivacyDataState(
    val tripHistory: List<String> = emptyList(),
    val recents: List<String> = emptyList(),
    val recentPlaces: List<String> = emptyList(),
    val saved: List<String> = emptyList(),
    val collections: List<String> = emptyList(),
    val home: String? = null,
    val work: String? = null,
    val offlineRegions: List<String> = emptyList(),
    val offlineBytes: Long = 0L,
    val mapCacheEntries: Int = 0,
    val mapCacheBytes: Long = 0L,
)

object PrivacyControlPolicy {
    fun title(action: PrivacyClearAction, czech: Boolean): String = when (action) {
        PrivacyClearAction.TRIP_HISTORY -> if (czech) "Smazat historii cest" else "Clear trip history"
        PrivacyClearAction.RECENTS -> if (czech) "Smazat nedávná hledání a místa" else "Clear recent searches & places"
        PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS ->
            if (czech) "Smazat uložená místa a sbírky" else "Clear saved places & collections"
        PrivacyClearAction.MAP_AND_OFFLINE_CACHE ->
            if (czech) "Smazat mapovou a offline cache" else "Clear map & offline cache"
    }

    fun summary(action: PrivacyClearAction, state: PrivacyDataState, czech: Boolean): String = when (action) {
        PrivacyClearAction.TRIP_HISTORY -> if (czech) {
            "${state.tripHistory.size} zaznamenaných cest"
        } else {
            "${state.tripHistory.size} recorded trips"
        }
        PrivacyClearAction.RECENTS -> if (czech) {
            "${state.recents.size} hledání · ${state.recentPlaces.size} míst"
        } else {
            "${state.recents.size} searches · ${state.recentPlaces.size} places"
        }
        PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS -> if (czech) {
            "${state.saved.size} uložených míst · ${state.collections.size} sbírek"
        } else {
            "${state.saved.size} saved places · ${state.collections.size} collections"
        }
        PrivacyClearAction.MAP_AND_OFFLINE_CACHE -> {
            val cache = formatBytes(state.mapCacheBytes)
            if (czech) {
                "$cache mapové cache (${state.mapCacheEntries} záznamů) · ${state.offlineRegions.size} offline oblastí (${formatBytes(state.offlineBytes)})"
            } else {
                "$cache map cache (${state.mapCacheEntries} records) · ${state.offlineRegions.size} offline regions (${formatBytes(state.offlineBytes)})"
            }
        }
    }

    /** What IS removed and what IS preserved, in both languages. */
    fun consequence(action: PrivacyClearAction, czech: Boolean): String = when (action) {
        PrivacyClearAction.TRIP_HISTORY -> if (czech) {
            "Odstraní všechny zaznamenané cesty a statistiky. Uložená místa, Domov/Práce, nedávná hledání, sbírky, nastavení a mapová cache zůstanou zachovány."
        } else {
            "Removes every recorded trip and its statistics. Saved places, Home/Work, recent searches, collections, settings and map cache are preserved."
        }
        PrivacyClearAction.RECENTS -> if (czech) {
            "Odstraní nedávná hledání a nedávná místa. Uložená místa, sbírky, Domov/Práce, historie cest a mapová cache zůstanou zachovány."
        } else {
            "Removes recent searches and recent places. Saved places, collections, Home/Work, trip history and map cache are preserved."
        }
        PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS -> if (czech) {
            "Odstraní uložená místa a všechny sbírky. Domov a Práce zůstanou zachovány, pokud je výslovně neoznačíte; historie cest, nedávná hledání a mapová cache zůstanou zachovány."
        } else {
            "Removes saved places and all collections. Home and Work are preserved unless explicitly selected; trip history, recent searches and map cache are preserved."
        }
        PrivacyClearAction.MAP_AND_OFFLINE_CACHE -> if (czech) {
            "Odstraní stažené offline oblasti a uložené rychlostní limity, radary a signály. Uložená místa, sbírky, Domov/Práce, nedávná hledání a historie cest zůstanou zachovány."
        } else {
            "Removes downloaded offline regions and cached speed limits, cameras and signals. Saved places, collections, Home/Work, recent searches and trip history are preserved."
        }
    }

    /** Applies one action to the pure state; unrelated data is never touched. */
    fun clear(
        state: PrivacyDataState,
        action: PrivacyClearAction,
        clearHomeWork: Boolean = false,
    ): PrivacyDataState = when (action) {
        PrivacyClearAction.TRIP_HISTORY -> state.copy(tripHistory = emptyList())
        PrivacyClearAction.RECENTS -> state.copy(recents = emptyList(), recentPlaces = emptyList())
        PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS -> state.copy(
            saved = emptyList(),
            collections = emptyList(),
            home = if (clearHomeWork) null else state.home,
            work = if (clearHomeWork) null else state.work,
        )
        PrivacyClearAction.MAP_AND_OFFLINE_CACHE -> state.copy(
            offlineRegions = emptyList(),
            offlineBytes = 0L,
            mapCacheEntries = 0,
            mapCacheBytes = 0L,
        )
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> "${(bytes / (1024.0 * 1024.0) * 10).toLong() / 10.0} MB"
    }
}
