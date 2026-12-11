package ir.idm.app

import ir.idm.app.engine.fallbackLadder
import ir.idm.app.engine.retryWaitMillis
import org.junit.Assert.assertEquals
import org.junit.Test

/** The retry policy is pure logic, so it is pinned here instead of inside a 30s test. */
class LadderTest {

    @Test
    fun eightConnectionsStepDownToFourTwoOne() {
        assertEquals(listOf(4, 2, 1), fallbackLadder(8, adaptive = true))
    }

    @Test
    fun fourConnectionsStepDownToTwoOne() {
        assertEquals(listOf(2, 1), fallbackLadder(4, adaptive = true))
    }

    @Test
    fun aSingleConnectionHasNowhereToStep() {
        assertEquals(listOf(1), fallbackLadder(1, adaptive = true))
    }

    @Test
    fun forcedModeDoesNotClimbBackUp() {
        assertEquals(listOf(1), fallbackLadder(16, adaptive = false))
    }

    @Test
    fun retryAfterIsHonouredButClamped() {
        assertEquals(300L, retryWaitMillis(null))
        assertEquals(300L, retryWaitMillis(0L))
        assertEquals(2_000L, retryWaitMillis(2L))
        assertEquals(10_000L, retryWaitMillis(60L))
    }
}
