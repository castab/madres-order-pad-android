package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.Tally
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/* What travels between the tablet and the station, under /v1. */

val wireJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

enum class PrinterKind { NETWORK, SIMULATED }

/** CHECKING and UNREACHABLE are the tablet's own; the station reports the rest. */
enum class PrinterLink { CHECKING, READY, NOT_CONNECTED, UNAVAILABLE, UNREACHABLE }

@Serializable
data class HardwareStatus(
    val online: Boolean,
    val coverOpen: Boolean,
    val paperOut: Boolean,
    val paperNearEnd: Boolean,
    val error: Boolean,
    /** This printer never says when paper is low. */
    val lowUnknown: Boolean = false,
) {
    /** The first thing stopping a print, or null. Low paper never blocks. */
    val blocker: String?
        get() = when {
            coverOpen -> "The printer cover is open."
            paperOut -> "The printer is out of paper."
            error -> "The printer reports an error. Turn it off and on, then check it."
            !online -> "The printer is offline."
            else -> null
        }
}

/** What the station says on its own over the live stream, each time as a whole. */
sealed interface Live

@Serializable
data class PrinterState(
    val link: PrinterLink,
    val message: String = "",
    /** Null before the station has said. */
    val kind: PrinterKind? = null,
    /** Null when the printer couldn't be asked; unknown stays unknown. */
    val hardware: HardwareStatus? = null,
    val device: String = "",
) : Live {
    /** Why an order can't be sent now, or null when it may be tried. */
    val blocker: String?
        get() = if (link == PrinterLink.READY) hardware?.blocker else message

    val paperLow: Boolean get() = hardware?.paperNearEnd == true

    companion object {
        val CHECKING = PrinterState(PrinterLink.CHECKING, "Checking the printer…")
    }
}

/** Every tablet signed in to the station, this one included. */
@Serializable
data class SignedIn(val devices: List<SignedInDevice> = emptyList()) : Live

@Serializable
data class SignedInDevice(val id: String, val name: String)

@Serializable
enum class AttemptStatus {
    @SerialName("accepted") ACCEPTED,
    @SerialName("failed") FAILED,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class Attempt(
    val id: String,
    val ticketId: String,
    val createdAtMillis: Long,
    val reprint: Boolean,
    val customerCopy: Boolean,
    /** Null while the outcome is still pending. */
    val status: AttemptStatus? = null,
    val code: String? = null,
    val message: String? = null,
    val acknowledged: Boolean = false,
) {
    /** Paper may or may not exist and nobody has checked yet. */
    val unresolved: Boolean get() = status == AttemptStatus.UNKNOWN && !acknowledged
}

/** An order the station keeps, with every try at printing it, oldest first. */
@Serializable
data class SavedOrder(val ticket: OrderTicket, val attempts: List<Attempt> = emptyList()) {
    /** Whether it came with a customer slip. Reprints repeat the original, so any attempt can say. */
    val customerCopy: Boolean get() = (attempts.firstOrNull { !it.reprint } ?: attempts.firstOrNull())?.customerCopy == true
}

@Serializable
data class RecentOrders(val orders: List<SavedOrder>)

/** The orders still to make, oldest first, and the last few finished, newest first: every tablet's. */
@Serializable
data class Queue(
    /** One setting for every tablet. While it is off both lists are empty. */
    val enabled: Boolean = false,
    val open: List<SavedOrder> = emptyList(),
    val done: List<SavedOrder> = emptyList(),
) : Live

/** What one print request came to. */
@Serializable
data class Outcome(
    val status: AttemptStatus? = null,
    val code: String = "",
    val message: String = "",
    val confirmed: Boolean = false,
    val simulated: Boolean = false,
)

@Serializable
data class Printed(
    val ticket: OrderTicket,
    /** Has an empty ID when the station couldn't read it back. */
    val attempt: Attempt? = null,
    val outcome: Outcome,
    val problem: String? = null,
)

/** The station's answer about a request whose reply never arrived. */
@Serializable
data class Resolved(
    val found: Boolean,
    val attempt: Attempt? = null,
    val ticket: OrderTicket? = null,
)

/** Everything the station knows that this tablet shows. */
@Serializable
data class StationView(
    val menu: Menu,
    val nextNumber: Long,
    val lastTicket: OrderTicket? = null,
    val lastTicketAttempts: List<Attempt> = emptyList(),
    val latestAttempt: Attempt? = null,
    /** What [latestAttempt] printed, which may be older than [lastTicket]. */
    val latestTicket: OrderTicket? = null,
    val today: Tally = Tally(),
    val printer: PrinterState,
    val printing: Boolean = false,
    val problem: String? = null,
)

/** The tablet's clock and zone: order times and Today follow them, not the station's. */
@Serializable
data class Clock(val at: Long, val zone: String, val utcOffsetSeconds: Int)

@Serializable
data class SubmitRequest(
    val draftId: String,
    val attemptId: String,
    val name: String,
    val plates: List<Plate>,
    val customerCopy: Boolean,
    val at: Long,
    val zone: String,
    val utcOffsetSeconds: Int,
)

@Serializable
data class PreviewRequest(
    val name: String,
    val plates: List<Plate>,
    val customerCopy: Boolean,
    val at: Long,
    val zone: String,
    val utcOffsetSeconds: Int,
)

@Serializable
data class ReprintRequest(val attemptId: String, val checkedOutput: Boolean, val customerCopy: Boolean)

/** The simulated printer's failure rehearsals. */
@Serializable
enum class SimulatedMode(val label: String) {
    READY("Ready"),
    PAPER_LOW("Paper low"),
    PAPER_OUT("Paper out"),
    COVER_OPEN("Cover open"),
    DISCONNECTED("Unplugged"),
    FAILS_BEFORE_SEND("Fails before sending"),
    DIES_MID_SEND("Breaks mid-send"),
    SLOW("Slow (8 s)"),
}
