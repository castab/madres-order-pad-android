package com.madrestacoshop.orderpad

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.SimulatedMode
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.station.StationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Everything the app asks of a station, against the real one with its simulated
 * printer. Skipped unless a station is named; README.md says how to run it.
 * It signs the tablet in, so it needs a fresh code each time.
 */
class LiveStationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OrderPadApp
    private lateinit var station: Station
    private val state: StationState get() = station.state.value

    private fun waitFor(what: String, condition: () -> Boolean) {
        try {
            compose.waitUntil(30_000) { condition() }
        } catch (e: Throwable) {
            throw AssertionError("Never saw: $what. Notice: ${state.notice?.message} ${state.signInProblem}", e)
        }
        compose.waitForIdle()
    }

    private fun onMain(work: Station.() -> Unit) = instrumentation.runOnMainSync { station.work() }

    private fun act(what: String, done: () -> Boolean, work: Station.() -> Unit) {
        onMain(work)
        waitFor(what) { !state.busy && done() }
    }

    private fun noticed(text: String) = state.notice?.message?.contains(text) == true

    @Test
    fun theAppAndTheStationUnderstandEachOther() {
        val arguments = InstrumentationRegistry.getArguments()
        val address = arguments.getString("stationAddress")
        val check = arguments.getString("stationCheck")
        val code = arguments.getString("stationCode")
        assumeTrue("No station named", address != null && check != null && code != null)

        instrumentation.runOnMainSync { station = app.station }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the tablet to start") { !state.loading }
            if (state.paired) act("sign out", { !state.paired }) { signOut() }

            compose.onNodeWithTag("station-address").performTextReplacement(address!!)
            compose.onNodeWithTag("station-check").performTextInput(check!!)
            compose.onNodeWithTag("station-code").performTextInput(code!!)
            compose.onNodeWithTag("sign-in").performScrollTo().performClick()
            waitFor("sign-in and the menu") { state.paired && state.menu.proteins.isNotEmpty() && !state.busy }
            assertEquals(PrinterKind.SIMULATED, state.printer.kind)
            compose.onNodeWithText("SIMULATED PRINTER — nothing is printed").assertExists()

            act("an empty draft", { state.draft.isBlank }) { newOrder(checkedOutput = true) }
            waitFor("the queue") { state.queueLive }
            act("the queue switched on", { state.queue?.enabled == true }) { setQueueEnabled(true) }
            val number = state.nextNumber
            compose.onNodeWithTag("protein-Asada").performScrollTo().performClick()
            compose.onNodeWithTag("protein-Asada").performScrollTo().performClick()
            compose.onNodeWithTag("customer-name").performTextInput("josé test")
            compose.onNodeWithTag("print-order").performClick()
            waitFor("the order to print") { !state.busy && state.pending == null && noticed("Simulated print of #") }
            assertTrue(state.draft.isBlank)
            assertEquals(number, state.lastTicket?.number)
            assertEquals("José test", state.lastTicket?.customerName)

            waitFor("the order on the queue") { state.queue!!.open.lastOrNull()?.ticket?.id == state.lastTicket?.id }
            val waiting = state.queue!!.open.last()
            act("the order done", { state.queue!!.done.firstOrNull()?.ticket?.id == waiting.ticket.id }) {
                markDone(listOf(waiting))
            }
            act("the order put back", { state.queue!!.open.lastOrNull()?.ticket?.id == waiting.ticket.id }) {
                reopen(listOf(waiting.ticket.id))
            }
            act("the queue switched off", { state.queue?.enabled == false }) { setQueueEnabled(false) }

            compose.onNodeWithContentDescription("Recent orders").performClick()
            waitFor("the recent orders") {
                runCatching {
                    compose.onNodeWithText("#${state.lastTicket!!.reference} · José test", substring = true).assertExists()
                }.isSuccess
            }
            compose.onNodeWithContentDescription("Close recent orders").performClick()

            compose.onNodeWithContentDescription("Order tools").performClick()
            compose.onNodeWithText("View last receipt").performScrollTo().performClick()
            waitFor("the receipt") {
                runCatching { compose.onNodeWithContentDescription("Last submitted ticket").assertExists() }.isSuccess
            }
            onMain { edit { it.addTaco("Chorizo") } }
            compose.onNodeWithText("Show ticket preview").performScrollTo().performClick()
            waitFor("the preview") {
                runCatching { compose.onNodeWithContentDescription("Ticket preview").assertExists() }.isSuccess
            }

            val suffix = (System.currentTimeMillis() % 100_000).toString()
            act("a new protein", { state.menu.proteins.any { it.name == "Lengua $suffix" } }) {
                addChoice(ChoiceCategory.PROTEIN, "Lengua $suffix")
            }
            val added = state.menu.proteins.single { it.name == "Lengua $suffix" }.id
            act("the move", { state.menu.proteins.dropLast(1).last().id == added }) { moveChoice(added, -1) }
            act("the rename", { state.menu.proteins.any { it.name == "Tripa $suffix" } }) {
                renameChoice(added, "Tripa $suffix")
            }
            act("the removal", { state.menu.proteins.none { it.id == added } }) { removeChoice(added) }

            act("the test slip", { noticed("Simulated test slip") }) { testPrint() }
            act("the code slip", { noticed("Sign-in code printed") }) { printCode() }

            act("paper out", { state.printer.blocker != null }) { simulate(SimulatedMode.PAPER_OUT) }
            act("the refusal", { noticed("out of paper") }) { submit() }
            assertEquals(1, state.draft.tacoCount)
            act("ready again", { state.printer.blocker == null }) { simulate(SimulatedMode.READY) }

            act("breaking mid-send", { true }) { simulate(SimulatedMode.DIES_MID_SEND) }
            act("an unknown outcome", { state.unresolved != null }) { submit() }
            assertNotNull(state.lockedTicket)
            act("ready once more", { true }) { simulate(SimulatedMode.READY) }
            act("the reprint", { state.unresolved == null && state.lockedTicket == null }) {
                reprint(checkedOutput = true)
            }

            act("the tally reset", { state.today.tacos == 0 }) { resetTally() }
            act("the number reset", { state.nextNumber == 1L }) { resetNumbers() }
            act("signing out", { !state.paired }) { signOut() }
        }
    }
}
