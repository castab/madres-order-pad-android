package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.BuildConfig
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.data.AttemptStatus
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.MenuChoice
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.printing.PrinterState
import com.madrestacoshop.orderpad.printing.SimulatedMode
import com.madrestacoshop.orderpad.printing.SimulationControls
import com.madrestacoshop.orderpad.printing.TicketFormatter
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

/** Everything that isn't part of taking an order, closed until asked for. */
@Composable
fun OrderTools(state: StationState, printer: PrinterState, vm: OrderViewModel, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SecondaryButton(
            "Order tools  ${if (vm.toolsOpen) "−" else "+"}",
            onClick = { vm.toolsOpen = !vm.toolsOpen },
            modifier = Modifier.fillMaxWidth(),
        )
        if (vm.toolsOpen) {
            PrinterCard(state, printer, vm)
            if (state.lockedTicketId == null) DraftPreviewCard(state, vm)
            LastOrderCard(state)
            MenuCard(state, vm)
            HousekeepingCard(state, vm)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCard(state: StationState, printer: PrinterState, vm: OrderViewModel) {
    SectionCard {
        Heading("Printer")
        Text(printer.message)
        printer.device?.let { Text("Device: $it", style = MaterialTheme.typography.bodyMedium) }
        printer.hardware?.let {
            Text(
                "Cover ${if (it.coverOpen) "open" else "closed"} · Paper " +
                    when {
                        it.paperOut -> "out"
                        it.paperNearEnd -> "low"
                        else -> "OK"
                    },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Check printer", onClick = { vm.station.checkPrinter() }, enabled = !state.busy)
            SecondaryButton("Print test slip", onClick = { vm.station.testPrint() }, enabled = !state.busy)
        }
        (vm.station.printer as? SimulationControls)?.let { simulation ->
            var mode by remember { mutableStateOf(simulation.mode) }
            Text("Simulated printer behaves as:", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SimulatedMode.entries.forEach { each ->
                    FilterChip(
                        selected = mode == each,
                        onClick = {
                            mode = each
                            simulation.mode = each
                            vm.station.refreshPrinter()
                        },
                        label = { Text(each.label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DraftPreviewCard(state: StationState, vm: OrderViewModel) {
    var shown by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        SecondaryButton(
            if (shown) "Hide ticket preview" else "Show ticket preview",
            onClick = { shown = !shown },
            modifier = Modifier.fillMaxWidth(),
        )
        if (shown) {
            val ticket = vm.station.previewTicket()
            if (ticket == null) {
                Text("Add a taco to see the ticket.")
            } else {
                PaperPreview(TicketFormatter.job(ticket, false, state.customerCopy), "Ticket preview")
            }
        }
    }
}

@Composable
private fun LastOrderCard(state: StationState) {
    val ticket = state.lastTicket ?: return
    var receipt by rememberSaveable { mutableStateOf(false) }
    var attempts by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Heading("Last submitted order")
        // Without a name the display name already carries the number.
        val title = ticket.customerName?.let { "#${ticket.reference} · $it" } ?: ticket.displayName
        Text("$title · ${plural(ticket.tacoCount, "taco")}")
        Text(
            TicketFormatter.localTime(ticket.createdAtMillis, ticket.utcOffsetSeconds),
            style = MaterialTheme.typography.bodyMedium,
        )
        SecondaryButton(
            if (receipt) "Hide last receipt" else "View last receipt",
            onClick = { receipt = !receipt },
            modifier = Modifier.fillMaxWidth(),
        )
        if (receipt) PaperPreview(TicketFormatter.job(ticket, false, false), "Last submitted ticket")
        SecondaryButton(
            "Print attempts (${state.lastTicketAttempts.size})",
            onClick = { attempts = !attempts },
            modifier = Modifier.fillMaxWidth(),
        )
        if (attempts) {
            state.lastTicketAttempts.asReversed().forEach { attempt ->
                HorizontalDivider()
                val outcome = when (attempt.status) {
                    AttemptStatus.ACCEPTED -> "accepted"
                    AttemptStatus.FAILED -> "not printed"
                    AttemptStatus.UNKNOWN -> if (attempt.acknowledged) "unknown, checked" else "unknown"
                    null -> "in progress"
                }
                Text(
                    "${if (attempt.reprint) "REPRINT" else "ORDER"} · $outcome" +
                        if (attempt.customerCopy) " · Customer copy" else "",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    TicketFormatter.localTime(attempt.createdAtMillis, ticket.utcOffsetSeconds),
                    style = MaterialTheme.typography.bodySmall,
                )
                attempt.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

@Composable
private fun MenuCard(state: StationState, vm: OrderViewModel) {
    var shown by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<MenuChoice?>(null) }
    var removing by remember { mutableStateOf<MenuChoice?>(null) }
    SectionCard {
        SecondaryButton(
            if (shown) "Close menu editor" else "Edit menu",
            onClick = { shown = !shown },
            modifier = Modifier.fillMaxWidth(),
        )
        if (shown) {
            ChoiceCategory.entries.forEach { category ->
                Heading(category.many)
                val choices = state.menu.choices(category)
                choices.forEachIndexed { index, choice ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(choice.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        ChoiceButton(R.drawable.ic_up, "Move ${choice.name} up", !state.busy && index > 0) {
                            vm.station.moveChoice(choice.id, -1)
                        }
                        ChoiceButton(R.drawable.ic_down, "Move ${choice.name} down", !state.busy && index < choices.lastIndex) {
                            vm.station.moveChoice(choice.id, 1)
                        }
                        ChoiceButton(R.drawable.ic_edit, "Rename ${choice.name}", !state.busy) { renaming = choice }
                        ChoiceButton(R.drawable.ic_delete, "Remove ${choice.name}", !state.busy) { removing = choice }
                    }
                }
                AddChoice(state, vm, category)
                HorizontalDivider()
            }
            Text(
                "Toppings (cilantro, cabbage, onion) are fixed. Saved tickets keep the names they were printed with.",
                style = MaterialTheme.typography.bodySmall,
                color = Brand.BrownMuted,
            )
        }
    }
    renaming?.let { choice -> RenameDialog(state, vm, choice) { renaming = null } }
    removing?.let { choice ->
        ConfirmDialog(
            title = "Remove ${choice.name}?",
            message = "It can no longer be added to orders. Saved tickets are not changed.",
            confirmLabel = "Remove",
            danger = true,
            onConfirm = {
                vm.station.removeChoice(choice.id)
                removing = null
            },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun ChoiceButton(icon: Int, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(icon), description)
    }
}

@Composable
private fun AddChoice(state: StationState, vm: OrderViewModel, category: ChoiceCategory) {
    var name by rememberSaveable(category) { mutableStateOf("") }
    var problem by remember(category) { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                problem = null
            },
            label = { Text("New ${category.one}") },
            singleLine = true,
            isError = problem != null,
            supportingText = problem?.let { message -> { Text(message) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(
            "Add ${category.one}",
            enabled = !state.busy && name.isNotBlank(),
            onClick = {
                problem = try {
                    state.menu.add(category, name, "probe")
                    vm.station.addChoice(category, name)
                    name = ""
                    null
                } catch (e: RuleViolation) {
                    e.message
                }
            },
        )
    }
}

@Composable
private fun RenameDialog(state: StationState, vm: OrderViewModel, choice: MenuChoice, close: () -> Unit) {
    var name by rememberSaveable(choice.id) { mutableStateOf(choice.name) }
    var problem by remember(choice.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Rename ${choice.name}") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    problem = null
                },
                label = { Text("Name") },
                singleLine = true,
                isError = problem != null,
                supportingText = problem?.let { message -> { Text(message) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    problem = try {
                        state.menu.rename(choice.id, name)
                        vm.station.renameChoice(choice.id, name)
                        close()
                        null
                    } catch (e: RuleViolation) {
                        e.message
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Save name") }
        },
        dismissButton = {
            TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        },
    )
}

@Composable
private fun HousekeepingCard(state: StationState, vm: OrderViewModel) {
    val idle = !state.busy && state.unresolved == null
    val settled = idle && state.lockedTicketId == null
    SectionCard {
        Heading("Order and counters")
        SecondaryButton(
            "New order",
            onClick = {
                vm.confirmation = when {
                    state.lockedTicketId != null -> Confirmation.LeaveSavedOrder
                    else -> Confirmation.DiscardDraft
                }
            },
            enabled = idle && (state.lockedTicketId != null || !state.draft.isBlank || state.draft.plates.size > 1),
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            "Reset Today's tally",
            onClick = { vm.confirmation = Confirmation.ResetTally },
            enabled = settled,
            danger = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            "Reset order numbers",
            onClick = { vm.confirmation = Confirmation.ResetNumbers },
            enabled = settled,
            danger = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Orders are saved on this tablet only and are kept until the app's data is cleared. " +
                "Uninstalling the app deletes them. Version ${BuildConfig.VERSION_NAME}.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.BrownMuted,
        )
    }
}
