package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.data.AttemptStatus
import com.madrestacoshop.orderpad.data.OrderStore
import com.madrestacoshop.orderpad.data.PendingSend
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.domain.orderedBy
import com.madrestacoshop.orderpad.domain.printablePlates
import com.madrestacoshop.orderpad.domain.submittedCustomerName
import com.madrestacoshop.orderpad.printing.FailureCode
import com.madrestacoshop.orderpad.printing.PaperJob
import com.madrestacoshop.orderpad.printing.PrinterLink
import com.madrestacoshop.orderpad.printing.ReceiptPrinter
import com.madrestacoshop.orderpad.printing.SendResult
import com.madrestacoshop.orderpad.printing.TicketFormatter
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val SAVE_PROBLEM = "The order couldn't be saved. Printing is paused until it is."
private const val RESULT_PROBLEM =
    "The print result couldn't be saved. Check the printer, then tap Retry saving. Nothing will be sent again."
private const val OPEN_PROBLEM = "Saved orders couldn't be opened. Nothing can print."
private const val CHECK_FIRST = "Check the printed output first."

/**
 * The one owner of the draft, the durable records and the printer. It lives as
 * long as the process, so rotating or leaving the screen never cancels, repeats
 * or starts a print: only [submit], [reprint] and [testPrint] send anything.
 *
 * Call it from the main thread.
 */
class Station(
    private val store: OrderStore,
    val printer: ReceiptPrinter,
    private val scope: CoroutineScope,
    private val now: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val mutableState = MutableStateFlow(StationState())
    val state: StateFlow<StationState> = mutableState.asStateFlow()

    /** Serializes durable writes in the order they were asked for. */
    private val writes = Mutex()

    /** Held for the whole of one print, so a second tap does nothing. */
    private val exclusive = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private var unsaved: Pair<PendingSend, SendResult>? = null
    private var noticeCount = 0L

    /** Call exactly once per process. */
    fun start() {
        scope.launch {
            if (load()) printer.check()
        }
    }

    private suspend fun load(): Boolean = try {
        writes.withLock {
            store.seedIfEmpty()
            // Unfinished attempts become "unknown"; nothing is resent.
            store.recover(now())
        }
        reload()
        mutableState.update { it.copy(loading = false, storageProblem = null) }
        ready.complete(Unit)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        mutableState.update { it.copy(storageProblem = OPEN_PROBLEM) }
        false
    }

    // --- The draft ---

    /** Applies an edit, or explains why it was refused. */
    fun edit(change: (OrderDraft) -> OrderDraft) {
        val current = state.value
        if (!current.canEdit) return
        val next = try {
            // Kept in print order, so the list on screen reads like the ticket.
            change(current.draft).orderedBy(current.menu)
        } catch (e: RuleViolation) {
            notify(NoticeKind.PROBLEM, e.message.orEmpty())
            return
        }
        if (next == current.draft) return
        val revision = current.revision + 1
        mutableState.update { it.copy(draft = next, revision = revision) }
        write { store.saveDraft(current.draftId, revision, next) }
    }

    fun setCustomerCopy(value: Boolean) {
        val current = state.value
        if (current.loading || current.busy) return
        mutableState.update { it.copy(customerCopy = value) }
        write { store.setCustomerCopy(value) }
    }

    /** The ticket the draft would become, or null while it has no tacos. */
    fun previewTicket(): OrderTicket? = try {
        ticketFor(state.value)
    } catch (e: RuleViolation) {
        null
    }

    private fun ticketFor(current: StationState): OrderTicket {
        val instant = now()
        val zoneId = zone()
        return OrderTicket(
            id = "00000000-0000-0000-0000-000000000000",
            number = current.nextNumber,
            createdAtMillis = instant.toEpochMilli(),
            zoneId = zoneId.id,
            utcOffsetSeconds = zoneId.rules.getOffset(instant).totalSeconds,
            customerName = submittedCustomerName(current.draft.name),
            plates = current.draft.printablePlates(current.menu),
        )
    }

    // --- Printing ---

    /** Saves the draft as a numbered ticket and sends it once. */
    fun submit() = exclusively {
        val current = state.value
        if (current.lockedTicketId != null || current.unresolved != null) return@exclusively
        // Refuse an unprintable order before involving the printer.
        TicketFormatter.requirePrintable(ticketFor(current))
        if (!printerReady()) return@exclusively
        val pending = writes.withLock {
            store.submit(current.draftId, current.revision, now(), zone(), printer.kind)
        }
        send(pending)
    }

    /** A new attempt for the last saved order: same number, ticket and labels. */
    fun reprint(checkedOutput: Boolean = false) = exclusively {
        val current = state.value
        val ticket = current.lastTicket
        if (ticket == null) {
            notify(NoticeKind.PROBLEM, "There's no order to reprint yet.")
            return@exclusively
        }
        if (current.unresolved != null && !checkedOutput) {
            notify(NoticeKind.PROBLEM, CHECK_FIRST)
            return@exclusively
        }
        if (!printerReady()) return@exclusively
        val pending = writes.withLock { store.reprint(ticket.id, checkedOutput, now(), printer.kind) }
        send(pending)
    }

    /** A slip marked "do not prepare": no number, tally or last-order change. */
    fun testPrint() = exclusively {
        if (!printerReady()) return@exclusively
        val instant = now()
        val job = TicketFormatter.testSlip(instant.toEpochMilli(), zone().rules.getOffset(instant).totalSeconds)
        mutableState.update { it.copy(sending = "the test slip") }
        when (val result = transmit(job)) {
            is SendResult.Accepted -> notify(
                NoticeKind.SUCCESS,
                if (result.simulated) "Simulated test slip. Nothing is on paper." else "Test slip sent to the printer.",
            )
            is SendResult.Failed -> notify(NoticeKind.PROBLEM, "No test slip. ${result.message}")
            is SendResult.Unknown -> notify(NoticeKind.PROBLEM, "Test slip uncertain. ${result.message}")
        }
    }

    /** Probes the printer and asks for USB access if needed. Never prints. */
    fun checkPrinter() {
        scope.launch {
            var status = printer.check()
            if (status.link == PrinterLink.PERMISSION_NEEDED) {
                printer.requestAccess()
                status = printer.check()
            }
            val kind = if (status.blocker == null) NoticeKind.INFO else NoticeKind.PROBLEM
            notify(kind, status.message)
        }
    }

    private suspend fun printerReady(): Boolean {
        val status = printer.check()
        if (status.link == PrinterLink.PERMISSION_NEEDED) {
            // Granting access never continues the print; staff press Print again.
            if (printer.requestAccess()) {
                notify(NoticeKind.INFO, "Printer access allowed. Press Print again.")
            } else {
                notify(NoticeKind.PROBLEM, "Printer access wasn't allowed. Nothing changed.")
            }
            return false
        }
        val blocker = status.blocker ?: return true
        notify(NoticeKind.PROBLEM, "$blocker Nothing changed.")
        return false
    }

    private suspend fun send(pending: PendingSend): Unit = withContext(NonCancellable) {
        val claimed = try {
            writes.withLock { store.claim(pending.attemptId, now()) }
        } catch (e: Exception) {
            unsaved = pending to SendResult.Failed(FailureCode.TRANSPORT, "Saving failed, so nothing was sent.")
            record()
            return@withContext
        }
        if (!claimed) return@withContext
        mutableState.update { it.copy(sending = "order #${pending.ticket.reference}") }
        refreshQuietly()
        unsaved = pending to transmit(TicketFormatter.job(pending.ticket, pending.reprint, pending.customerCopy))
        record()
    }

    private suspend fun transmit(job: PaperJob): SendResult = try {
        printer.send(job)
    } catch (e: Exception) {
        SendResult.Unknown(FailureCode.TRANSPORT, "The printer connection failed. The ticket may have printed.")
    }

    /** Stores the held result. It can be retried; the printer is never involved again. */
    private suspend fun record() {
        val (pending, result) = unsaved ?: return
        val status = when (result) {
            is SendResult.Accepted -> AttemptStatus.ACCEPTED
            is SendResult.Failed -> AttemptStatus.FAILED
            is SendResult.Unknown -> AttemptStatus.UNKNOWN
        }
        val code = when (result) {
            is SendResult.Accepted -> if (result.simulated) "SIMULATED" else null
            is SendResult.Failed -> result.code.name
            is SendResult.Unknown -> result.code.name
        }
        try {
            writes.withLock { store.finish(pending.attemptId, status, code, result.message, now()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableState.update { it.copy(storageProblem = RESULT_PROBLEM) }
            return
        }
        unsaved = null
        mutableState.update { it.copy(storageProblem = null) }
        refreshQuietly()
        announce(pending, result)
    }

    private fun announce(pending: PendingSend, result: SendResult) {
        val order = "#${pending.ticket.reference}"
        when (result) {
            is SendResult.Accepted -> {
                val message = when {
                    result.simulated -> "Simulated print of $order. Nothing is on paper."
                    result.confirmed -> "Sent $order to the printer."
                    else -> "Sent $order. Check the paper: the printer doesn't report status."
                }
                notify(NoticeKind.SUCCESS, message, offerReprint = true)
            }
            is SendResult.Failed -> notify(NoticeKind.PROBLEM, "$order was not printed. ${result.message}")
            // The recovery panel explains an unknown outcome and stays until checked.
            is SendResult.Unknown -> Unit
        }
    }

    // --- Recovery and housekeeping ---

    fun retrySaving() {
        if (!exclusive.tryLock()) return
        mutableState.update { it.copy(busy = true) }
        scope.launch {
            try {
                when {
                    state.value.loading -> load()
                    unsaved != null -> record()
                    else -> {
                        val current = state.value
                        writes.withLock {
                            store.saveDraft(current.draftId, current.revision, current.draft)
                            store.setCustomerCopy(current.customerCopy)
                        }
                        mutableState.update { it.copy(storageProblem = null) }
                        refreshQuietly()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(storageProblem = SAVE_PROBLEM) }
            } finally {
                mutableState.update { it.copy(busy = false) }
                exclusive.unlock()
            }
        }
    }

    /** Releases a locked order, or discards the draft. Confirmed by the screen first. */
    fun newOrder(checkedOutput: Boolean = false) = exclusively {
        writes.withLock { store.newOrder(checkedOutput, now()) }
        reload()
    }

    /** Staff checked an unknown outcome and keep working on the current draft. */
    fun acknowledge(checkedOutput: Boolean) = exclusively {
        writes.withLock { store.acknowledge(checkedOutput, now()) }
        reload()
    }

    fun resetTally() = exclusively {
        writes.withLock { store.resetTally(now()) }
        reload()
        notify(NoticeKind.INFO, "Today's tally was reset.")
    }

    fun resetNumbers() = exclusively {
        writes.withLock { store.resetNumbers() }
        reload()
        notify(NoticeKind.INFO, "Order numbers were reset. The next order is #0001.")
    }

    fun addChoice(category: ChoiceCategory, name: String) =
        editMenu("Added ${name.trim()} to ${category.many.lowercase()}.") { it.add(category, name, store.newMenuId()) }

    fun renameChoice(id: String, name: String) = editMenu("Renamed to ${name.trim()}.") { it.rename(id, name) }

    fun removeChoice(id: String) = editMenu("Removed from the menu.") { it.remove(id) }

    fun moveChoice(id: String, offset: Int) = editMenu(null) { it.move(id, offset) }

    private fun editMenu(done: String?, change: (Menu) -> Menu) {
        if (state.value.loading || state.value.busy) return
        scope.launch {
            try {
                writes.withLock { store.editMenu(change) }
                reload()
                if (done != null) notify(NoticeKind.INFO, done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuleViolation) {
                notify(NoticeKind.PROBLEM, e.message.orEmpty())
            } catch (e: Exception) {
                notify(NoticeKind.PROBLEM, "The menu change couldn't be saved.")
            }
        }
    }

    /** The screen came back, or time passed: Today may have rolled over at 4 AM. */
    fun refresh() {
        if (state.value.loading) return
        scope.launch { refreshQuietly() }
    }

    fun refreshPrinter() {
        scope.launch { printer.check() }
    }

    /** Waits for writes already asked for, so tests can look at storage. */
    internal suspend fun settle() = writes.withLock {}

    fun dismissNotice(id: Long) {
        mutableState.update { if (it.notice?.id == id) it.copy(notice = null) else it }
    }

    private fun notify(kind: NoticeKind, message: String, offerReprint: Boolean = false) {
        noticeCount++
        mutableState.update { it.copy(notice = Notice(noticeCount, kind, message, offerReprint)) }
    }

    private fun exclusively(work: suspend () -> Unit) {
        if (!exclusive.tryLock()) return
        mutableState.update { it.copy(busy = true, notice = null) }
        scope.launch {
            try {
                ready.await()
                if (state.value.storageProblem == null) work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuleViolation) {
                notify(NoticeKind.PROBLEM, e.message.orEmpty())
            } catch (e: Exception) {
                mutableState.update { it.copy(storageProblem = SAVE_PROBLEM) }
            } finally {
                mutableState.update { it.copy(busy = false, sending = null) }
                exclusive.unlock()
            }
        }
    }

    private fun write(block: suspend () -> Unit) {
        scope.launch {
            try {
                writes.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(storageProblem = SAVE_PROBLEM) }
            }
        }
    }

    private suspend fun refreshQuietly() {
        try {
            reload()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableState.update { it.copy(storageProblem = SAVE_PROBLEM) }
        }
    }

    private suspend fun reload() {
        val before = state.value
        val snapshot = writes.withLock { store.snapshot(now(), zone()) }
        mutableState.update { current ->
            // Anything typed while this was being read is newer than what was read.
            val edited = current.draftId == snapshot.draft.draftId && current.revision != before.revision
            val toggled = current.customerCopy != before.customerCopy
            current.copy(
                draftId = snapshot.draft.draftId,
                revision = if (edited) current.revision else snapshot.draft.revision,
                draft = if (edited) current.draft else snapshot.draft.draft,
                customerCopy = if (toggled) current.customerCopy else snapshot.draft.customerCopy,
                lockedTicketId = snapshot.draft.lockedTicketId,
                menu = snapshot.menu,
                nextNumber = snapshot.nextNumber,
                lastTicket = snapshot.lastTicket,
                lastTicketAttempts = snapshot.lastTicketAttempts,
                latestAttempt = snapshot.latestAttempt,
                today = snapshot.today,
            )
        }
    }
}
