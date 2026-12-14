package app.kite.core

/**
 * H5 private-mode enforcement shared by the app shell and pure-core tests: no recent search
 * history, no resumable trip state and no new one-time/live share may be persisted or started.
 */
object PrivateModePolicy {
    fun allowsRecentPersistence(privateMode: Boolean): Boolean = !privateMode

    fun allowsTripPersistence(privateMode: Boolean, simulated: Boolean = false): Boolean =
        !privateMode && !simulated

    fun allowsOneTimeShare(privateMode: Boolean): Boolean = !privateMode

    /** Turning private mode on must clear any saved resumable trip/offer immediately. */
    fun clearsResumableTrip(privateMode: Boolean): Boolean = privateMode
}
