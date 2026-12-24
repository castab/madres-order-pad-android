package com.madrestacoshop.orderpad

import com.madrestacoshop.orderpad.data.AttemptStatus
import com.madrestacoshop.orderpad.data.OrderStore
import com.madrestacoshop.orderpad.data.OrderDatabase
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.ProteinCount
import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.domain.addPlate
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.domain.allToppings
import com.madrestacoshop.orderpad.domain.rename
import com.madrestacoshop.orderpad.domain.setLineToppings
import com.madrestacoshop.orderpad.domain.setPlateToppings
import com.madrestacoshop.orderpad.domain.toggleSide
import com.madrestacoshop.orderpad.printing.FailureCode
import com.madrestacoshop.orderpad.printing.PrinterKind
import com.madrestacoshop.orderpad.printing.SendResult
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val FAILED = SendResult.Failed(FailureCode.PRINTER_BUSY, "Test failure before sending.")
private val UNKNOWN = SendResult.Unknown(FailureCode.TIMEOUT, "Test timeout.")

private fun Harness.chicagoTime(value: String): Instant = LocalDateTime.parse(value).atZone(zone).toInstant()

class StationTest {
    @Test
    fun workedExample_thenReprintKeepsTheOriginalTicketAndAnotherDraft() = onMain {
        val h = Harness().start()
        h.db.orderDao().saveStation(h.db.orderDao().station()!!.copy(lastNumber = 42))
        h.station.refresh()
        h.await { it.nextNumber == 43L }

        h.tap("Asada", "Asada", "Asada")
        h.edit { it.setLineToppings(0, 0, listOf(Topping.ONION), justOne = true) }
        h.edit { it.toggleSide(0, "Grilled onions") }
        h.edit { it.addPlate() }
        h.tap("Chicken", "Chicken")
        h.edit { it.setPlateToppings(1, allToppings) }
        h.edit { it.rename("josé") }
        h.station.setCustomerCopy(true)
        val sent = h.submit()

        assertEquals(1, h.printer.jobs.size)
        assertEquals(2, h.printer.jobs[0].cuts)
        val ticket = sent.lastTicket!!
        assertEquals(43L, ticket.number)
        assertEquals("José", ticket.customerName)
        assertEquals(5, ticket.tacoCount)
        assertEquals(2, ticket.plates.size)
        assertEquals(
            listOf("Asada" to 2, "Asada, no onion" to 1),
            ticket.plates[0].lines.map { it.displayName to it.quantity },
        )
        assertEquals(listOf("Grilled onions"), ticket.plates[0].sides)
        assertEquals(listOf("Chicken, plain" to 2), ticket.plates[1].lines.map { it.displayName to it.quantity })
        assertEquals(listOf(ProteinCount("Asada", 3), ProteinCount("Chicken", 2)), sent.today.byProtein)
        assertEquals(listOf(AttemptStatus.ACCEPTED), sent.lastTicketAttempts.map { it.status })
        assertEquals(44L, sent.nextNumber)
        assertTrue(sent.draft.isBlank)
        assertEquals(false, sent.customerCopy)
        assertNull(sent.lockedTicketId)

        h.tap("Chorizo")
        val chicken = h.state.menu.proteins.first { it.name == "Chicken" }
        h.station.renameChoice(chicken.id, "Pollo")
        h.await { "Pollo" in it.menu.names(ChoiceCategory.PROTEIN) }
        val before = h.state.draft
        val after = h.reprint()

        assertEquals(2, h.printer.jobs.size)
        val reprint = h.printer.jobs[1]
        assertEquals(1, reprint.cuts)
        assertTrue(reprint.text.contains("REPRINT"))
        assertTrue(reprint.text.contains("#0043"))
        assertTrue(reprint.text.contains("CHICKEN"))
        assertTrue(reprint.text.contains("Ticket ID: ${ticket.id}"))
        assertEquals(ticket, after.lastTicket)
        assertEquals(5, after.today.tacos)
        assertEquals(before, after.draft)
        assertEquals(1, h.db.orderDao().tickets().size)
        assertEquals(44L, h.submit().lastTicket!!.number)
    }

    @Test
    fun twoQuickTapsMakeOneOrderAndOneSend() = onMain {
        val h = Harness().start()
        val release = CompletableDeferred<SendResult>()
        h.printer.respond = { release.await() }
        h.tap("Asada")
        h.station.submit()
        h.station.submit()
        h.waitForSends(1)
        // Taps and another submit while sending change nothing.
        h.edit { it.addTaco("Chicken") }
        h.station.submit()
        h.station.reprint()
        assertEquals(1, h.state.draft.tacoCount)
        release.complete(ACCEPTED)
        h.idle()
        assertEquals(1, h.printer.jobs.size)
        assertEquals(1, h.db.orderDao().tickets().size)
    }

    @Test
    fun parallelSubmitTransactionsCommitOnce() = onMain {
        val h = Harness().start()
        h.tap("Asada")
        val draftId = h.state.draftId
        val revision = h.state.revision
        val results = List(2) {
            async(Dispatchers.IO) {
                runCatching { h.store.submit(draftId, revision, h.now, h.zone, PrinterKind.SIMULATED) }
            }
        }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, h.db.orderDao().tickets().size)
        assertEquals(1L, h.db.orderDao().station()!!.lastNumber)
    }

    @Test
    fun aFailureInsideTheSubmitTransactionCommitsNothing() = onMain {
        var armed = false
        var calls = 0
        val h = Harness(newId = {
            // The second ID of a submit is the attempt's, after the ticket was inserted.
            if (armed && ++calls == 2) error("forced")
            UUID.randomUUID().toString()
        }).start()
        h.tap("Asada")
        armed = true
        val state = h.submit()
        assertNotNull(state.storageProblem)
        assertEquals(0, h.printer.jobs.size)
        assertTrue(h.db.orderDao().tickets().isEmpty())
        assertEquals(0L, h.db.orderDao().station()!!.lastNumber)
        assertNull(h.db.orderDao().draft()!!.lockedTicketId)
    }

    private suspend fun assertRecovered(name: String, sendsBefore: Int = 0) {
        val restarted = Harness(name).start()
        assertEquals(0, restarted.printer.jobs.size)
        val state = restarted.state
        assertEquals(AttemptStatus.UNKNOWN, state.unresolved!!.status)
        assertEquals(1L, state.lockedTicket!!.number)

        // Nothing moves until someone says they looked.
        restarted.station.submit()
        restarted.idle()
        restarted.reprint(checked = false)
        restarted.station.newOrder(checkedOutput = false)
        restarted.idle()
        assertEquals(0, restarted.printer.jobs.size)
        assertNotNull(restarted.state.unresolved)

        val done = restarted.reprint(checked = true)
        assertEquals(1, restarted.printer.jobs.size)
        assertTrue(restarted.printer.jobs[0].text.contains("REPRINT"))
        assertNull(done.unresolved)
        assertNull(done.lockedTicketId)
        assertEquals(1, restarted.db.orderDao().tickets().size)
        restarted.db.close()
    }

    @Test
    fun crashAfterCommitIsUnknownAndSendsNothingOnRestart() = onMain {
        val name = freshDatabase("crash-commit.db")
        val h = Harness(name).start()
        h.tap("Asada")
        h.store.submit(h.state.draftId, h.state.revision, h.now, h.zone, PrinterKind.SIMULATED)
        h.db.close()
        assertRecovered(name)
    }

    @Test
    fun crashAfterClaimIsUnknownAndSendsNothingOnRestart() = onMain {
        val name = freshDatabase("crash-claim.db")
        val h = Harness(name).start()
        h.tap("Asada")
        val pending = h.store.submit(h.state.draftId, h.state.revision, h.now, h.zone, PrinterKind.SIMULATED)
        assertTrue(h.store.claim(pending.attemptId, h.now))
        assertTrue("an attempt is claimed only once", !h.store.claim(pending.attemptId, h.now))
        h.db.close()
        assertRecovered(name)
    }

    @Test
    fun crashDuringSendIsUnknownAndALateResultCannotChangeIt() = onMain {
        val name = freshDatabase("crash-send.db")
        val first = Harness(name).start()
        val late = CompletableDeferred<SendResult>()
        first.printer.respond = { late.await() }
        first.tap("Asada")
        first.station.submit()
        first.waitForSends(1)

        val restarted = Harness(name).start()
        assertEquals(AttemptStatus.UNKNOWN, restarted.state.unresolved!!.status)

        late.complete(ACCEPTED)
        first.idle()
        restarted.station.refresh()
        restarted.settle()
        val attempt = restarted.db.orderDao().latestAttempt()!!
        assertEquals("unknown", attempt.status)
        assertNotNull(restarted.db.orderDao().draft()!!.lockedTicketId)
        assertEquals(0, restarted.printer.jobs.size)
        first.db.close()
        restarted.db.close()
    }

    @Test
    fun anAcceptedResultThatCannotBeSavedIsRetriedWithoutResending() = onMain {
        class FlakyStore(db: OrderDatabase, newId: () -> String) : OrderStore(db, newId) {
            var failures = 1
            override suspend fun finish(
                attemptId: String,
                status: AttemptStatus,
                code: String?,
                message: String,
                now: Instant,
            ) {
                if (failures-- > 0) error("disk full")
                super.finish(attemptId, status, code, message, now)
            }
        }
        val h = Harness(storeFactory = ::FlakyStore).start()
        h.tap("Asada")
        val stuck = h.submit()
        assertNotNull(stuck.storageProblem)
        h.station.submit()
        h.reprint()
        assertEquals(1, h.printer.jobs.size)

        h.station.retrySaving()
        val saved = h.idle()
        assertNull(saved.storageProblem)
        assertNull(saved.lockedTicketId)
        assertEquals(AttemptStatus.ACCEPTED, saved.latestAttempt!!.status)
        assertEquals(1, h.printer.jobs.size)
    }

    @Test
    fun aFailedSendKeepsTheOrderLockedUntilItIsReprinted() = onMain {
        val h = Harness().start()
        h.printer.respond = { FAILED }
        h.tap("Asada")
        val failed = h.submit()
        assertEquals(1L, failed.lockedTicket!!.number)
        assertEquals(1, failed.draft.tacoCount)
        h.edit { it.addTaco("Chicken") }
        assertEquals(1, h.state.draft.tacoCount)

        h.printer.respond = { ACCEPTED }
        val reprinted = h.reprint()
        assertNull(reprinted.lockedTicketId)
        assertTrue(reprinted.draft.isBlank)
        assertEquals(1, reprinted.today.tacos)
        assertEquals(1, h.db.orderDao().tickets().size)
        assertEquals(2, reprinted.lastTicketAttempts.size)
    }

    @Test
    fun anUnknownOutcomeBlocksUntilTheOutputIsCheckedAndSurvivesRestart() = onMain {
        val name = freshDatabase("unknown.db")
        val h = Harness(name).start()
        h.printer.respond = { UNKNOWN }
        h.tap("Asada")
        assertNotNull(h.submit().unresolved)
        h.db.close()

        val restarted = Harness(name).start()
        assertNotNull(restarted.state.unresolved)
        restarted.station.resetNumbers()
        restarted.idle()
        assertEquals(2L, restarted.state.nextNumber)
        restarted.station.newOrder(checkedOutput = true)
        val state = restarted.idle()
        assertNull(state.unresolved)
        assertNull(state.lockedTicketId)
        assertTrue(state.draft.isBlank)
        assertEquals(1L, state.lastTicket!!.number)
        assertEquals(0, restarted.printer.jobs.size)
        restarted.db.close()
    }

    @Test
    fun aFailedOrUnknownReprintLeavesTheOtherDraftAlone() = onMain {
        val h = Harness().start()
        h.tap("Asada")
        h.submit()
        h.tap("Chorizo")
        val draft = h.state.draft

        h.printer.respond = { FAILED }
        assertEquals(draft, h.reprint().draft)
        assertNull(h.state.lockedTicketId)

        h.printer.respond = { UNKNOWN }
        assertNotNull(h.reprint().unresolved)
        h.station.acknowledge(checkedOutput = true)
        val state = h.idle()
        assertNull(state.unresolved)
        assertEquals(draft, state.draft)
        assertTrue(state.canEdit)
    }

    @Test
    fun permissionAndPaperProblemsStopBeforeAnythingIsSaved() = onMain {
        val h = Harness().start()
        h.tap("Asada")

        h.printer.needPermission()
        h.printer.grantsAccess = false
        assertNull(h.submit().lockedTicketId)

        h.printer.grantsAccess = true
        val granted = h.submit()
        assertTrue(granted.notice!!.message.contains("Press Print again"))
        assertEquals("granting access never prints", 0, h.printer.jobs.size)
        assertEquals(1L, granted.nextNumber)

        h.printer.runOutOfPaper()
        val blocked = h.submit()
        assertTrue(blocked.notice!!.message.contains("paper"))
        assertTrue(h.db.orderDao().tickets().isEmpty())
        assertTrue(blocked.canEdit)
        assertEquals(0, h.printer.jobs.size)
    }

    @Test
    fun todayStartsAgainAtFourInTheMorning() = onMain {
        val h = Harness()
        h.now = h.chicagoTime("2026-12-19T03:59:00")
        h.start()
        h.tap("Asada", "Asada")
        assertEquals(2, h.submit().today.tacos)
        h.now = h.chicagoTime("2026-12-19T04:00:00")
        h.station.refresh()
        h.await { it.today.tacos == 0 }
        h.tap("Chicken")
        assertEquals(1, h.submit().today.tacos)
    }

    @Test
    fun tallyAndNumberResetsAreIndependent() = onMain {
        val h = Harness().start()
        h.tap("Asada")
        val first = h.submit().lastTicket!!
        h.station.resetTally()
        assertEquals(0, h.idle().today.tacos)
        assertEquals(2L, h.state.nextNumber)
        h.tap("Chicken")
        assertEquals(1, h.submit().today.tacos)

        h.station.resetNumbers()
        assertEquals(1L, h.idle().nextNumber)
        assertEquals(1, h.state.today.tacos)
        h.tap("Asada")
        val again = h.submit().lastTicket!!
        assertEquals(1L, again.number)
        assertNotEquals(first.id, again.id)

        h.printer.respond = { FAILED }
        h.tap("Asada")
        h.submit()
        h.station.resetTally()
        assertTrue(h.idle().notice!!.message.contains("Finish the saved order"))
    }

    @Test
    fun theDraftNameCopyChoiceAndMenuSurviveRestart() = onMain {
        val name = freshDatabase("restart.db")
        val h = Harness(name).start()
        h.tap("Asada")
        h.edit { it.toggleSide(0, "Grilled peppers") }
        h.edit { it.rename("Muñoz Peña") }
        h.station.setCustomerCopy(true)
        h.station.addChoice(ChoiceCategory.PROTEIN, "Carnitas")
        h.await { "Carnitas" in it.menu.names(ChoiceCategory.PROTEIN) }
        h.settle()
        val before = h.state
        h.db.close()

        val restarted = Harness(name).start()
        assertEquals(before.draft, restarted.state.draft)
        assertEquals(true, restarted.state.customerCopy)
        assertEquals(before.menu, restarted.state.menu)
        assertEquals("seeded once", 5, restarted.state.menu.proteins.size)
        assertEquals(0, restarted.printer.jobs.size)
        restarted.db.close()
    }

    @Test
    fun aRetiredChoiceInTheDraftStillPrints() = onMain {
        val h = Harness().start()
        h.tap("Chorizo")
        val chorizo = h.state.menu.proteins.first { it.name == "Chorizo" }
        h.station.removeChoice(chorizo.id)
        h.await { "Chorizo" !in it.menu.names(ChoiceCategory.PROTEIN) }
        assertEquals("Chorizo", h.submit().lastTicket!!.plates[0].lines[0].protein)
    }

    @Test
    fun fiveHundredOrdersKeepUniqueNumbersAndAnExactTally() = onMain(timeoutMs = 180_000) {
        val h = Harness().start()
        var tacos = 0
        repeat(500) { index ->
            h.tap(if (index % 2 == 0) "Asada" else "Chicken")
            if (index % 5 == 0) h.tap("Adobada")
            tacos += h.state.draft.tacoCount
            h.submit()
        }
        val tickets = h.db.orderDao().tickets()
        assertEquals((1L..500L).toList(), tickets.map { it.number })
        assertEquals(500, tickets.map { it.id }.toSet().size)
        assertEquals(tacos, h.state.today.tacos)
        assertEquals(500, h.printer.jobs.size)
        assertEquals(501L, h.state.nextNumber)
    }
}
