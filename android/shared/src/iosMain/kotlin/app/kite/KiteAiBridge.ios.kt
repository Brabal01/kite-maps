package app.kite

import app.kite.core.KiteAiDeviceCapabilities
import app.kite.core.KiteAiDownloadSnapshot
import app.kite.core.KiteAiEngine
import app.kite.core.KiteAiFailure
import app.kite.core.KiteAiLifecycleState
import app.kite.core.KiteAiModelManifest
import app.kite.core.KiteAiRemoveResult
import app.kite.core.KiteAiStartResult
import app.kite.core.TripAssistantCancelToken

/** Capability facts from the Swift host (mirrors the core capability contract). */
data class KiteAiNativeCapabilities(
    val osMajor: Int,
    val osMinor: Int,
    val downloadedInstalled: Boolean,
    val downloadedReady: Boolean,
    val appleAvailable: Boolean,
    val appleLanguageSupported: Boolean,
)

/** Download-store snapshot from Swift; byte counts are exact Longs end to end. */
data class KiteAiNativeDownloadState(
    val state: String,
    val downloadedBytes: Long,
    val failure: String? = null,
    val installed: Boolean = false,
)

/**
 * Swift bridge for on-device AI (`App/Sources/LocalAiHostBridge.swift`), registered by the
 * iPhone app at launch exactly like the Live Activity/watch relays. Primitive/String shapes
 * only across the seam; every callback is consumed on the main queue.
 */
interface KiteAiNativeBridge {
    fun capabilities(language: String?): KiteAiNativeCapabilities
    fun startDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): String
    fun resumeDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): String
    fun pauseDownload()
    fun cancelDownload()
    fun removeModel(): String
    fun downloadState(): KiteAiNativeDownloadState
    fun generate(
        engineKey: String,
        prompt: String,
        maxTokens: Int,
        timeoutMs: Long,
        generation: Long,
        completion: (String?) -> Unit,
    )
    fun cancelGeneration(generation: Long)
    fun unloadModel()
    fun onBackground()
}

object KiteAiNativeBridges {
    /** Set by the iPhone app's Swift side at launch; absent bridge = honestly unavailable. */
    var bridge: KiteAiNativeBridge? = null
}

private class IosKiteAiBridge(private val native: KiteAiNativeBridge) : KiteAiBridge {

    override fun capabilities(language: String?): KiteAiDeviceCapabilities =
        native.capabilities(language).let { c ->
            KiteAiDeviceCapabilities(
                osMajorVersion = c.osMajor,
                osMinorVersion = c.osMinor,
                downloadedModelInstalled = c.downloadedInstalled,
                downloadedModelReady = c.downloadedReady,
                appleFoundationAvailable = c.appleAvailable,
                appleFoundationLanguageSupported = c.appleLanguageSupported,
            )
        }

    override fun startDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): KiteAiStartResult =
        KiteAiStartResult.entries.firstOrNull { it.name == native.startDownload(wifiOnly, cellularConfirmed) }
            ?: KiteAiStartResult.NOT_OPTED_IN

    override fun resumeDownload(wifiOnly: Boolean, cellularConfirmed: Boolean): KiteAiStartResult =
        KiteAiStartResult.entries.firstOrNull { it.name == native.resumeDownload(wifiOnly, cellularConfirmed) }
            ?: KiteAiStartResult.NOT_OPTED_IN

    override fun pauseDownload() = native.pauseDownload()
    override fun cancelDownload() = native.cancelDownload()

    override fun removeModel(): KiteAiRemoveResult =
        KiteAiRemoveResult.entries.firstOrNull { it.name == native.removeModel() }
            ?: KiteAiRemoveResult.NOTHING_TO_REMOVE

    override fun downloadState(): KiteAiDownloadSnapshot {
        val s = native.downloadState()
        return KiteAiDownloadSnapshot(
            state = KiteAiLifecycleState.entries.firstOrNull { it.name == s.state.uppercase() }
                ?: KiteAiLifecycleState.NOT_INSTALLED,
            downloadedBytes = s.downloadedBytes,
            byteCount = KiteAiModelManifest.TRUSTED.byteCount,
            failure = s.failure?.let { f ->
                KiteAiFailure.entries.firstOrNull { it.name == f.uppercase() }
            },
            installed = s.installed,
        )
    }

    override fun generate(
        engine: KiteAiEngine,
        prompt: String,
        maxTokens: Int,
        timeoutMs: Long,
        generation: Long,
        completion: (String?) -> Unit,
    ): TripAssistantCancelToken? {
        native.generate(engine.key, prompt, maxTokens, timeoutMs, generation, completion)
        return TripAssistantCancelToken { native.cancelGeneration(generation) }
    }

    override fun unloadModel() = native.unloadModel()
    override fun onBackground() = native.onBackground()
}

actual val kiteAiBridge: KiteAiBridge?
    get() = KiteAiNativeBridges.bridge?.let { IosKiteAiBridge(it) }
