package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.domain.LineKey
import com.madrestacoshop.orderpad.domain.Limits
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.Place
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.PlateToppingState
import com.madrestacoshop.orderpad.domain.TacoLine
import com.madrestacoshop.orderpad.domain.allToppings
import com.madrestacoshop.orderpad.domain.canonicalToppings
import com.madrestacoshop.orderpad.domain.changeQuantity
import com.madrestacoshop.orderpad.domain.placeToShow
import com.madrestacoshop.orderpad.domain.plateToppingState
import com.madrestacoshop.orderpad.domain.removePlate
import com.madrestacoshop.orderpad.domain.selectPlate
import com.madrestacoshop.orderpad.domain.setLineToppings
import com.madrestacoshop.orderpad.domain.setPlateToppings
import com.madrestacoshop.orderpad.domain.sortedByCount
import com.madrestacoshop.orderpad.domain.tacosByProtein
import com.madrestacoshop.orderpad.domain.togglePlateTopping
import com.madrestacoshop.orderpad.domain.toppingNote
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

fun plural(count: Int, word: String): String = if (count == 1) "1 $word" else "$count ${word}s"

/** "Plate toppings", "Plate: Plain", "Plate: No onion" or "Plate: Mixed". */
private fun plateSummary(plate: Plate): String {
    if (plate.lines.all { it.without.isEmpty() }) return "Plate toppings"
    val notes = plate.lines.map { toppingNote(it.without) }.distinct()
    return if (notes.size == 1) "Plate: ${notes.single()}" else "Plate: Mixed"
}

/** The order as it stands. Read-only while it is saved, sending or unresolved. */
@Composable
fun OrderList(
    state: StationState,
    vm: OrderViewModel,
    modifier: Modifier = Modifier,
    /** Scrolls to what was just added. Only for a list that scrolls apart from the builder. */
    follow: Boolean = false,
    onPlateSelected: () -> Unit = {},
) {
    val draft = state.draft
    val plates = draft.plates
    val multi = plates.size > 1
    val shown = remember { Shown(draft) }
    if (follow) {
        LaunchedEffect(draft) {
            draft.placeToShow(shown.draft)?.let { shown.next = Reveal(it) }
            shown.draft = draft
        }
    }
    val selected = {
        // The plate is already under the finger, so the list stays where it is.
        shown.draft = vm.station.state.value.draft
        onPlateSelected()
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (draft.lineCount == 0 && !multi) {
            Text(
                "Tap a protein to add a taco. Each tap adds one more.",
                Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = Brand.BrownMuted,
            )
        } else {
            if (draft.lineCount >= Limits.MAX_LINES - LINES_LEFT_SHOWN) {
                Text(
                    "${draft.lineCount} of ${Limits.MAX_LINES} lines",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.BrownMuted,
                )
            }
            plates.forEachIndexed { index, plate -> PlateGroup(state, vm, index, plate, multi, shown, selected) }
        }
    }
}

/** The line limit is only worth mentioning when it is near. */
private const val LINES_LEFT_SHOWN = 5

/** One request to scroll somewhere. Each is its own, so the same place can be shown again. */
private class Reveal(val place: Place)

/** The draft the list last followed, and where it should scroll next. */
private class Shown(var draft: OrderDraft) {
    var next by mutableStateOf<Reveal?>(null)
}

/** The order's count, which opens into a count per protein, and the way to clear it. */
@Composable
fun OrderSummary(state: StationState, vm: OrderViewModel, modifier: Modifier = Modifier) {
    val draft = state.draft
    val multi = draft.plates.size > 1
    val title = state.lockedTicket?.let { "Order #${it.reference}" } ?: "This order"
    val count = plural(draft.tacoCount, "taco") + if (multi) " · ${plural(draft.plates.size, "plate")}" else ""
    val open = vm.tallyPanel == TallyPanel.ORDER && draft.tacoCount > 0
    val toggle = if (draft.tacoCount == 0) {
        Modifier
    } else {
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button) { vm.toggleTally(TallyPanel.ORDER) }
            .semantics {
                contentDescription = "$title: $count"
                stateDescription = if (open) "Expanded" else "Collapsed"
            }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(toggle.weight(1f)) {
                Heading(title)
                Text(
                    if (draft.tacoCount == 0) "Nothing added yet" else "$count  ${if (open) "▴" else "▾"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.BrownMuted,
                )
            }
            if (state.lockedTicket == null && (!draft.isBlank || multi)) {
                SecondaryButton(
                    "Clear",
                    onClick = { vm.confirmation = Confirmation.ClearDraft },
                    enabled = state.canEdit,
                    danger = true,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        if (open) Breakdown(sortedByCount(tacosByProtein(draft.plates)))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlateGroup(
    state: StationState,
    vm: OrderViewModel,
    index: Int,
    plate: Plate,
    multi: Boolean,
    shown: Shown,
    onSelected: () -> Unit,
) {
    val active = multi && index == state.draft.activePlate
    val open = vm.drawer == Drawer.WholePlate(plate.id)
    // Working on a plate makes it the one the proteins go to, so the next taco lands where
    // staff are looking.
    val working: (() -> Unit) -> Unit = { work ->
        work()
        if (multi && !active) onSelected()
    }
    // A lone plate has no box of its own. A shape here would clip the corners of the
    // taco rows, which sit flush against its edges.
    Surface(
        Modifier.fillMaxWidth().reveal(shown, Place(plate.id)),
        shape = if (multi) MaterialTheme.shapes.large else RectangleShape,
        color = if (multi) Brand.Sunken else Color.Transparent,
        border = if (active) BorderStroke(2.dp, Brand.Gold) else if (multi) BorderStroke(1.dp, Brand.Tan) else null,
    ) {
        // With several plates, tapping one makes it the plate being built. The buttons
        // and taco rows inside keep their own taps.
        val select = if (multi) {
            Modifier
                .clickable(enabled = state.canEdit, role = Role.Button, onClickLabel = "Edit plate ${index + 1}") {
                    vm.only = null
                    vm.station.edit { it.selectPlate(index) }
                    onSelected()
                }
                .semantics { selected = active }
        } else {
            Modifier
        }
        Column(
            select.padding(if (multi) 10.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val toppings: @Composable () -> Unit = {
                SecondaryButton(
                    "${plateSummary(plate)}  ${if (open) "▴" else "▾"}",
                    onClick = {
                        working {
                            vm.toggleDrawer(Drawer.WholePlate(plate.id))
                            vm.station.edit { it.selectPlate(index) }
                        }
                    },
                    enabled = state.canEdit,
                )
            }
            if (multi) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Plate ${index + 1}", style = MaterialTheme.typography.titleMedium)
                    // The button takes what it needs of the space between, against the trash.
                    Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterEnd) {
                        if (plate.lines.isNotEmpty()) toppings()
                    }
                    IconButton(
                        onClick = {
                            // An empty plate has nothing to lose.
                            if (plate.lines.isEmpty() && plate.sides.isEmpty()) {
                                vm.removing { vm.station.edit { it.removePlate(index) } }
                            } else {
                                vm.confirmingPlate = plate.id
                            }
                        },
                        enabled = state.canEdit,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_delete), "Remove plate ${index + 1}")
                    }
                }
                if (vm.confirmingPlate == plate.id) {
                    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
                        Text("Remove plate ${index + 1} and its ${plural(plate.tacoCount, "taco")}?")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton("Keep", onClick = { vm.confirmingPlate = null })
                            SecondaryButton(
                                "Remove plate",
                                danger = true,
                                enabled = state.canEdit,
                                onClick = {
                                    vm.removing {
                                        vm.confirmingPlate = null
                                        vm.closeDrawer()
                                        vm.station.edit { it.removePlate(index) }
                                    }
                                },
                            )
                        }
                    }
                }
            } else if (plate.lines.isNotEmpty()) {
                toppings()
            }
            if (plate.sides.isNotEmpty()) {
                Text("Sides: ${plate.sides.joinToString(" + ")}", style = MaterialTheme.typography.bodyMedium)
            }
            if (open && state.canEdit) PlateDrawer(vm, index, plate, multi)

            if (plate.lines.isEmpty()) {
                Text("No tacos on this plate yet", color = Brand.BrownMuted)
            }
            plate.lines.forEachIndexed { line, taco -> LineItem(state, vm, index, line, plate, taco, multi, shown, working) }
        }
    }
}

@Composable
private fun PlateDrawer(vm: OrderViewModel, index: Int, plate: Plate, multi: Boolean) {
    SectionCard(Modifier.revealOnOpen()) {
        Column {
            Text(if (multi) "Whole plate ${index + 1}" else "Whole plate", style = MaterialTheme.typography.titleMedium)
            Text("All ${plural(plate.tacoCount, "taco")} on this plate", style = MaterialTheme.typography.bodySmall)
        }
        Grid(allToppings, columnsFor = { if (it >= 390.dp) 3 else 1 }) { topping, cell ->
            val value = plateToppingState(plate, topping)
            MarkedToggle(
                label = topping.label,
                mark = when (value) {
                    PlateToppingState.ON -> Mark.ON
                    PlateToppingState.OFF -> Mark.OFF
                    PlateToppingState.MIXED -> Mark.MIXED
                },
                note = if (value == PlateToppingState.MIXED) "mixed" else null,
                onClick = { vm.station.changeToppings(index, wholePlate = true) { it.togglePlateTopping(index, topping) } },
                modifier = cell,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (plate.lines.any { it.without.size < allToppings.size }) {
                SecondaryButton(
                    "Plain",
                    onClick = { vm.station.changeToppings(index, wholePlate = true) { it.setPlateToppings(index, allToppings) } },
                    modifier = Modifier.weight(1f),
                )
            }
            if (plate.lines.any { it.without.isNotEmpty() }) {
                SecondaryButton(
                    "All toppings",
                    onClick = { vm.station.changeToppings(index, wholePlate = true) { it.setPlateToppings(index, emptyList()) } },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun LineItem(
    state: StationState,
    vm: OrderViewModel,
    plateIndex: Int,
    lineIndex: Int,
    plate: Plate,
    taco: TacoLine,
    multi: Boolean,
    shown: Shown,
    working: (() -> Unit) -> Unit,
) {
    val key: LineKey = taco.key
    val open = vm.drawer == Drawer.Line(plate.id, key)
    val note = toppingNote(taco.without)
    val where = if (multi) " on plate ${plateIndex + 1}" else ""
    val name = taco.displayName

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            Modifier.fillMaxWidth().reveal(shown, Place(plate.id, key)),
            shape = MaterialTheme.shapes.medium,
            color = Brand.Card,
            border = BorderStroke(if (open) 2.dp else 1.dp, if (open) Brand.BrownSelected else Brand.Tan),
        ) {
            BoxWithConstraints {
                // One row where it fits; large text or a narrow pane gets two.
                val oneRow = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f) >= 340.dp
                val label: @Composable (Modifier) -> Unit = { modifier ->
                    Column(
                        modifier
                            .heightIn(min = 60.dp)
                            .clickable(
                                enabled = state.canEdit,
                                role = Role.Button,
                                onClick = {
                                    working {
                                        vm.toggleDrawer(Drawer.Line(plate.id, key))
                                        vm.station.edit { it.selectPlate(plateIndex) }
                                    }
                                },
                            )
                            .semantics {
                                contentDescription = "Toppings for $name$where"
                                stateDescription = if (open) "Open" else "Closed"
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(taco.protein, style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${note.ifEmpty { "Toppings" }}  ${if (open) "▴" else "▾"}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (note.isEmpty()) FontWeight.Normal else FontWeight.Bold,
                            color = if (note.isEmpty()) Brand.BrownMuted else Brand.Exception,
                        )
                    }
                }
                val stepper: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StepButton("−", "One fewer $name$where", state.canEdit && taco.quantity > 1) {
                            working { vm.station.edit { it.changeQuantity(plateIndex, lineIndex, -1).selectPlate(plateIndex) } }
                        }
                        Text(
                            "${taco.quantity}",
                            Modifier.widthIn(min = 44.dp).semantics { contentDescription = "${taco.quantity} $name$where" },
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                        )
                        StepButton(
                            "+",
                            "One more $name$where",
                            state.canEdit && taco.quantity < Limits.MAX_PER_LINE &&
                                taco.protein in state.menu.proteins.map { it.name },
                        ) {
                            working { vm.station.edit { it.changeQuantity(plateIndex, lineIndex, 1).selectPlate(plateIndex) } }
                        }
                    }
                }
                val remove: @Composable () -> Unit = {
                    IconButton(
                        onClick = {
                            vm.removing {
                                vm.closeDrawer()
                                working { vm.station.removeLine(plateIndex, lineIndex) }
                            }
                        },
                        enabled = state.canEdit,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_delete), "Remove $name$where")
                    }
                }
                if (oneRow) {
                    Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        label(Modifier.weight(1f))
                        stepper()
                        remove()
                    }
                } else {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            label(Modifier.weight(1f))
                            remove()
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(end = 10.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.End,
                        ) { stepper() }
                    }
                }
            }
        }
        if (open && state.canEdit) LineDrawer(vm, plateIndex, lineIndex, plate, taco)
    }
}

/** Scrolls a drawer that just opened into view, as it often starts below the fold. */
@Composable
private fun Modifier.revealOnOpen(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
}

/** Scrolls this into view when [shown] asks for [place], once per request. */
@Composable
private fun Modifier.reveal(shown: Shown, place: Place): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val asked = shown.next?.takeIf { it.place == place }
    LaunchedEffect(asked) {
        if (asked == null) return@LaunchedEffect
        try {
            withFrameNanos {}
            requester.bringIntoView()
        } finally {
            if (shown.next === asked) shown.next = null
        }
    }
    return bringIntoViewRequester(requester)
}

@Composable
private fun StepButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(52.dp).semantics { contentDescription = description },
    ) {
        Text(symbol, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun LineDrawer(vm: OrderViewModel, plateIndex: Int, lineIndex: Int, plate: Plate, taco: TacoLine) {
    val part = vm.only?.takeIf { it < taco.quantity }

    fun apply(without: List<com.madrestacoshop.orderpad.domain.Topping>) {
        val changing = part ?: taco.quantity
        val applied = vm.station.changeToppings(plateIndex, wholePlate = false) {
            it.setLineToppings(plateIndex, lineIndex, without, part)
        }
        if (!applied) return
        // The drawer follows the tacos just edited, even after a split, merge or reorder.
        val key = LineKey(taco.protein, canonicalToppings(without))
        vm.drawer = Drawer.Line(plate.id, key)
        // Where they joined others, the next change is still only about them, so tapping the
        // same topping again takes the change back.
        val lines = vm.station.state.value.draft.plates.firstOrNull { it.id == plate.id }?.lines.orEmpty()
        if (lines.any { it.key == key && it.quantity > changing }) vm.only = changing
    }

    SectionCard(Modifier.revealOnOpen(), color = if (taco.without.isEmpty()) Brand.Card else Brand.GoldTint) {
        if (taco.quantity > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Apply to", style = MaterialTheme.typography.titleSmall)
                ScopeChip("All ${taco.quantity}", part == null) { vm.only = null }
                ScopeChip("Just 1", part == 1) { vm.only = 1 }
                if (part != null && part > 1) ScopeChip("Just $part", true) {}
            }
        }
        Grid(allToppings, columnsFor = { if (it >= 390.dp) 3 else 1 }) { topping, cell ->
            val on = topping !in taco.without
            MarkedToggle(
                label = topping.label,
                mark = if (on) Mark.ON else Mark.OFF,
                onClick = { apply(if (on) taco.without + topping else taco.without - topping) },
                modifier = cell,
            )
        }
        if (taco.without.isEmpty()) {
            SecondaryButton("Plain", onClick = { apply(allToppings) }, modifier = Modifier.fillMaxWidth())
        } else {
            SecondaryButton("All toppings", onClick = { apply(emptyList()) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ScopeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.titleSmall) },
        modifier = Modifier.heightIn(min = 48.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Brand.BrownSelected,
            selectedLabelColor = Brand.Page,
        ),
    )
}
