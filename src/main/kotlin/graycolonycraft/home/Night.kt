package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.putSafely
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Way
import org.bukkit.Location
import org.bukkit.World

/**
 * The doors that colonists have opened. One stays open as long as one of them still has to go through, and is closed again after the last.
 * A path of the game does not lead through a closed door, so it must be open before somebody sets off through it.
 */
internal class Doors {
    private class Opened(val house: House, val world: World) {
        val users = HashSet<Body>()
    }

    /** By the id of the building. */
    private val all = HashMap<Any, Opened>()

    /** [body] wants to go through. Call it again while it does: somebody may close the door. */
    fun open(house: House, world: World, body: Body) {
        val mine = all[house.building.id]
        if (house.turnDoor(world, open = true) || mine != null) (mine ?: Opened(house, world).also { all[house.building.id] = it }).users += body
    }

    /** Shuts it as soon as nobody goes through any more, also when it stood open before. */
    fun shutAfter(house: House, world: World) {
        all.getOrPut(house.building.id) { Opened(house, world) }
    }

    fun forget(body: Body) = all.values.forEach { it.users -= body }

    /** Closes those that nobody needs any more. */
    fun look() = all.values.removeIf { door ->
        door.users.removeIf { body ->
            val here = body.location
            here == null || here.world != door.world || (!door.house.holds(here) && !door.house.isNearDoor(here))
        }
        door.users.isEmpty() && shut(door)
    }

    fun close() {
        all.values.forEach(::shut)
        all.clear()
    }

    /** False when it is not loaded, or somebody stands in it, a player too: then it waits. */
    private fun shut(door: Opened): Boolean {
        if (!door.house.isLoaded(door.world) || door.house.isDoorwayUsed(door.world)) return false
        door.house.turnDoor(door.world, open = false)
        return true
    }
}

/** One colonist in one night: its [body] goes to the door of [house], through it, and lies down in [bed] or beside it. */
internal class Night(val body: Body, val house: House, val bed: BedPlace, private val world: World, private val doors: Doors) {
    private enum class Goal { DOOR, INSIDE, BED }

    private var goal: Goal? = null
    private var way: Way? = null
    private var lost = false

    /** Where it lies. */
    private var inBed = false
    private var onFloor = false

    /** Also: it is seen there. */
    val liesInBed: Boolean get() = inBed && body.location != null

    /** For the owner. */
    val state: String
        get() = when {
            inBed -> "Asleep in bed"
            onFloor -> "Asleep on the floor: the bed is broken, or somebody else is in it"
            lost -> "Cannot get to bed"
            else -> "Going to bed"
        }

    /** Every second. False: it cannot get there, and walks about. */
    fun look(): Boolean {
        if (lost) return false
        if (onFloor || (inBed && house.isFree(world, bed))) return true
        if (inBed) {
            body.getUp()
            inBed = false
        }
        val here = body.location ?: return true
        var next = goal ?: if (house.hasDoor && !house.holds(here)) Goal.DOOR else Goal.BED
        while (true) {
            goal = next
            val place = placeOf(next)
            if (place != null) {
                if (!house.isBehindDoor(here) && (next != Goal.DOOR || house.isNearDoor(here))) doors.open(house, world, body)
                when (wayTo(place, next).look(body, LOOK)) {
                    Arrival.ON_THE_WAY -> return true
                    Arrival.STUCK -> return giveUp()
                    Arrival.THERE -> if (next == Goal.BED) return lieDown(place)
                }
            } else if (next == Goal.BED) {
                return giveUp()
            }
            next = Goal.entries[next.ordinal + 1]
        }
    }

    private fun placeOf(goal: Goal): Location? = when (goal) {
        Goal.DOOR -> house.beforeDoor(world)
        Goal.INSIDE -> house.behindDoor(world)
        Goal.BED -> house.beside(world, bed)
    }

    private fun wayTo(place: Location, goal: Goal): Way {
        way?.takeIf { it.place == place }?.let { return it }
        if (goal == Goal.BED && house.isUpstairs(bed) && !body.climbsTo(place)) body.putSafely(place)
        // From the door on it is a few steps, and the door is open meanwhile.
        return Way(place, hurried = goal != Goal.DOOR).also { way = it }
    }

    private fun giveUp(): Boolean {
        lost = true
        doors.forget(body)
        return false
    }

    private fun lieDown(floor: Location): Boolean {
        inBed = house.isFree(world, bed)
        onFloor = !inBed
        if (inBed) house.clearMark(world, bed)
        doors.forget(body)
        body.sleepIn(if (inBed) house.whereToLie(world, bed) else floor)
        return true
    }

    /**
     * It is morning, or it does not live here any more. It stands beside its bed, or behind the door when the bed is upstairs and no ladder leads there, and can get out.
     * When it [stays] inside, for the rain for one, the door is not opened.
     */
    fun end(stays: Boolean = false) {
        val lay = inBed || onFloor
        if (lay) body.getUp()
        inBed = false
        onFloor = false
        val here = body.location ?: return
        if (!house.isLoaded(world)) return
        if (lay) {
            house.clearMark(world, bed)
            val beside = house.beside(world, bed)
            val climbs = house.isUpstairs(bed) && beside != null && body.climbsTo(beside)
            (if (house.isUpstairs(bed) && !climbs) house.behindDoor(world) else beside)?.let { body.putSafely(it, orNear = true) }
            // The door opens when it has come down.
            if (climbs) return doors.forget(body)
        }
        if (stays) doors.forget(body) else if (house.holds(here)) doors.open(house, world, body)
    }

    private companion object {
        /** Ticks between two looks. */
        const val LOOK = 20
    }
}
