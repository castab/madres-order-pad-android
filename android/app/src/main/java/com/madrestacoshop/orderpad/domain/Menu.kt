package com.madrestacoshop.orderpad.domain

import kotlinx.serialization.Serializable

@Serializable
enum class ChoiceCategory(val one: String, val many: String) {
    PROTEIN("protein", "Proteins"),
    SIDE("side", "Sides"),
}

@Serializable
data class MenuChoice(val id: String, val category: ChoiceCategory, val name: String)

/** Proteins and sides in builder and print order. Toppings are fixed and not listed. */
@Serializable
data class Menu(
    val proteins: List<MenuChoice> = emptyList(),
    val sides: List<MenuChoice> = emptyList(),
) {
    fun choices(category: ChoiceCategory): List<MenuChoice> =
        if (category == ChoiceCategory.PROTEIN) proteins else sides

    fun names(category: ChoiceCategory): List<String> = choices(category).map { it.name }

    private fun with(category: ChoiceCategory, list: List<MenuChoice>): Menu =
        if (category == ChoiceCategory.PROTEIN) copy(proteins = list) else copy(sides = list)

    private fun find(id: String): MenuChoice =
        (proteins + sides).firstOrNull { it.id == id }
            ?: refuse("That choice is no longer on the menu. Nothing changed.")

    private fun checkUnique(category: ChoiceCategory, name: String, exceptId: String? = null) {
        if (choices(category).any { it.id != exceptId && nameKey(it.name) == nameKey(name) }) {
            refuse("“$name” is already a ${category.one}. Nothing changed.")
        }
    }

    fun add(category: ChoiceCategory, name: String, id: String): Menu {
        val clean = parseChoiceName(name)
        val list = choices(category)
        if (list.size >= Limits.MAX_CHOICES) {
            refuse("The menu already has ${Limits.MAX_CHOICES} ${category.many.lowercase()}. Remove one first. Nothing changed.")
        }
        checkUnique(category, clean)
        return with(category, list + MenuChoice(id, category, clean))
    }

    fun rename(id: String, name: String): Menu {
        val target = find(id)
        val clean = parseChoiceName(name)
        checkUnique(target.category, clean, id)
        return with(target.category, choices(target.category).map { if (it.id == id) it.copy(name = clean) else it })
    }

    fun remove(id: String): Menu {
        val target = find(id)
        val list = choices(target.category)
        if (target.category == ChoiceCategory.PROTEIN && list.size == 1) {
            refuse("Keep at least one protein so orders can be built. Nothing changed.")
        }
        return with(target.category, list.filterNot { it.id == id })
    }

    /** Moves a choice one place; [offset] is -1 (up) or 1 (down). */
    fun move(id: String, offset: Int): Menu {
        val target = find(id)
        val list = choices(target.category).toMutableList()
        val from = list.indexOfFirst { it.id == id }
        val to = from + offset
        if (to !in list.indices) {
            refuse("“${target.name}” is already ${if (offset < 0) "first" else "last"}. Nothing changed.")
        }
        list[from] = list[to].also { list[to] = list[from] }
        return with(target.category, list)
    }

    companion object {
        /** Uniqueness ignores case. */
        fun nameKey(name: String): String = name.lowercase()

        val SEED_PROTEINS = listOf("Asada", "Chicken", "Chorizo", "Adobada")
        val SEED_SIDES = listOf("Grilled onions", "Grilled peppers")
    }
}
