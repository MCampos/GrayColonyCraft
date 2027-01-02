package graycolonycraft.building

import graycolonycraft.colony.Claim
import org.bukkit.Bukkit
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Openable
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Where the feet are. */
private data class Spot(val x: Int, val y: Int, val z: Int)

/** One column of blocks. */
internal data class Column(val x: Int, val z: Int)

/**
 * Looks for ways over the land, for who goes farther than the pathfinder of the game sees. One search looks at [MOST_LOOKS] places at most, and all of
 * them together at [LOOKS_IN_A_TICK] in one tick: the others wait. Nothing here loads a chunk. Server thread only.
 */
internal object Overland {
    private var last = -1

    /** At how many places somebody has looked in this tick. */
    var looked = 0
        private set

    /** When nothing was found, from about where to about where. */
    private val nothing = HashMap<List<Any>, Int>()

    /**
     * Looks for the way from [start] to about [goal], each step one column further: around water and slopes, over bridges and through what
     * stands open or a hand opens. It keeps to the [land] unless that is very much longer. It is a rough one, and the pathfinder finds the way between two of its points. None of the [shut] columns is on it. What was not found is not
     * looked for again within [PAUSE].
     */
    fun search(start: Location, goal: Location, shut: Set<Column>, land: Claim? = null): OverlandSearch {
        val key = listOf<Any>(start.world.uid, start.area(), goal.area())
        val now = Bukkit.getCurrentTick()
        nothing.values.removeIf { now - it !in 0 until PAUSE }
        // Around the shut columns it is another question.
        return OverlandSearch(start.clone(), goal.clone(), shut.toSet(), land, isDone = shut.isEmpty() && key in nothing) {
            if (shut.isEmpty()) nothing[key] = Bukkit.getCurrentTick()
        }
    }

    /** Whether one more place may be looked at in this tick. */
    fun mayLook(): Boolean {
        val now = Bukkit.getCurrentTick()
        if (now != last) looked = 0
        last = now
        if (looked >= LOOKS_IN_A_TICK) return false
        looked++
        return true
    }

    private fun Location.area() = listOf(blockX shr 3, blockY shr 3, blockZ shr 3)

    /** In ticks. */
    private const val PAUSE = 600

    const val LOOKS_IN_A_TICK = 300
}

/** One search. Ask [goesOn] in each tick, or less often, until it says no. */
internal class OverlandSearch(
    private val start: Location,
    private val goal: Location,
    private val shut: Set<Column>,
    private val land: Claim?,
    private var isDone: Boolean,
    private val foundNothing: () -> Unit,
) {
    /**
     * When there is no way, or none within [MOST_LOOKS], it leads to the nearest place to the goal that there is one to. Null: that is hardly nearer
     * than the start, or it is still looking.
     */
    var way: List<Location>? = null
        private set

    private val world: World = start.world
    private val tops = HashMap<Column, Int>()
    private val spots = HashMap<Spot, Spot?>()
    private val cost = HashMap<Spot, Double>()
    private val before = HashMap<Spot, Spot>()
    private val water = HashSet<Spot>()
    private val done = HashSet<Spot>()
    private val open = PriorityQueue<Pair<Spot, Double>>(compareBy { it.second })
    private var isEnd: Set<Spot>? = null
    private var best: Spot? = null

    private fun left(from: Spot) = between(from.x - goal.blockX, from.z - goal.blockZ)

    fun goesOn(): Boolean {
        while (!isDone && Overland.mayLook()) {
            val ends = isEnd ?: begin()
            val here = if (done.size < MOST_LOOKS) open.poll()?.first else null
            if (here == null) {
                end(best?.takeIf { left(it) < between(start.blockX - goal.blockX, start.blockZ - goal.blockZ) - WORTH })
            } else if (done.add(here)) {
                if (best?.let { left(here) < left(it) } != false) best = here
                if (here in ends) end(here) else lookAround(here)
            }
        }
        return !isDone
    }

    private fun begin(): Set<Spot> {
        val ends = around(goal, AROUND_GOAL).mapNotNull { spotAt(it, goal.blockY) }.filter { it !in water }
        val nearest = ends.minOfOrNull(::left) ?: 0.0
        for (at in around(start, AROUND_START).mapNotNull { spotAt(it, start.blockY) }) {
            // What is near may be behind a wall: that is for when nothing else leads on.
            val isBehind = !isClear(start, Location(world, at.x + 0.5, at.y.toDouble(), at.z + 0.5))
            reach(at, between(at.x - start.blockX, at.z - start.blockZ) + if (isBehind) BEHIND else 0.0, null)
        }
        return ends.filter { left(it) <= nearest + SPARE }.toSet().also { isEnd = it }
    }

    private fun end(last: Spot?) {
        isDone = true
        way = last?.let(::wayTo)
        if (last == null) foundNothing()
    }

    private fun lookAround(here: Spot) {
        for ((x, z) in DIRECTIONS) {
            val next = spotAt(Column(here.x + x, here.z + z), here.y) ?: continue
            // Not around the corner of something.
            if (x != 0 && z != 0 && (spotAt(Column(next.x, here.z), here.y) == null || spotAt(Column(here.x, next.z), here.y) == null)) continue
            reach(next, cost.getValue(here) + between(x, z) * (priceOf(next) + priceOfLand(next)) + abs(next.y - here.y) * SLOPE, here)
        }
    }

    private fun reach(spot: Spot, price: Double, from: Spot?) {
        if (spot in done || price >= (cost[spot] ?: Double.MAX_VALUE)) return
        cost[spot] = price
        if (from != null) before[spot] = from else before.remove(spot)
        open += spot to price + left(spot) * HASTE
    }

    private fun wayTo(last: Spot) = generateSequence(last) { before[it] }.toList().asReversed().map { Location(world, it.x + 0.5, it.y.toDouble(), it.z + 0.5) }

    /** Not right along the edge either: who cuts a corner of the way is still on the land. */
    private fun priceOfLand(spot: Spot): Double = when {
        land == null -> 0.0
        !land.containsChunk(spot.x shr 4, spot.z shr 4) -> OUTSIDE
        listOf(-NEAR_EDGE, NEAR_EDGE).any { x -> listOf(-NEAR_EDGE, NEAR_EDGE).any { z -> !land.containsChunk(spot.x + x shr 4, spot.z + z shr 4) } } -> AT_EDGE
        else -> 0.0
    }

    private fun priceOf(spot: Spot) = when {
        spot in water -> WATER
        !isLoaded(spot.x, spot.z) -> 1.0
        !world.getBlockAt(spot.x, spot.y, spot.z).letsThrough() -> GATE
        world.getBlockAt(spot.x, spot.y - 1, spot.z).type == Material.FARMLAND -> FIELD
        else -> 1.0
    }

    /** Where who comes from the height [y] stands in [column]. Null: nowhere, or it is not loaded. */
    private fun spotAt(column: Column, y: Int): Spot? {
        val from = Spot(column.x, y, column.z)
        if (from !in spots) spots[from] = lookAt(column, y)
        return spots[from]
    }

    /** It may be unloaded between two ticks. */
    private fun isLoaded(x: Int, z: Int) = world.isChunkLoaded(x shr 4, z shr 4)

    private fun lookAt(column: Column, y: Int): Spot? {
        if (!isLoaded(column.x, column.z)) return null
        if (column in shut) return null
        val top = tops.getOrPut(column) { world.getHighestBlockYAt(column.x, column.z, HeightMap.MOTION_BLOCKING_NO_LEAVES) }
        // Something is above, or it is the surface of water.
        for (at in min(y + 1, top + 1) downTo max(y - DOWN, world.minHeight + 1)) {
            val feet = world.getBlockAt(column.x, at, column.z)
            if (feet.type == Material.WATER) return if (feet.getRelative(0, 1, 0).letsThrough()) Spot(column.x, at, column.z).also(water::add) else null
            if (!feet.isWay()) continue
            if (feet.getRelative(0, -1, 0).type.carriesWalkers() && feet.getRelative(0, 1, 0).isWay()) return Spot(column.x, at, column.z)
        }
        return null
    }

    private fun Block.isWay() = letsThrough() || gateway() != null
}

internal fun between(x: Int, z: Int): Double = max(abs(x), abs(z)) + (sqrt(2.0) - 1) * min(abs(x), abs(z))

private fun around(place: Location, range: Int) =
    (-range..range).flatMap { x -> (-range..range).map { z -> Column(place.blockX + x, place.blockZ + z) } }

/** Whether nothing stands on the straight line between them, at the height of the feet or the head. What is not loaded counts as nothing. */
internal fun isClear(from: Location, to: Location): Boolean {
    val way = to.toVector().subtract(from.toVector())
    val steps = (way.length() * 3).toInt() + 1
    return (0..steps).none { i ->
        val at = from.clone().add(way.clone().multiply(i.toDouble() / steps))
        from.world.isChunkLoaded(at.blockX shr 4, at.blockZ shr 4) && (!at.block.letsThrough() || !at.add(0.0, 1.0, 0.0).block.letsThrough())
    }
}

/** Without opening anything: a door or a gate that stands open is a way. */
internal fun Block.letsThrough(): Boolean {
    val type = type
    if (type.isAir) return true
    if (type == Material.WATER || type == Material.LAVA || Tag.FIRE.isTagged(type)) return false
    if (!type.isSolid) return true
    if (Tag.ALL_SIGNS.isTagged(type) || Tag.PRESSURE_PLATES.isTagged(type)) return true
    return (Tag.DOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)) && (blockData as? Openable)?.isOpen == true
}

internal fun Material.carriesWalkers() =
    this != Material.MAGMA_BLOCK && (isOccluding || this == Material.DIRT_PATH || this == Material.FARMLAND || Tag.SLABS.isTagged(this) || Tag.STAIRS.isTagged(this))

internal val DIRECTIONS = (-1..1).flatMap { x -> (-1..1).map { z -> x to z } }.filter { it != 0 to 0 }

/** So many places are looked at for one way at most. */
private const val MOST_LOOKS = 6000

// In blocks. So far from the goal the way may end, and this much farther than the nearest place there, for that one may be fenced in.
private const val AROUND_GOAL = 8
private const val SPARE = 3
private const val AROUND_START = 5
private const val DOWN = 3

/** A way that does not get there has to lead so much nearer. */
private const val WORTH = 12

/** What a step in water, on a field, through a shut door or gate, and a block up or down costs. */
private const val WATER = 8.0
private const val FIELD = 8.0
private const val GATE = 8.0

/** What each step costs more outside of the land, and within [NEAR_EDGE] blocks of its edge. */
private const val OUTSIDE = 8.0
private const val AT_EDGE = 1.0
private const val NEAR_EDGE = 3

/** What it costs to begin at a place near the start that something stands before. */
private const val BEHIND = 32.0
private const val SLOPE = 0.5

/** The higher, the fewer places it looks at, and the farther its way may be from the shortest one. */
private const val HASTE = 1.4
