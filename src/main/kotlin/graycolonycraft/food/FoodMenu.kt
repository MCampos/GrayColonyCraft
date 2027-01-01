package graycolonycraft.food

import graycolonycraft.building.Store
import graycolonycraft.building.manyOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/** The kinds of which nothing is in [contents] that may be eaten. */
internal fun lackingKinds(contents: Map<Material, Int>, kept: Set<String>): List<Kind> =
    Kind.entries - FOODS.filterKeys { it in contents && it.item !in kept }.values.flatMap { it.kinds }.toSet()

/** The picture "Food" in the menu of the Town Hall, and the page behind it, where the owner says what the colony must not eat. */
internal class FoodMenu(private val shared: Shared) {
    fun entry(colony: Colony): MenuEntry {
        val kept = shared.colonies.keptFoodOf(colony)
        val stores = storesOf(colony)
        val lacking = lackingKinds(contentsOf(stores), kept)
        val lines = when {
            stores.isEmpty() -> "There is no store that can be used now."
            lacking.isEmpty() -> "Every kind of food is there."
            else -> "Missing: ${lacking.joinToString { it.title }}."
        }.inLines() + (if (kept.isEmpty()) emptyList() else "Colonists may not eat: ${kept.sorted().joinToString(transform = ::manyOf)}.".inLines()) +
            line("Click to see and to choose", NamedTextColor.YELLOW)
        return MenuEntry(picture(Material.BREAD, "Food", lines)) { player ->
            // What was clicked and is not stored yet: the page shows it already.
            val chosen = HashMap<String, Boolean>()
            shared.open(player, ClickMenu(player.server, "Food", colony.owner) { page(colony, chosen) })
        }
    }

    private fun storesOf(colony: Colony): List<Store> = shared.worldOf(colony)?.let { shared.pantriesOf(it, colony) }.orEmpty()

    private fun page(colony: Colony, chosen: MutableMap<String, Boolean>): List<MenuEntry> {
        val there = contentsOf(storesOf(colony))
        val kept = shared.colonies.keptFoodOf(colony)
        return FOODS.map { (type, food) ->
            val isKept = chosen[type.item] ?: (type.item in kept)
            val about = if (food.kinds.isEmpty()) listOf("Only fills") else food.kinds.map { "${it.title}: ${it.benefit}".replaceFirstChar(Char::uppercase) }
            val last = if (isKept) line("Colonists may not eat this. Click to allow it", NamedTextColor.RED) else line("Colonists may eat this. Click to forbid it", NamedTextColor.GREEN)
            val lines = about.flatMap { it.inLines() } + line("There: ${there[type] ?: 0}") + last
            val name = type.item.replace('_', ' ').replaceFirstChar(Char::uppercase)
            MenuEntry(picture(type, name, lines)) { player -> choose(player, colony, type.item, !isKept, chosen) }
        }
    }

    private fun choose(player: Player, colony: Colony, item: String, keep: Boolean, chosen: MutableMap<String, Boolean>) {
        chosen[item] = keep
        shared.colonies.keepFood(colony, item, keep) { result ->
            chosen -= item
            if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed for the ${manyOf(item)}.")
        }
    }
}
