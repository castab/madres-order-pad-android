package com.madrestacoshop.orderpad.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import com.madrestacoshop.orderpad.domain.ProteinCount
import com.madrestacoshop.orderpad.domain.cleanCustomerName
import com.madrestacoshop.orderpad.domain.formatReference
import com.madrestacoshop.orderpad.domain.rename
import com.madrestacoshop.orderpad.domain.typedCustomerName
import com.madrestacoshop.orderpad.station.PrinterKind
import com.madrestacoshop.orderpad.station.PrinterLink
import com.madrestacoshop.orderpad.station.PrinterState
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand
import kotlinx.coroutines.launch

/** Width, in dp per unit of font scale, from which the two-pane layout fits. */
private const val WIDE_DP = 720

/** Width, in dp, from which a low screen gets two panes anyway: in one, its fixed parts would leave no room. */
private const val SIDEWAYS_DP = 600

/** And from which the header's buttons keep their labels beside the queue's switch. */
private const val LABELS_DP = 1100

/** Below this the header needs a second row, or its last buttons would leave the screen. */
private const val HEADER_ROW_DP = 640

/** Below this height, such as on a phone held sideways, only what sends the order stays in place. */
private const val SHORT_DP = 480

/** The same for one pane, where the order and its builder share the height. */
private const val SHORT_STACKED_DP = 680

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
    if (!state.loading && (!state.paired || state.joining)) {
        // A panel left open would come back on the next sign-in.
        LaunchedEffect(Unit) { vm.closePanels() }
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
    val queue = state.queue?.takeIf { it.enabled }
    // Switched off, here or on another tablet, there is only the order to go back to.
    LaunchedEffect(state.queue?.enabled) { if (state.queue?.enabled == false) vm.queueOpen = false }
    val onQueue = queue != null && vm.queueOpen
    BackHandler(enabled = onQueue) { vm.queueOpen = false }
    val views = rememberSaveableStateHolder()

    // This fills the window, so its touch positions and the field's bounds share an origin.
    BoxWithConstraints(Modifier.fillMaxSize().background(Brand.Page).leaveNameOnOutsideTap(name, focus)) {
        val room = maxWidth.value / maxOf(1f, fontScale)
        val tall = maxHeight.value / maxOf(1f, fontScale)
        val sideways = maxWidth.value >= SIDEWAYS_DP && tall < SHORT_DP
        val wide = room >= WIDE_DP || sideways
        val short = tall < if (wide) SHORT_DP else SHORT_STACKED_DP
        val cramped = imeVisible && maxHeight < 900.dp
        // The keyboard leaves room for little more than the field being typed in.
        val typing = short && imeVisible
        val rightWidth = (maxWidth * 0.42f).coerceIn(340.dp, 480.dp)

        Column(Modifier.fillMaxSize()) {
            if (typing) {
                Spacer(Modifier.fillMaxWidth().background(Brand.BrownSelected).windowInsetsTopHeight(WindowInsets.safeDrawing))
            } else {
                Header(
                    state,
                    printer,
                    vm,
                    // The queue's switch takes the room of the labels, or a row of its own.
                    labels = wide && !short && (queue == null || room >= LABELS_DP),
                    stacked = !wide,
                    narrow = room < HEADER_ROW_DP && !sideways,
                    // The queue's switch needs its room there.
                    logo = queue == null || !sideways || room >= WIDE_DP,
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    // The queue's bottom row carries on behind the navigation bar.
                    .background(if (onQueue && queue.done.isNotEmpty()) Brand.Tan else Brand.Page)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                    ),
            ) {
                if (!typing) VariantBanner(printer.kind)
                Box(Modifier.weight(1f)) {
                    // Each view comes back scrolled to where it was left.
                    views.SaveableStateProvider(if (onQueue) "queue" else "order") {
                        if (queue != null && onQueue) {
                            QueueView(queue, state, vm)
                        } else if (wide) {
                            val builderScroll = rememberScrollState()
                            val scope = rememberCoroutineScope()
                            Row(Modifier.fillMaxSize()) {
                                Column(Modifier.weight(1f).fillMaxHeight()) {
                                    if (!cramped && !short) TodayBar(state, vm, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                                    Column(
                                        Modifier.weight(1f).verticalScroll(builderScroll).padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (short) TodayBar(state, vm)
                                        StorageNotice(state, vm)
                                        HostNotice(vm)
                                        UnansweredReprint(state, vm)
                                        MainCard(state, vm)
                                        NextOrderNote(state)
                                    }
                                }
                                Surface(Modifier.width(rightWidth).fillMaxHeight(), color = Brand.Card) {
                                    Column {
                                        if (!short) {
                                            OrderSummary(state, vm, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                                        }
                                        Column(
                                            Modifier
                                                .weight(1f)
                                                .verticalScroll(rememberScrollState())
                                                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (short) {
                                                PrinterNotice(state, vm)
                                                OrderSummary(state, vm)
                                            }
                                            // A plate picked here is brought into view in the builder.
                                            OrderList(state, vm, Modifier.testTag("order-list"), follow = true) {
                                                scope.launch { builderScroll.animateScrollTo(0) }
                                            }
                                            if (short) NameField(state, vm, name)
                                        }
                                        if (!typing) {
                                            HorizontalDivider()
                                            Column(
                                                Modifier.padding(horizontal = 16.dp, vertical = if (short) 8.dp else 16.dp),
                                                verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 8.dp),
                                            ) {
                                                // This block stands on the bottom of the screen, so a notice that
                                                // comes and goes at its top moves nothing staff are tapping.
                                                if (!cramped && !short) PrinterNotice(state, vm)
                                                if (!short) NameField(state, vm, name)
                                                PrintControls(state, vm, compact = cramped || short)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                if (!cramped && !short) TodayBar(state, vm, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                                Column(
                                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (short) {
                                        PrinterNotice(state, vm)
                                        TodayBar(state, vm)
                                    }
                                    StorageNotice(state, vm)
                                    HostNotice(vm)
                                    UnansweredReprint(state, vm)
                                    MainCard(state, vm)
                                    NextOrderNote(state)
                                    // In the color it has on the other layout's pane.
                                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                                        OrderSummary(state, vm)
                                    }
                                    OrderList(state, vm, Modifier.testTag("order-list"))
                                    NameField(state, vm, name)
                                }
                                if (!typing) {
                                    Surface(color = Brand.Card, shadowElevation = 8.dp) {
                                        Column(
                                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (!cramped && !short) PrinterNotice(state, vm)
                                            PrintControls(state, vm, compact = cramped || short)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Over the middle of the screen, just under the header. The tools panel shows its own.
                    if (!vm.toolsOpen) NoticeToast(state, vm, Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }

    if (vm.recentOpen) RecentOrdersDialog(state, vm)
    if (vm.toolsOpen) OrderToolsDialog(state, printer, vm)
    // Opened from Order tools, which stays as it was underneath.
    if (vm.toolsOpen && vm.policyOpen) PrivacyPolicyDialog(onClose = { vm.policyOpen = false })
    // After the panels above, so that it opens over them.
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
        state.returned -> ReturnedOrderPanel(vm)
        else -> BuilderCard(state, vm)
    }
}

@Composable
private fun Header(
    state: StationState,
    printer: PrinterState,
    vm: OrderViewModel,
    labels: Boolean,
    stacked: Boolean,
    narrow: Boolean,
    logo: Boolean,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brand.BrownSelected)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        val queue = state.queue?.takeIf { it.enabled }
        HeaderRow(state, printer, vm, labels, narrow, logo) {
            when {
                queue == null -> Text(
                    state.lockedTicket?.let { "Order #${formatReference(it.number)}" } ?: "New order",
                    Modifier.weight(1f),
                    color = Brand.Page,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.End,
                )
                stacked -> Spacer(Modifier.weight(1f))
                else -> Box(Modifier.weight(1f)) { ViewSwitch(state, queue, vm) }
            }
        }
        if (queue != null && stacked) {
            ViewSwitch(state, queue, vm, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        }
    }
}

@Composable
private fun HeaderRow(
    state: StationState,
    printer: PrinterState,
    vm: OrderViewModel,
    labels: Boolean,
    narrow: Boolean,
    logo: Boolean,
    middle: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (logo) Image(painterResource(R.drawable.logo_white), "Madres Taco Shop", Modifier.height(40.dp))
        if (narrow) {
            Spacer(Modifier.weight(1f))
        } else {
            middle()
            PrinterChip(printer, state.checking) { vm.station.checkPrinter() }
        }
        // Their own padding sets them apart, which leaves room for a long printer status.
        Row {
            // Names the order it would print again, and asks before it does.
            val last = state.lastOrder
            HeaderButton(
                icon = R.drawable.ic_print,
                label = if (last == null) "Reprint" else "Reprint #${last.ticket.reference}",
                description = if (last == null) "Reprint last order" else "Reprint order #${last.ticket.reference}",
                showLabel = labels,
                enabled = last != null && state.canReprint,
            ) { last?.let { vm.confirmation = Confirmation.Reprint(it) } }
            HeaderButton(R.drawable.ic_history, "Recent", "Recent orders", showLabel = labels) { vm.recentOpen = true }
            HeaderButton(R.drawable.ic_settings, "Order tools", "Order tools", showLabel = false) { vm.toolsOpen = true }
        }
    }
    if (narrow) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PrinterChip(printer, state.checking) { vm.station.checkPrinter() }
            middle()
        }
    }
}

/** A button on the brown bar; only its icon shows where space is short. */
@Composable
private fun HeaderButton(
    icon: Int,
    label: String,
    description: String,
    showLabel: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 52.dp).semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = Brand.Page,
            disabledContentColor = Brand.Page.copy(alpha = 0.35f),
        ),
    ) {
        Icon(painterResource(icon), null)
        if (showLabel) {
            Text(
                label,
                Modifier.padding(start = 8.dp).clearAndSetSemantics {},
                style = MaterialTheme.typography.labelLarge,
            )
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
            .clip(MaterialTheme.shapes.large)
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

@Composable
private fun TodayBar(state: StationState, vm: OrderViewModel, modifier: Modifier = Modifier) {
    val open = vm.tallyPanel == TallyPanel.TODAY
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TallyButton(
            title = "Today",
            number = state.today.tacos,
            unit = "sent",
            open = open,
            onClick = { vm.toggleTally(TallyPanel.TODAY) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (open) Breakdown(state.today.byProtein)
    }
}

/** How many of each protein. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Breakdown(counts: List<ProteinCount>) {
    FlowRow(
        Modifier.fillMaxWidth().testTag("tally-breakdown"),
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
            .clip(MaterialTheme.shapes.medium)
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
    // The order still on its way takes the next number.
    val number = state.nextNumber + if (state.sent != null) 1 else 0
    val fallback = state.lockedTicket?.let { "Order #${it.reference}" } ?: "Order #${formatReference(number)}"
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
private fun PrintControls(state: StationState, vm: OrderViewModel, compact: Boolean) {
    val tacos = state.draft.tacoCount
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(MaterialTheme.shapes.medium)
            .toggleable(
                value = state.customerCopy,
                enabled = !state.loading && !state.awaiting,
                role = Role.Switch,
                onValueChange = { vm.station.setCustomerCopy(it) },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Customer copy", style = MaterialTheme.typography.titleMedium)
            if (!compact) {
                Text(
                    if (state.customerCopy) {
                        "On: every order also prints a numbered slip"
                    } else {
                        "Off: only the kitchen ticket prints"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Brand.BrownMuted,
                )
            }
        }
        Switch(
            checked = state.customerCopy,
            onCheckedChange = null,
            enabled = !state.loading && !state.awaiting,
        )
    }
    // A printer problem shows in the header and in its own notice, not here as well.
    PrimaryButton(
        when {
            state.busy && state.sending != null -> "Sending ${state.sending}…"
            tacos == 0 -> "Print order"
            else -> "Print order · ${plural(tacos, "taco")}"
        },
        onClick = { vm.print() },
        enabled = !state.busy && (state.canEdit || state.returned) && tacos > 0 && state.storageProblem == null && state.pending == null,
        modifier = Modifier.fillMaxWidth().testTag("print-order"),
    )
}

@Composable
private fun Confirmations(vm: OrderViewModel) {
    val confirmation = vm.confirmation ?: return
    val close = { vm.confirmation = null }
    val (title, message, action) = when (confirmation) {
        Confirmation.ClearDraft -> Triple(
            "Clear this order?",
            "The tacos, sides and name on screen are removed. Nothing was printed.",
            "Clear order",
        )
        Confirmation.LeaveSavedOrder -> Triple(
            "Start a new order?",
            "The saved ticket was not confirmed as printed. It stays in Recent orders, where it can be reprinted.",
            "Start new order",
        )
        is Confirmation.Reprint -> {
            val ticket = confirmation.order.ticket
            Triple(
                "Reprint order #${ticket.reference}?",
                listOfNotNull(ticket.customerName, plural(ticket.tacoCount, "taco")).joinToString(" · ") +
                    ". The ticket prints again, marked REPRINT" +
                    (if (confirmation.order.customerCopy) ", with its customer slip." else "."),
                "Reprint",
            )
        }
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
        is Confirmation.AllDone -> Triple(
            "Mark ${plural(confirmation.orders.size, "order")} done?",
            "Every order on the queue now comes off it, on every device. Nothing is deleted.",
            "Mark all done",
        )
        Confirmation.SignOut -> Triple(
            "Sign out of this station?",
            "You'll need a new sign-in code to come back to it, from the station or from a device signed in to it.",
            "Sign out",
        )
        is Confirmation.SignOutTablet -> Triple(
            "Sign out ${confirmation.device.name}?",
            "It can't take orders here until it joins again with a new code. Orders it sent are kept.",
            "Sign out device",
        )
    }
    ConfirmDialog(
        title = title,
        message = message,
        confirmLabel = action,
        danger = confirmation !is Confirmation.Reprint && confirmation !is Confirmation.AllDone,
        onConfirm = {
            close()
            when (confirmation) {
                Confirmation.ClearDraft -> vm.clearDraft()
                Confirmation.LeaveSavedOrder -> vm.newOrder()
                is Confirmation.Reprint -> {
                    vm.recentOpen = false
                    vm.reprint(confirmation.order)
                }
                Confirmation.ResetTally -> vm.station.resetTally()
                Confirmation.ResetNumbers -> vm.station.resetNumbers()
                is Confirmation.AllDone -> vm.station.markDone(confirmation.orders)
                Confirmation.SignOut -> vm.station.signOut()
                is Confirmation.SignOutTablet -> vm.station.host?.signOut(confirmation.device)
            }
        },
        onDismiss = close,
    )
}
