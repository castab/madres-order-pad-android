package com.madrestacoshop.orderpad.domain

/*
 * Every operation returns a new draft or throws RuleViolation, so a refused
 * change never half-applies or silently drops tacos.
 */

private fun checkSize(plates: List<Plate>) {
    if (plates.size > Limits.MAX_PLATES) refuse("An order can contain at most ${Limits.MAX_PLATES} plates.")
    if (totalLines(plates) > Limits.MAX_LINES) refuse("An order can contain at most ${Limits.MAX_LINES} taco lines.")
    if (totalTacos(plates) > Limits.MAX_TACOS) refuse("An order can contain at most ${Limits.MAX_TACOS} tacos.")
}

/** Appends [line], merging it into a line with the same protein and toppings. */
private fun merge(lines: List<TacoLine>, line: TacoLine): List<TacoLine> {
    val index = lines.indexOfFirst { it.key == line.key }
    if (index < 0) return lines + line
    val quantity = lines[index].quantity + line.quantity
    if (quantity > Limits.MAX_PER_LINE) {
        refuse("A line can hold at most ${Limits.MAX_PER_LINE} ${line.displayName} tacos.")
    }
    return lines.mapIndexed { i, it -> if (i == index) it.copy(quantity = quantity) else it }
}

/** Replaces the line at [index]; merges if the new toppings match another line. */
private fun replaceLine(lines: List<TacoLine>, index: Int, next: TacoLine): List<TacoLine> {
    val others = lines.filterIndexed { i, _ -> i != index }
    return if (others.any { it.key == next.key }) {
        merge(others, next)
    } else {
        lines.mapIndexed { i, it -> if (i == index) next else it }
    }
}

private fun OrderDraft.plate(index: Int): Plate = plates.getOrNull(index) ?: refuse("That plate is no longer there.")

private fun OrderDraft.line(plate: Int, line: Int): TacoLine =
    plate(plate).lines.getOrNull(line) ?: refuse("That taco line is no longer there.")

private fun OrderDraft.withPlate(index: Int, next: Plate): OrderDraft {
    val updated = plates.mapIndexed { i, plate -> if (i == index) next else plate }
    checkSize(updated)
    return copy(plates = updated)
}

/** One standard (or customized) taco onto the active plate. */
fun OrderDraft.addTaco(protein: String, without: Collection<Topping> = emptyList()): OrderDraft {
    val line = TacoLine(protein, 1, canonicalToppings(without))
    return withPlate(activePlate, active.copy(lines = merge(active.lines, line)))
}

/** Steps a line by [amount]; a line never drops below 1 (use [removeLine]). */
fun OrderDraft.changeQuantity(plate: Int, line: Int, amount: Int): OrderDraft {
    val saved = line(plate, line)
    val quantity = saved.quantity + amount
    if (quantity < 1) return this
    if (quantity > Limits.MAX_PER_LINE) {
        refuse("A line can hold at most ${Limits.MAX_PER_LINE} ${saved.displayName} tacos.")
    }
    val target = plate(plate)
    return withPlate(plate, target.copy(lines = target.lines.mapIndexed { i, it -> if (i == line) it.copy(quantity = quantity) else it }))
}

fun OrderDraft.removeLine(plate: Int, line: Int): OrderDraft {
    line(plate, line)
    val target = plate(plate)
    return withPlate(plate, target.copy(lines = target.lines.filterIndexed { i, _ -> i != line }))
}

/** Puts a removed line back on the plate it came from, joining a line that now matches it. */
fun OrderDraft.restoreLine(plateId: Int, line: TacoLine): OrderDraft {
    val index = plates.indexOfFirst { it.id == plateId }
    val target = plate(index)
    return withPlate(index, target.copy(lines = merge(target.lines, line)))
}

/** Changes the toppings of a whole line, or splits [only] so many tacos off it. */
fun OrderDraft.setLineToppings(plate: Int, line: Int, without: Collection<Topping>, only: Int? = null): OrderDraft {
    val saved = line(plate, line)
    val next = saved.copy(without = canonicalToppings(without))
    if (next.key == saved.key) return this
    val target = plate(plate)
    val lines = if (only != null && only < saved.quantity) {
        merge(
            target.lines.mapIndexed { i, it -> if (i == line) it.copy(quantity = it.quantity - only) else it },
            next.copy(quantity = only),
        )
    } else {
        replaceLine(target.lines, line, next)
    }
    return withPlate(plate, target.copy(lines = lines))
}

enum class PlateToppingState { ON, OFF, MIXED }

fun plateToppingState(plate: Plate, topping: Topping): PlateToppingState {
    val off = plate.lines.count { topping in it.without }
    return when (off) {
        0 -> PlateToppingState.ON
        plate.lines.size -> PlateToppingState.OFF
        else -> PlateToppingState.MIXED
    }
}

/** Rebuilds a plate's lines through [change], merging lines that become identical. */
private fun OrderDraft.mapPlateLines(plate: Int, change: (TacoLine) -> List<Topping>): OrderDraft {
    val target = plate(plate)
    val lines = target.lines.fold(emptyList<TacoLine>()) { acc, line ->
        merge(acc, line.copy(without = canonicalToppings(change(line))))
    }
    return withPlate(plate, target.copy(lines = lines))
}

/**
 * A mixed or fully included topping is left off the whole plate; once every
 * line omits it, it is restored to all. Other omissions are kept.
 */
fun OrderDraft.togglePlateTopping(plate: Int, topping: Topping): OrderDraft {
    val target = plate(plate)
    if (target.lines.isEmpty()) return this
    val restore = target.lines.all { topping in it.without }
    return mapPlateLines(plate) { if (restore) it.without - topping else it.without + topping }
}

/** Whole-plate Plain (all toppings) or All toppings (empty). */
fun OrderDraft.setPlateToppings(plate: Int, without: Collection<Topping>): OrderDraft =
    mapPlateLines(plate) { canonicalToppings(without) }

/** A plate's tacos on either side of a topping change, to take it back later. */
data class ToppingChange(val plateId: Int, val before: List<TacoLine>, val after: List<TacoLine>) {
    /**
     * [draft] as if this had never been done, keeping tacos added since. Null when too much has
     * changed to tell which tacos were which.
     */
    fun undone(draft: OrderDraft): OrderDraft? {
        val index = draft.plates.indexOfFirst { it.id == plateId }
        val plate = draft.plates.getOrNull(index) ?: return null
        fun List<TacoLine>.count(key: LineKey) = firstOrNull { it.key == key }?.quantity ?: 0
        val lines = (before + plate.lines + after).distinctBy { it.key }.map {
            it.copy(quantity = before.count(it.key) + plate.lines.count(it.key) - after.count(it.key))
        }
        if (lines.any { it.quantity !in 0..Limits.MAX_PER_LINE }) return null
        val next = plate.copy(lines = lines.filter { it.quantity > 0 })
        return draft.copy(plates = draft.plates.mapIndexed { i, it -> if (i == index) next else it })
    }
}

/** Whether going from [before] to [after] left all tacos the same in some topping they differed in. */
fun evenedOut(before: List<TacoLine>, after: List<TacoLine>): Boolean = allToppings.any { topping ->
    fun List<TacoLine>.mixed() = map { topping in it.without }.distinct().size > 1
    before.mixed() && !after.mixed()
}

fun OrderDraft.toggleSide(plate: Int, side: String): OrderDraft {
    val target = plate(plate)
    val sides = if (side in target.sides) target.sides - side else target.sides + side
    return withPlate(plate, target.copy(sides = sides))
}

/** Starts another plate; the current one needs tacos first. */
fun OrderDraft.addPlate(): OrderDraft {
    if (active.lines.isEmpty()) refuse("Add tacos to plate ${activePlate + 1} before starting another.")
    val updated = plates + Plate(id = nextPlateId)
    checkSize(updated)
    return copy(plates = updated, activePlate = plates.size, nextPlateId = nextPlateId + 1)
}

fun OrderDraft.selectPlate(plate: Int): OrderDraft {
    plate(plate)
    return copy(activePlate = plate)
}

/** Removes a plate with its tacos and sides; the last plate is emptied instead. */
fun OrderDraft.removePlate(plate: Int): OrderDraft {
    plate(plate)
    if (plates.size == 1) return copy(plates = listOf(Plate(id = nextPlateId)), activePlate = 0, nextPlateId = nextPlateId + 1)
    val remaining = plates.filterIndexed { i, _ -> i != plate }
    val active = if (activePlate > plate) activePlate - 1 else minOf(activePlate, remaining.size - 1)
    return copy(plates = remaining, activePlate = active)
}

fun OrderDraft.rename(input: String): OrderDraft = copy(name = typedCustomerName(input))

/**
 * Menu order for proteins and sides, retired names last. Within a protein the
 * standard taco leads, then fewer omissions, then the exception label.
 */
fun OrderDraft.orderedBy(menu: Menu): OrderDraft = copy(plates = plates.map { orderPlate(it, menu) })

private fun orderPlate(plate: Plate, menu: Menu): Plate {
    val proteins = menu.names(ChoiceCategory.PROTEIN)
    val sides = menu.names(ChoiceCategory.SIDE)
    // Retired proteins keep their relative order, and each stays grouped.
    val retired = plate.lines.map { it.protein }.filter { it !in proteins }.distinct()
    fun rank(name: String): Int = proteins.indexOf(name).takeIf { it >= 0 } ?: (proteins.size + retired.indexOf(name))
    return plate.copy(
        lines = plate.lines.sortedWith(
            compareBy<TacoLine> { rank(it.protein) }
                .thenBy { it.without.size }
                .thenBy { toppingNote(it.without) },
        ),
        sides = plate.sides.sortedBy { side -> sides.indexOf(side).takeIf { it >= 0 } ?: sides.size },
    )
}

/**
 * The plates a ticket would carry: empty plates dropped, menu ordered, limits checked. A plate
 * with sides but no tacos is refused, as dropping it would lose the sides.
 */
fun OrderDraft.printablePlates(menu: Menu): List<Plate> {
    val filled = plates.filter { it.lines.isNotEmpty() }
    if (filled.isEmpty()) refuse("Tap a protein to start your order.")
    val sidesOnly = plates.indexOfFirst { it.lines.isEmpty() && it.sides.isNotEmpty() }
    if (sidesOnly >= 0) {
        refuse("Plate ${sidesOnly + 1} has sides but no tacos. Add tacos to it, or remove the plate. Nothing was printed.")
    }
    checkSize(filled)
    filled.forEach { plate ->
        if (plate.lines.any { it.quantity !in 1..Limits.MAX_PER_LINE }) {
            refuse("Taco quantities must be from 1 to ${Limits.MAX_PER_LINE}.")
        }
        if (plate.lines.map { it.key }.toSet().size != plate.lines.size) refuse("A plate lists the same taco twice.")
    }
    return filled.map { orderPlate(it, menu).copy(id = 0) }
}

/** A plate, and the line on it when one is meant. */
data class Place(val plateId: Int, val line: LineKey? = null)

/**
 * Where to look after an edit: the line that gained tacos, or the plate just switched to.
 * Null when neither happened, as when toppings change or something is taken off.
 */
fun OrderDraft.placeToShow(before: OrderDraft): Place? {
    if (tacoCount > before.tacoCount) {
        plates.forEach { plate ->
            val held = before.plates.firstOrNull { it.id == plate.id }?.lines.orEmpty().associate { it.key to it.quantity }
            plate.lines.firstOrNull { it.quantity > (held[it.key] ?: 0) }?.let { return Place(plate.id, it.key) }
        }
    }
    return Place(active.id).takeIf { active.id != before.active.id }
}
