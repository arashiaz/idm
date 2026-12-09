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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

class DownloadCancelledException : Exception("download cancelled")

/**
 * The adaptive download engine (Android side).
 *
 * Structure is a one-to-one port of `core/engine.py`:
 *  * workers own a byte range at a time and pull chunks from [ChunkScheduler];
 *  * [AdaptiveConcurrencyController] decides how many workers should exist;
 *  * progress is journaled so a killed process resumes from exact offsets;
 *  * 429/403 replays the run with a single connection, resuming from the journal.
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
        var attempt = 0
        var forceSingle = false
        var fallbackReason: String? = null
        while (true) {
            try {
                return runOnce(url, destination, headers, forceSingle, fallbackReason)
            } catch (refused: ParallelRefusedException) {
                if (forceSingle || attempt >= 1) throw refused
                fallbackReason = "server refused parallel connections (HTTP ${refused.status})"
                forceSingle = true
                attempt += 1
            } catch (unsupported: RangeUnsupportedException) {
                if (forceSingle || attempt >= 1) throw unsupported
                fallbackReason = "server does not honour Range"
                forceSingle = true
                attempt += 1
            }
        }
    }

    // ------------------------------------------------------------------ one run
    private suspend fun runOnce(
        url: String,
        destination: File,
        headers: Map<String, String>,
        forceSingle: Boolean,
        fallbackReason: String?,
    ): DownloadResult = coroutineScope {
        ensureActive()
        val startedNanos = System.nanoTime()
        val info = source.probe(url, headers)
        val length = info.contentLength
        val useRange = info.acceptRanges && length != null && !forceSingle
        val effectiveMinChunk = ChunkPlan.chooseMinChunkSize(length, minChunkSize)

        val partFile = File(destination.parentFile, destination.name + ".part")
        destination.parentFile?.mkdirs()

        val restored = if (resume) restore(info, partFile) else null
        if (restored == null) {
            journal.clear(info.finalUrl)
            if (partFile.exists()) partFile.delete()
        }
        val chunks = restored ?: planFresh(info, useRange, effectiveMinChunk, if (adaptive) 3 else maxConnections)
        val resumedBytes = chunks.sumOf { chunk ->
            if (chunk.done) (chunk.end ?: 0L) - chunk.start else chunk.progress - chunk.start
        }

        val sink = FileSink(partFile)
        sink.preallocate(length)

        val maxAvailable = if (length == null) 1 else maxOf(1L, length / effectiveMinChunk).toInt()
        val controller = if (adaptive) {
            AdaptiveConcurrencyController(
                minConnections = minConnections,
                maxConnections = maxConnections,
                initialConnections = 3,
                maxAvailableConnections = maxAvailable,
            )
        } else {
            null
        }
        val initialTarget = controller?.targetConnections
            ?: min(maxConnections, maxAvailable).coerceAtLeast(1)
        val scheduler = ChunkScheduler(chunks, effectiveMinChunk, initialTarget)

        val downloaded = AtomicLong(0L)
        val workers = mutableListOf<Job>()

        fun ensureWorkers(target: Int) {
            val wanted = min(target, maxConnections)
            while (scheduler.aliveWorkers < wanted) {
                scheduler.workerEnter()
                workers += launch(Dispatchers.IO) {
                    workerLoop(scheduler, sink, info.finalUrl, headers, useRange, downloaded)
                }
            }
        }

        var lastBytes = 0L
        var lastNanos = System.nanoTime()
        var lastJournal = 0L
        var lastProgress = 0L

        try {
            ensureWorkers(initialTarget)
            while (true) {
                delay(100)
                if (scheduler.failure != null) break
                if (scheduler.isFinished() || cancelled.get()) break

                val now = System.nanoTime()
                val bytes = downloaded.get()
                val seconds = (now - lastNanos).coerceAtLeast(1L) / 1e9
                val speed = (bytes - lastBytes) / seconds
                lastBytes = bytes
                lastNanos = now

                if (controller != null) {
                    val decision = controller.tick(speed, now)
                    if (decision.targetConnections != scheduler.target) {
                        scheduler.setTarget(decision.targetConnections)
                    }
                }
                ensureWorkers(scheduler.target)

                if (now - lastJournal > 500_000_000L) {
                    saveJournal(info, scheduler)
                    lastJournal = now
                }
                if (now - lastProgress > 250_000_000L) {
                    emitProgress(downloaded.get() + resumedBytes, length, speed, scheduler)
                    lastProgress = now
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
            throw IOException("incomplete download: $written of $length bytes")
        }

        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
        journal.clear(info.finalUrl)

        DownloadResult(
            state = DownloadState.COMPLETED,
            file = destination.absolutePath,
            bytesWritten = written,
            seconds = elapsed,
            averageBytesPerSecond = written / elapsed.coerceAtLeast(0.001),
            peakConnections = scheduler.peakConnections,
            resumedFrom = resumedBytes,
            fallbackReason = fallbackReason,
        )
    }

    // ----------------------------------------------------------------- workers
    private suspend fun workerLoop(
        scheduler: ChunkScheduler,
        sink: FileSink,
        url: String,
        headers: Map<String, String>,
        useRange: Boolean,
        downloaded: AtomicLong,
    ) {
        try {
            while (true) {
                val chunk = scheduler.acquire() ?: return
                var attempts = 0
                while (true) {
                    try {
                        streamChunk(sink, url, headers, chunk, useRange, downloaded)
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

    private fun streamChunk(
        sink: FileSink,
        url: String,
        headers: Map<String, String>,
        chunk: Chunk,
        useRange: Boolean,
        downloaded: AtomicLong,
    ) {
        if (cancelled.get()) throw DownloadCancelledException()

        val startAt = if (useRange) chunk.progress else 0L
        if (!useRange) chunk.progress = 0L

        source.openRange(url, startAt, chunk.end, headers).use { stream ->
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
        val entry = journal.load(info.finalUrl) ?: return null
        if (entry.length == null || entry.length != info.contentLength) return null
        if (entry.validator != info.validator) return null
        if (!partFile.exists() || partFile.length() != info.contentLength) return null
        if (entry.chunks.isEmpty()) return null
        return entry.chunks.map { snapshot ->
            Chunk(
                start = snapshot.start,
                end = snapshot.end,
                progress = snapshot.progress,
                done = snapshot.done,
            )
        }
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
