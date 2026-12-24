package com.madrestacoshop.orderpad.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.madrestacoshop.orderpad.domain.LineKey
import com.madrestacoshop.orderpad.station.Station

enum class TallyPanel { ORDER, TODAY }

/** Which topping drawer is open. Lines are found by identity, so it survives reordering. */
sealed interface Drawer {
    val plateId: Int

    data class Line(override val plateId: Int, val key: LineKey) : Drawer

    data class WholePlate(override val plateId: Int) : Drawer
}

sealed interface Confirmation {
    data object DiscardDraft : Confirmation

    data object LeaveSavedOrder : Confirmation

    data object ResetTally : Confirmation

    data object ResetNumbers : Confirmation

    data object SignOut : Confirmation
}

private const val REPRINT_DEBOUNCE_MS = 1_500L

/** Screen-only state: it survives rotation but is deliberately not saved across restarts. */
class OrderViewModel(val station: Station) : ViewModel() {
    var tallyPanel by mutableStateOf<TallyPanel?>(null)
    var toolsOpen by mutableStateOf(false)
    var drawer by mutableStateOf<Drawer?>(null)

    /** Topping changes apply to one taco split from the open line. */
    var splitOne by mutableStateOf(false)
    var confirmingPlate by mutableStateOf<Int?>(null)
    var confirmation by mutableStateOf<Confirmation?>(null)

    /** "I checked the output"; only counts together with a chosen action. */
    var outputChecked by mutableStateOf(false)

    private var lastReprintAt: Long? = null

    fun toggleDrawer(next: Drawer) {
        drawer = if (drawer == next) null else next
        splitOne = false
    }

    fun closeDrawer() {
        drawer = null
        splitOne = false
    }

    fun toggleTally(panel: TallyPanel) {
        tallyPanel = if (tallyPanel == panel) null else panel
    }

    /** Ignores a second tap arriving right after the first. */
    fun reprint() {
        val now = SystemClock.elapsedRealtime()
        lastReprintAt?.let { if (now - it < REPRINT_DEBOUNCE_MS) return }
        lastReprintAt = now
        closeDrawer()
        station.reprint(checkedOutput = outputChecked)
        outputChecked = false
    }

    fun print() {
        closeDrawer()
        confirmingPlate = null
        station.submit()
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
