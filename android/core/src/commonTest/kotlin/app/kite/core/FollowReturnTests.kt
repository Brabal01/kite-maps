package app.kite.core

import kotlin.test.Test
import kotlin.test.assertEquals

class FollowReturnTests {
    @Test
    fun waitsForFixAndDoesNotInterruptOrRestartTheFlight() {
        val gate = FollowReturn()
        assertEquals(FollowReturn.Frame.FOLLOW, gate.frame(0))
        gate.request(false)
        assertEquals(FollowReturn.Frame.HOLD, gate.frame(100))
        gate.freshFix()
        assertEquals(FollowReturn.Frame.ANIMATE, gate.frame(120))
        gate.freshFix()
        assertEquals(FollowReturn.Frame.HOLD, gate.frame(719))
        assertEquals(FollowReturn.Frame.FOLLOW, gate.frame(720))
    }

    @Test
    fun reduceMotionAndManualPanSkipTheFlight() {
        val gate = FollowReturn()
        gate.request(true)
        gate.freshFix()
        assertEquals(FollowReturn.Frame.FOLLOW, gate.frame(1))
        gate.request(false)
        gate.freshFix()
        gate.frame(10)
        gate.cancel()
        assertEquals(FollowReturn.Frame.FOLLOW, gate.frame(20))
    }
}
