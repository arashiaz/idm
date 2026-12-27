package ir.idm.core

import kotlin.math.max
import kotlin.math.min

/**
 * What the controller decided at the end of a measurement window.
 *
 * The controller is deliberately free of I/O, clocks and threads: the caller feeds
 * throughput samples plus a monotonic timestamp. That makes it deterministic and
 * trivially testable (`CoreSelfTest`), and it is the piece the Android engine relies
 * on to pick the number of parallel connections.
 */
enum class ControllerAction { HOLD, WARMUP, SETTLE, INCREASE, DECREASE, PROBE, COOLDOWN }

data class ControllerDecision(
    val targetConnections: Int,
    val throughputBytesPerSecond: Double,
    val gain: Double?,
    val action: ControllerAction,
)

/**
 * Adaptive concurrency control as an explicit hill climb.
 *
 * A throughput *gain* only means something after the width changed, so the loop is:
 *
 *  * steady state -> probe one connection wider, then measure;
 *  * the window right after a widening is a *settle* window: a new socket still pays
 *    for DNS/TLS, so its first window is diluted and judging it made the climb stall
 *    (measured on the device: 0.78 MB/s with 5 of 8 connections on a per-connection
 *    throttled host). The next window is compared against the pre-probe baseline;
 *  * probe paid off (> [gainThreshold]) -> keep it and keep climbing (jump two when
 *    the gain is large, which is the signature of a per-connection throttle);
 *  * probe did not pay off -> revert to the width that was fastest and stay there
 *    for [cooldownWindows] windows;
 *  * throughput collapses -> shrink immediately instead of clinging to an old best.
 *
 * Everything is pure: no clock, no I/O, same rules as `core/controller.py`.
 */
class AdaptiveConcurrencyController(
    private val minConnections: Int = 1,
    maxConnections: Int = 8,
    initialConnections: Int = 3,
    maxAvailableConnections: Int = maxConnections,
    private val windowNanos: Long = 300_000_000L,
    private val gainThreshold: Double = 0.05,
    private val aggressiveGain: Double = 0.25,
    private val dropThreshold: Double = 0.15,
    private val cooldownWindows: Int = 5,
    private val probeEveryWindows: Int = 1,
    private val warmupWindows: Int = 1,
    /**
     * Windows to wait after widening before the width is judged. One is enough: the new
     * worker needs a handshake and its first read, and at 700ms windows that is most of one.
     */
    private val settleWindows: Int = 1,
) {
    private val minWidth: Int = minConnections.coerceAtLeast(1)

    /** Upper bound: configured maximum, further limited by how many chunks the file allows. */
    val cap: Int = max(1, min(maxConnections, maxAvailableConnections))

    var targetConnections: Int = max(1, min(max(initialConnections, minWidth), cap))
        private set

    val history: MutableList<ControllerDecision> = mutableListOf()

    private var windowStartNanos: Long? = null
    private var accumulated: Double = 0.0
    private var samples: Int = 0
    private var previousAverage: Double? = null
    private var bestAverage: Double = 0.0
    private var bestTarget: Int = targetConnections
    private var windows: Int = 0
    private var cooldown: Int = 0
    private var previousWidth: Int = targetConnections
    private var pendingEvaluation: Boolean = false
    // Windows still to skip before judging a fresh width.
    private var settle: Int = 0
    // Ready to probe immediately so the first steady window can explore.
    private var sinceProbe: Int = probeEveryWindows

    /** Feed one instantaneous throughput sample (bytes/second). */
    fun tick(throughputBytesPerSecond: Double, nowNanos: Long): ControllerDecision {
        val start = windowStartNanos
        if (start == null) {
            windowStartNanos = nowNanos
        }
        accumulated += throughputBytesPerSecond
        samples += 1
        if (nowNanos - (windowStartNanos ?: nowNanos) < windowNanos) {
            return ControllerDecision(targetConnections, throughputBytesPerSecond, null, ControllerAction.HOLD)
        }

        val average = accumulated / samples.coerceAtLeast(1)
        accumulated = 0.0
        samples = 0
        windowStartNanos = nowNanos
        windows += 1

        if (windows <= warmupWindows) {
            previousAverage = average
            return ControllerDecision(targetConnections, average, null, ControllerAction.WARMUP)
        }

        if (settle > 0) {
            // Do not touch previousAverage: the comparison that follows must be
            // settled-window versus pre-probe steady state, not versus a diluted window.
            settle -= 1
            return ControllerDecision(targetConnections, average, null, ControllerAction.SETTLE)
        }

        val previous = previousAverage
        val gain = if (previous == null || previous <= 0.0) null else average / previous - 1.0
        val action = decide(average, gain)
        previousAverage = average
        val decision = ControllerDecision(targetConnections, average, gain, action)
        history += decision
        return decision
    }

    /** Pin the width, e.g. after the server answered 429 and parallelism must stop. */
    fun freeze(connections: Int) {
        targetConnections = max(1, min(connections, cap))
        bestTarget = targetConnections
        previousWidth = targetConnections
        pendingEvaluation = false
        settle = 0
        cooldown = cooldownWindows
    }

    private fun decide(average: Double, gain: Double?): ControllerAction {
        if (average > bestAverage) {
            bestAverage = average
            bestTarget = targetConnections
        }

        if (pendingEvaluation) {
            pendingEvaluation = false
            if (gain != null && gain > gainThreshold) {
                bestTarget = targetConnections
                bestAverage = max(bestAverage, average)
                if (gain > aggressiveGain && targetConnections < cap) {
                    // Clear linear scaling (per-connection throttle): jump half the width.
                    // Short downloads spend their first seconds ramping, so 4 -> 6 -> 8 beats
                    // 4 -> 6 -> 7 -> 8 measured on the device.
                    val jump = max(2, targetConnections / 2)
                    previousWidth = targetConnections
                    targetConnections = min(cap, targetConnections + jump)
                    pendingEvaluation = true
                    settle = settleWindows
                    return ControllerAction.INCREASE
                }
                sinceProbe = probeEveryWindows
                return ControllerAction.INCREASE
            }
            val revertTo = max(minWidth, previousWidth)
            if (revertTo < targetConnections) {
                targetConnections = revertTo
                cooldown = cooldownWindows
                sinceProbe = 0
                return ControllerAction.DECREASE
            }
            return ControllerAction.HOLD
        }

        sinceProbe += 1

        if (gain != null && gain < -dropThreshold && targetConnections > minWidth && bestAverage > 0.0) {
            // The link got noticeably worse: shrink now, do not cling to an old best.
            targetConnections = max(minWidth, targetConnections - 1)
            bestAverage = average
            bestTarget = targetConnections
            cooldown = cooldownWindows
            sinceProbe = 0
            return ControllerAction.DECREASE
        }

        if (cooldown > 0) {
            cooldown -= 1
            return ControllerAction.COOLDOWN
        }

        if (targetConnections < cap && sinceProbe >= probeEveryWindows) {
            previousWidth = targetConnections
            targetConnections += 1
            sinceProbe = 0
            pendingEvaluation = true
            settle = settleWindows
            return ControllerAction.PROBE
        }

        return ControllerAction.HOLD
    }
}
