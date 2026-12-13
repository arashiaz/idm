package ir.idm.app.service

/**
 * Which queued downloads may start right now.
 *
 * Pure on purpose: "how many at once" is a policy decision that deserves a test, not a
 * count hidden inside a service callback.
 */
object QueuePolicy {

    /**
     * @param queued ids in queue order (oldest first)
     * @param running how many downloads are already in flight
     * @param limit how many may run at the same time (0 or less means 1)
     */
    fun nextToStart(queued: List<Long>, running: Int, limit: Int): List<Long> {
        val capacity = limit.coerceAtLeast(1) - running.coerceAtLeast(0)
        if (capacity <= 0) return emptyList()
        return queued.take(capacity)
    }
}
