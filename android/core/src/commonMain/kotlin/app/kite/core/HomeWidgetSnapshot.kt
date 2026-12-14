package app.kite.core

/**
 * G14 Home Screen widget deep links (`kite://widget/...`). These ride the app's
 * existing URL opening path — no App Group entitlement is needed for quick-launch
 * links, and none is claimed: cross-process LIVE snapshot sync would require an
 * Apple Developer App Group entitlement this build does not have (see
 * [WidgetRefreshPolicy.appGroupGapExplanation]).
 */
object WidgetDeepLinks {
    const val SCHEME = "kite"
    const val HOST = "widget"

    sealed class Target {
        data object Home : Target()
        data object Work : Target()
        data object Car : Target()
        data object Favorites : Target()
        data object Departures : Target()
        data class Saved(val id: String) : Target()
        data class Stop(val provider: String, val id: String) : Target()
    }

    fun home(): String = "kite://widget/home"
    fun work(): String = "kite://widget/work"
    fun car(): String = "kite://widget/car"
    fun favorites(): String = "kite://widget/favorites"
    fun departures(): String = "kite://widget/departures"
    fun saved(id: String): String = "kite://widget/saved/${encodeSegment(id)}"
    fun stop(provider: String, id: String): String =
        "kite://widget/stop/${encodeSegment(provider)}/${encodeSegment(id)}"

    fun encode(target: Target): String = when (target) {
        Target.Home -> home()
        Target.Work -> work()
        Target.Car -> car()
        Target.Favorites -> favorites()
        Target.Departures -> departures()
        is Target.Saved -> saved(target.id)
        is Target.Stop -> stop(target.provider, target.id)
    }

    fun parse(url: String): Target? {
        val link = Link(url)
        if (link.scheme?.lowercase() != SCHEME) return null
        if (link.host?.lowercase() != HOST) return null
        // Decode per segment from the RAW path: Link.path is pre-decoded, which would
        // turn an encoded %2F inside an id back into a segment boundary.
        val segments = link.rawPath.split('/').filter { it.isNotEmpty() }.map { Link.pct(it) }
        return when (segments.firstOrNull()?.lowercase()) {
            "home" -> Target.Home
            "work" -> Target.Work
            "car" -> Target.Car
            "favorites" -> Target.Favorites
            "departures" -> Target.Departures
            "saved" -> segments.getOrNull(1)?.let { Target.Saved(it) }
            "stop" -> {
                val provider = segments.getOrNull(1) ?: return null
                val id = segments.drop(2).joinToString("/").takeIf { it.isNotEmpty() } ?: return null
                Target.Stop(provider, id)
            }
            else -> null
        }
    }

    fun isWidgetLink(url: String): Boolean = parse(url) != null

    private fun encodeSegment(value: String): String {
        val out = StringBuilder()
        for (c in value) {
            when (c) {
                '%', '/', '?', '#', ' ', '+' -> out.append("%").append(c.code.toString(16).uppercase().padStart(2, '0'))
                else -> out.append(c)
            }
        }
        return out.toString()
    }
}

/** G14: in private mode, home/work/favorite identity never reaches the Home Screen. */
object WidgetPrivacyPolicy {

    fun sanitized(value: String?, privateMode: Boolean, redacted: String): String =
        if (privateMode) redacted else value.orEmpty()

    fun homeLabel(name: String?, privateMode: Boolean, czech: Boolean): String =
        sanitized(name, privateMode, if (czech) "Domov" else "Home")

    fun workLabel(name: String?, privateMode: Boolean, czech: Boolean): String =
        sanitized(name, privateMode, if (czech) "Práce" else "Work")

    fun favoriteLabel(name: String?, privateMode: Boolean, czech: Boolean): String =
        sanitized(name, privateMode, if (czech) "Oblíbené místo" else "Favorite place")
}

/** G14 timeline discipline + the honest App Group capability gap. */
object WidgetRefreshPolicy {
    /** WidgetKit's practical floor: never ask for timelines more often than 15 minutes. */
    const val MIN_REFRESH_SECONDS = 900

    fun effectiveIntervalSeconds(requestedSeconds: Int): Int =
        maxOf(requestedSeconds, MIN_REFRESH_SECONDS)

    fun nextRefreshAtMillis(nowMillis: Long, requestedSeconds: Int): Long =
        nowMillis + effectiveIntervalSeconds(requestedSeconds) * 1000L

    /**
     * The exact external gap: live cross-process snapshot sync needs a real App
     * Group entitlement (this device-only IPA has no App Group provisioning), so
     * widgets are quick-launch deep links with honest static content for now.
     */
    fun appGroupGapExplanation(czech: Boolean): String =
        if (czech) {
            "Živá synchronizace widgetů potřebuje oprávnění App Group, které tento build nemá. " +
                "Odkazy pro rychlé spuštění fungují okamžitě."
        } else {
            "Live widget sync needs an App Group entitlement, which this build doesn't have. " +
                "Quick-launch deep links work right away."
        }
}
