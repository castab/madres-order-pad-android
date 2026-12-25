package com.madrestacoshop.orderpad.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WaitTest {
    @Test
    fun theColorChangesAtFiveAndTenMinutes() {
        assertEquals(listOf(Wait.FINE, Wait.FINE, Wait.LONG, Wait.LONG, Wait.TOO_LONG), listOf(0, 4, 5, 9, 10).map(::waitOf))
    }

    @Test
    fun minutesAreWholeAndNeverNegative() {
        assertEquals(4, minutesWaited(0, 299_999))
        assertEquals(5, minutesWaited(0, 300_000))
        // Sent from a tablet whose clock runs ahead.
        assertEquals(0, minutesWaited(120_000, 0))
        assertEquals(listOf("<1 min", "1 min", "59 min", "1 h 0 min", "2 h 5 min"), listOf(0, 1, 59, 60, 125).map(::waitLabel))
    }
}
