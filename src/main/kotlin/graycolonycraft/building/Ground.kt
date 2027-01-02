package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.hutsign.isHutSign
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Campfire
import org.bukkit.block.Chest
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Waterlogged
import org.bukkit.entity.Animals
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.BlockInventoryHolder
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.util.BoundingBox

// Everything that reads or changes blocks. Server thread only.

// A new block updates its neighbours, and those look at theirs. Neither may load a chunk. A builder stands here too.
internal const val EDGE = 2

/** Whether every chunk is loaded that building here can touch. */
internal fun World.hasLoaded(site: Site, blueprint: Blueprint): Boolean {
    val corners = listOf(
        site.at(Cell(-EDGE, 0, -EDGE)),
        site.at(Cell(blueprint.width - 1 + EDGE, 0, blueprint.depth - 1 + EDGE)),
    )
    val xs = (corners.minOf { it.x } shr 4)..(corners.maxOf { it.x } shr 4)
    val zs = (corners.minOf { it.z } shr 4)..(corners.maxOf { it.z } shr 4)
    return xs.all { x -> zs.all { z -> isChunkLoaded(x, z) } }
}

internal fun World.blockAt(position: BlockPosition): Block = getBlockAt(position.x, position.y, position.z)

/** Air, something a player can build over, or a sign of ours, which makes way. Not water or lava: it would flow into the building. */
internal fun Block.isFree(): Boolean = isReplaceable && !holdsLiquid() || isHutSign()

// These have water in them without being called a liquid.
internal val waterPlants = setOf(Material.SEAGRASS, Material.TALL_SEAGRASS, Material.KELP, Material.KELP_PLANT)

/** Water or lava, or a block with water in it. */
internal fun Block.holdsLiquid(): Boolean =
    isLiquid || type in waterPlants || (blockData as? Waterlogged)?.isWaterlogged == true

/** Whether items lie in this block. Of a double chest only this half counts. */
internal fun Block.holdsThings(): Boolean = when (val state = getState(false)) {
    is Chest -> !state.blockInventory.isEmpty
    is BlockInventoryHolder -> !state.inventory.isEmpty
    // It has items, but no inventory.
    is Campfire -> (0 until state.size).any { state.getItem(it)?.isEmpty == false }
    else -> false
}

internal fun Block.place() = "$x, $y, $z"

internal fun Block.describe() = "${type.key.key.replace('_', ' ')} at ${place()}"

/** Somebody or something alive whose body is in a cell of [step], and that cell; null when nobody would be built in. */
internal fun World.livingIn(site: Site, step: Step): Pair<LivingEntity, String>? =
    step.parts.keys.map { blockAt(site.at(it)) }.firstNotNullOfOrNull { block ->
        livingAt(BoundingBox.of(block)).find { it !is Player || it.gameMode != GameMode.SPECTATOR }?.let { it to block.place() }
    }

internal fun World.livingAt(place: BoundingBox): List<LivingEntity> =
    getNearbyEntities(place.clone().expand(1.0)) { it is LivingEntity && it.boundingBox.overlaps(place) }.filterIsInstance<LivingEntity>()

/** The animals at [places] that anybody may push aside: not those on a lead, in a boat, under a rider, or made by another plugin. */
internal fun World.animalsIn(places: List<BlockPosition>): List<Animals> =
    places.flatMap { livingAt(BoundingBox.of(blockAt(it))) }.filterIsInstance<Animals>().distinct()
        .filter { !it.isLeashed && !it.isInsideVehicle && it.passengers.isEmpty() && !it.hasMetadata("NPC") }

internal fun LivingEntity.describe(): String =
    if (this is Player) name else "something alive (${type.key.key.replace('_', ' ')})"

/** Whether the block is of the type that the plan wants. Only the type counts: a door may stand open by now. */
internal fun Block.isOf(part: Part?): Boolean = part != null &&
    type.key.key.let { if (part.insteadOf.isEmpty()) it == part.block || it in part.alsoFine else it !in part.insteadOf }

internal fun World.stands(site: Site, step: Step): Boolean =
    step.parts.all { (cell, part) -> blockAt(site.at(cell)).isOf(part) }

/** What [place] says when the item for the step is not in the chest any more. */
internal const val ITEM_GONE = "somebody has taken its item out of the chest"

/**
 * Places [step] on behalf of [owner], the way the server does it for a player: the blocks are put in, the event is
 * fired, and only then they count. Null when the step was put there, otherwise the reason why not. After a refusal the world
 * is as it was; when a listener has put something else into a cell, that stays and the other cells are as they were.
 * The caller has checked that the cells are free and that nobody is in them.
 *
 * A block of the step that a listener has laid something into is never taken back. When that happens during the event and
 * nobody refuses, the step counts as put there, but it is not paid and the neighbours do not hear of it.
 *
 * One item is taken out of [payer] after the event and before the neighbours hear of the step; no payer: it costs nothing.
 * Without the item the step is taken back. When a reason is returned nothing was taken. Listeners run in here, and any of
 * them may change the chest.
 *
 * [whyNot] is asked after the event, when the old blocks are back and nothing is paid: a reason ends it there.
 *
 * What the neighbours do when they hear of the step is not looked at here: they may break it off again, and then it has
 * dropped its item. So with null it is paid, but the caller has to look whether it still stands. The same after an error
 * while they hear of it: with a payer the step is paid, and it stays when it is there; otherwise the whole step is taken back.
 */
internal fun World.place(site: Site, step: Step, owner: Player, payer: Payer? = null, whyNot: () -> String? = { null }): String? {
    val new: List<Pair<Block, BlockData>> = step.parts.map { (cell, part) ->
        blockAt(site.at(cell)) to owner.server.createBlockData(site.blockString(part))
    }
    val item = plain(step.item)
    val against = blockAt(site.at(step.against))
    val before = new.map { (block, _) -> block.state }
    // Never a block that a listener has laid something into.
    fun takeBack(which: (Block, BlockData) -> Boolean = { _, _ -> true }) =
        before.filterIndexed { i, _ -> new[i].let { (block, data) -> which(block, data) && !block.holdsThings() } }.forEach { it.update(true, false) }
    // Nor what a listener has put there instead.
    fun takeBackOurs() = takeBack { block, data -> block.blockData == data }

    try {
        new.forEach { (block, data) -> block.setBlockData(data, false) }
        val event = if (before.size == 1) {
            BlockPlaceEvent(new[0].first, before[0], against, item, owner, true, EquipmentSlot.HAND)
        } else {
            BlockMultiPlaceEvent(before, against, item, owner, true, EquipmentSlot.HAND)
        }
        owner.server.pluginManager.callEvent(event)
        if (event.isCancelled || !event.canBuild()) {
            takeBackOurs()
            return "another plugin or a protected area does not allow the block at ${new[0].first.place()}"
        }
        val changed = new.map { (block, data) -> block.blockData != data }
        // Putting the old block back, even for a moment, would destroy the things. So the step stands as it is.
        if (true !in changed && new.any { (block, _) -> block.holdsThings() }) return null
        takeBackOurs()
        if (true in changed) {
            return "another plugin has changed the block at ${new[changed.indexOf(true)].first.place()}"
        }
        // All is as it was before, but for what a listener has done elsewhere.
        whyNot()?.let { return it }
        if ((if (payer is Hands) payer.pay(step.item, 1, new[0].first.at()) else payer?.take(step.item)) == false) return ITEM_GONE
    } catch (e: Throwable) {
        takeBackOurs()
        throw e
    }
    // Paid before the neighbours hear of the block, because what they do then, a drop for example, is not taken back.
    // Until here they know nothing. Setting a block to what it is already would tell them nothing either; that is why the
    // old blocks were put back first.
    val rest = new.toMutableList()
    try {
        // What a listener puts into a cell that is still to come is lost, also a chest with things in it.
        while (rest.isNotEmpty()) rest.removeAt(0).let { (block, data) -> block.setBlockData(data, true) }
    } catch (e: Throwable) {
        // What is paid and there stays, a door with both halves. When it is not there, nobody can tell whether it was never put
        // or has broken off and dropped its item. Then it is not put again, because that could give an item away.
        // The core is not paid here, and a free step has cost nothing.
        val stays = payer != null && new.dropLast(rest.size).all { (block, data) -> block.type == data.material }
        if (stays) rest.forEach { (block, data) -> block.setBlockData(data, false) } else takeBack()
        throw e
    }
    return null
}

/**
 * Asks by the game's event for each of [blocks] whether it may be taken away on behalf of [owner], and takes none. The reason why not, or null.
 * It may not either when a listener has changed one of [blocks] or of [others].
 */
internal fun whyNotTakeAway(blocks: List<Block>, owner: Player, others: List<Block> = emptyList()): String? {
    val all = blocks + others
    val before = all.map { it.blockData }
    for (block in blocks) {
        val event = BlockBreakEvent(block, owner).apply { isDropItems = false }
        owner.server.pluginManager.callEvent(event)
        if (event.isCancelled || all.map { it.blockData } != before) {
            return "another plugin or a protected area does not allow the block at ${block.place()} to be removed"
        }
    }
    return null
}

/** Takes [blocks], one piece of a building, away when [whyNotTakeAway] allows it. Nothing drops. Null when it is done, otherwise why not. */
internal fun takeDown(blocks: List<Block>, owner: Player): String? {
    whyNotTakeAway(blocks, owner)?.let { return it }
    // The neighbours hear of it when all of it is gone. The other half of a door would break off and drop.
    blocks.forEachIndexed { i, block -> block.setType(Material.AIR, i == blocks.lastIndex) }
    return null
}
