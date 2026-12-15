package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A1 Part 2 core logic: engine-selection availability matrix, JSON extraction/sanitization,
 * and the coordinator driven by a test-only mock bridge. No mock exists in production code.
 */
class KiteAiEngineSelectionTests {

    private fun caps(
        major: Int = 17, minor: Int = 0,
        llamaReady: Boolean = false,
        appleAvailable: Boolean = false,
        appleLanguage: Boolean = false,
        privateMode: Boolean = false,
    ) = KiteAiDeviceCapabilities(
        osMajorVersion = major,
        osMinorVersion = minor,
        downloadedModelInstalled = llamaReady,
        downloadedModelReady = llamaReady,
        appleFoundationAvailable = appleAvailable,
        appleFoundationLanguageSupported = appleLanguage,
        privateMode = privateMode,
    )

    private fun selected(pref: KiteAiEngine, c: KiteAiDeviceCapabilities): KiteAiEngine? =
        (KiteAiEngineSelector.select(pref, c) as? KiteAiEngineSelection.Selected)?.engine

    private fun degraded(pref: KiteAiEngine, c: KiteAiDeviceCapabilities): TripAssistantDegradation? =
        (KiteAiEngineSelector.select(pref, c) as? KiteAiEngineSelection.Degraded)?.reason

    @Test fun iosBelowLlamaRuntimeFloorCannotUseDownloadedModel() {
        // llama.xcframework MinimumOSVersion is 16.4; the app floor remains iOS 16.0.
        assertEquals(
            TripAssistantDegradation.MODEL_NOT_READY,
            degraded(KiteAiEngine.DOWNLOADED_LLAMA, caps(major = 16, minor = 0, llamaReady = true)),
        )
        assertEquals(
            TripAssistantDegradation.MODEL_NOT_READY,
            degraded(KiteAiEngine.DOWNLOADED_LLAMA, caps(major = 16, minor = 3, llamaReady = true)),
        )
        assertEquals(
            KiteAiEngine.DOWNLOADED_LLAMA,
            selected(KiteAiEngine.DOWNLOADED_LLAMA, caps(major = 16, minor = 4, llamaReady = true)),
        )
        assertEquals(
            KiteAiEngine.DOWNLOADED_LLAMA,
            selected(KiteAiEngine.DOWNLOADED_LLAMA, caps(major = 17, llamaReady = true)),
        )
    }

    @Test fun iphone14WithoutAppleIntelligenceUsesDownloadedModelOnly() {
        // iPhone 14 (no Apple Intelligence): Foundation Models reports unavailable at any OS.
        val ready = caps(major = 26, llamaReady = true, appleAvailable = false)
        assertEquals(KiteAiEngine.DOWNLOADED_LLAMA, selected(KiteAiEngine.AUTO_LOCAL, ready))
        assertEquals(
            TripAssistantDegradation.MODEL_NOT_READY,
            degraded(KiteAiEngine.APPLE_FOUNDATION, ready),
        )
        val bare = caps(major = 26, llamaReady = false, appleAvailable = false)
        assertEquals(TripAssistantDegradation.MODEL_NOT_READY, degraded(KiteAiEngine.AUTO_LOCAL, bare))
    }

    @Test fun appleIntelligenceReadyButUnsupportedLanguageDegradesHonestly() {
        val caps = caps(major = 26, appleAvailable = true, appleLanguage = false)
        assertEquals(
            TripAssistantDegradation.UNSUPPORTED_LANGUAGE,
            degraded(KiteAiEngine.APPLE_FOUNDATION, caps),
        )
        // AUTO falls through to… nothing else exists here, so it degrades the same way rather
        // than silently picking an engine that cannot serve the language.
        assertEquals(TripAssistantDegradation.UNSUPPORTED_LANGUAGE, degraded(KiteAiEngine.AUTO_LOCAL, caps))
        // …but with the downloaded model ready, AUTO uses it (llama first).
        val withLlama = caps.copy(downloadedModelInstalled = true, downloadedModelReady = true)
        assertEquals(KiteAiEngine.DOWNLOADED_LLAMA, selected(KiteAiEngine.AUTO_LOCAL, withLlama))
    }

    @Test fun appleIntelligenceReadyAndSupportedIsSelectedByAutoWhenNoDownload() {
        val caps = caps(major = 26, appleAvailable = true, appleLanguage = true)
        assertEquals(KiteAiEngine.APPLE_FOUNDATION, selected(KiteAiEngine.AUTO_LOCAL, caps))
        assertEquals(KiteAiEngine.APPLE_FOUNDATION, selected(KiteAiEngine.APPLE_FOUNDATION, caps))
    }

    @Test fun explicitDownloadedPreferenceNeverFallsThroughToApple() {
        val caps = caps(major = 26, llamaReady = false, appleAvailable = true, appleLanguage = true)
        assertEquals(
            TripAssistantDegradation.MODEL_NOT_READY,
            degraded(KiteAiEngine.DOWNLOADED_LLAMA, caps),
        )
    }

    @Test fun offAndPrivateModeNeverSelectAnEngine() {
        val ready = caps(major = 26, llamaReady = true, appleAvailable = true, appleLanguage = true)
        assertEquals(TripAssistantDegradation.MODEL_NOT_READY, degraded(KiteAiEngine.OFF, ready))

        val priv = ready.copy(privateMode = true)
        for (pref in KiteAiEngine.entries) {
            assertEquals(TripAssistantDegradation.PRIVATE_MODE, degraded(pref, priv), pref.name)
        }
    }

    @Test fun installedButNotReadyDoesNotCountAsReady() {
        val caps = KiteAiDeviceCapabilities(
            osMajorVersion = 17,
            downloadedModelInstalled = true,
            downloadedModelReady = false,
        )
        assertEquals(
            TripAssistantDegradation.MODEL_NOT_READY,
            degraded(KiteAiEngine.DOWNLOADED_LLAMA, caps),
        )
    }

    @Test fun engineKeysRoundTripNamesAndKeys() {
        assertEquals(KiteAiEngine.AUTO_LOCAL, KiteAiEngine.of("auto_local"))
        assertEquals(KiteAiEngine.DOWNLOADED_LLAMA, KiteAiEngine.of("DOWNLOADED_LLAMA"))
        assertEquals(KiteAiEngine.APPLE_FOUNDATION, KiteAiEngine.of("Apple_Foundation"))
        assertEquals(KiteAiEngine.OFF, KiteAiEngine.of("off"))
        assertEquals(KiteAiEngine.AUTO_LOCAL, KiteAiEngine.of(null))
        assertNull(KiteAiEngine.of("carrier_pigeon"))
    }
}

class TripAssistantJsonExtractionTests {

    @Test fun plainJsonPassesThrough() {
        assertEquals(
            """{"intent":"fallback"}""",
            TripAssistantJsonExtraction.extract("""{"intent":"fallback"}"""),
        )
    }

    @Test fun thinkBlocksAndFencesAreStripped() {
        val raw = "<think>\nreasoning with {braces} and \"quotes\"\n</think>\n\n" +
            "```json\n{\"intent\":\"clarify\",\"clarification_question\":\"Where?\"}\n```"
        assertEquals(
            """{"intent":"clarify","clarification_question":"Where?"}""",
            TripAssistantJsonExtraction.extract(raw),
        )
    }

    @Test fun proseAroundJsonIsTrimmed() {
        val raw = "Here is the result: {\"intent\":\"fallback\"} hope that helps"
        assertEquals("""{"intent":"fallback"}""", TripAssistantJsonExtraction.extract(raw))
    }

    @Test fun bracesInsideStringsDoNotEndTheObjectEarly() {
        val raw = """{"intent":"plan_trip","destination_text":"Cafe } not the end {"}"""
        assertEquals(raw, TripAssistantJsonExtraction.extract(raw))
    }

    @Test fun unterminatedThinkOrMissingObjectYieldsNull() {
        assertNull(TripAssistantJsonExtraction.extract("<think>still thinking"))
        assertNull(TripAssistantJsonExtraction.extract("no json here"))
        assertNull(TripAssistantJsonExtraction.extract("""{"intent":"fallback""""))
        assertNull(TripAssistantJsonExtraction.extract(""))
    }
}

/** Test-only mock bridge: records calls, answers synchronously unless [holdCompletion]. */
private class MockBridge(
    var answer: String? = null,
    var holdCompletion: Boolean = false,
) : TripAssistantInferenceBridge {
    var calls = 0
    var lastEngine: KiteAiEngine? = null
    var lastPrompt: String? = null
    var lastGeneration: Long = -1
    var lastMaxTokens: Int = -1
    var lastTimeoutMs: Long = -1
    var cancelled = false
    private var pending: ((String?) -> Unit)? = null

    override fun generate(
        engine: KiteAiEngine,
        prompt: String,
        maxTokens: Int,
        timeoutMs: Long,
        generation: Long,
        completion: (String?) -> Unit,
    ): TripAssistantCancelToken? {
        calls++
        lastEngine = engine
        lastPrompt = prompt
        lastGeneration = generation
        lastMaxTokens = maxTokens
        lastTimeoutMs = timeoutMs
        if (holdCompletion) {
            pending = completion
            return TripAssistantCancelToken { cancelled = true }
        }
        completion(answer)
        return TripAssistantCancelToken { cancelled = true }
    }

    fun completeLate() {
        pending?.invoke(answer)
        pending = null
    }
}

class TripAssistantCoordinatorTests {

    private val llamaReady = KiteAiDeviceCapabilities(
        osMajorVersion = 17,
        downloadedModelInstalled = true,
        downloadedModelReady = true,
    )

    private fun runSync(
        bridge: MockBridge?,
        query: String = "Drive home via a pharmacy, avoid tolls",
        pref: KiteAiEngine = KiteAiEngine.AUTO_LOCAL,
        caps: KiteAiDeviceCapabilities = llamaReady,
    ): TripAssistantResult {
        var out: TripAssistantResult? = null
        TripAssistantCoordinator(bridge).run(
            TripAssistantRunInput(query = query, language = "en", preference = pref, capabilities = caps),
        ) { out = it }
        return out ?: error("coordinator never completed")
    }

    @Test fun validModelJsonFlowProducesModelResult() {
        val bridge = MockBridge(
            answer = """{"intent":"plan_trip","destination_symbol":"home","via_texts":["pharmacy"],"avoid_tolls":true}""",
        )
        val result = runSync(bridge)
        assertEquals(1, bridge.calls)
        assertEquals(KiteAiEngine.DOWNLOADED_LLAMA, bridge.lastEngine)
        assertTrue(bridge.lastPrompt!!.contains(TripAssistantPromptBuilder.NON_THINKING_PREFILL))
        assertEquals(TripAssistantIntent.PLAN_TRIP, result.intent)
        assertEquals(TripAssistantSource.MODEL, result.source)
        assertEquals("On-device model", result.provenanceLabel)
        assertEquals(SymbolicPlace.HOME, result.plan?.destinationSymbol)
    }

    @Test fun thinkAndFenceWrappedModelJsonIsAccepted() {
        val bridge = MockBridge(
            answer = "<think>checking</think>\n```json\n{\"intent\":\"fallback\"}\n```",
        )
        val result = runSync(bridge)
        assertEquals(TripAssistantSource.MODEL, result.source)
        assertEquals(TripAssistantIntent.FALLBACK, result.intent)
    }

    @Test fun invalidModelJsonDegradesToLabeledRules() {
        val bridge = MockBridge(answer = """{"intent":"plan_trip","destination_text":"Brno","command":"go"}""")
        val result = runSync(bridge)
        assertEquals(TripAssistantSource.RULES, result.source)
        assertEquals("Standard search / shortcuts", result.provenanceLabel)
        assertEquals(TripAssistantIntent.PLAN_TRIP, result.intent) // rules still understood the query
        assertEquals(SymbolicPlace.HOME, result.plan?.destinationSymbol)
    }

    @Test fun nullOrMalformedBridgeAnswersDegradeToRules() {
        val nullBridge = MockBridge(answer = null)
        val fromNull = runSync(nullBridge)
        assertEquals(TripAssistantSource.RULES, fromNull.source)

        val junkBridge = MockBridge(answer = "I cannot do that")
        val fromJunk = runSync(junkBridge)
        assertEquals(TripAssistantSource.RULES, fromJunk.source)
        assertEquals(TripAssistantIntent.PLAN_TRIP, fromJunk.intent)
    }

    @Test fun unavailableEngineNeverCallsTheBridge() {
        val bridge = MockBridge(answer = """{"intent":"fallback"}""")
        val result = runSync(bridge, caps = KiteAiDeviceCapabilities.unavailable())
        assertEquals(0, bridge.calls)
        assertEquals(TripAssistantSource.RULES, result.source)
    }

    @Test fun privateModeNeverCallsTheBridgeButRulesStillAnswer() {
        val bridge = MockBridge(answer = """{"intent":"fallback"}""")
        val result = runSync(bridge, caps = llamaReady.copy(privateMode = true))
        assertEquals(0, bridge.calls)
        assertEquals(TripAssistantSource.RULES, result.source)
        assertEquals(TripAssistantIntent.PLAN_TRIP, result.intent)
    }

    @Test fun explicitApplePreferenceUnsupportedLanguageSkipsBridge() {
        val bridge = MockBridge(answer = """{"intent":"fallback"}""")
        val caps = KiteAiDeviceCapabilities(
            osMajorVersion = 26,
            appleFoundationAvailable = true,
            appleFoundationLanguageSupported = false,
        )
        val result = runSync(bridge, pref = KiteAiEngine.APPLE_FOUNDATION, caps = caps)
        assertEquals(0, bridge.calls)
        assertEquals(TripAssistantSource.RULES, result.source)
    }

    @Test fun appleEngineIsPassedThroughWhenReady() {
        val bridge = MockBridge(answer = """{"intent":"fallback"}""")
        val caps = KiteAiDeviceCapabilities(
            osMajorVersion = 26,
            appleFoundationAvailable = true,
            appleFoundationLanguageSupported = true,
        )
        runSync(bridge, caps = caps)
        assertEquals(KiteAiEngine.APPLE_FOUNDATION, bridge.lastEngine)
        assertEquals(256, bridge.lastMaxTokens)
        assertEquals(30_000L, bridge.lastTimeoutMs)
    }

    @Test fun cancellationInvalidatesGenerationAndLateAnswerDegradesStale() {
        val bridge = MockBridge(
            answer = """{"intent":"plan_trip","destination_symbol":"home"}""",
            holdCompletion = true,
        )
        val coordinator = TripAssistantCoordinator(bridge)
        var out: TripAssistantResult? = null
        coordinator.run(
            TripAssistantRunInput(
                query = "Drive home", language = "en", capabilities = llamaReady,
            ),
        ) { out = it }
        assertNull(out)
        coordinator.cancelCurrent()
        assertTrue(bridge.cancelled)
        bridge.completeLate()
        val result = out ?: error("late completion dropped")
        assertEquals(TripAssistantIntent.FALLBACK, result.intent)
        assertEquals(TripAssistantDegradation.STALE_GENERATION, result.degradation)
        assertEquals("Drive home", result.preservedQuery)
        assertTrue(result.keepsActiveTrip)
    }

    @Test fun noBridgeAtAllStillAnswersWithRules() {
        var out: TripAssistantResult? = null
        TripAssistantCoordinator(null).run(
            TripAssistantRunInput(
                query = "Coffee on my route, under 5 extra minutes",
                language = "en",
                capabilities = llamaReady,
            ),
        ) { out = it }
        val result = out ?: error("no completion")
        assertEquals(TripAssistantIntent.FIND_ALONG_ROUTE, result.intent)
        assertEquals(AlongRouteCategory.COFFEE, result.plan?.category)
        assertEquals(TripAssistantSource.RULES, result.source)
    }
}
