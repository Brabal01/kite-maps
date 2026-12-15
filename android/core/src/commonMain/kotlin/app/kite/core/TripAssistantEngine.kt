package app.kite.core

/**
 * A1 Part 2 (KITE_NEON_MUSE_V2): engine selection, device capability facts, model-JSON
 * extraction, and the coordinator that wires prompt building → inference bridge → strict
 * validation → honest degradation to the deterministic rules path.
 *
 * Pure and platform-free: the native bridges (llama.cpp / Apple Foundation Models, Part 2
 * iosMain + Swift) only supply [KiteAiDeviceCapabilities] facts and raw model text. Every
 * decision — which engine may run, whether a language is supported, when to fall back — is
 * made here so it is unit-testable on the JVM with a mock bridge (tests only).
 */

/** The user's engine preference. Persisted by name; unknown values fall back to AUTO_LOCAL. */
enum class KiteAiEngine(val key: String) {
    AUTO_LOCAL("auto_local"),
    DOWNLOADED_LLAMA("downloaded_llama"),
    APPLE_FOUNDATION("apple_foundation"),
    OFF("off");

    companion object {
        fun of(value: String?): KiteAiEngine? =
            entries.firstOrNull {
                it.key.equals(value?.trim(), ignoreCase = true) ||
                    it.name.equals(value?.trim(), ignoreCase = true)
            } ?: AUTO_LOCAL.takeIf { value.isNullOrBlank() }
    }
}

/**
 * Everything selection needs to know about this device, supplied by the platform bridge.
 * Carries capabilities only — never identifiers, addresses, or usage data.
 *
 * [appleFoundationAvailable] mirrors `SystemLanguageModel.default.availability == .available`
 * (eligible device with Apple Intelligence actually ready), evaluated independently from
 * [appleFoundationLanguageSupported] for the requested language. An iPhone 14 without Apple
 * Intelligence reports available=false on every OS version; assuming the model exists from
 * the OS version alone would be a silent cloud fallback waiting to happen — there is none.
 */
data class KiteAiDeviceCapabilities(
    val osMajorVersion: Int,
    val osMinorVersion: Int = 0,
    val downloadedModelInstalled: Boolean = false,
    val downloadedModelReady: Boolean = false,
    val appleFoundationAvailable: Boolean = false,
    val appleFoundationLanguageSupported: Boolean = false,
    val privateMode: Boolean = false,
) {
    /** llama.xcframework (b13331) requires iOS 16.4; the app floor stays 16.0. */
    val supportsDownloadedRuntime: Boolean
        get() = osMajorVersion > 16 || (osMajorVersion == 16 && osMinorVersion >= 4)

    val supportsAppleFoundation: Boolean
        get() = appleFoundationAvailable && appleFoundationLanguageSupported

    companion object {
        /** Nothing available anywhere (e.g. Android stub bridge). */
        fun unavailable(privateMode: Boolean = false): KiteAiDeviceCapabilities =
            KiteAiDeviceCapabilities(osMajorVersion = 0, privateMode = privateMode)
    }
}

sealed interface KiteAiEngineSelection {
    data class Selected(val engine: KiteAiEngine) : KiteAiEngineSelection
    data class Degraded(val reason: TripAssistantDegradation) : KiteAiEngineSelection
}

/**
 * The availability matrix in one place:
 * - private mode stands down before anything else;
 * - explicit OFF never runs a model;
 * - the downloaded model needs a verified install **and** iOS 16.4+ runtime support;
 * - Apple Foundation Models needs availability **and** per-language support, each checked
 *   independently (unsupported language degrades as UNSUPPORTED_LANGUAGE, not silently);
 * - AUTO_LOCAL prefers the downloaded model (works on iPhone 14 without Apple Intelligence)
 *   and only then Apple Foundation Models. There is no network/cloud branch anywhere.
 */
object KiteAiEngineSelector {

    fun select(preference: KiteAiEngine, caps: KiteAiDeviceCapabilities): KiteAiEngineSelection {
        if (caps.privateMode) {
            return KiteAiEngineSelection.Degraded(TripAssistantDegradation.PRIVATE_MODE)
        }
        fun llama(): KiteAiEngineSelection = when {
            caps.downloadedModelReady && caps.supportsDownloadedRuntime ->
                KiteAiEngineSelection.Selected(KiteAiEngine.DOWNLOADED_LLAMA)
            else -> KiteAiEngineSelection.Degraded(TripAssistantDegradation.MODEL_NOT_READY)
        }
        fun apple(): KiteAiEngineSelection = when {
            caps.appleFoundationAvailable && caps.appleFoundationLanguageSupported ->
                KiteAiEngineSelection.Selected(KiteAiEngine.APPLE_FOUNDATION)
            caps.appleFoundationAvailable ->
                KiteAiEngineSelection.Degraded(TripAssistantDegradation.UNSUPPORTED_LANGUAGE)
            else -> KiteAiEngineSelection.Degraded(TripAssistantDegradation.MODEL_NOT_READY)
        }
        return when (preference) {
            KiteAiEngine.OFF -> KiteAiEngineSelection.Degraded(TripAssistantDegradation.MODEL_NOT_READY)
            KiteAiEngine.DOWNLOADED_LLAMA -> llama()
            KiteAiEngine.APPLE_FOUNDATION -> apple()
            KiteAiEngine.AUTO_LOCAL -> {
                val first = llama()
                if (first is KiteAiEngineSelection.Selected) first else apple()
            }
        }
    }
}

/** Download snapshot exchanged with the native store, mirroring [KiteAiModelLifecycle] state. */
data class KiteAiDownloadSnapshot(
    val state: KiteAiLifecycleState,
    val downloadedBytes: Long,
    val byteCount: Long,
    val failure: KiteAiFailure? = null,
    val installed: Boolean = false,
) {
    val progressFraction: Double
        get() = if (byteCount <= 0L) 0.0 else downloadedBytes.toDouble() / byteCount
}

/** Cancellation handle for one in-flight generation. */
fun interface TripAssistantCancelToken {
    fun cancel()
}

/**
 * The inference contract the platform bridges implement. Production implementations live in
 * iosMain/Swift (llama.cpp, Foundation Models) and androidMain (unavailable stub); tests use
 * a mock. `completion` receives the raw model text, or null on any failure — the coordinator
 * turns null into the deterministic rules path, never into an error screen.
 */
interface TripAssistantInferenceBridge {
    fun generate(
        engine: KiteAiEngine,
        prompt: String,
        maxTokens: Int,
        timeoutMs: Long,
        generation: Long,
        completion: (String?) -> Unit,
    ): TripAssistantCancelToken?
}

data class TripAssistantRunInput(
    val query: String,
    val language: String? = null,
    val preference: KiteAiEngine = KiteAiEngine.AUTO_LOCAL,
    val capabilities: KiteAiDeviceCapabilities,
    val routeFacts: List<TripAssistantRouteFact> = emptyList(),
    val hasActiveTrip: Boolean = false,
    val availableSymbols: Set<SymbolicPlace> = setOf(SymbolicPlace.CURRENT_LOCATION),
    val nowMillis: Long = 0L,
    val timeZoneId: String = kotlinx.datetime.TimeZone.currentSystemDefault().id,
    val hasHome: Boolean = true,
    val hasWork: Boolean = true,
)

/**
 * Extracts the single JSON object from raw model output: strips `<think>…</think>` blocks
 * (terminated or not), Markdown code fences, and surrounding prose, then returns the first
 * brace-balanced object respecting string literals. Returns null when there is no complete
 * object — the caller degrades to rules instead of guessing.
 */
object TripAssistantJsonExtraction {

    fun extract(raw: String): String? {
        var text = stripThinkBlocks(raw)
        text = stripCodeFences(text)
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                inString && escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                inString && c == '"' -> inString = false
                !inString && c == '"' -> inString = true
                !inString && c == '{' -> depth++
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun stripThinkBlocks(raw: String): String {
        val out = StringBuilder(raw.length)
        var rest = raw
        while (true) {
            val open = rest.indexOf("<think>")
            if (open < 0) {
                out.append(rest)
                return out.toString()
            }
            out.append(rest, 0, open)
            val close = rest.indexOf("</think>", startIndex = open)
            if (close < 0) return out.toString() // unterminated think: drop the remainder
            rest = rest.substring(close + "</think>".length)
        }
    }

    private fun stripCodeFences(text: String): String {
        // Handles the common shapes: ```json … ```, ``` … ```, or fences around prose.
        val lines = text.lines().filter { line ->
            val t = line.trim()
            !(t.startsWith("```"))
        }
        return lines.joinToString("\n")
    }
}

/**
 * Orchestrates one assistant job end to end:
 * opt-in/private gate (via capabilities) → engine selection → prompt → bridge →
 * JSON extraction → strict validation → generation guard. Every model-path failure
 * (unavailable engine, null/failed inference, unextractable or invalid JSON) degrades to the
 * deterministic [TripAssistantRules] answer, labeled standard search/shortcuts — the user's
 * query is never lost and the active trip is never touched by a proposal.
 */
class TripAssistantCoordinator(
    private val bridge: TripAssistantInferenceBridge?,
    private val session: TripAssistantSession = TripAssistantSession(),
    private val maxTokens: Int = 256,
    private val timeoutMs: Long = 30_000L,
) {

    private var activeCancel: TripAssistantCancelToken? = null

    /** Cancels the in-flight job and invalidates its generation so a late answer is ignored. */
    fun cancelCurrent() {
        activeCancel?.cancel()
        activeCancel = null
        session.onQueryChanged()
    }

    fun run(input: TripAssistantRunInput, completion: (TripAssistantResult) -> Unit) {
        val generation = session.beginJob(input.query, input.language)
        session.privateMode = input.capabilities.privateMode

        fun rulesFallback(): TripAssistantResult = TripAssistantRules.parse(
            TripAssistantRuleInput(
                query = input.query,
                nowMillis = input.nowMillis,
                timeZoneId = input.timeZoneId,
                hasHome = input.hasHome,
                hasWork = input.hasWork,
                generation = generation,
            ),
        )

        val engineBridge = bridge
        if (engineBridge == null) {
            completion(rulesFallback())
            return
        }
        val selected = when (val s = KiteAiEngineSelector.select(input.preference, input.capabilities)) {
            is KiteAiEngineSelection.Selected -> s.engine
            is KiteAiEngineSelection.Degraded -> {
                completion(rulesFallback())
                return
            }
        }

        val prompt = TripAssistantPromptBuilder.build(
            TripAssistantPromptInput(
                userQuery = input.query,
                language = input.language,
                availableSymbols = input.availableSymbols,
                routeFacts = input.routeFacts,
                hasActiveTrip = input.hasActiveTrip,
            ),
        )

        val token = engineBridge.generate(selected, prompt.text, maxTokens, timeoutMs, generation) { raw ->
            if (!session.guard.accepts(generation)) {
                completion(session.degrade(TripAssistantDegradation.STALE_GENERATION, generation))
                return@generate
            }
            if (raw == null) {
                completion(rulesFallback())
                return@generate
            }
            val json = TripAssistantJsonExtraction.extract(raw)
            if (json == null) {
                completion(rulesFallback())
                return@generate
            }
            when (val outcome = session.acceptModelOutput(generation, json, input.nowMillis)) {
                is TripAssistantSessionOutcome.Accepted -> completion(outcome.result)
                is TripAssistantSessionOutcome.Rejected -> completion(rulesFallback())
                is TripAssistantSessionOutcome.Degraded -> completion(outcome.result)
            }
        }
        activeCancel = token
    }
}
