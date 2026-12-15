package app.kite.core

/**
 * A1 Part 1 (KITE_NEON_MUSE_V2): the pinned, downloadable on-device model manifest and the pure
 * download/install lifecycle state machine.
 *
 * Platform code (Part 2) owns the bytes: it downloads into temporary storage, hashes the temp
 * file, and only then calls [KiteAiModelLifecycle.completeVerification]. This file owns the
 * contract — what may be downloaded, from where, how much free space is required, and which
 * transitions are legal — so the unsafe paths (foreign host, corrupt update, removal during
 * inference, download without opt-in) are rejected before any byte moves. Nothing here talks to
 * a network, and no transition ever blocks normal search: the user can keep searching while a
 * download runs, is paused, or has failed.
 */

/** Extra free bytes demanded on top of the payload (temp file growth, filesystem slack). */
const val KITE_AI_SPACE_HEADROOM_BYTES: Long = 128L * 1024 * 1024

/**
 * The one model artifact Kite may download on its own behalf. Immutable and versioned by the
 * content hash: a different revision or file is a different manifest, reviewed like code.
 *
 * [byteCount] and [sha256] are the values Neon verified against the official repository at
 * revision [revision] (Apache-2.0). They are rechecked here against reality on every install;
 * a mismatch never promotes.
 */
data class KiteAiModelManifest(
    val displayName: String,
    val fileName: String,
    val repository: String,
    val revision: String,
    val byteCount: Long,
    val sha256: String,
    val license: String,
    val attribution: String,
    /** HTTPS origins the downloader may contact, redirects included. Host rules, not patterns. */
    val allowedOrigins: List<String> = KiteAiModelManifest.DEFAULT_ALLOWED_ORIGINS,
) {
    /**
     * Bytes that must be free before a download starts: the new payload, plus the copy that is
     * already installed (a failed update keeps the working version, so both exist until the
     * atomic promotion), plus headroom.
     */
    fun requiredFreeSpaceBytes(existingInstalledBytes: Long = 0L): Long =
        byteCount.coerceAtLeast(0L) + existingInstalledBytes.coerceAtLeast(0L) +
            KITE_AI_SPACE_HEADROOM_BYTES

    /** The pinned, immutable download URL for this exact artifact. */
    fun resolveUrl(): String =
        "https://huggingface.co/$repository/resolve/$revision/$fileName"

    /** True only for the pinned URL of this manifest on an allowlisted origin. */
    fun isPinnedUrl(url: String): Boolean =
        isAllowedKiteAiDownloadUrl(url) &&
            url.substringAfter("://", "").substringAfter('/', "").contains(
                "resolve/$revision/$fileName",
            )

    companion object {
        const val DEFAULT_ALLOWED_ORIGIN = "https://huggingface.co"
        val DEFAULT_ALLOWED_ORIGINS: List<String> = listOf(DEFAULT_ALLOWED_ORIGIN)

        /** Qwen3-0.6B GGUF, Q8_0 — the owner-selected, redistributable A1 candidate. */
        val PINNED = KiteAiModelManifest(
            displayName = "Qwen3 0.6B (Q8_0)",
            fileName = "Qwen3-0.6B-Q8_0.gguf",
            repository = "Qwen/Qwen3-0.6B-GGUF",
            revision = "23749fefcc72300e3a2ad315e1317431b06b590a",
            byteCount = 639_446_688L,
            sha256 = "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031",
            license = "Apache-2.0",
            attribution = "Qwen3-0.6B-GGUF by the Qwen Team, licensed under Apache-2.0 " +
                "(https://huggingface.co/Qwen/Qwen3-0.6B-GGUF).",
        )

        /** The trusted manifest the app ships. Replaced only with a reviewed, re-pinned one. */
        val TRUSTED: KiteAiModelManifest = PINNED

        /**
         * Structural problems with a manifest; empty means safe to download under. The pinned
         * manifest must always validate — a test keeps that promise.
         */
        fun validate(manifest: KiteAiModelManifest): List<String> = buildList {
            if (manifest.fileName.isBlank() || manifest.fileName.contains('/')) {
                add("fileName must be a plain file name")
            }
            if (!Regex("[0-9a-f]{40}").matches(manifest.revision)) {
                add("revision must be a 40-char lowercase hex commit")
            }
            if (manifest.byteCount <= 0L) add("byteCount must be positive")
            if (!isSha256Hex(manifest.sha256)) add("sha256 must be 64 lowercase hex chars")
            if (manifest.license.isBlank()) add("license must be declared")
            if (manifest.allowedOrigins.isEmpty() ||
                manifest.allowedOrigins.any { !isAllowedKiteAiDownloadUrl(it) }
            ) {
                add("every allowed origin must be an allowlisted HTTPS origin")
            }
        }

        fun isSha256Hex(value: String): Boolean =
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
    }
}

/**
 * The download gate, shared by the initial request and every redirect hop: HTTPS only, host is
 * `huggingface.co` or a subdomain of `huggingface.co`/`hf.co`, default port only, no userinfo,
 * no whitespace or backslash tricks. `evilhuggingface.co` and `huggingface.co.evil.example`
 * both fail: the suffix check requires the dot boundary.
 */
fun isAllowedKiteAiDownloadUrl(url: String): Boolean {
    val clean = url.trim()
    if (clean.length != url.length || clean.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) {
        return false
    }
    val schemeEnd = clean.indexOf("://")
    if (schemeEnd <= 0) return false
    if (!clean.substring(0, schemeEnd).equals("https", ignoreCase = true)) return false
    val authority = clean.substring(schemeEnd + 3).substringBefore('/')
    if (authority.isEmpty() || authority.contains('@')) return false
    val host: String
    val port: String?
    val colon = authority.lastIndexOf(':')
    if (colon >= 0) {
        host = authority.substring(0, colon)
        port = authority.substring(colon + 1)
        if (port != "443") return false
    } else {
        host = authority
        port = null
    }
    val h = host.lowercase()
    if (h.isEmpty() || h.startsWith('.') || h.endsWith('.') || h.contains("..")) return false
    return h == "huggingface.co" || h.endsWith(".huggingface.co") || h.endsWith(".hf.co")
}

/** What the bytes on disk turned out to be, checked before any promotion. */
enum class KiteAiVerification { MATCH, BYTE_COUNT_MISMATCH, CHECKSUM_MISMATCH, MALFORMED_HASH }

/** The atomic-install contract: byte count AND SHA-256 must match the manifest exactly. */
object KiteAiModelVerification {
    fun verify(manifest: KiteAiModelManifest, observedBytes: Long, observedSha256Hex: String): KiteAiVerification {
        val hash = observedSha256Hex.trim().lowercase()
        if (hash.length != 64 || hash.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            return KiteAiVerification.MALFORMED_HASH
        }
        if (observedBytes != manifest.byteCount) return KiteAiVerification.BYTE_COUNT_MISMATCH
        if (hash != manifest.sha256.lowercase()) return KiteAiVerification.CHECKSUM_MISMATCH
        return KiteAiVerification.MATCH
    }
}

/** A model that passed verification and was atomically promoted into app-private storage. */
data class InstalledKiteAiModel(
    val revision: String,
    val sha256: String,
    val byteCount: Long,
)

/** Network kinds the download gate distinguishes. Unknown is treated like cellular: ask first. */
enum class KiteAiNetwork { WIFI, CELLULAR, NONE, UNKNOWN }

enum class KiteAiLifecycleState {
    NOT_INSTALLED, DOWNLOADING, PAUSED, VERIFYING, INSTALLED, FAILED,
}

enum class KiteAiStartResult {
    STARTED, ALREADY_INSTALLED, ALREADY_IN_PROGRESS,
    NOT_OPTED_IN, NO_NETWORK, CELLULAR_CONFIRMATION_REQUIRED, INSUFFICIENT_STORAGE,
}

enum class KiteAiFailure {
    INSUFFICIENT_STORAGE, NO_NETWORK, CELLULAR_CONFIRMATION_REQUIRED,
    BYTE_COUNT_MISMATCH, CHECKSUM_MISMATCH, MALFORMED_HASH,
    NETWORK_ERROR, HTTP_ERROR, IO_ERROR, UNKNOWN,
}

enum class KiteAiRemoveResult { REMOVED, BLOCKED_INFERENCE_ACTIVE, NOTHING_TO_REMOVE }

/**
 * The lifecycle state machine. Pure and synchronous: the platform downloader drives it with
 * progress/failure callbacks, and tests drive it with the same calls. There are no timers and
 * no background transitions — **nothing re-downloads without an explicit user action**, and
 * every state leaves normal search fully usable ([blocksNormalSearch] is always false).
 */
class KiteAiModelLifecycle(
    private val manifest: KiteAiModelManifest = KiteAiModelManifest.TRUSTED,
    initiallyInstalled: InstalledKiteAiModel? = null,
) {

    /** Explicit opt-in; off until the user turns Kite AI on in Settings. */
    var optedIn: Boolean = false
        private set

    /** Prefer Wi-Fi; cellular downloads additionally need per-start confirmation. */
    var wifiOnly: Boolean = true
        private set

    var state: KiteAiLifecycleState =
        if (initiallyInstalled != null) KiteAiLifecycleState.INSTALLED
        else KiteAiLifecycleState.NOT_INSTALLED
        private set

    /** Bytes of the in-flight (or paused/failed) temp download. Cleared on cancel/corruption. */
    var partialBytes: Long = 0L
        private set

    var failure: KiteAiFailure? = null
        private set

    /** The verified model currently installed, if any. Survives failed updates. */
    var installed: InstalledKiteAiModel? = initiallyInstalled
        private set

    /** True while the bridge holds the weights loaded for inference. */
    var inferenceActive: Boolean = false
        private set

    /** Downloading/verifying/failed never blocks ordinary search or an active trip. */
    val blocksNormalSearch: Boolean get() = false

    val progressFraction: Double
        get() = if (manifest.byteCount <= 0L) 0.0 else partialBytes.toDouble() / manifest.byteCount

    val hasUsableModel: Boolean get() = installed != null && optedIn

    fun setWifiOnly(value: Boolean) {
        wifiOnly = value
    }

    /**
     * Turning AI off cancels any active download (partial bytes discarded) and unloads the
     * model. An already-installed verified model stays on disk; turning back on does not
     * re-download what is already there.
     */
    fun setOptedIn(value: Boolean) {
        optedIn = value
        if (!value) {
            inferenceActive = false
            if (state == KiteAiLifecycleState.DOWNLOADING ||
                state == KiteAiLifecycleState.PAUSED ||
                state == KiteAiLifecycleState.VERIFYING
            ) {
                partialBytes = 0L
                failure = null
                state = if (installed != null) KiteAiLifecycleState.INSTALLED
                else KiteAiLifecycleState.NOT_INSTALLED
            }
        }
    }

    /** Free bytes needed right now; 0 when the pinned model is already installed. */
    fun freeBytesNeeded(): Long =
        if (isPinnedInstalled()) 0L
        else manifest.requiredFreeSpaceBytes(installed?.byteCount ?: 0L)

    fun isPinnedInstalled(): Boolean = installed?.revision == manifest.revision &&
        installed?.sha256 == manifest.sha256 && installed?.byteCount == manifest.byteCount

    /** Pure gate evaluation for a start/resume/retry, in the order the user experiences it. */
    fun evaluateStart(
        network: KiteAiNetwork,
        cellularConfirmed: Boolean,
        freeBytes: Long,
    ): KiteAiStartResult = when {
        !optedIn -> KiteAiStartResult.NOT_OPTED_IN
        isPinnedInstalled() -> KiteAiStartResult.ALREADY_INSTALLED
        state == KiteAiLifecycleState.DOWNLOADING ||
            state == KiteAiLifecycleState.VERIFYING -> KiteAiStartResult.ALREADY_IN_PROGRESS
        network == KiteAiNetwork.NONE -> KiteAiStartResult.NO_NETWORK
        wifiOnly && network != KiteAiNetwork.WIFI && !cellularConfirmed ->
            KiteAiStartResult.CELLULAR_CONFIRMATION_REQUIRED
        freeBytes < freeBytesNeeded() -> KiteAiStartResult.INSUFFICIENT_STORAGE
        else -> KiteAiStartResult.STARTED
    }

    /** Start, resume (from PAUSED), or retry (from FAILED). Partial bytes are kept for resume. */
    fun startDownload(
        network: KiteAiNetwork,
        cellularConfirmed: Boolean,
        freeBytes: Long,
    ): KiteAiStartResult {
        val result = evaluateStart(network, cellularConfirmed, freeBytes)
        return when (result) {
            KiteAiStartResult.STARTED -> {
                state = KiteAiLifecycleState.DOWNLOADING
                failure = null
                KiteAiStartResult.STARTED
            }
            KiteAiStartResult.NO_NETWORK -> {
                failure = KiteAiFailure.NO_NETWORK; result
            }
            KiteAiStartResult.CELLULAR_CONFIRMATION_REQUIRED -> {
                failure = KiteAiFailure.CELLULAR_CONFIRMATION_REQUIRED; result
            }
            KiteAiStartResult.INSUFFICIENT_STORAGE -> {
                failure = KiteAiFailure.INSUFFICIENT_STORAGE; result
            }
            else -> result
        }
    }

    /** Progress reports total temp bytes so far; clamped to the manifest size. */
    fun onProgress(downloadedBytesTotal: Long) {
        if (state != KiteAiLifecycleState.DOWNLOADING) return
        partialBytes = downloadedBytesTotal.coerceIn(0L, manifest.byteCount)
    }

    fun pause() {
        if (state == KiteAiLifecycleState.DOWNLOADING) state = KiteAiLifecycleState.PAUSED
    }

    /** Cancel discards the partial download; an installed working version is untouched. */
    fun cancel() {
        if (state == KiteAiLifecycleState.DOWNLOADING ||
            state == KiteAiLifecycleState.PAUSED ||
            state == KiteAiLifecycleState.VERIFYING ||
            state == KiteAiLifecycleState.FAILED
        ) {
            partialBytes = 0L
            failure = null
            state = if (installed != null) KiteAiLifecycleState.INSTALLED
            else KiteAiLifecycleState.NOT_INSTALLED
        }
    }

    /** A transport failure keeps partial bytes so an explicit retry resumes where it stopped. */
    fun failDownload(failure: KiteAiFailure) {
        this.failure = failure
        if (state == KiteAiLifecycleState.DOWNLOADING || state == KiteAiLifecycleState.PAUSED) {
            state = KiteAiLifecycleState.FAILED
        }
    }

    /** All payload bytes are down; the temp file is hashed before anything is promoted. */
    fun beginVerification(): Boolean {
        if (state != KiteAiLifecycleState.DOWNLOADING || partialBytes != manifest.byteCount) return false
        state = KiteAiLifecycleState.VERIFYING
        return true
    }

    /**
     * The atomic-install gate. On an exact match the temp file is promoted (here: recorded as
     * installed) and the partial counter clears. On any mismatch the temp file is discarded and
     * **a previously installed valid version keeps working** — the state falls back to it.
     */
    fun completeVerification(observedBytes: Long, observedSha256Hex: String): KiteAiVerification {
        if (state != KiteAiLifecycleState.VERIFYING) return KiteAiVerification.MALFORMED_HASH
        val verdict = KiteAiModelVerification.verify(manifest, observedBytes, observedSha256Hex)
        return when (verdict) {
            KiteAiVerification.MATCH -> {
                installed = InstalledKiteAiModel(manifest.revision, manifest.sha256, manifest.byteCount)
                partialBytes = 0L
                failure = null
                state = KiteAiLifecycleState.INSTALLED
                verdict
            }
            else -> {
                partialBytes = 0L
                failure = when (verdict) {
                    KiteAiVerification.BYTE_COUNT_MISMATCH -> KiteAiFailure.BYTE_COUNT_MISMATCH
                    KiteAiVerification.CHECKSUM_MISMATCH -> KiteAiFailure.CHECKSUM_MISMATCH
                    else -> KiteAiFailure.MALFORMED_HASH
                }
                state = if (installed != null) KiteAiLifecycleState.INSTALLED
                else KiteAiLifecycleState.NOT_INSTALLED
                verdict
            }
        }
    }

    fun beginInference(): Boolean {
        if (!hasUsableModel) return false
        inferenceActive = true
        return true
    }

    fun endInference() {
        inferenceActive = false
    }

    /**
     * Remove clears partial files and installed weights — but only after active inference has
     * stopped, so weights are never pulled from under a running generation. Removal is final:
     * no transition re-downloads until the user explicitly starts again.
     */
    fun removeModel(): KiteAiRemoveResult {
        if (inferenceActive) return KiteAiRemoveResult.BLOCKED_INFERENCE_ACTIVE
        val hadAnything = installed != null || partialBytes > 0L ||
            state == KiteAiLifecycleState.DOWNLOADING || state == KiteAiLifecycleState.PAUSED ||
            state == KiteAiLifecycleState.FAILED
        installed = null
        partialBytes = 0L
        failure = null
        state = KiteAiLifecycleState.NOT_INSTALLED
        return if (hadAnything) KiteAiRemoveResult.REMOVED else KiteAiRemoveResult.NOTHING_TO_REMOVE
    }
}
