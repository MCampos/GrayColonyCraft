package graycolonycraft.building

import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Where somebody stands who works in a building, as its design has it: worked out once for each design, without the world. Who uses this looks whether the world
 * is still like that. A place is the cell the feet are in. What is behind the gate of a pen or a field is its yard. What is joined on foot is one floor,
 * and ladders lead from one to another.
 */
internal class Rooms private constructor(private val design: Blueprint) {
    /** Where the lower half of its door is. Null: it has none. */
    val door: Cell? = design.parts.entries.filter { (_, part) -> part.isDoor && part.states["half"] == "lower" }.minByOrNull { it.key.y }?.key

    /** Where somebody gets on foot from outside while the doors are shut. */
    private val open: Set<Cell> = reached(opens = Opens.NOTHING)

    /** Where he only gets through a door. */
    val behindDoor: Set<Cell> = reached(opens = Opens.DOORS) - open

    /** All that opens: the gates, and the lower halves of the doors. */
    val gateways: List<Cell> = design.parts.filterValues { it.isGate || it.isDoor && it.states["half"] == "lower" }.keys.toList()

    private enum class Opens { NOTHING, DOORS, GATES }

    /** What is fenced in, with its [gate], and the cells on both sides of that. */
    class Yard(val cells: Set<Cell>, val gate: Cell, val before: Cell, val behind: Cell)

    /** Null: it has none. The shaft of a mine is no yard: nobody stands there. */
    val yard: Yard? = (reached(opens = Opens.GATES) - open - behindDoor).filterTo(LinkedHashSet()) { design.parts[it]?.isGate != true }.let { cells ->
        design.parts.filterValues { it.isGate }.entries.sortedBy { it.key.y }.firstNotNullOfOrNull { (gate, part) ->
            val step = part.facing?.let { Cell(it.dx, 0, it.dz) } ?: return@firstNotNullOfOrNull null
            fun beside(side: Int, of: Set<Cell>) = listOf(0, 1, -1).map { Cell(gate.x + step.x * side, gate.y + it, gate.z + step.z * side) }.find { it in of }
            val sides = listOf(1, -1).firstNotNullOfOrNull { side -> beside(side, cells)?.let { inner -> beside(-side, open)?.let { it to inner } } }?.takeIf { (_, inner) -> design.parts[inner]?.block != "ladder" }
            sides?.let { (before, behind) -> Yard(cells, gate, before, behind) }
        }
    }

    /** Where somebody steps off a ladder onto [floor], or from there onto it: [cell] is beside the ladder, at the same height. */
    class Landing(val cell: Cell, val floor: Int)

    /** The ladders one over the other at one place, from the lowest cell to the highest. */
    class Ladder(val bottom: Cell, val top: Cell, val facing: Side?, val landings: List<Landing>) {
        /** Whether who has the feet in [cell] is on it. The last step is over the highest ladder. */
        fun holds(cell: Cell) = cell.x == bottom.x && cell.z == bottom.z && cell.y in bottom.y..top.y + 1
    }

    /** From one floor to another by one [ladder]. */
    class Hop(val ladder: Ladder, val from: Landing, val to: Landing)

    private val storeys = mutableListOf(open + behindDoor)

    val ladders: List<Ladder> = design.parts.filterValues { it.block == "ladder" }.keys.groupBy { it.x to it.z }.values.flatMap { column ->
        val cells = column.sortedBy { it.y }
        val ends = cells.filter { it + ABOVE !in column }
        ends.map { top -> generateSequence(top) { (it + BELOW).takeIf(column::contains) }.last() to top }
    }.sortedBy { it.first.y }.map { (bottom, top) -> ladderOf(bottom, top) }

    /** What is joined on foot: the first is the ground and all that is reached from there, and the others are upstairs. */
    val floors: List<Set<Cell>> get() = storeys

    /** Null: nobody stands there. */
    fun floorOf(cell: Cell): Int? = storeys.indexOfFirst { cell in it }.takeIf { it >= 0 }

    /** Steps are taken on the side to which the ladder faces, if somebody can stand there. */
    private fun ladderOf(bottom: Cell, top: Cell): Ladder {
        val facing = design.parts.getValue(bottom).facing
        val landings = (bottom.y..top.y + 1).flatMap { y ->
            val at = Cell(bottom.x, y, bottom.z)
            if (!isFree(at, opens = Opens.NOTHING) || !isFree(at + ABOVE, opens = Opens.NOTHING)) return@flatMap emptyList()
            Side.entries.sortedBy { if (it == facing) 0 else 1 }.map { at + Cell(it.dx, 0, it.dz) }
                .filter { !isOutside(it) && design.parts[it + BELOW] != null && canStand(it, opens = Opens.NOTHING) }
                .map { Landing(it, floorOf(it) ?: storeys.size.also { _ -> storeys += spread(listOf(it), opens = Opens.NOTHING) }) }
        }
        return Ladder(bottom, top, facing, landings.distinctBy { it.floor })
    }

    private val hops = HashMap<Pair<Int, Int>, Hop?>()

    /** The first ladder to take on the shortest way from the floor [from] to the floor [to]. Null: no ladder leads there, or it is the same floor. */
    fun hop(from: Int, to: Int): Hop? = hops.getOrPut(from to to) {
        val first = HashMap<Int, Hop?>().apply { put(from, null) }
        val next = ArrayDeque(listOf(from))
        while (next.isNotEmpty() && to !in first) {
            val at = next.removeFirst()
            for (ladder in ladders) {
                val on = ladder.landings.find { it.floor == at } ?: continue
                for (off in ladder.landings) if (off.floor !in first) {
                    first[off.floor] = first[at] ?: Hop(ladder, on, off)
                    next += off.floor
                }
            }
        }
        first[to]
    }

    private val places = HashMap<Cell, List<Cell>>()

    /**
     * From where somebody can work at the [block] with nothing between, the best first: close to it, and before it rather than across a corner. A place
     * beside the box is the ground around the building. What is not reached without a ladder comes only when nothing else is there. Empty: there is none.
     */
    fun placesAt(block: Cell): List<Cell> = places.getOrPut(block) {
        storeys.withIndex().filter { (floor, _) -> floor == 0 || hop(0, floor) != null }.firstNotNullOfOrNull { (_, cells) ->
            cells.filter { isGood(it) && it.isCloseTo(block) && it.hasSightOf(block) { cell -> design.parts[cell]?.isWhole == true } }
                .sortedWith(compareBy({ it.awayFrom(block) }, { it.z }, { it.x })).ifEmpty { null }
        }.orEmpty()
    }

    /** On the ground around the box, or on a whole floor. Not in the doorway, where others want to go through. */
    private fun isGood(cell: Cell): Boolean {
        if (cell == door || door != null && abs(cell.x - door.x) + abs(cell.z - door.z) == 1 && cell !in behindDoor && cell.y >= door.y) return false
        if (isOutside(cell)) return true
        val floor = design.parts[cell + BELOW] ?: return cell.y == 0
        return !floor.isPartly
    }

    private fun isOutside(cell: Cell) = cell.x !in 0 until design.width || cell.z !in 0 until design.depth

    private fun isFree(cell: Cell, opens: Opens): Boolean {
        val part = design.parts[cell] ?: return true
        return if (part.isDoor) opens != Opens.NOTHING else if (part.isGate) opens == Opens.GATES else !part.isWhole
    }

    private fun canStand(cell: Cell, opens: Opens): Boolean {
        if (!isFree(cell, opens) || !isFree(cell + ABOVE, opens)) return false
        if (cell.y == 0) return true
        val floor = design.parts[cell + BELOW] ?: return false
        return floor.carries
    }

    private fun reached(opens: Opens): Set<Cell> {
        val around = (-EDGE until design.width + EDGE).flatMap { x -> (-EDGE until design.depth + EDGE).map { z -> Cell(x, 0, z) } }.filter(::isOutside)
        return spread(around, opens)
    }

    /** All that is joined on foot with the cells [from]. */
    private fun spread(from: List<Cell>, opens: Opens): Set<Cell> {
        val reached = LinkedHashSet(from)
        val next = ArrayDeque(from)
        while (next.isNotEmpty()) {
            val from = next.removeFirst()
            for (side in Side.entries) for (up in -1..1) {
                val to = Cell(from.x + side.dx, from.y + up, from.z + side.dz)
                if (isOutside(to) || to in reached || !canStand(to, opens)) continue
                // Room for the head of who goes up or down.
                if (up != 0 && !isFree((if (up > 0) from else to) + ABOVE + ABOVE, opens)) continue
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
        private val Part.isGate get() = block.endsWith("_fence_gate")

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
