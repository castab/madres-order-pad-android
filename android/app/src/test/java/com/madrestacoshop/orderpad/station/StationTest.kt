package com.madrestacoshop.orderpad.station

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.addTaco
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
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

        station.signIn("https://station:8443", "check", "code", "Tablet")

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
}
