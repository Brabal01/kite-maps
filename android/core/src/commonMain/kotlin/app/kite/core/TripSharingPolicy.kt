package app.kite.core

/**
 * G7 trip sharing. Honest infrastructure split: there is NO live-tracking server in
 * this repository, so continuous live sharing is an explicit local-only contract —
 * never a fabricated URL and never background position publishing. One-time ETA
 * snapshots work immediately through the system share sheet on explicit user tap.
 */
object OneTimeEtaShare {
    /** H5: private mode blocks every new one-time ETA share with an explicit localized notice. */
    fun blockedInPrivateMode(czech: Boolean): String =
        if (czech) {
            "Soukromý režim je zapnutý. Nové sdílení je blokováno."
        } else {
            "Private mode is on. New shares are blocked."
        }

    /**
     * One-time ETA snapshot message (destination, remaining distance, ETA clock,
     * optional recipient note). Labeled as a snapshot - it does not update live.
     */
    fun format(
        destination: String,
        remainingDistance: String,
        etaClock: String,
        czech: Boolean,
        recipientNote: String? = null,
    ): String {
        val note = recipientNote?.trim()?.takeIf { it.isNotEmpty() }
        return if (czech) {
            buildString {
                append("Jsem na cestě do $destination — příjezd kolem $etaClock")
                if (remainingDistance.isNotBlank()) append(" (zbývá $remainingDistance)")
                append(".")
                if (note != null) append(" $note")
                append(" (Jednorázový snímek ETA)")
            }
        } else {
            buildString {
                append("On my way to $destination — arriving around $etaClock")
                if (remainingDistance.isNotBlank()) append(" ($remainingDistance to go)")
                append(".")
                if (note != null) append(" $note")
                append(" (One-time ETA snapshot)")
            }
        }
    }
}

/** Backend honesty: continuous live tracking needs a secure relay Kite doesn't run (yet). */
enum class LiveShareBackendStatus { UNAVAILABLE_LOCAL_ONLY }

/**
 * Opt-in live-share session contract: explicit recipient, explicit expiration
 * (15/30/60 minutes or until arrival), explicit revoke, automatic stop on trip
 * end/arrival/cancel, and automatic block+revoke while private mode is on.
 */
data class LiveTripShareSession(
    val recipient: String,
    val destination: String,
    val startedAtMillis: Long,
    val expiresAtMillis: Long,
    val untilArrival: Boolean,
    val active: Boolean = true,
    val generation: Long = 1L,
) {
    fun isExpired(nowMillis: Long): Boolean = !untilArrival && nowMillis >= expiresAtMillis
}

object LiveTripShareCoordinator {
    val backendStatus: LiveShareBackendStatus = LiveShareBackendStatus.UNAVAILABLE_LOCAL_ONLY

    fun backendExplanation(czech: Boolean): String =
        if (czech) {
            "Živé sledování cesty potřebuje zabezpečený server, který Kite zatím neprovozuje. " +
                "Jednorázový snímek ETA funguje hned teď."
        } else {
            "Live trip sharing needs a secure relay server, which Kite doesn't run yet. " +
                "One-time ETA sharing works right now."
        }

    fun blockedInPrivateMode(czech: Boolean): String =
        if (czech) {
            "Soukromý režim je zapnutý — sdílení cesty je blokováno."
        } else {
            "Private mode is on — trip sharing is blocked."
        }

    /**
     * Start requires an explicit recipient and (unless until-arrival) a positive
     * duration; private mode always refuses. Returns null when blocked/refused.
     */
    fun start(
        recipient: String,
        destination: String,
        durationMinutes: Int?,
        untilArrival: Boolean,
        nowMillis: Long,
        privateMode: Boolean,
        generation: Long = 1L,
    ): LiveTripShareSession? {
        if (privateMode) return null
        if (recipient.isBlank()) return null
        if (!untilArrival && (durationMinutes == null || durationMinutes <= 0)) return null
        val expires = if (untilArrival) Long.MAX_VALUE else nowMillis + durationMinutes!! * 60_000L
        return LiveTripShareSession(
            recipient = recipient.trim(),
            destination = destination,
            startedAtMillis = nowMillis,
            expiresAtMillis = expires,
            untilArrival = untilArrival,
            active = true,
            generation = generation,
        )
    }

    fun revoke(session: LiveTripShareSession): LiveTripShareSession =
        session.copy(active = false, generation = session.generation + 1L)

    /** Automatic stop on trip end / arrival / cancel. */
    fun onTripEnded(session: LiveTripShareSession): LiveTripShareSession = revoke(session)

    fun isEffectivelyActive(session: LiveTripShareSession, nowMillis: Long, privateMode: Boolean): Boolean =
        session.active && !privateMode && !session.isExpired(nowMillis)

    /** Private mode revokes any running share immediately. */
    fun applyPrivateMode(session: LiveTripShareSession?, privateMode: Boolean): LiveTripShareSession? =
        if (privateMode && session != null) revoke(session) else session
}
