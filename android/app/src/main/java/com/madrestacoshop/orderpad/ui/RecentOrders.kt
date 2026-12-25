package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.tacosByProtein
import com.madrestacoshop.orderpad.station.AttemptStatus
import com.madrestacoshop.orderpad.station.RecentAnswer
import com.madrestacoshop.orderpad.station.SavedOrder
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

/** This tablet's latest orders, to read back or print again. The order being built is untouched. */
@Composable
fun RecentOrdersDialog(state: StationState, vm: OrderViewModel) {
    var answer by remember { mutableStateOf<RecentAnswer?>(null) }
    LaunchedEffect(Unit) { answer = vm.station.recent() }
    val close = { vm.recentOpen = false }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight(0.9f),
            shape = MaterialTheme.shapes.extraLarge,
            color = Brand.Card,
        ) {
            Column {
                Row(
                    Modifier.padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Heading("Recent orders")
                        Text(
                            "Sent from this tablet, newest first",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Brand.BrownMuted,
                        )
                    }
                    IconButton(onClick = close, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_close), "Close recent orders")
                    }
                }
                if (state.unresolved != null) {
                    Text(
                        "Check the last print before reprinting anything else.",
                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        color = Brand.Exception,
                    )
                }
                HorizontalDivider()
                when (val current = answer) {
                    null -> Message("Loading recent orders…")
                    is RecentAnswer.Unavailable -> Message(current.message)
                    is RecentAnswer.Ready -> if (current.orders.isEmpty()) {
                        Message("No orders sent from this tablet yet.")
                    } else {
                        LazyColumn(Modifier.testTag("recent-orders")) {
                            items(current.orders, key = { it.ticket.id }) { order ->
                                RecentOrder(order, state.canReprint) { vm.confirmation = Confirmation.Reprint(order) }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, Modifier.padding(24.dp), color = Brand.BrownMuted)
}

/** What to say about an order that isn't known to be on paper, or null. */
private fun printProblem(order: SavedOrder): String? {
    if (order.attempts.any { it.status == AttemptStatus.ACCEPTED }) return null
    return when (order.attempts.lastOrNull()?.status) {
        AttemptStatus.FAILED -> "Not printed"
        AttemptStatus.UNKNOWN -> "May not have printed"
        else -> "No print result yet"
    }
}

@Composable
private fun RecentOrder(order: SavedOrder, canReprint: Boolean, onReprint: () -> Unit) {
    val ticket = order.ticket
    var open by rememberSaveable(ticket.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(end = 16.dp),
        // Held at the top, so opening the order doesn't move the button.
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = 72.dp)
                .clickable(role = Role.Button, onClick = { open = !open })
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(start = 24.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                listOfNotNull("#${ticket.reference}", ticket.customerName).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "${tacosByProtein(ticket.plates).joinToString(", ") { "${it.count} ${it.protein}" }}  ${if (open) "▴" else "▾"}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                localTime(ticket.createdAtMillis, ticket.utcOffsetSeconds),
                style = MaterialTheme.typography.bodySmall,
                color = Brand.BrownMuted,
            )
            printProblem(order)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Brand.Exception)
            }
            if (open) Contents(ticket)
        }
        SecondaryButton(
            "Reprint",
            onClick = onReprint,
            enabled = canReprint,
            modifier = Modifier.padding(top = 16.dp).semantics { contentDescription = "Reprint order #${ticket.reference}" },
        )
    }
}

@Composable
private fun Contents(ticket: OrderTicket) {
    val multi = ticket.plates.size > 1
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ticket.plates.forEachIndexed { index, plate ->
            if (multi) Text("Plate ${index + 1}", style = MaterialTheme.typography.titleSmall)
            plate.lines.forEach { Text("${it.quantity} ${it.displayName}") }
            if (plate.sides.isNotEmpty()) Text("Sides: ${plate.sides.joinToString(" + ")}", color = Brand.BrownMuted)
        }
    }
}
