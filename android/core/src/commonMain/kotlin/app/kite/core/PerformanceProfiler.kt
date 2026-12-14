package app.kite.core

import kotlin.math.roundToInt

/** One redacted performance reading. Every number is measured on this device; nothing is estimated. */
data class PerformanceSnapshot(
    val mapRenderPasses: Long = 0,
    val overlayUpdates: Long = 0,
    val overlaySkippedNoOp: Long = 0,
    val snapshotBuilds: Long = 0,
    val snapshotSkippedUnchanged: Long = 0,
    val gpsFixesReceived: Long = 0,
    val gpsFixesAccepted: Long = 0,
    val networkRequestsIssued: Long = 0,
    val networkRequestsDeduplicated: Long = 0,
    val frameSamples: Int = 0,
    val frameP50Ms: Double? = null,
    val frameP95Ms: Double? = null,
    val frameMaxMs: Double? = null,
    val tickSamples: Int = 0,
    val tickP50Ms: Double? = null,
    val tickP95Ms: Double? = null,
    val tickMaxMs: Double? = null,
)

/**
 * I1: thread-safe real counters and bounded frame/tick samples. It reports only what it measured;
 * Instruments and battery numbers are device-only and deliberately never fabricated here.
 */
object PerformanceProfiler {
    const val MAX_SAMPLES = 256
    private val lock = KLock()
    private var renderPasses = 0L
    private var overlayUpdated = 0L
    private var overlaySkipped = 0L
    private var snapshotsBuilt = 0L
    private var snapshotsSkipped = 0L
    private var gpsReceived = 0L
    private var gpsAccepted = 0L
    private var networkIssued = 0L
    private var networkDeduplicated = 0L
    private val frameSamples = mutableListOf<Double>()
    private val tickSamples = mutableListOf<Double>()

    fun recordMapRenderPass() = lock.locked { renderPasses++ }
    fun recordOverlayUpdate() = lock.locked { overlayUpdated++ }
    fun recordOverlaySkippedNoOp() = lock.locked { overlaySkipped++ }
    fun recordSnapshotBuilt() = lock.locked { snapshotsBuilt++ }
    fun recordSnapshotSkippedUnchanged() = lock.locked { snapshotsSkipped++ }
    fun recordGpsReceived() = lock.locked { gpsReceived++ }
    fun recordGpsAccepted() = lock.locked { gpsAccepted++ }
    fun recordNetworkIssued() = lock.locked { networkIssued++ }
    fun recordNetworkDeduplicated() = lock.locked { networkDeduplicated++ }

    fun recordFrameMs(ms: Double) {
        if (!ms.isFinite() || ms < 0.0) return
        lock.locked { addSample(frameSamples, ms) }
    }

    fun recordTickMs(ms: Double) {
        if (!ms.isFinite() || ms < 0.0) return
        lock.locked { addSample(tickSamples, ms) }
    }

    private fun addSample(samples: MutableList<Double>, value: Double) {
        samples += value
        if (samples.size > MAX_SAMPLES) samples.removeAt(0)
    }

    fun snapshot(): PerformanceSnapshot = lock.locked {
        val frame = stats(frameSamples)
        val tick = stats(tickSamples)
        PerformanceSnapshot(
            mapRenderPasses = renderPasses,
            overlayUpdates = overlayUpdated,
            overlaySkippedNoOp = overlaySkipped,
            snapshotBuilds = snapshotsBuilt,
            snapshotSkippedUnchanged = snapshotsSkipped,
            gpsFixesReceived = gpsReceived,
            gpsFixesAccepted = gpsAccepted,
            networkRequestsIssued = networkIssued,
            networkRequestsDeduplicated = networkDeduplicated,
            frameSamples = frameSamples.size,
            frameP50Ms = frame.p50,
            frameP95Ms = frame.p95,
            frameMaxMs = frame.max,
            tickSamples = tickSamples.size,
            tickP50Ms = tick.p50,
            tickP95Ms = tick.p95,
            tickMaxMs = tick.max,
        )
    }

    private data class Stats(val p50: Double?, val p95: Double?, val max: Double?)

    private fun stats(samples: List<Double>): Stats {
        if (samples.isEmpty()) return Stats(null, null, null)
        val sorted = samples.sorted()
        fun percentile(p: Double): Double = sorted[((sorted.size - 1) * p).roundToInt().coerceIn(0, sorted.lastIndex)]
        return Stats(percentile(0.50), percentile(0.95), sorted.last())
    }

    /** Redacted, measured-only text for Diagnostics (no coordinates, no fabricated metrics). */
    fun summarize(snapshot: PerformanceSnapshot = snapshot()): String = buildString {
        append("Performance (measured on this device; no Instruments or battery estimates)\n")
        append("map render passes: ${snapshot.mapRenderPasses}\n")
        append("overlay updates: ${snapshot.overlayUpdates}, skipped no-op: ${snapshot.overlaySkippedNoOp}\n")
        append("snapshot builds: ${snapshot.snapshotBuilds}, skipped unchanged: ${snapshot.snapshotSkippedUnchanged}\n")
        append("GPS fixes received: ${snapshot.gpsFixesReceived}, accepted: ${snapshot.gpsFixesAccepted}\n")
        append("network requests issued: ${snapshot.networkRequestsIssued}, deduplicated: ${snapshot.networkRequestsDeduplicated}\n")
        fun ms(v: Double?) = v?.let { fmt("%.1f", it) } ?: "n/a"
        append("frame ms p50/p95/max: ${ms(snapshot.frameP50Ms)}/${ms(snapshot.frameP95Ms)}/${ms(snapshot.frameMaxMs)} " +
            "(samples ${snapshot.frameSamples})\n")
        append("render tick ms p50/p95/max: ${ms(snapshot.tickP50Ms)}/${ms(snapshot.tickP95Ms)}/${ms(snapshot.tickMaxMs)} " +
            "(samples ${snapshot.tickSamples})")
    }

    /** Test seam only; production never resets measurements mid-session. */
    fun reset() = lock.locked {
        renderPasses = 0; overlayUpdated = 0; overlaySkipped = 0
        snapshotsBuilt = 0; snapshotsSkipped = 0
        gpsReceived = 0; gpsAccepted = 0
        networkIssued = 0; networkDeduplicated = 0
        frameSamples.clear(); tickSamples.clear()
    }
}

/**
 * I1 key guard for overlay layers: identical keys are a skipped no-op, a changed key is one real
 * update. The benchmark replays the same route/camera/GPS ticks through this exact class.
 */
class OverlayKeyGuard {
    private val lock = KLock()
    private val keys = mutableMapOf<String, String>()

    fun needsUpdate(layer: String, key: String): Boolean = lock.locked {
        if (keys[layer] == key) {
            PerformanceProfiler.recordOverlaySkippedNoOp()
            false
        } else {
            keys[layer] = key
            PerformanceProfiler.recordOverlayUpdate()
            true
        }
    }

    fun forget(layer: String) = lock.locked { keys.remove(layer) }
    fun clear() = lock.locked { keys.clear() }
}
