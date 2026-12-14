package app.kite

import app.kite.core.*
import app.kite.ui.Banner
import kotlin.math.abs

/** What the lock screen shows during a drive: the next turn and when you'll arrive. */
data class TurnState(
    /** Android's notification title and text. */
    val title: String,
    val text: String,
    /** The iPhone lock screen's: an SF Symbol name ("arrow.turn.up.left"), "300 yds", "Turn left"... */
    val symbol: String,
    val distance: String,
    val instruction: String,
    val road: String?,
    val arrival: String,
    val arrived: Boolean,
    /** The next turn's kind, for the arrow on Android's bigger notification. */
    val type: ManeuverType = ManeuverType.STRAIGHT,
    /** G1: Dynamic Island compact form of [distance]; defaults keep Android compiling untouched. */
    val compactDistance: String = "",
    /** G1: localized "Arrive 14:22" / "Příjezd 14:22" (never hardcoded English in the widget). */
    val etaLabel: String = "",
    val arrivedShort: String = "",
    val rerouting: Boolean = false,
    /** Adopted-route revision: any change pushes immediately (see LiveActivityPolicy). */
    val routeRevision: Long = 0L,
)

/**
 * A drive keeps going with the screen off and shows the next turn on the lock screen: Android's
 * "Driving with Kite" notification, the iPhone's Live Activity. Both are filled from the same [TurnState].
 */
expect object DriveSession {
    fun start(destination: String)
    fun show(state: TurnState)
    fun stop()
}

object TurnStates {
    fun of(n: Navigator): TurnState {
        val p = n.progress
        val m = n.nextManeuver
        val left = p?.remainingSeconds ?: n.route.durationSeconds
        val reroutingNow = n.rerouting && !n.arrived
        val title: String
        val text: String
        if (n.arrived) {
            title = "You have arrived"; text = n.destination.name
        } else if (reroutingNow) {
            // G1 review: stale turn guidance clears while rerouting (Android text too).
            title = LiveActivityPolicy.reroutingLabel(AppSettings.appLanguage == AppLanguage.CS)
            text = n.destination.name
        } else {
            title = if (m == null || p == null) "To ${n.destination.name}" else "${Fmt.distance(p.distanceToNext)} · ${SpokenText.forScreen(m.instruction)}"
            text = if (p == null) "Tap to go back to the map" else "Arrive ${Fmt.arrival(p.remainingSeconds)} · ${Fmt.distance(p.remainingMeters)} to go"
        }
        val czech = AppSettings.appLanguage == AppLanguage.CS
        val distance = p?.let { Fmt.distance(it.distanceToNext) } ?: ""
        val arrivalClock = Fmt.arrival(left)
        return TurnState(title, text,
            symbol = if (reroutingNow) "arrow.triangle.2.circlepath" else m?.let { symbol(it.type) } ?: "arrow.up",
            distance = if (reroutingNow) "" else distance,
            instruction = when {
                n.arrived -> LiveActivityPolicy.arrivedLabel(czech)
                reroutingNow -> LiveActivityPolicy.reroutingLabel(czech)
                else -> Banner.headline(m)
            },
            road = if (n.arrived || reroutingNow) null else m?.road,
            arrival = arrivalClock,
            arrived = n.arrived,
            type = if (n.arrived) ManeuverType.ARRIVE else m?.type ?: ManeuverType.STRAIGHT,
            compactDistance = if (reroutingNow) "…" else LiveActivityPolicy.compactDistance(distance),
            etaLabel = LiveActivityPolicy.etaLabel(arrivalClock, czech),
            arrivedShort = LiveActivityPolicy.arrivedShort(czech),
            rerouting = n.rerouting,
            routeRevision = n.routeGeneration * 31L + abs(n.route.id.hashCode().toLong()))
    }

    /** The iPhone's arrow for a turn (an SF Symbol name). */
    fun symbol(t: ManeuverType): String = when (t) {
        ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.UNKNOWN -> "arrow.up"
        ManeuverType.ARRIVE -> "mappin.circle.fill"
        ManeuverType.TURN_LEFT -> "arrow.turn.up.left"
        ManeuverType.TURN_RIGHT -> "arrow.turn.up.right"
        ManeuverType.SLIGHT_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT, ManeuverType.FORK_LEFT -> "arrow.up.left"
        ManeuverType.SLIGHT_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_RIGHT -> "arrow.up.right"
        ManeuverType.SHARP_LEFT -> "arrow.down.left"
        ManeuverType.SHARP_RIGHT -> "arrow.down.right"
        ManeuverType.UTURN -> "arrow.uturn.down"
        ManeuverType.MERGE -> "arrow.triangle.merge"
        ManeuverType.ROUNDABOUT -> "arrow.triangle.2.circlepath"
    }
}
