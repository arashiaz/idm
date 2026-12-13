package ir.idm.app.service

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
import ir.idm.app.data.MediaPublisher
import ir.idm.app.engine.DownloadEngine
import ir.idm.app.engine.DownloadCancelledException
import ir.idm.app.net.HttpSource
import ir.idm.core.DownloadProgress
import ir.idm.core.DownloadResult
import ir.idm.core.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground service (type `dataSync`) that owns the download jobs.
 *
 * Android kills background work aggressively, so the engine only runs while this
 * service holds a foreground notification, a partial wake lock and - on Wi-Fi - a
 * high-performance Wi-Fi lock. All state lives in Room, so a kill is survivable.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var engine: DownloadEngine? = null
    /** Set when the user asked to pause, so the cancelled run is stored as PAUSED, not CANCELLED. */
    private val pauseRequested = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getLongExtra(EXTRA_ID, -1L)
                val url = intent.getStringExtra(EXTRA_URL)
                if (id <= 0L || url.isNullOrBlank()) {
                    stopSelf()
                } else {
                    start(id, url)
                }
            }
            ACTION_PAUSE -> {
                pauseRequested.set(true)
                engine?.cancel()
            }
            ACTION_CANCEL -> {
                pauseRequested.set(false)
                engine?.cancel()
            }
        }
        return START_NOT_STICKY
    }

    private fun start(id: Long, url: String) {
        val notification = Notifications.build(this, getString(R.string.download_starting), null, id)
        ServiceCompat.startForeground(
            this,
            Notifications.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        acquireLocks()
        job = scope.launch { runDownload(id, url) }
    }

    private suspend fun runDownload(id: Long, url: String) {
        val app = application as IdmApp
        val repository = app.repository
        val entity = repository.find(id) ?: run {
            stopSelf()
            return
        }

        if (!NetworkPolicy.isOnline(this)) {
            repository.markFinished(id, DownloadState.PAUSED, entity.downloadedBytes, "no network")
            stopSelf()
            return
        }

        val settings = app.settingsStore.current()
        if (settings.blocksMeteredNetwork(NetworkPolicy.isMetered(this))) {
            repository.markFinished(
                id,
                DownloadState.PAUSED,
                entity.downloadedBytes,
                error = "waiting for Wi-Fi (Wi-Fi only is on)",
            )
            stopSelf()
            return
        }

        val destination = File(repository.downloadDir(), entity.fileName)
        val lastUpdate = AtomicLong(0L)
        val finished = AtomicBoolean(false)
        val lastBytes = AtomicLong(entity.downloadedBytes)
        pauseRequested.set(false)

        repository.markRunning(id, entity.totalBytes, entity.etag)

        val engine = DownloadEngine(
            source = HttpSource(app.httpClient),
            journal = repository.journalFor(id),
            scope = scope,
            maxConnections = settings.maxConnections,
            speedLimitBps = settings.speedLimitBytesPerSecond,
            onProgress = { progress ->
                lastBytes.set(progress.downloadedBytes)
                if (!finished.get()) onProgress(id, progress, lastUpdate)
            },
        )
        this.engine = engine

        val result: DownloadResult? = try {
            engine.download(url, destination)
        } catch (cancelled: DownloadCancelledException) {
            null
        } catch (error: Exception) {
            repository.markFinished(id, DownloadState.FAILED, entity.downloadedBytes, error.message)
            Notifications.ensureChannel(this)
            stopForegroundCompat()
            stopSelf()
            return
        }

        finished.set(true)

        if (result == null) {
            val state = if (pauseRequested.get()) DownloadState.PAUSED else DownloadState.CANCELLED
            repository.markFinished(id, state, lastBytes.get())
        } else if (result.state == DownloadState.COMPLETED) {
            // Publish into shared storage so the file is actually openable and visible.
            val published = MediaPublisher.publish(
                this,
                File(result.file),
                entity.fileName,
                entity.mimeType,
            )
            repository.markFinished(
                id = id,
                state = result.state,
                downloaded = result.bytesWritten,
                uri = published?.toString(),
                averageBps = result.averageBytesPerSecond,
                peakConnections = result.peakConnections,
                fallbackReason = result.fallbackReason,
                sha256 = result.sha256,
            )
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
        } else {
            repository.markFinished(
                id = id,
                state = result.state,
                downloaded = result.bytesWritten,
                averageBps = result.averageBytesPerSecond,
                peakConnections = result.peakConnections,
                fallbackReason = result.fallbackReason,
            )
        }

        stopForegroundCompat()
        releaseLocks()
        stopSelf()
    }

    private fun onProgress(id: Long, progress: DownloadProgress, lastUpdate: AtomicLong) {
        val now = System.currentTimeMillis()
        if (now - lastUpdate.get() < 500L) return
        lastUpdate.set(now)

        val notification = Notifications.build(this, getString(R.string.download_in_progress), progress, id)
        val manager = getSystemService(android.app.NotificationManager::class.java)
        manager.notify(Notifications.NOTIFICATION_ID, notification)

        scope.launch {
            (application as IdmApp).repository.updateProgress(
                id,
                progress.downloadedBytes,
                progress.totalBytes,
                progress.connections,
                progress.bytesPerSecond,
            )
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun acquireLocks() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "idm:download").apply {
            setReferenceCounted(false)
            acquire(60 * 60 * 1000L)
        }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "idm:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock = null
    }

    override fun onDestroy() {
        engine?.cancel()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ir.idm.app.START"
        const val ACTION_CANCEL = "ir.idm.app.CANCEL"
        const val ACTION_PAUSE = "ir.idm.app.PAUSE"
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
