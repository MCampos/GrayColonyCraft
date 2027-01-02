package graycolonycraft.cook

import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Furnace
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.player.PlayerRecipeBookClickEvent
import org.bukkit.inventory.FurnaceInventory
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/** In the data of an oven: what the cook has put in, see [Oven.holds]. Worlds have it: never change it. */
internal val HOLDS = NamespacedKey("graycolonycraft", "cook")

/** The cook's. */
internal val COOKS = OvenTrade(HOLDS, Dish.ofRaw.mapValues { it.value.product }, setOf(Material.FURNACE, Material.SMOKER))

/**
 * Whoever puts something into an oven that one of the [trades] makes something of, or fuel while there is nothing else in it, has it for himself
 * until it is empty again: what is his cannot be told from the worker's any more. Fuel for what the worker has put in is a help. Everything else that
 * somebody could put in the worker sees by itself.
 */
internal object OvenMarks : Listener {
    /** A feature with ovens of its own adds its trade at its start. */
    val trades: MutableSet<OvenTrade> = mutableSetOf(COOKS)

    /** The slot for what is to be cooked. */
    private const val RAW = 0
    private const val FUEL = 1

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: InventoryClickEvent) {
        val own = event.whoClicked.inventory
        val put = when {
            event.rawSlot >= event.view.topInventory.size -> event.currentItem.takeIf { event.isShiftClick }
            event.rawSlot != RAW && event.rawSlot != FUEL -> null
            event.click == ClickType.NUMBER_KEY -> own.getItem(event.hotbarButton)
            event.click == ClickType.SWAP_OFFHAND -> own.itemInOffHand
            else -> event.cursor
        }
        gets(event.view.topInventory, put)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: InventoryDragEvent) {
        if (RAW in event.rawSlots || FUEL in event.rawSlots) gets(event.view.topInventory, event.oldCursor)
    }

    /** The book fills the oven without a click in it. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: PlayerRecipeBookClickEvent) = isHis(event.player.openInventory.topInventory)

    /** Out of a hopper. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: InventoryMoveItemEvent) = gets(event.destination, event.item)

    private fun gets(oven: Inventory, item: ItemStack?) {
        if (oven !is FurnaceInventory || item == null) return
        val isInUse = listOf(oven.smelting, oven.result).any { it?.isEmpty == false }
        // From now on nobody can tell whose bucket lies in there.
        if (item.type == Material.BUCKET || item.type == Material.LAVA_BUCKET) (oven.getHolder(false) as? Furnace)?.persistentDataContainer?.remove(LAVA)
        isHis(oven) { item.type in it.makes || (item.type.isFuel && !isInUse) }
    }

    /** For those trades that [concerns] says. */
    private fun isHis(oven: Inventory, concerns: (OvenTrade) -> Boolean = { true }) {
        // Not a snapshot: the mark goes from the oven itself.
        val data = (oven.getHolder(false) as? Furnace)?.persistentDataContainer ?: return
        trades.filter(concerns).forEach { data.remove(it.mark) }
    }
}
