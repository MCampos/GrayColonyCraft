package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.Rooms
import graycolonycraft.building.blockAt
import graycolonycraft.building.putSafely
import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.util.Vector
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** One ladder as it stands in the world: from beside it at one height to beside it at another one. Server thread only. */
internal class Rungs(private val world: World, private val at: (Int) -> BlockPosition, val from: BlockPosition, val to: BlockPosition, private val towards: Vector) {
    /** All of the ladder that this way needs is there, nothing is in the way, and there is ground at both ends. */
    fun isWhole(): Boolean {
        val (low, high) = min(from.y, to.y) to max(from.y, to.y)
        return (low until high).all(::holdsAt) && listOf(at(high), at(high + 1)).map(world::blockAt).none { it.type.isSolid && !Tag.CLIMBABLE.isTagged(it.type) } &&
            world.isRoom(from) && world.isRoom(to)
    }

    /** Nobody has put anything there since, neither where the feet are in [place] nor the head. */
    fun isFree(place: Location): Boolean {
        val (x, y, z) = Triple(place.blockX, floor(place.y + SUNK).toInt(), place.blockZ)
        if (x == to.x && z == to.z) return world.isRoom(to)
        // To the foot he only walks.
        if (!isAtColumn(place)) return true
        return (y..y + 1).map { world.getBlockAt(x, it, z) }.none { it.type.isSolid && !Tag.CLIMBABLE.isTagged(it.type) || it.type == Material.LAVA || Tag.FIRE.isTagged(it.type) }
    }

    fun isAtColumn(place: Location) = at(0).let { it.x == place.blockX && it.z == place.blockZ }

    fun holdsAt(y: Int) = Tag.CLIMBABLE.isTagged(world.blockAt(at(y)).type)

    fun beside(place: BlockPosition): Location = middle(place, place.y.toDouble())

    /** On the ladder, with the eyes on it. */
    fun on(y: Double): Location = middle(at(floor(y).toInt()), y)

    private companion object {
        /** On a path the feet are in the block under the place. */
        const val SUNK = 0.1
    }

    private fun middle(place: BlockPosition, y: Double) = Location(world, place.x + 0.5, y, place.z + 0.5).setDirection(towards)
}

/**
 * [body] on a ladder, at the speed of a player: onto it, up or down, and off it. The game's pathfinder knows no ladders, so it is put a little further at each
 * step. It costs the move and a look at a few blocks. When the ladder breaks above or something is put in the way there, it climbs
 * down again; when that is so below, nothing is left but to put the body down there. Nobody falls.
 */
internal class Climb(private val body: Body, private val rungs: Rungs, here: Location, private var to: BlockPosition) {
    /** Where it was put last: the game lets it sink between two steps. */
    private var last = here
    /** First before the ladder: straight to it he would cut the corner of what stands beside it. */
    private var points = pointsFrom(here).apply { if (!rungs.isAtColumn(here)) addFirst(rungs.beside(rungs.from).apply { y = here.y }) }
    private var isBack = false

    private fun pointsFrom(here: Location): ArrayDeque<Location> = ArrayDeque(listOf(rungs.on(here.y), rungs.on(to.y.toDouble()), rungs.beside(to)))

    /** It was put there while it stood still. False: that is not on its way. */
    fun isAt(place: Location): Boolean {
        if (place.world != last.world || place.distance(last) > AWAY) return false
        last = place.clone()
        return true
    }

    /** False: it is over, and it stands beside the ladder, or somebody has taken it away from there. */
    fun goesOn(): Boolean {
        val here = body.location
        if (here == null || here.world != last.world || here.distance(last) > AWAY) return false
        val next = points.first()
        val way = next.toVector().subtract(last.toVector())
        val isThere = way.length() <= STEP
        val place = if (isThere) next.clone() else next.clone().apply { x = last.x; y = last.y; z = last.z }.add(way.multiply(STEP / way.length()))
        // Level with the ends nobody needs a rung.
        val rung = floor(place.y).toInt()
        val isOnRungs = abs(place.y - last.y) > 0.01 && place.y < max(rungs.from.y, rungs.to.y)
        if (isOnRungs && !rungs.holdsAt(rung) || !rungs.isFree(place)) return breaksOff(here, goesUp = to.y > min(rungs.from.y, rungs.to.y))
        last = place
        body.putAt(place)
        if (isThere) points.removeFirst()
        return points.isNotEmpty()
    }

    private fun breaksOff(here: Location, goesUp: Boolean): Boolean {
        val low = if (rungs.from.y < rungs.to.y) rungs.from else rungs.to
        if (goesUp && !isBack) {
            isBack = true
            to = low
            last = here
            points = pointsFrom(here)
            return true
        }
        val ground = rungs.beside(low)
        if (body.putSafely(ground, orNear = true)) body.hasFailedToWalk(here, ground)
        return false
    }

    companion object {
        /** In ticks. */
        const val TICKS = 2L

        /** In blocks for each step: a player climbs 2.35 in a second. */
        const val STEP = 0.235
        private const val AWAY = 1.5
    }
}
