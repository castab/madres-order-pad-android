package com.madrestacoshop.orderpad.domain

import com.madrestacoshop.orderpad.domain.Topping.CABBAGE
import com.madrestacoshop.orderpad.domain.Topping.CILANTRO
import com.madrestacoshop.orderpad.domain.Topping.ONION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val menu = Menu(
    proteins = Menu.SEED_PROTEINS.map { MenuChoice(it, ChoiceCategory.PROTEIN, it) },
    sides = Menu.SEED_SIDES.map { MenuChoice(it, ChoiceCategory.SIDE, it) },
)

private fun draftOf(vararg taps: String): OrderDraft = taps.fold(OrderDraft()) { draft, name -> draft.addTaco(name) }

private fun lines(draft: OrderDraft, plate: Int = 0) =
    draft.plates[plate].lines.map { Triple(it.protein, it.quantity, it.without) }

class DraftOpsTest {
    @Test
    fun `a new draft has one empty plate and nothing chosen`() {
        val draft = OrderDraft()
        assertEquals(1, draft.plates.size)
        assertTrue(draft.plates[0].lines.isEmpty())
        assertTrue(draft.plates[0].sides.isEmpty())
        assertTrue(draft.isBlank)
    }

    @Test
    fun `each tap adds one standard taco`() {
        assertEquals(listOf(Triple("Asada", 3, emptyList<Topping>())), lines(draftOf("Asada", "Asada", "Asada")))
    }

    @Test
    fun `just one splits a taco off and the rest stay standard`() {
        val draft = draftOf("Asada", "Asada", "Asada").setLineToppings(0, 0, listOf(ONION), only = 1)
        assertEquals(
            listOf(Triple("Asada", 2, emptyList()), Triple("Asada", 1, listOf(ONION))),
            lines(draft),
        )
    }

    @Test
    fun `restoring a split taco merges it back`() {
        val split = draftOf("Asada", "Asada").setLineToppings(0, 0, listOf(ONION), only = 1)
        val merged = split.setLineToppings(0, 1, emptyList())
        assertEquals(listOf(Triple("Asada", 2, emptyList<Topping>())), lines(merged))
    }

    @Test
    fun `changing a whole line into an existing one merges quantities`() {
        val draft = draftOf("Asada", "Asada", "Asada")
            .setLineToppings(0, 0, listOf(ONION), only = 1)
            .setLineToppings(0, 0, listOf(ONION))
        assertEquals(listOf(Triple("Asada", 3, listOf(ONION))), lines(draft))
    }

    @Test
    fun `omissions are stored in one order whatever the tap order`() {
        val draft = draftOf("Asada").setLineToppings(0, 0, listOf(ONION, CILANTRO))
        assertEquals(listOf(CILANTRO, ONION), draft.plates[0].lines[0].without)
        assertEquals("No cilantro, no onion", toppingNote(draft.plates[0].lines[0].without))
        assertEquals("Plain", toppingNote(allToppings))
    }

    @Test
    fun `a mixed plate topping is left off every line, then restored, keeping other omissions`() {
        val mixed = draftOf("Asada", "Asada", "Chicken")
            // The split taco is appended, so Chicken stays the second line.
            .setLineToppings(0, 0, listOf(ONION), only = 1)
            .setLineToppings(0, 1, listOf(CABBAGE))
        assertEquals(PlateToppingState.MIXED, plateToppingState(mixed.plates[0], ONION))

        val off = mixed.togglePlateTopping(0, ONION)
        assertEquals(PlateToppingState.OFF, plateToppingState(off.plates[0], ONION))
        // The two Asada lines now match, so they merge; Chicken keeps its own omission.
        assertEquals(
            listOf(Triple("Asada", 2, listOf(ONION)), Triple("Chicken", 1, listOf(CABBAGE, ONION))),
            lines(off),
        )

        val restored = off.togglePlateTopping(0, ONION)
        assertEquals(
            listOf(Triple("Asada", 2, emptyList()), Triple("Chicken", 1, listOf(CABBAGE))),
            lines(restored),
        )
    }

    @Test
    fun `whole plate plain and all toppings merge lines, and later taps are standard`() {
        val plain = draftOf("Asada", "Asada")
            .setLineToppings(0, 0, listOf(ONION), only = 1)
            .setPlateToppings(0, allToppings)
        assertEquals(listOf(Triple("Asada", 2, allToppings)), lines(plain))
        val next = plain.addTaco("Asada")
        assertEquals(2, next.plates[0].lines.size)
        assertEquals(listOf(Triple("Asada", 3, emptyList<Topping>())), lines(next.setPlateToppings(0, emptyList())))
    }

    @Test
    fun `a plate needs tacos before another, and sides belong to their plate`() {
        assertThrows(RuleViolation::class.java) { OrderDraft().addPlate() }
        val draft = draftOf("Asada").toggleSide(0, "Grilled onions").addPlate()
        assertEquals(1, draft.activePlate)
        assertEquals(listOf("Grilled onions"), draft.plates[0].sides)
        assertTrue(draft.plates[1].sides.isEmpty())
    }

    @Test
    fun `removing plates keeps the others and never leaves none`() {
        val two = draftOf("Asada").addPlate().addTaco("Chicken")
        val first = two.removePlate(1)
        assertEquals(1, first.plates.size)
        assertEquals("Asada", first.plates[0].lines[0].protein)
        val emptied = first.removePlate(0)
        assertEquals(1, emptied.plates.size)
        assertTrue(emptied.plates[0].lines.isEmpty())
    }

    @Test
    fun `quantity steppers stop at one`() {
        val draft = draftOf("Asada")
        assertEquals(draft, draft.changeQuantity(0, 0, -1))
        assertEquals(2, draft.changeQuantity(0, 0, 1).tacoCount)
        assertTrue(draft.removeLine(0, 0).plates[0].lines.isEmpty())
    }

    @Test
    fun `limits refuse the whole change`() {
        val fifty = (1..49).fold(draftOf("Asada")) { d, _ -> d.changeQuantity(0, 0, 1) }
        assertThrows(RuleViolation::class.java) { fifty.addTaco("Asada") }
        assertThrows(RuleViolation::class.java) { fifty.changeQuantity(0, 0, 1) }

        val hundred = (1..49).fold(fifty.addTaco("Chicken")) { d, _ -> d.changeQuantity(0, 1, 1) }
        assertEquals(100, hundred.tacoCount)
        assertThrows(RuleViolation::class.java) { hundred.addTaco("Chorizo") }

        var plates = draftOf("Asada")
        repeat(19) { plates = plates.addPlate().addTaco("Asada") }
        assertEquals(20, plates.plates.size)
        assertThrows(RuleViolation::class.java) { plates.addPlate() }

        var full = OrderDraft()
        repeat(30) { full = full.addTaco("P$it") }
        assertEquals(30, full.lineCount)
        assertThrows(RuleViolation::class.java) { full.addTaco("One more") }
    }

    @Test
    fun `a split that would exceed the line limit is refused whole`() {
        var full = OrderDraft()
        repeat(29) { full = full.addTaco("P$it") }
        full = full.addTaco("Asada").addTaco("Asada")
        assertEquals(30, full.lineCount)
        val asada = full.plates[0].lines.indexOfFirst { it.protein == "Asada" }
        val refused = assertThrows(RuleViolation::class.java) {
            full.setLineToppings(0, asada, listOf(ONION), only = 1)
        }
        assertTrue(refused.message!!.contains("30"))
        assertEquals(31, full.tacoCount)
    }

    @Test
    fun `print order follows the menu, standard first, retired names last`() {
        val draft = draftOf("Retired", "Chicken", "Asada", "Asada")
            .setLineToppings(0, 2, listOf(CILANTRO, ONION))
            .addTaco("Asada")
            .addTaco("Asada", listOf(ONION))
            .toggleSide(0, "Grilled peppers")
            .toggleSide(0, "Grilled onions")
        val ordered = draft.orderedBy(menu).plates[0]
        assertEquals(
            listOf("Asada", "Asada, no onion", "Asada, no cilantro, no onion", "Chicken", "Retired"),
            ordered.lines.map { it.displayName },
        )
        assertEquals(listOf("Grilled onions", "Grilled peppers"), ordered.sides)
    }

    @Test
    fun `printing drops empty plates and refuses an empty order`() {
        assertThrows(RuleViolation::class.java) { OrderDraft().printablePlates(menu) }
        val draft = draftOf("Asada").addPlate()
        assertEquals(1, draft.printablePlates(menu).size)
        assertEquals(0, draft.printablePlates(menu)[0].id)
    }

    @Test
    fun `a plate with sides but no tacos is refused, not dropped`() {
        val draft = draftOf("Asada").addPlate().toggleSide(1, "Grilled peppers")
        val refused = assertThrows(RuleViolation::class.java) { draft.printablePlates(menu) }
        assertTrue(refused.message!!.startsWith("Plate 2 has sides but no tacos."))
        assertEquals(2, draft.addTaco("Chicken").printablePlates(menu).size)
    }

    @Test
    fun `a removed line goes back to its own plate beside later changes`() {
        val draft = draftOf("Asada", "Asada", "Chicken")
        val asada = draft.plates[0].lines[0]
        val later = draft.removeLine(0, 0).addTaco("Asada").addPlate().addTaco("Chorizo")
        val back = later.restoreLine(draft.plates[0].id, asada)
        assertEquals(3, back.plates[0].lines.single { it.protein == "Asada" }.quantity)
        assertEquals(1, back.plates[1].tacoCount)
        assertThrows(RuleViolation::class.java) { draft.restoreLine(99, asada) }
    }

    @Test
    fun `names are capitalized, stripped of controls and limited by code points`() {
        assertEquals("José", typedCustomerName("josé"))
        assertEquals("AB", typedCustomerName("a\u001B\n\u2028B"))
        val emoji = "😀".repeat(100)
        assertEquals(80, codePointLength(typedCustomerName(emoji)))
        assertEquals(null, submittedCustomerName("   "))
        assertEquals("Peña", submittedCustomerName("  peña  "))
    }

    @Test
    fun theListFollowsAddedTacosAndPlateChangesOnly() {
        val one = OrderDraft().addTaco("Asada").addTaco("Chicken")
        assertEquals(Place(1, LineKey("Chicken")), one.placeToShow(OrderDraft().addTaco("Asada")))
        assertEquals(Place(1, LineKey("Asada")), one.addTaco("Asada").placeToShow(one))
        assertNull(one.placeToShow(one))
        assertNull(one.setLineToppings(0, 0, listOf(ONION)).placeToShow(one))
        assertNull(one.removeLine(0, 0).placeToShow(one))

        val two = one.addPlate()
        assertEquals(Place(2), two.placeToShow(one))
        assertEquals(Place(1), two.selectPlate(0).placeToShow(two))
    }
}
