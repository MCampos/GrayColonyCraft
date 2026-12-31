package graycolonycraft.herd

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Site
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.building.harmBeside
import graycolonycraft.building.harmsAnimals
import graycolonycraft.building.isFree
import graycolonycraft.building.placesAround
import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Openable

/**
 * The pen of an animal hut, as the design has it: its [gate], and the [cells] behind it where the feet of the animals are. They are free at every
 * level, under the open sky. It has no other way out than the gate.
 */
internal class Pen private constructor(private val design: Blueprint, val gate: Cell, val cells: List<Cell>) {
    /** What the design has around the [cells], at the feet and one above. */
    private val around: List<Cell> = cells.flatMap { cell -> sides.flatMap { listOf(cell + it, cell + it + Cell(0, 1, 0)) } }.filter { it in design.parts }.distinct()

    fun gateAt(site: Site): BlockPosition = site.at(gate)

    fun placesAt(site: Site): List<BlockPosition> = cells.map(site::at)

    /**
     * Whether [here] is in the pen, by the middle of the feet: up to the middle of the fence, which is thin, so that a hen or an egg may be beside its
     * posts. With [fence] also where all of the fence stands, or stood before somebody broke it.
     */
    fun holds(site: Site, here: Location, fence: Boolean = false): Boolean {
        if (here.world?.key?.toString() != site.world || here.y < site.corner.y - DEEP || here.y >= site.corner.y + HIGH) return false
        val wide = if (fence) 1.0 else HALF
        return cells.any { cell -> site.at(cell).let { here.x > it.x - wide && here.x < it.x + 1 + wide && here.z > it.z - wide && here.z < it.z + 1 + wide } }
    }

    /** Where somebody can stand inside, the nearest to [near] first. */
    fun inside(world: World, site: Site, near: BlockPosition): List<BlockPosition> =
        placesAt(site).filter(world::canStandAt).sortedBy { it.away(near) }

    /** The place before the gate, outside: it may be a block higher or lower than the pen, or further away when nobody can stand there. */
    fun before(world: World, site: Site): BlockPosition? {
        val front = site.at(gate + Cell(0, 0, -1))
        return site.placesAround(design).sortedWith(compareBy({ it.away(front) }, { -it.y })).find { world.canStandAt(it) && world.harmBeside(it) == null }
    }

    /** What would hurt the animals in the pen: in it, as its ground, or beside the ground. Null: nothing. */
    fun harmIn(world: World, site: Site): Block? = placesAt(site).firstNotNullOfOrNull { place ->
        (-1..1).map { world.blockAt(place.copy(y = place.y + it)) }.find { it.harmsAnimals() }
    }

    /** Where a piece of the fence or the wall around the pen is gone, or the gate, so that animals get out. Null: nowhere. */
    fun gapIn(world: World, site: Site): Block? = around.find { cell -> world.blockAt(site.at(cell)).let { !it.type.isSolid || cell != gate && isOpened(it) } }
        ?.let { world.blockAt(site.at(it)) }

    /** The owner may have put a gate of his own into the fence. */
    private fun isOpened(block: Block) = (block.blockData as? Openable)?.isOpen == true

    /** A block right behind the gate, which has nothing above it for half a block. Young animals get up on it and out. The fence is two rows high, and nothing beside it helps them. Null: there is none. */
    fun stepIn(world: World, site: Site): Block? = world.blockAt(site.at(gate + Cell(0, 0, 1))).takeUnless { it.isFree() }

    companion object {
        /** Somebody in the pen may stand a little lower, and may jump. In blocks. */
        private const val DEEP = 0.5
        private const val HIGH = 2.0
        private const val HALF = 0.5

        private val sides = listOf(Cell(1, 0, 0), Cell(-1, 0, 0), Cell(0, 0, 1), Cell(0, 0, -1))
        private val known = HashMap<Blueprint, Pen?>()

        /** Null: [design] is no animal hut. */
        fun of(design: Blueprint): Pen? {
            if (Kind.of(design.name) == null) return null
            return known.getOrPut(design) {
                val gate = design.parts.entries.single { it.value.block.endsWith("_fence_gate") }.key
                val cells = LinkedHashSet<Cell>()
                val next = ArrayDeque(listOf(gate + Cell(0, 0, 1)))
                while (next.isNotEmpty()) {
                    val cell = next.removeFirst()
                    if (cell in design.parts || !cells.add(cell)) continue
                    check(cell in design.cells) { "The pen of the ${design.title} is open" }
                    sides.mapTo(next) { cell + it }
                }
                Pen(design, gate, cells.toList())
            }
        }
    }
}

/** Squared. */
private fun BlockPosition.away(to: BlockPosition) = (x - to.x) * (x - to.x) + (y - to.y) * (y - to.y) + (z - to.z) * (z - to.z)
