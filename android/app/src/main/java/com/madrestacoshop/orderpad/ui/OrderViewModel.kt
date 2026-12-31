package com.madrestacoshop.orderpad.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.madrestacoshop.orderpad.domain.LineKey
import com.madrestacoshop.orderpad.host.HostDevice
import com.madrestacoshop.orderpad.station.SavedOrder
import com.madrestacoshop.orderpad.station.Station

enum class TallyPanel { ORDER, TODAY }

/** Which topping drawer is open. Lines are found by identity, so it survives reordering. */
sealed interface Drawer {
    val plateId: Int

    data class Line(override val plateId: Int, val key: LineKey) : Drawer

    data class WholePlate(override val plateId: Int) : Drawer
}

sealed interface Confirmation {
    data object ClearDraft : Confirmation

    data object LeaveSavedOrder : Confirmation

    data class Reprint(val order: SavedOrder) : Confirmation

    data object ResetTally : Confirmation

    data object ResetNumbers : Confirmation

    /** Exactly the orders that were on screen, so one arriving meanwhile isn't swept up. */
    data class AllDone(val orders: List<SavedOrder>) : Confirmation

    data object SignOut : Confirmation

    /** Another tablet, from this one that is its station. */
    data class SignOutTablet(val device: HostDevice) : Confirmation
}

private const val REPRINT_DEBOUNCE_MS = 1_500L

/** Long enough to outlast a double tap, short enough not to slow down removing two things. */
private const val REMOVE_DEBOUNCE_MS = 500L

/** Screen-only state: it survives rotation but is deliberately not saved across restarts. */
class OrderViewModel(
    val station: Station,
    /** The time of day, for how long orders have waited. */
    val now: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    /** Whether the queue was flipped to. It shows only while the station has it switched on. */
    var queueOpen by mutableStateOf(false)
    var tallyPanel by mutableStateOf<TallyPanel?>(null)
    var toolsOpen by mutableStateOf(false)
    /** The privacy policy, over Order tools. */
    var policyOpen by mutableStateOf(false)
    var recentOpen by mutableStateOf(false)
    var drawer by mutableStateOf<Drawer?>(null)

    /** How many tacos of the open line topping changes apply to; null for all of them. */
    var only by mutableStateOf<Int?>(null)
    var confirmingPlate by mutableStateOf<Int?>(null)
    var confirmation by mutableStateOf<Confirmation?>(null)

    /** "I checked the output"; only counts together with a chosen action. */
    var outputChecked by mutableStateOf(false)

    private var lastReprintAt: Long? = null
    private var lastRemoveAt: Long? = null

    fun toggleDrawer(next: Drawer) {
        drawer = if (drawer == next) null else next
        only = null
    }

    fun closeDrawer() {
        drawer = null
        only = null
    }

    /** Whatever is open over the order, or in place of it. */
    fun closePanels() {
        queueOpen = false
        recentOpen = false
        toolsOpen = false
        policyOpen = false
    }

    fun toggleTally(panel: TallyPanel) {
        tallyPanel = if (tallyPanel == panel) null else panel
    }

    /**
     * Runs [remove] unless something was removed a moment ago: what is left moves up under the
     * finger, so the second half of a double tap would remove that too.
     */
    fun removing(remove: () -> Unit) {
        val now = elapsed()
        lastRemoveAt?.let { if (now - it < REMOVE_DEBOUNCE_MS) return }
        lastRemoveAt = now
        remove()
    }

    /** Ignores a second tap arriving right after the first. */
    fun reprint(order: SavedOrder) {
        val now = elapsed()
        lastReprintAt?.let { if (now - it < REPRINT_DEBOUNCE_MS) return }
        lastReprintAt = now
        closeDrawer()
        station.reprint(order, checkedOutput = outputChecked)
        outputChecked = false
    }

    fun print() {
        closeDrawer()
        confirmingPlate = null
        station.submit()
    }

    fun clearDraft() {
        closeDrawer()
        confirmingPlate = null
        station.clearDraft()
    }

    fun newOrder() {
        closeDrawer()
        confirmingPlate = null
        station.newOrder(checkedOutput = outputChecked)
        outputChecked = false
    }

    fun keepBuilding() {
        station.acknowledge(checkedOutput = outputChecked)
        outputChecked = false
    }
}
