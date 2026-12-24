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

/** Changes the toppings of a whole line, or splits [justOne] taco off it. */
fun OrderDraft.setLineToppings(plate: Int, line: Int, without: Collection<Topping>, justOne: Boolean = false): OrderDraft {
    val saved = line(plate, line)
    val next = saved.copy(without = canonicalToppings(without))
    if (next.key == saved.key) return this
    val target = plate(plate)
    val lines = if (justOne && saved.quantity > 1) {
        merge(
            target.lines.mapIndexed { i, it -> if (i == line) it.copy(quantity = it.quantity - 1) else it },
            next.copy(quantity = 1),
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

/** The plates a ticket would carry: empty plates dropped, menu ordered, limits checked. */
fun OrderDraft.printablePlates(menu: Menu): List<Plate> {
    val filled = plates.filter { it.lines.isNotEmpty() }
    if (filled.isEmpty()) refuse("Tap a protein to start your order.")
    checkSize(filled)
    filled.forEach { plate ->
        if (plate.lines.any { it.quantity !in 1..Limits.MAX_PER_LINE }) {
            refuse("Taco quantities must be from 1 to ${Limits.MAX_PER_LINE}.")
        }
        if (plate.lines.map { it.key }.toSet().size != plate.lines.size) refuse("A plate lists the same taco twice.")
    }
    return filled.map { orderPlate(it, menu).copy(id = 0) }
}
