package com.madrestacoshop.orderpad.printing

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A stand-in printer for emulators and automated tests. Every accepted result
 * is marked simulated, so it can never read as a real print.
 */
class SimulatedPrinter : ReceiptPrinter, SimulationControls {
    override val kind = PrinterKind.SIMULATED
    private val mutableState = MutableStateFlow(stateFor(SimulatedMode.READY))
    override val state = mutableState.asStateFlow()

    /** Every job that reached the "printer", oldest first. */
    val jobs = mutableListOf<PaperJob>()

    override var mode: SimulatedMode = SimulatedMode.READY
        set(value) {
            field = value
            mutableState.value = stateFor(value)
        }

    override suspend fun check(): PrinterState = stateFor(mode).also { mutableState.value = it }

    override suspend fun requestAccess(): Boolean = mode != SimulatedMode.DISCONNECTED

    override suspend fun send(job: PaperJob): SendResult {
        val current = mode
        current.blocked()?.let { (code, message) -> return SendResult.Failed(code, "$message Nothing was sent.") }
        if (current == SimulatedMode.FAILS_BEFORE_SEND) {
            return SendResult.Failed(FailureCode.PRINTER_BUSY, "Simulated failure before sending. Nothing was sent.")
        }
        delay(if (current == SimulatedMode.SLOW) 8_000 else 300)
        jobs.add(job)
        if (current == SimulatedMode.DIES_MID_SEND) {
            return SendResult.Unknown(FailureCode.TRANSPORT, "Simulated break while sending. A ticket may have printed.")
        }
        return SendResult.Accepted("Simulated print. Nothing is on paper.", confirmed = true, simulated = true)
    }

    private fun SimulatedMode.blocked(): Pair<FailureCode, String>? = when (this) {
        SimulatedMode.PAPER_OUT -> FailureCode.PAPER_OUT to "The printer is out of paper."
        SimulatedMode.COVER_OPEN -> FailureCode.COVER_OPEN to "The printer cover is open."
        SimulatedMode.DISCONNECTED -> FailureCode.DISCONNECTED to "No printer found."
        else -> null
    }

    private fun stateFor(mode: SimulatedMode): PrinterState {
        val ok = HardwareStatus(online = true, coverOpen = false, paperOut = false, paperNearEnd = false, error = false)
        val name = "Simulated TM-T88V"
        return when (mode) {
            SimulatedMode.DISCONNECTED ->
                PrinterState(PrinterLink.NOT_CONNECTED, "No printer found (simulated).")
            SimulatedMode.PAPER_OUT ->
                PrinterState(PrinterLink.READY, "The printer is out of paper.", ok.copy(paperOut = true), name)
            SimulatedMode.COVER_OPEN ->
                PrinterState(PrinterLink.READY, "The printer cover is open.", ok.copy(coverOpen = true), name)
            SimulatedMode.PAPER_LOW ->
                PrinterState(PrinterLink.READY, "Ready. Paper is low.", ok.copy(paperNearEnd = true), name)
            else -> PrinterState(PrinterLink.READY, "Ready (simulated).", ok, name)
        }
    }
}
