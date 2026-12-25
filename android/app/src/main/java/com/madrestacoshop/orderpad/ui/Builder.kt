package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.addPlate
import com.madrestacoshop.orderpad.domain.addTaco
import com.madrestacoshop.orderpad.domain.selectPlate
import com.madrestacoshop.orderpad.domain.toggleSide
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

private data class Choice(val name: String, val offMenu: Boolean)

/** Menu choices, then any the plate still holds that have since left the menu. */
private fun choices(menu: List<String>, held: List<String>): List<Choice> =
    menu.map { Choice(it, false) } + held.filter { it !in menu }.distinct().map { Choice(it, true) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BuilderCard(state: StationState, vm: OrderViewModel, modifier: Modifier = Modifier) {
    val draft = state.draft
    val plate = draft.active
    val multi = draft.plates.size > 1
    val station = vm.station

    SectionCard(modifier) {
        // Shown for a lone plate too, so starting another moves nothing under the finger: a second
        // tap on "+ New plate" lands on the plate it just made.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            draft.plates.forEachIndexed { index, each ->
                FilterChip(
                    selected = index == draft.activePlate,
                    enabled = state.canEdit,
                    onClick = {
                        vm.only = null
                        station.edit { it.selectPlate(index) }
                    },
                    label = { Text("Plate ${index + 1} · ${each.tacoCount}", style = MaterialTheme.typography.titleSmall) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Brand.BrownSelected,
                        selectedLabelColor = Brand.Page,
                    ),
                )
            }
            SecondaryButton(
                "+ New plate",
                onClick = {
                    vm.closeDrawer()
                    station.edit { it.addPlate() }
                },
                enabled = state.canEdit && plate.lines.isNotEmpty(),
            )
        }
        Text(
            if (multi) "Add tacos to plate ${draft.activePlate + 1}" else "Add tacos",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )

        LabelRow("Protein", "Each tap adds one taco")
        Grid(
            choices(state.menu.names(ChoiceCategory.PROTEIN), plate.lines.map { it.protein }),
            columnsFor = { width -> if (width >= 720.dp) 4 else if (width >= 260.dp) 2 else 1 },
        ) { choice, cell ->
            ProteinTile(
                name = choice.name,
                offMenu = choice.offMenu,
                count = plate.lines.filter { it.protein == choice.name }.sumOf { it.quantity },
                // A retired protein can be edited or removed, but not added to.
                enabled = state.canEdit && !choice.offMenu,
                onClick = {
                    vm.closeDrawer()
                    station.edit { it.addTaco(choice.name) }
                },
                modifier = cell,
            )
        }

        val sides = choices(state.menu.names(ChoiceCategory.SIDE), plate.sides)
        if (sides.isNotEmpty()) {
            LabelRow(if (multi) "Sides for plate ${draft.activePlate + 1}" else "Sides", "Optional · whole plate")
            Grid(sides, columnsFor = { width -> if (width >= 420.dp) 2 else 1 }) { side, cell ->
                val selected = side.name in plate.sides
                MarkedToggle(
                    label = if (side.offMenu) "${side.name} · off menu" else side.name,
                    mark = if (selected) Mark.ON else Mark.ADD,
                    // Off-menu sides can only be taken off.
                    enabled = state.canEdit && (selected || !side.offMenu),
                    onClick = { station.edit { it.toggleSide(it.activePlate, side.name) } },
                    modifier = cell,
                )
            }
        }
    }
}

@Composable
private fun ProteinTile(
    name: String,
    offMenu: Boolean,
    count: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 112.dp)
            .testTag("protein-$name")
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Add one $name", onClick = onClick)
            .semantics { stateDescription = "$count on this plate" },
        shape = MaterialTheme.shapes.large,
        color = if (count > 0) Brand.GoldTint else Brand.Sunken,
        // Full-strength brown: these are read at a glance, often outdoors.
        contentColor = if (enabled || offMenu) Brand.Brown else Brand.BrownMuted,
        border = BorderStroke(if (count > 0) 3.dp else 1.dp, if (count > 0) Brand.Gold else Brand.BrownLine),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                if (offMenu) "$name · off menu" else name,
                Modifier.padding(horizontal = 12.dp, vertical = 28.dp),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            if (count > 0) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clearAndSetSemantics {},
                    shape = CircleShape,
                    color = Brand.Brown,
                    contentColor = Brand.Page,
                ) {
                    Box(Modifier.sizeIn(minWidth = 32.dp, minHeight = 32.dp).padding(horizontal = 6.dp), Alignment.Center) {
                        Text("$count", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
