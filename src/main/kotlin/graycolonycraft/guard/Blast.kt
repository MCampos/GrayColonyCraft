package graycolonycraft.guard

import graycolonycraft.building.canStandAt
import graycolonycraft.building.hurts
import graycolonycraft.building.hurtsUpTo
import graycolonycraft.building.isFree
import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Creeper
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * How one guard keeps out of the blast of creepers. One swells as soon as somebody whom it sees is within 3 blocks, stands still meanwhile, and
 * blows up after 30 ticks. It calms down when he is more than 7 blocks away. Server thread only.
 */
internal class Blast {
    /** The guard has struck since the creepers near it were calm: one blow for each swelling. */
    private var hasStruck = false
    private var struckAt = 0

    /** In the tick [now]. */
    fun strikes(now: Int) {
        hasStruck = true
        struckAt = now
    }

    /** It lets [foe] calm down before it goes near again. */
    fun awaits(foe: Creeper) = foe.fuseTicks > if (hasStruck) 0 else TO_STRIKE

    /**
     * Those of [near] that a guard who is [here] has to get away from. [target] is the one that it shoots at: that it need not let come near at all.
     * [goal] is the one that it goes for with its sword: only for a blow at that one is there time.
     */
    fun dangers(here: Location, near: List<Creeper>, target: Creeper?, goal: Creeper?, now: Int): List<Creeper> {
        // It may begin to swell only just after the blow.
        if (now - struckAt > TO_STRIKE && near.none { it.fuseTicks > 0 }) hasStruck = false
        return near.filter { it.location.distance(here) < CALMS && (it == target || if (it == goal) awaits(it) else it.fuseTicks > 0) }
            .also {
                if (it.isEmpty()) {
                    left.clear()
                    stops = 0
                }
            }
    }

    /** The way that it goes back, and where it was at the last look. */
    private var from: Location? = null
    private var to: Location? = null
    private var last: Location? = null

    /** Places to which it was led another way than the straight one, until no creeper is a danger any more. */
    private val left = mutableListOf<Location>()

    /** So often it was led out of the claim or into harm meanwhile. After the second time it stays where it is: each try brings it nearer to that. */
    private var stops = 0

    /** It sets off from [here] straight back to [place]. */
    fun goes(here: Location, place: Location) {
        from = here
        to = place
        last = here
    }

    /**
     * At each look on its way back: whether the pathfinder leads it another way than the one that was looked at, and it has to choose anew. That is so
     * more than [OFF] blocks beside the line, and when its next block is not in the claim or hurts.
     */
    fun strays(here: Location, mayBe: (Location) -> Boolean): Boolean {
        val (start, end) = (from ?: return false) to (to ?: return false)
        val (wayX, wayZ) = end.x - start.x to end.z - start.z
        val part = (((here.x - start.x) * wayX + (here.z - start.z) * wayZ) / (wayX * wayX + wayZ * wayZ).coerceAtLeast(0.01)).coerceIn(0.0, 1.0)
        val (stepX, stepZ) = here.x - last!!.x to here.z - last!!.z
        val step = hypot(stepX, stepZ)
        last = here
        val isStopped = step > 0.01 &&
            !isGood(here.world, floor(here.x + stepX / step).toInt(), ceil(here.y - 0.01).toInt(), floor(here.z + stepZ / step).toInt(), mayBe)
        if (isStopped) stops++
        val strays = isStopped || hypot(here.x - start.x - part * wayX, here.z - start.z - part * wayZ) > OFF
        if (strays) left += end
        return strays
    }

    /**
     * Whether it may get into this column with its feet about at [y]: it is loaded and in the claim, nothing in it hurts, and it is no deep fall. A wall
     * is good too: nobody gets into it.
     */
    private fun isGood(world: World, x: Int, y: Int, z: Int, mayBe: (Location) -> Boolean): Boolean {
        fun at(height: Int) = Location(world, x + 0.5, height.toDouble(), z + 0.5)
        if (!world.isChunkLoaded(x shr 4, z shr 4) || !mayBe(at(y))) return false
        val ground = (y downTo y - FALL).find { !world.getBlockAt(x, it, z).isFree() } ?: return false
        return (ground..y + 1).none { !world.getBlockAt(x, it, z).type.isOccluding && at(it).hurts() }
    }

    /**
     * A place straight on from [here] that is out of the blast of all [dangers], or null. [mayBe] says whether it is in the claim, and [spares] whether
     * nobody and no building is near it: such a place comes first, and then the one that is farthest from the creepers.
     */
    fun wayOut(here: Location, dangers: List<Creeper>, mayBe: (Location) -> Boolean, spares: (Location) -> Boolean): Location? {
        if (stops > 1) return null
        val nearest = dangers.minBy { it.location.distanceSquared(here) }.location
        val away = atan2(here.z - nearest.z, here.x - nearest.x)
        fun fromAll(place: Location) = dangers.minOf { it.location.distance(place) }
        // The strips of the directions lie over one another.
        val known = HashMap<Triple<Int, Int, Int>, Boolean>()
        fun isGood(x: Int, y: Int, z: Int) = known.getOrPut(Triple(x, y, z)) { isGood(here.world, x, y, z, mayBe) }
        return (-TURNS..TURNS).sortedBy { it * it }.mapNotNull { runsOn(here, away + it * PI / 2 / TURNS, ::isGood) }
            .filter { fromAll(it) >= SAFE && it !in left }
            .maxWithOrNull(compareBy({ spares(it) }, { floor(fromAll(it)) }))
    }

    /**
     * As far as it gets that way in [RUN] blocks: over one step up or down at a time, through nothing, and not between two corners, where it would
     * look for another way round. What lies up to [ASIDE] blocks beside the line has to be good too, because the pathfinder need not keep to it. Null: not
     * one block.
     */
    private fun runsOn(here: Location, angle: Double, isGood: (Int, Int, Int) -> Boolean): Location? {
        val world = here.world
        var last: Location? = null
        var y = ceil(here.y - 0.01).toInt()
        var (lastX, lastZ) = here.blockX to here.blockZ
        fun floorAt(x: Int, z: Int) = listOf(y, y + 1, y - 1).find { world.canStandAt(BlockPosition(world.key.toString(), x, it, z)) }
        // Every half block, so that no block is left out in a slanting strip.
        fun isStripGood(along: Double) = (-2 * ASIDE..2 * ASIDE).all {
            isGood(floor(here.x + cos(angle) * along - sin(angle) * it / 2).toInt(), y, floor(here.z + sin(angle) * along + cos(angle) * it / 2).toInt())
        }
        if (!isStripGood(0.0)) return null
        for (step in 1..RUN) {
            val x = floor(here.x + cos(angle) * step).toInt()
            val z = floor(here.z + sin(angle) * step).toInt()
            if (!world.isChunkLoaded(x shr 4, z shr 4)) break
            if (x != lastX && z != lastZ && (floorAt(lastX, z) == null || floorAt(x, lastZ) == null)) break
            y = floorAt(x, z) ?: break
            if (!isStripGood(step - 0.5) || !isStripGood(step.toDouble())) break
            last = Location(world, x + 0.5, y.toDouble(), z + 0.5)
            lastX = x
            lastZ = z
        }
        return last?.takeUnless { here.hurtsUpTo(it) }
    }

    companion object {
        // In blocks. It hurts up to 6 blocks away.
        const val CALMS = 7.5
        const val SAFE = 6.0

        /** So far it looks for creepers: also from where it waits until one is calm. */
        const val NEAR = 14.0
        const val RUN = 9

        /** So far to each side of the straight way back all has to be good. */
        const val ASIDE = 2

        /** So far beside it the pathfinder may lead it. Until the next look it gets 0.4 blocks on, and is not to leave the strip before it is seen. */
        const val OFF = 1.6

        /** From this many blocks on a fall hurts. */
        const val FALL = 4

        /** So near to a place somebody or a building is spared. */
        const val SPARED = 8.0

        /** In ticks: so long a guard with a sword that has just come near still goes for its blow. */
        const val TO_STRIKE = 8

        /** Directions to each side. */
        const val TURNS = 6
    }
}
