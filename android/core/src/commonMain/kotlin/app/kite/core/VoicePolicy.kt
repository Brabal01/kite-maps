package app.kite.core

/**
 * D10: how often turn guidance speaks. Stages mirror the navigator's spoken stages:
 * 1 = far, 2 = near, 3 = now. [BRIEF] is the final cue only, [NORMAL] near + now,
 * [DETAILED] far + near + now.
 */
enum class VoiceFrequency(val key: String) {
    BRIEF("brief"),
    NORMAL("normal"),
    DETAILED("detailed");

    companion object {
        fun of(value: String?): VoiceFrequency =
            entries.firstOrNull { it.key.equals(value?.trim(), ignoreCase = true) } ?: NORMAL
    }
}

/** D10: spoken volume multiplier handed to the platform speech engines. */
enum class VoiceVolume(val key: String, val volume: Float) {
    QUIET("quiet", 0.55f),
    NORMAL("normal", 0.85f),
    LOUD("loud", 1.0f);

    companion object {
        fun of(value: String?): VoiceVolume =
            entries.firstOrNull { it.key.equals(value?.trim(), ignoreCase = true) } ?: NORMAL
    }
}

object VoicePromptPolicy {
    /** Whether [stage] (1 far, 2 near, 3 now) may be spoken at [frequency]. Alerts are exempt. */
    fun stageAllowed(frequency: VoiceFrequency, stage: Int): Boolean = when (frequency) {
        VoiceFrequency.BRIEF -> stage >= 3
        VoiceFrequency.NORMAL -> stage >= 2
        VoiceFrequency.DETAILED -> stage >= 1
    }

    /**
     * Localized "in <distance>" lead-in. Czech uses Czech distance wording
     * ("Za 250 metrů"), never a mix like "Za 250 meters".
     */
    fun inDistance(meters: Double, czech: Boolean, englishDistance: String): String =
        if (czech) "Za ${LaneGuidance.spokenDistanceCz(meters.coerceAtLeast(0.0))}" else "In $englishDistance"
}

/** D10 prompt stages. CONTINUE is its own prompt kind — never aliased to FAR. */
enum class PromptStage { FAR, NEAR, NOW, CONTINUE }

/**
 * D10 prompt deduplication (pure core). One prompt per (route generation, maneuver
 * index, stage) keyed by a data-class key — no packed-integer collisions are possible.
 * Previewing another maneuver never speaks or consumes the live prompt, a phone-call
 * interruption leaves the prompt unmarked (speakable at the next stage, never stale),
 * a reroute (new generation) starts clean, and pause/resume never clears marks — so a
 * prompt due during pause is never re-spoken stale on resume. Alerts bypass this
 * entirely (they are not turn stages); the caller gates them by voice mode/pause state.
 */
class PromptDeduplicator {
    private data class Key(val generation: Long, val maneuverIndex: Int, val stage: PromptStage)

    private var generation: Long = Long.MIN_VALUE
    private val spoken = mutableSetOf<Key>()

    /** True the first time this exact prompt identity is presented; false after. */
    fun tryMark(generation: Long, maneuverIndex: Int, stage: PromptStage): Boolean {
        if (generation != this.generation) {
            this.generation = generation
            spoken.clear()
        }
        if (maneuverIndex < 0) return false
        return spoken.add(Key(generation, maneuverIndex, stage))
    }

    fun hasSpoken(generation: Long, maneuverIndex: Int, stage: PromptStage): Boolean =
        generation == this.generation && Key(generation, maneuverIndex, stage) in spoken

    fun reset() {
        generation = Long.MIN_VALUE
        spoken.clear()
    }
}
