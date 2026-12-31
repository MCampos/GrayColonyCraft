package graycolonycraft.placing

import graycolonycraft.feature.MenuEntry
import net.kyori.adventure.text.Component.text
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import java.util.UUID

/** A menu with pictures that the [owner] can click on. Others only look. [Placing] hears the clicks. */
internal interface Clickable : LookOnly {
    val owner: UUID

    /** What a click on this slot does, or null. */
    fun at(slot: Int): ((Player) -> Unit)?

    /** The same menu as it is now. */
    fun again(): Clickable
}

/** Nothing but [entries], which are asked for again after each click. At most six rows are shown. */
internal class ClickMenu(
    private val server: Server,
    val title: String,
    override val owner: UUID,
    private val entries: () -> List<MenuEntry>,
) : Clickable {
    private val shown = entries().take(MOST)
    private val menu: Inventory = server.createInventory(this, rowsFor(shown.size), text(title))

    init {
        shown.forEachIndexed { slot, entry -> menu.setItem(slot, entry.picture) }
    }

    override fun at(slot: Int) = shown.getOrNull(slot)?.click

    override fun again() = ClickMenu(server, title, owner, entries)

    override fun getInventory(): Inventory = menu

    private companion object {
        const val MOST = 54
    }
}
