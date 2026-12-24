package com.madrestacoshop.orderpad.data

import androidx.room.withTransaction
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.MenuChoice
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Tally
import com.madrestacoshop.orderpad.domain.businessDayStart
import com.madrestacoshop.orderpad.domain.printablePlates
import com.madrestacoshop.orderpad.domain.refuse
import com.madrestacoshop.orderpad.domain.submittedCustomerName
import com.madrestacoshop.orderpad.domain.tallyOf
import com.madrestacoshop.orderpad.printing.PrinterKind
import com.madrestacoshop.orderpad.printing.TicketFormatter
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json

enum class AttemptStatus(val code: String) {
    ACCEPTED("accepted"),
    FAILED("failed"),
    UNKNOWN("unknown"),
}

data class Attempt(
    val id: String,
    val ticketId: String,
    val createdAtMillis: Long,
    val reprint: Boolean,
    val customerCopy: Boolean,
    /** Null while the outcome is still pending. */
    val status: AttemptStatus?,
    val message: String?,
    val acknowledged: Boolean,
) {
    /** Paper may or may not exist and nobody has checked yet. */
    val unresolved: Boolean get() = status == AttemptStatus.UNKNOWN && !acknowledged
}

data class StoredDraft(
    val draftId: String,
    val revision: Long,
    val draft: OrderDraft,
    val customerCopy: Boolean,
    val lockedTicketId: String?,
)

data class Snapshot(
    val draft: StoredDraft,
    val menu: Menu,
    val nextNumber: Long,
    val lastTicket: OrderTicket?,
    val lastTicketAttempts: List<Attempt>,
    val latestAttempt: Attempt?,
    val today: Tally,
)

/** A committed attempt that still has to be claimed and sent, once. */
data class PendingSend(
    val attemptId: String,
    val ticket: OrderTicket,
    val reprint: Boolean,
    val customerCopy: Boolean,
)

private const val INTERRUPTED = "The app closed before the outcome was saved. The ticket may have printed."
private const val CHECK_FIRST = "Check the printed output first."

/**
 * Every durable rule of the station, each as one transaction. No printer I/O
 * happens here, so no transaction is ever held open while printing.
 */
open class OrderStore(
    private val db: OrderDatabase,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao = db.orderDao()
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** Seeds a fresh install; existing data is left exactly as it is. */
    suspend fun seedIfEmpty(): Unit = db.withTransaction {
        if (dao.station() != null) return@withTransaction
        dao.saveStation(StationRow(lastNumber = 0, tallyResetSeq = 0, tallyResetAt = null, lastTicketId = null))
        dao.saveDraft(blankDraft())
        var menu = Menu()
        Menu.SEED_PROTEINS.forEach { menu = menu.add(ChoiceCategory.PROTEIN, it, newId()) }
        Menu.SEED_SIDES.forEach { menu = menu.add(ChoiceCategory.SIDE, it, newId()) }
        dao.insertMenu(rows(menu))
    }

    /**
     * Run once per process, before anything can be sent: an attempt still
     * pending belongs to a process that died, so its outcome is unknown.
     */
    suspend fun recover(now: Instant): Int = db.withTransaction {
        val pending = dao.pendingAttempts()
        pending.forEach {
            dao.finish(it.id, AttemptStatus.UNKNOWN.code, "INTERRUPTED", INTERRUPTED, now.toEpochMilli())
        }
        pending.size
    }

    suspend fun snapshot(now: Instant, zone: ZoneId): Snapshot = db.withTransaction {
        val station = station()
        val last = station.lastTicketId?.let { dao.ticket(it) }
        val since = businessDayStart(now, zone).toEpochMilli()
        Snapshot(
            draft = storedDraft(),
            menu = menu(),
            nextNumber = station.lastNumber + 1,
            lastTicket = last?.let(::decodeTicket),
            lastTicketAttempts = last?.let { row -> dao.attemptsFor(row.id).map(::attempt) }.orEmpty(),
            latestAttempt = dao.latestAttempt()?.let(::attempt),
            today = tallyOf(dao.ticketsSince(station.tallyResetSeq, since).map(::decodeTicket)),
        )
    }

    /** Persists an edit. Ignored when the draft was since locked, replaced or edited again. */
    suspend fun saveDraft(draftId: String, revision: Long, draft: OrderDraft) {
        dao.updateDraft(draftId, revision, json.encodeToString(OrderDraft.serializer(), draft))
    }

    suspend fun setCustomerCopy(value: Boolean) = dao.setCustomerCopy(value)

    /** Number, ticket, draft lock and pending attempt commit together or not at all. */
    suspend fun submit(
        draftId: String,
        revision: Long,
        now: Instant,
        zone: ZoneId,
        printer: PrinterKind,
    ): PendingSend = db.withTransaction {
        requireSettled()
        val row = dao.draft() ?: error("no draft row")
        if (row.draftId != draftId || row.revision != revision || row.lockedTicketId != null) {
            refuse("The order changed while printing was starting. Check it and press Print again.")
        }
        val draft = decodeDraft(row.json)
        val station = station()
        val number = station.lastNumber + 1
        val ticket = OrderTicket(
            id = newId(),
            number = number,
            createdAtMillis = now.toEpochMilli(),
            zoneId = zone.id,
            utcOffsetSeconds = zone.rules.getOffset(now).totalSeconds,
            customerName = submittedCustomerName(draft.name),
            plates = draft.printablePlates(menu()),
        )
        TicketFormatter.requirePrintable(ticket)
        dao.insertTicket(
            TicketRow(
                id = ticket.id,
                number = number,
                submissionSeq = dao.maxSubmissionSeq() + 1,
                sourceDraftId = draftId,
                createdAt = ticket.createdAtMillis,
                zoneId = ticket.zoneId,
                utcOffsetSeconds = ticket.utcOffsetSeconds,
                schema = ticket.schema,
                tacoCount = ticket.tacoCount,
                json = json.encodeToString(OrderTicket.serializer(), ticket),
            ),
        )
        val pending = newAttempt(ticket, reprint = false, row.customerCopy, printer, now)
        dao.saveDraft(row.copy(lockedTicketId = ticket.id))
        dao.saveStation(station.copy(lastNumber = number, lastTicketId = ticket.id))
        pending
    }

    /** A new attempt for the same immutable ticket; never a new number or tally count. */
    suspend fun reprint(
        ticketId: String,
        checkedOutput: Boolean,
        now: Instant,
        printer: PrinterKind,
    ): PendingSend = db.withTransaction {
        requireNothingPending()
        acknowledgeIfChecked(checkedOutput, now)
        val ticket = dao.ticket(ticketId)?.let(::decodeTicket) ?: refuse("That order is no longer saved.")
        val copy = dao.draft()?.customerCopy == true
        newAttempt(ticket, reprint = true, copy, printer, now)
    }

    /** True exactly once per attempt; only the winner may send. */
    suspend fun claim(attemptId: String, now: Instant): Boolean =
        dao.claim(attemptId, newId(), now.toEpochMilli()) == 1

    /** Records the one terminal result. A second or late result changes nothing. */
    open suspend fun finish(
        attemptId: String,
        status: AttemptStatus,
        code: String?,
        message: String,
        now: Instant,
    ): Unit = db.withTransaction {
        if (dao.finish(attemptId, status.code, code, message, now.toEpochMilli()) != 1) return@withTransaction
        if (status != AttemptStatus.ACCEPTED) return@withTransaction
        val ticketId = dao.attempt(attemptId)?.ticketId
        // Only the draft locked to this ticket is cleared; another draft is kept.
        if (dao.draft()?.lockedTicketId == ticketId) dao.saveDraft(blankDraft()) else dao.setCustomerCopy(false)
    }

    /** Starts over, releasing a locked order. Its saved ticket stays. */
    suspend fun newOrder(checkedOutput: Boolean, now: Instant): Unit = db.withTransaction {
        requireNothingPending()
        acknowledgeIfChecked(checkedOutput, now)
        dao.saveDraft(blankDraft())
    }

    /** Clears an unknown outcome while keeping the draft being built. */
    suspend fun acknowledge(checkedOutput: Boolean, now: Instant): Unit = db.withTransaction {
        requireNothingPending()
        acknowledgeIfChecked(checkedOutput, now)
    }

    suspend fun resetTally(now: Instant): Unit = db.withTransaction {
        requireSettled()
        requireUnlocked()
        dao.saveStation(station().copy(tallyResetSeq = dao.maxSubmissionSeq(), tallyResetAt = now.toEpochMilli()))
    }

    suspend fun resetNumbers(): Unit = db.withTransaction {
        requireSettled()
        requireUnlocked()
        dao.saveStation(station().copy(lastNumber = 0))
    }

    suspend fun editMenu(change: (Menu) -> Menu): Unit = db.withTransaction {
        val next = change(menu())
        dao.clearMenu()
        dao.insertMenu(rows(next))
    }

    fun newMenuId(): String = newId()

    private suspend fun requireNothingPending() {
        if (dao.pendingAttempts().isNotEmpty()) refuse("A print is still in progress.")
    }

    private suspend fun requireSettled() {
        requireNothingPending()
        if (dao.latestAttempt()?.let(::attempt)?.unresolved == true) refuse(CHECK_FIRST)
    }

    private suspend fun requireUnlocked() {
        if (dao.draft()?.lockedTicketId != null) refuse("Finish the saved order first: reprint it or start a new order.")
    }

    private suspend fun acknowledgeIfChecked(checkedOutput: Boolean, now: Instant) {
        val latest = dao.latestAttempt()?.let(::attempt) ?: return
        if (!latest.unresolved) return
        if (!checkedOutput) refuse(CHECK_FIRST)
        dao.acknowledge(latest.id, now.toEpochMilli())
    }

    private suspend fun newAttempt(
        ticket: OrderTicket,
        reprint: Boolean,
        customerCopy: Boolean,
        printer: PrinterKind,
        now: Instant,
    ): PendingSend {
        val row = AttemptRow(
            id = newId(),
            seq = dao.maxAttemptSeq() + 1,
            ticketId = ticket.id,
            createdAt = now.toEpochMilli(),
            reprint = reprint,
            customerCopy = customerCopy,
            printerKind = printer.name,
            claimedAt = null,
            claimToken = null,
            status = null,
            code = null,
            message = null,
            completedAt = null,
            acknowledgedAt = null,
        )
        dao.insertAttempt(row)
        return PendingSend(row.id, ticket, reprint, customerCopy)
    }

    private fun blankDraft() = DraftRow(
        draftId = newId(),
        revision = 0,
        json = json.encodeToString(OrderDraft.serializer(), OrderDraft()),
        customerCopy = false,
        lockedTicketId = null,
    )

    private suspend fun station(): StationRow = dao.station() ?: error("station not seeded")

    private suspend fun storedDraft(): StoredDraft {
        val row = dao.draft() ?: error("no draft row")
        return StoredDraft(row.draftId, row.revision, decodeDraft(row.json), row.customerCopy, row.lockedTicketId)
    }

    private suspend fun menu(): Menu {
        val choices = dao.menu().map { MenuChoice(it.id, ChoiceCategory.valueOf(it.category), it.name) }
        return Menu(
            proteins = choices.filter { it.category == ChoiceCategory.PROTEIN },
            sides = choices.filter { it.category == ChoiceCategory.SIDE },
        )
    }

    private fun rows(menu: Menu): List<MenuChoiceRow> = listOf(menu.proteins, menu.sides).flatMap { list ->
        list.mapIndexed { position, choice ->
            MenuChoiceRow(choice.id, choice.category.name, choice.name, Menu.nameKey(choice.name), position)
        }
    }

    private fun decodeDraft(value: String): OrderDraft = json.decodeFromString(OrderDraft.serializer(), value)

    /** Tickets never change, so each is parsed once; Today rereads hundreds late in an event. */
    private val decoded = ConcurrentHashMap<String, OrderTicket>()

    private fun decodeTicket(row: TicketRow): OrderTicket =
        decoded.getOrPut(row.id) { json.decodeFromString(OrderTicket.serializer(), row.json) }

    private fun attempt(row: AttemptRow) = Attempt(
        id = row.id,
        ticketId = row.ticketId,
        createdAtMillis = row.createdAt,
        reprint = row.reprint,
        customerCopy = row.customerCopy,
        status = AttemptStatus.entries.firstOrNull { it.code == row.status },
        message = row.message,
        acknowledged = row.acknowledgedAt != null,
    )
}
