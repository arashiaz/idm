package ir.idm.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * JUnit mirror of the deterministic parts of `CoreSelfTest`, so Android Studio and
 * CI report results in the usual way. `CoreSelfTest` stays as the dependency-free
 * runner used by `scripts/verify-core.sh`.
 */
class ControllerTest {

    private fun simulateThroughput(
        controller: AdaptiveConcurrencyController,
        lengthBytes: Long,
        perConnectionRate: Double,
        linkCapacity: Double? = null,
        windowNanos: Long = 300_000_000L,
    ): Double {
        val windowSeconds = windowNanos / 1_000_000_000.0
        var downloaded = 0L
        var elapsed = 0.0
        var window = 0
        while (downloaded < lengthBytes && window < 400) {
            var rate = controller.targetConnections * perConnectionRate
            if (linkCapacity != null) rate = minOf(rate, linkCapacity)
            val bytes = minOf((rate * windowSeconds).toLong(), lengthBytes - downloaded)
            downloaded += bytes
            elapsed += windowSeconds
            window += 1
            if (downloaded >= lengthBytes) break
            controller.tick(bytes / windowSeconds, window * windowNanos)
        }
        return elapsed
    }

    @Test
    fun `starts at three connections and never exceeds the cap`() {
        val controller = AdaptiveConcurrencyController(maxConnections = 8, maxAvailableConnections = 2)
        assertEquals(2, controller.cap)
        assertTrue(controller.targetConnections <= 2)
        repeat(20) { controller.tick(1_000_000.0, it * 400_000_000L) }
        assertTrue(controller.targetConnections <= 2)
    }

    @Test
    fun `reaches the cap on a per-connection throttled server`() {
        val controller = AdaptiveConcurrencyController(maxConnections = 8)
        simulateThroughput(controller, 16L * 1024 * 1024, 512.0 * 1024)
        assertEquals(8, controller.targetConnections)
    }

    @Test
    fun `settles near the saturating width on a capacity limited link`() {
        val controller = AdaptiveConcurrencyController(maxConnections = 8)
        simulateThroughput(controller, 8L * 1024 * 1024, 512.0 * 1024, linkCapacity = 2.0 * 1024 * 1024)
        assertTrue(controller.targetConnections in 3..5, "settled at ${controller.targetConnections}")
    }

    @Test
    fun `shrinks when throughput collapses`() {
        val controller = AdaptiveConcurrencyController(maxConnections = 8)
        controller.tick(4_000_000.0, 0)
        controller.tick(4_000_000.0, 400_000_000L)
        controller.tick(4_000_000.0, 800_000_000L)
        // The window after a widening settles before it is judged.
        controller.tick(4_000_000.0, 1_200_000_000L)
        val before = controller.targetConnections
        val decision = controller.tick(300_000.0, 1_600_000_000L)
        assertEquals(ControllerAction.DECREASE, decision.action)
        assertTrue(controller.targetConnections < before)
    }

    @Test
    fun `freeze pins the width`() {
        val controller = AdaptiveConcurrencyController(maxConnections = 8)
        controller.freeze(1)
        assertEquals(1, controller.targetConnections)
    }

    @Test
    fun `chunk plan covers the file exactly once`() {
        val chunks = ChunkPlan.plan(10L, 3)
        assertEquals(3, chunks.size)
        assertEquals(10L, chunks.sumOf { it.size ?: 0L })
        assertEquals(chunks[0].end, chunks[1].start)
        assertEquals(chunks[1].end, chunks[2].start)
    }

    @Test
    fun `tiny files are not split`() {
        assertEquals(1, ChunkPlan.countFor(100_000L, 8, 256L * 1024L))
    }

    @Test
    fun `a large gain jumps half the width so short downloads ramp quickly`() {
        val controller = AdaptiveConcurrencyController(
            maxConnections = 8,
            initialConnections = 4,
            maxAvailableConnections = 8,
            windowNanos = 700_000_000L,
        )
        assertEquals(4, controller.targetConnections)
        // The first tick only opens the window; then warm-up, probe, settle, and finally
        // the big gain that is worth jumping half the width for.
        controller.tick(1_000_000.0, 1_000_000_000L)
        controller.tick(1_000_000.0, 2_000_000_000L)
        controller.tick(1_000_000.0, 3_000_000_000L)
        controller.tick(2_000_000.0, 4_000_000_000L)
        controller.tick(4_000_000.0, 5_000_000_000L)
        // JUnit 5 puts the message second, unlike JUnit 4.
        assertTrue(
            controller.targetConnections >= 6,
            "expected the width to reach the cap after two generous windows, was ${controller.targetConnections}",
        )
    }

    @Test
    fun `a widened width is judged only after the new socket settles`() {
        val controller = AdaptiveConcurrencyController(
            maxConnections = 8,
            initialConnections = 3,
            maxAvailableConnections = 8,
            windowNanos = 700_000_000L,
        )
        controller.tick(1_000_000.0, 1_000_000_000L) // opens the window
        controller.tick(1_000_000.0, 2_000_000_000L) // warm-up
        val probe = controller.tick(1_000_000.0, 3_000_000_000L)
        assertEquals(ControllerAction.PROBE, probe.action)
        assertEquals(4, controller.targetConnections)

        // Handshake + first read make this window slower than the steady state; if it were
        // taken at face value the probe would read as a loss and the climb would stall.
        val settle = controller.tick(600_000.0, 4_000_000_000L)
        assertEquals(ControllerAction.SETTLE, settle.action)
        assertEquals(4, controller.targetConnections)

        // Settled window against the pre-probe baseline: +80% -> keep, and jump.
        val decision = controller.tick(1_800_000.0, 5_000_000_000L)
        assertEquals(ControllerAction.INCREASE, decision.action)
        assertTrue(controller.targetConnections >= 6, "was ${controller.targetConnections}")
    }
}
