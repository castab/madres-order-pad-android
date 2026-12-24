package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Tally

enum class NoticeKind { SUCCESS, INFO, PROBLEM }

data class Notice(
    val id: Long,
    val kind: NoticeKind,
    val message: String,
    val offerReprint: Boolean = false,
)

data class StationState(
    val loading: Boolean = true,
    /** Signed in to a station. Until then only the sign-in screen shows. */
    val paired: Boolean = false,
    val address: String = "",
    val signInProblem: String? = null,
    val draftId: String = "",
    val draft: OrderDraft = OrderDraft(),
    val customerCopy: Boolean = false,
    /** The saved ticket the draft is locked to, if any. */
    val lockedTicket: OrderTicket? = null,
    /** A print request still waiting for the station's answer. */
    val pending: PendingPrint? = null,
    val menu: Menu = Menu(),
    val nextNumber: Long = 1,
    val lastTicket: OrderTicket? = null,
    val lastTicketAttempts: List<Attempt> = emptyList(),
    val latestAttempt: Attempt? = null,
    val today: Tally = Tally(),
    val printer: PrinterState = PrinterState.CHECKING,
    /** Someone asked for a printer check and it is still showing. */
    val checking: Boolean = false,
    /** A print, or another exclusive action, is in progress. */
    val busy: Boolean = false,
    /** What is being sent right now, for the progress message. */
    val sending: String? = null,
    val storageProblem: String? = null,
    val notice: Notice? = null,
) {
    /** An unknown outcome nobody has checked: nothing else prints until they do. */
    val unresolved: Attempt? get() = latestAttempt?.takeIf { it.unresolved }

    /** The draft was submitted and the station hasn't said what became of it. */
    val awaiting: Boolean get() = pending?.reprint == false

    val canEdit: Boolean get() = !loading && !busy && !awaiting && lockedTicket == null && unresolved == null
}
