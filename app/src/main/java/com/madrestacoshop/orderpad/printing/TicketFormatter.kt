package com.madrestacoshop.orderpad.printing

import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.refuse
import com.madrestacoshop.orderpad.domain.tacosByProtein
import com.madrestacoshop.orderpad.domain.toppingNote
import com.madrestacoshop.orderpad.domain.totalTacos
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

object TicketFormatter {
    const val SHOP = "MADRES TACO SHOP"
    const val REPRINT_WARNING = "Check for the first copy before building"
    const val PICKUP_LINE = "Keep this slip to pick up your order"
    const val DEFAULT_TOPPINGS = "CON TODO"
    const val NO_SIDES = "NO SIDES"
    const val TEST_BANNER = "TEST — DO NOT PREPARE"

    private val time = DateTimeFormatter.ofPattern("EEE MM/dd h:mm a", Locale.US)

    /** The local time at the moment of submission, e.g. "THU 12/23 3:05 PM". */
    fun localTime(createdAtMillis: Long, utcOffsetSeconds: Int): String =
        time.format(Instant.ofEpochMilli(createdAtMillis).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetSeconds)))
            .uppercase(Locale.US)

    /** The whole job: the optional pickup slip first, then the prep ticket. */
    fun job(ticket: OrderTicket, reprint: Boolean, customerCopy: Boolean): PaperJob {
        val paper = Writer()
        if (customerCopy) customerSlip(paper, ticket)
        prepTicket(paper, ticket, reprint)
        return paper.build()
    }

    /**
     * Refuses a ticket whose longest form (reprint banner and pickup slip) would
     * exceed the paper limits. Cooking instructions are never truncated.
     */
    fun requirePrintable(ticket: OrderTicket) {
        val worst = job(ticket, reprint = true, customerCopy = true)
        if (worst.lines.size > PaperJob.MAX_LINES) {
            refuse("Ticket exceeds the ${PaperJob.MAX_LINES}-line length limit. Remove a taco line or plate before printing.")
        }
        if (worst.estimatedMm > PaperJob.MAX_MM) {
            refuse("Ticket exceeds the ${PaperJob.MAX_MM} mm receipt length limit. Remove a taco line or plate before printing.")
        }
    }

    /** A clearly marked slip that is not an order. */
    fun testSlip(createdAtMillis: Long, utcOffsetSeconds: Int): PaperJob {
        val paper = Writer()
        paper.inverseBanner(TEST_BANNER, widthScale = 1, heightScale = 2)
        paper.line("PRINTER CHECK - NOT AN ORDER", bold = true, align = PaperAlign.CENTER)
        paper.line(localTime(createdAtMillis, utcOffsetSeconds), align = PaperAlign.CENTER)
        paper.rule('-')
        paper.line("Accents: José Muñoz Peña ¿Qué? ¡Sí!")
        paper.line("Font A, 42 columns:")
        paper.line("123456789012345678901234567890123456789012")
        paper.line("Font B, 56 columns:", font = PaperFont.B)
        paper.line("12345678901234567890123456789012345678901234567890123456", font = PaperFont.B)
        paper.line("2 ASADA", bold = true, widthScale = 2, heightScale = 2)
        paper.line("NO ONION", bold = true, heightScale = 2)
        paper.rule('=')
        paper.inverseBanner(TEST_BANNER, widthScale = 1, heightScale = 1)
        paper.cut(compact = false)
        return paper.build()
    }

    private fun tacos(n: Int) = if (n == 1) "1 TACO" else "$n TACOS"
    private fun plates(n: Int) = if (n == 1) "1 PLATE" else "$n PLATES"

    /** Who and which order, never the build. */
    private fun customerSlip(paper: Writer, ticket: OrderTicket) {
        val whenPrinted = localTime(ticket.createdAtMillis, ticket.utcOffsetSeconds)
        paper.split(SHOP, whenPrinted, font = PaperFont.B, bold = true)
        val reference = "#${ticket.reference}"
        val name = ticket.customerName?.let { PrinterText.sanitize(it).uppercase() }?.ifBlank { null }
        val combined = if (name != null) "$reference $name" else reference
        if (combined.codePointCount(0, combined.length) <= PaperFont.A.columns / 2) {
            paper.line(combined, bold = true, widthScale = 2, heightScale = 2, align = PaperAlign.CENTER)
        } else {
            paper.line(reference, bold = true, widthScale = 2, heightScale = 2, align = PaperAlign.CENTER)
            if (name != null) paper.line(name, bold = true, heightScale = 2, align = PaperAlign.CENTER)
        }
        val summary = listOfNotNull(
            tacos(totalTacos(ticket.plates)),
            plates(ticket.plates.size).takeIf { ticket.plates.size > 1 },
        ).joinToString(" · ")
        paper.line(summary, bold = true, align = PaperAlign.CENTER)
        paper.line(PICKUP_LINE, font = PaperFont.B, align = PaperAlign.CENTER)
        paper.cut(compact = true)
    }

    private fun prepTicket(paper: Writer, ticket: OrderTicket, reprint: Boolean) {
        if (reprint) {
            paper.inverseBanner("REPRINT", widthScale = 2, heightScale = 2)
            paper.inverseBanner(REPRINT_WARNING, font = PaperFont.B)
            paper.blank()
        }
        paper.split("PREP TICKET", localTime(ticket.createdAtMillis, ticket.utcOffsetSeconds), bold = true)

        val reference = "#${ticket.reference}"
        val scale = (PaperFont.A.columns / reference.length).coerceIn(1, 3)
        paper.line(reference, bold = true, widthScale = scale, heightScale = scale)
        ticket.customerName?.let { name ->
            val printable = PrinterText.sanitize(name).uppercase()
            if (printable.isNotBlank()) paper.line(printable, bold = true, widthScale = 2, heightScale = 2)
        }

        val multi = ticket.plates.size > 1
        val total = totalTacos(ticket.plates)
        paper.rule('-', bold = true)
        paper.line(
            if (multi) "${tacos(total)} | ${plates(ticket.plates.size)}" else tacos(total),
            bold = true,
            heightScale = 2,
        )
        paper.rule('-', bold = true)
        paper.line(
            tacosByProtein(ticket.plates).joinToString(" · ") { "${it.count} ${it.protein.uppercase()}" },
            bold = true,
        )
        paper.rule('=', bold = true)

        ticket.plates.forEachIndexed { index, plate ->
            if (multi) {
                paper.inverseBanner("PLATE ${index + 1} OF ${ticket.plates.size} · ${tacos(plate.tacoCount)}")
            }
            plateBody(paper, plate)
            if (index == ticket.plates.lastIndex) paper.rule('=', bold = true) else paper.line("- ".repeat(21).trim())
        }

        paper.line("END OF TICKET", bold = true, align = PaperAlign.CENTER)
        paper.line("Ticket ID: ${ticket.id}", font = PaperFont.B, align = PaperAlign.CENTER)
        paper.cut(compact = false)
    }

    private fun plateBody(paper: Writer, plate: Plate) {
        if (plate.sides.isEmpty()) {
            paper.line(NO_SIDES)
        } else {
            paper.hanging("SIDES: ", plate.sides.joinToString(" + ") { it.uppercase() }, bold = true)
        }
        paper.rule('-')
        for (taco in plate.lines) {
            paper.quantityLine(taco.quantity, taco.protein.uppercase())
            val note = toppingNote(taco.without).uppercase()
            if (note.isEmpty()) {
                paper.hanging("        ", DEFAULT_TOPPINGS, font = PaperFont.B)
            } else {
                // Exceptions print bold and double-height so they stand out on the grill.
                paper.hanging("      ", note, bold = true, heightScale = 2)
            }
            paper.blank()
        }
    }

    /** Collects printable lines, wrapping each to the columns its size allows. */
    private class Writer {
        private val elements = mutableListOf<PaperElement>()

        fun build() = PaperJob(elements.toList())

        fun blank() {
            elements.add(PaperLine())
        }

        fun cut(compact: Boolean) {
            elements.add(PaperCut(compact))
        }

        fun rule(char: Char, bold: Boolean = false) {
            elements.add(PaperLine(listOf(Run(char.toString().repeat(PaperFont.A.columns), bold = bold))))
        }

        fun line(
            value: String,
            font: PaperFont = PaperFont.A,
            bold: Boolean = false,
            widthScale: Int = 1,
            heightScale: Int = 1,
            align: PaperAlign = PaperAlign.LEFT,
        ) {
            PrinterText.wrap(PrinterText.sanitize(value), font.columns / widthScale).forEach {
                elements.add(PaperLine(listOf(Run(it, bold = bold)), font, widthScale, heightScale, align))
            }
        }

        /** [value] wrapped beside [prefix], with later rows indented under it. */
        fun hanging(
            prefix: String,
            value: String,
            font: PaperFont = PaperFont.A,
            bold: Boolean = false,
            heightScale: Int = 1,
        ) {
            val rows = PrinterText.wrap(PrinterText.sanitize(value), font.columns - prefix.length)
            rows.forEachIndexed { index, row ->
                val lead = if (index == 0) prefix else " ".repeat(prefix.length)
                elements.add(PaperLine(listOf(Run(lead + row, bold = bold)), font, 1, heightScale))
            }
        }

        /** An inverse quantity tag followed by a large protein name. */
        fun quantityLine(quantity: Int, protein: String) {
            val tag = " $quantity "
            val columns = PaperFont.A.columns / 2
            val rows = PrinterText.wrap(PrinterText.sanitize(protein), columns - tag.length - 1)
            rows.forEachIndexed { index, row ->
                val runs = if (index == 0) {
                    listOf(Run(tag, bold = true, inverse = true), Run(" $row", bold = true))
                } else {
                    listOf(Run(" ".repeat(tag.length + 1) + row, bold = true))
                }
                elements.add(PaperLine(runs, widthScale = 2, heightScale = 2))
            }
        }

        /** A full-width white-on-black band. */
        fun inverseBanner(value: String, font: PaperFont = PaperFont.A, widthScale: Int = 1, heightScale: Int = 1) {
            val columns = font.columns / widthScale
            PrinterText.wrap(PrinterText.sanitize(value), columns).forEach { row ->
                val space = columns - row.codePointCount(0, row.length)
                val padded = " ".repeat(space / 2) + row + " ".repeat(space - space / 2)
                elements.add(
                    PaperLine(listOf(Run(padded, bold = true, inverse = true)), font, widthScale, heightScale, PaperAlign.CENTER),
                )
            }
        }

        /** [left] and [right] on one row when they fit, else on their own rows. */
        fun split(left: String, right: String, font: PaperFont = PaperFont.A, bold: Boolean = false) {
            val gap = font.columns - left.length - right.length
            if (gap >= 1) {
                elements.add(PaperLine(listOf(Run(left + " ".repeat(gap) + right, bold = bold)), font))
            } else {
                line(left, font = font, bold = bold)
                line(right, font = font, bold = bold)
            }
        }
    }
}
