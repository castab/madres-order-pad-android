package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.MenuChoice
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Tally
import com.madrestacoshop.orderpad.printing.PaperJob

private fun choice(category: ChoiceCategory, name: String) = MenuChoice(name.lowercase(), category, name)

val SEED_MENU = Menu(
    proteins = Menu.SEED_PROTEINS.map { choice(ChoiceCategory.PROTEIN, it) },
    sides = Menu.SEED_SIDES.map { choice(ChoiceCategory.SIDE, it) },
)

/**
 * A station in memory. Each print call can be made to lose its answer, before or
 * after the station acted, as a dropped network would.
 */
class FakeStation : StationApi {
    enum class Cut { NONE, BEFORE_SENDING, NEVER_ARRIVES, ANSWER_LOST }

    var cut = Cut.NONE
    var away = false

    /** The print request in hand still arrives; everything after it fails. */
    var awayAfterThis = false
    var signedOut = false

    /** What the printer makes of the next job. */
    var status = AttemptStatus.ACCEPTED

    /** When set, resolve reports the attempt as still on the printer. */
    var stillPrinting = false

    val calls = mutableListOf<String>()
    private val tickets = mutableListOf<OrderTicket>()
    private val attempts = mutableListOf<Attempt>()
    var menu = SEED_MENU
    var tallyResets = 0

    /** Runs as a print request arrives, to look at the tablet at that moment. */
    var onPrintRequest: suspend (String) -> Unit = {}

    fun count(call: String) = calls.count { it == call }

    private fun enter(call: String) {
        calls.add(call)
        if (away) throw StationError.NoAnswer(false)
        if (signedOut) throw StationError.SignedOut()
    }

    private fun message(status: AttemptStatus) = "Printer says $status."

    /** Whether each print, in order, included a customer slip. */
    val customerCopies = mutableListOf<Boolean>()

    private fun printed(ticket: OrderTicket, attemptId: String, reprint: Boolean, customerCopy: Boolean): Printed {
        customerCopies += customerCopy
        val attempt = Attempt(
            id = attemptId,
            ticketId = ticket.id,
            createdAtMillis = ticket.createdAtMillis,
            reprint = reprint,
            customerCopy = customerCopy,
            status = status,
            message = message(status),
        )
        attempts.add(attempt)
        return Printed(
            ticket,
            attempt,
            Outcome(status, message = message(status), confirmed = status == AttemptStatus.ACCEPTED),
        )
    }

    private suspend fun print(call: String, attemptId: String, work: () -> Printed): Printed {
        enter(call)
        onPrintRequest(attemptId)
        val mode = cut
        cut = Cut.NONE
        if (mode == Cut.BEFORE_SENDING) throw StationError.NoAnswer(false)
        if (mode == Cut.NEVER_ARRIVES) throw StationError.NoAnswer(true)
        val result = work()
        if (awayAfterThis) {
            away = true
            awayAfterThis = false
        }
        if (mode == Cut.ANSWER_LOST) throw StationError.NoAnswer(true)
        return result
    }

    override suspend fun submit(request: SubmitRequest): Printed = print("submit", request.attemptId) {
        val number = tickets.size + 1L
        val ticket = OrderTicket(
            id = "ticket-$number",
            number = number,
            createdAtMillis = request.at,
            zoneId = request.zone,
            utcOffsetSeconds = request.utcOffsetSeconds,
            customerName = request.name.ifBlank { null },
            plates = request.plates,
        )
        tickets.add(ticket)
        printed(ticket, request.attemptId, reprint = false, request.customerCopy)
    }

    override suspend fun reprint(ticketId: String, request: ReprintRequest): Printed =
        print("reprint", request.attemptId) {
            if (request.checkedOutput) acknowledgeAll()
            printed(tickets.first { it.id == ticketId }, request.attemptId, reprint = true, request.customerCopy)
        }

    override suspend fun recent(): List<SavedOrder> {
        enter("recent")
        return tickets.asReversed().map { ticket -> SavedOrder(ticket, attempts.filter { it.ticketId == ticket.id }) }
    }

    override suspend fun resolve(attemptId: String): Resolved {
        enter("resolve")
        val attempt = attempts.firstOrNull { it.id == attemptId } ?: return Resolved(false)
        val ticket = tickets.first { it.id == attempt.ticketId }
        return Resolved(true, if (stillPrinting) attempt.copy(status = null) else attempt, ticket)
    }

    override suspend fun state(clock: Clock): StationView {
        enter("state")
        val last = tickets.lastOrNull()
        return StationView(
            menu = menu,
            nextNumber = tickets.size + 1L,
            lastTicket = last,
            lastTicketAttempts = attempts.filter { it.ticketId == last?.id },
            latestAttempt = attempts.lastOrNull(),
            latestTicket = attempts.lastOrNull()?.let { latest -> tickets.first { it.id == latest.ticketId } },
            today = Tally(tickets.sumOf { ticket -> ticket.plates.sumOf { it.tacoCount } }),
            printer = PrinterState(PrinterLink.READY, "Ready.", PrinterKind.SIMULATED),
        )
    }

    private fun acknowledgeAll() {
        attempts.replaceAll { it.copy(acknowledged = true) }
    }

    override suspend fun acknowledge(attemptId: String, checkedOutput: Boolean) {
        enter("acknowledge")
        if (checkedOutput) acknowledgeAll()
    }

    override suspend fun resetTally() {
        enter("resetTally")
        tallyResets++
    }

    override suspend fun resetNumbers() = enter("resetNumbers")

    override suspend fun unpair() = enter("unpair")

    override suspend fun paper(ticketId: String, reprint: Boolean, customerCopy: Boolean): PaperJob {
        enter("paper")
        return PaperJob(emptyList())
    }

    override suspend fun preview(request: PreviewRequest): PaperJob {
        enter("preview")
        return PaperJob(emptyList())
    }

    override suspend fun testPrint(clock: Clock): Outcome {
        enter("testPrint")
        return Outcome(status)
    }

    override suspend fun printCodes(count: Int): Int {
        enter("printCodes")
        return count
    }

    override suspend fun addChoice(category: ChoiceCategory, name: String): Menu {
        enter("addChoice")
        menu = menu.add(category, name, "new-$name")
        return menu
    }

    override suspend fun renameChoice(id: String, name: String): Menu {
        enter("renameChoice")
        menu = menu.rename(id, name)
        return menu
    }

    override suspend fun removeChoice(id: String): Menu {
        enter("removeChoice")
        menu = menu.remove(id)
        return menu
    }

    override suspend fun moveChoice(id: String, offset: Int): Menu {
        enter("moveChoice")
        menu = menu.move(id, offset)
        return menu
    }

    override suspend fun simulate(mode: SimulatedMode) = enter("simulate")
}

/** Signed in to [station] under [key] until told to forget it. */
class FakePairing(private val station: FakeStation, var key: String = "key-one") : Pairing {
    var signedIn = true

    override suspend fun current(): Link? = if (signedIn) Link("https://station:8443", key, station) else null

    override suspend fun pair(address: String, check: String, code: String, deviceName: String): Link {
        signedIn = true
        station.signedOut = false
        return Link(address, key, station)
    }

    override suspend fun forget() {
        signedIn = false
    }
}
