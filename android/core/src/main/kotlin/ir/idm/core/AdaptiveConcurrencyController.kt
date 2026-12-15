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
enum class ControllerAction { HOLD, WARMUP, INCREASE, DECREASE, PROBE, COOLDOWN }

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
            return ControllerAction.PROBE
        }

        return ControllerAction.HOLD
    }
}
