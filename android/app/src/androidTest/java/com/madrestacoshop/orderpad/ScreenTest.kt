package com.madrestacoshop.orderpad

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.station.AttemptStatus
import com.madrestacoshop.orderpad.station.FakePairing
import com.madrestacoshop.orderpad.station.FakeStation
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.ui.OrderScreen
import com.madrestacoshop.orderpad.ui.OrderViewModel
import com.madrestacoshop.orderpad.ui.theme.OrderPadTheme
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
    private lateinit var station: Station

    @Before
    fun show() {
        station = stationOver(fake, pairing)
        compose.runOnUiThread { station.start() }
        val viewModel = OrderViewModel(station)
        compose.setContent { OrderPadTheme { OrderScreen(viewModel) } }
        // The first read of the station has arrived.
        waitFor { !station.state.value.loading && station.state.value.menu.proteins.isNotEmpty() }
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
        compose.onNodeWithContentDescription("Reprint last order").assertIsNotEnabled()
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
    fun beingSignedOutShowsSignInAndKeepsTheOrder() {
        protein("Asada")
        fake.signedOut = true
        compose.runOnUiThread { station.refresh() }
        waitFor { !station.state.value.paired }

        compose.onNodeWithText("Sign in to the order station").assertIsDisplayed()
        compose.onNodeWithText("The order you were building is kept.").assertIsDisplayed()
        compose.onNodeWithTag("sign-in").assertIsNotEnabled()

        compose.onNodeWithTag("station-check").performScrollTo().performTextInput("AAAA-BBBB")
        compose.onNodeWithTag("station-code").performScrollTo().performTextInput("ABCDE-FGHJK")
        compose.onNodeWithTag("sign-in").performScrollTo().assertIsEnabled().performClick()
        waitFor { station.state.value.paired && !station.state.value.busy }

        assertEquals(1, station.state.value.draft.tacoCount)
    }
}
