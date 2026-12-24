package com.madrestacoshop.orderpad.printing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The logical paper: exactly what the preview shows and the printer receives.
 * Columns assume 80 mm paper on a TM-T88V (512 dots at 180 dpi).
 */

@Serializable
enum class PaperFont(val columns: Int, val heightDots: Int) {
    A(42, 24),
    B(56, 17),
}

@Serializable
enum class PaperAlign { LEFT, CENTER }

@Serializable
data class Run(val text: String, val bold: Boolean = false, val inverse: Boolean = false)

@Serializable
sealed interface PaperElement

@Serializable
@SerialName("line")
data class PaperLine(
    val runs: List<Run> = emptyList(),
    val font: PaperFont = PaperFont.A,
    val widthScale: Int = 1,
    val heightScale: Int = 1,
    val align: PaperAlign = PaperAlign.LEFT,
) : PaperElement {
    val text: String get() = runs.joinToString("") { it.text }

    /** Dots this line advances the paper, at the default 30-dot line spacing. */
    val advanceDots: Int get() = maxOf(LINE_SPACING_DOTS, font.heightDots * heightScale)

    companion object {
        const val LINE_SPACING_DOTS = 30
    }
}

/** A partial cut. [compact] leaves less margin under the customer slip. */
@Serializable
@SerialName("cut")
data class PaperCut(val compact: Boolean) : PaperElement

@Serializable
data class PaperJob(val elements: List<PaperElement>) {
    val lines: List<PaperLine> get() = elements.filterIsInstance<PaperLine>()
    val cuts: Int get() = elements.count { it is PaperCut }

    /** Plain text of the whole job, for previews and assertions. */
    val text: String get() = lines.joinToString("\n") { it.text }

    /** Rough paper length, including the feed to the cutter. */
    val estimatedMm: Int
        get() {
            val dots = lines.sumOf { it.advanceDots } + cuts * CUT_DOTS
            return Math.ceil(dots / DOTS_PER_MM).toInt()
        }

    companion object {
        const val DOTS_PER_MM = 180.0 / 25.4
        private const val CUT_DOTS = 150
        const val MAX_LINES = 300
        const val MAX_MM = 2000
    }
}
