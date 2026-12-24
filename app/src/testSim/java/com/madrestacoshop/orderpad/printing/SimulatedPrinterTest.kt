package com.madrestacoshop.orderpad.printing

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val job = PaperJob(listOf(PaperLine(listOf(Run("x"))), PaperCut(compact = false)))

class SimulatedPrinterTest {
    @Test
    fun `an accepted result is always marked simulated`() = runTest {
        val result = SimulatedPrinter().send(job) as SendResult.Accepted
        assertTrue(result.simulated)
        assertTrue(result.message.contains("Nothing is on paper"))
    }

    @Test
    fun `failure rehearsals send nothing or report uncertainty`() = runTest {
        val printer = SimulatedPrinter()
        listOf(
            SimulatedMode.PAPER_OUT,
            SimulatedMode.COVER_OPEN,
            SimulatedMode.DISCONNECTED,
            SimulatedMode.FAILS_BEFORE_SEND,
        ).forEach {
            printer.mode = it
            assertTrue(it.name, printer.send(job) is SendResult.Failed)
        }
        assertEquals(0, printer.jobs.size)
        printer.mode = SimulatedMode.DIES_MID_SEND
        assertTrue(printer.send(job) is SendResult.Unknown)
        assertEquals(1, printer.jobs.size)
    }
}
