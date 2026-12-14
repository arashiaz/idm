package ir.idm.app

import android.app.Application
import ir.idm.app.data.DownloadRepository
import ir.idm.app.data.IdmDatabase
import ir.idm.app.data.SettingsStore
import ir.idm.app.service.Notifications
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

class IdmApp : Application() {

    val database: IdmDatabase by lazy { IdmDatabase.get(this) }

    val settingsStore: SettingsStore by lazy { SettingsStore(this) }

    val repository: DownloadRepository by lazy {
        DownloadRepository(database.downloads(), this)
    }

    /**
     * One client for the whole app: the connection pool and the TLS session cache are
     * shared between chunks and between downloads, which is a real speed win on mobile
     * (no handshake per range request).
     */
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // One TCP connection per range, deliberately. Over HTTP/2 every range would be a
            // stream on a single connection, sharing one congestion window: measured 3-5x
            // slower than N sockets on CDN hosts with a high-RTT mobile link.
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
    }
}
