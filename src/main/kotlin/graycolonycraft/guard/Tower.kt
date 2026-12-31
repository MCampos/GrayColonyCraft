package graycolonycraft.guard

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.building.isBeside
import graycolonycraft.colony.BlockPosition
import graycolonycraft.home.House
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import kotlin.math.abs

/** How far from its tower a guard goes and looks, in blocks: 40 at level 1, and 10 more with each further one. */
internal fun rangeOf(level: Int): Double = 30.0 + 10.0 * level

/** A Guard Tower as its [design] says that it stands: the way in, and the ladder through all floors up to the platform. */
internal class Tower(val building: Building, val design: Blueprint) {
    val house = House(building, design)
    val range = rangeOf(design.level)

    private val ladders = design.parts.filterValues { it.block == "ladder" }.keys.sortedBy { it.y }

    /** So high are the feet of who stands on the lowest floor. */
    private val ground = building.site.at(ladders.first()).y.toDouble()
    private val top = building.site.at(ladders.last()).y + 1.0

    fun middle(world: World): Location = middle(world, building.site.middle(design))

    private fun isAtLadder(place: Location) = building.site.at(ladders.first()).let { abs(place.x - it.x - 0.5) < 0.5 && abs(place.z - it.z - 0.5) < 0.5 }

    /** On the ladder, or on one of the floors above the lowest. Who hops over the doorstep is not. */
    fun isUp(place: Location) = house.holds(place) && (place.y > ground + 2 || (place.y > ground - 0.1 && isAtLadder(place)))

    fun isOnPlatform(place: Location) = house.holds(place) && place.y > top - 0.1

    /** The platform juts out by one block over the walls: who stands under its edge is outside. */
    private fun isWithinWalls(place: Location) = !building.site.isBeside(design, place.x, place.z, -1.0)

    fun isInside(place: Location) = isUp(place) || (isWithinWalls(place) && house.isPastDoor(place))

    fun isInRoom(place: Location) = !isUp(place) && isWithinWalls(place) && house.isBehindDoor(place)

    /** Somebody may have broken the ladder or put something on the platform. */
    fun hasWayUp(world: World) = !building.isUpgraded && ladders.all { world.blockAt(building.site.at(it)).type == Material.LADDER } &&
        world.canStandAt(before(ladders.last().copy(y = ladders.last().y + 1)))

    fun footOfLadder(world: World) = middle(world, before(ladders.first()))

    fun platform(world: World) = middle(world, before(ladders.last())).apply { y = top }

    /** The next place on the ladder for who is at the height [from]. Null: it is at the end. */
    fun climb(world: World, from: Double, up: Boolean): Location? {
        val y = if (up) from + CLIMB else from - CLIMB
        if (y > top - 0.1 || y < ground) return null
        return middle(world, building.site.at(ladders.first())).apply { this.y = y }
    }

    /** The ladders hang on the wall behind them. */
    private fun before(ladder: Cell): BlockPosition = building.site.at(ladder.copy(z = ladder.z + Side.TOWARDS.dz))

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    private companion object {
        /** In blocks for each look: as fast as a player. */
        const val CLIMB = 0.25
    }
}
