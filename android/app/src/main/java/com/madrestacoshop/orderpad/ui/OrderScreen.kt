package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.domain.cleanCustomerName
import com.madrestacoshop.orderpad.domain.formatReference
import com.madrestacoshop.orderpad.domain.rename
import com.madrestacoshop.orderpad.domain.sortedByCount
import com.madrestacoshop.orderpad.domain.tacosByProtein
import com.madrestacoshop.orderpad.domain.typedCustomerName
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.PrinterLink
import com.madrestacoshop.orderpad.station.PrinterState
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand
import kotlinx.coroutines.launch

/** Width, in dp per unit of font scale, from which the two-pane layout fits. */
private const val WIDE_DP = 720

/** Where the name field is and whether it has focus, so a tap elsewhere can leave it. */
private class NameFocus {
    var focused = false
    var bounds = Rect.Zero
}

/**
 * A tap outside the name field drops its focus, which puts the keyboard away. The tap still
 * reaches whatever it landed on, and scrolling doesn't count. Acting on release keeps a
 * button from moving out from under the finger as the keyboard closes.
 */
private fun Modifier.leaveNameOnOutsideTap(name: NameFocus, focus: FocusManager): Modifier =
    pointerInput(name, focus) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val up = waitForUpOrCancellation(PointerEventPass.Initial)
            if (up != null && name.focused && down.position !in name.bounds) focus.clearFocus()
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrderScreen(vm: OrderViewModel) {
    val state by vm.station.state.collectAsStateWithLifecycle()
    val printer = state.printer
    if (!state.loading && !state.paired) {
        PairScreen(state, vm)
        return
    }

    // A drawer or confirmation can't outlive the draft it belongs to.
    LaunchedEffect(state.draftId) {
        vm.closeDrawer()
        vm.confirmingPlate = null
    }

    val imeVisible = WindowInsets.isImeVisible
    val fontScale = LocalDensity.current.fontScale
    val focus = LocalFocusManager.current
    val name = remember { NameFocus() }

    // This fills the window, so its touch positions and the field's bounds share an origin.
    BoxWithConstraints(Modifier.fillMaxSize().background(Brand.Page).leaveNameOnOutsideTap(name, focus)) {
        val wide = maxWidth.value / maxOf(1f, fontScale) >= WIDE_DP
        val cramped = imeVisible && maxHeight < 900.dp
        val rightWidth = (maxWidth * 0.42f).coerceIn(340.dp, 480.dp)

        Column(Modifier.fillMaxSize()) {
            Header(state, printer, vm)
            // Toasts float over the tallies, clear of the order tools and the print button.
            Box(Modifier.weight(1f)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        ),
                ) {
                    VariantBanner(printer.kind)
                    if (!cramped) TallyBar(state, vm)
                    if (wide) {
                        val builderScroll = rememberScrollState()
                        val scope = rememberCoroutineScope()
                        Row(Modifier.weight(1f)) {
                            Column(
                                Modifier.weight(1f).fillMaxHeight().verticalScroll(builderScroll).padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                StorageNotice(state, vm)
                                PrinterNotice(printer, vm)
                                UnansweredReprint(state, vm)
                                MainCard(state, vm)
                                OrderTools(state, printer, vm)
                            }
                            Surface(Modifier.width(rightWidth).fillMaxHeight(), color = Brand.Card) {
                                Column {
                                    Column(
                                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                                    ) {
                                        // A plate picked here is brought into view in the builder.
                                        OrderList(state, vm, Modifier.testTag("order-list")) {
                                            scope.launch { builderScroll.animateScrollTo(0) }
                                        }
                                    }
                                    HorizontalDivider()
                                    Column(
                                        Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        NameField(state, vm, name)
                                        PrintControls(state, printer, vm, compact = cramped)
                                    }
                                }
                            }
                        }
                    } else {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            StorageNotice(state, vm)
                            PrinterNotice(printer, vm)
                            UnansweredReprint(state, vm)
                            MainCard(state, vm)
                            OrderList(state, vm, Modifier.testTag("order-list"))
                            NameField(state, vm, name)
                            OrderTools(state, printer, vm)
                        }
                        Surface(color = Brand.Card, shadowElevation = 8.dp) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                PrintControls(state, printer, vm, compact = cramped)
                            }
                        }
                    }
                }
                NoticeToast(state, vm, Modifier.align(Alignment.TopCenter))
            }
        }
    }

    Confirmations(vm)
}

/** The builder, or whatever must be dealt with before building can continue. */
@Composable
private fun MainCard(state: StationState, vm: OrderViewModel) {
    when {
        state.loading -> SectionCard { Heading("Loading your order…") }
        state.busy && state.sending != null && (state.awaiting || state.lockedTicket != null) -> SendingCard(state)
        state.awaiting -> WaitingPanel(state, vm)
        state.unresolved != null -> RecoveryPanel(state, vm)
        state.lockedTicket != null -> SavedOrderPanel(state, vm)
        else -> BuilderCard(state, vm)
    }
}

@Composable
private fun Header(state: StationState, printer: PrinterState, vm: OrderViewModel) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brand.BrownSelected)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(painterResource(R.drawable.logo_white), "Madres Taco Shop", Modifier.height(40.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(
                state.lockedTicket?.let { "Order #${formatReference(it.number)}" } ?: "New order",
                color = Brand.Page,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.End,
            )
        }
        PrinterChip(printer, state.checking) { vm.station.checkPrinter() }
        IconButton(
            onClick = { vm.reprint() },
            enabled = state.lastTicket != null && !state.busy && state.unresolved == null && state.pending == null,
            modifier = Modifier.size(52.dp),
            colors = IconButtonDefaults.iconButtonColors(
                contentColor = Brand.Page,
                disabledContentColor = Brand.Page.copy(alpha = 0.35f),
            ),
        ) {
            Icon(painterResource(R.drawable.ic_print), "Reprint last order")
        }
    }
}

private fun shortStatus(printer: PrinterState): Pair<String, Boolean> {
    val hardware = printer.hardware
    return when (printer.link) {
        PrinterLink.CHECKING -> "Checking printer" to true
        PrinterLink.NOT_CONNECTED -> "No printer" to false
        PrinterLink.UNAVAILABLE -> "Printer unavailable" to false
        PrinterLink.UNREACHABLE -> "Can't reach station" to false
        PrinterLink.READY -> when {
            hardware?.coverOpen == true -> "Cover open" to false
            hardware?.paperOut == true -> "Out of paper" to false
            hardware?.blocker != null -> "Printer error" to false
            hardware?.paperNearEnd == true -> "Paper low" to false
            else -> "Printer ready" to true
        }
    }
}

@Composable
private fun PrinterChip(printer: PrinterState, checking: Boolean, onClick: () -> Unit) {
    val (label, fine) = if (checking) "Checking printer" to true else shortStatus(printer)
    Surface(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Check printer", onClick = onClick)
            .semantics { contentDescription = "Printer status: $label" },
        shape = MaterialTheme.shapes.large,
        color = if (fine) Brand.Brown else Brand.ExceptionTint,
        contentColor = if (fine) Brand.Page else Brand.Exception,
        border = BorderStroke(1.dp, if (fine) Brand.BrownLine else Brand.Exception),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (fine) {
                // Green only for a confirmed ready printer, not while it is being asked.
                val light = if (!checking && printer.link == PrinterLink.READY) Brand.ReadyLight else Brand.BrownLine
                Box(Modifier.size(14.dp).background(light, CircleShape))
            } else {
                Text("!", fontWeight = FontWeight.Bold)
            }
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** A station that only pretends to print says so on every screen. */
@Composable
private fun VariantBanner(kind: PrinterKind?) {
    if (kind != PrinterKind.SIMULATED) return
    Text(
        "SIMULATED PRINTER — nothing is printed",
        Modifier.fillMaxWidth().background(Brand.Gold).padding(vertical = 4.dp, horizontal = 12.dp),
        color = Brand.Ink,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TallyBar(state: StationState, vm: OrderViewModel) {
    val draft = state.draft
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TallyButton(
                title = "This order",
                number = draft.tacoCount,
                unit = (if (draft.tacoCount == 1) "taco" else "tacos") +
                    if (draft.plates.size > 1) " · ${draft.plates.size} plates" else "",
                open = vm.tallyPanel == TallyPanel.ORDER,
                onClick = { vm.toggleTally(TallyPanel.ORDER) },
                modifier = Modifier.weight(1f),
            )
            TallyButton(
                title = "Today",
                number = state.today.tacos,
                unit = "sent",
                open = vm.tallyPanel == TallyPanel.TODAY,
                onClick = { vm.toggleTally(TallyPanel.TODAY) },
                modifier = Modifier.weight(1f),
            )
        }
        vm.tallyPanel?.let { panel ->
            val counts = if (panel == TallyPanel.ORDER) {
                sortedByCount(tacosByProtein(draft.plates))
            } else {
                state.today.byProtein
            }
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("tally-breakdown"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (counts.isEmpty()) Text("No tacos yet.", color = Brand.BrownMuted)
                counts.forEach {
                    Surface(shape = MaterialTheme.shapes.large, color = Brand.GoldTint) {
                        Text(
                            "${it.count} ${it.protein}",
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TallyButton(
    title: String,
    number: Int,
    unit: String,
    open: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "$title: $number $unit"
                stateDescription = if (open) "Expanded" else "Collapsed"
            },
        shape = MaterialTheme.shapes.medium,
        color = Brand.Card,
        border = BorderStroke(if (open) 2.dp else 1.dp, if (open) Brand.BrownSelected else Brand.Tan),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("$number", style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(unit, style = MaterialTheme.typography.bodySmall, color = Brand.BrownMuted)
            }
            Text(if (open) "▴" else "▾")
        }
    }
}

@Composable
private fun NameField(state: StationState, vm: OrderViewModel, name: NameFocus) {
    val focus = LocalFocusManager.current
    val fallback = state.lockedTicket?.let { "Order #${it.reference}" } ?: "Order #${formatReference(state.nextNumber)}"
    // The field owns the text while a draft is open. Copying the collected state back
    // on every change would undo keystrokes that are newer than the last collection.
    var field by remember(state.draftId) {
        mutableStateOf(TextFieldValue(state.draft.name, TextRange(state.draft.name.length)))
    }
    OutlinedTextField(
        value = field,
        onValueChange = { next ->
            val clean = cleanCustomerName(next.text)
            // Rewriting the text resets the keyboard and loses keystrokes, so it is only
            // done to remove something that isn't allowed.
            field = if (clean == next.text) {
                next
            } else {
                next.copy(
                    text = clean,
                    selection = TextRange(minOf(next.selection.start, clean.length), minOf(next.selection.end, clean.length)),
                )
            }
            vm.station.edit { it.rename(clean) }
        },
        // The first letter is capitalized on screen and when saved, not in the keyboard's text.
        visualTransformation = VisualTransformation {
            TransformedText(AnnotatedString(typedCustomerName(it.text)), OffsetMapping.Identity)
        },
        enabled = state.canEdit,
        label = { Text("Customer name (optional)") },
        placeholder = { Text(fallback) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("customer-name")
            .onFocusChanged { name.focused = it.isFocused }
            .onGloballyPositioned { name.bounds = it.boundsInRoot() },
    )
}

@Composable
private fun PrintControls(state: StationState, printer: PrinterState, vm: OrderViewModel, compact: Boolean) {
    val tacos = state.draft.tacoCount
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(
                value = state.customerCopy,
                enabled = !state.loading && !state.busy && !state.awaiting,
                role = Role.Checkbox,
                onValueChange = { vm.station.setCustomerCopy(it) },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(
            checked = state.customerCopy,
            onCheckedChange = null,
            enabled = !state.loading && !state.busy && !state.awaiting,
        )
        Column {
            Text("Customer copy", style = MaterialTheme.typography.titleMedium)
            if (!compact) {
                Text(
                    "Also prints a slip with the order number and name",
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.BrownMuted,
                )
            }
        }
    }
    val problem = state.sending?.let { "Sending $it…" } ?: printer.blocker.takeIf { printer.link != PrinterLink.CHECKING }
    if (problem != null) {
        Text(problem, style = MaterialTheme.typography.bodyMedium, color = Brand.Exception)
    }
    PrimaryButton(
        when {
            state.busy && state.sending != null -> "Sending…"
            tacos == 0 -> "Print order"
            else -> "Print order · ${plural(tacos, "taco")}"
        },
        onClick = { vm.print() },
        enabled = state.canEdit && tacos > 0 && state.storageProblem == null && state.pending == null,
        modifier = Modifier.fillMaxWidth().testTag("print-order"),
    )
}

@Composable
private fun Confirmations(vm: OrderViewModel) {
    val confirmation = vm.confirmation ?: return
    val close = { vm.confirmation = null }
    val (title, message, action) = when (confirmation) {
        Confirmation.DiscardDraft -> Triple(
            "Discard this order?",
            "The tacos, sides and name on screen are removed. Nothing was printed.",
            "Discard order",
        )
        Confirmation.LeaveSavedOrder -> Triple(
            "Start a new order?",
            "The saved ticket was not confirmed as printed. It stays the last order, so it can be reprinted until you send another one.",
            "Start new order",
        )
        Confirmation.ResetTally -> Triple(
            "Reset Today's tally?",
            "Today's count starts again at zero. Saved orders and order numbers are kept.",
            "Reset tally",
        )
        Confirmation.ResetNumbers -> Triple(
            "Reset order numbers?",
            "The next order will be #0001. Saved orders and Today's tally are kept.",
            "Reset numbers",
        )
        Confirmation.SignOut -> Triple(
            "Sign out of this station?",
            "You'll need a new sign-in code to use this tablet again: print one on the router or from another signed-in tablet.",
            "Sign out",
        )
    }
    ConfirmDialog(
        title = title,
        message = message,
        confirmLabel = action,
        danger = true,
        onConfirm = {
            close()
            when (confirmation) {
                Confirmation.DiscardDraft, Confirmation.LeaveSavedOrder -> vm.newOrder()
                Confirmation.ResetTally -> vm.station.resetTally()
                Confirmation.ResetNumbers -> vm.station.resetNumbers()
                Confirmation.SignOut -> vm.station.signOut()
            }
        },
        onDismiss = close,
    )
}
