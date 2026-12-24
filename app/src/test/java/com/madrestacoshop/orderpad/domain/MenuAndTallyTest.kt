package com.madrestacoshop.orderpad.domain

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private fun seeded(): Menu {
    var menu = Menu()
    Menu.SEED_PROTEINS.forEachIndexed { i, name -> menu = menu.add(ChoiceCategory.PROTEIN, name, "p$i") }
    Menu.SEED_SIDES.forEachIndexed { i, name -> menu = menu.add(ChoiceCategory.SIDE, name, "s$i") }
    return menu
}

class MenuTest {
    @Test
    fun `add, rename, move and remove`() {
        val menu = seeded()
            .add(ChoiceCategory.PROTEIN, "  Carnitas ", "c")
            .rename("p1", "Pollo")
            .move("c", -1)
            .remove("p2")
        assertEquals(listOf("Asada", "Pollo", "Carnitas", "Adobada"), menu.names(ChoiceCategory.PROTEIN))
    }

    @Test
    fun `names are unique ignoring case within a category, and length limited`() {
        val menu = seeded()
        assertThrows(RuleViolation::class.java) { menu.add(ChoiceCategory.PROTEIN, "ASADA", "x") }
        assertThrows(RuleViolation::class.java) { menu.rename("p1", "asada") }
        assertThrows(RuleViolation::class.java) { menu.add(ChoiceCategory.PROTEIN, " ", "x") }
        assertThrows(RuleViolation::class.java) { menu.add(ChoiceCategory.PROTEIN, "x".repeat(41), "x") }
        assertThrows(RuleViolation::class.java) { menu.add(ChoiceCategory.PROTEIN, "Bad\u001Bname", "x") }
        menu.add(ChoiceCategory.SIDE, "Asada", "x")
        menu.rename("p0", "ASADA")
    }

    @Test
    fun `at least one protein and at most fifty per category`() {
        var menu = seeded()
        listOf("p0", "p1", "p2").forEach { menu = menu.remove(it) }
        assertThrows(RuleViolation::class.java) { menu.remove("p3") }
        menu = menu.remove("s0").remove("s1")
        assertEquals(emptyList<String>(), menu.names(ChoiceCategory.SIDE))
        repeat(50) { menu = menu.add(ChoiceCategory.SIDE, "Side $it", "x$it") }
        assertThrows(RuleViolation::class.java) { menu.add(ChoiceCategory.SIDE, "One more", "y") }
    }
}

class TallyTest {
    private val zone = ZoneId.of("America/Chicago")
    private fun at(value: String) = LocalDateTime.parse(value).atZone(zone).toInstant()

    @Test
    fun `the business day starts at four`() {
        assertEquals(at("2026-12-18T04:00"), businessDayStart(at("2026-12-19T03:59:59"), zone))
        assertEquals(at("2026-12-19T04:00"), businessDayStart(at("2026-12-19T04:00"), zone))
        assertEquals(at("2026-12-19T04:00"), businessDayStart(at("2026-12-19T23:59"), zone))
        assertEquals(at("2026-12-19T04:00"), businessDayStart(at("2026-12-20T01:30"), zone))
    }

    @Test
    fun `daylight saving changes do not move the boundary off four o'clock`() {
        assertEquals(at("2026-03-08T04:00"), businessDayStart(at("2026-03-08T12:00"), zone))
        assertEquals(at("2026-03-07T04:00"), businessDayStart(at("2026-03-08T01:00"), zone))
        assertEquals(at("2026-11-01T04:00"), businessDayStart(at("2026-11-01T05:00"), zone))
        assertEquals(at("2026-10-31T04:00"), businessDayStart(at("2026-11-01T01:30"), zone))
    }

    @Test
    fun `tally counts by protein, largest first`() {
        val ticket = OrderTicket(
            id = "a", number = 1, createdAtMillis = 0, zoneId = "UTC", utcOffsetSeconds = 0,
            plates = listOf(
                Plate(listOf(TacoLine("Chicken", 2), TacoLine("Asada", 1))),
                Plate(listOf(TacoLine("Asada", 4, listOf(Topping.ONION)))),
            ),
        )
        val tally = tallyOf(listOf(ticket))
        assertEquals(7, tally.tacos)
        assertEquals(listOf(ProteinCount("Asada", 5), ProteinCount("Chicken", 2)), tally.byProtein)
    }
}
