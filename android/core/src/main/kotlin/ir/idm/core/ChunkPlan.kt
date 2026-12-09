package ir.idm.core

import kotlin.math.max
import kotlin.math.min

/** Pure helpers that decide how a file is sliced before/while downloading. */
object ChunkPlan {

    /** Split [length] bytes into [parts] contiguous, roughly equal chunks. */
    fun plan(length: Long, parts: Int): List<Chunk> {
        require(length >= 0) { "length must be >= 0" }
        if (length == 0L) return emptyList()
        val count = max(1, min(parts.toLong(), length)).toInt()
        val base = length / count
        val remainder = length % count
        val chunks = ArrayList<Chunk>(count)
        var offset = 0L
        for (index in 0 until count) {
            val size = base + if (index < remainder) 1 else 0
            chunks += Chunk(start = offset, end = offset + size)
            offset += size
        }
        return chunks
    }

    /** Never create more chunks than the size justifies: tiny files stay single-connection. */
    fun countFor(length: Long, targetConnections: Int, minChunkSize: Long): Int {
        if (length <= minChunkSize) return 1
        val bySize = max(1L, length / minChunkSize)
        return max(1, min(targetConnections.toLong(), bySize)).toInt()
    }

    /**
     * Small files get smaller chunks so parallel connections are actually usable;
     * big files keep big chunks to avoid per-request overhead.
     */
    fun chooseMinChunkSize(length: Long?, configured: Long): Long {
        if (length == null || length <= 0L) return configured
        val scaled = max(64L * 1024L, length / 32L)
        return min(configured, scaled)
    }
}
