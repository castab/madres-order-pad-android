package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.printing.PaperAlign
import com.madrestacoshop.orderpad.printing.PaperCut
import com.madrestacoshop.orderpad.printing.PaperFont
import com.madrestacoshop.orderpad.printing.PaperJob
import com.madrestacoshop.orderpad.printing.PaperLine
import com.madrestacoshop.orderpad.ui.theme.Brand

private const val PROBE = "000000000000000000000000000000000000000000" // 42 columns

/** Draws the same [PaperJob] that is encoded for the printer. */
@Composable
fun PaperPreview(job: PaperJob, label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        color = Color.White,
        contentColor = Color.Black,
        border = BorderStroke(1.dp, Brand.Tan),
    ) {
        BoxWithConstraints(Modifier.padding(10.dp)) {
            // Fit 42 columns to the width, whatever the system font size.
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val probeSize = with(density) { 10.dp.toSp() }
            val probe = measurer.measure(PROBE, TextStyle(fontFamily = FontFamily.Monospace, fontSize = probeSize))
            val available = with(density) { maxWidth.toPx() }
            val base = (10f * available / probe.size.width * 0.99f).coerceAtMost(16f)
            Column(Modifier.fillMaxWidth()) {
                job.elements.forEach { element ->
                    when (element) {
                        is PaperCut -> Text(
                            "✂ - - - - - partial cut - - - - -",
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            color = Brand.GoldDark,
                            textAlign = TextAlign.Center,
                        )
                        is PaperLine -> PreviewLine(element, base)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewLine(line: PaperLine, baseDp: Float) {
    val fontDp = baseDp * if (line.font == PaperFont.B) PaperFont.A.columns / PaperFont.B.columns.toFloat() else 1f
    val size = with(LocalDensity.current) { (fontDp * line.heightScale).dp.toSp() }
    val text = buildAnnotatedString {
        if (line.runs.isEmpty()) append(" ")
        line.runs.forEach { run ->
            withStyle(
                SpanStyle(
                    fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                    color = if (run.inverse) Color.White else Color.Black,
                    background = if (run.inverse) Color.Black else Color.Unspecified,
                ),
            ) { append(run.text) }
        }
    }
    Text(
        text,
        Modifier.fillMaxWidth(),
        fontFamily = FontFamily.Monospace,
        fontSize = size,
        lineHeight = size * 1.25f,
        textAlign = if (line.align == PaperAlign.CENTER) TextAlign.Center else TextAlign.Start,
        softWrap = false,
        style = TextStyle(textGeometricTransform = TextGeometricTransform(scaleX = line.widthScale / line.heightScale.toFloat())),
    )
}
