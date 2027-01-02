package graycolonycraft.road

import graycolonycraft.building.GroundJob
import graycolonycraft.building.Groundwork
import graycolonycraft.building.Part
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Taken
import graycolonycraft.building.at
import graycolonycraft.building.blockAt
import graycolonycraft.building.describe
import graycolonycraft.building.floodedBy
import graycolonycraft.building.hangsOn
import graycolonycraft.building.hillBlocks
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.isFree
import graycolonycraft.building.isNothingToKeep
import graycolonycraft.building.isOf
import graycolonycraft.building.loosened
import graycolonycraft.building.stuckIn
import graycolonycraft.building.whyKept
import graycolonycraft.building.wildPlants
import graycolonycraft.life.withArticle
import graycolonycraft.lumber.JUDGED
import graycolonycraft.lumber.PlacedLogs
import graycolonycraft.lumber.TreeKind
import graycolonycraft.lumber.isLoadedAround
import graycolonycraft.lumber.judge
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.type.Leaves

// What of the land a road may change, and what has to be done to it. Server thread only, and the place must be loaded.

/** A shovel makes a path out of these. */
internal val shapeable = setOf(Material.DIRT, Material.GRASS_BLOCK, Material.PODZOL, Material.MYCELIUM, Material.COARSE_DIRT, Material.ROOTED_DIRT)

/** How far up or down it looks for the ground. */
private const val FAR = 12

private val PATH = Part("dirt_path")
private val DIRT = Part("dirt")

/** What grows by itself, or hill, that nobody has put there. A log is another question, see [treeAt]. */
private fun Block.isNatures(): Boolean = when {
    Tag.LEAVES.isTagged(type) -> (blockData as? Leaves)?.isPersistent == false
    type in wildPlants || type in hillBlocks -> this !in PlacedGround
    else -> false
}

/** All logs of the tree that the log [this] belongs to. Null: it is none, or somebody may have built with it. */
private fun Block.treeAt(): List<Block>? {
    if (TreeKind.of(type) == null || !world.isLoadedAround(x, z, JUDGED)) return null
    return judge(this) { if (it in PlacedLogs) "somebody has put it there" else null }.tree?.logs
}

/** The [stretch] of a road as a [GroundJob] sees it. [isRepair]: nothing is dug. [mayFell] says whether a log may go that is not in the way itself. */
internal class RoadBed(
    private val stretch: Stretch,
    private val state: RoadState,
    override val goesOn: Boolean,
    /** False: it is only thought of. */
    private val confirms: Boolean = true,
    private val mayFell: (Block) -> Boolean,
) : GroundJob.Bed {
    override fun look(world: World): Groundwork {
        val work = Groundwork()
        if (state == RoadState.TAKING_UP) return work
        fun block(at: Spot) = world.getBlockAt(at.x, at.y, at.z)
        fun take(block: Block, yours: Boolean = false) {
            if (confirms) PlacedGround.confirm(block)
            work.clear[block.at()] = Taken(block.type, yours)
        }
        if (state == RoadState.LAYING) {
            for (at in stretch.room) block(at).let { block ->
                if (block.isEmpty || block.isFree() && block.type !in wildPlants) return@let
                if (block.isNatures()) take(block)
                else block.treeAt()?.filter { it == block || mayFell(it) }?.forEach { take(it) }
            }
            // The torch of another road goes before the ground that it stands on.
            for ((cell, part) in stretch.old.parts) if (part === TORCH) world.blockAt(stretch.site.at(cell)).let { if (it.isOf(part)) take(it, yours = true) }
            for (at in stretch.surface) block(at).let { block ->
                val cell = stretch.cellOf(at)
                val isThere = block.isEmpty || block.isOf(stretch.blueprint.parts[cell]) || block.isOf(stretch.old.parts[cell]) ||
                    at in stretch.shapedSet && (block.type in shapeable || block.isOf(ANY_SURFACE))
                // Earth that somebody has put into a hole is ground all the same.
                if (!isThere && !block.holdsLiquid()) if (block.isNatures()) take(block) else if (block.type in shapeable) take(block, yours = true)
            }
        }
        for (at in stretch.surface) {
            // Only under what is still to be laid, or a repair would fill every cave that somebody digs later.
            val top = block(at)
            if (top.type.isSolid && at !in work.clearedSpots()) continue
            val lowest = if (at in stretch.shapedSet) 0 else 1
            for (down in lowest..MOST_MOVED + 1) {
                val below = block(at.copy(y = at.y - down))
                if (below.type.isSolid && down > 0) break
                if (!below.type.isSolid && below.isNothingToKeep()) work.fill += below.at()
            }
        }
        return work
    }

    private fun Groundwork.clearedSpots() = clear.keys.mapTo(HashSet()) { Spot(it.x, it.y, it.z) }

    override fun whyNot(world: World): String? = if (state != RoadState.LAYING) null else stretch.room.map { world.getBlockAt(it.x, it.y, it.z) }
        .find { TreeKind.of(it.type) != null && !world.isLoadedAround(it.x, it.z, JUDGED) }?.let { "nobody is near, and the trees there are not loaded" }

    override fun toShape(world: World): Map<Block, Part> {
        if (state != RoadState.TAKING_UP) return stretch.shaped.map { world.getBlockAt(it.x, it.y, it.z) }
            .filter { it.type in shapeable && !it.getRelative(BlockFace.UP).type.isSolid }.associateWith { PATH }
        return stretch.surface.map { world.getBlockAt(it.x, it.y, it.z) }.filter { it.type == Material.DIRT_PATH }.associateWith { DIRT }
    }
}

/** The land of [world] for a road that is thought of. [isOwn]: whether a place is on the land of the colony. [around] is what is there already. */
internal class RealLand(private val world: World, private val around: Around, private val titleAt: (Flat) -> String?, private val isOwn: (Flat) -> Boolean) : Land {
    private val name = world.key.toString()
    private val roads = around.roads.filter { it.world == name }
    private val felled = HashMap<Block, Boolean>()

    /** They make room, and come back. */
    private val torches = roads.flatMap { road -> road.shape.torches.filter { it.flat !in road.shape.surface } }.toHashSet()

    private fun block(at: Spot) = world.getBlockAt(at.x, at.y, at.z)
    private fun inTheWay(block: Block) = "${block.describe().replaceFirstChar(Char::uppercase)} is in the way."

    override fun groundAt(at: Flat, near: Int): Ground? {
        fun no(reason: String) = Ground(near, refusal = reason)
        if (!isOwn(at)) return no("A road has to stay on your land, one block away from its edge.")
        titleAt(at)?.let { return no("The place of $it is in the way.") }
        if (!world.isLoadedAround(at.x, at.z, 2)) return no("This place is too far away to see. Stand nearer to the middle of the road.")
        for (road in roads) road.shape.surface[at]?.let { (spot, row) ->
            val one = road.shape.rows[row]
            if (one.isBridge || one.lie != Lie.Flat) return no("Another road has a slope or a bridge here. Cross it where it is level.")
            return Ground(spot.y, isRoad = true)
        }
        var y = near.coerceIn(world.minHeight + 1, world.maxHeight - HEADROOM - 2)
        fun isGround(y: Int) = world.getBlockAt(at.x, y, at.z).run { holdsLiquid() || type.isSolid && !Tag.LEAVES.isTagged(type) && !Tag.LOGS.isTagged(type) }
        var steps = 0
        if (isGround(y)) while (isGround(y + 1)) {
            y++
            if (++steps > FAR || y >= world.maxHeight - HEADROOM - 2) return Ground(y)
        } else while (!isGround(y)) {
            y--
            if (++steps > FAR || y <= world.minHeight) return null
        }
        val top = world.getBlockAt(at.x, y, at.z)
        if (top.holdsLiquid()) return if (top.type == Material.LAVA) no("There is lava here.") else Ground(y, isWater = true)
        if (top.type !in hillBlocks && top.type != Material.DIRT_PATH) return no(inTheWay(top))
        return Ground(y)
    }

    override fun whyNot(at: Spot, ground: Ground, isBridge: Boolean): String? {
        val top = block(at)
        // The side of a bridge is no part of the way, so nobody has asked about its place yet.
        if (isBridge && !isOwn(at.flat)) return "A road has to stay on your land, one block away from its edge."
        if (isBridge) titleAt(at.flat)?.let { return "The place of $it is in the way." }
        for (up in 1..HEADROOM) at.copy(y = at.y + up).takeUnless { it in torches && !isBridge }?.let { whyNotTake(block(it), isTop = false) }?.let { return it }
        if (ground.isRoad) return null
        // On a hill, sand over the road would fall in.
        block(at.copy(y = at.y + HEADROOM + 1)).takeIf { it.type.hasGravity() }?.let { return inTheWay(it) }
        whyNotTake(top, isTop = at.y == ground.y)?.let { return it }
        if (isBridge) return null
        for (y in at.y - 1 downTo minOf(ground.y + 1, at.y)) {
            val below = block(at.copy(y = y))
            if (!below.type.isSolid && !below.isNothingToKeep()) return inTheWay(below)
            below.stuckIn()?.let { return "${withArticle(it).replaceFirstChar(Char::uppercase)} is in the way at ${below.x}, ${below.y}, ${below.z}." }
        }
        return null
    }

    /** Why [block] cannot make room for a road. [isTop]: it is the top of the ground. */
    private fun whyNotTake(block: Block, isTop: Boolean): String? {
        block.hangsOn()?.let { return "${withArticle(it).replaceFirstChar(Char::uppercase)} is in the way at ${block.x}, ${block.y}, ${block.z}." }
        if (block.isEmpty || block.isFree() && (block.type !in wildPlants || block !in PlacedGround)) return null
        if (block.holdsLiquid()) return if (block.type == Material.LAVA) "There is lava here." else "Water is in the way at ${block.x}, ${block.y}, ${block.z}."
        val isNatures = when {
            TreeKind.of(block.type) != null -> felled.getOrPut(block) { block.treeAt() != null }
            isTop && (block.type in shapeable || block.type == Material.DIRT_PATH) -> true
            block.type in hillBlocks -> block.isNatures() && (block.isThick() || block.getRelative(BlockFace.DOWN).isThick())
            else -> block.isNatures()
        }
        if (!isNatures || block.whyKept() != null) return inTheWay(block)
        block.loosened { it.isNatures() }.find { Spot(it.x, it.y, it.z) !in torches }?.let { return inTheWay(it) }
        return block.floodedBy { false }?.let { "${it.describe().replaceFirstChar(Char::uppercase)} is too close: it would run onto the road." }
    }

    /** No wall is two blocks thick each way. */
    private fun Block.isThick() = listOf(-1, 1).any { x ->
        listOf(-1, 1).any { z -> listOf(x to 0, 0 to z, x to z).all { (dx, dz) -> getRelative(dx, 0, dz).type in hillBlocks } }
    }

    override fun takesTorch(at: Spot): Boolean {
        val flat = at.flat
        if (!isOwn(flat) || titleAt(flat) != null || roads.any { flat in it.shape.surface } || !world.isLoadedAround(at.x, at.z, 2)) return false
        val here = block(at)
        val below = here.getRelative(BlockFace.DOWN)
        // Nothing that somebody has planted goes for a torch.
        return (here.isEmpty || here.isFree() && here !in PlacedGround) && below.type.isOccluding && below.type in hillBlocks && !below.type.hasGravity()
    }
}
