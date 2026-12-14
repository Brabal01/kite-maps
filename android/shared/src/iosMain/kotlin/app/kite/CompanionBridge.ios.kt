package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.CarPlayCapabilityState
import app.kite.core.WatchConnectionState
import app.kite.core.WatchGuidancePayload

/**
 * The Swift WatchConnectivity relay (WatchRelay.swift). Registered by the iPhone app
 * at launch, exactly like the Live Activity bridge; absent on older iOS, where every
 * call simply no-ops and [CompanionSession.watchState] stays UNSUPPORTED.
 */
interface WatchRelayBridge {
    fun start()
    fun send(payload: WatchGuidancePayload)
    fun end()
    fun cleanupOrphans()
}

object WatchRelays {
    /** Set by the iPhone app's Swift side at launch. */
    var bridge: WatchRelayBridge? = null
}

/** Swift → Kotlin state reports; the key is a plain string so no enum interop is needed. */
interface WatchStateCallback {
    fun onWatchState(key: String)
}

object WatchStateCallbacks {
    var callback: WatchStateCallback? = null
}

actual object CompanionSession {
    private var watchStateValue: WatchConnectionState by mutableStateOf(WatchConnectionState.UNSUPPORTED)
    actual val watchState: WatchConnectionState get() = watchStateValue
    actual val carPlayState: CarPlayCapabilityState = CarPlayCapabilityState.MISSING_ENTITLEMENT

    private var listenerRegistered = false

    private var stateListener: ((WatchConnectionState) -> Unit)? = null

    private fun ensureListener() {
        if (listenerRegistered) return
        listenerRegistered = true
        WatchStateCallbacks.callback = object : WatchStateCallback {
            override fun onWatchState(key: String) {
                val state = WatchConnectionState.of(key)
                watchStateValue = state
                // Swift reports on the main queue; forward immediately (e.g. flush queue).
                stateListener?.invoke(state)
            }
        }
    }

    actual fun setWatchStateListener(listener: ((WatchConnectionState) -> Unit)?) {
        ensureListener()
        stateListener = listener
    }

    actual fun startWatch() {
        ensureListener()
        WatchRelays.bridge?.start()
    }

    actual fun sendWatch(payload: WatchGuidancePayload) {
        WatchRelays.bridge?.send(payload)
    }

    actual fun endWatch() {
        WatchRelays.bridge?.end()
    }

    actual fun cleanupWatchOrphans() {
        ensureListener()
        WatchRelays.bridge?.cleanupOrphans()
    }
}
