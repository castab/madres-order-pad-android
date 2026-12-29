package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.TacoLine
import com.madrestacoshop.orderpad.domain.Tally
import com.madrestacoshop.orderpad.domain.ToppingChange

enum class NoticeKind { SUCCESS, INFO, PROBLEM }

data class Notice(
    val id: Long,
    val kind: NoticeKind,
    val message: String,
    /** Set when the notice offers to print this order again. */
    val reprint: SavedOrder? = null,
    /** Set when the notice offers to put back a line that was just removed. */
    val removed: RemovedLine? = null,
    /** Set when the notice offers to put these orders back in the queue. */
    val reopen: List<String>? = null,
    /** Set when the notice offers to take back a change that made different tacos alike. */
    val toppings: ToppingChange? = null,
)

data class RemovedLine(val plateId: Int, val line: TacoLine)

data class StationState(
    val loading: Boolean = true,
    /** Signed in to a station. Until then only the sign-in screen shows. */
    val paired: Boolean = false,
    /** That station is this tablet itself. */
    val own: Boolean = false,
    /** The screen for joining another station is open, over an order that goes on. */
    val joining: Boolean = false,
    /** Where the joined station is, or the last one was. */
    val address: String = "",
    val signInProblem: String? = null,
    val draftId: String = "",
    val draft: OrderDraft = OrderDraft(),
    /** Whether orders also print a customer slip. Kept from one order to the next. */
    val customerCopy: Boolean = false,
    /** The saved ticket the draft is locked to, if any. */
    val lockedTicket: OrderTicket? = null,
    /** The order on its way to the station. Meanwhile [draft] is already the next one. */
    val sent: HeldOrder? = null,
    /** The next order, held back because the one before it returned to the screen unprinted. */
    val next: HeldOrder? = null,
    /** Someone chose to change the returned order while [next] waits. */
    val resumed: Boolean = false,
    /** A print request still waiting for the station's answer. */
    val pending: PendingPrint? = null,
    val menu: Menu = Menu(),
    val nextNumber: Long = 1,
    val lastTicket: OrderTicket? = null,
    val lastTicketAttempts: List<Attempt> = emptyList(),
    val latestAttempt: Attempt? = null,
    /** What [latestAttempt] printed, which may be older than [lastTicket]. */
    val latestTicket: OrderTicket? = null,
    val today: Tally = Tally(),
    /** The order queue as last heard. Null until then, and when the station is too old to have one. */
    val queue: Queue? = null,
    /** Whether [queue] is current. When it isn't, nothing in it can be changed. */
    val queueLive: Boolean = false,
    /** Orders on their way off the queue. */
    val finishing: Set<String> = emptySet(),
    val printer: PrinterState = PrinterState.CHECKING,
    /** Someone asked for a printer check and it is still showing. */
    val checking: Boolean = false,
    /** A print, or another exclusive action, is in progress. */
    val busy: Boolean = false,
    /** The station is being looked for at another address. */
    val moving: Boolean = false,
    /** What is being sent right now, for the progress message. */
    val sending: String? = null,
    val storageProblem: String? = null,
    val notice: Notice? = null,
) {
    /** An unknown outcome nobody has checked: nothing else prints until they do. */
    val unresolved: Attempt? get() = latestAttempt?.takeIf { it.unresolved }

    /** Nothing about an order is open that only the station it went to can settle. */
    val settled: Boolean get() = pending == null && lockedTicket == null && unresolved == null

    /** The draft on screen was submitted and the station hasn't said what became of it. */
    val awaiting: Boolean get() = pending?.reprint == false && sent == null

    /**
     * An unsent order replaced the one being built. It takes no edits until someone says so, as
     * the next tap was meant for the other one.
     */
    val returned: Boolean
        get() = next != null && !resumed && !awaiting && lockedTicket == null && unresolved == null

    /** Something about a sent order must be dealt with before the next can be taken. */
    val orderNeedsAttention: Boolean
        get() = unresolved != null || returned || (!busy && (awaiting || lockedTicket != null))

    /** This tablet's newest order. */
    val lastOrder: SavedOrder? get() = lastTicket?.let { SavedOrder(it, lastTicketAttempts) }

    /** The order whose outcome is unknown: not always the last one, as older ones can be reprinted. */
    val unresolvedOrder: SavedOrder?
        get() {
            val attempt = unresolved ?: return null
            if (attempt.ticketId == lastTicket?.id) return lastOrder
            return latestTicket?.takeIf { it.id == attempt.ticketId }?.let { SavedOrder(it, listOf(attempt)) }
        }

    /** Whether a saved order can be printed again without anything being settled first. */
    val canReprint: Boolean get() = !busy && unresolved == null && pending == null

    /** Not held up by a print in progress: that is about another order. */
    val canEdit: Boolean get() = !loading && !awaiting && !returned && lockedTicket == null && unresolved == null
}
