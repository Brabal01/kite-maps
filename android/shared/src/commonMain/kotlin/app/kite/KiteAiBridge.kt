package app.kite

import app.kite.core.KiteAiDeviceCapabilities
import app.kite.core.KiteAiDownloadSnapshot
import app.kite.core.KiteAiRemoveResult
import app.kite.core.KiteAiStartResult
import app.kite.core.TripAssistantInferenceBridge

/**
 * V2 A1 Part 2: the platform bridge for on-device AI. iOS implements it through the registered
 * Swift host (llama.cpp downloaded model + Apple Foundation Models); other platforms report
 * unavailable so shared code degrades to deterministic standard search.
 *
 * Downloads are user-initiated only: [startDownload]/[resumeDownload] are the sole entries,
 * nothing runs at launch, and [KiteAiCoordinator] gates them on the explicit opt-in.
 */
interface KiteAiBridge : TripAssistantInferenceBridge {

    /** Capability facts for this device (never identifiers or usage data). */
    fun capabilities(language: String?): KiteAiDeviceCapabilities

    fun startDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): KiteAiStartResult
    fun resumeDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): KiteAiStartResult
    fun pauseDownload()
    fun cancelDownload()

    /** Clears partial files and weights; waits for active inference to stop first. */
    fun removeModel(): KiteAiRemoveResult

    fun downloadState(): KiteAiDownloadSnapshot

    /** Releases model/context memory now (opt-out, backgrounding, memory pressure). */
    fun unloadModel()

    /** Foreground/background lifecycle hook from the platform shell. */
    fun onBackground()
}

/** The platform's bridge implementation, or null where on-device AI cannot run (Android stub). */
expect val kiteAiBridge: KiteAiBridge?
