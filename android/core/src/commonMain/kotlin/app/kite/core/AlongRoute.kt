package app.kite.core

/**
 * D8: search-along-route categories. Every category carries the real search query the UI
 * sends; localized labels live in the shared UI layer (NavText), never here.
 */
enum class AlongRouteCategory(val query: String) {
    FUEL("fuel station"),
    CHARGING("ev charging station"),
    FOOD("restaurants"),
    COFFEE("coffee"),
    GROCERIES("grocery store"),
    PARKING("parking"),
    TOILETS("public toilets"),
    REST_STOP("motorway rest area"),
    PHARMACY("pharmacy"),
}

/**
 * Extra travel caused by stopping at one candidate. [routed] is true only when a real
 * routing answer produced [extraSeconds]; a straight-line fallback carries distance only
 * (`extraSeconds == null`) and must be presented as a hint, never as routed detour time.
 */
data class DetourEstimate(
    val extraSeconds: Double?,
    val extraMeters: Double,
    val routed: Boolean,
)

/**
 * D8 detour math + preview-before-insert state machine (pure core).
 *
 * Routed estimates come from a routing engine answering the same question for every
 * candidate (OSRM duration table for driving, `Directions.routes` for walk/bike).
 * When routing is unavailable the honest fallback is a straight-line off-and-back
 * distance hint with no seconds — the UI labels it as an estimate. Confirming a
 * preview is the only path that returns a place to insert; cancelling clears all
 * preview state and the accepted route/voice were never touched.
 */
object AlongRouteDetour {
    /** A routed extra time from one engine answer; null when the answer is unusable. */
    fun routed(extraSeconds: Double, extraMeters: Double): DetourEstimate? {
        if (!extraSeconds.isFinite() || !extraMeters.isFinite()) return null
        return DetourEstimate(extraSeconds.coerceAtLeast(0.0), extraMeters.coerceAtLeast(0.0), routed = true)
    }

    /** From direct/via durations of one routed comparison (via may be shorter in traffic). */
    fun fromDurations(
        directSeconds: Double?,
        viaSeconds: Double?,
        viaMeters: Double?,
        straightOffsetMeters: Double,
    ): DetourEstimate {
        if (directSeconds != null && viaSeconds != null &&
            directSeconds.isFinite() && viaSeconds.isFinite() && directSeconds > 0.0
        ) {
            val extraMeters = viaMeters?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
                ?: straightLineHint(straightOffsetMeters).extraMeters
            return DetourEstimate((viaSeconds - directSeconds).coerceAtLeast(0.0), extraMeters, routed = true)
        }
        return straightLineHint(straightOffsetMeters)
    }

    /** Honest fallback: off the route and back, straight-line, no invented seconds. */
    fun straightLineHint(offsetMeters: Double): DetourEstimate =
        DetourEstimate(null, 2.0 * offsetMeters.coerceIn(0.0, 10_000.0), routed = false)

    /** Routed wins; otherwise the straight-line hint — never a routed claim without routing. */
    fun estimate(routedEstimate: DetourEstimate?, straightOffsetMeters: Double): DetourEstimate =
        routedEstimate?.takeIf { it.routed && it.extraSeconds != null }
            ?: straightLineHint(straightOffsetMeters)
}

/**
 * Preview-before-insert state for one along-route candidate. Selecting only previews;
 * [confirm] is the single path that hands the place to the navigator, and [cancel]
 * (Back/Close) discards everything. Nothing here touches the accepted route.
 */
class AlongRoutePreview {
    var place: Place? = null
        private set
    var detour: DetourEstimate? = null
        private set
    var aheadMeters: Double = 0.0
        private set

    val previewing: Boolean get() = place != null

    /** Preview [place] with its detour estimate. False for a place with no real position. */
    fun select(place: Place, detour: DetourEstimate, aheadMeters: Double): Boolean {
        if (!place.location.lat.isFinite() || !place.location.lng.isFinite() ||
            !detour.extraMeters.isFinite() || detour.extraMeters < 0.0
        ) {
            return false
        }
        this.place = place
        this.detour = detour
        this.aheadMeters = aheadMeters.coerceAtLeast(0.0)
        return true
    }

    fun cancel() {
        place = null
        detour = null
        aheadMeters = 0.0
    }

    /** The only insert path: returns the previewed place (and clears the preview). */
    fun confirm(): Place? {
        val p = place
        cancel()
        return p
    }
}
