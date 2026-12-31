package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.BuildConfig
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.station.AttemptStatus
import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.MenuChoice
import com.madrestacoshop.orderpad.domain.RuleViolation
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.madrestacoshop.orderpad.station.PaperAnswer
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.PrinterState
import com.madrestacoshop.orderpad.station.SimulatedMode
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

private val PRINTED_TIME = DateTimeFormatter.ofPattern("EEE MM/dd h:mm a", Locale.US)

/** The local time at the moment of submission, as the ticket prints it: "THU 12/23 3:05 PM". */
internal fun localTime(createdAtMillis: Long, utcOffsetSeconds: Int): String =
    PRINTED_TIME.format(Instant.ofEpochMilli(createdAtMillis).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetSeconds)))
        .uppercase(Locale.US)

/** Everything that isn't part of taking an order. The order being built is untouched. */
@Composable
fun OrderToolsDialog(state: StationState, printer: PrinterState, vm: OrderViewModel) {
    PanelDialog(
        "Order tools",
        "Printer, queue, menu, counters and sign-in",
        onClose = { vm.toolsOpen = false },
    ) {
        HorizontalDivider()
        Box(Modifier.weight(1f).background(Brand.Page)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HostNotice(vm)
                PrinterCard(state, printer, vm)
                state.queue?.let { QueueCard(it.enabled, state.queueLive, vm) }
                if (state.lockedTicket == null) DraftPreviewCard(state, vm)
                LastOrderCard(state, vm)
                MenuCard(state, vm)
                HousekeepingCard(state, vm)
                val host = vm.station.host
                if (state.own && host != null) OtherTabletsCard(vm, host)
                if (state.own) OwnStationCard(state, vm) else StationCard(state, vm)
                SecondaryButton("Privacy policy", onClick = { vm.policyOpen = true }, modifier = Modifier.fillMaxWidth())
            }
            // The screen leaves its toast to this panel, which would cover it.
            NoticeToast(state, vm, Modifier.align(Alignment.TopCenter))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCard(state: StationState, printer: PrinterState, vm: OrderViewModel) {
    SectionCard {
        Heading("Printer")
        Text(printer.message)
        if (printer.device.isNotEmpty()) {
            Text("Device: ${printer.device}", style = MaterialTheme.typography.bodyMedium)
        }
        printer.hardware?.let {
            Text(
                "Cover ${if (it.coverOpen) "open" else "closed"} · Paper " +
                    when {
                        it.paperOut -> "out"
                        it.paperNearEnd -> "low"
                        it.lowUnknown -> "in (this printer doesn't say when it is low)"
                        else -> "OK"
                    },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Check printer", onClick = { vm.station.checkPrinter() }, enabled = !state.busy)
            SecondaryButton("Print test slip", onClick = { vm.station.testPrint() }, enabled = !state.busy)
        }
        vm.station.host?.takeIf { state.own }?.let { PrinterChoices(state, it) }
        if (printer.kind == PrinterKind.SIMULATED) {
            // The station doesn't say which rehearsal is on, so this is the last one asked for.
            var mode by rememberSaveable { mutableStateOf<SimulatedMode?>(null) }
            Text("Simulated printer behaves as:", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SimulatedMode.entries.forEach { each ->
                    FilterChip(
                        selected = mode == each,
                        onClick = {
                            mode = each
                            vm.station.simulate(each)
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
            var answer by remember { mutableStateOf<PaperAnswer?>(null) }
            LaunchedEffect(state.draft, state.menu, state.customerCopy) { answer = vm.station.preview() }
            Paper(answer, "Ticket preview")
        }
    }
}

/** Paper laid out by the station, once it arrives. */
@Composable
private fun Paper(answer: PaperAnswer?, label: String) {
    when (answer) {
        null -> Text("Laying out the ticket…")
        is PaperAnswer.Ready -> PaperPreview(answer.job, label)
        is PaperAnswer.Unavailable -> Text(answer.message)
    }
}

@Composable
private fun LastOrderCard(state: StationState, vm: OrderViewModel) {
    val ticket = state.lastTicket ?: return
    var receipt by rememberSaveable { mutableStateOf(false) }
    var attempts by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Heading("Last submitted order")
        // Without a name the display name already carries the number.
        val title = ticket.customerName?.let { "#${ticket.reference} · $it" } ?: ticket.displayName
        Text("$title · ${plural(ticket.tacoCount, "taco")}")
        Text(
            localTime(ticket.createdAtMillis, ticket.utcOffsetSeconds),
            style = MaterialTheme.typography.bodyMedium,
        )
        SecondaryButton(
            if (receipt) "Hide last receipt" else "View last receipt",
            onClick = { receipt = !receipt },
            modifier = Modifier.fillMaxWidth(),
        )
        if (receipt) {
            var answer by remember(ticket.id) { mutableStateOf<PaperAnswer?>(null) }
            LaunchedEffect(ticket.id) { answer = vm.station.receipt(ticket.id) }
            Paper(answer, "Last submitted ticket")
        }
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
                    localTime(attempt.createdAtMillis, ticket.utcOffsetSeconds),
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

/** Only there when the station has a queue to switch. */
@Composable
private fun QueueCard(enabled: Boolean, live: Boolean, vm: OrderViewModel) {
    SectionCard {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(MaterialTheme.shapes.medium)
                .toggleable(
                    value = enabled,
                    enabled = live,
                    role = Role.Switch,
                    onValueChange = { vm.station.setQueueEnabled(it) },
                )
                .testTag("queue-switch"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Heading("Order queue")
                Text(
                    if (enabled) {
                        "On for every tablet: switch between Order and Queue at the top of the screen."
                    } else {
                        "Off for every tablet. Orders sent after you switch it on join the queue, from all tablets."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Brand.BrownMuted,
                )
            }
            Switch(checked = enabled, onCheckedChange = null, enabled = live)
        }
    }
}

@Composable
private fun HousekeepingCard(state: StationState, vm: OrderViewModel) {
    val settled = !state.busy && state.unresolved == null && state.pending == null && state.lockedTicket == null
    SectionCard {
        Heading("Counters")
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
            (if (state.own) "Orders are saved on this tablet. " else "Orders are saved on the station. The order being built stays on this tablet. ") +
                "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}).",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.BrownMuted,
        )
    }
}

/** This tablet needs no other station. */
@Composable
private fun OwnStationCard(state: StationState, vm: OrderViewModel) {
    SectionCard {
        Heading("Station")
        Text("This tablet works by itself: it saves the orders and prints them.")
        SecondaryButton(
            "Join another station",
            onClick = { vm.station.showJoining(true) },
            enabled = !state.busy && state.settled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun StationCard(state: StationState, vm: OrderViewModel) {
    SectionCard {
        Heading("Station")
        Text(state.address)
        ChangeAddress(state, vm)
        SecondaryButton(
            "Print a sign-in code",
            onClick = { vm.station.printCode() },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Prints a slip that lets one more tablet join. The code isn't shown here.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.BrownMuted,
        )
        SecondaryButton(
            "Sign out of this station",
            onClick = { vm.confirmation = Confirmation.SignOut },
            enabled = !state.busy,
            danger = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** For when the same station has moved. It stays open until the station is found. */
@Composable
private fun ChangeAddress(state: StationState, vm: OrderViewModel) {
    var shown by rememberSaveable(state.address) { mutableStateOf(false) }
    var address by rememberSaveable(state.address) { mutableStateOf(state.address) }
    SecondaryButton(
        if (shown) "Keep this address" else "Change address",
        onClick = {
            shown = !shown
            address = state.address
        },
        enabled = !state.moving,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!shown) return
    // Not held up by other work, which may be waiting on the address that no longer answers.
    val ready = !state.moving && state.sending == null && address.isNotBlank()
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text("New station address") },
        supportingText = { Text(ADDRESS_HINT) },
        singleLine = true,
        enabled = !state.moving,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
        ),
        // The keyboard can cover the button, so its own Done key works too.
        keyboardActions = KeyboardActions(onDone = { if (ready) vm.station.changeAddress(address) }),
        modifier = Modifier.fillMaxWidth().testTag("new-station-address"),
    )
    PrimaryButton(
        if (state.moving) "Looking for the station…" else "Use this address",
        onClick = { vm.station.changeAddress(address) },
        enabled = ready,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        "For when this station has moved. The tablet stays signed in. To use a different station, sign out first.",
        style = MaterialTheme.typography.bodySmall,
        color = Brand.BrownMuted,
    )
}
