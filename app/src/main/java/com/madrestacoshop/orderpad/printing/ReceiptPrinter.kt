package com.madrestacoshop.orderpad.printing

import kotlinx.coroutines.flow.StateFlow

enum class PrinterKind { USB, SIMULATED, BRIDGE }

enum class PrinterLink { CHECKING, READY, NOT_CONNECTED, PERMISSION_NEEDED, MULTIPLE, UNSUPPORTED, UNAVAILABLE }

data class PrinterState(
    val link: PrinterLink,
    val message: String,
    /** Null when the printer can't be asked; unknown stays unknown. */
    val hardware: HardwareStatus? = null,
    val device: String? = null,
) {
    /** Why an order can't be sent now, or null when it may be tried. */
    val blocker: String?
        get() = if (link == PrinterLink.READY) hardware?.blocker else message

    val paperLow: Boolean get() = hardware?.paperNearEnd == true

    companion object {
        val CHECKING = PrinterState(PrinterLink.CHECKING, "Checking the printer…")
    }
}

enum class FailureCode {
    PERMISSION_DENIED,
    DISCONNECTED,
    COVER_OPEN,
    PAPER_OUT,
    PRINTER_BUSY,
    PRINTER_ERROR,
    TRANSPORT,
    TIMEOUT,
}

sealed interface SendResult {
    val message: String

    /**
     * Positive completion under the transport's contract. [confirmed] means the
     * printer itself answered after processing the job; [simulated] means no
     * paper was involved. Neither verifies the physical output.
     */
    data class Accepted(override val message: String, val confirmed: Boolean, val simulated: Boolean = false) : SendResult

    /** Certain that no print data was submitted. */
    data class Failed(val code: FailureCode, override val message: String) : SendResult

    /** Some or all of the job may have printed. */
    data class Unknown(val code: FailureCode, override val message: String) : SendResult
}

/** One physical (or explicitly simulated) receipt printer. */
interface ReceiptPrinter {
    val kind: PrinterKind
    val state: StateFlow<PrinterState>

    /** Probes the printer. Never sends a print job. */
    suspend fun check(): PrinterState

    /** Asks for access to the printer. Never prints. Returns true when granted. */
    suspend fun requestAccess(): Boolean

    /** Sends one logical job, once. Never retries and never falls back. */
    suspend fun send(job: PaperJob): SendResult
}
