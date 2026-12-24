package com.madrestacoshop.orderpad.printing

import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.domain.TacoLine
import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.domain.allToppings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The handoff's worked example. */
private val worked = OrderTicket(
    id = "6f1d2c3b-0000-4000-8000-000000000043",
    number = 43,
    createdAtMillis = 1_797_805_500_000,
    zoneId = "America/Chicago",
    utcOffsetSeconds = -6 * 3600,
    customerName = "José",
    plates = listOf(
        Plate(
            lines = listOf(TacoLine("Asada", 2), TacoLine("Asada", 1, listOf(Topping.ONION))),
            sides = listOf("Grilled onions"),
        ),
        Plate(lines = listOf(TacoLine("Chicken", 2, allToppings))),
    ),
)

private fun PaperJob.slips(): List<List<PaperLine>> {
    val slips = mutableListOf<MutableList<PaperLine>>(mutableListOf())
    elements.forEach {
        when (it) {
            is PaperLine -> slips.last().add(it)
            is PaperCut -> slips.add(mutableListOf())
        }
    }
    assertTrue("job ends with a cut", slips.removeAt(slips.lastIndex).isEmpty())
    return slips
}

private fun List<PaperLine>.textLines() = map { it.text.trim() }.filter { it.isNotEmpty() }

private fun assertInOrder(lines: List<String>, vararg expected: String) {
    var from = 0
    expected.forEach { wanted ->
        val index = lines.drop(from).indexOfFirst { it == wanted }
        assertTrue("missing “$wanted” after line $from in:\n${lines.joinToString("\n")}", index >= 0)
        from += index + 1
    }
}

class TicketFormatterTest {
    @Test
    fun `worked example prints the pickup slip then the prep ticket with two cuts`() {
        val job = TicketFormatter.job(worked, reprint = false, customerCopy = true)
        assertEquals(2, job.cuts)
        val (slip, prep) = job.slips()

        assertTrue(slip.textLines().first().startsWith("MADRES TACO SHOP"))
        assertTrue(slip.textLines().first().endsWith("SUN 12/20 4:25 PM"))
        assertInOrder(
            slip.textLines(),
            "#0043 JOSÉ",
            "5 TACOS · 2 PLATES",
            "Keep this slip to pick up your order",
        )
        assertFalse("the slip has no build details", slip.textLines().any { "ASADA" in it || "ONION" in it })

        assertInOrder(
            prep.textLines(),
            "#0043",
            "JOSÉ",
            "5 TACOS | 2 PLATES",
            "3 ASADA · 2 CHICKEN",
            "PLATE 1 OF 2 · 3 TACOS",
            "SIDES: GRILLED ONIONS",
            "2  ASADA",
            "CON TODO",
            "1  ASADA",
            "NO ONION",
            "PLATE 2 OF 2 · 2 TACOS",
            "NO SIDES",
            "2  CHICKEN",
            "PLAIN",
            "END OF TICKET",
            "Ticket ID: ${worked.id}",
        )
        assertFalse(prep.textLines().any { it == "REPRINT" })
    }

    @Test
    fun `exceptions are bold and taller than the standard note`() {
        val lines = TicketFormatter.job(worked, reprint = false, customerCopy = false).lines
        val exception = lines.first { it.text.trim() == "NO ONION" }
        val standard = lines.first { it.text.trim() == "CON TODO" }
        assertEquals(2, exception.heightScale)
        assertTrue(exception.runs.all { it.bold })
        assertEquals(PaperFont.B, standard.font)
        val banner = lines.first { it.text.contains("PLATE 1 OF 2") }
        assertTrue(banner.runs.single().inverse)
    }

    @Test
    fun `a reprint without a copy is one cut with the warning first`() {
        val job = TicketFormatter.job(worked, reprint = true, customerCopy = false)
        assertEquals(1, job.cuts)
        assertInOrder(
            job.lines.textLines(),
            "REPRINT",
            "Check for the first copy before building",
            "#0043",
            "Ticket ID: ${worked.id}",
        )
        assertTrue(job.lines.first().runs.single().inverse)
    }

    @Test
    fun `an unnamed single taco shows its number once and no plate heading`() {
        val ticket = worked.copy(customerName = null, plates = listOf(Plate(listOf(TacoLine("Asada", 1)))))
        val lines = TicketFormatter.job(ticket, reprint = false, customerCopy = false).lines.textLines()
        assertEquals(1, lines.count { "0043" in it && "Ticket ID" !in it })
        assertTrue("1 TACO" in lines)
        assertFalse(lines.any { it.startsWith("PLATE") })
        assertFalse(lines.any { "Order #" in it })
    }

    @Test
    fun `local time comes from the stored offset`() {
        assertEquals("SUN 12/20 4:25 PM", TicketFormatter.localTime(1_797_805_500_000, -6 * 3600))
    }

    @Test
    fun `no line exceeds the columns its size allows`() {
        val long = worked.copy(
            number = 1_234_567,
            customerName = "Maximiliano Alejandro de la Santísima Trinidad Fernández-Villalobos Peñaranda XY",
            plates = listOf(
                Plate(
                    lines = listOf(TacoLine("A".repeat(40), 50, listOf(Topping.CILANTRO, Topping.ONION))),
                    sides = listOf("Q".repeat(40), "Very long grilled vegetables of the day"),
                ),
            ),
        )
        val job = TicketFormatter.job(long, reprint = true, customerCopy = true)
        job.lines.forEach {
            val columns = it.font.columns / it.widthScale
            assertTrue("“${it.text}” is wider than $columns", it.text.codePointCount(0, it.text.length) <= columns)
        }
        // Nothing is truncated.
        assertEquals(40, job.text.count { it == 'Q' })
    }

    @Test
    fun `an oversized ticket is refused rather than truncated`() {
        val lines = (1..30).map { TacoLine("Protein number $it with a long name".take(40), 1) }
        val huge = worked.copy(plates = (1..20).map { Plate(lines, listOf("S".repeat(40))) })
        assertThrows(RuleViolation::class.java) { TicketFormatter.requirePrintable(huge) }
        TicketFormatter.requirePrintable(worked)
    }

    @Test
    fun `the largest ordinary order fits`() {
        val plates = (1..20).map { Plate(listOf(TacoLine("Asada", 5, listOf(Topping.ONION)))) }
        TicketFormatter.requirePrintable(worked.copy(plates = plates))
    }

    @Test
    fun `control bytes in names never reach the printer`() {
        val hostile = worked.copy(
            customerName = "A\u001B@\u001DV\u0000B",
            plates = listOf(Plate(listOf(TacoLine("Asa\u0010\u0004da", 1)))),
        )
        val job = TicketFormatter.job(hostile, reprint = false, customerCopy = false)
        assertTrue(job.lines.all { line -> line.text.none { it.isISOControl() } })
        assertTrue("A@VB" in job.text)
        assertTrue("ASADA" in job.text)
    }

    @Test
    fun `accented names print as single code page bytes`() {
        assertArrayEquals(
            byteArrayOf('J'.code.toByte(), 'o'.code.toByte(), 's'.code.toByte(), 0xE9.toByte()),
            PrinterText.encode(PrinterText.sanitize("José")),
        )
        assertArrayEquals(
            byteArrayOf('M'.code.toByte(), 'u'.code.toByte(), 0xF1.toByte(), 'o'.code.toByte(), 'z'.code.toByte()),
            PrinterText.encode(PrinterText.sanitize("Mun\u0303oz")),
        )
    }

    @Test
    fun `unprintable characters are replaced predictably`() {
        assertEquals("'a' \"b\" - ... ?", PrinterText.sanitize("\u2018a\u2019 \u201Cb\u201D \u2014 \u2026 😀"))
        assertEquals("o", PrinterText.sanitize("ő"))
        assertEquals("ab", PrinterText.sanitize("a\u200Bb"))
    }

    @Test
    fun `the test slip says not to prepare it and has no order number`() {
        val job = TicketFormatter.testSlip(worked.createdAtMillis, worked.utcOffsetSeconds)
        assertEquals(1, job.cuts)
        assertTrue(job.text.contains("TEST - DO NOT PREPARE"))
        assertFalse(job.text.contains("#0"))
    }
}
