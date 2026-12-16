package ir.idm.app.service

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import ir.idm.app.IdmApp
import ir.idm.app.R
import ir.idm.app.data.AppEngineLog
import ir.idm.app.data.ConnectionBudget
import ir.idm.app.data.DebugLog
import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.Folders
import ir.idm.app.data.MediaCategory
import ir.idm.app.data.Schedule
import ir.idm.app.data.MediaPublisher
import ir.idm.app.engine.DownloadCancelledException
import ir.idm.app.engine.DownloadEngine
import ir.idm.app.net.HttpSource
import ir.idm.core.DownloadProgress
import ir.idm.core.DownloadResult
import ir.idm.core.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground service (type `dataSync`) that owns the download queue.
 *
 * Several downloads may run at once, bounded by the user's "parallel downloads" setting.
 * Nothing lives only in memory: a killed process leaves a queue in Room and chunk offsets
 * in the journal, so the next run picks up where this one stopped.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards the three maps below; never held across a suspension point. */
    private val lock = Any()
    private val jobs = mutableMapOf<Long, Job>()
    private val engines = mutableMapOf<Long, DownloadEngine>()
    private val pauseRequested = mutableSetOf<Long>()

    private var inForeground = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val connectivity: ConnectivityManager?
        get() = getSystemService(ConnectivityManager::class.java)

    /** Wi-Fi coming back resumes what "Wi-Fi only" parked; going away pauses what is running. */
    private val lastMetered = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            recheckNetwork()
        }

        override fun onLost(network: Network) {
            recheckNetwork()
        }
    }

    private val app: IdmApp get() = application as IdmApp
    private val repository get() = app.repository

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        scope.launch {
            val orphans = repository.recoverInterrupted()
            if (orphans > 0) DebugLog.add("service", "recovered $orphans interrupted download(s)")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (intent.getLongExtra(EXTRA_ID, -1L) > 0L) {
                    ensureForeground()
                    pump()
                } else {
                    stopIfIdle()
                }
            }
            ACTION_RESUME -> {
                val id = intent.getLongExtra(EXTRA_ID, -1L)
                if (id > 0L) {
                    ensureForeground()
                    scope.launch {
                        repository.markQueued(id)
                        pump()
                    }
                }
            }
            ACTION_PAUSE -> pause(intent.getLongExtra(EXTRA_ID, -1L))
            ACTION_CANCEL -> cancel(intent.getLongExtra(EXTRA_ID, -1L))
            ACTION_PAUSE_ALL -> scope.launch {
                val running = synchronized(lock) { engines.keys.toList() }
                running.forEach { pause(it) }
                // Only rows with no engine behind them are orphans; the ones above are being
                // paused by their own engines, which also write the row.
                val orphans = repository.pauseRunningExcept(running.toSet())
                val parked = repository.pauseQueued()
                DebugLog.add(
                    "service",
                    "pause all: ${running.size} running, $orphans orphans, $parked queued parked",
                )
                if (synchronized(lock) { jobs.isEmpty() }) stopIfIdle()
            }
            ACTION_RESUME_ALL -> scope.launch {
                val resumed = repository.requeueAllParked()
                DebugLog.add("service", "resume all: $resumed")
                pump()
                if (synchronized(lock) { jobs.isEmpty() }) stopIfIdle()
            }
            ACTION_SCHEDULE_CHECK -> {
                DebugLog.add("service", "schedule tick")
                pump()
            }
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ the queue
    private val pumping = AtomicBoolean(false)
    private val pumpAgain = AtomicBoolean(false)

    /**
     * Starts as many queued downloads as the concurrency setting allows.
     *
     * Coalescing, not fire-and-forget: a second pump that arrives while one is running sets a
     * flag instead of racing it, and [stopIfIdle] refuses to stop the service while a pump is
     * in flight. The old code let `stopIfIdle()` run before the pump coroutine had registered
     * its jobs, which stopped the service and left rows stuck in RUNNING - which is why
     * "pause all" worked once and then stopped working.
     */
    private fun pump() {
        pumpAgain.set(true)
        if (!pumping.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (pumpAgain.getAndSet(false)) runPump()
            } finally {
                pumping.set(false)
            }
            stopIfIdle()
        }
    }

    private suspend fun runPump() {
        val settings = app.settingsStore.current()
        armSchedule(settings.schedule)
        if (!settings.schedule.isOpen(nowMinute())) {
            // Outside the window nothing starts, and whatever is running stops where it is.
            val running = synchronized(lock) { engines.keys.toList() }
            if (running.isNotEmpty()) {
                DebugLog.add("service", "schedule closed: pausing ${running.size} download(s)")
                running.forEach { pause(it) }
            }
            return
        }
        val limit = settings.maxConcurrentDownloads
        val queued = repository.queued().map { it.id }
        val running = synchronized(lock) { jobs.keys.toSet() }
        val toStart = QueuePolicy.nextToStart(queued, running.size, limit).filterNot { it in running }
        toStart.forEach { id -> startJob(id) }
    }

    private fun startJob(id: Long) {
        DebugLog.add("service", "starting download $id")
        val job = scope.launch(start = CoroutineStart.LAZY) { runDownload(id) }
        synchronized(lock) {
            if (jobs.containsKey(id)) return
            jobs[id] = job
        }
        job.start()
    }

    private fun nowMinute(): Int {
        val now = Calendar.getInstance()
        return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    }

    /**
     * Wakes the service at the boundaries of the download window. Inexact alarms on purpose:
     * exact ones need a special permission, and a minute of slop on a four-hour window
     * costs nothing.
     */
    private fun armSchedule(schedule: Schedule) {
        if (!schedule.enabled) {
            cancelAlarm(REQ_SCHEDULE_OPEN)
            cancelAlarm(REQ_SCHEDULE_CLOSE)
            return
        }
        val now = nowMinute()
        val toOpen = schedule.minutesUntilOpen(now)
        if (toOpen > 0) {
            setAlarm(REQ_SCHEDULE_OPEN, toOpen)
        } else {
            cancelAlarm(REQ_SCHEDULE_OPEN)
            val toClose = ((schedule.endMinute - now) + 1440) % 1440
            if (toClose > 0) setAlarm(REQ_SCHEDULE_CLOSE, toClose)
        }
    }

    private fun setAlarm(requestCode: Int, inMinutes: Int) {
        val manager = getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(this, DownloadService::class.java).apply { action = ACTION_SCHEDULE_CHECK }
        val pending = PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            manager.set(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + inMinutes * 60_000L + 5_000L,
                pending,
            )
        }.onFailure { DebugLog.add("service", "could not arm the schedule alarm: ${it.message}") }
    }

    private fun cancelAlarm(requestCode: Int) {
        val manager = getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(this, DownloadService::class.java).apply { action = ACTION_SCHEDULE_CHECK }
        val pending = PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.cancel(pending)
    }

    private fun recheckNetwork() {
        scope.launch {
            val settings = app.settingsStore.current()
            val metered = NetworkPolicy.isMetered(this@DownloadService)
            val blocked = settings.blocksMeteredNetwork(metered)
            // Phones report capability changes every few seconds (VoLTE, Wi-Fi calling); only a
            // real change of metered-ness is worth a database query and a log line.
            if (lastMetered.getAndSet(metered) == metered) return@launch
            DebugLog.add("service", "network changed: metered=$metered")
            if (blocked) {
                synchronized(lock) { engines.keys.toList() }.forEach { pause(it) }
            } else {
                val requeued = repository.requeueWaitingForWifi(NetworkPolicy::isWaitingForWifi)
                if (requeued > 0) DebugLog.add("service", "wifi is back: $requeued download(s) re-queued")
                if (requeued > 0) {
                    ensureForeground()
                    pump()
                }
            }
        }
    }

    private suspend fun runDownload(id: Long) {
        try {
            runDownloadInner(id)
        } catch (cancelled: CancellationException) {
            // The service is going away (stopSelf, process death, an OEM kill). Keep the bytes
            // and leave the row resumable, instead of a row that claims to be running forever.
            withContext(NonCancellable) {
                val entity = runCatching { repository.find(id) }.getOrNull()
                if (entity != null && entity.state == DownloadState.RUNNING.name) {
                    DebugLog.add("service", "download $id interrupted; parked as paused")
                    runCatching {
                        repository.markFinished(id, DownloadState.PAUSED, entity.downloadedBytes)
                    }
                }
            }
            throw cancelled
        }
    }

    private suspend fun runDownloadInner(id: Long) {
        val entity = repository.find(id)
        if (entity == null) {
            finishJob(id)
            return
        }

        if (!NetworkPolicy.isOnline(this)) {
            repository.markFinished(id, DownloadState.PAUSED, entity.downloadedBytes, "no network")
            finishJob(id)
            return
        }

        val settings = app.settingsStore.current()
        if (settings.blocksMeteredNetwork(NetworkPolicy.isMetered(this))) {
            repository.markFinished(
                id,
                DownloadState.PAUSED,
                entity.downloadedBytes,
                error = NetworkPolicy.WAITING_FOR_WIFI,
            )
            finishJob(id)
            return
        }

        val destination = File(repository.downloadDir(), entity.fileName)
        val lastUpdate = AtomicLong(0L)
        val finished = AtomicBoolean(false)
        val lastBytes = AtomicLong(entity.downloadedBytes)

        repository.markRunning(id, entity.totalBytes, entity.etag)

        val mirrors = entity.mirrorUrls
            ?.split(' ')
            ?.filter { it.isNotBlank() }
            .orEmpty()

        // Several downloads share one link: eight sockets each would be sixteen on a mobile
        // connection, which measured as a crawl. Split the configured budget instead.
        val concurrent = synchronized(lock) { jobs.size }.coerceAtLeast(1)
        val connectionsEach = ConnectionBudget.perDownload(settings.maxConnections, concurrent)
        if (concurrent > 1) {
            DebugLog.add("service", "$concurrent parallel: $connectionsEach connections each")
        }

        val engine = DownloadEngine(
            source = HttpSource(app.httpClient),
            mirrors = mirrors,
            journal = repository.journalFor(id),
            scope = scope,
            maxConnections = connectionsEach,
            speedLimitBps = settings.speedLimitBytesPerSecond,
            log = AppEngineLog,
            onProgress = { progress ->
                lastBytes.set(progress.downloadedBytes)
                if (!finished.get()) onProgress(id, progress, lastUpdate)
            },
        )
        synchronized(lock) {
            engines[id] = engine
            // A pause that arrived before the engine existed must still be honoured.
            if (pauseRequested.contains(id)) engine.cancel()
        }

        val result: DownloadResult? = try {
            engine.download(entity.url, destination)
        } catch (cancelled: DownloadCancelledException) {
            null
        } catch (error: Exception) {
            repository.markFinished(id, DownloadState.FAILED, lastBytes.get(), error = error.message)
            finishJob(id)
            return
        }

        finished.set(true)

        val paused = synchronized(lock) { pauseRequested.contains(id) }
        val outcome = outcomeState(result?.state, paused)

        when {
            outcome == DownloadState.COMPLETED && result != null ->
                publishAndFinish(id, entity.fileName, entity.mimeType, result)

            outcome == DownloadState.PAUSED || outcome == DownloadState.CANCELLED -> {
                val parkedByPolicy = outcome == DownloadState.PAUSED &&
                    settings.blocksMeteredNetwork(NetworkPolicy.isMetered(this))
                DebugLog.add("service", "download $id -> ${outcome.name.lowercase()} at ${lastBytes.get()} bytes")
                repository.markFinished(
                    id,
                    outcome,
                    lastBytes.get(),
                    error = if (parkedByPolicy) NetworkPolicy.WAITING_FOR_WIFI else null,
                )
            }

            result != null -> repository.markFinished(
                id = id,
                state = outcome,
                downloaded = result.bytesWritten,
                averageBps = result.averageBytesPerSecond,
                peakConnections = result.peakConnections,
                fallbackReason = result.fallbackReason,
                sha256 = result.sha256,
                mirrorsUsed = result.mirrorsUsed,
                requests = result.requests,
            )

            else -> repository.markFinished(id, DownloadState.CANCELLED, lastBytes.get())
        }

        finishJob(id)
    }

    /** Writes the finished file where other apps can open it, and records that it happened. */
    private suspend fun publishAndFinish(id: Long, fileName: String, mimeType: String, result: DownloadResult) {
        val settings: DownloadSettings = app.settingsStore.current()
        val category: MediaCategory = Folders.categoryOf(mimeType, fileName)
        val folder = Folders.relativeFolderFor(category, settings)
        val published = MediaPublisher.publish(this, File(result.file), fileName, mimeType, folder, category)
        repository.markFinished(
            id = id,
            state = result.state,
            downloaded = result.bytesWritten,
            uri = published?.toString(),
            averageBps = result.averageBytesPerSecond,
            peakConnections = result.peakConnections,
            fallbackReason = result.fallbackReason,
            sha256 = result.sha256,
            mirrorsUsed = result.mirrorsUsed,
            requests = result.requests,
        )
        if (published != null && settings.notifyOnFinish) {
            getSystemService(android.app.NotificationManager::class.java)?.notify(
                Notifications.doneId(id),
                Notifications.finished(this, fileName, published, mimeType, id, alert = true),
            )
        }
        if (published == null) {
            repository.markFinished(
                id = id,
                state = DownloadState.FAILED,
                downloaded = result.bytesWritten,
                averageBps = result.averageBytesPerSecond,
                peakConnections = result.peakConnections,
                error = "downloaded, but could not be published to Downloads",
            )
        }
    }

    private fun finishJob(id: Long) {
        synchronized(lock) {
            engines.remove(id)
            pauseRequested.remove(id)
            jobs.remove(id)
        }
        getSystemService(NotificationManager::class.java)?.cancel(Notifications.notificationId(id))
        if (synchronized(lock) { jobs.isEmpty() }) {
            stopIfIdle()
        } else {
            pump()
        }
    }

    // ------------------------------------------------------------------ actions
    private fun pause(id: Long) {
        if (id <= 0L) return
        val engine = synchronized(lock) {
            pauseRequested.add(id)
            engines[id]
        }
        DebugLog.add("service", "pause requested for $id (engine=${engine != null})")
        if (engine != null) {
            engine.cancel()
        } else {
            scope.launch {
                val entity = repository.find(id)
                if (entity != null &&
                    (entity.state == DownloadState.QUEUED.name || entity.state == DownloadState.RUNNING.name)
                ) {
                    repository.markFinished(id, DownloadState.PAUSED, entity.downloadedBytes)
                }
                // Nothing was running: this service exists only for that one write.
                if (synchronized(lock) { jobs.isEmpty() }) stopIfIdle()
            }
        }
    }

    private fun cancel(id: Long) {
        if (id <= 0L) return
        val engine = synchronized(lock) {
            pauseRequested.remove(id)
            engines[id]
        }
        DebugLog.add("service", "cancel requested for $id (engine=${engine != null})")
        if (engine != null) {
            engine.cancel()
        } else {
            scope.launch {
                val entity = repository.find(id)
                if (entity != null) {
                    repository.markFinished(id, DownloadState.CANCELLED, entity.downloadedBytes)
                }
                if (synchronized(lock) { jobs.isEmpty() }) stopIfIdle()
            }
        }
    }

    private fun onProgress(id: Long, progress: DownloadProgress, lastUpdate: AtomicLong) {
        val now = System.currentTimeMillis()
        if (now - lastUpdate.get() < 500L) return
        lastUpdate.set(now)

        val notification = Notifications.build(this, getString(R.string.download_in_progress), progress, id)
        getSystemService(NotificationManager::class.java)
            ?.notify(Notifications.notificationId(id), notification)

        scope.launch {
            repository.updateProgress(
                id,
                progress.downloadedBytes,
                progress.totalBytes,
                progress.connections,
                progress.bytesPerSecond,
            )
        }
    }

    // ------------------------------------------------------------------ lifecycle
    private fun ensureForeground() {
        if (inForeground) return
        // Some OEM builds refuse the promotion (or the type); a download in the background is
        // still better than a crash, so the failure is logged and the run continues.
        val ok = runCatching {
            ServiceCompat.startForeground(
                this,
                Notifications.SUMMARY_ID,
                Notifications.summary(this, synchronized(lock) { jobs.size }),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }.onFailure { DebugLog.add("service", "startForeground refused: ${it.message}") }.isSuccess
        inForeground = ok
        if (ok) acquireLocks()
    }

    private fun stopIfIdle() {
        if (pumping.get()) return
        if (synchronized(lock) { jobs.isNotEmpty() }) return
        releaseLocks()
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "idm:download").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        }
        if (wifiLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "idm:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock = null
    }

    override fun onDestroy() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        synchronized(lock) { engines.values.toList() }.forEach { runCatching { it.cancel() } }
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ir.idm.app.START"
        const val ACTION_CANCEL = "ir.idm.app.CANCEL"
        const val ACTION_PAUSE = "ir.idm.app.PAUSE"
        const val ACTION_RESUME = "ir.idm.app.RESUME"
        const val ACTION_PAUSE_ALL = "ir.idm.app.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "ir.idm.app.RESUME_ALL"
        const val ACTION_SCHEDULE_CHECK = "ir.idm.app.SCHEDULE_CHECK"

        private const val REQ_SCHEDULE_OPEN = 71
        private const val REQ_SCHEDULE_CLOSE = 72
        const val EXTRA_ID = "downloadId"
        const val EXTRA_URL = "url"

        fun start(context: Context, id: Long, url: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_URL, url)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        /** Re-queue a paused download and let the pump decide when it starts. */
        fun resume(context: Context, id: Long) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_RESUME
                putExtra(EXTRA_ID, id)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun pauseAll(context: Context) {
            context.startService(
                Intent(context, DownloadService::class.java).apply { action = ACTION_PAUSE_ALL },
            )
        }

        fun resumeAll(context: Context) {
            context.startService(
                Intent(context, DownloadService::class.java).apply { action = ACTION_RESUME_ALL },
            )
        }

        fun pause(context: Context, id: Long) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_ID, id)
            }
            context.startService(intent)
        }

        fun cancel(context: Context, id: Long) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_ID, id)
            }
            context.startService(intent)
        }
    }
}
