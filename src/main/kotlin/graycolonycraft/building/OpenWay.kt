package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import java.util.PriorityQueue

/**
 * Looks for the first of [places] that somebody can walk to from the building around [home], and back again: dry all the way, and no step higher or lower
 * than a block. A hollow in a bank or a gap among leaves has none, although there is room for somebody. A shut door or gate counts as open: whoever lives
 * there has made that way.
 *
 * It begins at the place, so what is closed in is known at once. It takes its looks from those of [Overland] and loads no chunk. Server thread only.
 */
internal class OpenWay(private val world: World, private val places: List<BlockPosition>, private val home: BlockPosition, private val near: Int) {
    /** Null: there is none, or it is still looking. */
    var place: BlockPosition? = null
        private set

    private var isDone = false
    private var next = 0

    /** How often it has looked, and how many places belong to the last one of [places]. */
    private var looks = 0
    private var room = 0
    private val cost = HashMap<BlockPosition, Double>()
    private val done = HashSet<BlockPosition>()
    private val open = PriorityQueue<Pair<BlockPosition, Double>>(compareBy { it.second })

    /** Ask it in each look until it says no. */
    fun goesOn(): Boolean {
        while (!isDone && Overland.mayLook()) {
            if (++looks > MOST_LOOKS) {
                isDone = true
                break
            }
            val here = open.poll()?.first
            if (here == null) {
                begin()
            } else if (done.add(here)) {
                room++
                if (left(here) <= near && room >= ROOM) {
                    place = places[next - 1]
                    isDone = true
                } else {
                    lookAround(here)
                }
            }
        }
        return !isDone
    }

    /** With the next place. One that was come to from an earlier one has no way either. */
    private fun begin() {
        val start = places.getOrNull(next++)
        room = 0
        if (start == null) isDone = true else if (start !in done) reach(start, 0.0)
    }

    private fun left(from: BlockPosition) = between(from.x - home.x, from.z - home.z)

    private fun lookAround(here: BlockPosition) {
        for ((x, z) in DIRECTIONS) {
            val to = stepFrom(here, x, z) ?: continue
            // Not around the corner of something.
            if (x != 0 && z != 0 && (stepFrom(here, x, 0) == null || stepFrom(here, 0, z) == null)) continue
            reach(to, cost.getValue(here) + between(x, z))
        }
    }

    private fun reach(to: BlockPosition, price: Double) {
        if (to in done || price >= (cost[to] ?: Double.MAX_VALUE)) return
        cost[to] = price
        open += to to price + left(to) * HASTE
    }

    private fun stepFrom(here: BlockPosition, x: Int, z: Int): BlockPosition? {
        if (!world.isChunkLoaded((here.x + x) shr 4, (here.z + z) shr 4)) return null
        fun isOpen(dx: Int, y: Int, dz: Int) = world.getBlockAt(here.x + dx, y, here.z + dz).isOpen()
        if (!isOpen(x, here.y + 1, z)) return null
        if (!isOpen(x, here.y, z)) {
            // Up, with room to jump.
            return here.copy(x = here.x + x, y = here.y + 1, z = here.z + z).takeIf { carries(it) && isOpen(x, here.y + 2, z) && isOpen(0, here.y + 2, 0) }
        }
        val level = here.copy(x = here.x + x, z = here.z + z)
        if (carries(level)) return level
        return level.copy(y = here.y - 1).takeIf { isOpen(x, it.y, z) && carries(it) }
    }

    private fun carries(feet: BlockPosition) = feet.y > world.minHeight && world.getBlockAt(feet.x, feet.y - 1, feet.z).type.carriesWalkers()

    private fun Block.isOpen() = letsThrough() || Tag.DOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)

    private companion object {
        /** For all places together. */
        const val MOST_LOOKS = 6000

        /** Right beside the building a gap is a gap too: so many places belong together at least. */
        const val ROOM = 64

        /** As in the search for a way overland. */
        const val HASTE = 1.4
    }
}
