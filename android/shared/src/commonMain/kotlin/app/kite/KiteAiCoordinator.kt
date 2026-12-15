package app.kite

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.core.AlongRouteCategory
import app.kite.core.KiteAiDeviceCapabilities
import app.kite.core.KiteAiDownloadSnapshot
import app.kite.core.KiteAiEngine
import app.kite.core.KiteAiRemoveResult
import app.kite.core.KiteAiStartResult
import app.kite.core.SymbolicPlace
import app.kite.core.TripAssistantCoordinator
import app.kite.core.TripAssistantResult
import app.kite.core.TripAssistantRouteFact
import app.kite.core.RouteExplanationSnapshot
import app.kite.core.TripAssistantProposal
import app.kite.core.TripAssistantRunInput
import kotlinx.datetime.TimeZone

/**
 * V2 A1 Part 2: shared orchestration entry point. All decisions live in the pure core
 * coordinator; this class only reads AppSettings (opt-in, engine preference, Wi-Fi-only,
 * private mode, Home/Work *presence* — never their addresses) and forwards to the platform
 * bridge. With AI off, every ask goes straight to the deterministic rules path, labeled
 * standard search/shortcuts, and ordinary search/trips are untouched.
 */
class KiteAiCoordinator(private val bridge: KiteAiBridge? = kiteAiBridge) {

    private val delegates = TripAssistantCoordinator(bridge)
    private val rulesOnly = TripAssistantCoordinator(null)

    fun capabilities(language: String?): KiteAiDeviceCapabilities {
        val native = bridge?.capabilities(language) ?: KiteAiDeviceCapabilities.unavailable()
        return native.copy(privateMode = AppSettings.privateMode)
    }

    fun ask(
        query: String,
        language: String? = null,
        routeFacts: List<TripAssistantRouteFact> = emptyList(),
        hasActiveTrip: Boolean = false,
        nowMillis: Long = 0L,
        completion: (TripAssistantResult) -> Unit,
    ) {
        val symbols = buildSet {
            add(SymbolicPlace.CURRENT_LOCATION)
            if (AppSettings.home != null) add(SymbolicPlace.HOME)
            if (AppSettings.work != null) add(SymbolicPlace.WORK)
        }
        val input = TripAssistantRunInput(
            query = query,
            language = language,
            preference = AppSettings.aiEngine,
            capabilities = capabilities(language),
            routeFacts = routeFacts,
            hasActiveTrip = hasActiveTrip,
            availableSymbols = symbols,
            nowMillis = nowMillis,
            timeZoneId = TimeZone.currentSystemDefault().id,
            hasHome = AppSettings.home != null,
            hasWork = AppSettings.work != null,
        )
        // Explicit opt-in is the first gate: off means the model path is never consulted.
        (if (AppSettings.aiEnabled) delegates else rulesOnly).run(input, completion)
    }

    fun cancelCurrent() {
        delegates.cancelCurrent()
        rulesOnly.cancelCurrent()
    }

    // ------------------------------------------------------------- download control

    fun startDownload(cellularConfirmed: Boolean): KiteAiStartResult =
        if (!AppSettings.aiEnabled) KiteAiStartResult.NOT_OPTED_IN
        else bridge?.startDownload(AppSettings.aiWifiOnly, cellularConfirmed)
            ?: KiteAiStartResult.NOT_OPTED_IN

    fun resumeDownload(cellularConfirmed: Boolean): KiteAiStartResult =
        if (!AppSettings.aiEnabled) KiteAiStartResult.NOT_OPTED_IN
        else bridge?.resumeDownload(AppSettings.aiWifiOnly, cellularConfirmed)
            ?: KiteAiStartResult.NOT_OPTED_IN

    fun pauseDownload() = bridge?.pauseDownload()
    fun cancelDownload() = bridge?.cancelDownload()

    fun removeModel(): KiteAiRemoveResult =
        bridge?.removeModel() ?: KiteAiRemoveResult.NOTHING_TO_REMOVE

    fun downloadState(): KiteAiDownloadSnapshot? = bridge?.downloadState()

    fun unloadModel() = bridge?.unloadModel()
    fun onBackground() = bridge?.onBackground()

    /** Flips the opt-in; disabling cancels download work and unloads the model immediately. */
    fun setEnabled(value: Boolean) {
        AppSettings.aiEnabled = value
        if (!value) {
            cancelCurrent()
            bridge?.cancelDownload()
            bridge?.unloadModel()
        }
    }
}

/** Minimal hook for the settings/search surfaces. */
fun kiteAiCoordinator(): KiteAiCoordinator = KiteAiCoordinator()

/**
 * A2 UI state held by AppModel: the last assistant answer, its editable proposal, the
 * code-computed route explanation (pinned to a route revision), and along-route intent.
 * Everything here is proposal-only until the user confirms in the UI.
 */
class KiteAiUiState {
    var busy by mutableStateOf(false)
    var result: TripAssistantResult? by mutableStateOf(null)
    var proposal: TripAssistantProposal? by mutableStateOf(null)
    var explanation: RouteExplanationSnapshot? by mutableStateOf(null)
    var alongCategory: AlongRouteCategory? by mutableStateOf(null)
    var alongMaxDetourSeconds: Int? by mutableStateOf(null)
    var notice: String? by mutableStateOf(null)

    fun clear() {
        busy = false
        result = null
        proposal = null
        explanation = null
        alongCategory = null
        alongMaxDetourSeconds = null
        notice = null
    }
}
