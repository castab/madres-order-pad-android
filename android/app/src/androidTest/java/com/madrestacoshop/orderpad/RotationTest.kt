package com.madrestacoshop.orderpad

import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.station.FakeStation
import com.madrestacoshop.orderpad.ui.PRIVACY_POLICY_ASSET
import com.madrestacoshop.orderpad.ui.parsePolicy
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The real activity and app-wide station: recreating the screen repeats nothing. */
class RotationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OrderPadApp

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(20_000) { condition() }
        compose.waitForIdle()
    }

    @Test
    fun rotatingDuringAPrintSendsOneRequest() {
        val fake = FakeStation()
        val gate = CompletableDeferred<Unit>()
        fake.onPrintRequest = { gate.await() }
        val station = stationOver(fake)
        instrumentation.runOnMainSync {
            app.station = station
            station.start()
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor { !station.state.value.loading && station.state.value.menu.proteins.isNotEmpty() }

            scenario.onActivity {
                assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
            }

            compose.onNodeWithTag("protein-Asada").performScrollTo().performClick()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            compose.waitForIdle()
            assertEquals(1, station.state.value.draft.tacoCount)

            compose.onNodeWithTag("print-order").performClick()
            waitFor { station.state.value.sending != null }
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            scenario.recreate()
            gate.complete(Unit)
            waitFor { !station.state.value.busy }

            assertEquals(1, fake.count("submit"))
        }
    }

    @Test
    fun rotatingKeepsThePrivacyPolicyAndTheReadersPlace() {
        val station = stationOver(FakeStation())
        instrumentation.runOnMainSync {
            app.station = station
            station.start()
        }
        val policy = parsePolicy(
            instrumentation.targetContext.assets.open(PRIVACY_POLICY_ASSET).bufferedReader().use { it.readText() },
        )
        // Partway down, where the reader can have it at the top however the tablet is held.
        val place = policy.size / 2

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor { !station.state.value.loading && station.state.value.menu.proteins.isNotEmpty() }
            compose.onNodeWithContentDescription("Order tools").performClick()
            compose.onNodeWithText("Privacy policy").performScrollTo().performClick()
            compose.onNodeWithTag("privacy-policy").performScrollToIndex(place)
            for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
                scenario.onActivity { it.requestedOrientation = orientation }
                scenario.recreate()
                compose.waitForIdle()
                compose.onNodeWithText(policy[place].text).assertIsDisplayed()
                compose.onNodeWithText(policy.first().text).assertDoesNotExist()
            }
        }
    }

    @Test
    fun rotatingStaysOnTheQueueAndListensAgain() {
        val fake = FakeStation()
        fake.showQueue(true)
        val station = stationOver(fake)
        instrumentation.runOnMainSync {
            app.station = station
            station.start()
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor { station.state.value.queueLive }
            compose.onNodeWithContentDescription("Queue, 0 orders").performClick()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            waitFor { station.state.value.queueLive }
            compose.onNodeWithText("Nothing to make").assertExists()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }

            // Off screen, the tablet stops listening; back on it, it starts again.
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(false, station.state.value.queueLive)
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitFor { station.state.value.queueLive }
        }
    }
}
