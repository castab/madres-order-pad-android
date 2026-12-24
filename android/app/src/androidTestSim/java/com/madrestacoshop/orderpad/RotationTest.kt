package com.madrestacoshop.orderpad

import android.content.pm.ActivityInfo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.printing.SimulatedMode
import com.madrestacoshop.orderpad.printing.SimulatedPrinter
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The real activity and app-wide station: recreating the screen repeats nothing. */
class RotationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OrderPadApp

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(20_000) { condition() }
        compose.waitForIdle()
    }

    @Test
    fun rotatingDuringAPrintSendsOneJob() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var station: com.madrestacoshop.orderpad.station.Station
            scenario.onActivity { station = app.station }
            waitFor { !station.state.value.loading }
            scenario.onActivity {
                station.newOrder(checkedOutput = true)
            }
            waitFor { !station.state.value.busy && station.state.value.draft.isBlank }
            val printer = station.printer as SimulatedPrinter
            val sentBefore = printer.jobs.size

            compose.onNodeWithTag("protein-Asada").performScrollTo().performClick()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            compose.waitForIdle()
            assertEquals(1, station.state.value.draft.tacoCount)

            printer.mode = SimulatedMode.SLOW
            compose.onNodeWithTag("print-order").performClick()
            waitFor { station.state.value.sending != null }
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            scenario.recreate()
            waitFor { !station.state.value.busy }

            assertEquals(sentBefore + 1, printer.jobs.size)
            printer.mode = SimulatedMode.READY
        }
    }
}
