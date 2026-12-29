package com.madrestacoshop.orderpad.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.host.Host
import com.madrestacoshop.orderpad.host.PrinterChoice
import com.madrestacoshop.orderpad.station.AttemptStatus
import com.madrestacoshop.orderpad.station.PrinterLink
import com.madrestacoshop.orderpad.station.Notice
import com.madrestacoshop.orderpad.station.NoticeKind
import com.madrestacoshop.orderpad.station.SavedOrder
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand
import kotlinx.coroutines.delay

private const val TOAST_MS = 6_000L

/** Problems take longer to read, and matter more if missed. */
private const val PROBLEM_TOAST_MS = 10_000L

/**
 * The result of the last action, floating over the screen for a few seconds so nothing
 * under it moves. Anything that still needs doing also has its own card.
 */
@Composable
fun NoticeToast(state: StationState, vm: OrderViewModel, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = state.notice,
        modifier = modifier,
        transitionSpec = {
            (fadeIn() + slideInVertically { it / 2 }) togetherWith fadeOut() using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.BottomCenter,
        contentKey = { it?.id },
        label = "toast",
    ) { notice ->
        if (notice != null) Toast(notice, state, vm)
    }
}

@Composable
private fun Toast(notice: Notice, state: StationState, vm: OrderViewModel) {
    LaunchedEffect(notice.id) {
        delay(if (notice.kind == NoticeKind.PROBLEM) PROBLEM_TOAST_MS else TOAST_MS)
        vm.station.dismissNotice(notice.id)
    }
    val (accent, fill, symbol) = when (notice.kind) {
        NoticeKind.SUCCESS -> Triple(Brand.Success, Brand.Card, "✓")
        NoticeKind.INFO -> Triple(Brand.GoldDark, Brand.GoldTint, "✓")
        NoticeKind.PROBLEM -> Triple(Brand.Exception, Brand.ExceptionTint, "!")
    }
    Surface(
        Modifier
            .padding(12.dp)
            .widthIn(max = 560.dp)
            .testTag("toast")
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.extraLarge,
        color = fill,
        border = BorderStroke(2.dp, accent),
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(symbol, style = MaterialTheme.typography.titleLarge, color = accent, fontWeight = FontWeight.Bold)
            Text(notice.message, Modifier.weight(1f, fill = false).padding(horizontal = 12.dp, vertical = 8.dp))
            notice.removed?.let { removed ->
                ToastButton("Undo", enabled = state.canEdit) { vm.station.undoRemove(removed) }
            }
            notice.reopen?.let { orders ->
                ToastButton("Undo", enabled = state.queueLive) { vm.station.reopen(orders) }
            }
            notice.toppings?.let { change ->
                ToastButton("Undo", enabled = state.canEdit) {
                    vm.closeDrawer()
                    vm.station.undoToppings(change)
                }
            }
            notice.reprint?.let { order ->
                ToastButton("Reprint", enabled = state.canReprint) { vm.reprint(order) }
            }
            IconButton(onClick = { vm.station.dismissNotice(notice.id) }, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_close), "Dismiss")
            }
        }
    }
}

/** Smaller than a screen button to suit the toast; the touch target stays 48 dp. */
@Composable
private fun ToastButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.height(36.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Comes and goes by itself, so it must not stand above anything staff tap. */
@Composable
fun PrinterNotice(state: StationState, vm: OrderViewModel) {
    val printer = state.printer
    val host = vm.station.host.takeIf { state.own }
    if (host != null && OwnPrinterNotice(host, vm)) return
    val blocker = printer.blocker
    if (printer.link != PrinterLink.CHECKING && blocker != null) {
        SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
            val away = printer.link == PrinterLink.UNREACHABLE
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (away) "Can't reach the station" else "Printer needs attention",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(blocker)
                }
                SecondaryButton(if (away) "Try again" else "Check printer", onClick = { vm.station.checkPrinter() })
            }
        }
    } else if (printer.paperLow) {
        SectionCard(color = Brand.GoldTint, borderColor = Brand.Gold) {
            Text("Receipt paper is low", style = MaterialTheme.typography.titleMedium)
            Text("Load a fresh roll soon — printing still works.")
        }
    }
}

/** What this tablet needs before it can print by itself. False when it lacks nothing of the kind. */
@Composable
private fun OwnPrinterNotice(host: Host, vm: OrderViewModel): Boolean {
    val own by host.state.collectAsStateWithLifecycle()
    val attached = own.usb.device
    val choose = own.running && own.printer.kind == PrinterChoice.Kind.NONE
    val allow = own.printer.kind == PrinterChoice.Kind.USB && attached != null && !own.usb.allowed
    if (!choose && !allow) return false
    SectionCard(color = Brand.GoldTint, borderColor = Brand.Gold) {
        if (allow) {
            Text("Allow the USB printer", style = MaterialTheme.typography.titleMedium)
            Text("Android asks once whether this app may use it.")
            SecondaryButton("Allow USB access", onClick = host::allowUsb)
        } else {
            Text("No printer yet", style = MaterialTheme.typography.titleMedium)
            Text("Orders can be built, but not printed.")
            if (attached != null) {
                PrimaryButton(
                    "Use $attached",
                    onClick = { host.usePrinter(PrinterChoice(PrinterChoice.Kind.USB)) },
                    enabled = !own.busy,
                )
            }
            SecondaryButton("Choose printer", onClick = { vm.toolsOpen = true })
        }
    }
    return true
}

@Composable
fun StorageNotice(state: StationState, vm: OrderViewModel) {
    val problem = state.storageProblem ?: return
    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
        Text("Saving needs attention", style = MaterialTheme.typography.titleMedium)
        Text(problem)
        SecondaryButton("Retry saving", onClick = { vm.station.retrySaving() }, enabled = !state.busy)
    }
}

@Composable
fun SendingCard(state: StationState) {
    SectionCard {
        Heading(state.sending?.let { "Sending $it…" } ?: "Working…")
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Wait for the printer to finish.", color = Brand.BrownMuted)
    }
}

private const val NOT_HEARD =
    "It was sent, but no answer came back, so it may have printed. Nothing will be sent again."

/** A submitted order whose answer hasn't arrived. It stays locked until the station says. */
@Composable
fun WaitingPanel(state: StationState, vm: OrderViewModel) {
    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
        Heading("Waiting to hear from the station")
        Text(NOT_HEARD)
        Text("The order stays here until the station says what happened.", fontWeight = FontWeight.Bold)
        SecondaryButton("Ask again", onClick = { vm.station.checkPrinter() }, enabled = !state.busy)
    }
}

/** An order that wasn't sent, back in place of the one being built. Taps wait until it is noticed. */
@Composable
fun ReturnedOrderPanel(vm: OrderViewModel) {
    SectionCard(color = Brand.GoldTint, borderColor = Brand.GoldDark) {
        Heading("This order was not sent")
        Text("Nothing was printed. Tap Print order to try again, or change it first.")
        SecondaryButton("Change this order", onClick = { vm.station.resumeOrder() })
    }
}

/** Says where the order started during a print went. */
@Composable
fun NextOrderNote(state: StationState) {
    val next = state.next?.draft ?: return
    SectionCard {
        Text("Your next order is kept", style = MaterialTheme.typography.titleMedium)
        Text(
            listOfNotNull(next.name.ifBlank { null }, plural(next.tacoCount, "taco")).joinToString(" · ") +
                ". It comes back once this one is done.",
        )
    }
}

/** The same for a reprint, which doesn't involve the order being built. */
@Composable
fun UnansweredReprint(state: StationState, vm: OrderViewModel) {
    val ticket = state.pending?.ticket ?: return
    if (state.busy) return
    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
        Text("Waiting to hear about the reprint of #${ticket.reference}", style = MaterialTheme.typography.titleMedium)
        Text(NOT_HEARD)
        SecondaryButton("Ask again", onClick = { vm.station.checkPrinter() })
    }
}

/** An unknown outcome. Nothing else prints until staff say they looked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecoveryPanel(state: StationState, vm: OrderViewModel) {
    val attempt = state.unresolved ?: return
    // Without its order there is nothing to reprint, but staff can still say they looked.
    val order = state.unresolvedOrder
    val locked = state.lockedTicket?.id == attempt.ticketId
    val ready = vm.outputChecked && !state.busy && state.pending == null
    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
        Heading("Outcome unknown · check the printer before continuing")
        Text(
            listOfNotNull(
                (if (attempt.reprint) "Reprint of order" else "Order") + order?.let { " #${it.ticket.reference}" }.orEmpty(),
                order?.ticket?.customerName,
            ).joinToString(" · "),
            style = MaterialTheme.typography.headlineSmall,
        )
        attempt.message?.let { Text(it) }
        Text(
            (if (attempt.customerCopy) "The customer slip, the prep ticket or both may have printed." else "The ticket may have printed.") +
                " Nothing will be resent automatically.",
            fontWeight = FontWeight.Bold,
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(MaterialTheme.shapes.medium)
                .toggleable(value = vm.outputChecked, role = Role.Checkbox, onValueChange = { vm.outputChecked = it }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = vm.outputChecked, onCheckedChange = null)
            Text("I checked the output and am ready to continue.")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (order != null) {
                PrimaryButton("Reprint #${order.ticket.reference}", onClick = { vm.reprint(order) }, enabled = ready)
            }
            if (locked) {
                SecondaryButton("New order", onClick = { vm.newOrder() }, enabled = ready)
            } else {
                SecondaryButton("Continue without reprinting", onClick = { vm.keepBuilding() }, enabled = ready)
            }
        }
    }
}

/** A saved ticket that did not print, or whose outcome was checked. The draft stays locked to it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavedOrderPanel(state: StationState, vm: OrderViewModel) {
    val ticket = state.lockedTicket ?: return
    val order = SavedOrder(ticket, state.lastTicketAttempts.filter { it.ticketId == ticket.id })
    val last = order.attempts.lastOrNull()
    val free = !state.busy && state.pending == null
    SectionCard(color = Brand.GoldTint, borderColor = Brand.GoldDark) {
        Heading(
            if (last?.status == AttemptStatus.FAILED) {
                "#${ticket.reference} is saved but was not printed"
            } else {
                "#${ticket.reference} is saved"
            },
        )
        last?.message?.let { Text(it) }
        Text("The ticket is kept. Reprint it once the printer is ready, or start a new order.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Reprint saved order", onClick = { vm.reprint(order) }, enabled = free)
            SecondaryButton(
                "New order",
                onClick = { vm.confirmation = Confirmation.LeaveSavedOrder },
                enabled = free,
            )
        }
    }
}
