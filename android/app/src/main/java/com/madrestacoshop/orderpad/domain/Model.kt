package com.madrestacoshop.orderpad.domain

import kotlinx.serialization.Serializable

/** Order limits shared by drafts, tickets and the menu. */
object Limits {
    const val MAX_PLATES = 20
    const val MAX_LINES = 30
    const val MAX_TACOS = 100
    const val MAX_PER_LINE = 50
    const val MAX_CUSTOMER_NAME = 80
    const val MAX_CHOICE_NAME = 40
    const val MAX_CHOICES = 50
}

/** A change the order or menu rules refuse; the message is shown to staff word for word. */
class RuleViolation(message: String) : RuntimeException(message)

internal fun refuse(message: String): Nothing = throw RuleViolation(message)

/** Every taco comes with these unless its line leaves some off, in this order. */
@Serializable
enum class Topping(val label: String) {
    CILANTRO("Cilantro"),
    CABBAGE("Cabbage"),
    ONION("Onion"),
}

val allToppings: List<Topping> = Topping.entries

/** "" for every topping, "Plain" for none, otherwise "No cilantro, no onion". */
fun toppingNote(without: Collection<Topping>): String {
    if (without.isEmpty()) return ""
    if (without.toSet().size == Topping.entries.size) return "Plain"
    return without.sorted().joinToString(", ") { "no ${it.label.lowercase()}" }
        .replaceFirstChar { it.uppercaseChar() }
}

/** Tacos of one protein with the same toppings left off. */
@Serializable
data class TacoLine(
    val protein: String,
    val quantity: Int,
    /** Toppings left off, in fixed order; empty means every topping. */
    val without: List<Topping> = emptyList(),
) {
    /** Two lines on a plate are the same tacos when this matches. */
    val key: LineKey get() = LineKey(protein, without)

    /** "Asada" or "Asada, no onion": names a line apart from the protein's others. */
    val displayName: String
        get() = toppingNote(without).let { if (it.isEmpty()) protein else "$protein, ${it.lowercase()}" }
}

@Serializable
data class LineKey(val protein: String, val without: List<Topping> = emptyList())

fun canonicalToppings(without: Collection<Topping>): List<Topping> = without.toSortedSet().toList()

/** Tacos served together. Sides belong to the whole plate, never to one taco. */
@Serializable
data class Plate(
    val lines: List<TacoLine> = emptyList(),
    val sides: List<String> = emptyList(),
    /** Stable identity for the builder only; tickets store 0. */
    val id: Int = 0,
) {
    val tacoCount: Int get() = lines.sumOf { it.quantity }
}

fun totalTacos(plates: List<Plate>): Int = plates.sumOf { it.tacoCount }

fun totalLines(plates: List<Plate>): Int = plates.sumOf { it.lines.size }

/** Count per protein, in first-seen order across plates. */
fun tacosByProtein(plates: List<Plate>): List<ProteinCount> {
    val counts = LinkedHashMap<String, Int>()
    plates.forEach { plate -> plate.lines.forEach { counts.merge(it.protein, it.quantity, Int::plus) } }
    return counts.map { ProteinCount(it.key, it.value) }
}

@Serializable
data class ProteinCount(val protein: String, val count: Int)

/** The order being built. A new draft has one empty plate and no protein chosen. */
@Serializable
data class OrderDraft(
    val name: String = "",
    val plates: List<Plate> = listOf(Plate(id = 1)),
    val activePlate: Int = 0,
    val nextPlateId: Int = 2,
) {
    val active: Plate get() = plates[activePlate]
    val tacoCount: Int get() = totalTacos(plates)
    val lineCount: Int get() = totalLines(plates)

    /** Nothing that would be lost by starting over. */
    val isBlank: Boolean
        get() = name.isBlank() && plates.all { it.lines.isEmpty() && it.sides.isEmpty() }
}

/**
 * An immutable submitted order. Display numbers repeat after a manual reset, so
 * [id] is the identity. The instant plus offset reproduces the printed local time.
 */
@Serializable
data class OrderTicket(
    val schema: Int = SCHEMA,
    val id: String,
    val number: Long,
    val createdAtMillis: Long,
    val zoneId: String,
    val utcOffsetSeconds: Int,
    val customerName: String? = null,
    val plates: List<Plate>,
) {
    val reference: String get() = formatReference(number)
    val displayName: String get() = customerName ?: "Order #$reference"
    val tacoCount: Int get() = totalTacos(plates)

    companion object {
        const val SCHEMA = 1
    }
}

fun formatReference(number: Long): String = number.toString().padStart(4, '0')

private fun isStripped(codePoint: Int): Boolean =
    Character.getType(codePoint) == Character.CONTROL.toInt() ||
        codePoint == 0x2028 || codePoint == 0x2029

/** Removes control characters and line separators. */
fun stripControls(value: String): String {
    val out = StringBuilder(value.length)
    value.codePoints().forEach { if (!isStripped(it)) out.appendCodePoint(it) }
    return out.toString()
}

fun codePointLength(value: String): Int = value.codePointCount(0, value.length)

private fun takeCodePoints(value: String, count: Int): String =
    if (codePointLength(value) <= count) value else value.substring(0, value.offsetByCodePoints(0, count))

/** Controls stripped and at most 80 code points, with the typing otherwise untouched. */
fun cleanCustomerName(input: String): String = takeCodePoints(stripControls(input), Limits.MAX_CUSTOMER_NAME)

/** The name as shown and saved: cleaned, with the first letter capitalized. */
fun typedCustomerName(input: String): String {
    val clean = cleanCustomerName(input)
    if (clean.isEmpty()) return clean
    val first = clean.codePointAt(0)
    val rest = clean.substring(Character.charCount(first))
    return String(Character.toChars(Character.toUpperCase(first))) + rest
}

/** The name as submitted, or null when blank. */
fun submittedCustomerName(input: String): String? = typedCustomerName(input.trim()).trim().ifEmpty { null }

/** A protein or side name: trimmed, 1–40 printable code points. */
fun parseChoiceName(input: String): String {
    val clean = input.trim()
    if (clean.isEmpty() || codePointLength(clean) > Limits.MAX_CHOICE_NAME || clean != stripControls(clean)) {
        refuse("Names must be 1–${Limits.MAX_CHOICE_NAME} printable characters.")
    }
    return clean
}
