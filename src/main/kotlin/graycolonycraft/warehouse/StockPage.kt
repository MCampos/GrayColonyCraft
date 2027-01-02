package graycolonycraft.warehouse

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.abs

/** The page "Keep in store", the same at every Warehouse of a colony: of which items the colony keeps how many, see [graycolonycraft.feature.Minimum]. */
internal class StockPage(private val shared: Shared) {
    private val colonies = shared.colonies

    /** The button that opens it. */
    fun entry(house: Building): MenuEntry {
        val colony = shared.builds.colonyOf(house)
        val lines = "The colony makes more when there is less in store.".inLines() +
            line("${shared.minimum.of(colony).size} of ${ColonyService.MOST_KINDS} kinds of items") + line("Click to see and to choose", NamedTextColor.YELLOW)
        return MenuEntry(picture(Material.BARREL, TITLE, lines)) { open(it, colony) }
    }

    private fun open(player: Player, colony: Colony) {
        // The item whose number he is changing. Null: he sees the list.
        var chosen: Material? = null
        val own = { item: ItemStack -> { who: Player -> add(who, colony, item)?.let { chosen = it } ?: Unit } }
        shared.open(player, ClickMenu(player.server, TITLE, colony.owner, own) {
            val all = shared.minimum.of(colony)
            // It may have gone from the list, as when it could not be saved.
            chosen = chosen?.takeIf { it in all }
            chosen?.let { one -> numberOf(colony, one, all.getValue(one)) { chosen = null } } ?: list(colony, all) { chosen = it }
        })
    }

    // ---- The list

    private fun list(colony: Colony, all: Map<Material, Int>, choose: (Material) -> Unit): List<MenuEntry> {
        val there = if (all.isEmpty()) null else shared.worldOf(colony)?.let { shared.minimum.inStore(it, colony) }
        val head = "Click an item in your inventory to add it. It stays with you.".inLines() + "Workers make what is missing once nobody needs anything more urgently.".inLines()
        return listOf(MenuEntry(picture(Material.BARREL, "${all.size} of ${ColonyService.MOST_KINDS} kinds", head))) + all.map { (type, number) ->
            val now = there?.count(type.key.key)
            val colour = if (now == null || now < number) NamedTextColor.YELLOW else NamedTextColor.GREEN
            val lines = listOf(line("Keep: $number"), line("In store now: ${now ?: "not known"}", colour), line("Click to change the number", NamedTextColor.YELLOW))
            MenuEntry(pictureOf(type, number, lines)) { choose(type) }
        }
    }

    private fun pictureOf(type: Material, number: Int, lines: List<Component>) =
        picture(type, nameOf(type), lines).also { it.amount = number.coerceIn(1, it.maxStackSize) }

    private fun nameOf(type: Material) = type.key.key.replace('_', ' ').replaceFirstChar(Char::uppercase)

    /** What the page goes on with: the number of this item. Null: it cannot be kept, and the player has read why. */
    private fun add(player: Player, colony: Colony, item: ItemStack): Material? {
        val type = item.type
        val all = shared.minimum.of(colony)
        val refusal = when {
            type.maxDurability > 0 -> "Tools, weapons and armor cannot be kept in store. Workers make them when somebody needs one."
            !item.isSimilar(ItemStack.of(type)) -> "Only plain items can be kept in store: nothing with a name, an enchantment or something inside."
            type !in all && all.size >= ColonyService.MOST_KINDS -> "The list is full: ${ColonyService.MOST_KINDS} kinds of items. Take one off first."
            else -> null
        }
        if (refusal != null) {
            player.refuse(refusal)
            return null
        }
        if (type !in all) set(player, colony, type, minOf(AT_FIRST, type.maxStackSize))
        return type
    }

    // ---- One item

    private fun numberOf(colony: Colony, type: Material, number: Int, back: () -> Unit): List<MenuEntry> {
        fun change(by: Int): MenuEntry {
            val next = (number + by).coerceIn(0, MOST)
            val lines = listOf(if (next == 0) line("Takes it off the list", NamedTextColor.RED) else line("Keep $next", NamedTextColor.YELLOW))
            val button = picture(if (by > 0) Material.LIME_DYE else Material.RED_DYE, if (by > 0) "$by more" else "${-by} less", lines).also { it.amount = abs(by) }
            return MenuEntry(button) { player ->
                if (next == 0) back()
                set(player, colony, type, next)
            }
        }
        val off = MenuEntry(picture(Material.BARRIER, "Take it off the list", listOf(line("Nothing in store is lost")))) { player ->
            back()
            set(player, colony, type, 0)
        }
        return listOf(MenuEntry(pictureOf(type, number, listOf(line("Keep: $number"))))) + STEPS.map(::change) + off +
            MenuEntry(picture(Material.ARROW, "Back to the list", emptyList())) { back() }
    }

    /** It counts at once: the page that is drawn next shows it. */
    private fun set(player: Player, colony: Colony, type: Material, number: Int) = colonies.keepInStore(colony, type.key.toString(), number) { result ->
        if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed for the ${type.key.key.replace('_', ' ')}.")
    }

    private companion object {
        const val TITLE = "Keep in store"
        const val AT_FIRST = 16

        /** More than any Warehouse needs of one thing. */
        const val MOST = 6400
        val STEPS = listOf(-64, -16, -1, 1, 16, 64)
    }
}
