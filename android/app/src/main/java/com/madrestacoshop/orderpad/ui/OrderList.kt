package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.PlateToppingState
import com.madrestacoshop.orderpad.domain.TacoLine
import com.madrestacoshop.orderpad.domain.allToppings
import com.madrestacoshop.orderpad.domain.canonicalToppings
import com.madrestacoshop.orderpad.domain.changeQuantity
import com.madrestacoshop.orderpad.domain.plateToppingState
import com.madrestacoshop.orderpad.domain.removeLine
import com.madrestacoshop.orderpad.domain.removePlate
import com.madrestacoshop.orderpad.domain.selectPlate
import com.madrestacoshop.orderpad.domain.setLineToppings
import com.madrestacoshop.orderpad.domain.setPlateToppings
import com.madrestacoshop.orderpad.domain.togglePlateTopping
import com.madrestacoshop.orderpad.domain.toppingNote
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

fun plural(count: Int, word: String): String = if (count == 1) "1 $word" else "$count ${word}s"

private fun sidesText(plate: Plate): String = if (plate.sides.isEmpty()) "No sides" else plate.sides.joinToString(" + ")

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
    onPlateSelected: () -> Unit = {},
) {
    val draft = state.draft
    val plates = draft.plates
    val multi = plates.size > 1
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Heading(state.lockedTicket?.let { "Order #${it.reference}" } ?: "This order", Modifier.weight(1f))
            Text(
                when {
                    draft.tacoCount == 0 -> "Nothing added yet"
                    multi -> "${plural(draft.tacoCount, "taco")} · ${plural(plates.size, "plate")}"
                    else -> plural(draft.tacoCount, "taco")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Brand.BrownMuted,
            )
        }
        if (draft.lineCount == 0 && !multi) {
            Text(
                "Tap a protein to add a taco. Each tap adds one more.",
                Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = Brand.BrownMuted,
            )
        } else {
            Row(Modifier.fillMaxWidth()) {
                Text("Tacos on this order", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(
                    "${draft.lineCount} of ${Limits.MAX_LINES} lines",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.BrownMuted,
                )
            }
            plates.forEachIndexed { index, plate -> PlateGroup(state, vm, index, plate, multi, onPlateSelected) }
        }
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
    onSelected: () -> Unit,
) {
    val active = multi && index == state.draft.activePlate
    val open = vm.drawer == Drawer.WholePlate(plate.id)
    // A lone plate has no box of its own. A shape here would clip the corners of the
    // taco rows, which sit flush against its edges.
    Surface(
        Modifier.fillMaxWidth(),
        shape = if (multi) MaterialTheme.shapes.large else RectangleShape,
        color = if (multi) Brand.Sunken else Color.Transparent,
        border = if (active) BorderStroke(2.dp, Brand.Gold) else if (multi) BorderStroke(1.dp, Brand.Tan) else null,
    ) {
        // With several plates, tapping one makes it the plate being built. The buttons
        // and taco rows inside keep their own taps.
        val select = if (multi) {
            Modifier
                .clickable(enabled = state.canEdit, role = Role.Button, onClickLabel = "Edit plate ${index + 1}") {
                    vm.splitOne = false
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
            if (multi) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Plate ${index + 1}", style = MaterialTheme.typography.titleMedium)
                        Text(sidesText(plate), style = MaterialTheme.typography.bodyMedium, color = Brand.BrownMuted)
                    }
                    IconButton(
                        onClick = {
                            // An empty plate has nothing to lose.
                            if (plate.lines.isEmpty() && plate.sides.isEmpty()) {
                                vm.station.edit { it.removePlate(index) }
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
                                    vm.confirmingPlate = null
                                    vm.closeDrawer()
                                    vm.station.edit { it.removePlate(index) }
                                },
                            )
                        }
                    }
                }
            } else if (plate.sides.isNotEmpty()) {
                Text("Sides: ${sidesText(plate)}", style = MaterialTheme.typography.bodyMedium, color = Brand.BrownMuted)
            }

            if (plate.lines.isNotEmpty()) {
                SecondaryButton(
                    "${plateSummary(plate)}  ${if (open) "▴" else "▾"}",
                    onClick = { vm.toggleDrawer(Drawer.WholePlate(plate.id)) },
                    enabled = state.canEdit,
                )
            }
            if (open && state.canEdit) PlateDrawer(vm, index, plate, multi)

            if (plate.lines.isEmpty()) {
                Text("No tacos on this plate yet", color = Brand.BrownMuted)
            }
            plate.lines.forEachIndexed { line, taco -> LineItem(state, vm, index, line, plate, taco, multi) }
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
                onClick = { vm.station.edit { it.togglePlateTopping(index, topping) } },
                modifier = cell,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (plate.lines.any { it.without.size < allToppings.size }) {
                SecondaryButton(
                    "Plain",
                    onClick = { vm.station.edit { it.setPlateToppings(index, allToppings) } },
                    modifier = Modifier.weight(1f),
                )
            }
            if (plate.lines.any { it.without.isNotEmpty() }) {
                SecondaryButton(
                    "All toppings",
                    onClick = { vm.station.edit { it.setPlateToppings(index, emptyList()) } },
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
) {
    val key: LineKey = taco.key
    val open = vm.drawer == Drawer.Line(plate.id, key)
    val note = toppingNote(taco.without)
    val where = if (multi) " on plate ${plateIndex + 1}" else ""
    val name = taco.displayName

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            Modifier.fillMaxWidth(),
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
                                onClick = { vm.toggleDrawer(Drawer.Line(plate.id, key)) },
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
                            vm.station.edit { it.changeQuantity(plateIndex, lineIndex, -1) }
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
                            vm.station.edit { it.changeQuantity(plateIndex, lineIndex, 1) }
                        }
                    }
                }
                val remove: @Composable () -> Unit = {
                    IconButton(
                        onClick = {
                            vm.closeDrawer()
                            vm.station.edit { it.removeLine(plateIndex, lineIndex) }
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
    val justOne = vm.splitOne && taco.quantity > 1

    fun apply(without: List<com.madrestacoshop.orderpad.domain.Topping>) {
        var applied = false
        vm.station.edit { draft ->
            draft.setLineToppings(plateIndex, lineIndex, without, justOne).also { applied = true }
        }
        // The drawer follows the tacos just edited, even after a split, merge or reorder.
        if (applied) vm.drawer = Drawer.Line(plate.id, LineKey(taco.protein, canonicalToppings(without)))
    }

    SectionCard(Modifier.revealOnOpen(), color = if (taco.without.isEmpty()) Brand.Card else Brand.GoldTint) {
        if (taco.quantity > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Apply to", style = MaterialTheme.typography.titleSmall)
                ScopeChip("All ${taco.quantity}", !vm.splitOne) { vm.splitOne = false }
                ScopeChip("Just 1", vm.splitOne) { vm.splitOne = true }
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
