package com.madrestacoshop.orderpad

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.lifecycleScope
import com.madrestacoshop.orderpad.station.FakeStation
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.PrinterLink
import com.madrestacoshop.orderpad.station.PrinterState
import com.madrestacoshop.orderpad.station.Station
import com.madrestacoshop.orderpad.ui.BesideOrBelow
import com.madrestacoshop.orderpad.ui.OrderScreen
import com.madrestacoshop.orderpad.ui.OrderViewModel
import com.madrestacoshop.orderpad.ui.PRIVACY_POLICY_ASSET
import com.madrestacoshop.orderpad.ui.parsePolicy
import com.madrestacoshop.orderpad.ui.theme.OrderPadTheme
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The screens were made for a tablet first, but a phone that joins one must reach every button. */
class PhoneSizeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeStation()
    private lateinit var station: Station

    /** Added to the time of day, to make orders wait. */
    private var later = 0L

    private fun show(width: Int, height: Int, fontScale: Float = 1f) {
        station = stationOver(fake)
        compose.runOnUiThread {
            station.start()
            compose.activity.lifecycleScope.launch { station.listen() }
        }
        val vm = OrderViewModel(station, now = { System.currentTimeMillis() + later })
        val size = DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, height.dp)) then
            DeviceConfigurationOverride.FontScale(fontScale)
        compose.setContent { DeviceConfigurationOverride(size) { OrderPadTheme { OrderScreen(vm) } } }
        compose.waitUntil(10_000) { !station.state.value.loading && station.state.value.menu.proteins.isNotEmpty() }
        compose.waitForIdle()
    }

    /** All of it is on the screen, and it is big enough to tap. */
    private fun SemanticsNodeInteraction.assertUsable(what: String) {
        assertIsDisplayed()
        val seen = getBoundsInRoot()
        val whole = getUnclippedBoundsInRoot()
        assertEquals("$what width", whole.width.value, seen.width.value, 1f)
        assertEquals("$what height", whole.height.value, seen.height.value, 1f)
        assertTrue("$what is only ${seen.width} by ${seen.height}", seen.width >= 47.dp && seen.height >= 47.dp)
    }

    private fun assertAllUsable() {
        compose.onNodeWithContentDescription("Reprint", substring = true).assertUsable("Reprint")
        compose.onNodeWithContentDescription("Recent orders").assertUsable("Recent orders")
        compose.onNodeWithContentDescription("Order tools").assertUsable("Order tools")
        compose.onNodeWithContentDescription("Printer status", substring = true).assertUsable("Printer status")
        compose.onNodeWithTag("print-order").assertUsable("Print order")
    }

    /** An order can be put together and sent, whatever has to be scrolled to. */
    private fun sendOne() {
        compose.onNodeWithTag("protein-Asada").performScrollTo().performClick()
        compose.onNodeWithTag("customer-name").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("print-order").performClick()
        compose.waitUntil(10_000) { fake.count("submit") == 1 && !station.state.value.busy }
    }

    private fun printerProblem() {
        fake.printer = PrinterState(PrinterLink.UNAVAILABLE, "The printer didn't answer.", PrinterKind.SIMULATED)
    }

    @Test
    fun uprightEverythingIsWithinReach() {
        show(360, 720)
        assertAllUsable()
        sendOne()
        assertAllUsable()
    }

    @Test
    fun uprightWithAPrinterProblemAndTheQueue() {
        printerProblem()
        fake.showQueue(true)
        show(360, 720)
        assertAllUsable()
        compose.onNodeWithContentDescription("Queue, 0 orders").assertUsable("Queue")
    }

    @Test
    fun uprightWithLargeText() {
        show(360, 720, fontScale = 1.3f)
        assertAllUsable()
    }

    @Test
    fun sidewaysEverythingIsWithinReach() {
        show(740, 360)
        assertAllUsable()
        sendOne()
        assertAllUsable()
    }

    @Test
    fun sidewaysWithAPrinterProblemAndTheQueue() {
        printerProblem()
        fake.showQueue(true)
        show(740, 360)
        assertAllUsable()
    }

    @Test
    fun uprightWithLargeTextAPrinterProblemLeavesRoomForTheOrder() {
        printerProblem()
        show(360, 760, fontScale = 1.3f)
        assertAllUsable()
        compose.onNodeWithTag("protein-Asada").performScrollTo().assertUsable("Asada")
        sendOne()
    }

    /** All of [text] is there, rather than the part that fits. */
    private fun SemanticsNodeInteraction.assertWhole(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("lines of $text", 1, layouts.single().lineCount)
        assertEquals("what shows of $text", text.length, layouts.single().getLineEnd(0))
    }

    /** One finished order and two to make, all of which have waited long. */
    private fun fillQueue() {
        for (number in 1..3) {
            listOf("Asada", "Chicken", "Chorizo", "Adobada").forEach {
                compose.onNodeWithTag("protein-$it").performScrollTo().performClick()
            }
            compose.onNodeWithTag("print-order").performClick()
            compose.waitUntil(10_000) { fake.count("submit") == number && !station.state.value.busy }
        }
        compose.runOnUiThread { station.markDone(listOf(station.state.value.queue!!.open.first())) }
        compose.waitUntil(10_000) { station.state.value.queue?.done?.size == 1 }
        later = 75 * 60_000L
        compose.onNodeWithContentDescription("Queue, 2 orders").performClick()
        compose.waitForIdle()
    }

    private fun assertQueueUsable() {
        compose.onNodeWithText("Mark all done").assertUsable("Mark all done")
        val longest = hasText("1 h 15 min") and hasAnyAncestor(hasTestTag("queue-summary"))
        compose.onNode(longest, useUnmergedTree = true).assertWhole("1 h 15 min")
        listOf("0002", "0003").forEach {
            compose.onNodeWithTag("queue").performScrollToNode(hasContentDescription("Order #$it done"))
            compose.onNodeWithContentDescription("Order #$it done").assertUsable("Done for $it")
        }
    }

    @Test
    fun uprightOrdersCanBeFinishedWithLargeText() {
        fake.showQueue(true)
        show(360, 760, fontScale = 1.3f)
        fillQueue()
        assertQueueUsable()
    }

    @Test
    fun sidewaysOrdersCanBeFinished() {
        fake.showQueue(true)
        show(740, 360)
        fillQueue()
        assertQueueUsable()
    }

    /** In the panels' own rows. A panel is a window of its own, which the sizes above don't reach. */
    @Test
    fun aNameIsNotSqueezedByTheButtonsInItsRow() {
        compose.setContent {
            Box(Modifier.width(264.dp)) {
                BesideOrBelow({ Text("Barbacoa de res", it.testTag("name")) }) { Spacer(Modifier.size(192.dp, 48.dp).testTag("buttons")) }
            }
        }
        compose.onNodeWithTag("name").assertWhole("Barbacoa de res")
        compose.onNodeWithTag("buttons").assertUsable("Buttons")
    }

    @Test
    fun sidewaysWithLargeTextAPrinterProblemAndTheQueue() {
        printerProblem()
        fake.showQueue(true)
        show(740, 360, fontScale = 1.3f)
        assertAllUsable()
        compose.onNodeWithContentDescription("Queue, 0 orders").assertUsable("Queue")
        compose.onNodeWithTag("protein-Asada").performScrollTo().assertUsable("Asada")
        sendOne()
    }

    @Test
    fun sidewaysOnASmallPhone() {
        printerProblem()
        fake.showQueue(true)
        show(640, 360)
        assertAllUsable()
        compose.onNodeWithTag("protein-Asada").performScrollTo().assertUsable("Asada")
        sendOne()
    }

    /** The policy is within reach and can be left again, however little room there is. */
    private fun readPolicy() {
        compose.onNodeWithContentDescription("Order tools").performClick()
        compose.onNodeWithText("Privacy policy").performScrollTo().assertUsable("Privacy policy")
        compose.onNodeWithText("Privacy policy").performClick()
        val last = parsePolicy(
            compose.activity.assets.open(PRIVACY_POLICY_ASSET).bufferedReader().use { it.readText() },
        ).last().text
        compose.onNodeWithTag("privacy-policy").performScrollToNode(hasText(last))
        compose.onNodeWithText(last).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close privacy policy").assertUsable("Close privacy policy")
    }

    @Test
    fun uprightThePrivacyPolicyCanBeReadWithLargeText() {
        show(360, 720, fontScale = 1.3f)
        readPolicy()
    }

    @Test
    fun sidewaysThePrivacyPolicyCanBeRead() {
        show(740, 360)
        readPolicy()
    }

    @Test
    fun sidewaysTheNameCanBeTyped() {
        show(740, 360)
        compose.onNodeWithTag("customer-name").performScrollTo().performClick()
        compose.onNodeWithTag("customer-name").performTextInput("maria")
        compose.waitForIdle()
        assertEquals("Maria", station.state.value.draft.name)
        // The keyboard is the device's own, too big for this window, so what it covers says nothing.
        compose.onNodeWithTag("customer-name").performImeAction()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("print-order").fetchSemanticsNodes().isNotEmpty() }
        assertAllUsable()
    }
}
