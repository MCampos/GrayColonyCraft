package graycolonycraft.placing

import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Builds
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.staysShut
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.type.Chest
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.inventory.ItemStack

/**
 * Keeps the block that a building begins with, and with it what lies in its chest. Only a player can break it, when no building is
 * recorded there or when the block is all of it and he may build there, and then it is the item again. [builds] is null when the database cannot be used.
 */
class CoreGuard(private val builds: Builds?, private val colonies: ColonyService? = null) : Listener {
    private fun isCore(block: Block) = titleAt(block) != null

    /** What the building with this block is called; null when it is an ordinary block. */
    private fun titleAt(block: Block): String? =
        builds?.withCore(block)?.let(builds::title) ?: BuildingItem.blueprintOf(block)?.title

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        val title = titleAt(event.block) ?: return
        val building = builds?.withCore(event.block)
        if (building != null) {
            // While the database cannot be used, nobody could store that it is gone.
            if (building.isOwnersBox && builds.knowsAll() && colonies?.friends?.may(event.player.uniqueId, Right.BUILD, builds.colonyOf(building)) == true) return
            event.isCancelled = true
            event.player.refuse("This belongs to the $title and cannot be broken.")
        } else if (builds?.knowsAll() != true) {
            event.isCancelled = true
            event.player.refuse("This is a $title. The colony database cannot be used. ${staysShut(event.block.type.key.key)}")
        }
    }

    /**
     * Its own drop is an ordinary chest or lectern; that one becomes the item. The contents are in the same list and stay as they are. There
     * may be ordinary chests among them, and in creative mode or by a game rule there may be no drop of its own: so only when more
     * of them drop than were in it. All of them are alike, so it does not matter which.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockDropItemEvent) {
        val blueprint = BuildingItem.blueprintOf(event.blockState) ?: return
        val plain = ItemStack.of(event.blockState.type)
        val inside = (event.blockState as? Container)?.snapshotInventory?.contents.orEmpty()
            .filterNotNull().filter(plain::isSimilar).sumOf { it.amount }
        val dropped = event.items.filter { plain.isSimilar(it.itemStack) }
        if (dropped.sumOf { it.itemStack.amount } <= inside) return
        dropped.find { it.itemStack.amount == 1 }?.itemStack = BuildingItem.of(blueprint)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        val chest = event.blockPlaced.blockData as? Chest ?: return
        val side = when (chest.type) {
            Chest.Type.SINGLE -> return
            // Where its other half is, for who looks the way the chest does.
            Chest.Type.LEFT -> Side.RIGHT
            Chest.Type.RIGHT -> Side.LEFT
        }
        val way = Look.valueOf(chest.facing.name).turnedTo(side)
        val title = titleAt(event.blockPlaced.getRelative(way.dx, 0, way.dz)) ?: return
        event.isCancelled = true
        event.player.refuse("This chest would join up with the one of the $title. Leave a block between them.")
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockBurnEvent) {
        if (isCore(event.block)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockExplodeEvent) {
        event.blockList().removeIf(::isCore)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityExplodeEvent) {
        event.blockList().removeIf(::isCore)
    }

    /** A wither, for one. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) {
        if (isCore(event.block)) event.isCancelled = true
    }

    // The game pushes no chest, but another block that starts a building may be one that it does push.

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) {
        if (event.blocks.any(::isCore)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) {
        if (event.blocks.any(::isCore)) event.isCancelled = true
    }
}
