package ir.idm.app

import ir.idm.app.data.DownloadSettings
import ir.idm.app.service.NetworkPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parked-until-Wi-Fi marker must be recognisable, or nothing ever resumes. */
class NetworkPolicyTest {

    @Test
    fun recognisesWhatItParked() {
        assertTrue(NetworkPolicy.isWaitingForWifi(NetworkPolicy.WAITING_FOR_WIFI))
        assertFalse(NetworkPolicy.isWaitingForWifi("no network"))
        assertFalse(NetworkPolicy.isWaitingForWifi(null))
    }

    @Test
    fun parkingOnlyHappensWhenTheUserAskedForWifiOnly() {
        val strict = DownloadSettings(wifiOnly = true)
        val relaxed = DownloadSettings(wifiOnly = false)
        assertTrue(strict.blocksMeteredNetwork(metered = true))
        assertFalse(relaxed.blocksMeteredNetwork(metered = true))
    }
}
