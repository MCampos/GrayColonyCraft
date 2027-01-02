package graycolonycraft.guard

import graycolonycraft.building.Body
import graycolonycraft.building.Trip
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.feature.LOOK_TICKS
import org.bukkit.Location
import org.bukkit.entity.Player
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * How one [guard] comes along with a player: 2 to 5 blocks behind him, on foot, and never put there. While the player stays about where he is, so does the
 * guard. Only every [CHOOSE_TICKS] it looks for another place, and the game for a way there, and only when the player has moved on. Server thread only.
 */
internal class Escort(private val orders: Orders, private val guard: Guard) {
    private var trip: Trip? = null

    /** Where the player was when its place was chosen, or when it found no way. */
    private var chosenAt: Location? = null
    private var chooses = 0

    /** For so many ticks it waits after a way that was none, unless the player goes on. */
    private var rest = 0

    /** For how many ticks it has been in the way of the player. */
    private var inTheWay = 0

    fun stops(pause: Boolean = false) {
        trip = null
        inTheWay = 0
        rest = if (pause) REST_TICKS else 0
    }

    /** Every look. [pace] is how fast it walks when it need not catch up. */
    fun look(body: Body, leader: Player, colony: Colony, pace: Double) {
        val here = body.location ?: return
        val to = leader.location
        val away = here.distance(to)
        chooses -= LOOK_TICKS
        rest -= LOOK_TICKS
        inTheWay = if (isInTheWay(here, to, away)) inTheWay + LOOK_TICKS else 0
        val hasMoved = chosenAt?.let { it.world != to.world || it.distance(to) > if (rest > 0) MOVED_ON else if (trip != null) GOES_ON else MOVED } != false
        val isOnSite = chooses <= 0 && orders.isOnSite(colony, BlockPosition(here.world.key.toString(), here.blockX, here.blockY, here.blockZ))
        val isAsked = if (trip == null) isOnSite || (away > FAR || inTheWay > IN_THE_WAY_TICKS) && (rest <= 0 || hasMoved) else hasMoved
        if (isAsked && chooses <= 0) {
            chooses = CHOOSE_TICKS
            chosenAt = to
            rest = 0
            // In the air or on the water the player has no place for it.
            val place = placeBehind(to, colony) ?: (if (isOnSite) aside(body, here, colony) else null) ?: return halts(body, here)
            orders.takes(guard, place)
            val goal = Location(to.world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)
            val now = trip
            // A new trip has all its time again. An old one still knows the way overland.
            if (now == null || now.goal.distance(goal) > SAME_WAY || away < SAME_WAY) trip = Trip(goal) else now.goal = goal
        }
        body.hurries(if (trip != null && away > CATCHES_UP) max(pace, FAST) else pace)
        val now = trip ?: return
        if (max(abs(here.x - now.goal.x), abs(here.z - now.goal.z)) < THERE && abs(here.y - now.goal.y) < 1.5) {
            // The last step it does by itself. The next trip has all its time again.
            trip = null
            return
        }
        if (now.goesOn(body, here, LOOK_TICKS)) return
        halts(body, here)
        rest = REST_TICKS
    }

    /** The player stands in the middle of a site. */
    private fun aside(body: Body, here: Location, colony: Colony) =
        body.being?.let { orders.besideSite(colony, it, BlockPosition(here.world.key.toString(), here.blockX, here.blockY, here.blockZ)) }

    private fun halts(body: Body, here: Location) {
        trip = null
        if (body.walking) body.walkTo(here)
    }

    /** Almost in the same block, or right before the eyes. */
    private fun isInTheWay(here: Location, to: Location, away: Double): Boolean {
        if (away < CLOSE) return true
        if (away > BEFORE_EYES) return false
        val (x, z) = here.x - to.x to here.z - to.z
        val yaw = to.yaw * PI / 180
        return (x * -sin(yaw) + z * cos(yaw)) / away > AHEAD
    }

    private fun placeBehind(to: Location, colony: Colony): BlockPosition? {
        val world = to.world
        val key = world.key.toString()
        for (distance in DISTANCES) for (turn in TURNS) {
            val yaw = (to.yaw + 180 + turn) * PI / 180
            val (x, z) = floor(to.x - sin(yaw) * distance).toInt() to floor(to.z + cos(yaw) * distance).toInt()
            for (up in HEIGHTS) {
                val at = BlockPosition(key, x, to.blockY + up, z)
                if (!orders.isTaken(guard, at) && orders.isGood(world, colony, at)) return at
            }
        }
        return null
    }

    private companion object {
        // In ticks.
        const val CHOOSE_TICKS = 10
        const val REST_TICKS = 100
        const val IN_THE_WAY_TICKS = 40

        // In blocks.
        const val FAR = 5.0
        const val THERE = 0.8
        const val CLOSE = 1.2
        const val BEFORE_EYES = 3.5
        const val CATCHES_UP = 5.5
        const val MOVED = 1.5

        /** Each new way begins with a short halt, so on its way it does not take a new one for each step of the player. */
        const val GOES_ON = 4.0
        const val MOVED_ON = 6.0
        const val SAME_WAY = 8.0
        val DISTANCES = listOf(3.2, 4.3, 2.5)

        /** In degrees to the left and to the right of straight behind. */
        val TURNS = listOf(0, 35, -35, 70, -70, 100, -100)
        val HEIGHTS = listOf(0, 1, -1, 2, -2)

        /** The cosine of the angle within which it stands before the eyes. */
        const val AHEAD = 0.8

        /** The fastest that somebody may walk, see [graycolonycraft.building.Person.walkingSpeed]. */
        const val FAST = 1.3
    }
}
