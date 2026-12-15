import CryptoKit
import Foundation
import Network

/**
 * V2 A1 Part 2: owns the downloaded-model file lifecycle on iOS.
 *
 * Downloads the one pinned artifact from `KiteAiModelManifest` (Qwen3-0.6B-Q8_0.gguf) into
 * temporary storage, verifies exact byte count + streaming SHA-256, and only then atomically
 * promotes it into Application Support/KiteAI (excluded from backup). A failed update never
 * disturbs a working installed model. Redirect hops are validated against the HTTPS
 * huggingface.co / *.huggingface.co / *.hf.co allowlist at every hop. Nothing here runs at
 * app launch; a download starts only from an explicit user action in shared code.
 */
final class LocalAiModelStore: NSObject, URLSessionDownloadDelegate {
    static let shared = LocalAiModelStore()

    static let modelFileName = "Qwen3-0.6B-Q8_0.gguf"
    static let expectedBytes: Int64 = 639_446_688
    static let expectedSHA256 = "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031"
    static let pinnedURL = URL(
        string: "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/23749fefcc72300e3a2ad315e1317431b06b590a/Qwen3-0.6B-Q8_0.gguf"
    )!
    private static let headroomBytes: Int64 = 128 * 1024 * 1024

    // State keys mirror KiteAiLifecycleState names (lowercased) across the Kotlin seam.
    private let lock = NSLock()
    private var stateKey = "not_installed"
    private var downloadedBytesValue: Int64 = 0
    private var failureKey: String?
    private var session: URLSession?
    private var task: URLSessionDownloadTask?
    private var resumeData: Data?
    private var allowsCellular = false

    private let monitor = NWPathMonitor()
    private var pathSatisfied = false
    private var pathOnWiFi = true
    private var pathOnCellular = false

    override init() {
        super.init()
        let queue = DispatchQueue(label: "kite.ai.store.network")
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            self.lock.lock()
            self.pathSatisfied = path.status == .satisfied
            self.pathOnWiFi = path.usesInterfaceType(.wifi)
            self.pathOnCellular = path.usesInterfaceType(.cellular)
            self.lock.unlock()
        }
        monitor.start(queue: queue)
        if isVerifiedInstalled() {
            stateKey = "installed"
        }
    }

    // MARK: - Paths

    private var aiDirectory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent("KiteAI", isDirectory: true)
    }

    private var installedURL: URL { aiDirectory.appendingPathComponent(Self.modelFileName) }
    private var markerURL: URL { aiDirectory.appendingPathComponent("model.verified") }
    private var stagedURL: URL { aiDirectory.appendingPathComponent("download.tmp") }
    private var resumeDataURL: URL { aiDirectory.appendingPathComponent("resumeData.dat") }

    func installedModelPath() -> String? {
        isVerifiedInstalled() ? installedURL.path : nil
    }

    func isVerifiedInstalled() -> Bool {
        let fm = FileManager.default
        guard fm.fileExists(atPath: markerURL.path), fm.fileExists(atPath: installedURL.path) else {
            return false
        }
        let size = (try? installedURL.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? -1
        return Int64(size) == Self.expectedBytes
    }

    private func existingInstalledBytes() -> Int64 {
        guard FileManager.default.fileExists(atPath: installedURL.path) else { return 0 }
        let size = (try? installedURL.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        return Int64(size)
    }

    private func freeBytes() -> Int64 {
        // aiDirectory may not exist before the first download; query the volume through an
        // ancestor that always exists instead of returning 0 on the very first start.
        let anchor = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory())
        let values = try? anchor.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return Int64(values?.volumeAvailableCapacityForImportantUsage ?? 0)
    }

    private func requiredFreeBytes() -> Int64 {
        Self.expectedBytes + existingInstalledBytes() + Self.headroomBytes
    }

    // MARK: - Snapshot for Kotlin

    func snapshot() -> (state: String, downloadedBytes: Int64, failure: String?, installed: Bool) {
        lock.lock()
        defer { lock.unlock() }
        return (stateKey, downloadedBytesValue, failureKey, isVerifiedInstalled())
    }

    // MARK: - Download control (called only from explicit user actions)

    func start(wifiOnly: Bool, cellularConfirmed: Bool) -> String {
        lock.lock()
        defer { lock.unlock() }
        if stateKey == "downloading" || stateKey == "verifying" {
            return "ALREADY_IN_PROGRESS"
        }
        if isVerifiedInstalled() {
            stateKey = "installed"
            return "ALREADY_INSTALLED"
        }
        if !pathSatisfied {
            // The monitor's first callback may not have fired yet on the very first tap:
            // read the current path directly before declaring there is no network.
            let current = monitor.currentPath
            pathSatisfied = current.status == .satisfied
            pathOnWiFi = current.usesInterfaceType(.wifi)
            pathOnCellular = current.usesInterfaceType(.cellular)
        }
        if !pathSatisfied {
            failureKey = "no_network"
            return "NO_NETWORK"
        }
        let cellularOnly = pathOnCellular && !pathOnWiFi
        if wifiOnly && cellularOnly && !cellularConfirmed {
            failureKey = "cellular_confirmation_required"
            return "CELLULAR_CONFIRMATION_REQUIRED"
        }
        if freeBytes() < requiredFreeBytes() {
            failureKey = "insufficient_storage"
            return "INSUFFICIENT_STORAGE"
        }
        allowsCellular = !wifiOnly || cellularConfirmed
        beginTaskLocked()
        return "STARTED"
    }

    private func beginTaskLocked() {
        do {
            try FileManager.default.createDirectory(at: aiDirectory, withIntermediateDirectories: true)
        } catch {
            failureKey = "io_error"
            stateKey = "failed"
            return
        }
        let config = URLSessionConfiguration.default
        config.allowsCellularAccess = allowsCellular
        config.waitsForConnectivity = false
        config.timeoutIntervalForResource = 3600
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        let newSession = URLSession(configuration: config, delegate: self, delegateQueue: queue)
        session = newSession
        let downloadTask: URLSessionDownloadTask
        if let data = resumeData ?? storedResumeData() {
            downloadTask = newSession.downloadTask(withResumeData: data)
            resumeData = nil
        } else {
            var request = URLRequest(url: Self.pinnedURL)
            request.cachePolicy = .reloadIgnoringLocalCacheData
            downloadTask = newSession.downloadTask(with: request)
            downloadedBytesValue = 0
        }
        task = downloadTask
        failureKey = nil
        stateKey = "downloading"
        downloadTask.resume()
    }

    func pause() {
        lock.lock()
        let current = task
        lock.unlock()
        guard let current else { return }
        current.cancel(byProducingResumeData: { [weak self] data in
            guard let self else { return }
            self.lock.lock()
            if let data {
                self.resumeData = data
                self.saveResumeData(data)
            }
            if self.stateKey == "downloading" {
                self.stateKey = "paused"
            }
            self.task = nil
            self.lock.unlock()
        })
    }

    func cancel() {
        lock.lock()
        task?.cancel()
        task = nil
        resumeData = nil
        downloadedBytesValue = 0
        failureKey = nil
        stateKey = isVerifiedInstalled() ? "installed" : "not_installed"
        lock.unlock()
        try? FileManager.default.removeItem(at: stagedURL)
        try? FileManager.default.removeItem(at: resumeDataURL)
        session?.invalidateAndCancel()
        session = nil
    }

    /** Clears partial files, resume data, and weights. Host bridge stops inference first. */
    func removeAll() -> String {
        lock.lock()
        let wasVerified = isVerifiedInstalled()
        let hadPartial = downloadedBytesValue > 0 || resumeData != nil || stateKey == "failed"
        task?.cancel()
        task = nil
        resumeData = nil
        downloadedBytesValue = 0
        failureKey = nil
        stateKey = "not_installed"
        lock.unlock()
        for url in [stagedURL, resumeDataURL, installedURL, markerURL] {
            try? FileManager.default.removeItem(at: url)
        }
        session?.invalidateAndCancel()
        session = nil
        return (wasVerified || hadPartial) ? "REMOVED" : "NOTHING_TO_REMOVE"
    }

    private func storedResumeData() -> Data? {
        try? Data(contentsOf: resumeDataURL)
    }

    private func saveResumeData(_ data: Data) {
        try? FileManager.default.createDirectory(at: aiDirectory, withIntermediateDirectories: true)
        try? data.write(to: resumeDataURL, options: .atomic)
    }

    // MARK: - URLSessionDownloadDelegate

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        lock.lock()
        downloadedBytesValue = totalBytesWritten
        lock.unlock()
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        guard let url = request.url, Self.isAllowedURL(url) else {
            lock.lock()
            failureKey = "http_error"
            lock.unlock()
            completionHandler(nil)
            return
        }
        completionHandler(request)
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        // An HTTP error body is not a model file: fail before staging anything.
        if let http = downloadTask.response as? HTTPURLResponse, http.statusCode >= 400 {
            failDownload(failure: "http_error", keepInstalled: true)
            return
        }
        // The delegate temp file dies when this callback returns: copy it into staging now.
        do {
            try FileManager.default.createDirectory(at: aiDirectory, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: stagedURL.path) {
                try FileManager.default.removeItem(at: stagedURL)
            }
            try FileManager.default.copyItem(at: location, to: stagedURL)
        } catch {
            failDownload(failure: "io_error", keepInstalled: true)
            return
        }
        lock.lock()
        stateKey = "verifying"
        lock.unlock()
        DispatchQueue.global(qos: .utility).async { [weak self] in
            self?.verifyAndPromote()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let wasPaused = stateKey == "paused"
        lock.unlock()
        if let error {
            if wasPaused { return }
            let nsError = error as NSError
            if nsError.code == NSURLErrorCancelled { return }
            if let data = nsError.userInfo[NSURLSessionDownloadTaskResumeData] as? Data {
                resumeData = data
                saveResumeData(data)
            }
            let httpStatus = (task.response as? HTTPURLResponse)?.statusCode ?? 0
            failDownload(failure: httpStatus >= 400 ? "http_error" : "network_error", keepInstalled: true)
            return
        }
        // Success path: didFinishDownloadingTo already owns verification. Only an HTTP error
        // that still looks like an in-flight download is a failure here.
        lock.lock()
        let stillDownloading = stateKey == "downloading"
        lock.unlock()
        if stillDownloading,
           let httpResponse = task.response as? HTTPURLResponse,
           httpResponse.statusCode >= 400 {
            failDownload(failure: "http_error", keepInstalled: true)
        }
    }

    // MARK: - Verification and atomic promotion

    private func verifyAndPromote() {
        let stagedSize = (try? stagedURL.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? -1
        if Int64(stagedSize) != Self.expectedBytes {
            failDownload(failure: "byte_count_mismatch", keepInstalled: true)
            return
        }
        guard let digest = streamingSHA256(of: stagedURL) else {
            failDownload(failure: "io_error", keepInstalled: true)
            return
        }
        if digest != Self.expectedSHA256 {
            failDownload(failure: "checksum_mismatch", keepInstalled: true)
            return
        }
        do {
            if FileManager.default.fileExists(atPath: installedURL.path) {
                _ = try FileManager.default.replaceItemAt(
                    installedURL, withItemAt: stagedURL, backupItemName: nil, options: []
                )
            } else {
                try FileManager.default.moveItem(at: stagedURL, to: installedURL)
            }
            try Self.expectedSHA256.write(to: markerURL, atomically: true, encoding: .utf8)
            excludeFromBackup(aiDirectory)
            excludeFromBackup(installedURL)
        } catch {
            failDownload(failure: "io_error", keepInstalled: true)
            return
        }
        lock.lock()
        downloadedBytesValue = Self.expectedBytes
        failureKey = nil
        stateKey = "installed"
        task = nil
        lock.unlock()
        session?.invalidateAndCancel()
        session = nil
    }

    private func failDownload(failure: String, keepInstalled: Bool) {
        if failure == "byte_count_mismatch" || failure == "checksum_mismatch" {
            try? FileManager.default.removeItem(at: stagedURL)
        }
        lock.lock()
        failureKey = failure
        downloadedBytesValue = 0
        stateKey = isVerifiedInstalled() ? "installed" : "not_installed"
        if failure == "http_error" || failure == "network_error" || failure == "io_error" {
            stateKey = "failed"
            if isVerifiedInstalled() {
                // A failed download never demotes a working model; surface that via snapshot
                // `installed`, while state shows the failed attempt for retry.
                stateKey = "failed"
            }
        }
        task = nil
        lock.unlock()
        session?.invalidateAndCancel()
        session = nil
    }

    private func streamingSHA256(of url: URL) -> String? {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        var hasher = SHA256()
        do {
            while let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty {
                hasher.update(data: chunk)
            }
        } catch {
            return nil
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    private func excludeFromBackup(_ url: URL) {
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var target = url
        try? target.setResourceValues(values)
    }

    static func isAllowedURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased() else {
            return false
        }
        if url.user != nil || url.password != nil { return false }
        if let port = url.port, port != 443 { return false }
        return host == "huggingface.co"
            || host.hasSuffix(".huggingface.co")
            || host.hasSuffix(".hf.co")
    }
}
