package app.kite.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GpsFilterTests {
    private val base = GpsSample(49.5900, 17.2500, 8.0, 0L)

    private fun at(dLat: Double, accuracy: Double = 8.0, ms: Long = 1_000L, fromGps: Boolean = true) =
        GpsFilter.accept(base, GpsSample(49.5900 + dLat, 17.2500, accuracy, ms), fromGps)

    @Test fun firstFixIsAccepted() {
        assertTrue(GpsFilter.accept(null, base, true))
    }

    @Test fun aNormalStepIsAccepted() {
        assertTrue(at(0.0002)) // ~22 m in 1 s
    }

    @Test fun oppositePavementIsNotRejected() {
        assertTrue(at(0.00018, accuracy = 18.0)) // ~20 m, a normal GPS spread across a street
    }

    @Test fun impossibleTeleportIsDropped() {
        assertFalse(at(0.0040)) // ~445 m in 1 s
    }

    @Test fun silenceAllowsALegitimateJump() {
        assertTrue(at(0.0040, ms = 20_000L))
    }

    @Test fun oneOffDegradedDriftIsDroppedButRecoveryWorks() {
        assertFalse(at(0.0006, accuracy = 90.0)) // ~67 m with 90 m accuracy after an 8 m fix
        // The next good fix 30 m from the last accepted one is a normal walk and must come through.
        assertTrue(GpsFilter.accept(base, GpsSample(49.59027, 17.2500, 10.0, 2_000L), true))
    }

    @Test fun worseCachedFixDoesNotOverwriteAPreciseOne() {
        assertFalse(at(0.0001, accuracy = 30.0, fromGps = false))
        assertTrue(at(0.0001, accuracy = 30.0, ms = 12_000L, fromGps = false))
    }

    @Test fun anOlderMeasurementNeverMovesBackwards() {
        assertFalse(GpsFilter.accept(GpsSample(49.5900, 17.2500, 8.0, 20_000L), GpsSample(49.5899, 17.2500, 8.0, 10_000L), true))
        // A sub-5 s clock jitter is still a live measurement, not a cold-start cache.
        assertTrue(GpsFilter.accept(GpsSample(49.5900, 17.2500, 8.0, 20_000L), GpsSample(49.5900, 17.2500, 8.0, 18_000L), true))
    }
}
