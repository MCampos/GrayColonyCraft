package graycolonycraft.protection

import graycolonycraft.building.holdsLiquid
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockSpreadEvent
import org.bukkit.event.block.SpongeAbsorbEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.world.PortalCreateEvent
import org.bukkit.event.world.StructureGrowEvent

private val sides = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)

/** Keeps out what flows, moves, burns, grows or blows up from outside of a claim. What starts inside goes on, except explosions. */
internal class NatureGuard(private val claims: Claims) : Listener {
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockFromToEvent) {
        if (claims.entered(event.block, event.toBlock) != null) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockSpreadEvent) {
        if (claims.entered(event.source, event.block) != null) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBurnEvent) {
        if (event.ignitingBlock?.let { claims.entered(it, event.block) } != null) event.isCancelled = true
    }

    /** Lava turns to stone, or concrete powder hardens, because of something beside it. The event does not say what. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockFormEvent) {
        val block = event.block
        if (block.type != Material.LAVA && !Tag.CONCRETE_POWDER.isTagged(block.type)) return
        val causes = (sides + BlockFace.UP).map(block::getRelative)
            .filter { it.type == Material.BLUE_ICE || (it.holdsLiquid() && it.type != Material.LAVA) }
        if (causes.isNotEmpty() && causes.all { claims.entered(it, block) != null }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) {
        // Its head takes the place in front of it.
        val front = event.block.getRelative(event.direction)
        if (claims.entered(event.block, front) != null || movesIn(event.block, event.blocks, event.direction)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) {
        if (movesIn(event.block, event.blocks, event.direction)) event.isCancelled = true
    }

    /** [way] is where the blocks go, also when they are pulled. */
    private fun movesIn(piston: Block, blocks: List<Block>, way: BlockFace) =
        blocks.any { claims.entered(piston, it) != null || claims.entered(piston, it.getRelative(way)) != null }

    // The game breaks, lights and works only what is still in these lists, and hurts whoever is near all the same.

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityExplodeEvent) {
        event.blockList().removeIf { claims.of(it) != null }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockExplodeEvent) {
        event.blockList().removeIf { claims.of(it) != null }
    }

    /** A tree outside stands without its part inside, whoever made it grow. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: StructureGrowEvent) {
        val root = event.location.block
        event.blocks.removeIf { claims.entered(root, it.block) != null }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: SpongeAbsorbEvent) {
        event.blocks.removeIf { claims.entered(event.block, it.block) != null }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockDispenseEvent) {
        val way = (event.block.blockData as? Directional)?.facing ?: return
        if (claims.entered(event.block, event.block.getRelative(way)) != null) event.isCancelled = true
    }

    /**
     * A portal across the border is refused to everybody. Nobody's portal, lit by a dispenser for one, is fine when all of it is on
     * one claim. A new one at the other end needs somebody who may change the land.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PortalCreateEvent) {
        // Without the platform in the End who arrives there falls.
        if (event.reason == PortalCreateEvent.CreateReason.END_PLATFORM) return
        val lands = event.blocks.map { claims.of(it.block) }.distinct()
        if (event.reason == PortalCreateEvent.CreateReason.FIRE && event.entity !is Player && lands.size == 1) return
        if (lands.any { claims.refuses(event.entity, it, otherwise = true) } || lands.size > 1) event.isCancelled = true
    }
}
