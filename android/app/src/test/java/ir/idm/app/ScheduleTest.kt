package ir.idm.app

import ir.idm.app.data.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window decides whether a download may start; getting it wrong silently freezes the app. */
class ScheduleTest {

    private val night = Schedule(enabled = true, startMinute = 2 * 60, endMinute = 6 * 60)

    @Test
    fun insideTheWindowIsOpen() {
        assertTrue(night.isOpen(2 * 60))
        assertTrue(night.isOpen(5 * 60 + 59))
        assertFalse("the end minute belongs to the next window", night.isOpen(6 * 60))
        assertFalse(night.isOpen(9 * 60))
    }

    @Test
    fun aWindowMayCrossMidnight() {
        val late = Schedule(enabled = true, startMinute = 23 * 60, endMinute = 2 * 60)
        assertTrue(late.isOpen(23 * 60 + 30))
        assertTrue(late.isOpen(0))
        assertTrue(late.isOpen(1 * 60 + 59))
        assertFalse(late.isOpen(12 * 60))
    }

    @Test
    fun aDisabledOrEmptyWindowNeverBlocks() {
        assertTrue(night.copy(enabled = false).isOpen(12 * 60))
        assertTrue(night.copy(startMinute = 0, endMinute = 0).isOpen(12 * 60))
    }

    @Test
    fun minutesUntilOpenCountsForwardAcrossMidnight() {
        assertEquals(0, night.minutesUntilOpen(3 * 60))
        assertEquals(2 * 60, night.minutesUntilOpen(0))
        val late = Schedule(enabled = true, startMinute = 23 * 60, endMinute = 2 * 60)
        assertEquals(60, late.minutesUntilOpen(22 * 60))
    }

    @Test
    fun garbageMinutesAreClamped() {
        assertEquals(1439, Schedule(startMinute = 99999, endMinute = -5).sanitized().startMinute)
        assertEquals(0, Schedule(startMinute = 99999, endMinute = -5).sanitized().endMinute)
    }
}
