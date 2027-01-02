package graycolonycraft.placing

import graycolonycraft.board.widthOf
import graycolonycraft.building.shortened
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.feature.MenuEntry
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/** A menu of a [colony] with pictures that whoever has the right there can click on. Others only look. [Placing] hears the clicks, and asks who may. */
internal interface Clickable : LookOnly {
    val colony: Colony

    /** What a click on this slot does, or null. */
    fun at(slot: Int): ((Player) -> Unit)?

    /** What somebody has to be allowed for the click on this slot. */
    fun rightAt(slot: Int): Right = Right.MANAGE

    /** What a click on [item] in the own inventory does, below the menu, or null. It is a copy: nothing leaves the inventory. */
    fun atOwn(item: ItemStack): ((Player) -> Unit)? = null

    /** The same menu as it is now. */
    fun again(): Clickable
}

/** So much room the game has for the title of a window. It draws a longer one over the edge. */
internal const val TITLE_PIXELS = 160

// The titles with the name of a building in them: short, so that the longest name fits, also with a number.
internal fun workerTitle(building: String) = titleWith(building, "worker")

internal fun recipesTitle(building: String) = titleWith(building, "recipes")

internal fun materialTitle(building: String) = titleWith(building, "material")

internal fun fuelTitle(building: String) = titleWith(building, "fuel")

internal fun useUpTitle(building: String) = titleWith(building, "use up")

internal fun kindsTitle(building: String) = titleWith(building, "kinds")

private fun titleWith(building: String, what: String): String = "$building: $what".takeIf { widthOf(it) <= TITLE_PIXELS } ?: "${shortened(building)}: $what"

/** The arrow of a window with so many [pages], of which it shows the one with the index [page]: a click [turn]s to the next one, and behind the last to the first. */
internal fun turnPage(page: Int, pages: Int, turn: (Int) -> Unit): MenuEntry {
    val isLast = page >= pages - 1
    val lines = listOf(line(if (isLast) "Click to go back to page 1" else "Click for the next one", NamedTextColor.YELLOW))
    return MenuEntry(picture(Material.ARROW, "Page ${page + 1} of $pages", lines)) { turn(if (isLast) 0 else page + 1) }
}

/** Nothing but [entries], which are asked for again after each click. At most six rows are shown. [own] is as [atOwn]. */
internal class ClickMenu(
    private val server: Server,
    val title: String,
    override val colony: Colony,
    private val own: (ItemStack) -> ((Player) -> Unit)? = { null },
    private val entries: () -> List<MenuEntry>,
) : Clickable {
    private val shown = entries().take(MOST)
    private val menu: Inventory = server.createInventory(this, rowsFor(shown.size), text(title))

    init {
        shown.forEachIndexed { slot, entry -> menu.setItem(slot, entry.picture) }
    }

    override fun at(slot: Int) = shown.getOrNull(slot)?.click

    override fun rightAt(slot: Int) = shown.getOrNull(slot)?.right ?: Right.MANAGE

    override fun atOwn(item: ItemStack) = own(item)

    override fun again() = ClickMenu(server, title, colony, own, entries)

    override fun getInventory(): Inventory = menu

    private companion object {
        const val MOST = 54
    }
}
