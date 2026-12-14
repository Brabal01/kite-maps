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
