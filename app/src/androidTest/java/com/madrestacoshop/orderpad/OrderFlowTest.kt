package com.madrestacoshop.orderpad

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.madrestacoshop.orderpad.printing.FailureCode
import com.madrestacoshop.orderpad.printing.SendResult
import com.madrestacoshop.orderpad.ui.OrderScreen
import com.madrestacoshop.orderpad.ui.OrderViewModel
import com.madrestacoshop.orderpad.ui.theme.OrderPadTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class OrderFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var h: Harness

    @Before
    fun show() {
        h = Harness()
        compose.runOnUiThread { h.station.start() }
        val viewModel = OrderViewModel(h.station)
        compose.setContent { OrderPadTheme { OrderScreen(viewModel) } }
        waitFor { !h.state.loading }
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(10_000) { condition() }
        compose.waitForIdle()
    }

    private fun protein(name: String) = compose.onNodeWithTag("protein-$name").performScrollTo().performClick()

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
        compose.onNodeWithText("Print order · 5 tacos").assertIsDisplayed().performClick()
        waitFor { h.printer.jobs.size == 1 && !h.state.busy }

        val first = h.printer.jobs[0]
        assertEquals(2, first.cuts)
        listOf("#0001 JOSÉ", "NO ONION", "CON TODO", "PLAIN", "NO SIDES", "SIDES: GRILLED ONIONS").forEach {
            assertTrue("missing $it", first.text.contains(it))
        }
        compose.onNodeWithText("Simulated print of #0001. Nothing is on paper.").assertIsDisplayed()

        protein("Chorizo")
        tapText("Order tools  +")
        tapText("Edit menu")
        tapDescription("Rename Chicken")
        compose.onNode(hasSetTextAction() and hasText("Chicken")).performTextReplacement("Pollo")
        compose.onNodeWithText("Save name").performClick()
        waitFor { h.state.menu.proteins.any { it.name == "Pollo" } }

        compose.onNodeWithContentDescription("Reprint last order").performClick()
        waitFor { h.printer.jobs.size == 2 && !h.state.busy }
        val reprint = h.printer.jobs[1]
        assertEquals(1, reprint.cuts)
        assertTrue(reprint.text.contains("REPRINT"))
        assertTrue(reprint.text.contains("CHICKEN"))
        assertEquals("Chorizo", h.state.draft.plates.single().lines.single().protein)
        assertEquals(2L, h.state.nextNumber)
    }

    @Test
    fun anUnknownOutcomeNeedsTheCheckboxBeforeAnything() {
        h.printer.respond = { SendResult.Unknown(FailureCode.TIMEOUT, "Test timeout.") }
        protein("Asada")
        compose.onNodeWithTag("print-order").performClick()
        waitFor { h.state.unresolved != null && !h.state.busy }

        compose.onNodeWithText("Outcome unknown · check the printer before continuing").assertIsDisplayed()
        compose.onNodeWithText("Reprint #0001").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Reprint last order").assertIsNotEnabled()
        compose.onNodeWithTag("print-order").assertIsNotEnabled()

        h.printer.respond = { ACCEPTED }
        tapText("I checked the output and am ready to continue.")
        compose.onNodeWithText("Reprint #0001").performScrollTo().assertIsEnabled().performClick()
        waitFor { h.printer.jobs.size == 2 && !h.state.busy }
        assertTrue(h.state.draft.isBlank)
    }

    @Test
    fun rapidTapsEachCountAndTotalsOpenOneAtATime() {
        repeat(7) { protein("Asada") }
        assertEquals(7, h.state.draft.tacoCount)
        compose.onNodeWithContentDescription("This order: 7 tacos").performClick()
        compose.onNodeWithText("7 Asada").assertIsDisplayed()
        compose.onNodeWithContentDescription("Today: 0 sent").performClick()
        compose.onNodeWithText("No tacos yet.").assertIsDisplayed()
        compose.onNodeWithText("7 Asada").assertDoesNotExist()
    }
}
