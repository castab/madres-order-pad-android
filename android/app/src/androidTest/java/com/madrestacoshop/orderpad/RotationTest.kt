package com.madrestacoshop.orderpad

import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.station.FakeStation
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
}
