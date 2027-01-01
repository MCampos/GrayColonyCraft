package graycolonycraft.placing

import graycolonycraft.building.Need
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack

/** The holder of a menu out of which nothing can be taken and into which nothing can be put. [Placing] sees to that. */
internal interface LookOnly : InventoryHolder

/** Slots for [count] pictures, in whole rows and at least one. */
internal fun rowsFor(count: Int): Int = maxOf(1, (count + 8) / 9) * 9

internal fun line(words: String, colour: NamedTextColor = NamedTextColor.GRAY): Component =
    text(words, colour).decoration(TextDecoration.ITALIC, false)

/** The item with these [lines] below its name. They also make it another item than the one that a building takes. */
internal fun Need.picture(count: Int, lines: List<Component>): ItemStack =
    picture().apply {
        amount = count.coerceIn(1, maxStackSize)
        editMeta { it.lore(lines) }
    }

/** An item that is only looked at, with a [name] and [lines] below it. */
internal fun picture(material: Material, name: String, lines: List<Component>): ItemStack =
    ItemStack.of(material).apply {
        editMeta {
            it.itemName(text(name))
            it.lore(lines)
        }
    }

/** Characters in a line of text at an item. The game does not break lines there. */
private const val LINE = 40

/** This text in grey, broken between words into lines of at most [LINE] characters, if the words allow it. */
internal fun String.inLines(): List<Component> =
    split(' ').filter { it.isNotEmpty() }.fold(emptyList<String>()) { lines, word ->
        val last = lines.lastOrNull()
        if (last == null || last.length + 1 + word.length > LINE) lines + word else lines.dropLast(1) + "$last $word"
    }.map { line(it) }

/** What is still missing of it, with the numbers. */
internal fun Need.missingPicture(): ItemStack {
    val special = if (special == 0) null else line("Not counted, with a name or the like: $special")
    val lines = listOfNotNull(
        line("Needed: $needed"),
        line("In the chest: $inChest"),
        if (carried == 0) null else line("The builder carries: $carried"),
        special,
        line("Missing: $missing", if (missing == 0) NamedTextColor.GREEN else NamedTextColor.RED),
    )
    return picture(missing, lines)
}

/** What a building still [needs], as it was when the player asked for it. */
internal class MaterialList(server: Server, title: String, needs: List<Need>) : LookOnly {
    private val menu: Inventory = server.createInventory(this, rowsFor(needs.size), text("Material for the $title"))

    init {
        needs.forEachIndexed { slot, need -> menu.setItem(slot, need.missingPicture()) }
    }

    override fun getInventory(): Inventory = menu
}
