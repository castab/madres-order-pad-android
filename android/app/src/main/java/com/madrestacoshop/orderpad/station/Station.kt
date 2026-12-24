package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.domain.businessDayStart
import com.madrestacoshop.orderpad.domain.orderedBy
import com.madrestacoshop.orderpad.domain.printablePlates
import com.madrestacoshop.orderpad.printing.PaperJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

private const val SAVE_PROBLEM = "The order couldn't be saved on this tablet. Printing is paused until it is."
private const val DRAFT_UNREADABLE =
    "The order saved on this tablet couldn't be read, so it was set aside. Check the printer before taking it again."
private const val OFFLINE = "Can't reach the station. The order stays on this tablet."
private const val CHECK_FIRST = "Check the printed output first."
private const val OTHER_STATION =
    "This tablet is now signed in to a different station. Check the printer: the order may have printed."
private const val SIGNED_OUT = "This tablet was signed out by the station. Sign in again; the order is still here."
private const val CODE_SIMULATED = "SIMULATED"

/** How soon to ask again while the station is still printing our request. */
private const val STILL_PRINTING_MS = 2_000L

/** The least time an asked-for printer check shows. */
private const val CHECK_SHOWN_MS = 800L

/** Paper the station laid out, or why it can't be shown. */
sealed interface PaperAnswer {
    data class Ready(val job: PaperJob) : PaperAnswer

    data class Unavailable(val message: String) : PaperAnswer
}

/**
 * The one owner of the draft on this tablet and of every exchange with the
 * station. It lives as long as the process, so rotating or leaving the screen
 * never cancels, repeats or starts a print: only [submit], [reprint],
 * [testPrint] and [printCode] put anything on paper.
 *
 * A print request is recorded on the tablet before it is sent. If no answer
 * comes, the station is asked what became of it; it is never sent again.
 *
 * Call it from the main thread.
 */
class Station(
    private val pairing: Pairing,
    private val files: DeviceFiles,
    private val scope: CoroutineScope,
    private val now: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow(StationState())
    val state: StateFlow<StationState> = mutableState.asStateFlow()

    /** Serializes writes of the draft file. */
    private val writes = Mutex()

    /** Held for the whole of one print or other exclusive action, so a second tap does nothing. */
    private val exclusive = Mutex()
    private var link: Link? = null
    private var noticeCount = 0L

    /** Counts changes to what the station told us, so a slow, older answer is dropped. */
    private var generation = 0L
    private var menuGeneration = 0L

    /** Call exactly once per process. */
    fun start() {
        scope.launch {
            load()
            refresh()
        }
    }

    private suspend fun load() {
        var problem: String? = null
        val stored = withContext(io) {
            try {
                files.readDraft()
            } catch (e: IOException) {
                files.setDraftAside()
                problem = DRAFT_UNREADABLE
                null
            }
        }
        val cache = withContext(io) {
            try {
                files.readCache()
            } catch (e: IOException) {
                null
            }
        }
        link = pairing.current()
        val draft = stored ?: DeviceDraft(newId())
        val since = businessDayStart(now(), zone()).toEpochMilli()
        mutableState.update {
            it.copy(
                loading = false,
                paired = link != null,
                address = link?.address.orEmpty(),
                draftId = draft.draftId,
                draft = draft.draft,
                customerCopy = draft.customerCopy,
                lockedTicket = draft.locked,
                pending = draft.pending,
                menu = cache?.menu ?: Menu(),
                nextNumber = cache?.nextNumber ?: 1,
                lastTicket = cache?.lastTicket,
                lastTicketAttempts = cache?.lastTicketAttempts.orEmpty(),
                latestAttempt = cache?.latestAttempt,
                today = cache?.takeIf { saved -> saved.todaySince == since }?.today ?: it.today,
            )
        }
        problem?.let { notify(NoticeKind.PROBLEM, it) }
        if (stored == null) persist()
    }

    // --- Signing in ---

    fun signIn(address: String, check: String, code: String, deviceName: String) {
        if (state.value.loading || !exclusive.tryLock()) return
        mutableState.update { it.copy(busy = true, signInProblem = null, notice = null) }
        scope.launch {
            try {
                val next = pairing.pair(address, check, code, deviceName)
                link = next
                mutableState.update {
                    it.copy(paired = true, address = next.address, printer = PrinterState.CHECKING)
                }
                // A request left over from an earlier sign-in is settled first.
                resolve(next)
                refreshFrom(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StationError) {
                mutableState.update { it.copy(signInProblem = e.message) }
            } catch (e: Exception) {
                mutableState.update { it.copy(signInProblem = "Signing in didn't work. Try again.") }
            } finally {
                release()
            }
        }
    }

    fun signOut() = exclusively { current ->
        if (state.value.pending != null) {
            notify(NoticeKind.PROBLEM, "Wait for the station to answer about the last print first.")
            return@exclusively
        }
        try {
            current.api.unpair()
        } catch (e: StationError.NoAnswer) {
            notify(
                NoticeKind.PROBLEM,
                "Signed out on this tablet only. The station lists it until it is revoked on the router.",
            )
        } catch (e: StationError.SignedOut) {
            // It already didn't know this tablet.
        }
        leave()
    }

    /** Back to the sign-in screen. The draft and any unanswered request are kept. */
    private suspend fun leave() {
        link = null
        generation++
        pairing.forget()
        withContext(io) { files.clearCache() }
        mutableState.update {
            it.copy(
                paired = false,
                lastTicket = null,
                lastTicketAttempts = emptyList(),
                latestAttempt = null,
                printer = PrinterState.CHECKING,
            )
        }
    }

    private suspend fun signedOutByStation() {
        leave()
        mutableState.update { it.copy(signInProblem = SIGNED_OUT) }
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
        mutableState.update { it.copy(draft = next) }
        persistSoon()
    }

    fun setCustomerCopy(value: Boolean) {
        val current = state.value
        if (current.loading || current.busy || current.awaiting) return
        mutableState.update { it.copy(customerCopy = value) }
        persistSoon()
    }

    /** Writes the draft as it is now; returns once it is on disk. */
    private suspend fun persist(): Boolean = writes.withLock {
        val current = state.value
        val record = DeviceDraft(
            current.draftId,
            current.draft,
            current.customerCopy,
            current.lockedTicket,
            current.pending,
        )
        try {
            withContext(io) { files.writeDraft(record) }
            mutableState.update { it.copy(storageProblem = null) }
            true
        } catch (e: IOException) {
            mutableState.update { it.copy(storageProblem = SAVE_PROBLEM) }
            false
        }
    }

    private fun persistSoon() {
        scope.launch { persist() }
    }

    fun retrySaving() {
        scope.launch { persist() }
    }

    private fun startOver() {
        mutableState.update {
            it.copy(
                draftId = newId(),
                draft = OrderDraft(),
                customerCopy = false,
                lockedTicket = null,
                pending = null,
            )
        }
    }

    private fun clearPending() {
        mutableState.update { it.copy(pending = null) }
        persistSoon()
    }

    // --- Printing ---

    /** Asks the station to number, save and print the draft, once. */
    fun submit() = exclusively { current ->
        val before = state.value
        if (before.lockedTicket != null || before.unresolved != null || before.pending != null) return@exclusively
        // Refuse an unprintable order before involving the station.
        val plates = before.draft.printablePlates(before.menu)
        val pending = PendingPrint(newId(), reprint = false, station = current.station)
        if (!record(pending)) return@exclusively
        val clock = clock()
        mutableState.update { it.copy(sending = "the order") }
        deliver(current) {
            current.api.submit(
                SubmitRequest(
                    before.draftId,
                    pending.attemptId,
                    before.draft.name,
                    plates,
                    before.customerCopy,
                    clock.at,
                    clock.zone,
                    clock.utcOffsetSeconds,
                ),
            )
        }
    }

    /** A new attempt for the last saved order: same number, ticket and labels. */
    fun reprint(checkedOutput: Boolean = false) = exclusively { current ->
        val before = state.value
        if (before.pending != null) return@exclusively
        val ticket = before.lastTicket ?: before.lockedTicket
        if (ticket == null) {
            notify(NoticeKind.PROBLEM, "There's no order to reprint yet.")
            return@exclusively
        }
        if (before.unresolved != null && !checkedOutput) {
            notify(NoticeKind.PROBLEM, CHECK_FIRST)
            return@exclusively
        }
        val pending = PendingPrint(newId(), reprint = true, ticket, current.station)
        if (!record(pending)) return@exclusively
        mutableState.update { it.copy(sending = "order #${ticket.reference}") }
        deliver(current) {
            current.api.reprint(ticket.id, ReprintRequest(pending.attemptId, checkedOutput, before.customerCopy))
        }
    }

    /** The request is on disk before it can leave, so it is never forgotten. */
    private suspend fun record(pending: PendingPrint): Boolean {
        mutableState.update { it.copy(pending = pending) }
        if (persist()) return true
        mutableState.update { it.copy(pending = null) }
        notify(NoticeKind.PROBLEM, "Nothing was sent. $SAVE_PROBLEM")
        return false
    }

    private suspend fun deliver(current: Link, send: suspend () -> Printed): Unit = withContext(NonCancellable) {
        try {
            val printed = send()
            val attempt = printed.attempt?.takeIf { it.id.isNotEmpty() } ?: Attempt(
                id = state.value.pending?.attemptId.orEmpty(),
                ticketId = printed.ticket.id,
                createdAtMillis = now().toEpochMilli(),
                reprint = state.value.pending?.reprint == true,
                customerCopy = state.value.customerCopy,
            )
            val outcome = printed.outcome
            settle(printed.ticket, attempt.copy(status = outcome.status, message = outcome.message), outcome)
            printed.problem?.let { notify(NoticeKind.PROBLEM, it) }
        } catch (e: StationError.Refused) {
            clearPending()
            notify(NoticeKind.PROBLEM, e.message.orEmpty())
        } catch (e: StationError.SignedOut) {
            // Turned away at the door, so nothing happened.
            clearPending()
            signedOutByStation()
            return@withContext
        } catch (e: StationError.NoAnswer) {
            if (e.sent) {
                resolve(current)
            } else {
                clearPending()
                offline()
                notify(NoticeKind.PROBLEM, "${e.message} Nothing was sent. The order is still here.")
            }
        }
        refreshFrom(current)
    }

    /** Takes in what became of the pending request. */
    private suspend fun settle(ticket: OrderTicket, attempt: Attempt, outcome: Outcome) {
        val before = state.value
        val pending = before.pending ?: return
        val accepted = outcome.status == AttemptStatus.ACCEPTED
        generation++
        mutableState.update {
            it.copy(
                lastTicket = ticket,
                lastTicketAttempts = if (it.lastTicket?.id == ticket.id) {
                    it.lastTicketAttempts.filterNot { each -> each.id == attempt.id } + attempt
                } else {
                    listOf(attempt)
                },
                latestAttempt = attempt,
                pending = null,
            )
        }
        when {
            // Only the draft this ticket came from is cleared; another one is kept.
            accepted && (!pending.reprint || before.lockedTicket?.id == ticket.id) -> startOver()
            accepted -> mutableState.update { it.copy(customerCopy = false) }
            !pending.reprint -> mutableState.update { it.copy(lockedTicket = ticket) }
        }
        persist()
        announce(ticket, outcome)
    }

    private fun announce(ticket: OrderTicket, outcome: Outcome) {
        val order = "#${ticket.reference}"
        when (outcome.status) {
            AttemptStatus.ACCEPTED -> {
                val message = when {
                    outcome.simulated -> "Simulated print of $order. Nothing is on paper."
                    outcome.confirmed -> "Sent $order to the printer."
                    else -> "Sent $order. Check the paper: the printer doesn't report status."
                }
                notify(NoticeKind.SUCCESS, message, offerReprint = true)
            }
            AttemptStatus.FAILED -> notify(NoticeKind.PROBLEM, "$order was not printed. ${outcome.message}")
            // The recovery panel explains an unknown outcome and stays until checked.
            AttemptStatus.UNKNOWN, null -> Unit
        }
    }

    /** Asks the station about a request whose answer never arrived. Never prints. */
    private suspend fun resolve(current: Link) {
        val pending = state.value.pending ?: return
        if (pending.station != current.station) {
            clearPending()
            notify(NoticeKind.PROBLEM, OTHER_STATION)
            return
        }
        try {
            val answer = current.api.resolve(pending.attemptId)
            val attempt = answer.attempt
            val ticket = answer.ticket
            when {
                !answer.found -> {
                    clearPending()
                    notify(
                        NoticeKind.PROBLEM,
                        "The station never received it, so nothing printed." +
                            if (pending.reprint) "" else " The order is still here.",
                    )
                }
                attempt == null || ticket == null -> Unit
                attempt.status == null -> {
                    // Still on the printer; ask again shortly.
                    scope.launch {
                        delay(STILL_PRINTING_MS)
                        settlePending()
                    }
                }
                else -> settle(
                    ticket,
                    attempt,
                    Outcome(
                        attempt.status,
                        attempt.code.orEmpty(),
                        attempt.message.orEmpty(),
                        confirmed = attempt.status == AttemptStatus.ACCEPTED,
                        simulated = attempt.code == CODE_SIMULATED,
                    ),
                )
            }
        } catch (e: StationError.NoAnswer) {
            offline()
        } catch (e: StationError.SignedOut) {
            signedOutByStation()
        } catch (e: StationError.Refused) {
            notify(NoticeKind.PROBLEM, e.message.orEmpty())
        }
    }

    /** Settles an unanswered request, then reads the station. */
    private fun settlePending() = exclusively(quiet = true) { current ->
        resolve(current)
        refreshFrom(current)
    }

    /** A slip marked "do not prepare": no number, tally or last-order change. */
    fun testPrint() = exclusively { current ->
        mutableState.update { it.copy(sending = "the test slip") }
        val outcome = current.api.testPrint(clock())
        when (outcome.status) {
            AttemptStatus.ACCEPTED -> notify(
                NoticeKind.SUCCESS,
                if (outcome.simulated) "Simulated test slip. Nothing is on paper." else "Test slip sent to the printer.",
            )
            AttemptStatus.FAILED -> notify(NoticeKind.PROBLEM, "No test slip. ${outcome.message}")
            else -> notify(NoticeKind.PROBLEM, "Test slip uncertain. ${outcome.message}")
        }
    }

    /** Prints a sign-in code for another tablet. The code is never shown here. */
    fun printCode() = exclusively { current ->
        mutableState.update { it.copy(sending = "a sign-in code") }
        current.api.printCodes(1)
        notify(NoticeKind.SUCCESS, "Sign-in code printed. It works once, for an hour.")
    }

    /** Reads the station and reports on the printer. Never prints. */
    fun checkPrinter() {
        val current = link ?: return
        if (state.value.pending != null) {
            // Settling it announces its own result.
            settlePending()
            return
        }
        if (state.value.checking) return
        mutableState.update { it.copy(checking = true) }
        // The answer shows where the printer's status already is, so there is no notice.
        scope.launch {
            try {
                // A nearby station answers at once, too fast to see that anything happened.
                val shown = launch { delay(CHECK_SHOWN_MS) }
                refreshFrom(current)
                shown.join()
            } finally {
                mutableState.update { it.copy(checking = false) }
            }
        }
    }

    fun simulate(mode: SimulatedMode) = exclusively { current ->
        current.api.simulate(mode)
        refreshFrom(current)
    }

    // --- Recovery and housekeeping ---

    /** Releases a locked order, or discards the draft. Confirmed by the screen first. */
    fun newOrder(checkedOutput: Boolean = false) = exclusively { current ->
        if (state.value.pending != null) return@exclusively
        if (!checked(current, checkedOutput)) return@exclusively
        startOver()
        persist()
        refreshFrom(current)
    }

    /** Staff checked an unknown outcome and keep working on the current draft. */
    fun acknowledge(checkedOutput: Boolean) = exclusively { current ->
        if (checked(current, checkedOutput)) refreshFrom(current)
    }

    /** Tells the station an unknown outcome was looked at. False when it wasn't. */
    private suspend fun checked(current: Link, checkedOutput: Boolean): Boolean {
        val unresolved = state.value.unresolved ?: return true
        if (!checkedOutput) {
            notify(NoticeKind.PROBLEM, CHECK_FIRST)
            return false
        }
        current.api.acknowledge(unresolved.id, true)
        generation++
        mutableState.update { it.copy(latestAttempt = unresolved.copy(acknowledged = true)) }
        return true
    }

    fun resetTally() = housekeeping("Today's tally was reset.") { it.resetTally() }

    fun resetNumbers() = housekeeping("Order numbers were reset. The next order is #0001.") { it.resetNumbers() }

    private fun housekeeping(done: String, work: suspend (StationApi) -> Unit) = exclusively { current ->
        val before = state.value
        // The station can't see this tablet's draft, so the lock is held here.
        if (before.lockedTicket != null || before.pending != null) {
            notify(NoticeKind.PROBLEM, "Finish the saved order first: reprint it or start a new order.")
            return@exclusively
        }
        work(current.api)
        refreshFrom(current)
        notify(NoticeKind.INFO, done)
    }

    fun addChoice(category: ChoiceCategory, name: String) =
        editMenu("Added ${name.trim()} to ${category.many.lowercase()}.") { it.addChoice(category, name) }

    fun renameChoice(id: String, name: String) =
        editMenu("Renamed to ${name.trim()}.") { it.renameChoice(id, name) }

    fun removeChoice(id: String) = editMenu("Removed from the menu.") { it.removeChoice(id) }

    fun moveChoice(id: String, offset: Int) = editMenu(null) { it.moveChoice(id, offset) }

    private fun editMenu(done: String?, change: suspend (StationApi) -> Menu) {
        val current = link ?: return
        if (state.value.loading || state.value.busy) return
        scope.launch {
            try {
                val menu = change(current.api)
                if (link !== current) return@launch
                menuGeneration++
                mutableState.update { it.copy(menu = menu) }
                if (done != null) notify(NoticeKind.INFO, done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StationError) {
                report(e)
            }
        }
    }

    // --- Reading the station ---

    /** The screen came back, or time passed: Today may have rolled over at 4 AM. Never prints. */
    fun refresh() {
        val current = link ?: return
        if (state.value.loading) return
        if (state.value.pending != null) {
            settlePending()
        } else {
            scope.launch { refreshFrom(current) }
        }
    }

    private suspend fun refreshFrom(current: Link) {
        if (link !== current) return
        val asked = ++generation
        val askedMenu = menuGeneration
        val clock = clock()
        try {
            val view = current.api.state(clock)
            // Something newer was learned while this was on its way.
            if (asked != generation || link !== current) return
            val since = businessDayStart(Instant.ofEpochMilli(clock.at), ZoneId.of(clock.zone)).toEpochMilli()
            mutableState.update {
                it.copy(
                    menu = if (askedMenu == menuGeneration) view.menu else it.menu,
                    nextNumber = view.nextNumber,
                    lastTicket = view.lastTicket,
                    lastTicketAttempts = view.lastTicketAttempts,
                    latestAttempt = view.latestAttempt,
                    today = view.today,
                    printer = view.printer,
                )
            }
            view.problem?.let { notify(NoticeKind.PROBLEM, it) }
            val cache = StationCache(
                state.value.menu,
                view.nextNumber,
                view.lastTicket,
                view.lastTicketAttempts,
                view.latestAttempt,
                view.today,
                since,
            )
            withContext(io) {
                try {
                    files.writeCache(cache)
                } catch (e: IOException) {
                    // Only a convenience for when the station is away.
                }
            }
        } catch (e: StationError.NoAnswer) {
            if (asked == generation) offline(e.message)
        } catch (e: StationError.SignedOut) {
            if (link === current) signedOutByStation()
        } catch (e: StationError.Refused) {
            notify(NoticeKind.PROBLEM, e.message.orEmpty())
        }
    }

    private fun offline(message: String? = null) {
        val text = if (message == null || message == StationError.UNREACHABLE) OFFLINE else message
        mutableState.update {
            it.copy(printer = PrinterState(PrinterLink.UNREACHABLE, text, kind = it.printer.kind))
        }
    }

    // --- Paper on screen ---

    /** What the draft would print. The station keeps nothing from it. */
    suspend fun preview(): PaperAnswer {
        val current = state.value
        val plates = try {
            current.draft.printablePlates(current.menu)
        } catch (e: RuleViolation) {
            return PaperAnswer.Unavailable("Add a taco to see the ticket.")
        }
        val clock = clock()
        return paper { api ->
            api.preview(
                PreviewRequest(
                    current.draft.name,
                    plates,
                    current.customerCopy,
                    clock.at,
                    clock.zone,
                    clock.utcOffsetSeconds,
                ),
            )
        }
    }

    suspend fun receipt(ticketId: String): PaperAnswer =
        paper { it.paper(ticketId, reprint = false, customerCopy = false) }

    private suspend fun paper(ask: suspend (StationApi) -> PaperJob): PaperAnswer {
        val current = link ?: return PaperAnswer.Unavailable(OFFLINE)
        return try {
            PaperAnswer.Ready(ask(current.api))
        } catch (e: StationError.NoAnswer) {
            PaperAnswer.Unavailable("${e.message} There's no preview until it answers.")
        } catch (e: StationError) {
            PaperAnswer.Unavailable(e.message.orEmpty())
        }
    }

    // --- Plumbing ---

    fun dismissNotice(id: Long) {
        mutableState.update { if (it.notice?.id == id) it.copy(notice = null) else it }
    }

    private fun clock(): Clock {
        val instant = now()
        val zoneId = zone()
        return Clock(instant.toEpochMilli(), zoneId.id, zoneId.rules.getOffset(instant).totalSeconds)
    }

    private fun notify(kind: NoticeKind, message: String, offerReprint: Boolean = false) {
        noticeCount++
        mutableState.update { it.copy(notice = Notice(noticeCount, kind, message, offerReprint)) }
    }

    private suspend fun report(e: StationError) {
        when (e) {
            is StationError.Refused -> notify(NoticeKind.PROBLEM, e.message.orEmpty())
            is StationError.SignedOut -> signedOutByStation()
            is StationError.NoAnswer -> {
                offline(e.message)
                notify(
                    NoticeKind.PROBLEM,
                    "${e.message} " + if (e.sent) "It isn't known whether that was done." else "Nothing changed.",
                )
            }
        }
    }

    private fun release() {
        mutableState.update { it.copy(busy = false, sending = null) }
        exclusive.unlock()
    }

    /** One thing at a time. [quiet] keeps the current notice, for work nobody asked for. */
    private fun exclusively(quiet: Boolean = false, work: suspend (Link) -> Unit) {
        val current = link ?: return
        if (state.value.loading || !exclusive.tryLock()) return
        mutableState.update { it.copy(busy = true, notice = if (quiet) it.notice else null) }
        scope.launch {
            try {
                if (state.value.storageProblem == null || persist()) work(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuleViolation) {
                notify(NoticeKind.PROBLEM, e.message.orEmpty())
            } catch (e: StationError) {
                report(e)
            } catch (e: Exception) {
                notify(NoticeKind.PROBLEM, "Something went wrong. Check the printer before continuing.")
            } finally {
                release()
            }
        }
    }
}
