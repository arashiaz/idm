package ir.idm.app

import ir.idm.app.service.outcomeState
import ir.idm.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression: Pause used to end up as CANCELLED because the engine reports CANCELLED. */
class DownloadOutcomeTest {

    @Test
    fun pausingIsNotCancelling() {
        assertEquals(DownloadState.PAUSED, outcomeState(DownloadState.CANCELLED, paused = true))
        assertEquals(DownloadState.CANCELLED, outcomeState(DownloadState.CANCELLED, paused = false))
    }

    @Test
    fun aCancelledJobWithNoResultFollowsThePauseFlag() {
        assertEquals(DownloadState.PAUSED, outcomeState(null, paused = true))
        assertEquals(DownloadState.CANCELLED, outcomeState(null, paused = false))
    }

    @Test
    fun aFinishedFileIsNeverDowngradedByALatePause() {
        assertEquals(DownloadState.COMPLETED, outcomeState(DownloadState.COMPLETED, paused = true))
    }

    @Test
    fun failuresStayFailures() {
        assertEquals(DownloadState.FAILED, outcomeState(DownloadState.FAILED, paused = false))
    }
}
