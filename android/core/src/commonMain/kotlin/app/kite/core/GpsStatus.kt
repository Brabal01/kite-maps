package app.kite.core

/** One clear GPS state for the map banner. Exactly one of these may be shown at a time. */
enum class GpsStatusKind {
    OK,
    OFF,
    SYSTEM_OFF,
    PRECISE_OFF,
    WAITING,
    LAST_KNOWN,
    UNCERTAIN,
}

/**
 * The single GPS status shown to the user. It is intentionally derived from the authoritative
 * permission and the one accepted fix, not from a second location stream. [lastKnown] and
 * [approximate] are presentation facts; a stale fix is never claimed as "here now".
 */
data class GpsStatus(
    val kind: GpsStatusKind,
    val ageMs: Long? = null,
    val accuracyMeters: Double? = null,
    /** A recenter/GPS wait is still armed; the same card may explain that instead of adding another. */
    val waitingForFreshFix: Boolean = false,
) {
    val visible: Boolean get() = kind != GpsStatusKind.OK

    /** Last-known or coarse: the map must not present this as a precise live position. */
    val lastKnown: Boolean get() = kind == GpsStatusKind.LAST_KNOWN
    val uncertain: Boolean get() = kind == GpsStatusKind.UNCERTAIN

    /** The fix is fresh enough and precise enough to be the "here now" point. */
    val freshAndPrecise: Boolean
        get() = kind == GpsStatusKind.OK && ageMs != null && ageMs in 0..GpsStatusRules.STALE_MS &&
            accuracyMeters != null && accuracyMeters <= GpsStatusRules.FRESH_ACCURACY_METERS

    companion object {
        val OK = GpsStatus(GpsStatusKind.OK)
    }
}

/**
 * Priorities for the one visible GPS banner. The order is deliberately decisive:
 * permission problem > precise-location choice > stale last-known > coarse/uncertain > wait.
 * A stale coarse fix is therefore "last known", never both "last known" and "uncertain".
 */
object GpsStatusRules {
    const val STALE_MS = 30_000L

    /** Above this the map should not pretend the fix is a usable current position. */
    const val COARSE_METERS = 200.0

    /** A route may start from a fix only at or below this accuracy. */
    const val FRESH_ACCURACY_METERS = 100.0

    fun resolve(
        authorized: Boolean,
        denied: Boolean,
        systemOff: Boolean,
        reducedAccuracy: Boolean,
        hasFix: Boolean,
        ageMs: Long?,
        accuracyMeters: Double?,
        waitingForFreshFix: Boolean = false,
        /** Walking between buildings becomes uncertain earlier than a car on an open road. */
        coarseMeters: Double = COARSE_METERS,
    ): GpsStatus {
        if (denied) return GpsStatus(GpsStatusKind.OFF)
        if (systemOff) return GpsStatus(GpsStatusKind.SYSTEM_OFF)
        if (!authorized) {
            return if (waitingForFreshFix) GpsStatus(GpsStatusKind.WAITING) else GpsStatus.OK
        }
        if (reducedAccuracy) {
            return GpsStatus(GpsStatusKind.PRECISE_OFF, ageMs, accuracyMeters, waitingForFreshFix)
        }
        if (hasFix) {
            val age = ageMs ?: Long.MAX_VALUE
            val accuracy = accuracyMeters
            if (age !in 0..STALE_MS) {
                return GpsStatus(GpsStatusKind.LAST_KNOWN, age, accuracy, waitingForFreshFix)
            }
            if (accuracy != null && accuracy > coarseMeters) {
                return GpsStatus(GpsStatusKind.UNCERTAIN, age, accuracy, waitingForFreshFix)
            }
            // Fresh and precise: a waiting recenter is satisfied by this fix, even if the camera
            // intent has not been consumed yet. Never leave a second "waiting" state on screen.
            return GpsStatus(GpsStatusKind.OK, age, accuracy, waitingForFreshFix = false)
        }
        return if (waitingForFreshFix) GpsStatus(GpsStatusKind.WAITING) else GpsStatus.OK
    }
}
