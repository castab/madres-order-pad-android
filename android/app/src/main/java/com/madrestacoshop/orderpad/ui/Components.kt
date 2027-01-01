package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.ui.theme.Brand

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    color: Color = Brand.Card,
    borderColor: Color = Brand.Tan,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = color,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

/** A group's name with a short hint beside it, wrapping when text is large. */
@Composable
fun LabelRow(label: String, hint: String) {
    Column {
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = Brand.BrownMuted)
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 56.dp), enabled = enabled) {
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val color = if (danger) Brand.Exception else Brand.Brown
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        border = BorderStroke(1.dp, if (enabled) color.copy(alpha = 0.6f) else Brand.Tan),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

enum class Mark { ON, OFF, MIXED, ADD }

/** A topping or side. The symbol and border carry the state, not color alone. */
@Composable
fun MarkedToggle(
    label: String,
    mark: Mark,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    note: String? = null,
) {
    val (symbol, description) = when (mark) {
        Mark.ON -> "✓" to "On"
        Mark.OFF -> "✕" to "Left off"
        Mark.MIXED -> "−" to "On some tacos"
        Mark.ADD -> "+" to "Not added"
    }
    val fill = when (mark) {
        Mark.ON -> Brand.BrownSelected
        Mark.OFF -> Brand.ExceptionTint
        Mark.MIXED -> Brand.GoldTint
        Mark.ADD -> Brand.Card
    }
    val content = when (mark) {
        Mark.ON -> Brand.Page
        Mark.OFF -> Brand.Exception
        else -> Brand.Brown
    }
    Surface(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(MaterialTheme.shapes.medium)
            .toggleable(value = mark == Mark.ON, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            .semantics { stateDescription = description },
        shape = MaterialTheme.shapes.medium,
        color = fill,
        contentColor = content,
        border = BorderStroke(if (mark == Mark.OFF) 2.dp else 1.dp, if (mark == Mark.OFF) Brand.Exception else Brand.BrownLine),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(symbol, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Column {
                Text(label, style = MaterialTheme.typography.titleSmall)
                if (note != null) Text(note, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Equal-width cells in rows; [columnsFor] picks the count from the width available. */
@Composable
fun <T> Grid(
    items: List<T>,
    columnsFor: (Dp) -> Int,
    modifier: Modifier = Modifier,
    spacing: Dp = 10.dp,
    cell: @Composable (T, Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = columnsFor(maxWidth).coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
            items.chunked(columns).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    row.forEach { cell(it, Modifier.weight(1f).fillMaxHeight()) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Width, in dp per unit of font scale, that a name or a field needs to share its row with buttons. */
private const val BESIDE_DP = 360

/** [side] at the end of [main]'s row, or under it where that would squeeze [main]. */
@Composable
fun BesideOrBelow(main: @Composable (Modifier) -> Unit, side: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth.value / maxOf(1f, LocalDensity.current.fontScale) >= BESIDE_DP) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                main(Modifier.weight(1f))
                side()
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                main(Modifier.fillMaxWidth())
                Row(Modifier.align(Alignment.End)) { side() }
            }
        }
    }
}

/** Height, in dp, of a screen that has none to spare: a phone held sideways. */
internal const val SHORT_PANEL_DP = 480

/** A panel over the order, for what isn't part of taking one. The order stays as it was. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PanelDialog(title: String, subtitle: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // Laid out around the keyboard, which would otherwise push the title and close button off the top.
    val properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    Dialog(onDismissRequest = onClose, properties = properties) {
        // A phone held sideways has no height to spare around the panel.
        val short = LocalConfiguration.current.screenHeightDp < SHORT_PANEL_DP
        Surface(
            Modifier
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = if (short) 4.dp else 16.dp)
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .fillMaxHeight(if (short) 1f else 0.9f),
            shape = MaterialTheme.shapes.extraLarge,
            color = Brand.Card,
        ) {
            Column {
                // Above the keyboard there is then only room for the field being typed in.
                if (!(short && WindowInsets.isImeVisible)) {
                    Row(
                        Modifier.padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Heading(title)
                            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Brand.BrownMuted)
                        }
                        IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_close), "Close ${title.lowercase()}")
                        }
                    }
                }
                content()
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancel",
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        // Large text on a phone held sideways can need more height than there is.
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(confirmLabel, color = if (danger) Brand.Exception else Brand.Brown)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(dismissLabel) }
        },
    )
}
