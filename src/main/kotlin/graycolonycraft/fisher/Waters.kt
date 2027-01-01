package graycolonycraft.fisher

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.placeFor
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import org.bukkit.HeightMap
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Levelled
import kotlin.math.abs
import kotlin.math.sign

/**
 * A place to fish. [way] leads there on dry land, from beside the barrel of the hut to where the fisher stands. Between two points that follow
 * one another there is no water that a body could take as a short cut. [float] is the water that the line is cast into.
 */
internal class Spot(val way: List<BlockPosition>, val float: BlockPosition) {
    val stand: BlockPosition get() = way.last()
}

/** Still water with nothing above it. The chunk must be loaded. */
internal fun Block.isOpenWater(): Boolean =
    type == Material.WATER && (blockData as? Levelled)?.level == 0 && world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE) == y

/** The water around a hut at [site], inside the [claim]. It loads no chunk, and what is not loaded is not there. Server thread only. */
internal class Waters(private val world: World, private val site: Site, private val design: Blueprint, private val claim: Claim) {
    /** The first is where it can fish; without one, the second says why. */
    class Found(val spot: Spot?, val whyNot: String?)

    private val corners = listOf(Cell(0, 0, 0), Cell(design.width - 1, 0, design.depth - 1)).map(site::at)
    private val xs = corners.minOf { it.x } - RANGE..corners.maxOf { it.x } + RANGE
    private val zs = corners.minOf { it.z } - RANGE..corners.maxOf { it.z } + RANGE
    private val floor = site.corner.y

    private fun isLoaded(x: Int, z: Int) = world.isChunkLoaded(x shr 4, z shr 4)

    /** The nearest place on foot that is not one of [taken]. */
    fun find(taken: Set<BlockPosition> = emptySet()): Found {
        val water = largeWaters()
        if (water.isEmpty()) {
            val hidden = xs.any { x -> zs.any { z -> claim.containsBlock(site.world, x, z) && !isLoaded(x, z) } }
            return Found(null, if (hidden) "the land around the hut is not loaded, because nobody is near" else NO_WATER)
        }
        val start = beside() ?: return Found(null, "nobody can stand beside the barrel of the hut")
        var isTaken = false
        val way = wayTo(start) { place -> floatFrom(place, water) != null && (place !in taken).also { if (!it) isTaken = true } }
            ?: return Found(null, if (isTaken) "other fishers have already taken every good spot" else NO_WAY)
        return Found(Spot(way, floatFrom(way.last(), water)!!), null)
    }

    /** The dry way from beside the barrel to [place] or right beside it, see [Spot.way]. Null: there is none. */
    fun wayFrom(place: BlockPosition): List<BlockPosition>? =
        beside()?.let { start -> wayTo(start) { abs(it.x - place.x) <= 1 && abs(it.z - place.z) <= 1 && abs(it.y - place.y) <= 1 } }

    private fun beside() = world.placeFor(site.at(design.core!!.cell), site, design, null)

    /** From [start] to the nearest place on foot that [isGoal]. */
    private fun wayTo(start: BlockPosition, isGoal: (BlockPosition) -> Boolean): List<BlockPosition>? {
        // From one place to the next, the near ones first. Each knows the one before it.
        val before = HashMap<BlockPosition, BlockPosition?>().apply { put(start, null) }
        val open = ArrayDeque(listOf(start))
        while (open.isNotEmpty()) {
            val place = open.removeFirst()
            if (isGoal(place)) return legs(generateSequence(place) { before[it] }.toList().asReversed())
            for (next in nextTo(place)) if (next !in before) {
                before[next] = place
                open += next
            }
        }
        return null
    }

    /** Whether all by which [find] took this [spot] is still so, but for the way to it. */
    fun isGood(spot: Spot): Boolean {
        val (stand, float) = spot.stand to spot.float
        if (!isLoaded(stand.x, stand.z) || !isDry(stand)) return false
        val dx = (stand.x - float.x).sign
        val dz = (stand.z - float.z).sign
        val line = generateSequence(float) { it.copy(x = it.x + dx, z = it.z + dz) }.takeWhile { it.x != stand.x || it.z != stand.z }
        return line.all(::isWater) && isLarge(float)
    }

    /** Whether the water at [float] still hangs together with enough of it. */
    private fun isLarge(float: BlockPosition): Boolean {
        val known = hashSetOf(float)
        val open = ArrayDeque(known)
        while (open.isNotEmpty() && known.size < ENOUGH) for (next in open.removeFirst().around()) if (isWater(next) && known.add(next)) open += next
        return known.size >= ENOUGH
    }

    /** As [largeWaters] counts it. */
    private fun isWater(place: BlockPosition) = place.x in xs && place.z in zs && claim.containsBlock(site.world, place.x, place.z) &&
        isLoaded(place.x, place.z) && world.blockAt(place).isOpenWater()

    /** All open water that hangs together with enough of it, one block deep: only the surface. */
    private fun largeWaters(): Set<BlockPosition> {
        val left = HashSet<BlockPosition>()
        for (x in xs) for (z in zs) {
            if (!claim.containsBlock(site.world, x, z) || !isLoaded(x, z)) continue
            val y = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE)
            if (abs(y - floor) <= RANGE && world.getBlockAt(x, y, z).isOpenWater()) left += BlockPosition(site.world, x, y, z)
        }
        val large = HashSet<BlockPosition>()
        while (left.isNotEmpty()) {
            val one = mutableListOf(left.first())
            left -= one.first()
            var i = 0
            while (i < one.size) for (next in one[i++].around()) if (left.remove(next)) one += next
            if (one.size >= ENOUGH) large += one
        }
        return large
    }

    private fun BlockPosition.around(up: Int = 0) = Look.entries.map { copy(x = x + it.dx, y = y + up, z = z + it.dz) }

    /** Where somebody at [place] can walk with one step, up or down one block at most. */
    private fun nextTo(place: BlockPosition): List<BlockPosition> = (-1..1).flatMap { place.around(it) }.filter { next ->
        val high = maxOf(place.y, next.y) + 1
        next.x in xs && next.z in zs && isLoaded(next.x, next.z) && isDry(next) &&
            listOf(place, next).all { world.blockAt(it.copy(y = high)).run { isReplaceable && !holdsLiquid() } }
    }

    private fun isDry(place: BlockPosition) = world.canStandAt(place) && world.blockAt(place.copy(y = place.y - 1)).type != Material.MAGMA_BLOCK

    /** The water that somebody at [place] casts into: straight out from the bank, as far as it goes. Null: there is none beside it. */
    private fun floatFrom(place: BlockPosition, water: Set<BlockPosition>): BlockPosition? = Look.entries.flatMap { side ->
        (1..BANK).map { down ->
            (1..CAST).map { BlockPosition(place.world, place.x + side.dx * it, place.y - down, place.z + side.dz * it) }.takeWhile(water::contains)
        }
    }.maxBy { it.size }.lastOrNull()

    /** Of the steps of a [path] those that are needed, so that no water lies between two of them. */
    private fun legs(path: List<BlockPosition>): List<BlockPosition> {
        val legs = mutableListOf(path.first())
        var from = 0
        while (from < path.lastIndex) {
            var to = from + 1
            while (to < path.lastIndex && !hasWater(path.subList(from, to + 2))) to++
            legs += path[to]
            from = to
        }
        return legs
    }

    private fun hasWater(steps: List<BlockPosition>): Boolean =
        (steps.minOf { it.x }..steps.maxOf { it.x }).any { x ->
            (steps.minOf { it.z }..steps.maxOf { it.z }).any { z ->
                !isLoaded(x, z) || (steps.minOf { it.y } - 2..steps.maxOf { it.y }).any { world.getBlockAt(x, it, z).holdsLiquid() }
            }
        }

    companion object {
        /** In blocks, from the walls of the hut. */
        const val RANGE = 24

        /** So many blocks of water have to hang together. */
        const val ENOUGH = 20

        /** So far out it casts, and so much lower than its feet the water may be. */
        const val CAST = 4
        const val BANK = 2

        const val NO_WATER = "there is no water to fish in within $RANGE blocks of the hut: it takes at least $ENOUGH connected blocks of still water, under the open sky and on the land of the colony"
        const val NO_WAY = "there is no dry way from the hut to a place beside the water"
    }
}
