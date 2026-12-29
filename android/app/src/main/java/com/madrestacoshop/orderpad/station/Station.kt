package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.domain.ToppingChange
import com.madrestacoshop.orderpad.domain.businessDayStart
import com.madrestacoshop.orderpad.domain.evenedOut
import com.madrestacoshop.orderpad.domain.orderedBy
import com.madrestacoshop.orderpad.domain.printablePlates
import com.madrestacoshop.orderpad.domain.removeLine
import com.madrestacoshop.orderpad.domain.restoreLine
import com.madrestacoshop.orderpad.domain.selectPlate
import com.madrestacoshop.orderpad.host.Host
import com.madrestacoshop.orderpad.host.Nearby
import com.madrestacoshop.orderpad.host.NearbyStation
import com.madrestacoshop.orderpad.host.stationId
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
/** How often the station is read. Less often while it reports on the printer by itself. */
private const val REFRESH_MS = 10_000L
private const val REFRESH_LIVE_MS = 30_000L

/** How soon a lost live stream is asked for again: then a little later each time, up to the most. */
private const val LIVE_RETRY_MS = 1_000L
private const val LIVE_RETRY_MOST_MS = 5_000L
private const val LIVE_MISSING_MS = 60_000L
private const val OFFLINE = "Can't reach the station. The order stays on this tablet."
private const val CHECK_FIRST = "Check the printed output first."
private const val OTHER_STATION =
    "This tablet is now signed in to a different station. Check the printer: the order may have printed."
private const val SIGNED_OUT = "This tablet was signed out by the station. Sign in again; the order is still here."
private const val UNSETTLED = "Finish the last order first: print it again or start a new one."
private const val CODE_LENGTH = "That isn't a whole code. A tablet's screen shows 18 characters; a slip has 8 and 10."
private const val CODE_SIMULATED = "SIMULATED"

/** How soon to ask again while the station is still printing our request. */
private const val STILL_PRINTING_MS = 2_000L

/** The least time an asked-for printer check shows. */
private const val CHECK_SHOWN_MS = 800L

/** This tablet's latest orders, or why they can't be shown. */
sealed interface RecentAnswer {
    data class Ready(val orders: List<SavedOrder>) : RecentAnswer

    data class Unavailable(val message: String) : RecentAnswer
}

/** The station check and the sign-in code, typed apart or as one. Null if they can't be those. */
private fun splitCode(check: String, code: String): Pair<String, String>? {
    val all = normalizeCode(check) + normalizeCode(code)
    return if (all.length == CHECK_LENGTH + CODE_LENGTH_ALONE) all.take(CHECK_LENGTH) to all.drop(CHECK_LENGTH) else null
}

private const val CODE_LENGTH_ALONE = 10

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
 * While an order is on its way, the next one is already on screen. If the first
 * wasn't printed it returns to the screen, and the next waits behind it.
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
    /** This tablet as a station of its own. Null where that isn't offered. */
    val host: Host? = null,
    private val nearby: Nearby = Nearby.None,
) {
    private val mutableState = MutableStateFlow(StationState())
    val state: StateFlow<StationState> = mutableState.asStateFlow()

    /** Serializes writes of the draft file. */
    private val writes = Mutex()

    /** Held for the whole of one print or other exclusive action, so a second tap does nothing. */
    private val exclusive = Mutex()
    private val links = MutableStateFlow<Link?>(null)
    private var link: Link? by links::value
    private var noticeCount = 0L

    /** The station that the order on screen, once submitted, is saved on. */
    private var orderStation = ""

    /** Counts changes to what the station told us, so a slow, older answer is dropped. */
    private var generation = 0L
    private var menuGeneration = 0L
    private var printerGeneration = 0L

    /** Whether the station is telling us about the printer by itself. */
    private var printerLive = false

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
        var signInProblem: String? = null
        link = try {
            pairing.current()
        } catch (e: StationError) {
            signInProblem = "This tablet's own station couldn't start. ${e.message}"
            null
        }
        val address = link?.takeUnless { it.own }?.address ?: pairing.lastAddress().orEmpty()
        val draft = stored ?: DeviceDraft(newId())
        orderStation = link?.station ?: draft.station
        val since = businessDayStart(now(), zone()).toEpochMilli()
        mutableState.update {
            it.copy(
                loading = false,
                paired = link != null,
                own = link?.own == true,
                signInProblem = signInProblem,
                address = address,
                draftId = draft.draftId,
                draft = draft.draft,
                customerCopy = draft.customerCopy,
                lockedTicket = draft.locked,
                pending = draft.pending,
                next = draft.next,
                menu = cache?.menu ?: Menu(),
                nextNumber = cache?.nextNumber ?: 1,
                lastTicket = cache?.lastTicket,
                lastTicketAttempts = cache?.lastTicketAttempts.orEmpty(),
                latestAttempt = cache?.latestAttempt,
                latestTicket = cache?.latestTicket,
                today = cache?.takeIf { saved -> saved.todaySince == since }?.today ?: it.today,
            )
        }
        problem?.let { notify(NoticeKind.PROBLEM, it) }
        if (stored == null) persist()
    }

    // --- Signing in ---

    /** Signs in with a code from a slip, or with one from another tablet's screen, which has the check in it. */
    fun signIn(address: String, check: String, code: String, deviceName: String) {
        if (link?.own == true && !state.value.settled) {
            mutableState.update { it.copy(signInProblem = UNSETTLED) }
            return
        }
        val both = splitCode(check, code)
        if (both == null) {
            mutableState.update { it.copy(signInProblem = CODE_LENGTH) }
            return
        }
        connect("Signing in didn't work. Try again.") { pairing.pair(address, both.first, both.second, deviceName) }
    }

    /**
     * Makes this tablet its own station again, with the orders it had then. An order that another
     * station was sent stays on screen, to be sent here as a new one.
     */
    fun useOwn() {
        if (link != null) return
        connect("This tablet's own station couldn't start.") { pairing.own() }
    }

    private fun connect(problem: String, sign: suspend () -> Link) {
        if (state.value.loading || !exclusive.tryLock()) return
        mutableState.update { it.copy(busy = true, signInProblem = null, notice = null) }
        scope.launch {
            try {
                val next = sign()
                val elsewhere = state.value.lockedTicket != null &&
                    (if (orderStation.isEmpty()) next.own else orderStation != next.station)
                link = next
                known = null
                orderStation = next.station
                // Whatever the station before said, or is still to answer, no longer matters.
                generation++
                withContext(io) { files.clearCache() }
                mutableState.update {
                    it.copy(
                        paired = true,
                        own = next.own,
                        joining = false,
                        address = if (next.own) it.address else next.address,
                        printer = PrinterState.CHECKING,
                        queue = null,
                        queueLive = false,
                        latestAttempt = null,
                        latestTicket = null,
                        lastTicket = null,
                        lastTicketAttempts = emptyList(),
                    )
                }
                if (elsewhere) {
                    // The other station knows this order by its ID; here it is a new one.
                    mutableState.update { it.copy(lockedTicket = null, draftId = newId()) }
                    persist()
                    notify(NoticeKind.PROBLEM, OTHER_STATION)
                }
                // A request left over from an earlier sign-in is settled first.
                resolve(next)
                refreshFrom(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StationError) {
                mutableState.update { it.copy(signInProblem = e.message) }
            } catch (e: Exception) {
                mutableState.update { it.copy(signInProblem = problem) }
            } finally {
                release()
            }
        }
    }

    /** Shows the screen for joining another station, or goes back to the order. Nothing changes until it works. */
    fun showJoining(show: Boolean) {
        if (show && !state.value.settled) {
            notify(NoticeKind.PROBLEM, UNSETTLED)
            return
        }
        mutableState.update { it.copy(joining = show, signInProblem = null) }
    }

    /** Hosts on this network that let tablets join right now. */
    fun joinable(): Flow<List<NearbyStation>> = nearby.joinable()

    /**
     * For as long as it runs, follows the station that was joined if it isn't where it was: another
     * tablet's address changes often. Only the station holding the pinned key is ever taken for it.
     */
    suspend fun seek() {
        state.map { it.paired && !it.own && it.printer.link == PrinterLink.UNREACHABLE }
            .distinctUntilChanged()
            .collectLatest { lost ->
                if (!lost) return@collectLatest
                val tried = mutableSetOf<String>()
                nearby.sharing().collect { all ->
                    val current = link ?: return@collect
                    val found = all.firstOrNull {
                        it.id == stationId(current.station) && it.address != current.address && it.address !in tried
                    } ?: return@collect
                    tried += found.address
                    changeAddress(found.address, quiet = true)
                }
            }
    }

    /**
     * Looks for the same station at another [address], after it or the network moved. The sign-in, the
     * order and a print waiting for its answer are kept. If it isn't there, nothing changes.
     */
    fun changeAddress(address: String, quiet: Boolean = false) {
        if (link == null || link?.own == true || state.value.loading || state.value.moving) return
        mutableState.update { it.copy(moving = true, notice = if (quiet) it.notice else null) }
        scope.launch {
            // Waits its turn: asking a dead address about a print takes up most of the time.
            exclusive.lock()
            mutableState.update { it.copy(busy = true) }
            try {
                if (link == null) return@launch
                val next = pairing.move(address)
                link = next
                generation++
                mutableState.update { it.copy(address = next.address, printer = PrinterState.CHECKING) }
                notify(NoticeKind.INFO, "Now using the station at ${next.address}.")
                resolve(next)
                refreshFrom(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StationError) {
                if (!quiet) notify(NoticeKind.PROBLEM, "${e.message} The address wasn't changed.")
            } catch (e: Exception) {
                if (!quiet) notify(NoticeKind.PROBLEM, "Something went wrong. The address wasn't changed.")
            } finally {
                mutableState.update { it.copy(moving = false) }
                release()
            }
        }
    }

    /**
     * Not while something about an order is open. A station that is gone can't settle that, though, and
     * must not hold on to the tablet.
     */
    fun signOut() = exclusively { current ->
        if (current.own) return@exclusively
        if (state.value.pending != null) resolve(current)
        if (link !== current) return@exclusively
        val gone = state.value.printer.link == PrinterLink.UNREACHABLE
        if (!gone && !state.value.settled) {
            notify(NoticeKind.PROBLEM, UNSETTLED)
            return@exclusively
        }
        try {
            current.api.unpair()
        } catch (e: StationError.NoAnswer) {
            notify(
                NoticeKind.PROBLEM,
                "Signed out on this tablet only. The station lists it until it is revoked there.",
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
                own = false,
                joining = false,
                lastTicket = null,
                lastTicketAttempts = emptyList(),
                latestAttempt = null,
                latestTicket = null,
                queue = null,
                queueLive = false,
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
        mutableState.update {
            // An Undo that no longer fits what is on the plate is withdrawn.
            val stale = it.notice?.toppings?.let { change -> change.undone(next) == null } == true
            it.copy(draft = next, notice = if (stale) null else it.notice)
        }
        persistSoon()
    }

    /** Takes a line off a plate, which becomes the active one, and offers to put it back. */
    fun removeLine(plate: Int, line: Int) {
        val before = state.value.draft
        val from = before.plates.getOrNull(plate) ?: return
        val taco = from.lines.getOrNull(line) ?: return
        edit { it.removeLine(plate, line).selectPlate(plate) }
        if (state.value.draft == before) return
        val where = if (before.plates.size > 1) " from plate ${plate + 1}" else ""
        notify(NoticeKind.INFO, "Removed ${taco.quantity} ${taco.displayName}$where.", removed = RemovedLine(from.id, taco))
    }

    /** Puts a removed line back, beside anything changed since. */
    fun undoRemove(removed: RemovedLine) {
        mutableState.update { if (it.notice?.removed == removed) it.copy(notice = null) else it }
        edit { it.restoreLine(removed.plateId, removed.line) }
    }

    /**
     * Changes toppings on a plate, which becomes the active one. When tacos that differed end up
     * alike, tapping again can't tell them apart, so an Undo is offered. False if it was refused.
     */
    fun changeToppings(plate: Int, wholePlate: Boolean, change: (OrderDraft) -> OrderDraft): Boolean {
        val before = state.value.draft
        val from = before.plates.getOrNull(plate) ?: return false
        // Several taps in a row are taken back together, to where the first one started.
        val earlier = state.value.notice?.toppings?.takeIf { it.plateId == from.id }
        val origin = earlier?.undone(before)?.plates?.get(plate)?.lines ?: from.lines
        var refused = true
        edit { draft -> change(draft).selectPlate(plate).also { refused = false } }
        val after = state.value.draft.plates.getOrNull(plate)?.lines ?: return false
        if (refused || after == from.lines) return !refused
        val lost = if (wholePlate) evenedOut(from.lines, after) else after.size < from.lines.size
        when {
            after.toSet() == origin.toSet() -> mutableState.update { if (it.notice?.toppings != null) it.copy(notice = null) else it }
            earlier != null || lost -> {
                val where = if (before.plates.size > 1) " on plate ${plate + 1}" else ""
                notify(NoticeKind.INFO, "Changed toppings$where.", toppings = ToppingChange(from.id, origin, after))
            }
        }
        return true
    }

    /** Gives tacos back the toppings they had, keeping any added since. */
    fun undoToppings(change: ToppingChange) {
        mutableState.update { if (it.notice?.toppings == change) it.copy(notice = null) else it }
        edit { change.undone(it) ?: it }
    }

    /**
     * Throws away the order being built. Confirmed by the screen first. It never left this tablet,
     * so the station isn't asked, and a reprint still waiting for its answer keeps waiting.
     */
    fun clearDraft() {
        if (!state.value.canEdit) return
        mutableState.update { it.withNextOrder().copy(notice = null) }
        persistSoon()
    }

    /** Goes back to changing an order that returned unsent. The next one keeps waiting. */
    fun resumeOrder() {
        mutableState.update { if (it.returned) it.copy(resumed = true) else it }
    }

    /** Puts the next order on screen: the one held back, or a new one. */
    private fun StationState.withNextOrder(): StationState = copy(
        draftId = next?.draftId ?: newId(),
        draft = next?.draft ?: OrderDraft(),
        next = null,
        resumed = false,
        notice = notice?.withoutUndo(),
    )

    /** Puts an order that was on its way back on screen, holding back the one started since. */
    private fun StationState.withSentOrderBack(): StationState {
        val back = sent ?: return this
        return copy(
            draftId = back.draftId,
            draft = back.draft,
            sent = null,
            next = HeldOrder(draftId, draft).takeUnless { draft.isBlank },
            resumed = false,
            notice = notice?.withoutUndo(),
        )
    }

    /** An Undo belongs to the order it was offered for. */
    private fun Notice.withoutUndo(): Notice? = takeIf { it.removed == null && it.toppings == null }

    /** Stays as set, order after order, until someone switches it. */
    fun setCustomerCopy(value: Boolean) {
        val current = state.value
        if (current.loading || current.awaiting) return
        mutableState.update { it.copy(customerCopy = value) }
        persistSoon()
    }

    /** Writes the draft as it is now; returns once it is on disk. */
    private suspend fun persist(): Boolean = writes.withLock {
        val current = state.value
        // An order on its way is written as the one on screen, which it is again after a restart.
        val order = current.withSentOrderBack()
        val record = DeviceDraft(
            order.draftId,
            order.draft,
            order.customerCopy,
            order.lockedTicket,
            order.pending,
            order.next,
            orderStation,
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
        mutableState.update { it.withNextOrder().copy(lockedTicket = null, pending = null) }
    }

    /** Nothing was printed, so an order that was on its way is back on screen. */
    private fun clearPending() {
        mutableState.update { it.withSentOrderBack().copy(pending = null) }
        persistSoon()
    }

    // --- Printing ---

    /**
     * Asks the station to number, save and print the draft, once. The next order can be started
     * right away, so nothing tapped during the print is lost.
     */
    fun submit() = exclusively { current ->
        val before = state.value
        if (before.lockedTicket != null || before.unresolved != null || before.pending != null) return@exclusively
        // Refuse an unprintable order before involving the station.
        val plates = before.draft.printablePlates(before.menu)
        val pending = PendingPrint(newId(), reprint = false, station = current.station)
        val clock = clock()
        mutableState.update {
            it.withNextOrder().copy(sent = HeldOrder(before.draftId, before.draft), sending = "the order")
        }
        if (!record(pending)) return@exclusively
        deliver(current, before.customerCopy) {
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

    /**
     * A new attempt for a saved order: same number, ticket and labels, and a customer slip if it
     * had one. Without an [order], the one whose outcome is unknown, or else the last.
     */
    fun reprint(order: SavedOrder? = null, checkedOutput: Boolean = false) = exclusively { current ->
        val before = state.value
        if (before.pending != null) return@exclusively
        val saved = order ?: before.unresolvedOrder ?: before.lastOrder ?: before.lockedTicket?.let { SavedOrder(it) }
        if (saved == null) {
            notify(NoticeKind.PROBLEM, "There's no order to reprint yet.")
            return@exclusively
        }
        if (before.unresolved != null && !checkedOutput) {
            notify(NoticeKind.PROBLEM, CHECK_FIRST)
            return@exclusively
        }
        val ticket = saved.ticket
        val pending = PendingPrint(newId(), reprint = true, ticket, current.station)
        if (!record(pending)) return@exclusively
        mutableState.update { it.copy(sending = "order #${ticket.reference}") }
        // What the order printed the first time, whatever the switch says for the next one.
        deliver(current, saved.customerCopy) {
            current.api.reprint(ticket.id, ReprintRequest(pending.attemptId, checkedOutput, saved.customerCopy))
        }
    }

    /** The request is on disk before it can leave, so it is never forgotten. */
    private suspend fun record(pending: PendingPrint): Boolean {
        mutableState.update { it.copy(pending = pending) }
        if (persist()) return true
        mutableState.update { it.withSentOrderBack().copy(pending = null) }
        notify(NoticeKind.PROBLEM, "Nothing was sent. $SAVE_PROBLEM")
        return false
    }

    private suspend fun deliver(
        current: Link,
        customerCopy: Boolean,
        send: suspend () -> Printed,
    ): Unit = withContext(NonCancellable) {
        try {
            val printed = send()
            val attempt = printed.attempt?.takeIf { it.id.isNotEmpty() } ?: Attempt(
                id = state.value.pending?.attemptId.orEmpty(),
                ticketId = printed.ticket.id,
                createdAtMillis = now().toEpochMilli(),
                reprint = state.value.pending?.reprint == true,
                customerCopy = customerCopy,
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
        } finally {
            // Without an answer it can't stay out of sight. Either way, sending is over.
            mutableState.update { it.withSentOrderBack().copy(sending = null) }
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
            val next = it.copy(latestAttempt = attempt, latestTicket = ticket, pending = null)
            when {
                it.lastTicket?.id == ticket.id -> next.copy(
                    lastTicketAttempts = it.lastTicketAttempts.filterNot { each -> each.id == attempt.id } + attempt,
                )
                // Reprinting an older order doesn't make it the last one.
                pending.reprint && it.lastTicket != null -> next
                else -> next.copy(lastTicket = ticket, lastTicketAttempts = listOf(attempt))
            }
        }
        when {
            // The next order is on screen already.
            accepted && before.sent != null -> mutableState.update { it.copy(sent = null) }
            // Only the draft this ticket came from is cleared; another one is kept.
            accepted && (!pending.reprint || before.lockedTicket?.id == ticket.id) -> startOver()
            !accepted && !pending.reprint -> mutableState.update { it.withSentOrderBack().copy(lockedTicket = ticket) }
        }
        persist()
        announce(SavedOrder(ticket, listOf(attempt)), outcome, pending.reprint)
    }

    private fun announce(saved: SavedOrder, outcome: Outcome, reprint: Boolean) {
        val reference = saved.ticket.reference
        val order = if (reprint) "the reprint of #$reference" else "#$reference"
        when (outcome.status) {
            AttemptStatus.ACCEPTED -> {
                val message = when {
                    outcome.simulated -> "Simulated print of $order. Nothing is on paper."
                    outcome.confirmed -> "Sent $order to the printer."
                    else -> "Sent $order. Check the paper: the printer doesn't report status."
                }
                notify(NoticeKind.SUCCESS, message, reprint = saved)
            }
            AttemptStatus.FAILED -> notify(NoticeKind.PROBLEM, "${order.replaceFirstChar { it.uppercaseChar() }} was not printed. ${outcome.message}")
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
        notify(NoticeKind.SUCCESS, "Sign-in code printed. It works once, and the slip says for how long.")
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
                refreshFrom(current, checkPrinter = true)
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

    /** Releases a locked order. Confirmed by the screen first. */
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

    /**
     * Refreshes for as long as it runs, which is while the app is on screen. The live stream brings the
     * queue and the printer's state; this brings the rest, and everything while there is no stream.
     */
    suspend fun keepCurrent() {
        var waited = REFRESH_LIVE_MS
        while (true) {
            val now = state.value
            val steady = printerLive && now.pending == null && now.printer.link != PrinterLink.UNREACHABLE
            if (!steady || waited >= REFRESH_LIVE_MS) {
                refresh()
                waited = 0
            }
            delay(REFRESH_MS)
            waited += REFRESH_MS
        }
    }

    private suspend fun refreshFrom(current: Link, checkPrinter: Boolean = false) {
        if (link !== current) return
        val asked = ++generation
        val askedMenu = menuGeneration
        val askedPrinter = printerGeneration
        val clock = clock()
        try {
            val view = current.api.state(clock, checkPrinter)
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
                    latestTicket = view.latestTicket,
                    today = view.today,
                    printer = if (askedPrinter == printerGeneration) view.printer else it.printer,
                )
            }
            view.problem?.let { notify(NoticeKind.PROBLEM, it) }
            val cache = StationCache(
                state.value.menu,
                view.nextNumber,
                view.lastTicket,
                view.lastTicketAttempts,
                view.latestAttempt,
                view.latestTicket,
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

    /** This tablet's latest orders. They are read when asked for and not kept. */
    suspend fun recent(): RecentAnswer {
        val current = link ?: return RecentAnswer.Unavailable(OFFLINE)
        return try {
            RecentAnswer.Ready(current.api.recent())
        } catch (e: StationError.NoAnswer) {
            RecentAnswer.Unavailable("${e.message} Recent orders show once it answers.")
        } catch (e: StationError) {
            RecentAnswer.Unavailable(e.message.orEmpty())
        }
    }

    // --- What the station says on its own ---

    /**
     * Keeps the queue and the printer's state current for as long as it runs, which is while the app
     * is on screen. A lost connection is made again, and starts with all of both.
     */
    suspend fun listen() {
        try {
            links.collectLatest { current -> if (current != null) follow(current) }
        } finally {
            deaf()
        }
    }

    private fun deaf() {
        printerLive = false
        mutableState.update { it.copy(queueLive = false) }
    }

    /** The tablets that this station had when it last said, or null before it has. */
    private var known: Set<String>? = null

    /** Waits for a message that is there, which may be about a print or offer to undo something. */
    private fun announceJoined(names: List<String>) {
        if (names.isEmpty()) return
        scope.launch {
            state.first { it.notice == null }
            notify(NoticeKind.INFO, "${names.joinToString(" and ") { "“$it”" }} joined this station.")
        }
    }

    private suspend fun follow(current: Link) {
        printerLive = false
        var wait = LIVE_RETRY_MS
        while (true) {
            try {
                current.api.live(clock()).collect { news ->
                    wait = LIVE_RETRY_MS
                    when (news) {
                        is Queue -> mutableState.update { it.copy(queue = news, queueLive = true) }
                        is PrinterState -> {
                            printerLive = true
                            printerGeneration++
                            mutableState.update { it.copy(printer = news) }
                        }
                        is SignedIn -> {
                            // Those there from the start aren't news. Those who came while this was cut off are.
                            val joined = known?.let { before -> news.devices.filterNot { it.id in before } }.orEmpty()
                            known = news.devices.map { it.id }.toSet()
                            announceJoined(joined.map { it.name })
                        }
                    }
                }
                // Too old for this, until it is updated.
                printerLive = false
                mutableState.update { it.copy(queue = null, queueLive = false) }
                wait = LIVE_MISSING_MS
            } catch (e: StationError) {
                val lost = printerLive
                deaf()
                // What it last said of the printer may no longer hold, so find out now.
                if (lost && e !is StationError.SignedOut) refresh()
                if (e is StationError.SignedOut) {
                    // Not from here: leaving ends this very loop.
                    scope.launch { if (link === current) signedOutByStation() }
                    return
                }
            }
            delay(wait)
            wait = maxOf(wait, minOf(wait * 2, LIVE_RETRY_MOST_MS))
        }
    }

    /** Shows or hides the queue on every tablet. Orders are kept for it either way. */
    fun setQueueEnabled(enabled: Boolean) = changeQueue(
        { it.setQueueEnabled(enabled) },
        { notify(NoticeKind.INFO, if (enabled) "The order queue is on for every tablet." else "The order queue is off for every tablet.") },
    )

    /** Takes orders off the queue and offers to put them back. */
    fun markDone(orders: List<SavedOrder>) {
        val ids = orders.map { it.ticket.id }
        if (ids.isEmpty()) return
        val what = orders.singleOrNull()?.let { "#${it.ticket.reference} is done." } ?: "${ids.size} orders are done."
        mutableState.update { it.copy(finishing = it.finishing + ids) }
        changeQueue(
            {
                try {
                    it.markDone(ids)
                } finally {
                    mutableState.update { now -> now.copy(finishing = now.finishing - ids.toSet()) }
                }
            },
            { notify(NoticeKind.INFO, what, reopen = ids) },
        )
    }

    fun reopen(ticketIds: List<String>) = changeQueue(
        { it.reopen(ticketIds) },
        { mutableState.update { if (it.notice?.reopen == ticketIds) it.copy(notice = null) else it } },
    )

    /** The change itself shows when the station sends the new queue. Orders and prints don't wait for it. */
    private fun changeQueue(change: suspend (StationApi) -> Unit, done: () -> Unit) {
        val current = link ?: return
        scope.launch {
            try {
                change(current.api)
                if (link === current) done()
            } catch (e: StationError) {
                report(e)
            }
        }
    }

    // --- Paper on screen ---

    /** What the draft would print. The station keeps nothing from it. */
    suspend fun preview(): PaperAnswer {
        val current = state.value
        val plates = try {
            current.draft.printablePlates(current.menu)
        } catch (e: RuleViolation) {
            return PaperAnswer.Unavailable(if (current.draft.tacoCount == 0) "Add a taco to see the ticket." else e.message.orEmpty())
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

    private fun notify(
        kind: NoticeKind,
        message: String,
        reprint: SavedOrder? = null,
        removed: RemovedLine? = null,
        toppings: ToppingChange? = null,
        reopen: List<String>? = null,
    ) {
        noticeCount++
        mutableState.update {
            it.copy(notice = Notice(noticeCount, kind, message, reprint, removed, reopen, toppings))
        }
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
