package ir.idm.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The three knobs that actually change how a download behaves.
 *
 * Everything is plain data with a single [sanitized] entry point, so the rules (how few
 * connections are allowed, what "0" means for the speed limit) are unit-tested without
 * touching DataStore or Android at all.
 */
data class DownloadSettings(
    val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
    val wifiOnly: Boolean = false,
    /** How many downloads may run at the same time. */
    val maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT,
    /** 0 means "no limit". */
    val speedLimitKBps: Int = 0,
    /** Announce a finished download (sound, vibration, a tap to open the file). */
    val notifyOnFinish: Boolean = true,
) {
    fun sanitized(): DownloadSettings = copy(
        maxConnections = maxConnections.coerceIn(MIN_CONNECTIONS, MAX_CONNECTIONS),
        speedLimitKBps = speedLimitKBps.coerceIn(0, MAX_SPEED_LIMIT_KBPS),
        maxConcurrentDownloads = maxConcurrentDownloads.coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
    )

    val speedLimitBytesPerSecond: Long
        get() = speedLimitKBps.toLong() * 1024L

    /** The "Wi-Fi only" promise, as a decision the caller can test. */
    fun blocksMeteredNetwork(metered: Boolean): Boolean = wifiOnly && metered

    companion object {
        const val MIN_CONNECTIONS = 2
        const val MAX_CONNECTIONS = 16
        const val DEFAULT_MAX_CONNECTIONS = 8
        const val MIN_CONCURRENT = 1
        const val MAX_CONCURRENT = 4
        const val DEFAULT_MAX_CONCURRENT = 2
        const val SPEED_STEP_KBPS = 128
        const val MAX_SPEED_LIMIT_KBPS = 512 * 1024
    }
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "idm-settings")

/** Persistence for [DownloadSettings]; survives restarts, which is the whole point. */
class SettingsStore(private val context: Context) {

    private object Keys {
        val MAX_CONNECTIONS = intPreferencesKey("max_connections")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_downloads")
        val NOTIFY_ON_FINISH = booleanPreferencesKey("notify_on_finish")
    }

    val settings: Flow<DownloadSettings> = context.settingsDataStore.data.map { prefs ->
        DownloadSettings(
            maxConnections = prefs[Keys.MAX_CONNECTIONS] ?: DownloadSettings.DEFAULT_MAX_CONNECTIONS,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            speedLimitKBps = prefs[Keys.SPEED_LIMIT_KBPS] ?: 0,
            maxConcurrentDownloads = prefs[Keys.MAX_CONCURRENT] ?: DownloadSettings.DEFAULT_MAX_CONCURRENT,
            notifyOnFinish = prefs[Keys.NOTIFY_ON_FINISH] ?: true,
        ).sanitized()
    }

    suspend fun current(): DownloadSettings = settings.first()

    suspend fun setMaxConnections(value: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONNECTIONS] = value }
    }

    suspend fun setWifiOnly(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY] = value }
    }

    suspend fun setMaxConcurrentDownloads(value: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT] = value }
    }

    suspend fun setNotifyOnFinish(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.NOTIFY_ON_FINISH] = value }
    }

    suspend fun setSpeedLimitKBps(value: Int) {
        context.settingsDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = value.coerceAtLeast(0) }
    }
}
