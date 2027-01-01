package graycolonycraft.building

import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Where somebody stands who works in a building, as its design has it: worked out once for each design, without the world. Who uses this looks whether the world
 * is still like that. A place is the cell the feet are in. Nobody climbs a ladder, and the gate of a pen counts as shut.
 */
internal class Rooms private constructor(private val design: Blueprint) {
    /** Where the lower half of its door is. Null: it has none. */
    val door: Cell? = design.parts.entries.filter { (_, part) -> part.isDoor && part.states["half"] == "lower" }.minByOrNull { it.key.y }?.key

    /** Where somebody gets on foot from outside while the doors are shut. */
    private val open: Set<Cell> = reached(mayOpen = false)

    /** Where he only gets through a door. */
    val behindDoor: Set<Cell> = reached(mayOpen = true) - open

    private val places = HashMap<Cell, List<Cell>>()

    /**
     * From where somebody can work at the [block] with nothing between, the best first: close to it, and before it rather than across a corner. A place
     * beside the box is the ground around the building. Empty: there is none, as for what is upstairs behind a ladder.
     */
    fun placesAt(block: Cell): List<Cell> = places.getOrPut(block) {
        (open + behindDoor).filter { isGood(it) && it.isCloseTo(block) && it.hasSightOf(block) { cell -> design.parts[cell]?.isWhole == true } }
            .sortedWith(compareBy({ it.awayFrom(block) }, { it.z }, { it.x }))
    }

    /** On the ground around the box, or on a whole floor. Not in the doorway, where others want to go through. */
    private fun isGood(cell: Cell): Boolean {
        if (cell == door || door != null && abs(cell.x - door.x) + abs(cell.z - door.z) == 1 && cell !in behindDoor && cell.y >= door.y) return false
        if (isOutside(cell)) return true
        val floor = design.parts[cell + BELOW] ?: return cell.y == 0
        return !floor.isPartly
    }

    private fun isOutside(cell: Cell) = cell.x !in 0 until design.width || cell.z !in 0 until design.depth

    private fun isFree(cell: Cell, mayOpen: Boolean): Boolean {
        val part = design.parts[cell] ?: return true
        return if (part.isDoor) mayOpen else !part.isWhole
    }

    private fun canStand(cell: Cell, mayOpen: Boolean): Boolean {
        if (!isFree(cell, mayOpen) || !isFree(cell + ABOVE, mayOpen)) return false
        if (cell.y == 0) return true
        val floor = design.parts[cell + BELOW] ?: return false
        return floor.carries
    }

    private fun reached(mayOpen: Boolean): Set<Cell> {
        val around = (-EDGE until design.width + EDGE).flatMap { x -> (-EDGE until design.depth + EDGE).map { z -> Cell(x, 0, z) } }.filter(::isOutside)
        val reached = LinkedHashSet(around)
        val next = ArrayDeque(around)
        while (next.isNotEmpty()) {
            val from = next.removeFirst()
            for (side in Side.entries) for (up in -1..1) {
                val to = Cell(from.x + side.dx, from.y + up, from.z + side.dz)
                if (isOutside(to) || to in reached || !canStand(to, mayOpen)) continue
                // Room for the head of who goes up or down.
                if (up != 0 && !isFree((if (up > 0) from else to) + ABOVE + ABOVE, mayOpen)) continue
                // Up over a step, and from the ground onto the floor, but on no table.
                if (up > 0 && from.y > 0 && design.parts[to + BELOW]?.isStep != true) continue
                reached += to
                next += to
            }
        }
        return reached
    }

    companion object {
        private val ABOVE = Cell(0, 1, 0)
        private val known = IdentityHashMap<Blueprint, Rooms>()

        /** Server thread only. */
        fun of(design: Blueprint): Rooms = known.getOrPut(design) { Rooms(design) }

        /** From the middle of the feet to the middle of the block, over the ground. */
        private fun Cell.awayFrom(block: Cell) = (x - block.x) * (x - block.x) + (z - block.z) * (z - block.z)

        private fun Cell.isCloseTo(block: Cell) = max(abs(x - block.x), abs(z - block.z)) <= CLOSE && block.y - y in LOW..HIGH && (x != block.x || z != block.z)

        // In blocks.
        private const val CLOSE = 2
        private const val LOW = -1
        private const val HIGH = 2

        private val Part.isDoor get() = block.endsWith("_door")

        /** Nobody goes through it or sees through it. */
        private val Part.isWhole get() = !isDoor && !block.endsWith("torch") && !block.endsWith("_carpet") && !block.endsWith("_sign") && block != "ladder" && block != "lantern"
        private val Part.isPartly get() = block.endsWith("_stairs") || block.endsWith("_slab")
        private val Part.isStep get() = isPartly && states["half"] != "top" && states["type"] != "top"

        private val floors = Regex("cobblestone|stone_bricks|bricks|dirt|hay_block|.*_(planks|log|stairs|slab)")
        private val Part.carries get() = floors.matches(block)
    }
}

private const val EYES_ABOVE = 1.62
private const val STEP = 0.1

/** Whether who has the feet in the middle of this cell sees the middle of [block], with nothing that [isWhole] between. */
internal fun Cell.hasSightOf(block: Cell, isWhole: (Cell) -> Boolean): Boolean {
    val (fromX, fromY, fromZ) = Triple(x + 0.5, y + EYES_ABOVE, z + 0.5)
    val (toX, toY, toZ) = Triple(block.x + 0.5 - fromX, block.y + 0.5 - fromY, block.z + 0.5 - fromZ)
    val steps = (sqrt(toX * toX + toY * toY + toZ * toZ) / STEP).toInt() + 1
    return (0..steps).map { i ->
        val part = i.toDouble() / steps
        Cell(floorOf(fromX + toX * part), floorOf(fromY + toY * part), floorOf(fromZ + toZ * part))
    }.distinct().none { it != block && isWhole(it) }
}

private fun floorOf(value: Double) = kotlin.math.floor(value).toInt()
