package ir.idm.core

import kotlin.math.min

/**
 * Dependency-free test runner for the shared core.
 *
 * It exists because this module must be verifiable without Gradle/Maven/Android SDK
 * (see `scripts/verify-core.sh`). The JUnit mirror lives in `ControllerTest.kt` for
 * Android Studio and CI.
 */
private var failures = 0
private var checks = 0

private fun check(name: String, condition: Boolean, detail: () -> String = { "" }) {
    checks += 1
    if (!condition) {
        failures += 1
        println("  FAIL  $name ${detail()}")
    } else {
        println("  ok    $name")
    }
}

private class Simulation(
    val seconds: Double,
    val downloaded: Long,
    val peakConnections: Int,
    val finalTarget: Int,
)

private fun simulate(
    lengthBytes: Long,
    perConnectionRate: Double,
    linkCapacity: Double?,
    controller: AdaptiveConcurrencyController,
    windowNanos: Long = 300_000_000L,
    maxWindows: Int = 400,
): Simulation {
    val windowSeconds = windowNanos / 1_000_000_000.0
    var downloaded = 0L
    var elapsedSeconds = 0.0
    var peak = 0
    var window = 0
    while (downloaded < lengthBytes && window < maxWindows) {
        val target = controller.targetConnections
        peak = maxOf(peak, target)
        var rate = target * perConnectionRate
        if (linkCapacity != null) rate = min(rate, linkCapacity)
        val chunk = min((rate * windowSeconds).toLong(), lengthBytes - downloaded)
        downloaded += chunk
        elapsedSeconds += windowSeconds
        window += 1
        // Do not feed a truncated final window: a finished download is not a network collapse.
        if (downloaded >= lengthBytes) break
        controller.tick(chunk / windowSeconds, (window * windowNanos))
    }
    return Simulation(elapsedSeconds, downloaded, peak, controller.targetConnections)
}

private fun parseRangeHeader(value: String): Pair<Long, Long> {
    val spec = value.removePrefix("bytes=").substringBefore(',')
    val first = spec.substringBefore('-').trim().toLong()
    val last = spec.substringAfter('-').trim().toLong()
    return first to last
}

fun main() {
    println("== AdaptiveConcurrencyController")

    run {
        val controller = AdaptiveConcurrencyController()
        val first = controller.tick(100_000.0, nowNanos = 0)
        check("first sample is a warm-up/hold", first.action == ControllerAction.HOLD || first.action == ControllerAction.WARMUP) {
            "got ${first.action}"
        }
        check("initial width is 3", controller.targetConnections == 3) { "got ${controller.targetConnections}" }
        check("cap respects max", controller.cap == 8) { "got ${controller.cap}" }
    }

    run {
        // Per-connection throttle: more connections keep paying off, so width must reach the cap.
        val controller = AdaptiveConcurrencyController(maxConnections = 8, maxAvailableConnections = 8)
        val sim = simulate(
            lengthBytes = 16L * 1024 * 1024,
            perConnectionRate = 512.0 * 1024,
            linkCapacity = null,
            controller = controller,
        )
        check("throttled server: finishes", sim.downloaded == 16L * 1024 * 1024)
        check("throttled server: reaches the cap", sim.finalTarget == 8) { "got ${sim.finalTarget}" }
        val ideal = 16L * 1024 * 1024 / (8 * 512.0 * 1024)
        check("throttled server: within 1.6x of the ideal ramp-up", sim.seconds <= ideal * 1.6) {
            "took ${"%.2f".format(sim.seconds)}s, ideal ${"%.2f".format(ideal)}s"
        }
        check("throttled server: never exceeds the cap", sim.peakConnections <= 8) { "got ${sim.peakConnections}" }
    }

    run {
        // Saturated link: 512KB/s per connection but only 2MB/s in total -> 4 connections are enough.
        val controller = AdaptiveConcurrencyController(maxConnections = 8, maxAvailableConnections = 8)
        val sim = simulate(
            lengthBytes = 8L * 1024 * 1024,
            perConnectionRate = 512.0 * 1024,
            linkCapacity = 2.0 * 1024 * 1024,
            controller = controller,
        )
        check("saturated link: finishes", sim.downloaded == 8L * 1024 * 1024)
        check("saturated link: settles near 4 connections", sim.finalTarget in 3..5) { "got ${sim.finalTarget}" }
        check("saturated link: does not sit at the cap", sim.peakConnections <= 6) { "got ${sim.peakConnections}" }
        val saturatedIdeal = 8L * 1024 * 1024 / (2.0 * 1024 * 1024)
        check("saturated link: within 1.3x of the ideal", sim.seconds <= saturatedIdeal * 1.3) {
            "took ${"%.2f".format(sim.seconds)}s, ideal ${"%.2f".format(saturatedIdeal)}s"
        }
    }

    run {
        val controller = AdaptiveConcurrencyController(maxConnections = 8, maxAvailableConnections = 2)
        check("cap is limited by available chunks", controller.cap == 2) { "got ${controller.cap}" }
        check("target starts within the cap", controller.targetConnections <= 2) { "got ${controller.targetConnections}" }
        repeat(20) { controller.tick(1_000_000.0, it * 400_000_000L) }
        check("target never exceeds the cap", controller.targetConnections <= 2) { "got ${controller.targetConnections}" }

        controller.freeze(1)
        check("freeze pins the width", controller.targetConnections == 1) { "got ${controller.targetConnections}" }
    }

    run {
        val controller = AdaptiveConcurrencyController(maxConnections = 8)
        // Steady throughput, then a collapse: the controller must step back.
        controller.tick(4_000_000.0, 0)
        controller.tick(4_000_000.0, 400_000_000L)   // warm-up window
        controller.tick(4_000_000.0, 800_000_000L)   // probes 3 -> 4
        val settle = controller.tick(4_000_000.0, 1_200_000_000L)  // new socket settles
        check("the window after a widening settles instead of judging", settle.action == ControllerAction.SETTLE) {
            "got ${settle.action}"
        }
        val before = controller.targetConnections
        val decision = controller.tick(300_000.0, 1_600_000_000L)
        check("collapse triggers a decrease", decision.action == ControllerAction.DECREASE) { "got ${decision.action}" }
        check("decrease lowers the width", controller.targetConnections < before) {
            "before=$before after=${controller.targetConnections}"
        }
    }

    println("== ChunkPlan")

    run {
        val chunks = ChunkPlan.plan(10L, 3)
        check("plan count", chunks.size == 3) { "got ${chunks.size}" }
        check("plan covers the file", chunks.sumOf { it.size ?: 0L } == 10L)
        check("plan is contiguous", chunks.zipWithNext().all { (a, b) -> a.end == b.start })
        check("plan distributes the remainder", chunks[0].size == 4L && chunks[1].size == 3L) { chunks.toString() }

        check("tiny file -> one chunk", ChunkPlan.plan(5L, 8).size == 5) { "got ${ChunkPlan.plan(5L, 8).size}" }
        check("zero length -> no chunks", ChunkPlan.plan(0L, 4).isEmpty())
        check("single part covers everything", ChunkPlan.plan(1_000L, 1).single().size == 1_000L)
    }

    run {
        check("countFor: tiny file stays single", ChunkPlan.countFor(100_000L, 8, 256 * 1024L) == 1)
        check("countFor: big file uses the target", ChunkPlan.countFor(4L * 1024 * 1024, 8, 256 * 1024L) == 8)
        check("countFor: size still limits the count", ChunkPlan.countFor(1024L * 1024, 8, 256 * 1024L) == 4)
        check("chooseMinChunk: shrinks for small files", ChunkPlan.chooseMinChunkSize(2L * 1024 * 1024, 256 * 1024L) == 64L * 1024L)
        check("chooseMinChunk: keeps the configured value for big files", ChunkPlan.chooseMinChunkSize(100L * 1024 * 1024, 256 * 1024L) == 256L * 1024L)
        check("chooseMinChunk: unknown length uses the configured value", ChunkPlan.chooseMinChunkSize(null, 256 * 1024L) == 256L * 1024L)
    }

    println("== Chunk splitting")

    run {
        val chunk = Chunk(start = 0, end = 1_000, progress = 400)
        val tail = chunk.splitAt(700, minSize = 100)
        check("split keeps the head", chunk.end == 700L) { "got ${chunk.end}" }
        check("split returns the tail", tail != null && tail.start == 700L && tail.end == 1_000L && tail.progress == 700L) {
            "got $tail"
        }
        check("split refuses tiny tails", Chunk(start = 0, end = 1_000, progress = 0).splitAt(950, minSize = 100) == null)
        check("split refuses past the end", Chunk(start = 0, end = 1_000, progress = 500).splitAt(1_200, minSize = 10) == null)
        check("split refuses before progress", Chunk(start = 0, end = 1_000, progress = 500).splitAt(400, minSize = 10) == null)
        check("unknown-length chunk cannot split", Chunk(start = 0, end = null).splitAt(100, minSize = 10) == null)
    }

    println("== Range parsing helper (used by the OkHttp layer)")

    run {
        val (start, end) = parseRangeHeader("bytes=0-123")
        check("range header parses", start == 0L && end == 123L) { "got $start-$end" }
    }

    println()
    if (failures == 0) {
        println("ALL $checks CHECKS PASSED")
    } else {
        println("$failures of $checks CHECKS FAILED")
        kotlin.system.exitProcess(1)
    }
}
