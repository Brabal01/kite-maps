import Foundation
import KiteShared

/**
 * V2 A1 Part 2: Swift host implementing the Kotlin `KiteAiNativeBridge` seam.
 *
 * Registered once by KiteApp at launch (registration itself downloads nothing and loads no
 * model). Generation completions are delivered on the main queue, like every other bridge
 * callback in this app, so shared state stays single-threaded. Prompts are never logged.
 */
final class LocalAiHostBridge: NSObject, KiteAiNativeBridge {
    private let store = LocalAiModelStore.shared
    private let llama = LocalAiLlamaRuntime.shared

    func capabilities(language: String?) -> KiteAiNativeCapabilities {
        let os = ProcessInfo.processInfo.operatingSystemVersion
        let apple = LocalAiAppleFoundationBridge.status(languageCode: language ?? "en")
        let installed = store.isVerifiedInstalled()
        return KiteAiNativeCapabilities(
            osMajor: Int32(os.majorVersion),
            osMinor: Int32(os.minorVersion),
            downloadedInstalled: installed,
            // Ready means usable *here*: on iOS 16.0-16.3 the weak-linked llama framework
            // cannot load, so an installed file alone must not select the llama engine.
            downloadedReady: installed && llama.runtimeAvailable(),
            appleAvailable: apple.available,
            appleLanguageSupported: apple.languageSupported
        )
    }

    func startDownload(wifiOnly: Bool, cellularConfirmed: Bool) -> String {
        store.start(wifiOnly: wifiOnly, cellularConfirmed: cellularConfirmed)
    }

    func resumeDownload(wifiOnly: Bool, cellularConfirmed: Bool) -> String {
        store.start(wifiOnly: wifiOnly, cellularConfirmed: cellularConfirmed)
    }

    func pauseDownload() {
        store.pause()
    }

    func cancelDownload() {
        store.cancel()
    }

    func removeModel() -> String {
        // Weights are never pulled from under a running generation.
        llama.waitUntilIdle()
        llama.unload()
        return store.removeAll()
    }

    func downloadState() -> KiteAiNativeDownloadState {
        let snapshot = store.snapshot()
        return KiteAiNativeDownloadState(
            state: snapshot.state,
            downloadedBytes: snapshot.downloadedBytes,
            failure: snapshot.failure,
            installed: snapshot.installed
        )
    }

    func generate(
        engineKey: String,
        prompt: String,
        maxTokens: Int32,
        timeoutMs: Int64,
        generation: Int64,
        completion: @escaping (String?) -> Void
    ) {
        let mainCompletion: (String?) -> Void = { result in
            DispatchQueue.main.async {
                completion(result)
            }
        }
        switch engineKey {
        case "downloaded_llama":
            guard let modelPath = store.installedModelPath() else {
                mainCompletion(nil)
                return
            }
            llama.generate(
                prompt: prompt,
                maxTokens: Int(maxTokens),
                timeoutMs: timeoutMs,
                generation: generation,
                modelPath: modelPath,
                completion: mainCompletion
            )
        case "apple_foundation":
            LocalAiAppleFoundationBridge.generate(prompt: prompt, completion: mainCompletion)
        default:
            mainCompletion(nil)
        }
    }

    func cancelGeneration(generation: Int64) {
        llama.cancel(generation: generation)
    }

    func unloadModel() {
        // May be called on the main thread: never free llama objects there.
        llama.requestUnload()
    }

    func onBackground() {
        llama.requestUnload()
    }
}
