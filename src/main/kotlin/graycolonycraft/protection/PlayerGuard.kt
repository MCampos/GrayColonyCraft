package graycolonycraft.protection

import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuildingItem
import graycolonycraft.colony.Right
import graycolonycraft.hutsign.isHutSign
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.data.type.Chest
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFertilizeEvent
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.EntityBlockFormEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityInteractEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.InventoryHolder

/** What breaks under the feet. */
private val trampled = setOf(Material.FARMLAND, Material.TURTLE_EGG)

/** The game calls it a change when somebody only steps on these. */
private val touched = setOf(Material.REDSTONE_ORE, Material.DEEPSLATE_REDSTONE_ORE, Material.BIG_DRIPLEAF)

/** What a visitor may use: the way in and out. */
private fun isWay(type: Material) = type == Material.LEVER ||
    listOf(Tag.DOORS, Tag.TRAPDOORS, Tag.FENCE_GATES, Tag.BUTTONS).any { it.isTagged(type) }

/** The lectern of a Town Hall. `Placing` takes every such click, whatever is in the hand, and shows a menu that is only to look at. */
private fun isTownHall(block: Block) = BuildingItem.blueprintOf(block) === Blueprints.TOWN_HALL

/** Blocks in which things lie, and the ender chest: it takes the right to open chests to use them, and to break them too. */
private fun holdsThings(block: Block) = block.type == Material.ENDER_CHEST || block.getState(false) is InventoryHolder

/** Items for which the game fires no other event, or fires it only when the block has begun to change. */
private fun changesSilently(type: Material) =
    type == Material.BRUSH || type == Material.SHEARS || type.name.endsWith("_SPAWN_EGG")

/** The other half when [block] is one half of a double chest. */
private fun otherHalf(block: Block): Block? {
    val chest = block.blockData as? Chest ?: return null
    val (x, z) = chest.facing.modX to chest.facing.modZ
    return when (chest.type) {
        Chest.Type.SINGLE -> null
        Chest.Type.LEFT -> block.getRelative(-z, 0, x)
        Chest.Type.RIGHT -> block.getRelative(z, 0, -x)
    }
}

/**
 * Keeps blocks from everybody whom the owner has not allowed them. HIGH, so that the listeners of `placing`, at HIGHEST, see a refused click or block
 * as refused and say nothing more.
 */
internal class PlayerGuard(private val claims: Claims) : Listener {
    /** Not `ignoreCancelled`: when only the block or only the item is refused, the event counts as cancelled or not by the block. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        val player = event.player
        when (event.action) {
            Action.PHYSICAL -> if (if (block.type in trampled) claims.refuses(player, claims.of(block)) else claims.shutsOut(player, claims.of(block))) event.isCancelled = true
            Action.LEFT_CLICK_BLOCK -> if (claims.refuses(player, claims.of(block))) event.isCancelled = true
            Action.RIGHT_CLICK_BLOCK -> rightClick(event, block, player)
            else -> Unit
        }
    }

    private fun rightClick(event: PlayerInteractEvent, block: Block, player: Player) {
        val hands = player.inventory
        // As the game decides it: who sneaks with something in a hand uses that, not the block. With only the other hand full the game does
        // nothing with the click of the empty one, but `Placing` shows the list of a building for it.
        val usesBlock = !player.isSneaking ||
            (hands.itemInMainHand.isEmpty && (hands.itemInOffHand.isEmpty || event.hand == EquipmentSlot.HAND))
        if (usesBlock && block.type.isInteractable) {
            if (isWay(block.type)) {
                if (claims.shutsOut(player, claims.of(block))) event.isCancelled = true
                return
            }
            // Our signs and the lectern only show a page, and everybody may read it who is not hostile. The item in the hand is refused already when a sign has shown one.
            val isRead = isTownHall(block) || block.isHutSign()
            if (isRead && claims.isHostile(player, claims.of(block))) {
                event.isCancelled = true
                return
            }
            if (isTownHall(block) || isRead && event.useItemInHand() == Event.Result.DENY) return
            val right = if (isRead) null else if (holdsThings(block)) Right.CHESTS else Right.BLOCKS
            if (right != null && (claims.refuses(player, claims.of(block), right) || claims.refuses(player, otherHalf(block)?.let(claims::of), right))) {
                event.isCancelled = true
                return
            }
        }
        val item = event.item?.type ?: return
        val target = when {
            item.isBlock -> if (block.isReplaceable) block else block.getRelative(event.blockFace)
            changesSilently(item) -> block
            else -> return
        }
        val right = if (BuildingItem.blueprintOf(event.item) != null) Right.BUILD else Right.BLOCKS
        if (claims.refuses(player, claims.of(target), right)) event.setUseItemInHand(Event.Result.DENY)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        val land = claims.of(event.block) ?: return
        if (claims.refuses(event.player, land) || holdsThings(event.block) && claims.refuses(event.player, land, Right.CHESTS)) event.isCancelled = true
    }

    /** Also hears of a building of ours that goes up, see [OwnWork]. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        val blocks = if (event is BlockMultiPlaceEvent) event.replacedBlockStates.map { it.block } else listOf(event.block)
        // A chest that joins one in the claim would open it from outside.
        val joined = otherHalf(event.blockPlaced)
        // And a hopper takes things out of the one above it.
        val opens = joined != null || event.blockPlaced.type == Material.HOPPER
        if ((blocks + listOfNotNull(joined)).any { claims.refuses(event.player, claims.of(it)) || opens && claims.refuses(event.player, claims.of(it), Right.CHESTS) }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerBucketEmptyEvent) {
        if (claims.refuses(event.player, claims.of(event.block))) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerBucketFillEvent) {
        if (claims.refuses(event.player, claims.of(event.block))) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: SignChangeEvent) {
        if (claims.refuses(event.player, claims.of(event.block))) event.isCancelled = true
    }

    /** Tools, arrows and vehicles. A mob goes on as in the game. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) {
        if (event.block.type !in touched && claims.refuses(event.entity, claims.of(event.block))) event.isCancelled = true
    }

    /** A horse with a rider, and the arrow of somebody that hits a button. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityInteractEvent) {
        val land = claims.of(event.block) ?: return
        if (if (event.block.type in trampled) claims.refuses(event.entity, land) else claims.shutsOut(event.entity, land)) event.isCancelled = true
    }

    /** Ice under the boots of somebody with frost walker. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityBlockFormEvent) {
        if (claims.refuses(event.entity, claims.of(event.block))) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockIgniteEvent) {
        val from = event.ignitingBlock
        val land = if (event.ignitingEntity == null && from != null) claims.entered(from, event.block) else claims.of(event.block)
        if (claims.refuses(event.ignitingEntity, land, otherwise = event.ignitingEntity == null && from != null)) event.isCancelled = true
    }

    /** Bone meal. No player: a dispenser. Used outside it lets nothing grow inside, whoever uses it. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockFertilizeEvent) {
        if (claims.refuses(event.player, claims.of(event.block))) {
            event.isCancelled = true
        } else {
            event.blocks.removeIf { claims.entered(event.block, it.block) != null }
        }
    }

    @EventHandler
    fun on(event: PlayerQuitEvent) = claims.forget(event.player)
}
