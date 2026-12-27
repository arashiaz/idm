package ir.idm.app.engine

import ir.idm.app.net.HttpSource
import ir.idm.core.Chunk
import ir.idm.core.ChunkPlan
import ir.idm.core.DownloadProgress
import ir.idm.core.DownloadResult
import ir.idm.core.DownloadState
import ir.idm.core.Journal
import ir.idm.core.ParallelRefusedException
import ir.idm.core.ProbeInfo
import ir.idm.core.RangeUnsupportedException
import ir.idm.core.AdaptiveConcurrencyController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class DownloadCancelledException : Exception("download cancelled")

/** How long to wait before retrying after a 429/403/503 that carried a Retry-After. */
internal fun retryWaitMillis(retryAfterSeconds: Long?): Long =
    ((retryAfterSeconds ?: 0L) * 1000L).coerceIn(300L, 10_000L)

/**
 * The connections we are willing to try, in order, after the server refuses parallelism:
 * half, quarter, then a single stream. Kept as a pure function so the order itself is
 * unit-tested instead of being buried in the retry loop.
 */
internal fun fallbackLadder(maxConnections: Int, adaptive: Boolean): List<Int> =
    if (!adaptive) {
        listOf(1)
    } else {
        listOf(maxOf(1, maxConnections / 2), maxOf(1, maxConnections / 4), 1).distinct()
    }

private const val LARGE_FILE_BYTES = 32L * 1024 * 1024

/**
 * How big one chunk should be.
 *
 * Small files keep the core policy (smaller chunks, so several connections can help).
 * Large files get chunks of about `length / 64`, between 1MB and 8MB: a 100MB file then
 * needs ~60 range requests instead of ~440, and the per-request latency stops dominating.
 */
internal fun chunkSizeFor(length: Long?, configured: Long): Long {
    val base = ChunkPlan.chooseMinChunkSize(length, configured)
    if (length == null || length <= LARGE_FILE_BYTES) return base
    val scaled = (length / 64L).coerceIn(1024L * 1024L, 8L * 1024L * 1024L)
    return maxOf(base, scaled)
}

/**
 * The adaptive download engine (Android side).
 *
 * Structure is a one-to-one port of `core/engine.py`:
 *  * workers own a byte range at a time and pull chunks from [ChunkScheduler];
 *  * [AdaptiveConcurrencyController] decides how many workers should exist;
 *  * progress is journaled so a killed process resumes from exact offsets;
 *  * 429/403 walks a ladder (half, quarter, single) instead of collapsing to one
 *    connection immediately, and honours Retry-After.
 */
class DownloadEngine(
    private val source: HttpSource,
    private val journal: Journal,
    private val scope: CoroutineScope,
    private val maxConnections: Int = 8,
    private val minConnections: Int = 1,
    private val adaptive: Boolean = true,
    private val minChunkSize: Long = 256L * 1024L,
    private val bufferSize: Int = 64 * 1024,
    private val maxRetries: Int = 4,
    private val resume: Boolean = true,
    private val verifyHash: Boolean = true,
    /** Total bytes per second for this download, shared by every connection. 0 = unlimited. */
    private val speedLimitBps: Long = 0L,
    private val log: EngineLog = AndroidEngineLog,
    private val diskProbe: DiskProbe = StatFsProbe,
    /** Additional URLs that serve the same bytes (mirrors). Chunks are spread over them. */
    private val mirrors: List<String> = emptyList(),
    private val onProgress: (DownloadProgress) -> Unit = {},
) {
    private val cancelled = AtomicBoolean(false)

    fun cancel() {
        cancelled.set(true)
    }

    suspend fun download(
        url: String,
        destination: File,
        headers: Map<String, String> = emptyMap(),
    ): DownloadResult {
        val ladder = fallbackLadder(maxConnections, adaptive)
        var step = 0
        var forcedConnections: Int? = null
        var fallbackReason: String? = null
        var rangeAllowed = true

        while (true) {
            try {
                return runOnce(url, destination, headers, forcedConnections, fallbackReason, rangeAllowed)
            } catch (refused: ParallelRefusedException) {
                if (step >= ladder.size) throw refused
                forcedConnections = ladder[step]
                step += 1
                val waitMs = retryWaitMillis(refused.retryAfterSeconds)
                fallbackReason = "server refused parallel connections (HTTP ${refused.status}); " +
                    "continued with $forcedConnections connection(s)"
                log.i("parallel refused (${refused.status}); retrying with $forcedConnections in ${waitMs}ms")
                delay(waitMs)
            } catch (unsupported: RangeUnsupportedException) {
                if (!rangeAllowed) throw unsupported
                rangeAllowed = false
                forcedConnections = 1
                fallbackReason = "server does not honour Range; single stream"
                log.i("range unsupported; falling back to a single stream")
            }
        }
    }

    // ------------------------------------------------------------------ one run
    private suspend fun runOnce(
        url: String,
        destination: File,
        headers: Map<String, String>,
        forcedConnections: Int?,
        fallbackReason: String?,
        rangeAllowed: Boolean,
    ): DownloadResult = coroutineScope {
        ensureActive()
        val startedNanos = System.nanoTime()
        val info = source.probe(url, headers)
        val length = info.contentLength
        val useRange = info.acceptRanges && length != null && rangeAllowed
        // Without ranges there is exactly one stream: extra workers would each re-read the
        // file from byte 0 and corrupt the result (or overshoot the byte count).
        val effectiveMax = if (useRange) (forcedConnections ?: maxConnections) else 1
        val effectiveAdaptive = adaptive && forcedConnections == null && useRange
        log.i(
            "probe ${info.finalUrl}: length=$length ranges=${info.acceptRanges} " +
                "etag=${info.etag?.take(24)} max=$effectiveMax adaptive=$effectiveAdaptive",
        )
        // A mirror only counts if it serves the same file and supports Range.
        val mirrorUrls = if (!useRange || mirrors.isEmpty()) {
            emptyList()
        } else {
            mirrors.mapNotNull { mirror ->
                val mirrorInfo = runCatching { source.probe(mirror, headers) }.getOrNull()
                when {
                    mirrorInfo == null -> null
                    !mirrorInfo.acceptRanges -> null
                    mirrorInfo.contentLength != length -> null
                    else -> mirrorInfo.finalUrl
                }
            }
        }
        if (mirrors.isNotEmpty()) {
            log.i("mirrors: ${mirrorUrls.size} usable of ${mirrors.size} (length=$length)")
        }

        val effectiveMinChunk = chunkSizeFor(length, minChunkSize)

        val partFile = File(destination.parentFile, destination.name + ".part")
        destination.parentFile?.mkdirs()

        // A journal is only meaningful for ranged downloads: without ranges every byte is
        // re-read from offset 0, so range-shaped chunks must be thrown away.
        val restored = if (resume && useRange) restore(info, partFile) else null
        if (restored == null) {
            journal.clear(info.finalUrl)
            if (partFile.exists()) partFile.delete()
        }
        val initialTarget = when {
            !useRange -> 1
            forcedConnections != null -> forcedConnections
            length != null && length >= 2L * 1024 * 1024 -> 4
            else -> 2
        }
        val chunks = restored ?: planFresh(info, useRange, effectiveMinChunk, initialTarget)
        val resumedBytes = chunks.sumOf { chunk ->
            if (chunk.done) (chunk.end ?: 0L) - chunk.start else chunk.progress - chunk.start
        }

        // Fail before touching the network if the volume cannot hold the file.
        if (length != null) {
            val target = destination.parentFile ?: destination.absoluteFile.parentFile
            val needed = (length - if (partFile.exists()) partFile.length() else 0L).coerceAtLeast(0L)
            val available = diskProbe.availableBytes(target)
            if (needed > 0L && available < needed) {
                throw InsufficientSpaceException(requiredBytes = needed, availableBytes = available)
            }
        }

        val sink = FileSink(partFile)
        sink.preallocate(length)

        val maxAvailable = if (!useRange || length == null) 1 else maxOf(1L, length / effectiveMinChunk).toInt()
        val controller = if (effectiveAdaptive) {
            AdaptiveConcurrencyController(
                minConnections = minConnections,
                maxConnections = effectiveMax,
                initialConnections = initialTarget,
                maxAvailableConnections = maxAvailable,
                // Two samples per decision: one 500ms sample at a time made the hill climb
                // chase noise on a mobile link.
                windowNanos = 700_000_000L,
            )
        } else {
            null
        }
        val startTarget = controller?.targetConnections
            ?: min(effectiveMax, maxAvailable).coerceAtLeast(1)
        val scheduler = ChunkScheduler(chunks, effectiveMinChunk, startTarget)
        log.i(
            "width start=$startTarget cap=$effectiveMax chunks=${scheduler.totalChunks()} " +
                "chunk=${effectiveMinChunk / 1024}KB buffer=${bufferSize / 1024}KB " +
                "limit=${if (speedLimitBps > 0L) "${speedLimitBps / 1024}KB/s" else "none"}",
        )

        val downloaded = AtomicLong(0L)
        val workers = mutableListOf<Job>()
        val bucket = if (speedLimitBps > 0L) TokenBucket(speedLimitBps) else null
        val targets = listOf(info.finalUrl) + mirrorUrls
        val rotation = AtomicInteger(0)

        fun ensureWorkers(target: Int) {
            val wanted = min(target, effectiveMax)
            while (scheduler.aliveWorkers < wanted) {
                scheduler.workerEnter()
                workers += launch(Dispatchers.IO) {
                    workerLoop(scheduler, sink, targets, rotation, headers, useRange, downloaded, bucket)
                }
            }
        }

        var lastBytes = 0L
        var lastSampleNanos = System.nanoTime()
        var lastJournalNanos = 0L
        var lastSavedBytes = 0L
        var lastSavedDone = -1
        var lastProgressNanos = 0L
        var speed = 0.0

        try {
            ensureWorkers(startTarget)
            while (true) {
                delay(100)
                if (scheduler.failure != null) break
                if (scheduler.isFinished() || cancelled.get()) break

                val now = System.nanoTime()
                val bytes = downloaded.get()

                // Throughput is sampled over half a second: 100ms windows are so noisy that
                // the hill-climb oscillated exactly when the connection count mattered.
                if (now - lastSampleNanos >= 500_000_000L) {
                    val seconds = (now - lastSampleNanos).coerceAtLeast(1L) / 1e9
                    speed = (bytes - lastBytes) / seconds
                    lastBytes = bytes
                    lastSampleNanos = now

                    // Near the end the server runs out of chunks, throughput "collapses" and the
                    // controller would shrink for nothing - the log showed COOLDOWN -> 1 on a
                    // download that was already 95% done.
                    val remaining = length?.let { it - (downloaded.get() + resumedBytes) } ?: Long.MAX_VALUE
                    val tail = length != null && remaining < length / 10
                    if (controller != null && !tail) {
                        val decision = controller.tick(speed, now)
                        val action = decision.action
                        // A settle window is bookkeeping, not news: it would double the log.
                        if (action != ir.idm.core.ControllerAction.HOLD &&
                            action != ir.idm.core.ControllerAction.SETTLE
                        ) {
                            log.d("controller ${decision.action} -> ${decision.targetConnections} " +
                                "(${String.format("%.2f", speed / 1048576)} MB/s)")
                        }
                        if (decision.targetConnections != scheduler.target) {
                            scheduler.setTarget(decision.targetConnections)
                        }
                    }
                }
                ensureWorkers(scheduler.target)

                // Journal writes used to be a full delete+insert of every chunk twice a second.
                // Now only when something finished or a megabyte was gained, at most once a second.
                val gained = bytes - lastSavedBytes
                val done = scheduler.doneChunks()
                if (now - lastJournalNanos >= 1_000_000_000L && (done != lastSavedDone || gained >= 1024L * 1024L)) {
                    saveJournal(info, scheduler)
                    lastJournalNanos = now
                    lastSavedBytes = bytes
                    lastSavedDone = done
                }
                if (now - lastProgressNanos >= 250_000_000L) {
                    emitProgress(downloaded.get() + resumedBytes, length, speed, scheduler)
                    lastProgressNanos = now
                }
            }
        } finally {
            scheduler.stopAll()
            workers.forEach { job -> runCatching { job.join() } }
            sink.close()
        }

        saveJournal(info, scheduler)
        val failure = scheduler.failure
        val elapsed = (System.nanoTime() - startedNanos) / 1e9

        if (failure != null) throw failure
        if (cancelled.get()) {
            return@coroutineScope DownloadResult(
                state = DownloadState.CANCELLED,
                file = partFile.absolutePath,
                bytesWritten = resumedBytes + downloaded.get(),
                seconds = elapsed,
                averageBytesPerSecond = (resumedBytes + downloaded.get()) / elapsed.coerceAtLeast(0.001),
                peakConnections = scheduler.peakConnections,
                resumedFrom = resumedBytes,
                fallbackReason = fallbackReason,
            )
        }

        val written = resumedBytes + downloaded.get()
        if (length != null && written != length) {
            throw IOException(
                "incomplete download: $written of $length bytes (part file ${partFile.length()})",
            )
        }

        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
        journal.clear(info.finalUrl)

        val sha256 = if (verifyHash) runCatching { Sha256.of(destination) }.getOrNull() else null
        log.i(
            "done ${info.finalUrl}: ${written}B in ${String.format("%.2f", elapsed)}s " +
                "avg=${String.format("%.2f", written / elapsed.coerceAtLeast(0.001) / 1048576)}MB/s " +
                "peak=${scheduler.peakConnections} requests=${source.requestCount} " +
                "chunk=${effectiveMinChunk / 1024}KB fallback=$fallbackReason sha=${sha256?.take(12)}",
        )
        DownloadResult(
            state = DownloadState.COMPLETED,
            file = destination.absolutePath,
            bytesWritten = written,
            seconds = elapsed,
            averageBytesPerSecond = written / elapsed.coerceAtLeast(0.001),
            peakConnections = scheduler.peakConnections,
            resumedFrom = resumedBytes,
            fallbackReason = fallbackReason,
            sha256 = sha256,
            mirrorsUsed = mirrorUrls.size,
            requests = source.requestCount,
        )
    }

    // ----------------------------------------------------------------- workers
    private suspend fun workerLoop(
        scheduler: ChunkScheduler,
        sink: FileSink,
        targets: List<String>,
        rotation: AtomicInteger,
        headers: Map<String, String>,
        useRange: Boolean,
        downloaded: AtomicLong,
        bucket: TokenBucket?,
    ) {
        try {
            while (true) {
                val chunk = scheduler.acquire() ?: return
                // Spread chunks round-robin over the primary and its mirrors.
                val base = rotation.getAndIncrement()
                var attempts = 0
                while (true) {
                    try {
                        val target = targets[((base + attempts) % targets.size + targets.size) % targets.size]
                        streamChunk(sink, target, headers, chunk, useRange, downloaded, bucket)
                        scheduler.finish(chunk, completed = true)
                        break
                    } catch (cancelledError: DownloadCancelledException) {
                        scheduler.finish(chunk, completed = false)
                        return
                    } catch (refused: ParallelRefusedException) {
                        scheduler.finish(chunk, completed = false, error = refused)
                        return
                    } catch (io: IOException) {
                        attempts += 1
                        if (attempts > maxRetries) {
                            scheduler.finish(chunk, completed = false, error = io)
                            return
                        }
                        delay((150L shl attempts).coerceAtMost(2_000L))
                    }
                }
            }
        } finally {
            scheduler.workerExit()
        }
    }

    private suspend fun streamChunk(
        sink: FileSink,
        url: String,
        headers: Map<String, String>,
        chunk: Chunk,
        useRange: Boolean,
        downloaded: AtomicLong,
        bucket: TokenBucket?,
    ) {
        if (cancelled.get()) throw DownloadCancelledException()

        val startAt = if (useRange) chunk.progress else 0L
        if (!useRange) chunk.progress = 0L

        val stream = if (useRange) {
            source.openRange(url, startAt, chunk.end, headers)
        } else {
            source.openStream(url, headers)
        }
        stream.use { stream ->
            var position = startAt
            val buffer = ByteArray(bufferSize)
            while (true) {
                if (cancelled.get()) throw DownloadCancelledException()
                val end = chunk.end
                val remaining = if (end == null) buffer.size.toLong() else end - position
                if (remaining <= 0L) break
                val want = min(buffer.size.toLong(), remaining).toInt()
                val read = stream.body.read(buffer, 0, want)
                if (read <= 0) break
                sink.write(buffer, position, read)
                position += read
                chunk.progress = position
                downloaded.addAndGet(read.toLong())
                bucket?.pace(read)
                if (end != null && position >= end) break
            }
        }

        if (useRange) {
            val end = chunk.end
            if (end != null && chunk.progress < end) {
                throw IOException("connection closed before end of range")
            }
        }
    }

    // ----------------------------------------------------------------- helpers
    private fun planFresh(info: ProbeInfo, useRange: Boolean, minChunk: Long, target: Int): List<Chunk> {
        val length = info.contentLength
        if (!useRange) {
            return listOf(Chunk(start = 0L, end = length))
        }
        val parts = ChunkPlan.countFor(length!!, target, minChunk)
        return ChunkPlan.plan(length, parts)
    }

    private suspend fun restore(info: ProbeInfo, partFile: File): List<Chunk>? {
        val entry = journal.load(info.finalUrl)
            ?: return refuse("no journal entry")
        val verdict = ResumePolicy.check(
            entryLength = entry.length,
            nowLength = info.contentLength,
            entryValidator = entry.validator,
            nowValidator = info.validator,
            partFileLength = if (partFile.exists()) partFile.length() else null,
            planSize = entry.chunks.size,
        )
        if (verdict != ResumePolicy.Verdict.Usable) return refuse("journal rejected: $verdict")
        return entry.chunks.map { snapshot ->
            Chunk(
                start = snapshot.start,
                end = snapshot.end,
                progress = snapshot.progress,
                done = snapshot.done,
            )
        }
    }

    /** A rejected journal means starting over; a silent one means nobody can tell why. */
    private fun refuse(reason: String): List<Chunk>? {
        log.i("resume: $reason - starting from zero")
        return null
    }

    private suspend fun saveJournal(info: ProbeInfo, scheduler: ChunkScheduler) {
        journal.save(
            Journal.Entry(
                url = info.finalUrl,
                length = info.contentLength,
                validator = info.validator,
                chunks = scheduler.snapshots(),
            )
        )
    }

    private fun emitProgress(downloaded: Long, total: Long?, speed: Double, scheduler: ChunkScheduler) {
        onProgress(
            DownloadProgress(
                downloadedBytes = downloaded,
                totalBytes = total,
                bytesPerSecond = speed,
                connections = scheduler.aliveWorkers,
                chunksDone = scheduler.doneChunks(),
                chunksTotal = scheduler.totalChunks(),
            )
        )
    }
}
