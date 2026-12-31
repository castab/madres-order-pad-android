package com.madrestacoshop.orderpad

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.lifecycleScope
import androidx.test.espresso.Espresso
import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.domain.togglePlateTopping
import com.madrestacoshop.orderpad.domain.toggleSide
import com.madrestacoshop.orderpad.host.FakeNearby
import com.madrestacoshop.orderpad.host.NearbyStation
import com.madrestacoshop.orderpad.station.AttemptStatus
import com.madrestacoshop.orderpad.station.FakePairing
import com.madrestacoshop.orderpad.station.FakeStation
import com.madrestacoshop.orderpad.station.HardwareStatus
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.PrinterLink
import com.madrestacoshop.orderpad.station.PrinterState
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.ui.OrderScreen
import com.madrestacoshop.orderpad.ui.OrderViewModel
import com.madrestacoshop.orderpad.ui.PRIVACY_POLICY_ASSET
import com.madrestacoshop.orderpad.ui.parsePolicy
import com.madrestacoshop.orderpad.ui.theme.OrderPadTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeStation()
    private val pairing = FakePairing(fake)
    private val nearby = FakeNearby()
    private lateinit var station: Station

    /** The clock double taps are measured with; it moves only when a test moves it. */
    private var elapsed = 0L

    /** Added to the time of day, to make orders wait. */
    private var later = 0L

    @Before
    fun show() {
        station = stationOver(fake, pairing, nearby)
        compose.runOnUiThread {
            station.start()
            // As the activity does while it is on screen.
            compose.activity.lifecycleScope.launch { station.listen() }
        }
        val viewModel = OrderViewModel(station, now = { System.currentTimeMillis() + later }) { elapsed }
        compose.setContent { OrderPadTheme { OrderScreen(viewModel) } }
        // The first read of the station has arrived.
        waitFor { !station.state.value.loading && station.state.value.menu.proteins.isNotEmpty() }
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(10_000) { condition() }
        compose.waitForIdle()
    }

    private fun protein(name: String) = compose.onNodeWithTag("protein-$name").performScrollTo().performClick()

    private fun send(protein: String) {
        val sent = fake.count("submit")
        protein(protein)
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == sent + 1 && !station.state.value.busy }
    }

    private fun flipTo(view: String) {
        compose.onNodeWithContentDescription(view, substring = true).performClick()
        compose.waitForIdle()
    }

    private fun openNumbers() = station.state.value.queue?.open.orEmpty().map { it.ticket.number }

    private fun tapDone(reference: String) {
        compose.onNodeWithContentDescription("Order #$reference done").performClick()
        compose.waitForIdle()
    }

    /** The policy as this build packaged it. */
    private fun packagedPolicy() = parsePolicy(
        compose.activity.assets.open(PRIVACY_POLICY_ASSET).bufferedReader().use { it.readText() },
    )

    private fun readPolicyToTheEnd() {
        compose.onNodeWithText("Privacy policy").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Close privacy policy").assertIsDisplayed()
        compose.onNodeWithText(packagedPolicy().first { it.tag == "h1" }.text).assertIsDisplayed()
        val last = packagedPolicy().last().text
        compose.onNodeWithTag("privacy-policy").performScrollToNode(hasText(last))
        compose.onNodeWithText(last).assertIsDisplayed()
    }

    @Test
    fun thePrivacyPolicyOpensOverOrderToolsAndLeavesTheOrderAsItWas() {
        protein("Asada")
        compose.onNodeWithTag("customer-name").performTextInput("maria")
        compose.runOnUiThread { station.setCustomerCopy(true) }
        compose.onNodeWithContentDescription("Order tools").performClick()
        compose.onNodeWithText("Show ticket preview").performScrollTo().performClick()
        compose.waitForIdle()
        val draft = station.state.value.draft
        val asked = fake.calls.toList()

        readPolicyToTheEnd()
        Espresso.pressBack()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Close privacy policy").assertDoesNotExist()
        // Order tools is where it was left, down at the policy's button.
        compose.onNodeWithText("Privacy policy").assertIsDisplayed()
        compose.onNodeWithText("Hide ticket preview").assertExists()
        assertEquals(draft, station.state.value.draft)
        assertEquals(true, station.state.value.customerCopy)
        assertEquals(asked, fake.calls.toList())

        readPolicyToTheEnd()
        compose.onNodeWithContentDescription("Close privacy policy").performClick()
        compose.onNodeWithContentDescription("Close order tools").performClick()
        compose.onNodeWithText("Print order · 1 taco").assertIsDisplayed()
    }

    @Test
    fun thePrivacyPolicyNeedsNoStationAndLeavesAnUnansweredPrintAlone() {
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        protein("Asada")
        compose.onNodeWithTag("print-order").performClick()
        waitFor { station.state.value.pending != null && !station.state.value.busy }
        val pending = station.state.value.pending

        compose.onNodeWithContentDescription("Order tools").performClick()
        readPolicyToTheEnd()
        Espresso.pressBack()
        compose.waitForIdle()

        assertEquals(pending, station.state.value.pending)
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun theQueueIsSwitchedOnInOrderToolsAndLeavesTheOrderAlone() {
        compose.onNodeWithText("New order").assertIsDisplayed()
        protein("Asada")
        compose.onNodeWithTag("customer-name").performTextInput("maria")
        compose.onNodeWithContentDescription("Order tools").performClick()
        compose.onNodeWithTag("queue-switch").performScrollTo().performClick()
        waitFor { station.state.value.queue?.enabled == true }
        compose.onNodeWithContentDescription("Close order tools").performClick()

        flipTo("Queue, 0 orders")
        compose.onNodeWithText("Nothing to make").assertIsDisplayed()
        compose.onNodeWithTag("print-order").assertDoesNotExist()
        compose.onNodeWithContentDescription("Order").performClick()
        compose.onNodeWithText("Print order · 1 taco").assertIsDisplayed()
        assertEquals("Maria", station.state.value.draft.name)

        // Switched off on another tablet while this one looks at the queue.
        flipTo("Queue, 0 orders")
        compose.runOnUiThread { fake.showQueue(false) }
        waitFor { station.state.value.queue?.enabled == false }
        compose.onNodeWithText("New order").assertIsDisplayed()
        compose.onNodeWithTag("print-order").assertIsDisplayed()
        // Switched on again, it stays with the order.
        compose.runOnUiThread { fake.showQueue(true) }
        waitFor { station.state.value.queue?.enabled == true }
        compose.onNodeWithTag("print-order").assertIsDisplayed()
    }

    @Test
    fun doneTakesOneOrderHoweverFastItIsTapped() {
        compose.runOnUiThread { fake.showQueue(true) }
        listOf("Asada", "Chicken", "Asada").forEach(::send)
        flipTo("Queue, 3 orders")
        compose.onNodeWithText("3 orders · 3 tacos to make").assertIsDisplayed()

        elapsed = 10_000
        tapDone("0001")
        // The next order is under the finger now.
        elapsed += 200
        tapDone("0002")
        assertEquals(listOf(2L, 3L), openNumbers())
        compose.onNodeWithText("#0001 is done.").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        waitFor { openNumbers() == listOf(1L, 2L, 3L) }
        // Back at the top, and in sight.
        compose.onNodeWithTag("queue-0001").assertIsDisplayed()

        elapsed += 1_000
        tapDone("0002")
        waitFor { openNumbers() == listOf(1L, 3L) }
        compose.onNodeWithContentDescription("Undo done for #0002").assertIsDisplayed().performClick()
        waitFor { openNumbers() == listOf(1L, 2L, 3L) }
    }

    @Test
    fun theNewestDoneIsAlwaysInSightAlongTheBottom() {
        compose.runOnUiThread { fake.showQueue(true) }
        repeat(9) { send("Asada") }
        compose.runOnUiThread { station.markDone(station.state.value.queue!!.open.take(8)) }
        flipTo("Queue, 1 order")
        compose.onNodeWithTag("recently-done").performScrollToNode(hasContentDescription("Undo done for #0001"))
        compose.onNodeWithContentDescription("Undo done for #0001").assertIsDisplayed()

        tapDone("0009")
        compose.onNodeWithText("Nothing to make").assertIsDisplayed()
        compose.onNodeWithContentDescription("Undo done for #0009").assertIsDisplayed()
        // The orders still to make never push the row off the screen.
        compose.onNodeWithText("RECENTLY DONE").assertIsDisplayed()
    }

    @Test
    fun markingAllDoneLeavesAnOrderThatArrivedMeanwhile() {
        compose.runOnUiThread { fake.showQueue(true) }
        listOf("Asada", "Chicken").forEach(::send)
        flipTo("Queue, 2 orders")
        compose.onNodeWithText("Mark all done").performClick()
        compose.onNodeWithText("Mark 2 orders done?").assertIsDisplayed()
        compose.runOnUiThread { station.edit { it.addTaco("Chorizo") } }
        compose.runOnUiThread { station.submit() }
        waitFor { openNumbers().size == 3 }
        compose.onNode(hasText("Mark all done") and hasAnyAncestor(isDialog())).performClick()
        waitFor { openNumbers() == listOf(3L) }
        compose.onNodeWithText("2 orders are done.").assertIsDisplayed()
    }

    @Test
    fun aCardShowsTheWaitTheExceptionsAndAFailedPrint() {
        compose.runOnUiThread {
            fake.showQueue(true)
            station.edit { it.addTaco("Asada").togglePlateTopping(0, Topping.ONION).toggleSide(0, "Grilled onions") }
        }
        later = 6 * 60_000L
        fake.status = AttemptStatus.FAILED
        compose.onNodeWithTag("print-order").performClick()
        waitFor { station.state.value.lockedTicket != null && !station.state.value.busy }

        flipTo("Queue, 1 order")
        val card = hasAnyAncestor(hasTestTag("queue-0001"))
        listOf("6 min", "1 Asada", "No onion", "Sides: Grilled onions", "Not printed").forEach {
            compose.onNode(hasText(it) and card).assertIsDisplayed()
        }
        // The order waits on the other side, and the tab says so.
        compose.onNodeWithContentDescription("Order, needs attention").performClick()
        compose.onNodeWithText("Reprint saved order").assertExists()
    }

    @Test
    fun aLostStationKeepsTheListButNothingCanBeDone() {
        compose.runOnUiThread { fake.showQueue(true) }
        send("Asada")
        flipTo("Queue, 1 order")
        compose.runOnUiThread {
            fake.away = true
            fake.cutQueue()
        }
        waitFor { !station.state.value.queueLive }
        compose.onNodeWithText("Reconnecting", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Order #0001 done").assertIsNotEnabled()
        compose.onNodeWithText("Mark all done").assertIsNotEnabled()

        fake.away = false
        waitFor { station.state.value.queueLive }
        compose.onNodeWithContentDescription("Order #0001 done").assertIsEnabled()
    }

    private fun tapText(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun tapDescription(text: String) =
        compose.onNodeWithContentDescription(text).performScrollTo().performClick()

    @Test
    fun theWorkedExampleThroughTheScreen() {
        repeat(3) { protein("Asada") }
        tapDescription("Toppings for Asada")
        tapText("Just 1")
        tapText("Onion")
        tapText("Grilled onions")
        tapText("+ New plate")
        repeat(2) { protein("Chicken") }
        // Plate one reads "Plate: Mixed", so this is plate two's button.
        compose.onNodeWithText("Plate toppings", substring = true).performScrollTo().performClick()
        tapText("Plain")
        compose.onNodeWithTag("customer-name").performTextInput("josé")
        compose.onNodeWithText("Customer copy").performClick()
        compose.onNodeWithText("Print order · 5 tacos").assertIsDisplayed()

        val draft = station.state.value.draft
        assertEquals("José", draft.name)
        assertEquals(listOf("Grilled onions"), draft.plates[0].sides)
        assertEquals(listOf(Topping.ONION), draft.plates[0].lines.single { it.without.isNotEmpty() }.without)
        assertEquals(Topping.entries, draft.plates[1].lines.single().without)

        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == 1 && !station.state.value.busy }

        compose.onNodeWithText("Sent #0001 to the printer.").assertIsDisplayed()
        assertTrue(station.state.value.draft.isBlank)
        assertEquals(5, station.state.value.today.tacos)
    }

    @Test
    fun anUnknownOutcomeNeedsTheCheckboxBeforeAnything() {
        fake.status = AttemptStatus.UNKNOWN
        protein("Asada")
        compose.onNodeWithTag("print-order").performClick()
        waitFor { station.state.value.unresolved != null && !station.state.value.busy }

        compose.onNodeWithText("Outcome unknown · check the printer before continuing").assertIsDisplayed()
        compose.onNodeWithText("Reprint #0001").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Reprint order #0001").assertIsNotEnabled()
        compose.onNodeWithTag("print-order").assertIsNotEnabled()

        fake.status = AttemptStatus.ACCEPTED
        tapText("I checked the output and am ready to continue.")
        compose.onNodeWithText("Reprint #0001").performScrollTo().assertIsEnabled().performClick()
        waitFor { fake.count("reprint") == 1 && !station.state.value.busy }
        assertTrue(station.state.value.draft.isBlank)
    }

    @Test
    fun aLostAnswerKeepsTheOrderOnScreenUntilTheStationIsAskedAgain() {
        protein("Asada")
        fake.cut = FakeStation.Cut.ANSWER_LOST
        fake.awayAfterThis = true
        compose.onNodeWithTag("print-order").performClick()
        waitFor { station.state.value.awaiting && !station.state.value.busy }

        compose.onNodeWithText("Waiting to hear from the station").assertIsDisplayed()
        compose.onNodeWithText("Can't reach the station").assertIsDisplayed()
        compose.onNodeWithTag("print-order").assertIsNotEnabled()

        fake.away = false
        tapText("Ask again")
        waitFor { station.state.value.pending == null && !station.state.value.busy }

        assertTrue(station.state.value.draft.isBlank)
        assertEquals(1, fake.count("submit"))
    }

    @Test
    fun aPrinterProblemMovesNothingThatIsTapped() {
        repeat(2) { protein("Asada") }
        val tapped = listOf("protein-Asada", "protein-Adobada", "order-list", "customer-name", "print-order")
        fun places() = tapped.map { compose.onNodeWithTag(it).fetchSemanticsNode().positionInRoot }
        fun printer(message: String, coverOpen: Boolean = false, paperLow: Boolean = false) {
            fake.livePrinter.value = PrinterState(
                PrinterLink.READY,
                message,
                PrinterKind.SIMULATED,
                HardwareStatus(online = true, coverOpen = coverOpen, paperOut = false, paperNearEnd = paperLow, error = false),
            )
            waitFor { station.state.value.printer.message == message }
        }
        val before = places()

        printer("The printer cover is open.", coverOpen = true)
        compose.onNodeWithText("Printer needs attention").assertIsDisplayed()
        assertEquals(before, places())
        printer("Ready. Paper is low.", paperLow = true)
        compose.onNodeWithText("Receipt paper is low").assertIsDisplayed()
        assertEquals(before, places())
        printer("Ready.")
        compose.onNodeWithText("Receipt paper is low").assertDoesNotExist()
        assertEquals(before, places())
    }

    @Test
    fun rapidTapsEachCountAndTotalsOpenOneAtATime() {
        repeat(7) { protein("Asada") }
        assertEquals(7, station.state.value.draft.tacoCount)
        compose.onNodeWithContentDescription("This order: 7 tacos").performClick()
        compose.onNodeWithText("7 Asada").assertIsDisplayed()
        compose.onNodeWithContentDescription("Today: 0 sent").performClick()
        compose.onNodeWithText("No tacos yet.").assertIsDisplayed()
        compose.onNodeWithText("7 Asada").assertDoesNotExist()
    }

    @Test
    fun aDoubleTapOnTheTrashRemovesOneLineAndUndoBringsItBack() {
        repeat(2) { protein("Asada") }
        protein("Chicken")
        tapDescription("Remove Asada")
        // The chicken has moved up under the finger.
        tapDescription("Remove Chicken")
        assertEquals("Chicken", station.state.value.draft.active.lines.single().protein)

        compose.onNodeWithText("Undo").performClick()
        assertEquals(3, station.state.value.draft.tacoCount)

        elapsed += 1_000
        tapDescription("Remove Chicken")
        assertEquals("Asada", station.state.value.draft.active.lines.single().protein)
    }

    @Test
    fun aDoubleTapOnNewPlateOnlyAddsThePlate() {
        protein("Asada")
        val button = compose.onNodeWithText("+ New plate").performScrollTo().fetchSemanticsNode().boundsInRoot
        val left = Offset(button.left + 12f, button.center.y)
        repeat(2) {
            compose.onRoot().performTouchInput { click(left) }
            compose.waitForIdle()
        }
        val draft = station.state.value.draft
        assertEquals(2, draft.plates.size)
        assertEquals(1, draft.activePlate)
        assertTrue(draft.plates.all { it.sides.isEmpty() })
    }

    @Test
    fun tapsDuringAPrintCountForTheNextOrder() {
        val gate = CompletableDeferred<Unit>()
        fake.onPrintRequest = { gate.await() }
        repeat(2) { protein("Asada") }
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == 1 }
        repeat(12) { protein("Chicken") }
        compose.onNodeWithTag("print-order").assertIsNotEnabled()
        gate.complete(Unit)
        waitFor { !station.state.value.busy }

        assertEquals(2, station.state.value.lastTicket?.tacoCount)
        assertEquals(12, station.state.value.draft.tacoCount)
        compose.onNodeWithText("Print order · 12 tacos").assertIsEnabled()
    }

    @Test
    fun anUnsentOrderReturnsAndTheNextOneIsKept() {
        fake.cut = FakeStation.Cut.BEFORE_SENDING
        val gate = CompletableDeferred<Unit>()
        fake.onPrintRequest = { gate.await() }
        repeat(2) { protein("Asada") }
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == 1 }
        protein("Chicken")
        gate.complete(Unit)
        waitFor { !station.state.value.busy }

        compose.onNodeWithText("This order was not sent").assertIsDisplayed()
        compose.onNodeWithText("Your next order is kept").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == 2 && !station.state.value.busy }
        assertEquals("Chicken", station.state.value.draft.plates.single().lines.single().protein)
    }

    @Test
    fun changingToppingsSelectsThatPlate() {
        repeat(2) { protein("Asada") }
        tapText("+ New plate")
        protein("Chicken")
        tapDescription("Toppings for Asada on plate 1")
        tapText("Onion")
        protein("Asada")
        assertEquals(3, station.state.value.draft.plates[0].tacoCount)
        assertEquals(1, station.state.value.draft.plates[1].tacoCount)
    }

    @Test
    fun aToppingTappedTwiceOrUndoneLeavesTheOtherTacosAlone() {
        repeat(3) { protein("Asada") }
        tapDescription("Toppings for Asada")
        tapText("Just 1")
        tapText("Onion")
        val mixed = station.state.value.draft.plates[0].lines.toSet()
        // Close and reopen the taco without onion, so nothing remembers it was split off.
        tapDescription("Toppings for Asada, no onion")
        tapDescription("Toppings for Asada, no onion")
        tapText("Onion")
        assertEquals(1, station.state.value.draft.plates[0].lines.size)
        tapText("Onion")
        assertEquals(mixed, station.state.value.draft.plates[0].lines.toSet())

        tapDescription("Toppings for Asada, no onion")
        compose.onNodeWithText("Plate: Mixed", substring = true).performScrollTo().performClick()
        repeat(2) { tapText("Onion") }
        assertEquals(1, station.state.value.draft.plates[0].lines.size)
        compose.onNodeWithText("Undo").performClick()
        assertEquals(mixed, station.state.value.draft.plates[0].lines.toSet())
    }

    @Test
    fun theHeaderReprintNamesTheOrderAndAsksFirst() {
        compose.onNodeWithContentDescription("Reprint last order").assertIsNotEnabled()
        protein("Asada")
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == 1 && !station.state.value.busy }
        elapsed += 5_000

        compose.onNodeWithContentDescription("Reprint order #0001").performClick()
        compose.onNodeWithText("Reprint order #0001?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, fake.count("reprint"))

        compose.onNodeWithContentDescription("Reprint order #0001").performClick()
        compose.onNode(hasText("Reprint") and hasAnyAncestor(isDialog())).performClick()
        waitFor { fake.count("reprint") == 1 && !station.state.value.busy }
        compose.onNodeWithText("Sent the reprint of #0001 to the printer.").assertIsDisplayed()
    }

    private fun order(name: String) {
        protein("Asada")
        compose.onNodeWithTag("customer-name").performTextInput(name)
        val before = fake.count("submit")
        compose.onNodeWithTag("print-order").performClick()
        waitFor { fake.count("submit") == before + 1 && !station.state.value.busy }
    }

    @Test
    fun anOlderOrderIsReprintedFromRecentOrders() {
        order("Ana")
        order("Luis")
        elapsed += 5_000
        protein("Chicken")

        compose.onNodeWithContentDescription("Recent orders").performClick()
        waitFor { fake.count("recent") == 1 }
        compose.onNodeWithText("#0001 · Ana", substring = true).assertIsDisplayed()
        compose.onNode(hasContentDescription("Reprint order #0001") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Reprint order #0001?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, fake.count("reprint"))

        fake.status = AttemptStatus.UNKNOWN
        compose.onNode(hasContentDescription("Reprint order #0001") and hasAnyAncestor(isDialog())).performClick()
        // The list's own buttons are named by order, so this is the confirmation's.
        compose.onNode(hasText("Reprint") and !hasContentDescription("Reprint order", substring = true) and hasAnyAncestor(isDialog()))
            .performClick()
        waitFor { fake.count("reprint") == 1 && !station.state.value.busy }

        // The question is about the order that was reprinted, not the last one.
        compose.onNodeWithTag("recent-orders").assertDoesNotExist()
        compose.onNodeWithText("Reprint of order #0001 · Ana").assertIsDisplayed()
        tapText("I checked the output and am ready to continue.")
        tapText("Continue without reprinting")
        waitFor { station.state.value.unresolved == null && !station.state.value.busy }
        assertEquals("Chicken", station.state.value.draft.active.lines.single().protein)
    }

    @Test
    fun theListScrollsToWhatWasJustAdded() {
        repeat(5) { plate ->
            if (plate > 0) tapText("+ New plate")
            protein("Asada")
            protein("Chicken")
        }
        compose.onNodeWithContentDescription("1 Chicken on plate 5").assertIsDisplayed()
        compose.onNodeWithContentDescription("1 Asada on plate 1").assertIsNotDisplayed()

        tapText("Plate 1 · 2")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("1 Asada on plate 1").assertIsDisplayed()
    }

    @Test
    fun clearAsksFirstAndEmptiesTheOrderAndName() {
        compose.onNodeWithText("Clear").assertDoesNotExist()
        protein("Asada")
        tapText("+ New plate")
        protein("Chicken")
        compose.onNodeWithTag("customer-name").performTextInput("Ana")

        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Clear this order?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(2, station.state.value.draft.tacoCount)

        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Clear order").performClick()
        compose.waitForIdle()
        assertTrue(station.state.value.draft.isBlank)
        compose.onNodeWithText("Ana").assertDoesNotExist()
        compose.onNodeWithText("Clear").assertDoesNotExist()
        assertEquals(0, fake.count("submit"))
    }

    @Test
    fun messagesComeUpInTheMiddleOfTheScreen() {
        protein("Asada")
        tapDescription("Remove Asada")
        compose.onNodeWithText("Undo").assertIsDisplayed()
        val toast = compose.onNodeWithTag("toast").fetchSemanticsNode().boundsInRoot
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertEquals(screen.center.x, toast.center.x, 2f)
    }

    private fun inPanel(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun orderToolsOpenOverTheOrderAndSayWhatHappened() {
        protein("Asada")
        compose.onNodeWithContentDescription("Order tools").performClick()
        inPanel("Print test slip").performScrollTo().performClick()
        waitFor { fake.count("testPrint") == 1 && !station.state.value.busy }
        // Shown in the panel, which covers the screen's own message.
        inPanel("Test slip sent to the printer.").assertIsDisplayed()

        inPanel("Reset Today's tally").performScrollTo().performClick()
        compose.onNodeWithText("Reset tally").assertIsDisplayed().performClick()
        waitFor { fake.count("resetTally") == 1 && !station.state.value.busy }

        compose.onNodeWithContentDescription("Close order tools").performClick()
        compose.onNodeWithText("Print test slip").assertDoesNotExist()
        compose.onNodeWithContentDescription("1 Asada").assertIsDisplayed()
    }

    @Test
    fun theStationsAddressCanBeChanged() {
        protein("Asada")
        pairing.nowhere += "192.168.1.99"
        compose.onNodeWithContentDescription("Order tools").performClick()
        inPanel("Change address").performScrollTo().performClick()
        compose.onNodeWithTag("new-station-address").performScrollTo().performTextReplacement("192.168.1.99")
        // The keyboard covers the button.
        compose.onNodeWithTag("new-station-address").performImeAction()
        waitFor { station.state.value.notice != null && !station.state.value.moving }
        inPanel("Can't reach the station at that address. The address wasn't changed.").assertIsDisplayed()

        // What was typed is still there to correct.
        compose.onNodeWithTag("new-station-address").performScrollTo().performTextReplacement("station.example.com")
        inPanel("Use this address").performSemanticsAction(SemanticsActions.OnClick)
        waitFor { station.state.value.address == "station.example.com" && !station.state.value.moving }

        compose.onNodeWithTag("new-station-address").assertDoesNotExist()
        inPanel("station.example.com").performScrollTo().assertIsDisplayed()
        assertEquals(1, station.state.value.draft.tacoCount)
    }

    @Test
    fun signingOutClosesTheToolsForTheNextSignIn() {
        compose.onNodeWithContentDescription("Order tools").performClick()
        inPanel("Sign out of this station").performScrollTo().performClick()
        compose.onNodeWithText("Sign out").performClick()
        waitFor { !station.state.value.paired && !station.state.value.busy }
        compose.onNodeWithText("Join a station").assertIsDisplayed()

        compose.runOnUiThread { station.signIn("station:8443", "AAAA-BBBB", "ABCDE-FGHJK", "Tablet") }
        waitFor { station.state.value.paired && !station.state.value.busy }
        compose.onNodeWithContentDescription("Order tools").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close order tools").assertDoesNotExist()
    }

    @Test
    fun beingSignedOutShowsSignInAndKeepsTheOrder() {
        protein("Asada")
        fake.signedOut = true
        compose.runOnUiThread { station.refresh() }
        waitFor { !station.state.value.paired }

        compose.onNodeWithText("Join a station").assertIsDisplayed()
        compose.onNodeWithText("The order you were building is kept.").assertIsDisplayed()
        compose.onNodeWithTag("sign-in").assertIsNotEnabled()

        compose.onNodeWithTag("station-check").performScrollTo().performTextInput("AAAA-BBBB")
        compose.onNodeWithTag("station-code").performScrollTo().performTextInput("ABCDE-FGHJK")
        compose.onNodeWithTag("sign-in").performScrollTo().assertIsEnabled().performClick()
        waitFor { station.state.value.paired && !station.state.value.busy }

        assertEquals(1, station.state.value.draft.tacoCount)
    }

    @Test
    fun aNearbyTabletIsPickedAndItsCodeTyped() {
        compose.onNodeWithContentDescription("Order tools").performClick()
        inPanel("Sign out of this station").performScrollTo().performClick()
        compose.onNodeWithText("Sign out").performClick()
        waitFor { !station.state.value.paired && !station.state.value.busy }
        compose.onNodeWithText("Looking for stations on this Wi-Fi…").assertExists()

        nearby.joinable.value = listOf(NearbyStation("Counter", "192.0.2.7:8443", "0123456789abcdef"))
        compose.waitForIdle()
        compose.onNodeWithText("Counter (192.0.2.7:8443)").performScrollTo().performClick()
        compose.onNodeWithTag("nearby-join").assertIsNotEnabled()
        // Its list entry may come and go while the code is typed.
        nearby.joinable.value = emptyList()
        compose.onNodeWithTag("nearby-code").performScrollTo().performTextInput("aaaa-bbbb-ccccc-ddddd")
        compose.onNodeWithTag("nearby-join").performScrollTo().performClick()
        waitFor { station.state.value.paired && !station.state.value.busy }

        assertEquals(listOf("AAAABBBB" to "CCCCCDDDDD"), pairing.codes)
        assertEquals("192.0.2.7:8443", station.state.value.address)
    }

    @Test
    fun aTabletByItselfCanLookAtJoiningAndGoBack() {
        compose.onNodeWithContentDescription("Order tools").performClick()
        inPanel("Sign out of this station").performScrollTo().performClick()
        compose.onNodeWithText("Sign out").performClick()
        waitFor { !station.state.value.paired && !station.state.value.busy }
        compose.onNodeWithText("Use this tablet by itself").performScrollTo().performClick()
        waitFor { station.state.value.own && !station.state.value.busy }
        protein("Asada")

        compose.onNodeWithContentDescription("Order tools").performClick()
        compose.onNodeWithText("Join another station").performScrollTo().performClick()
        compose.onNodeWithText("Join a station").assertExists()
        compose.onNodeWithText("Keep using this tablet by itself").performScrollTo().performClick()

        compose.waitForIdle()
        assertTrue(station.state.value.own)
        assertEquals(1, station.state.value.draft.tacoCount)
        compose.onNodeWithTag("print-order").assertIsDisplayed()
    }
}
