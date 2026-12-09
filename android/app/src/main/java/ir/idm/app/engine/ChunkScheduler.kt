package ir.idm.app.engine

import ir.idm.core.Chunk
import ir.idm.core.ChunkSnapshot
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Hands chunks to workers and lets an idle worker steal the tail of a chunk that
 * somebody else is still downloading ("work stealing").
 *
 * One `ReentrantLock` guards the bookkeeping; the network I/O and disk writes happen
 * outside it. This mirrors `Scheduler` in `core/engine.py`.
 */
class ChunkScheduler(
    chunks: List<Chunk>,
    private val minChunkSize: Long,
    initialTarget: Int,
) {
    private val lock = ReentrantLock()
    private val changed: Condition = lock.newCondition()

    private val chunks = chunks.toMutableList()
    private val pending = ArrayDeque<Chunk>().apply { addAll(chunks.filter { !it.done }) }
    // Chunk is a mutable data class: identity, not structural equality, must key the set.
    private val active: MutableSet<Chunk> =
        Collections.newSetFromMap(IdentityHashMap<Chunk, Boolean>())

    var target: Int = initialTarget.coerceAtLeast(1)
        private set

    var aliveWorkers: Int = 0
        private set

    var peakConnections: Int = 0
        private set

    var stopped: Boolean = false
        private set

    var failure: Throwable? = null
        private set

    fun workerEnter() = lock.withLock { aliveWorkers += 1 }

    fun workerExit() = lock.withLock {
        aliveWorkers -= 1
        changed.signalAll()
    }

    fun setTarget(value: Int) = lock.withLock {
        target = value.coerceAtLeast(1)
        changed.signalAll()
    }

    fun stopAll() = lock.withLock {
        stopped = true
        changed.signalAll()
    }

    /** Blocking (but interruptible) next chunk, or null when this worker should retire. */
    fun acquire(): Chunk? {
        lock.lock()
        try {
            while (true) {
                if (stopped || failure != null) return null
                if (aliveWorkers > target) return null

                val next = pending.pollFirst()
                if (next != null) {
                    active.add(next)
                    peakConnections = maxOf(peakConnections, active.size)
                    return next
                }
                if (splitLargestLocked()) continue
                if (active.isEmpty()) return null
                changed.await(150, TimeUnit.MILLISECONDS)
            }
        } finally {
            lock.unlock()
        }
    }

    fun finish(chunk: Chunk, completed: Boolean, error: Throwable? = null) = lock.withLock {
        if (completed && error == null) chunk.done = true
        active.remove(chunk)
        if (error != null && failure == null) failure = error
        changed.signalAll()
    }

    fun isFinished(): Boolean = lock.withLock { pending.isEmpty() && active.isEmpty() }

    fun snapshots(): List<ChunkSnapshot> = lock.withLock { chunks.map { it.snapshot() } }

    fun doneChunks(): Int = lock.withLock { chunks.count { it.done } }

    fun totalChunks(): Int = lock.withLock { chunks.size }

    private fun splitLargestLocked(): Boolean {
        if (active.size >= target) return false
        var best: Chunk? = null
        var bestRemaining = 0L
        for (chunk in active) {
            val remaining = chunk.remaining ?: 0L
            if (remaining > bestRemaining) {
                best = chunk
                bestRemaining = remaining
            }
        }
        val candidate = best ?: return false
        if (bestRemaining < 2 * minChunkSize) return false
        val tail = candidate.splitAt(candidate.progress + bestRemaining / 2, minChunkSize) ?: return false
        pending.addLast(tail)
        chunks += tail
        return true
    }
}
