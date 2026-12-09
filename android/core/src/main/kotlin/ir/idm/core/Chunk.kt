package ir.idm.core

/**
 * A byte range of the remote file and how far it has been written.
 *
 * [end] is exclusive; `null` means "until EOF" (server did not report a length).
 * The engine mutates [end] while a worker is streaming when it wants to hand the
 * tail to an idle worker, so callers must guard mutations with a lock
 * (`ChunkScheduler` does).
 */
data class Chunk(
    val start: Long,
    var end: Long?,
    var progress: Long = start,
    var done: Boolean = false,
) {
    val remaining: Long?
        get() = end?.let { (it - progress).coerceAtLeast(0L) }

    val size: Long?
        get() = end?.let { it - start }

    fun snapshot(): ChunkSnapshot = ChunkSnapshot(start, end, progress, done)

    /**
     * Trim this chunk so its tail can be downloaded in parallel.
     *
     * Returns the new tail chunk, or `null` when splitting would create a piece
     * smaller than [minSize]. A worker may write at most one read buffer past the
     * new boundary; those bytes are identical and land at the same offsets, so the
     * duplication is harmless with positional writes.
     */
    fun splitAt(position: Long, minSize: Long): Chunk? {
        val currentEnd = end ?: return null
        if (position <= progress) return null
        if (currentEnd - position < minSize) return null
        if (position - progress < minSize) return null
        val tail = Chunk(start = position, end = currentEnd)
        end = position
        return tail
    }
}

data class ChunkSnapshot(
    val start: Long,
    val end: Long?,
    val progress: Long,
    val done: Boolean,
)
