package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.data.Attempt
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
    val draftId: String = "",
    val revision: Long = 0,
    val draft: OrderDraft = OrderDraft(),
    val customerCopy: Boolean = false,
    val lockedTicketId: String? = null,
    val menu: Menu = Menu(),
    val nextNumber: Long = 1,
    val lastTicket: OrderTicket? = null,
    val lastTicketAttempts: List<Attempt> = emptyList(),
    val latestAttempt: Attempt? = null,
    val today: Tally = Tally(),
    /** A print, or another exclusive action, is in progress. */
    val busy: Boolean = false,
    /** What is being sent right now, for the progress message. */
    val sending: String? = null,
    val storageProblem: String? = null,
    val notice: Notice? = null,
) {
    /** The saved ticket the draft is locked to, if any. */
    val lockedTicket: OrderTicket? get() = lastTicket?.takeIf { it.id == lockedTicketId }

    /** An unknown outcome nobody has checked: nothing else prints until they do. */
    val unresolved: Attempt? get() = latestAttempt?.takeIf { it.unresolved }

    val canEdit: Boolean get() = !loading && !busy && lockedTicketId == null && unresolved == null
}
