package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.domain.changeQuantity
import com.madrestacoshop.orderpad.domain.selectPlate
import com.madrestacoshop.orderpad.domain.setLineToppings
import com.madrestacoshop.orderpad.domain.setPlateToppings
import com.madrestacoshop.orderpad.domain.togglePlateTopping
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.addPlate
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.domain.toggleSide
import kotlinx.coroutines.CompletableDeferred
import com.madrestacoshop.orderpad.host.FakeNearby
import com.madrestacoshop.orderpad.host.NearbyStation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

private class FailingFiles(directory: File) : DeviceFiles(directory) {
    var failing = false

    override fun writeDraft(value: DeviceDraft) {
        if (failing) throw IOException("disk full")
        super.writeDraft(value)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeStation()
    private val pairing = FakePairing(fake)
    private val nearby = FakeNearby()
    private var ids = 0

    private fun TestScope.open(files: DeviceFiles = DeviceFiles(folder.root)): Station {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return Station(
            pairing = pairing,
            files = files,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            now = { Instant.parse("2026-12-19T01:00:00Z") },
            zone = { ZoneId.of("America/Chicago") },
            newId = { "id-${++ids}" },
            io = dispatcher,
            nearby = nearby,
        ).also { it.start() }
    }

    private val Station.now: StationState get() = state.value

    private fun Station.tap(protein: String = "Asada") = edit { it.addTaco(protein) }

    private fun onDisk() = DeviceFiles(folder.root).readDraft()!!

    @Test
    fun anOrderPrintsOnceAndTheDraftStartsOver() = runTest {
        val station = open()
        station.tap()
        val first = station.now.draftId

        station.submit()

        assertEquals(1, fake.count("submit"))
        assertTrue(station.now.draft.isBlank)
        assertNotEquals(first, station.now.draftId)
        assertNull(station.now.pending)
        assertEquals(2L, station.now.nextNumber)
        assertEquals("Sent #0001 to the printer.", station.now.notice?.message)
        assertNull(onDisk().pending)
    }

    private fun TestScope.watching(): Station = open().also { station -> backgroundScope.launch { station.listen() } }

    private fun Station.openNumbers() = now.queue?.open?.map { it.ticket.number }

    private fun Station.order(protein: String = "Asada") {
        tap(protein)
        submit()
    }

    @Test
    fun theQueueFollowsEveryChange() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        station.order()
        assertEquals(Queue(), station.now.queue)

        station.setQueueEnabled(true)
        assertEquals("The order queue is on for every tablet.", station.now.notice?.message)
        // The one sent while it was off stays off it.
        assertEquals(emptyList<Long>(), station.openNumbers())
        station.order()
        station.order()
        assertEquals(listOf(2L, 3L), station.openNumbers())

        station.markDone(station.now.queue!!.open.take(1))
        assertEquals(listOf(3L), station.openNumbers())
        assertEquals("#0002 is done.", station.now.notice?.message)
        station.reopen(station.now.notice!!.reopen!!)
        assertEquals(listOf(2L, 3L), station.openNumbers())
        assertNull(station.now.notice)

        station.markDone(station.now.queue!!.open)
        assertEquals("2 orders are done.", station.now.notice?.message)
        assertEquals(listOf(3L, 2L), station.now.queue!!.done.map { it.ticket.number })
    }

    @Test
    fun aLostQueueStaysOnScreenAndComesBackWhole() = runTest(UnconfinedTestDispatcher()) {
        fake.showQueue(true)
        val station = watching()
        station.order()
        assertTrue(station.now.queueLive)

        fake.away = true
        fake.cutQueue()
        assertFalse(station.now.queueLive)
        assertEquals(listOf(1L), station.openNumbers())
        advanceTimeBy(60_000)
        // Every few seconds, not constantly.
        assertTrue("${fake.count("live")}", fake.count("live") in 10..16)

        fake.away = false
        advanceTimeBy(5_001)
        assertTrue(station.now.queueLive)
        assertEquals(listOf(1L), station.openNumbers())
    }

    private val coverOpen = PrinterState(
        PrinterLink.READY, "The printer cover is open.", PrinterKind.NETWORK, HardwareStatus(online = true, coverOpen = true, paperOut = false, paperNearEnd = false, error = false),
    )

    @Test
    fun thePrintersStateArrivesWithoutAsking() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        val asked = fake.count("state")
        fake.livePrinter.value = coverOpen
        assertEquals("The printer cover is open.", station.now.printer.blocker)
        assertEquals(asked, fake.count("state"))
        assertEquals(0, fake.count("check"))
        // Only the button has the printer asked there and then.
        station.checkPrinter()
        assertEquals(1, fake.count("check"))
    }

    @Test
    fun anOlderAnswerDoesntReplaceNewerNewsOfThePrinter() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        fake.onState = { fake.livePrinter.value = coverOpen }
        station.refresh()
        assertEquals(coverOpen, station.now.printer)
    }

    @Test
    fun aLostStationIsNoticedAtOnce() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        fake.livePrinter.value = fake.printer
        assertEquals(PrinterLink.READY, station.now.printer.link)
        fake.away = true
        fake.cutQueue()
        assertEquals(PrinterLink.UNREACHABLE, station.now.printer.link)
    }

    @Test
    fun theStationIsReadLessOftenWhileItReportsByItself() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        backgroundScope.launch { station.keepCurrent() }
        advanceTimeBy(5_000) // between two reads, so that a minute holds a fixed number
        fun during(millis: Long): Int {
            val before = fake.count("state")
            advanceTimeBy(millis)
            return fake.count("state") - before
        }
        // A queue but no word of the printer, as from a station that doesn't watch it.
        assertEquals(6, during(60_000))
        fake.livePrinter.value = coverOpen
        assertEquals(2, during(60_000))
        // Without the stream it is up to the tablet again.
        fake.away = true
        fake.cutQueue()
        assertTrue(during(60_000) >= 5)
        assertEquals(PrinterLink.UNREACHABLE, station.now.printer.link)
        fake.away = false
        advanceTimeBy(5_001)
        assertEquals(coverOpen, station.now.printer)
    }

    private fun signedIn(vararg names: String) = SignedIn(names.map { SignedInDevice("id-$it", it) })

    @Test
    fun aTabletThatJoinsIsAnnounced() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        station.now.notice?.let { station.dismissNotice(it.id) }
        fake.signedIn.value = signedIn("Counter", "Kitchen")
        assertNull(station.now.notice)

        fake.signedIn.value = signedIn("Counter", "Kitchen", "Stranger")
        assertEquals("“Stranger” joined this station.", station.now.notice?.message)
        station.dismissNotice(station.now.notice!!.id)

        // One that leaves is no news, and one that came during a lost connection is.
        fake.signedIn.value = signedIn("Counter", "Stranger")
        assertNull(station.now.notice)
        fake.away = true
        fake.cutQueue()
        fake.signedIn.value = signedIn("Counter", "Stranger", "Later")
        fake.away = false
        advanceTimeBy(30_000)
        assertEquals("“Later” joined this station.", station.now.notice?.message)
    }

    @Test
    fun aTabletThatJoinsDoesntHideAnotherMessage() = runTest(UnconfinedTestDispatcher()) {
        val station = watching()
        fake.signedIn.value = signedIn("Counter")
        station.setQueueEnabled(true)
        val earlier = station.now.notice!!
        fake.signedIn.value = signedIn("Counter", "Stranger")
        assertEquals(earlier, station.now.notice)
        station.dismissNotice(earlier.id)
        assertEquals("“Stranger” joined this station.", station.now.notice?.message)
    }

    @Test
    fun aRefusedDoneChangesNothing() = runTest(UnconfinedTestDispatcher()) {
        fake.showQueue(true)
        val station = watching()
        station.order()
        fake.away = true
        station.markDone(station.now.queue!!.open)
        assertEquals(listOf(1L), station.openNumbers())
        assertEquals(NoticeKind.PROBLEM, station.now.notice?.kind)
        assertNull(station.now.notice?.reopen)
    }

    @Test
    fun aStationWithoutAQueueIsAskedAgainNowAndThen() = runTest(UnconfinedTestDispatcher()) {
        fake.showQueue(null)
        val station = watching()
        assertNull(station.now.queue)
        fake.showQueue(true)
        advanceTimeBy(60_001)
        assertEquals(Queue(enabled = true), station.now.queue)
    }

    @Test
    fun beingSignedOutEndsTheQueueAndSigningInBringsItBack() = runTest(UnconfinedTestDispatcher()) {
        fake.showQueue(true)
        val station = watching()
        fake.signedOut = true
        fake.cutQueue()
        advanceTimeBy(1_001)
        assertFalse(station.now.paired)
        assertNull(station.now.queue)
        val asked = fake.count("live")
        advanceTimeBy(60_000)
        assertEquals(asked, fake.count("live"))

        station.signIn("https://station:8443", "AAAA-AAAA", "ABCDE-FGHJK", "Tablet")
        assertEquals(Queue(enabled = true), station.now.queue)
        assertTrue(station.now.queueLive)
    }

    @Test
    fun customerCopyStaysOnUntilSwitchedOff() = runTest {
        val station = open()
        station.setCustomerCopy(true)
        repeat(2) {
            station.tap()
            station.submit()
        }
        assertEquals(listOf(true, true), fake.customerCopies)
        assertTrue(station.now.customerCopy)

        station.tap()
        station.newOrder()
        assertTrue(station.now.customerCopy)
        assertTrue(open().now.customerCopy)
    }

    @Test
    fun aReprintRepeatsTheOriginalAndLeavesTheSwitchAlone() = runTest {
        val station = open()
        station.tap()
        station.submit()
        station.setCustomerCopy(true)
        station.tap("Chicken")

        station.reprint()
        assertEquals("Sent the reprint of #0001 to the printer.", station.now.notice?.message)
        assertTrue(station.now.customerCopy)
        assertEquals(1, station.now.draft.tacoCount)

        station.submit()
        station.setCustomerCopy(false)
        station.reprint()
        // Order one had no slip and order two did, for the order and its reprint alike.
        assertEquals(listOf(false, false, true, true), fake.customerCopies)
        assertFalse(station.now.customerCopy)
    }

    @Test
    fun anOlderOrderCanBeReprintedWithoutBecomingTheLast() = runTest {
        val station = open()
        station.setCustomerCopy(true)
        station.tap()
        station.submit()
        station.setCustomerCopy(false)
        station.tap()
        station.submit()
        station.tap("Chicken")

        val recent = (station.recent() as RecentAnswer.Ready).orders
        assertEquals(listOf(2L, 1L), recent.map { it.ticket.number })
        // The station can't be read afterwards, so this is what the tablet worked out itself.
        fake.awayAfterThis = true
        station.reprint(recent.last())

        assertEquals("Sent the reprint of #0001 to the printer.", station.now.notice?.message)
        assertEquals(1L, station.now.notice?.reprint?.ticket?.number)
        assertEquals(listOf(true, false, true), fake.customerCopies)
        assertEquals(2L, station.now.lastTicket?.number)
        assertEquals("Chicken", station.now.draft.active.lines.single().protein)
        assertTrue(station.recent() is RecentAnswer.Unavailable)
    }

    @Test
    fun anUnknownReprintOfAnOlderOrderIsAboutThatOrder() = runTest {
        val station = open()
        repeat(2) {
            station.tap()
            station.submit()
        }
        val older = (station.recent() as RecentAnswer.Ready).orders.last()
        fake.status = AttemptStatus.UNKNOWN
        station.reprint(older)

        assertEquals(1L, station.now.unresolvedOrder?.ticket?.number)
        assertEquals(2L, station.now.lastTicket?.number)
        assertNull(station.now.lockedTicket)
        // It is still the order in question after a restart without the station.
        fake.away = true
        assertEquals(1L, open().now.unresolvedOrder?.ticket?.number)
        fake.away = false

        fake.status = AttemptStatus.ACCEPTED
        station.reprint(checkedOutput = true)
        assertNull(station.now.unresolved)
        assertEquals("Sent the reprint of #0001 to the printer.", station.now.notice?.message)
    }

    @Test
    fun aRemovedLineCanBePutBack() = runTest {
        val station = open()
        repeat(2) { station.tap() }
        station.removeLine(0, 0)
        assertEquals("Removed 2 Asada.", station.now.notice?.message)
        station.tap("Chicken")

        station.undoRemove(station.now.notice!!.removed!!)

        assertEquals(listOf("Asada" to 2, "Chicken" to 1), station.now.draft.active.lines.map { it.protein to it.quantity })
        assertNull(station.now.notice)
    }

    @Test
    fun clearingTheDraftNeedsNoStationAndLeavesAWaitingReprintAlone() = runTest {
        val station = open()
        station.setCustomerCopy(true)
        station.tap()
        station.submit()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        station.reprint()
        val waiting = station.now.pending!!
        station.tap("Chicken")
        val before = station.now.draftId
        val asked = fake.calls.size

        station.clearDraft()

        assertTrue(station.now.draft.isBlank)
        assertNotEquals(before, station.now.draftId)
        assertEquals(asked, fake.calls.size)
        assertEquals(waiting, station.now.pending)
        assertEquals(waiting, onDisk().pending)
        assertTrue(station.now.customerCopy)
        assertTrue(onDisk().draft.isBlank)
    }

    @Test
    fun aSavedOrderCannotBeClearedAway() = runTest {
        val station = open()
        fake.status = AttemptStatus.FAILED
        station.tap()
        station.submit()

        station.clearDraft()

        assertEquals(1L, station.now.lockedTicket?.number)
        assertEquals(1, station.now.draft.tacoCount)
    }

    @Test
    fun sidesWithoutTacosStopThePrintAndKeepTheOrder() = runTest {
        val station = open()
        station.tap()
        station.edit { it.addPlate().toggleSide(1, "Grilled peppers") }

        station.submit()

        assertEquals(0, fake.count("submit"))
        assertTrue(station.now.notice!!.message.startsWith("Plate 2 has sides but no tacos."))
        assertEquals(2, station.now.draft.plates.size)
        assertTrue(station.now.canEdit)
    }

    @Test
    fun aPrinterCheckShowsInTheStatusAndAnnouncesNothing() = runTest {
        val station = open()

        station.checkPrinter()
        assertTrue(station.now.checking)

        advanceTimeBy(1_000)
        assertFalse(station.now.checking)
        assertNull(station.now.notice)
    }

    @Test
    fun theRequestIsOnDiskBeforeItLeaves() = runTest {
        val station = open()
        station.tap()
        var recorded: PendingPrint? = null
        var sent = ""
        fake.onPrintRequest = { attemptId ->
            recorded = onDisk().pending
            sent = attemptId
        }

        station.submit()

        assertEquals(sent, recorded?.attemptId)
    }

    @Test
    fun nothingIsSentWhenTheRequestCannotBeSaved() = runTest {
        val files = FailingFiles(folder.root)
        val station = open(files)
        station.tap()
        files.failing = true

        station.submit()

        assertEquals(0, fake.count("submit"))
        assertEquals(1, station.now.draft.tacoCount)
        assertNull(station.now.pending)
        assertNotNull(station.now.storageProblem)
    }

    @Test
    fun anUnreachableStationLeavesTheOrderOnScreenAndEditable() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.BEFORE_SENDING

        station.submit()

        assertEquals(1, station.now.draft.tacoCount)
        assertNull(station.now.pending)
        assertTrue(station.now.canEdit)
        assertTrue(station.now.notice!!.message.contains("Nothing was sent"))
    }

    @Test
    fun aLostAnswerIsAskedAboutAndNeverSentAgain() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST

        station.submit()

        assertEquals(1, fake.count("submit"))
        assertEquals(1, fake.count("resolve"))
        assertTrue(station.now.draft.isBlank)
        assertEquals("Sent #0001 to the printer.", station.now.notice?.message)
    }

    @Test
    fun whileTheStationStaysAwayTheOrderIsLocked() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true

        station.submit()

        assertTrue(station.now.awaiting)
        assertFalse(station.now.canEdit)
        station.tap()
        station.submit()
        station.newOrder(checkedOutput = true)
        assertEquals(1, station.now.draft.tacoCount)
        assertEquals(1, fake.count("submit"))
        assertEquals(PrinterLink.UNREACHABLE, station.now.printer.link)

        fake.away = false
        station.refresh()

        assertNull(station.now.pending)
        assertTrue(station.now.draft.isBlank)
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun aRequestThatNeverArrivedUnlocksTheOrder() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.NEVER_ARRIVES

        station.submit()

        assertNull(station.now.pending)
        assertEquals(1, station.now.draft.tacoCount)
        assertTrue(station.now.canEdit)
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun anUnansweredOrderSurvivesARestartAndIsOnlyAskedAbout() = runTest {
        val before = open()
        before.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        before.submit()

        // Power lost; the tablet starts again with the station still away.
        val after = open()
        assertTrue(after.now.awaiting)
        assertEquals(1, after.now.draft.tacoCount)

        fake.away = false
        after.refresh()

        assertNull(after.now.pending)
        assertTrue(after.now.draft.isBlank)
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun theDraftAndMenuSurviveARestartWhileTheStationIsAway() = runTest {
        open().tap("Chorizo")
        fake.away = true

        val after = open()

        assertEquals("Chorizo", after.now.draft.plates.single().lines.single().protein)
        assertEquals(SEED_MENU, after.now.menu)
        assertTrue(after.now.canEdit)
        assertEquals(PrinterLink.UNREACHABLE, after.now.printer.link)
    }

    @Test
    fun aJobStillOnThePrinterIsAskedAboutAgain() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.stillPrinting = true

        station.submit()
        assertTrue(station.now.awaiting)

        fake.stillPrinting = false
        advanceTimeBy(2_500)

        assertNull(station.now.pending)
        assertTrue(station.now.draft.isBlank)
    }

    @Test
    fun anUnknownOutcomeNeedsTheCheckBeforeAReprint() = runTest {
        val station = open()
        station.tap()
        fake.status = AttemptStatus.UNKNOWN

        station.submit()

        assertNotNull(station.now.unresolved)
        assertEquals("ticket-1", station.now.lockedTicket?.id)
        station.reprint(checkedOutput = false)
        assertEquals(0, fake.count("reprint"))

        fake.status = AttemptStatus.ACCEPTED
        station.reprint(checkedOutput = true)

        assertEquals(1, fake.count("reprint"))
        assertNull(station.now.unresolved)
        assertNull(station.now.lockedTicket)
        assertTrue(station.now.draft.isBlank)
    }

    @Test
    fun aFailedPrintKeepsTheDraftLockedUntilNewOrder() = runTest {
        val station = open()
        station.tap()
        fake.status = AttemptStatus.FAILED

        station.submit()

        assertEquals("ticket-1", station.now.lockedTicket?.id)
        assertEquals("#0001 was not printed. Printer says FAILED.", station.now.notice?.message)
        station.resetTally()
        station.resetNumbers()
        assertEquals(0, fake.count("resetTally") + fake.count("resetNumbers"))

        fake.away = true
        station.newOrder()

        assertNull(station.now.lockedTicket)
        assertTrue(station.now.draft.isBlank)
    }

    @Test
    fun aSecondTapWhileSendingDoesNothing() = runTest {
        val station = open()
        station.tap()
        val gate = CompletableDeferred<Unit>()
        fake.onPrintRequest = { gate.await() }

        station.submit()
        station.submit()
        station.reprint()
        assertTrue(station.now.busy)
        gate.complete(Unit)

        assertEquals(1, fake.count("submit"))
        assertEquals(0, fake.count("reprint"))
        assertFalse(station.now.busy)
    }

    /** Prints two Asada, with Chicken tapped for the next order before the answer arrives. */
    private fun printThenStartTheNext(station: Station) {
        repeat(2) { station.tap() }
        fake.onPrintRequest = { station.tap("Chicken") }
        station.submit()
        fake.onPrintRequest = {}
    }

    private val Station.proteins: List<String>
        get() = now.draft.plates.flatMap { it.lines }.map { "${it.quantity} ${it.protein}" }

    @Test
    fun tapsDuringAPrintStartTheNextOrder() = runTest {
        val station = open()
        var saved: DeviceDraft? = null
        repeat(2) { station.tap() }
        val first = station.now.draftId
        fake.onPrintRequest = {
            assertTrue(station.now.draft.isBlank)
            repeat(12) { station.tap("Chicken") }
            station.setCustomerCopy(true)
            station.submit()
            delay(1)
            saved = onDisk()
        }
        station.submit()
        advanceTimeBy(10)

        assertEquals(1, fake.count("submit"))
        assertEquals(listOf("12 Chicken"), station.proteins)
        assertNotEquals(first, station.now.draftId)
        assertTrue(station.now.canEdit)
        assertEquals(2, station.now.lastTicket?.tacoCount)
        assertEquals(listOf(false), fake.customerCopies)
        // On disk it was still the first order's request, with the next one behind it.
        assertEquals(first, saved!!.draftId)
        assertEquals(2, saved!!.draft.tacoCount)
        assertEquals(12, saved!!.next?.draft?.tacoCount)
        assertEquals(12, onDisk().draft.tacoCount)
        assertNull(onDisk().next)

        fake.onPrintRequest = {}
        station.submit()
        assertEquals(2, fake.count("submit"))
        assertEquals(12, station.now.lastTicket?.tacoCount)
    }

    @Test
    fun anOrderThatWasNotSentReturnsAndTheNextOneWaits() = runTest {
        val station = open()
        fake.cut = FakeStation.Cut.BEFORE_SENDING
        printThenStartTheNext(station)

        assertEquals(listOf("2 Asada"), station.proteins)
        assertTrue(station.now.returned)
        // A tap meant for the next order doesn't change this one.
        station.tap("Chicken")
        assertEquals(listOf("2 Asada"), station.proteins)

        station.submit()
        assertEquals(2, station.now.lastTicket?.tacoCount)
        assertEquals(listOf("1 Chicken"), station.proteins)
        assertNull(station.now.next)
        assertTrue(station.now.canEdit)
    }

    @Test
    fun aReturnedOrderCanBeChangedOrCleared() = runTest {
        val station = open()
        fake.cut = FakeStation.Cut.BEFORE_SENDING
        printThenStartTheNext(station)

        station.resumeOrder()
        station.tap()
        assertEquals(listOf("3 Asada"), station.proteins)
        station.clearDraft()
        assertEquals(listOf("1 Chicken"), station.proteins)
    }

    @Test
    fun anOrderThatReturnsAloneCanBeChangedRightAway() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.BEFORE_SENDING
        station.submit()
        assertFalse(station.now.returned)
        assertTrue(station.now.canEdit)
        assertNull(station.now.next)
    }

    @Test
    fun aFailedOrUnknownPrintKeepsTheNextOrder() = runTest {
        for (status in listOf(AttemptStatus.FAILED, AttemptStatus.UNKNOWN)) {
            val station = open()
            fake.status = status
            printThenStartTheNext(station)
            assertEquals(2, station.now.lockedTicket?.tacoCount)
            assertEquals(listOf("2 Asada"), station.proteins)
            assertFalse(station.now.canEdit)

            fake.status = AttemptStatus.ACCEPTED
            station.reprint(checkedOutput = true)
            assertNull(station.now.lockedTicket)
            assertEquals(listOf("1 Chicken"), station.proteins)
            station.clearDraft()
        }
    }

    @Test
    fun aLostAnswerAndARestartKeepTheNextOrder() = runTest {
        val station = open()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        printThenStartTheNext(station)
        assertTrue(station.now.awaiting)
        assertEquals(listOf("2 Asada"), station.proteins)

        fake.away = false
        val after = open()
        assertEquals(1, fake.count("submit"))
        assertNull(after.now.pending)
        assertEquals(listOf("1 Chicken"), after.proteins)
        assertTrue(after.now.canEdit)
    }

    @Test
    fun aRequestThatCannotBeSavedKeepsTheOrderOnScreen() = runTest {
        val files = FailingFiles(folder.root)
        val station = open(files)
        repeat(2) { station.tap() }
        val id = station.now.draftId
        files.failing = true
        station.submit()
        assertEquals(0, fake.count("submit"))
        assertEquals(id, station.now.draftId)
        assertEquals(listOf("2 Asada"), station.proteins)
        assertNull(station.now.sent)
    }

    private fun Station.toppings(line: Int, only: Int? = null, vararg without: Topping) =
        changeToppings(0, wholePlate = false) { it.setLineToppings(0, line, without.toList(), only) }

    private val Station.lines: Set<Triple<String, Int, List<Topping>>>
        get() = now.draft.plates[0].lines.map { Triple(it.protein, it.quantity, it.without) }.toSet()

    @Test
    fun toppingsThatMergeTacosCanBeUndone() = runTest {
        val station = open()
        repeat(3) { station.tap() }
        station.toppings(0, 1, Topping.ONION)
        val before = station.lines
        assertNull(station.now.notice?.toppings)

        station.toppings(station.now.draft.plates[0].lines.indexOfFirst { it.without.isNotEmpty() })
        assertEquals(1, station.lines.size)
        station.tap()
        station.tap("Chicken")
        station.undoToppings(station.now.notice!!.toppings!!)

        assertEquals(
            setOf(Triple("Asada", 3, emptyList()), Triple("Asada", 1, listOf(Topping.ONION)), Triple("Chicken", 1, emptyList<Topping>())),
            station.lines,
        )
        assertEquals(2, before.size)
        assertNull(station.now.notice)
    }

    @Test
    fun plateToppingsTappedTwiceAreUndoneTogether() = runTest {
        val station = open()
        repeat(3) { station.tap() }
        station.toppings(0, 1, Topping.ONION)
        val before = station.lines
        repeat(2) { station.changeToppings(0, wholePlate = true) { it.togglePlateTopping(0, Topping.ONION) } }
        assertEquals(setOf(Triple("Asada", 3, emptyList<Topping>())), station.lines)

        station.undoToppings(station.now.notice!!.toppings!!)
        assertEquals(before, station.lines)
    }

    @Test
    fun anUndoThatNoLongerFitsIsWithdrawn() = runTest {
        val station = open()
        repeat(3) { station.tap() }
        station.toppings(0, 1, Topping.ONION)
        station.changeToppings(0, wholePlate = true) { it.setPlateToppings(0, listOf(Topping.ONION)) }
        assertNotNull(station.now.notice?.toppings)
        station.edit { it.changeQuantity(0, 0, -1) }
        station.edit { it.changeQuantity(0, 0, -1) }
        assertNull(station.now.notice?.toppings)
    }

    @Test
    fun workingOnAPlateSelectsIt() = runTest {
        val station = open()
        repeat(2) { station.tap() }
        station.edit { it.addPlate() }
        station.changeToppings(0, wholePlate = true) { it.togglePlateTopping(0, Topping.ONION) }
        assertEquals(0, station.now.draft.activePlate)
        station.edit { it.selectPlate(1) }
        station.removeLine(0, 0)
        assertEquals(0, station.now.draft.activePlate)
    }

    @Test
    fun beingSignedOutKeepsTheDraft() = runTest {
        val station = open()
        station.tap()
        fake.signedOut = true

        station.refresh()

        assertFalse(station.now.paired)
        assertFalse(pairing.signedIn)
        assertEquals(1, station.now.draft.tacoCount)
        assertNotNull(station.now.signInProblem)

        station.signIn("https://station:8443", "AAAA-AAAA", "ABCDE-FGHJK", "Tablet")

        assertTrue(station.now.paired)
        assertEquals(1, station.now.draft.tacoCount)
    }

    @Test
    fun anOrderSentToAnotherStationIsNotReportedAsUnprinted() = runTest {
        val before = open()
        before.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        before.submit()

        fake.away = false
        pairing.key = "key-two"
        val resolves = fake.count("resolve")
        val after = open()

        // The new station is never asked about a request it was never sent.
        assertEquals(resolves, fake.count("resolve"))
        assertNull(after.now.pending)
        assertEquals(1, after.now.draft.tacoCount)
        assertTrue(after.now.notice!!.message.contains("different station"))
    }

    @Test
    fun aStationThatMovedIsFoundAndSettlesTheLastPrint() = runTest {
        val station = open()
        station.tap()
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        station.submit()
        assertNotNull(station.now.pending)

        station.changeAddress("station.example.com:8443")

        assertEquals("station.example.com:8443", station.now.address)
        assertTrue(station.now.paired)
        assertFalse(station.now.busy || station.now.moving)
        // Asked about, not sent again.
        assertNull(station.now.pending)
        assertEquals(1, fake.count("submit"))
        assertEquals(1L, station.now.lastTicket?.number)
        assertEquals("station.example.com:8443", open().now.address)
    }

    @Test
    fun anAddressWithoutTheStationChangesNothing() = runTest {
        val station = open()
        station.tap()
        pairing.nowhere += "elsewhere:8443"

        station.changeAddress("elsewhere:8443")

        assertEquals("station:8443", station.now.address)
        assertTrue(station.now.paired)
        assertFalse(station.now.busy || station.now.moving)
        assertEquals("Can't reach the station at that address. The address wasn't changed.", station.now.notice?.message)
        station.submit()
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun theAddressWaitsForAPrintToFinish() = runTest {
        val arrived = CompletableDeferred<Unit>()
        fake.onPrintRequest = { arrived.await() }
        val station = open()
        station.tap()
        station.submit()

        station.changeAddress("station.example.com:8443")
        assertEquals("station:8443", station.now.address)
        arrived.complete(Unit)

        assertEquals("station.example.com:8443", station.now.address)
        assertEquals(1, fake.count("submit"))
        assertNull(station.now.pending)
    }

    @Test
    fun theLiveStreamFollowsTheStationToItsNewAddress() = runTest(UnconfinedTestDispatcher()) {
        fake.showQueue(true)
        val station = watching()
        val before = fake.count("live")

        station.changeAddress("station.example.com:8443")

        assertEquals(before + 1, fake.count("live"))
        assertTrue(station.now.queueLive)
    }

    @Test
    fun theAddressIsRememberedForTheNextSignIn() = runTest {
        pairing.signedIn = false
        pairing.address = "station.example.com:8443"
        val station = open()
        assertFalse(station.now.paired)
        assertEquals("station.example.com:8443", station.now.address)
    }

    @Test
    fun aDamagedDraftIsSetAsideAndReported() = runTest {
        File(folder.root, "draft.json").writeText("{not json")

        val station = open()

        assertTrue(station.now.draft.isBlank)
        assertTrue(station.now.notice!!.message.contains("set aside"))
        assertTrue(File(folder.root, "draft.json.bad").exists())
    }

    @Test
    fun menuEditsComeBackFromTheStation() = runTest {
        val station = open()

        station.addChoice(ChoiceCategory.PROTEIN, "Lengua")

        assertTrue(station.now.menu.proteins.any { it.name == "Lengua" })
        fake.away = true
        station.removeChoice("asada")
        assertTrue(station.now.menu.proteins.any { it.name == "Asada" })
        assertTrue(station.now.notice!!.message.contains("Nothing changed"))
    }

    private val joinCode = "AAAA-BBBB-CCCCC-DDDDD"

    private fun Station.join(code: String = joinCode) = signIn("tablet:8443", "", code, "Tablet")

    @Test
    fun anotherTabletsCodeHoldsTheCheckAndTheCode() = runTest {
        val station = open()

        station.signIn("tablet:8443", "", "aaaa-bbbb cccc-ddddd", "Tablet")
        assertEquals(emptyList<Any>(), pairing.codes)
        assertTrue(station.now.signInProblem!!.contains("isn't a whole code"))

        station.join("aaaa-bbbb-ccccc ddddd")
        assertEquals(listOf("AAAABBBB" to "CCCCCDDDDD"), pairing.codes)
        assertNull(station.now.signInProblem)
    }

    @Test
    fun aTabletByItselfPrintsOnItsOwnStation() = runTest {
        pairing.own = true
        val station = open()
        assertTrue(station.now.own && station.now.paired)
        // Its loopback address means nothing to anyone.
        assertEquals("station:8443", station.now.address)
        station.order()
        assertEquals(1, pairing.ownStation.count("submit"))
        assertEquals(0, fake.count("submit"))

        station.signOut()
        assertTrue(station.now.paired)
    }

    @Test
    fun joiningAnotherStationTakesTheDraftAlong() = runTest {
        pairing.own = true
        val station = open()
        station.order()
        station.tap("Chorizo")
        station.showJoining(true)
        assertTrue(station.now.joining)

        station.join()

        assertFalse(station.now.own || station.now.joining)
        assertEquals(1, station.now.draft.tacoCount)
        assertNull(station.now.lastTicket)
        station.submit()
        assertEquals(1, fake.count("submit"))
        assertEquals(1, pairing.ownStation.count("submit"))
    }

    @Test
    fun anOpenPrintKeepsATabletAtItsOwnStation() = runTest {
        pairing.own = true
        val station = open()
        station.tap()
        pairing.ownStation.status = AttemptStatus.FAILED
        station.submit()
        assertNotNull(station.now.lockedTicket)

        station.showJoining(true)
        assertFalse(station.now.joining)
        station.join()

        assertTrue(station.now.own)
        assertEquals(emptyList<Any>(), pairing.codes)
    }

    @Test
    fun anOpenPrintKeepsATabletSignedInWhileTheStationAnswers() = runTest {
        val station = open()
        station.tap()
        fake.status = AttemptStatus.UNKNOWN
        station.submit()
        station.signOut()
        assertTrue(station.now.paired)

        // A station that is gone can't settle anything, and doesn't hold on to the tablet.
        fake.away = true
        station.refresh()
        station.signOut()
        assertFalse(station.now.paired)
    }

    @Test
    fun beingSignedOutDoesNotMakeATabletItsOwnStation() = runTest {
        val station = open()
        station.tap()
        fake.signedOut = true
        station.refresh()

        assertFalse(station.now.paired || station.now.own || pairing.own)

        station.useOwn()
        assertTrue(station.now.paired && station.now.own)
        assertEquals(1, station.now.draft.tacoCount)
        assertEquals(0, pairing.ownStation.count("submit"))
    }

    @Test
    fun aSavedOrderOfAStationThatIsGoneBecomesANewOneHere() = runTest {
        var station = open()
        station.tap()
        fake.status = AttemptStatus.FAILED
        station.submit()
        val saved = station.now.lockedTicket!!.id
        fake.away = true
        station.refresh()
        station.signOut()

        // Also when the app was closed in between.
        station = open()
        station.useOwn()

        assertNull(station.now.lockedTicket)
        assertNotEquals(saved, station.now.draftId)
        assertEquals(1, station.now.draft.tacoCount)
        assertTrue(station.now.notice!!.message.contains("different station"))
        assertEquals(0, pairing.ownStation.count("submit"))
    }

    @Test
    fun aSavedOrderStaysSavedAtTheSameStation() = runTest {
        val station = open()
        station.tap()
        fake.status = AttemptStatus.FAILED
        station.submit()
        val saved = station.now.lockedTicket!!.id
        fake.signedOut = true
        station.refresh()

        station.signIn("station:8443", "AAAA-AAAA", "ABCDE-FGHJK", "Tablet")

        assertEquals(saved, station.now.lockedTicket?.id)
    }

    @Test
    fun anOwnStationThatCantStartSaysSo() = runTest {
        pairing.own = true
        pairing.ownProblem = "disk full"
        val station = open()
        assertFalse(station.now.loading || station.now.paired)
        assertTrue(station.now.signInProblem!!.contains("disk full"))

        pairing.ownProblem = null
        station.useOwn()
        assertTrue(station.now.own)
        assertNull(station.now.signInProblem)
    }

    @Test
    fun aHostThatMovedIsFollowed() = runTest(UnconfinedTestDispatcher()) {
        pairing.key = "0123456789abcdef-and-more"
        val station = open()
        backgroundScope.launch { station.seek() }
        nearby.sharing.value = listOf(NearbyStation("Counter", "tablet:2", "0123456789abcdef"))
        // Not while it answers where it is.
        assertEquals("station:8443", station.now.address)

        pairing.nowhere += "tablet:1"
        nearby.sharing.value = listOf(
            NearbyStation("Counter", "tablet:0", "someone-else"),
            NearbyStation("Counter", "tablet:1", "0123456789abcdef"),
        )
        fake.away = true
        station.refresh()
        assertEquals("station:8443", station.now.address)
        assertNull(station.now.notice)

        nearby.sharing.value = listOf(NearbyStation("Counter", "tablet:2", "0123456789abcdef"))
        assertEquals("tablet:2", station.now.address)
        assertEquals(PrinterLink.READY, station.now.printer.link)
    }
}
