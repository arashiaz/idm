package ir.idm.app

import ir.idm.app.service.QueuePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuePolicyTest {

    @Test
    fun startsUpToTheLimitInQueueOrder() {
        assertEquals(listOf(1L, 2L), QueuePolicy.nextToStart(listOf(1, 2, 3), running = 0, limit = 2))
    }

    @Test
    fun respectsWhatIsAlreadyRunning() {
        assertEquals(listOf(3L), QueuePolicy.nextToStart(listOf(3, 4), running = 1, limit = 2))
        assertTrue(QueuePolicy.nextToStart(listOf(3, 4), running = 2, limit = 2).isEmpty())
    }

    @Test
    fun aSillyLimitNeverStopsTheQueue() {
        assertEquals(listOf(7L), QueuePolicy.nextToStart(listOf(7, 8), running = 0, limit = 0))
    }
}
