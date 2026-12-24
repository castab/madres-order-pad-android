package com.madrestacoshop.orderpad.golden

import com.madrestacoshop.orderpad.domain.ChoiceCategory
import com.madrestacoshop.orderpad.domain.Menu
import com.madrestacoshop.orderpad.domain.OrderDraft
import com.madrestacoshop.orderpad.domain.OrderTicket
import com.madrestacoshop.orderpad.domain.Plate
import com.madrestacoshop.orderpad.domain.RuleViolation
import com.madrestacoshop.orderpad.domain.TacoLine
import com.madrestacoshop.orderpad.domain.Topping
import com.madrestacoshop.orderpad.domain.allToppings
import com.madrestacoshop.orderpad.domain.businessDayStart
import com.madrestacoshop.orderpad.domain.cleanCustomerName
import com.madrestacoshop.orderpad.domain.orderedBy
import com.madrestacoshop.orderpad.domain.parseChoiceName
import com.madrestacoshop.orderpad.domain.printablePlates
import com.madrestacoshop.orderpad.domain.submittedCustomerName
import com.madrestacoshop.orderpad.domain.tallyOf
import com.madrestacoshop.orderpad.domain.toppingNote
import com.madrestacoshop.orderpad.domain.typedCustomerName
import com.madrestacoshop.orderpad.printing.EscPos
import com.madrestacoshop.orderpad.printing.HardwareStatus
import com.madrestacoshop.orderpad.printing.PaperFont
import com.madrestacoshop.orderpad.printing.PaperJob
import com.madrestacoshop.orderpad.printing.PrinterText
import com.madrestacoshop.orderpad.printing.TicketFormatter
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/*
 * Writes what the Kotlin implementation does, so the Go station can be held to
 * the same behaviour byte for byte. Output goes to app/build/golden.
 */

private val json = Json {
    encodeDefaults = true
    prettyPrint = true
}

private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

private fun <T> encode(serializer: kotlinx.serialization.KSerializer<T>, value: T): JsonElement =
    json.encodeToJsonElement(serializer, value)

private fun paper(job: PaperJob): JsonObject = buildJsonObject {
    put("job", encode(PaperJob.serializer(), job))
    put("escpos", Base64.getEncoder().encodeToString(EscPos.encode(job)))
    put("estimatedMm", job.estimatedMm)
}

private fun ticket(
    number: Long = 43,
    name: String? = "José",
    createdAtMillis: Long = 1_797_805_500_000,
    offset: Int = -6 * 3600,
    plates: List<Plate>,
) = OrderTicket(
    id = "6f1d2c3b-0000-4000-8000-000000000043",
    number = number,
    createdAtMillis = createdAtMillis,
    zoneId = "America/Chicago",
    utcOffsetSeconds = offset,
    customerName = name,
    plates = plates,
)

private val workedPlates = listOf(
    Plate(
        lines = listOf(TacoLine("Asada", 2), TacoLine("Asada", 1, listOf(Topping.ONION))),
        sides = listOf("Grilled onions"),
    ),
    Plate(lines = listOf(TacoLine("Chicken", 2, allToppings))),
)

private val single = listOf(Plate(listOf(TacoLine("Asada", 1))))

private val longPlates = listOf(
    Plate(
        lines = listOf(TacoLine("A".repeat(40), 50, listOf(Topping.CILANTRO, Topping.ONION))),
        sides = listOf("Q".repeat(40), "Very long grilled vegetables of the day"),
    ),
)

private data class Order(val name: String, val ticket: OrderTicket, val reprint: Boolean, val customerCopy: Boolean)

private fun orderCases(): List<Order> {
    val worked = ticket(plates = workedPlates)
    return listOf(
        Order("worked example with copy", worked, false, true),
        Order("worked reprint", worked, true, false),
        Order("worked reprint with copy", worked, true, true),
        Order("unnamed single taco", ticket(name = null, plates = single), false, true),
        Order(
            "long name and long choices",
            ticket(
                number = 1_234_567,
                name = "Maximiliano Alejandro de la Santísima Trinidad Fernández-Villalobos Peñaranda XY",
                plates = longPlates,
            ),
            true,
            true,
        ),
        Order(
            "hostile control bytes",
            ticket(name = "A\u001B@\u001DV\u0000B", plates = listOf(Plate(listOf(TacoLine("Asa\u0010\u0004da", 1))))),
            false,
            false,
        ),
        Order("unusual characters", ticket(name = "Zoë “Ňandú” — 😀 Łukasz ő œ € ﬁ", plates = single), false, true),
        Order("name that leaves the slip line", ticket(name = "Guadalupe Hernández", plates = single), false, true),
        Order(
            "midnight with a long reference",
            ticket(number = 12_345_678_901_234_567, createdAtMillis = 1_797_832_800_000, plates = single),
            false,
            true,
        ),
        Order("noon east of Greenwich", ticket(createdAtMillis = 1_797_760_800_000, offset = 5 * 3600 + 1800, plates = single), false, true),
        Order(
            "many plates",
            ticket(
                name = "Ana",
                plates = (1..20).map {
                    Plate(listOf(TacoLine("Adobada", 5, listOf(Topping.ONION, Topping.CABBAGE).sorted())), listOf("Grilled peppers"))
                },
            ),
            false,
            true,
        ),
        Order(
            "wrapping words",
            ticket(
                plates = listOf(
                    Plate(
                        lines = listOf(
                            TacoLine("Slow cooked birria with consomme", 12, listOf(Topping.CABBAGE)),
                            TacoLine("Camarón a la diabla", 1),
                        ),
                        sides = listOf("Grilled onions", "Grilled peppers", "Rice and beans with queso fresco"),
                    ),
                ),
            ),
            false,
            false,
        ),
    )
}

private fun refusal(block: () -> Unit): String? = try {
    block()
    null
} catch (e: RuleViolation) {
    e.message
}

private fun ticketCases(): JsonObject = buildJsonObject {
    putJsonArray("orders") {
        orderCases().forEach { case ->
            add(
                buildJsonObject {
                    put("name", case.name)
                    put("ticket", encode(OrderTicket.serializer(), case.ticket))
                    put("reprint", case.reprint)
                    put("customerCopy", case.customerCopy)
                    paper(TicketFormatter.job(case.ticket, case.reprint, case.customerCopy)).forEach { put(it.key, it.value) }
                },
            )
        }
    }
    putJsonArray("testSlips") {
        listOf(1_797_805_500_000 to -6 * 3600, 1_797_760_800_000 to 3600).forEach { (at, offset) ->
            add(
                buildJsonObject {
                    put("createdAtMillis", at)
                    put("utcOffsetSeconds", offset)
                    paper(TicketFormatter.testSlip(at, offset)).forEach { put(it.key, it.value) }
                },
            )
        }
    }
    putJsonArray("printable") {
        val lines = (1..30).map { TacoLine("Protein number $it with a long name".take(40), 1) }
        listOf(
            "oversized" to ticket(plates = (1..20).map { Plate(lines, listOf("S".repeat(40))) }),
            "tall" to ticket(plates = (1..20).map { Plate(listOf(TacoLine("A".repeat(40), 5, listOf(Topping.ONION))), listOf("B".repeat(40))) }),
            "ordinary" to ticket(plates = (1..20).map { Plate(listOf(TacoLine("Asada", 5, listOf(Topping.ONION)))) }),
        ).forEach { (name, value) ->
            add(
                buildJsonObject {
                    put("name", name)
                    put("ticket", encode(OrderTicket.serializer(), value))
                    put("refusal", refusal { TicketFormatter.requirePrintable(value) })
                },
            )
        }
    }
}

private fun textCases(): JsonObject = buildJsonObject {
    val inputs = listOf(
        "José", "Mun\u0303oz", "\u2018a\u2019 \u201Cb\u201D \u2014 \u2026 😀", "ő", "a\u200Bb", "a\u00A0b\u2022c",
        "tab\there\nnew", "€‚ƒ„†‡ˆ‰Š‹ŒŽ˜™š›œžŸ", "Łódź ﬁ ½ ² ¡¿", "\u0301alone", "a\u2028b\u2029c", "ＡＢ", "Ā Č ḗ",
        "汉字 ok", "x\u00ADy", "  spaced   out  ",
    )
    putJsonArray("sanitize") {
        inputs.forEach { input ->
            add(
                buildJsonObject {
                    val clean = PrinterText.sanitize(input)
                    put("in", input)
                    put("out", clean)
                    put("bytes", Base64.getEncoder().encodeToString(PrinterText.encode(clean)))
                },
            )
        }
    }
    putJsonArray("wrap") {
        val values = listOf(
            "", "one", "one two three", "  lead and   trail  ", "abcdefghij", "ab cdefghij kl", "a b c d e f g",
            "JOSÉ PEÑA MUÑOZ", "😀😀😀 😀", "word\u2003em space", "exactly ten", "tab\tsplit\nhere",
        )
        values.forEach { value ->
            listOf(1, 3, 10, PaperFont.A.columns / 2).forEach { columns ->
                add(
                    buildJsonObject {
                        put("in", value)
                        put("columns", columns)
                        put("out", strings(PrinterText.wrap(value, columns)))
                    },
                )
            }
        }
    }
}

private fun menuJson(menu: Menu): JsonObject = buildJsonObject {
    listOf("proteins" to menu.proteins, "sides" to menu.sides).forEach { (key, list) ->
        putJsonArray(key) {
            list.forEach {
                add(
                    buildJsonObject {
                        put("id", it.id)
                        put("category", it.category.name)
                        put("name", it.name)
                    },
                )
            }
        }
    }
}

private fun seedMenu(): Menu {
    var menu = Menu()
    Menu.SEED_PROTEINS.forEachIndexed { i, name -> menu = menu.add(ChoiceCategory.PROTEIN, name, "p$i") }
    Menu.SEED_SIDES.forEachIndexed { i, name -> menu = menu.add(ChoiceCategory.SIDE, name, "s$i") }
    return menu
}

private data class MenuStep(val op: String, val category: ChoiceCategory? = null, val id: String? = null, val name: String? = null, val offset: Int = 0)

private fun domainCases(): JsonObject = buildJsonObject {
    putJsonArray("toppingNotes") {
        val subsets = (0 until 8).map { mask -> Topping.entries.filter { mask and (1 shl it.ordinal) != 0 } }
        (subsets + listOf(listOf(Topping.ONION, Topping.CILANTRO), listOf(Topping.ONION, Topping.ONION))).forEach { without ->
            add(
                buildJsonObject {
                    put("without", strings(without.map { it.name }))
                    put("note", toppingNote(without))
                },
            )
        }
    }
    putJsonArray("names") {
        listOf(
            "", "   ", "maria", "  ana  ", "élan", "ǆ", "ß sharp", "a\u0000b\u001Bc", "x\u2028y", "é".repeat(90),
            "😀".repeat(85), " " + "b".repeat(90), "\tjo\n", "\u00A0nbsp\u00A0", "ﬁrst",
        ).forEach { input ->
            add(
                buildJsonObject {
                    put("in", input)
                    put("clean", cleanCustomerName(input))
                    put("typed", typedCustomerName(input))
                    put("submitted", submittedCustomerName(input)?.let(::JsonPrimitive) ?: JsonNull)
                },
            )
        }
    }
    putJsonArray("choiceNames") {
        listOf("Asada", "  Lengua  ", "", "   ", "x".repeat(40), "x".repeat(41), "a\u0000b", "😀".repeat(40), "\u00A0").forEach { input ->
            add(
                buildJsonObject {
                    put("in", input)
                    try {
                        put("out", parseChoiceName(input))
                    } catch (e: RuleViolation) {
                        put("error", e.message)
                    }
                },
            )
        }
    }
    putJsonArray("menuSteps") {
        val steps = listOf(
            MenuStep("add", category = ChoiceCategory.PROTEIN, id = "n1", name = "Lengua"),
            MenuStep("add", category = ChoiceCategory.PROTEIN, id = "n2", name = "  asada "),
            MenuStep("add", category = ChoiceCategory.SIDE, id = "n3", name = "Asada"),
            MenuStep("add", category = ChoiceCategory.SIDE, id = "n4", name = ""),
            MenuStep("rename", id = "p1", name = "CHORIZO"),
            MenuStep("rename", id = "p1", name = "chicken"),
            MenuStep("rename", id = "p1", name = "Pollo"),
            MenuStep("rename", id = "missing", name = "x"),
            MenuStep("move", id = "p0", offset = -1),
            MenuStep("move", id = "p0", offset = 1),
            MenuStep("move", id = "s1", offset = -1),
            MenuStep("move", id = "n3", offset = 1),
            MenuStep("remove", id = "s0"),
            MenuStep("remove", id = "missing"),
            MenuStep("remove", id = "p0"),
            MenuStep("remove", id = "p1"),
            MenuStep("remove", id = "p2"),
            MenuStep("remove", id = "p3"),
            MenuStep("remove", id = "n1"),
        )
        var menu = seedMenu()
        steps.forEach { step ->
            add(
                buildJsonObject {
                    put("op", step.op)
                    step.category?.let { put("category", it.name) }
                    step.id?.let { put("id", it) }
                    step.name?.let { put("name", it) }
                    put("offset", step.offset)
                    try {
                        menu = when (step.op) {
                            "add" -> menu.add(step.category!!, step.name!!, step.id!!)
                            "rename" -> menu.rename(step.id!!, step.name!!)
                            "remove" -> menu.remove(step.id!!)
                            else -> menu.move(step.id!!, step.offset)
                        }
                        put("menu", menuJson(menu))
                    } catch (e: RuleViolation) {
                        put("error", e.message)
                    }
                },
            )
        }
    }
    put("seedMenu", menuJson(seedMenu()))
    putJsonArray("plates") {
        val menu = seedMenu()
        val cases = listOf(
            "sorted by menu" to listOf(
                Plate(
                    lines = listOf(
                        TacoLine("Chorizo", 1),
                        TacoLine("Asada", 2, listOf(Topping.ONION)),
                        TacoLine("Retired B", 1),
                        TacoLine("Asada", 1),
                        TacoLine("Retired A", 1, listOf(Topping.ONION)),
                        TacoLine("Retired B", 1, listOf(Topping.CILANTRO)),
                        TacoLine("Asada", 1, listOf(Topping.CILANTRO)),
                    ),
                    sides = listOf("Old side", "Grilled peppers", "Grilled onions"),
                    id = 7,
                ),
                Plate(id = 8),
            ),
            "nothing" to listOf(Plate(id = 1)),
            "too many of a line" to listOf(Plate(listOf(TacoLine("Asada", 51)))),
            "zero of a line" to listOf(Plate(listOf(TacoLine("Asada", 0)))),
            "duplicate line" to listOf(Plate(listOf(TacoLine("Asada", 1), TacoLine("Asada", 1)))),
            "too many tacos" to (1..3).map { Plate(listOf(TacoLine("Asada", 40))) },
            "too many lines" to (1..16).map { Plate(listOf(TacoLine("Asada", 1), TacoLine("Chicken", 1))) },
            "too many plates" to (1..21).map { Plate(listOf(TacoLine("Asada", 1))) },
        )
        cases.forEach { (name, plates) ->
            add(
                buildJsonObject {
                    val draft = OrderDraft(plates = plates)
                    put("name", name)
                    put("plates", encode(kotlinx.serialization.builtins.ListSerializer(Plate.serializer()), plates))
                    put("ordered", encode(kotlinx.serialization.builtins.ListSerializer(Plate.serializer()), draft.orderedBy(menu).plates))
                    try {
                        put("printable", encode(kotlinx.serialization.builtins.ListSerializer(Plate.serializer()), draft.printablePlates(menu)))
                    } catch (e: RuleViolation) {
                        put("error", e.message)
                    }
                },
            )
        }
    }
    putJsonArray("businessDays") {
        val times = listOf(
            "America/Chicago" to "2026-12-24T11:00", "America/Chicago" to "2026-12-24T03:59:59",
            "America/Chicago" to "2026-12-24T04:00", "America/Chicago" to "2027-03-14T12:00",
            "America/Chicago" to "2027-03-14T03:30", "America/Chicago" to "2026-11-01T02:30",
            "America/Santiago" to "2027-04-04T12:00", "Asia/Kolkata" to "2027-01-01T00:10",
            "UTC" to "2027-01-01T04:00",
        )
        times.forEach { (zone, local) ->
            val now = java.time.LocalDateTime.parse(local).atZone(ZoneId.of(zone)).toInstant()
            add(
                buildJsonObject {
                    put("zone", zone)
                    put("now", now.toEpochMilli())
                    put("start", businessDayStart(now, ZoneId.of(zone)).toEpochMilli())
                    put("offsetSeconds", ZoneId.of(zone).rules.getOffset(now).totalSeconds)
                },
            )
        }
    }
    putJsonArray("tallies") {
        val tickets = listOf(
            ticket(plates = workedPlates),
            ticket(plates = listOf(Plate(listOf(TacoLine("Chicken", 1), TacoLine("Adobada", 4))))),
        )
        add(
            buildJsonObject {
                put("tickets", encode(kotlinx.serialization.builtins.ListSerializer(OrderTicket.serializer()), tickets))
                val tally = tallyOf(tickets)
                put("tacos", tally.tacos)
                putJsonArray("byProtein") {
                    tally.byProtein.forEach {
                        add(
                            buildJsonObject {
                                put("protein", it.protein)
                                put("count", it.count)
                            },
                        )
                    }
                }
            },
        )
    }
    put(
        "statuses",
        buildJsonArray {
            val values = listOf(0x12, 0x16, 0x1A, 0x32, 0x52, 0x72, 0x7E, 0x1E, 0x00, 0xFF, 0x10, 0x02, 0x92, 0x13)
            values.forEach { printer ->
                listOf(0x12, 0x16, 0x32, 0x52).forEach { offline ->
                    listOf(0x12, 0x1E, 0x72, 0x7E).forEach { paper ->
                        add(
                            buildJsonObject {
                                put("bytes", JsonArray(listOf(printer, offline, paper).map(::JsonPrimitive)))
                                val status = HardwareStatus.parse(printer, offline, paper)
                                put(
                                    "status",
                                    status?.let {
                                        buildJsonObject {
                                            put("online", it.online)
                                            put("coverOpen", it.coverOpen)
                                            put("paperOut", it.paperOut)
                                            put("paperNearEnd", it.paperNearEnd)
                                            put("error", it.error)
                                            put("blocker", it.blocker?.let(::JsonPrimitive) ?: JsonNull)
                                        }
                                    } ?: JsonNull,
                                )
                            },
                        )
                    }
                }
            }
        },
    )
}

class GoldenFixturesTest {
    @Test
    fun `write fixtures`() {
        val out = File("build/golden").apply { mkdirs() }
        fun write(name: String, value: JsonObject) =
            File(out, name).writeText(json.encodeToString(JsonObject.serializer(), value) + "\n")
        write("tickets.json", ticketCases())
        write("text.json", textCases())
        write("domain.json", domainCases())
    }
}
