package app.kite.core

/** Where a walking heading came from, honestly labelled for the UI. */
enum class CompassSource { DEVICE, MOVEMENT, ROUTE, LAST_KNOWN }

/** One resolved walking heading: null only when no source has any value at all. */
data class WalkingHeading(
    val headingDeg: Double?,
    val source: CompassSource,
    val lowConfidence: Boolean,
)

/** Pedestrian evidence worth surfacing while walking, from mapped data only. */
enum class PedestrianCueKind { CROSSING, FOOTWAY, STEPS, PATH }

/** One upcoming pedestrian cue at a real route distance. */
data class PedestrianCue(
    val kind: PedestrianCueKind,
    val distanceMeters: Double,
)

/**
 * D12 walking compass policy (pure core). The device compass is trusted only inside its
 * stated accuracy window; outside it the arrow falls back to movement/route bearing (or
 * the last known heading) under an explicit low-confidence flag instead of spinning on
 * poor readings. Stationary walkers keep their last orientation and full guidance.
 */
object WalkingCompassPolicy {
    /** Device compass is confident only at or inside this stated accuracy (degrees). */
    const val CONFIDENT_MAX_ACCURACY_DEG = 35.0
    /** Below this speed a walker counts as stationary for guidance purposes (m/s). */
    const val STATIONARY_MAX_MPS = 0.4

    fun isStationary(speedMps: Double?): Boolean =
        speedMps != null && speedMps.isFinite() && speedMps >= 0.0 && speedMps < STATIONARY_MAX_MPS

    fun resolve(
        deviceHeadingDeg: Double?,
        accuracyDegrees: Double?,
        movementBearingDeg: Double?,
        routeBearingDeg: Double?,
        lastKnownDeg: Double?,
    ): WalkingHeading {
        if (deviceHeadingDeg != null && deviceHeadingDeg.isFinite() &&
            accuracyDegrees != null && accuracyDegrees.isFinite() &&
            accuracyDegrees in 0.0..CONFIDENT_MAX_ACCURACY_DEG
        ) {
            return WalkingHeading(Geo.norm(deviceHeadingDeg), CompassSource.DEVICE, lowConfidence = false)
        }
        movementBearingDeg?.takeIf { it.isFinite() }?.let {
            return WalkingHeading(Geo.norm(it), CompassSource.MOVEMENT, lowConfidence = true)
        }
        routeBearingDeg?.takeIf { it.isFinite() }?.let {
            return WalkingHeading(Geo.norm(it), CompassSource.ROUTE, lowConfidence = true)
        }
        return WalkingHeading(
            lastKnownDeg?.takeIf { it.isFinite() }?.let { Geo.norm(it) },
            CompassSource.LAST_KNOWN,
            lowConfidence = true,
        )
    }

    /** Turn haptics fire on the near (2) and now (3) walking stages only. */
    fun turnHapticStage(stage: Int): Boolean = stage == 2 || stage == 3

    /**
     * Upcoming pedestrian cues from evidence only: mapped crossing signals and maneuver
     * text/roads that literally say footway/steps/stairs/path. Sorted by distance;
     * nothing is inferred from geometry or road width.
     */
    fun cuesAhead(
        maneuvers: List<Maneuver>,
        signals: List<RoadSignal>,
        alongMeters: Double,
        maxAheadMeters: Double = 250.0,
    ): List<PedestrianCue> {
        val out = mutableListOf<PedestrianCue>()
        for (signal in signals) {
            val kind = when (signal.kind) {
                RoadSignalKind.PEDESTRIAN_CROSSING,
                RoadSignalKind.RAILWAY_CROSSING,
                RoadSignalKind.LEVEL_CROSSING -> PedestrianCueKind.CROSSING
                else -> null
            } ?: continue
            val at = signal.alongMeters ?: continue
            val distance = at - alongMeters
            if (distance in 0.0..maxAheadMeters) out += PedestrianCue(kind, distance)
        }
        for (maneuver in maneuvers) {
            val distance = maneuver.alongMeters - alongMeters
            if (distance !in 0.0..maxAheadMeters) continue
            val text = "${maneuver.instruction} ${maneuver.road.orEmpty()}".lowercase()
            val kind = when {
                "footway" in text || "chodník" in text || "pěšina" in text -> PedestrianCueKind.FOOTWAY
                // Stems, so Czech locatives (schodech, stezce) match their nominative cues too.
                "steps" in text || "stairs" in text || "schod" in text -> PedestrianCueKind.STEPS
                "přechod" in text -> PedestrianCueKind.CROSSING
                "footpath" in text || "path" in text || "pedestrian" in text || "stez" in text -> PedestrianCueKind.PATH
                else -> null
            } ?: continue
            out += PedestrianCue(kind, distance)
        }
        return out.sortedBy { it.distanceMeters }
    }
}
