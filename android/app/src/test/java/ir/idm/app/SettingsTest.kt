package ir.idm.app

import ir.idm.app.data.DownloadSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {

    @Test
    fun connectionsAreClampedToSomethingSane() {
        assertEquals(DownloadSettings.MIN_CONNECTIONS, DownloadSettings(maxConnections = 0).sanitized().maxConnections)
        assertEquals(DownloadSettings.MAX_CONNECTIONS, DownloadSettings(maxConnections = 99).sanitized().maxConnections)
        assertEquals(8, DownloadSettings().maxConnections)
    }

    @Test
    fun theSpeedLimitIsOptional() {
        assertEquals(0L, DownloadSettings(speedLimitKBps = 0).speedLimitBytesPerSecond)
        assertEquals(512L * 1024L, DownloadSettings(speedLimitKBps = 512).speedLimitBytesPerSecond)
        assertEquals(0, DownloadSettings(speedLimitKBps = -5).sanitized().speedLimitKBps)
    }

    @Test
    fun parallelDownloadsAreClamped() {
        assertEquals(1, DownloadSettings(maxConcurrentDownloads = 0).sanitized().maxConcurrentDownloads)
        assertEquals(4, DownloadSettings(maxConcurrentDownloads = 99).sanitized().maxConcurrentDownloads)
        assertEquals(2, DownloadSettings().maxConcurrentDownloads)
    }

    @Test
    fun wifiOnlyOnlyBlocksMeteredNetworks() {
        assertTrue(DownloadSettings(wifiOnly = true).blocksMeteredNetwork(metered = true))
        assertFalse(DownloadSettings(wifiOnly = true).blocksMeteredNetwork(metered = false))
        assertFalse(DownloadSettings(wifiOnly = false).blocksMeteredNetwork(metered = true))
    }
}
