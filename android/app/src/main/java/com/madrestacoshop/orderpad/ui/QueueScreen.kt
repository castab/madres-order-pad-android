package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.sortedByCount
import com.madrestacoshop.orderpad.domain.tacosByProtein
import com.madrestacoshop.orderpad.domain.toppingNote
import com.madrestacoshop.orderpad.station.Queue
import com.madrestacoshop.orderpad.station.SavedOrder
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

/** How often the waits are worked out again. */
private const val WAIT_TICK_MS = 5_000L

/** Width, in dp per unit of font scale, from which two and three orders fit side by side. */
private const val TWO_COLUMNS_DP = 640
private const val THREE_COLUMNS_DP = 1080

/** Height, in dp per unit of font scale, from which the summary stays above the orders. */
private const val PINNED_SUMMARY_DP = 400

internal enum class Wait(val fill: Color, val text: Color) {
    FINE(Brand.Success, Color.White),
    LONG(Brand.Gold, Brand.Ink),
    TOO_LONG(Brand.Exception, Color.White),
}

/** Never less than zero: the order may come from a tablet whose clock runs ahead. */
internal fun minutesWaited(createdAtMillis: Long, now: Long): Int =
    ((now - createdAtMillis).coerceAtLeast(0) / 60_000).toInt()

internal fun waitOf(minutes: Int): Wait = when {
    minutes >= 10 -> Wait.TOO_LONG
    minutes >= 5 -> Wait.LONG
    else -> Wait.FINE
}

internal fun waitLabel(minutes: Int): String = when {
    minutes < 1 -> "<1 min"
    minutes < 60 -> "$minutes min"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

private fun title(ticket: OrderTicket) = listOfNotNull("#${ticket.reference}", ticket.customerName).joinToString(" · ")

/** Flips between taking an order and the queue. Only there while the queue is switched on. */
@Composable
fun ViewSwitch(state: StationState, queue: Queue, vm: OrderViewModel, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = Brand.Brown) {
        Row(Modifier.padding(4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val attention = vm.queueOpen && state.orderNeedsAttention
            ViewTab(
                "Order",
                badge = if (attention) "!" else null,
                description = if (attention) "Order, needs attention" else "Order",
                selected = !vm.queueOpen,
                alert = true,
            ) { vm.queueOpen = false }
            ViewTab(
                "Queue",
                badge = queue.open.size.toString(),
                description = "Queue, ${plural(queue.open.size, "order")}",
                selected = vm.queueOpen,
            ) { vm.queueOpen = true }
        }
    }
}

@Composable
private fun ViewTab(
    label: String,
    badge: String?,
    description: String,
    selected: Boolean,
    alert: Boolean = false,
    onClick: () -> Unit,
) {
    val content = if (selected) Brand.Brown else Brand.Page
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(if (selected) Brand.Page else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = content, style = MaterialTheme.typography.titleMedium)
        if (badge != null) {
            Surface(shape = CircleShape, color = if (alert) Brand.ExceptionTint else Brand.Gold) {
                Text(
                    badge,
                    Modifier.padding(horizontal = 9.dp, vertical = 1.dp),
                    color = if (alert) Brand.Exception else Brand.Ink,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/** The orders still to make, from every tablet, oldest first. */
@Composable
fun QueueView(queue: Queue, state: StationState, vm: OrderViewModel) {
    val now by produceState(vm.now(), queue) {
        while (true) {
            value = vm.now()
            delay(WAIT_TICK_MS)
        }
    }
    Surface(Modifier.fillMaxSize(), color = Brand.Page) {
        BoxWithConstraints {
            val fontScale = maxOf(1f, LocalDensity.current.fontScale)
            val width = maxWidth.value / fontScale
            val columns = when {
                width >= THREE_COLUMNS_DP -> 3
                width >= TWO_COLUMNS_DP -> 2
                else -> 1
            }
            // A wide screen has the room even when large text leaves it one column.
            val stacked = columns == 1 && maxWidth.value < TWO_COLUMNS_DP
            // Where the summary would leave little room for the orders, it scrolls away with them.
            val pinned = columns > 1 && maxHeight.value / fontScale >= PINNED_SUMMARY_DP
            Column {
                if (!state.queueLive) Reconnecting()
                if (pinned || queue.open.isEmpty()) {
                    Summary(queue, state, vm, now, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), stacked = stacked)
                    HorizontalDivider()
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (queue.open.isEmpty()) {
                        NothingToMake()
                    } else {
                        // Each order goes where there is room soonest, so none is ever above an older one.
                        LazyVerticalStaggeredGrid(
                            StaggeredGridCells.Fixed(columns),
                            Modifier.fillMaxSize().testTag("queue"),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalItemSpacing = 12.dp,
                        ) {
                            // The list holds on to its first item, so an order put back above the rest would
                            // land out of sight. This one never leaves.
                            item("top", span = StaggeredGridItemSpan.FullLine) {
                                if (pinned) {
                                    Spacer(Modifier.height(4.dp))
                                } else {
                                    Summary(queue, state, vm, now, Modifier.padding(top = 10.dp), stacked = stacked)
                                }
                            }
                            items(queue.open, key = { it.ticket.id }) { order ->
                                OrderCard(
                                    order,
                                    now,
                                    canFinish = state.queueLive && order.ticket.id !in state.finishing,
                                    modifier = Modifier.animateItem(),
                                ) { vm.removing { vm.station.markDone(listOf(order)) } }
                            }
                        }
                    }
                }
                if (queue.done.isNotEmpty()) RecentlyDone(queue.done, state.queueLive) { vm.station.reopen(listOf(it)) }
            }
        }
    }
}

@Composable
private fun Reconnecting() {
    Text(
        "Reconnecting to the station… This list may be out of date.",
        Modifier
            .fillMaxWidth()
            .background(Brand.ExceptionTint)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = Brand.Exception,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
    )
}

/** What there is to make. [stacked] puts the button under it, for a narrow screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Summary(
    queue: Queue,
    state: StationState,
    vm: OrderViewModel,
    now: Long,
    modifier: Modifier,
    stacked: Boolean,
) {
    val counts = sortedByCount(tacosByProtein(queue.open.flatMap { it.ticket.plates }))
    val totals: @Composable (Modifier) -> Unit = { size ->
        FlowRow(
            size.testTag("queue-summary"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${plural(queue.open.size, "order")} · ${plural(counts.sumOf { it.count }, "taco")} to make",
                Modifier.padding(end = 4.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            counts.forEach {
                Surface(shape = MaterialTheme.shapes.large, color = Brand.GoldTint) {
                    Text(
                        "${it.count} ${it.protein}",
                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            queue.open.minOfOrNull { it.ticket.createdAtMillis }?.let { oldest ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Longest wait", color = Brand.BrownMuted)
                    WaitBadge(minutesWaited(oldest, now))
                }
            }
        }
    }
    val allDone: @Composable (Modifier) -> Unit = { size ->
        SecondaryButton(
            "Mark all done",
            onClick = { vm.confirmation = Confirmation.AllDone(queue.open) },
            enabled = state.queueLive && queue.open.isNotEmpty(),
            modifier = size,
        )
    }
    if (stacked) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            totals(Modifier.fillMaxWidth())
            allDone(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            totals(Modifier.weight(1f))
            allDone(Modifier)
        }
    }
}

/** The minutes are always written out, so the color is never the only sign. */
@Composable
private fun WaitBadge(minutes: Int) {
    val wait = waitOf(minutes)
    Surface(shape = MaterialTheme.shapes.large, color = wait.fill) {
        Text(
            waitLabel(minutes),
            Modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .semantics { contentDescription = "Waiting ${waitLabel(minutes)}" },
            color = wait.text,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
        )
    }
}

@Composable
private fun NothingToMake() {
    Column(
        Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Heading("Nothing to make")
        Text("New orders show up here on their own, from every device.", color = Brand.BrownMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun OrderCard(order: SavedOrder, now: Long, canFinish: Boolean, modifier: Modifier, onDone: () -> Unit) {
    val ticket = order.ticket
    val multi = ticket.plates.size > 1
    SectionCard(modifier.testTag("queue-${ticket.reference}")) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title(ticket), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Text(
                    TIME.format(Instant.ofEpochMilli(ticket.createdAtMillis).atOffset(ZoneOffset.ofTotalSeconds(ticket.utcOffsetSeconds))) +
                        " · ${plural(ticket.tacoCount, "taco")}",
                    color = Brand.BrownMuted,
                )
            }
            WaitBadge(minutesWaited(ticket.createdAtMillis, now))
        }
        // One still printing has no result yet, which is no problem.
        if (order.attempts.lastOrNull()?.status != null) {
            printProblem(order)?.let {
                Text(it, color = Brand.Exception, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
        ticket.plates.forEachIndexed { index, plate ->
            if (index > 0) HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (multi) Text("Plate ${index + 1}", style = MaterialTheme.typography.titleSmall, color = Brand.BrownMuted)
                plate.lines.forEach { line ->
                    Text("${line.quantity} ${line.protein}", style = MaterialTheme.typography.titleLarge)
                    toppingNote(line.without).ifEmpty { null }?.let {
                        Text(
                            it,
                            Modifier.padding(start = 20.dp),
                            color = Brand.Exception,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (plate.sides.isNotEmpty()) {
                    Text("Sides: ${plate.sides.joinToString(" + ")}", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        PrimaryButton(
            "Done",
            onClick = onDone,
            enabled = canFinish,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Order #${ticket.reference} done" },
        )
    }
}

/** The last few finished, newest first, in one row along the bottom that scrolls sideways. */
@Composable
private fun RecentlyDone(done: List<SavedOrder>, canReopen: Boolean, onReopen: (String) -> Unit) {
    val row = rememberLazyListState()
    // Whatever was just finished is the one most likely to be taken back.
    LaunchedEffect(done.first().ticket.id) { if (!row.isScrollInProgress) row.animateScrollToItem(0) }
    Surface(Modifier.fillMaxWidth(), color = Brand.Tan) {
        LazyRow(
            Modifier.testTag("recently-done"),
            state = row,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Also what the row holds on to, so a newly finished order shows beside it.
            item("title") {
                Text(
                    "RECENTLY DONE",
                    Modifier.semantics {
                        heading()
                        contentDescription = "Recently done"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.26.em,
                )
            }
            items(done, key = { it.ticket.id }) { order ->
                DoneOrder(order.ticket, canReopen, Modifier.animateItem()) { onReopen(order.ticket.id) }
            }
        }
    }
}

@Composable
private fun DoneOrder(ticket: OrderTicket, canReopen: Boolean, modifier: Modifier, onReopen: () -> Unit) {
    Surface(modifier, shape = CircleShape, color = Brand.Page) {
        Row(Modifier.padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("#${ticket.reference}", style = MaterialTheme.typography.titleMedium)
            Text(
                listOfNotNull(ticket.customerName, plural(ticket.tacoCount, "taco")).joinToString(" · "),
                Modifier.padding(start = 8.dp).widthIn(max = 220.dp),
                color = Brand.BrownMuted,
                maxLines = 1,
                // The taco count matters less than the start of a long name.
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = onReopen,
                enabled = canReopen,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = "Undo done for #${ticket.reference}" },
            ) {
                Text(
                    "UNDO",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.18.em,
                    textDecoration = TextDecoration.Underline,
                )
            }
        }
    }
}
