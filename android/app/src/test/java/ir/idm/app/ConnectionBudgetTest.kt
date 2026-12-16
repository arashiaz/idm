package ir.idm.app

import ir.idm.app.data.ConnectionBudget
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionBudgetTest {

    @Test
    fun oneDownloadGetsTheWholeBudget() {
        assertEquals(8, ConnectionBudget.perDownload(maxConnections = 8, running = 1))
        assertEquals(8, ConnectionBudget.perDownload(maxConnections = 8, running = 0))
    }

    @Test
    fun theBudgetIsShared() {
        assertEquals(4, ConnectionBudget.perDownload(maxConnections = 8, running = 2))
        assertEquals(2, ConnectionBudget.perDownload(maxConnections = 8, running = 4))
    }

    @Test
    fun itNeverDropsBelowTheMinimum() {
        assertEquals(2, ConnectionBudget.perDownload(maxConnections = 2, running = 3))
        assertEquals(2, ConnectionBudget.perDownload(maxConnections = 16, running = 6))
    }
}
