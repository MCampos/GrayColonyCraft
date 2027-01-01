package graycolonycraft.building

import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Directional
import org.bukkit.block.data.FaceAttachable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Rail
import org.bukkit.block.data.type.Bell
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.PointedDripstone
import org.bukkit.entity.EnderCrystal
import org.bukkit.entity.Entity
import org.bukkit.entity.Hanging
import org.bukkit.entity.LeashHitch
import org.bukkit.entity.Vehicle
import org.bukkit.util.BoundingBox

// What else changes in the world when a block of the ground goes, or when dirt comes to a place. The menu names it, or the builder waits.

private val sides = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
private val allSides = sides + BlockFace.UP + BlockFace.DOWN

/** So far water reaches to farmland, and so many blocks up. */
private const val WET = 4

/** What stands on more of its own kind. */
internal val columns = setOf(Material.CACTUS, Material.SUGAR_CANE, Material.BAMBOO)

/** What grows over the sides of others, on as many as it has faces. */
private val clinging = setOf(Material.VINE, Material.GLOW_LICHEN, Material.SCULK_VEIN, Material.RESIN_CLUMP)

/** What hangs under a block without saying so in its data. */
private val underneath = Tag.CEILING_HANGING_SIGNS.values + setOf(
    Material.SPORE_BLOSSOM, Material.HANGING_ROOTS, Material.WEEPING_VINES, Material.WEEPING_VINES_PLANT, Material.CAVE_VINES, Material.CAVE_VINES_PLANT,
    Material.PALE_HANGING_MOSS,
)

/** What may count as solid and still needs a block below it. */
private val standing = listOf(
    Tag.DOORS, Tag.PRESSURE_PLATES, Tag.STANDING_SIGNS, Tag.BANNERS, Tag.CANDLE_CAKES, Tag.CANDLES, Tag.WOOL_CARPETS,
).flatMap { it.values }.toSet() + columns + setOf(
    Material.CAKE, Material.REPEATER, Material.COMPARATOR, Material.AZALEA, Material.FLOWERING_AZALEA, Material.BIG_DRIPLEAF,
    Material.BIG_DRIPLEAF_STEM, Material.SMALL_DRIPLEAF, Material.CHORUS_PLANT, Material.CHORUS_FLOWER,
)

/** Where the block is that holds this one, for what hangs on a side of it. Null: it does not hang. */
internal fun Block.holder(): BlockFace? {
    val data = blockData
    return when {
        data is FaceAttachable && data is Directional -> when (data.attachedFace) {
            FaceAttachable.AttachedFace.FLOOR -> BlockFace.DOWN
            FaceAttachable.AttachedFace.CEILING -> BlockFace.UP
            FaceAttachable.AttachedFace.WALL -> data.facing.oppositeFace
        }
        data is Bell -> when (data.attachment) {
            Bell.Attachment.FLOOR -> BlockFace.DOWN
            Bell.Attachment.CEILING -> BlockFace.UP
            else -> data.facing
        }
        data is Lantern -> if (data.isHanging) BlockFace.UP else BlockFace.DOWN
        data is PointedDripstone -> data.verticalDirection.oppositeFace
        data !is Directional -> null
        type == Material.COCOA -> data.facing
        type == Material.AMETHYST_CLUSTER || type.name.endsWith("_AMETHYST_BUD") -> data.facing.oppositeFace
        isOnAWall() -> data.facing.oppositeFace
        else -> null
    }
}

private fun Block.isOnAWall() = type == Material.LADDER || type == Material.TRIPWIRE_HOOK || "WALL_" in type.name && "HANGING" !in type.name

/** Whether this breaks off or falls when the block on its [side] goes. When it hangs and does not say where, it is taken to hang there. */
private fun Block.needs(side: BlockFace): Boolean {
    val data = blockData
    if (type == Material.SCAFFOLDING) return side != BlockFace.UP
    if (type in clinging) return data !is MultipleFacing || side in data.allowedFaces && data.hasFace(side)
    if (type in underneath) return side == BlockFace.UP
    if (data is Rail && data.shape.name == "ASCENDING_$side") return true
    holder()?.let { return it == side }
    if (isOnAWall() || type == Material.COCOA || Tag.LANTERNS.isTagged(type)) return true
    return (side == BlockFace.DOWN && (!type.isSolid || type in standing || type.hasGravity()))
}

/** What breaks off or falls by itself and is no loss: what grows wild, and sand that nobody has put there. Nor is fire. */
private fun Block.isNobodys() = Tag.FIRE.isTagged(type) || (type in wildPlants || type in hillBlocks) && this !in PlacedGround

/** The other half of a door or a tall plant, or more of the same cane. It goes with this one, as when a player digs. */
private fun Block.isOneWith(other: Block) = type == other.type && (type in columns || (blockData as? Bisected)?.half == Bisected.Half.TOP && Tag.STAIRS.isTagged(type).not())

/**
 * All that breaks off or falls when this block goes, and that may be somebody's; also what is on that again, as an anvil on sand. It can be
 * outside the place too. What [isListed] goes before this one, or was confirmed to go, and is not in the answer.
 */
internal fun Block.loosened(isListed: (Block) -> Boolean): List<Block> {
    val all = linkedSetOf(this)
    val open = ArrayDeque(all)
    val answer = mutableListOf<Block>()
    while (open.isNotEmpty()) {
        val gone = open.removeFirst()
        for (side in allSides) {
            val block = gone.getRelative(side)
            if (block.isEmpty || block.isLiquid || block in all || isListed(block) || !block.needs(side.oppositeFace)) continue
            all += block
            // Whoever put the answer there has to take it away first, and what is on it.
            if (block.isNobodys() || block.isOneWith(gone)) open += block else answer += block
        }
    }
    return answer
}

/** Water or lava that would run to where this block is now. Where dirt [isFilled] in afterwards it may, when it gets no further from there. */
internal fun Block.floodedBy(isFilled: (Block) -> Boolean): Block? {
    val liquid = (sides + BlockFace.UP).map(::getRelative).find { it.holdsLiquid() } ?: return null
    if (!isFilled(this) || liquid.type == Material.LAVA) return liquid
    return liquid.takeIf { (sides + BlockFace.DOWN).map(::getRelative).any { !it.type.isSolid && !it.holdsLiquid() && !isFilled(it) } }
}

/** Farmland or sugar cane that has no water any more when dirt comes to this place, where water is now, and to all that [isFilled]. */
internal fun Block.driedBy(isFilled: (Block) -> Boolean): Block? {
    if (!holdsLiquid()) return null
    fun Block.isWet() = holdsLiquid() && type != Material.LAVA && this != this@driedBy && !isFilled(this)
    fun around(block: Block, ys: IntRange) = ys.asSequence().flatMap { y ->
        (-WET..WET).asSequence().flatMap { x -> (-WET..WET).asSequence().map { z -> block.getRelative(x, y, z) } }
    }
    return around(this, -1..0).find { it.type == Material.FARMLAND && !isFilled(it) && around(it, 0..1).none { water -> water.isWet() } }
        ?: sides.map { getRelative(it).getRelative(BlockFace.UP) }
            .find { it.type == Material.SUGAR_CANE && sides.none { side -> it.getRelative(BlockFace.DOWN).getRelative(side).isWet() } }
}

/** A picture, a frame or a lead that hangs on this block, or null. */
internal fun Block.hangsOn(): Entity? {
    val here = BoundingBox.of(this)
    return world.getNearbyEntities(here.clone().expand(0.2)) { it is Hanging }.map { it as Hanging }.find {
        if (it is LeashHitch) it.location.block == this else it.boundingBox.shift(it.attachedFace.direction.multiply(0.2)).overlaps(here)
    }
}

/** Something that does not live and would be stuck in dirt here: a cart, a boat, a frame, a crystal. Items are pushed out by the game. */
internal fun Block.stuckIn(): Entity? = BoundingBox.of(this).let { here ->
    world.getNearbyEntities(here.clone().expand(1.0)) { (it is Vehicle || it is Hanging || it is EnderCrystal) && it.boundingBox.overlaps(here) }.firstOrNull()
}

private fun Entity.what() = "a ${type.key.key.replace('_', ' ')}"

/** Why this block cannot go now, for all that would happen elsewhere, or null. [isListed] and [isFilled]: what was confirmed. */
internal fun Block.whyNotLoosen(isListed: (Block) -> Boolean, isFilled: (Block) -> Boolean): String? =
    loosened(isListed).firstOrNull()?.let { "${it.describe()} is in the way: it would come loose when ${describe()} is removed" }
        ?: hangsOn()?.let { "${it.what()} is in the way: it hangs on ${describe()}" }
        ?: floodedBy(isFilled)?.let { "${it.describe()} would flow in when ${describe()} is removed" }

/** Why dirt cannot come here now, for all that would happen besides, or null. What lives here is another question. */
internal fun Block.whyNotCover(isFilled: (Block) -> Boolean): String? =
    stuckIn()?.let { "${it.what()} is in the way at ${place()}" }
        ?: getRelative(BlockFace.DOWN).takeIf { it.isTilled() && !isFilled(it) }?.let { "${it.describe()} is in the way: it would turn to dirt" }
        ?: driedBy(isFilled)?.let { "${it.describe()} would lose its water when dirt comes to ${place()}" }

/** Farmland and paths turn to dirt when a block comes over them. */
internal fun Block.isTilled() = type == Material.FARMLAND || type == Material.DIRT_PATH
