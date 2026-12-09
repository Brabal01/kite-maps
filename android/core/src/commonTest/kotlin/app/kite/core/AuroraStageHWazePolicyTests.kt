package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stage H: honest Waze eligibility plus the deterministic scheduler/coalescing contract. */
class AuroraStageHWazePolicyTests {
    private fun gate() = WazeRequestGate()

    private fun WazeRequestGate.startGuided(now: Long): Long =
        assertNotNull(begin(now, enabled = true, foreground = true, visible = true, guided = true))

    @Test
    fun theUndocumentedLiveMapEndpointKeepsItsExistingSafeWindows() {
        assertEquals(90_000L, WazeRefreshPolicy.guidedIntervalMs)
        assertEquals(120_000L, WazeRefreshPolicy.browseAreaCacheMs)
        assertEquals(60_000L, WazeRefreshPolicy.failureFloorMs)
        assertEquals(120_000L, WazeRefreshPolicy.partnerPublishMs)
        assertEquals(WazeRefreshPolicy.partnerPublishMs, WazeRefreshPolicy.authorizedRefreshMs)

        // The current URL is the public live-map GeoRSS endpoint, not a partner polygon feed.
        val url = Waze.url(50.00, 14.00, 50.25, 14.25)
        assertTrue(url.startsWith("https://www.waze.com/live-map/api/georss"))
        assertFalse(url.contains("partnerhub"))
        assertEquals("https://www.waze.com/live-map/", Waze.pageURL)
    }

    @Test
    fun aSecondContextCoalescesIntoTheOneInFlightRequest() {
        val gate = gate()
        val first = gate.startGuided(1_000L)
        assertTrue(gate.inFlight)
        // A browse/cruise caller at the same moment must reuse this request, not duplicate it.
        assertNull(gate.begin(1_100L, enabled = true, foreground = true, visible = true, guided = false))
        assertTrue(gate.finish(first, 1_200L))
        assertFalse(gate.inFlight)

        assertFalse(gate.due(1_000L + WazeRefreshPolicy.guidedIntervalMs - 1, true, true, true, guided = true))
        assertTrue(gate.due(1_000L + WazeRefreshPolicy.guidedIntervalMs, true, true, true, guided = true))
        assertFalse(gate.due(1_000L + WazeRefreshPolicy.browseAreaCacheMs - 1, true, true, true, guided = false))
        assertTrue(gate.due(1_000L + WazeRefreshPolicy.browseAreaCacheMs, true, true, true, guided = false))
    }

    @Test
    fun disabledBackgroundedOrHiddenWazeNeverStartsARequest() {
        val gate = gate()
        assertFalse(gate.due(5_000L, enabled = false, foreground = true, visible = true, guided = true))
        assertFalse(gate.due(5_000L, enabled = true, foreground = false, visible = true, guided = true))
        assertFalse(gate.due(5_000L, enabled = true, foreground = true, visible = false, guided = true))
        assertNull(gate.begin(5_000L, enabled = false, foreground = true, visible = true, guided = true))

        val token = gate.startGuided(5_000L)
        assertTrue(gate.finish(token, 6_000L))
        // The setting turns off and on again: the old window still applies until a source reset.
        assertFalse(gate.due(6_000L, enabled = false, foreground = true, visible = true, guided = true))
        assertFalse(gate.due(50_000L, enabled = true, foreground = true, visible = true, guided = true))
        assertTrue(gate.due(5_000L + WazeRefreshPolicy.guidedIntervalMs, true, true, true, guided = true))
    }

    @Test
    fun retryAfterBlocksForegroundPollingUntilTheProviderDeadline() {
        val gate = gate()
        val token = gate.startGuided(10_000L)
        val wait = WazeRefreshPolicy.retryAfterMs("120")
        assertEquals(120_000L, wait)
        assertTrue(gate.finish(token, 10_000L, retryAfterMs = wait))

        assertFalse(gate.due(10_000L + 119_999L, enabled = true, foreground = true, visible = true, guided = true))
        assertTrue(gate.due(10_000L + 120_000L, enabled = true, foreground = true, visible = true, guided = true))
        assertNull(WazeRefreshPolicy.retryAfterMs("0"))
        assertNull(WazeRefreshPolicy.retryAfterMs("-5"))
        assertNull(WazeRefreshPolicy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertEquals(WazeRefreshPolicy.maxRetryAfterMs, WazeRefreshPolicy.retryAfterMs("86400"))
    }

    @Test
    fun transientFailureUsesTheExistingOneMinuteFloor() {
        val gate = gate()
        val token = gate.startGuided(20_000L)
        assertTrue(gate.finish(token, 25_000L, failed = true))
        // The failure floor never shortens the normal guided window.
        val next = maxOf(25_000L + WazeRefreshPolicy.failureFloorMs, 20_000L + WazeRefreshPolicy.guidedIntervalMs)
        assertEquals(110_000L, next)
        assertFalse(gate.due(next - 1, true, true, true, guided = true))
        assertTrue(gate.due(next, true, true, true, guided = true))
    }

    @Test
    fun aLateAnswerCannotClearANewerRequestOrOverwriteItsRetryDeadline() {
        val gate = gate()
        val old = gate.startGuided(100_000L)
        gate.invalidate()
        assertFalse(gate.isCurrent(old))
        assertFalse(gate.inFlight, "a setting/source change releases the old claim")

        gate.reset()
        val fresh = gate.startGuided(100_000L)
        assertTrue(gate.isCurrent(fresh))
        assertTrue(gate.inFlight)
        assertFalse(gate.finish(old, 101_000L, retryAfterMs = 600_000L))
        assertTrue(gate.inFlight, "the stale finish must not release the current request")
        assertTrue(gate.finish(fresh, 102_000L, retryAfterMs = 100_000L))
        assertFalse(gate.inFlight)
        assertFalse(gate.due(201_999L, true, true, true, guided = true))
        assertTrue(gate.due(202_000L, true, true, true, guided = true))
    }
}
