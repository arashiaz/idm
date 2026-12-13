package ir.idm.app

import ir.idm.app.engine.DiskProbe
import ir.idm.app.engine.DownloadEngine
import ir.idm.app.engine.EngineLog
import ir.idm.app.net.HttpSource
import ir.idm.core.InMemoryJournal
import ir.idm.core.Journal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.security.MessageDigest
import kotlin.random.Random

/** One pooled client for the whole test run: no TLS, no keep-alive surprises. */
val sharedClient: OkHttpClient by lazy { OkHttpClient() }

fun payloadOf(size: Int, seed: Int = 42): ByteArray = Random(seed).nextBytes(size)

fun sha256Of(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

/** Engine wired to look like production, minus logcat and minus a real StatFs. */
fun testEngine(
    journal: Journal = InMemoryJournal(),
    maxConnections: Int = 4,
    minChunkSize: Long = 32L * 1024,
    maxRetries: Int = 1,
    adaptive: Boolean = true,
    disk: DiskProbe = DiskProbe { Long.MAX_VALUE },
    speedLimitBps: Long = 0L,
    mirrors: List<String> = emptyList(),
    log: EngineLog = EngineLog.None,
): DownloadEngine = DownloadEngine(
    source = HttpSource(sharedClient),
    journal = journal,
    scope = CoroutineScope(Dispatchers.IO),
    maxConnections = maxConnections,
    minChunkSize = minChunkSize,
    maxRetries = maxRetries,
    adaptive = adaptive,
    log = log,
    diskProbe = disk,
    speedLimitBps = speedLimitBps,
    mirrors = mirrors,
)

/** Prints the engine's own log so a failing CI run explains itself. */
object DiagLog : EngineLog {
    override fun i(message: String) = System.out.println("DIAG $message")
    override fun d(message: String) = System.out.println("DIAG $message")
}

fun diag(message: String) = System.out.println("DIAG $message")
