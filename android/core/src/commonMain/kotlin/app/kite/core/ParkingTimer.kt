package app.kite.core

/** G11 notification permission truth as reported by the platform bridge. */
enum class ParkingNotificationStatus { UNKNOWN, AUTHORIZED, DENIED }

/**
 * G11 parking timer: expiry, a lead reminder (default 10 min before), the user's note,
 * and the real notification authorization state. When notifications are DENIED the
 * in-app fallback countdown is the honest surface — never a silent failure.
 */
data class ParkingTimerState(
    val expiresAtMillis: Long,
    val reminderLeadMinutes: Int = DEFAULT_LEAD_MINUTES,
    val note: String = "",
    val notificationStatus: ParkingNotificationStatus = ParkingNotificationStatus.UNKNOWN,
    val createdAtMillis: Long = 0L,
) {
    fun remainingSeconds(nowMillis: Long): Long =
        ((expiresAtMillis - nowMillis) / 1000L).coerceAtLeast(0L)

    fun isExpired(nowMillis: Long): Boolean = nowMillis >= expiresAtMillis

    /** Lead-reminder trigger in seconds from now; null once the lead point has passed. */
    fun reminderTriggerSeconds(nowMillis: Long): Long? {
        val triggerAt = expiresAtMillis - reminderLeadMinutes * 60_000L
        val seconds = (triggerAt - nowMillis) / 1000L
        return if (seconds > 0L) seconds else null
    }

    /**
     * Non-nullable sentinel form for the Swift bridge: Kotlin `Long?` exports as
     * `KotlinLong?` (NSNumber) in Swift, which cannot convert to `Double`; a plain
     * `Long` exports as `Int64`, so `> 0` is the only check Swift needs.
     */
    fun reminderTriggerSecondsOrZero(nowMillis: Long): Long = reminderTriggerSeconds(nowMillis) ?: 0L

    /** Denied notifications → the in-app countdown badge is the fallback surface. */
    fun inAppFallbackActive(nowMillis: Long): Boolean =
        notificationStatus == ParkingNotificationStatus.DENIED && !isExpired(nowMillis)

    fun encode(): Map<String, Any?> = mapOf(
        "expiresAtMillis" to expiresAtMillis,
        "reminderLeadMinutes" to reminderLeadMinutes,
        "note" to note,
        "notificationStatus" to notificationStatus.name,
        "createdAtMillis" to createdAtMillis,
    )

    companion object {
        const val DEFAULT_LEAD_MINUTES = 10

        fun decode(m: Map<String, Any?>): ParkingTimerState? {
            val expires = m["expiresAtMillis"].long() ?: return null
            return ParkingTimerState(
                expiresAtMillis = expires,
                reminderLeadMinutes = m["reminderLeadMinutes"].int() ?: DEFAULT_LEAD_MINUTES,
                note = m["note"] as? String ?: "",
                notificationStatus = ParkingNotificationStatus.entries
                    .firstOrNull { it.name == m["notificationStatus"] } ?: ParkingNotificationStatus.UNKNOWN,
                createdAtMillis = m["createdAtMillis"].long() ?: 0L,
            )
        }
    }
}

object ParkingTimerPolicy {

    fun create(
        nowMillis: Long,
        durationMinutes: Int,
        reminderLeadMinutes: Int = ParkingTimerState.DEFAULT_LEAD_MINUTES,
        note: String = "",
        notificationStatus: ParkingNotificationStatus = ParkingNotificationStatus.UNKNOWN,
    ): ParkingTimerState = ParkingTimerState(
        expiresAtMillis = nowMillis + durationMinutes.coerceAtLeast(1) * 60_000L,
        reminderLeadMinutes = reminderLeadMinutes.coerceAtLeast(0),
        note = note,
        notificationStatus = notificationStatus,
        createdAtMillis = nowMillis,
    )

    /**
     * Localized notification copy built in core so Swift never hardcodes English:
     * (title, lead body, expiry body). The note becomes the title when present.
     */
    fun notificationCopy(note: String, czech: Boolean): Triple<String, String, String> {
        val title = note.trim().ifBlank { if (czech) "Časovač parkování Kite" else "Kite parking timer" }
        val leadBody = if (czech) {
            "Vaše parkovací doba brzy skončí."
        } else {
            "Your parking time is nearly up."
        }
        val expiryBody = if (czech) {
            "Parkovací čas vypršel — vraťte se k autu."
        } else {
            "Parking time has expired — head back to your car."
        }
        return Triple(title, leadBody, expiryBody)
    }

    fun edited(
        state: ParkingTimerState,
        expiresAtMillis: Long = state.expiresAtMillis,
        note: String = state.note,
        notificationStatus: ParkingNotificationStatus = state.notificationStatus,
    ): ParkingTimerState = state.copy(
        expiresAtMillis = expiresAtMillis,
        note = note,
        notificationStatus = notificationStatus,
    )
}
