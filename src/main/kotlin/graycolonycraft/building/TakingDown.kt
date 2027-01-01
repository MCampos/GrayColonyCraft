package graycolonycraft.building

import graycolonycraft.move.LATER_TICKS
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.TileState
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Directional
import org.bukkit.block.data.FaceAttachable
import org.bukkit.block.data.Hangable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Hanging
import org.bukkit.entity.Player
import org.bukkit.util.BoundingBox

/** What comes back for the [block] that stands in the cell of this step: what was laid there, or the block itself when it only counts as that one, as a used anvil does. */
internal fun Step.itemOf(block: Block): String {
    val part = parts.getValue(cell)
    // Grass and farmland are the dirt that was laid there.
    return block.type.key.key.takeIf { it in part.alsoFine && part.block != "dirt" } ?: item
}

/** These, and the other half of each bed: the two may lie in cells of two steps, and go together, or one of them would break off. */
internal fun List<Block>.withWholeBeds(): List<Block> = flatMap { block ->
    val bed = block.blockData as? Bed ?: return@flatMap listOf(block)
    val other = block.getRelative(if (bed.part == Bed.Part.FOOT) bed.facing else bed.facing.oppositeFace)
    val isOther = other.type == block.type && (other.blockData as? Bed)?.let { it.part != bed.part && it.facing == bed.facing } == true
    if (isOther) listOf(block, other) else listOf(block)
}.distinct()

/** A level whose blocks may stand in a building of another one. [cells]: only there. Null: wherever it has one. */
internal data class OtherLevel(val design: Blueprint, val cells: Set<Cell>? = null)

/**
 * What a builder does who takes a whole building away, for [BuildJob]: the last step of the [blueprint] goes first. Only blocks that the design has in their place
 * are touched, and never the ground below. What carries or holds something of somebody else stays, and so does what keeps water, lava or fire out. What is
 * in a chest is brought away by others; until then the chest stands.
 *
 * All is looked at anew each time, so somebody can take his things away while the builder is at the rest.
 */
internal class TakingDown(
    private val site: Site,
    private val blueprint: Blueprint,
    /** Other levels of it that may be there too, when it was going up from one to the next. */
    others: List<OtherLevel> = emptyList(),
    /** Does the work it gets for the core, which nobody can take away otherwise. */
    private val whileCoreGoes: (Block, () -> String?) -> String? = { _, work -> work() },
) {
    /** What may stand in a cell, and to which step it belongs. The design itself comes first: a block that two levels have there is one of it. */
    private val inCells = HashMap<Cell, MutableList<Pair<Step, Part>>>()

    val steps: List<Step> = run {
        fun know(steps: List<Step>, isIn: (Cell) -> Boolean) = steps.onEach { step ->
            step.parts.filterKeys(isIn).forEach { (cell, part) -> inCells.getOrPut(cell) { mutableListOf() } += step to part }
        }
        know(blueprint.steps) { true }
        val rest = others.flatMap { (design, cells) ->
            fun isIn(cell: Cell) = cells == null || cell in cells
            know(design.steps.reversed().filter { step -> step.parts.any { (cell, part) -> isIn(cell) && blueprint.parts[cell]?.block != part.block } }, ::isIn)
        }
        rest + blueprint.steps.reversed()
    }

    /** From here the builder has taken a block. Whatever somebody puts there later is his. */
    private val gone = HashSet<Cell>()

    /** Where a step stays, and why, by the last look. */
    private var kept: Map<Step, String> = emptyMap()
    private var calm = 0

    /** Since which tick it waits for a chest to be emptied. */
    private val full = HashMap<Step, Int>()

    /** What nobody can do anything about by building on, as in "you are standing on the roof". Null: nothing. */
    var waiting: String? = null
        private set

    /** How many steps of the design are gone. As long as there is more to do than it has steps: none. */
    var done = 0
        private set

    /** Why something stays is the same for a while now: the last water has run off, and no fire is burning down. */
    val isOver: Boolean get() = kept.isEmpty() || calm >= CALM

    /** As in "3 blocks stay there, because ...", for the owner. Null: all is gone. */
    fun whatStays(): String? {
        if (kept.isEmpty()) return null
        val all = kept.entries.groupBy({ it.value }, { it.key }).map { (why, steps) ->
            val places = steps.take(SHOWN).joinToString("; ") { step -> site.at(step.cell).run { "$x, $y, $z" } } + if (steps.size > SHOWN) " and ${steps.size - SHOWN} more" else ""
            "${if (steps.size == 1) "1 block stays" else "${steps.size} blocks stay"} because $why: $places."
        }
        return all.joinToString(" ")
    }

    /** The step that goes next. Null: there is none now, see [waiting] and [isOver]. The place must be loaded. */
    fun next(world: World): Step? {
        val left = steps.filter { step -> cellsOf(world, step).isNotEmpty() }
        done = maxOf(0, blueprint.steps.size - left.size)
        val ours = left.flatMapTo(HashSet()) { step -> cellsOf(world, step).map { world.blockAt(site.at(it)) } }
        val stays = LinkedHashMap<Step, String>()
        waiting = null
        for (step in left) {
            when (val why = obstacle(world, step, ours)) {
                null -> {
                    calm = 0
                    kept = emptyMap()
                    waiting = null
                    return step
                }
                is Obstacle.Waits -> if (waiting == null) waiting = why.reason
                is Obstacle.Stays -> stays[step] = why.reason
            }
        }
        if (stays == kept) calm++ else calm = 0
        kept = stays
        return null
    }

    /** The blocks that go with [step]. */
    fun there(world: World, step: Step): List<Block> = cellsOf(world, step).map { world.blockAt(site.at(it)) }.withWholeBeds()

    /** The cells in which a block of [step] stands, and not one that belongs to another level. */
    fun cellsOf(world: World, step: Step): List<Cell> = step.parts.keys.filter { cell ->
        cell !in gone && world.blockAt(site.at(cell)).let { block -> inCells[cell]?.find { (_, part) -> block.isOf(part) }?.first === step }
    }

    /** Takes [step] away. Null when it is gone, else why not. */
    fun take(world: World, step: Step, owner: Player): String? {
        val cells = cellsOf(world, step)
        val blocks = there(world, step)
        val work = { takeDown(blocks, owner) }
        val failure = if (step === blueprint.core) whileCoreGoes(blocks.first(), work) else work()
        if (failure == null) gone += cells.filterNot { world.blockAt(site.at(it)).isOf(step.parts[it]) }
        return failure
    }

    private sealed interface Obstacle {
        class Waits(val reason: String) : Obstacle
        class Stays(val reason: String) : Obstacle
    }

    private fun obstacle(world: World, step: Step, ours: Set<Block>): Obstacle? {
        val blocks = there(world, step)
        // The other half of a bed is not ours. It would break off.
        if (blocks.any { it !in ours }) return Obstacle.Stays(BED)
        for (block in blocks) {
            val design = step.parts.entries.find { (cell, _) -> site.at(cell).let { it.x == block.x && it.y == block.y && it.z == block.z } }?.value
            if (block.holdsLiquid() && design?.block != "water") return Obstacle.Stays(LIQUID)
            for (face in FACES) {
                val other = block.getRelative(face)
                if (other in blocks || other.isEmpty) continue
                if (face != BlockFace.DOWN && (other.holdsLiquid() || Tag.FIRE.isTagged(other.type))) return Obstacle.Stays(LIQUID)
                if (face == BlockFace.UP && other !in ours && !other.isWild() || other.hangsOn(face)) return Obstacle.Stays(CARRIES)
            }
            if (world.getNearbyEntities(BoundingBox.of(block).expand(0.2)).any { it is Hanging || it is ArmorStand }) return Obstacle.Stays(CARRIES)
            personOn(world, block)?.let { return Obstacle.Waits(it) }
        }
        blocks.find { it.holdsThings() }?.let { chest ->
            // Somebody brings them away, at the latest after [LATER_TICKS]. Only what is still there after that has no room.
            val now = Bukkit.getCurrentTick()
            return Obstacle.Waits(if (now - full.getOrPut(step) { now } > SOON) "what lies in ${chest.describe()} finds no room where the building is now. Make room there" else "what lies in ${chest.describe()} is brought away first")
        }
        full.remove(step)
        return null
    }

    /** Snow and leaves come down by themselves, and grass grows again. */
    private fun Block.isWild() = type in wildPlants && this !in PlacedGround || (blockData as? Leaves)?.isPersistent == false

    /** Who would fall from there, or from a ladder there. It is not far with the next floor right below. */
    private fun personOn(world: World, block: Block): String? {
        if ((1..HARMLESS).any { block.getRelative(0, -it, 0).type.isSolid }) return null
        val top = BoundingBox(block.x.toDouble(), block.y.toDouble(), block.z.toDouble(), block.x + 1.0, block.y + 1.3, block.z + 1.0)
        val who = world.livingAt(top).firstOrNull() ?: return null
        return "${if (who is Player) who.name else who.describe()} is on ${block.describe()}"
    }

    internal companion object {
        const val CARRIES = "something that does not belong to the building is on them"
        const val LIQUID = "water, lava or fire is beside them"
        private const val BED = "a bed there reaches out of the building"
        private const val SHOWN = 5

        /** So many looks in a row have to say the same. */
        private const val CALM = 5
        private const val SOON = LATER_TICKS + 100

        /** So many blocks anybody falls without harm. */
        private const val HARMLESS = 3
        private val FACES = listOf(BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
    }
}

private val onWalls = setOf(Material.LADDER, Material.TRIPWIRE_HOOK, Material.BELL)
private val onFloors: Set<Material> by lazy {
    (Tag.PRESSURE_PLATES.values + Tag.DOORS.values + Tag.STANDING_SIGNS.values + Tag.BANNERS.values + Tag.CANDLES.values + Tag.FLOWER_POTS.values + Tag.WOOL_CARPETS.values + Material.CAKE)
        .filterNot { "WALL" in it.name }.toSet()
}
private val below = setOf(Material.HANGING_ROOTS, Material.SPORE_BLOSSOM, Material.POINTED_DRIPSTONE, Material.CAVE_VINES, Material.WEEPING_VINES)

/** Whether this block would fall or break off without the one from which it lies in the direction of [face]. */
internal fun Block.hangsOn(face: BlockFace): Boolean {
    val data: BlockData = blockData
    if (data is MultipleFacing && !type.isSolid) return face.oppositeFace in data.allowedFaces && data.hasFace(face.oppositeFace)
    if (data is FaceAttachable) {
        return when (data.attachedFace) {
            FaceAttachable.AttachedFace.FLOOR -> face == BlockFace.UP
            FaceAttachable.AttachedFace.CEILING -> face == BlockFace.DOWN
            FaceAttachable.AttachedFace.WALL -> (data as? Directional)?.facing == face
        }
    }
    val isOnWall = "WALL_" in type.name && !type.isSolid || Tag.WALL_SIGNS.isTagged(type) || type in onWalls
    if (isOnWall) return (data as? Directional)?.facing == face
    if (type == Material.COCOA) return (data as? Directional)?.facing == face.oppositeFace
    if (data is Hangable) return face == if (data.isHanging) BlockFace.DOWN else BlockFace.UP
    return when (face) {
        // The upper half of a door stands on its lower one.
        BlockFace.UP -> type.hasGravity() || type in onFloors && (data as? Bisected)?.half != Bisected.Half.TOP || !type.isSolid && !isLiquid && !Tag.FIRE.isTagged(type)
        BlockFace.DOWN -> type in below || Tag.CEILING_HANGING_SIGNS.isTagged(type)
        else -> false
    }
}

/** What [BuildingItem] marks a core with. The blocks in the worlds have it: never change it. */
private val coreMark = NamespacedKey("graycolonycraft", "building")

/** From now on [block] is an ordinary one, and no building begins with it. What lies in it stays. */
internal fun unmark(block: Block) {
    val state = block.getState(false) as? TileState ?: return
    state.persistentDataContainer.remove(coreMark)
    state.update()
}
