package graycolonycraft.life

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isBeside
import graycolonycraft.building.placeFor
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Day
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Way
import graycolonycraft.home.House
import graycolonycraft.home.homeDesignOf
import org.bukkit.Location
import org.bukkit.World
import java.util.UUID

/**
 * From a monster, at an alarm, in bad weather and at night the people of a colony go behind a door. Who has a bed sleeps in it at night, and who
 * is on duty goes on.
 */
internal object ShelterFeature : Feature {
    override fun start(shared: Shared): Running = Shelter(shared)
}

/** Whether [who] was sent inside or to bed at the last look, by something with a priority [below] that. */
internal fun Shared.isSentInside(who: Colonist, below: Int = Int.MAX_VALUE): Boolean {
    val what = people.personOf(who)?.calledAway ?: return false
    return running.any { feature -> feature.activities.any { it.isInside && it.priority < below && it.what == what } }
}

/** Whether [who] does nothing now but wait or sleep while the weather is bad. Not while it still ends a step of its work, or runs from a monster. */
internal fun Shared.isKeptInByWeather(who: Colonist, colony: Colony, world: World): Boolean =
    (Weather.isThunder(world) || Weather.isWet(world, colony.centre)) && isSentInside(who, below = Activity.FLEE) && people.personOf(who)?.atWork == false

/** Server thread only. */
internal class Shelter(private val shared: Shared) : Running {
    /** Why they are inside. When one takes over from another, everybody stays where he is. */
    private inner class Reason(
        why: String,
        override val priority: Int = Activity.INSIDE,
        one: String = "is not working",
        all: String = "are not working",
        val isThere: (Colonist, Colony, World) -> Boolean,
    ) : Activity {
        override val what = "$one, because $why"
        val ofAll = "$all, because $why"
        override val isInside get() = true
        override fun wants(who: Colonist, colony: Colony, world: World) = isThere(who, colony, world)
        override fun look(who: Colonist, body: Body?, world: World) = goInside(who, body, world, if (priority == Activity.FLEE) monsters.near(who) else null, priority >= Activity.SHELTER)
        override fun end(who: Colonist, body: Body?) = leave(who, body, null)
        override fun end(who: Colonist, body: Body?, next: Activity?) = leave(who, body, next)
    }

    /** One that goes to [house]: before its door, then behind it. */
    private class Flight(val body: Body, val house: House) {
        var way: Way? = null
        var isBeforeDoor = false
        var isInside = false
        var isLost = false

        /** By a monster. */
        var isHunted = false
    }

    /** One that found no house. [way] is null when it is where it stays. */
    private class Stand(var way: Way?)

    private val monsters = Monsters(shared) { who, world -> flights[who.id]?.house?.takeIf { it.isLoaded(world) }?.beforeDoor(world) }

    private val reasons = listOf(
        Reason("there is a monster nearby", Activity.FLEE, "is hiding", "are hiding") { who, colony, world ->
            monsters.near(who)?.place?.world == world && !monsters.sleepsOn(who, colony, world)
        },
        Reason("there is an alarm", Activity.SHELTER, "is hiding", "are hiding") { _, colony, _ -> shared.alarm.isOn(colony) },
        Reason("there is a thunderstorm") { _, _, world -> Weather.isThunder(world) },
        // Who is inside does not go out for a minute in which it is about to rain or to be night.
        Reason("it is raining or snowing") { who, colony, world ->
            Weather.isWet(world, colony.centre) || (Weather.isWet(world, colony.centre, soon = MINUTE) && shared.isSentInside(who))
        },
        Reason("it is night") { who, _, world -> Day.isNight(world) || (Day.isNight(world, soon = MINUTE) && shared.isSentInside(who)) },
    )
    override val activities: List<Activity> get() = reasons

    private val doors = shared.doors

    /** By the id of the colonist. */
    private val flights = HashMap<UUID, Flight>()
    private val stands = HashMap<UUID, Stand>()

    init {
        shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable(::lookAtDoors), DOOR_TICKS, DOOR_TICKS)
    }

    /** Nobody stays in the old house, and nobody runs there. */
    override fun hasMoved(before: Building, now: Building) {
        for (who in flights.filterValues { it.house.building.id == now.id }.keys) flights.remove(who)?.let { doors.forget(it.body) }
    }

    /** Who runs from a monster shuts the door as soon as it is through, before the monster is there too. */
    private fun lookAtDoors() {
        for (flight in flights.values) {
            val here = flight.body.location?.takeIf { flight.isHunted && !flight.isInside && !flight.isLost } ?: continue
            if (here.world.key.toString() != flight.house.building.corner.world || !flight.house.isBehindDoor(here)) continue
            flight.isInside = true
            doors.forget(flight.body)
        }
        doors.look()
    }

    /** [threat]: what it runs from. [inDanger]: it does not try for long to get there on foot. */
    private fun goInside(who: Colonist, body: Body?, world: World, threat: Monsters.Threat?, inDanger: Boolean): Boolean {
        val here = body?.location ?: return true
        fun isGood(flight: Flight) = flight.body === body && flight.house.isLoaded(world) && (!flight.isInside || flight.house.holds(here)) &&
            (threat == null || (!flight.isLost && if (flight.isInside) !flight.house.isPastDoor(threat.place) else flight.house.isBefore(here, threat.place)))
        val flight = flights[who.id]?.takeIf(::isGood) ?: houseFor(who, here, threat?.place)?.let { Flight(body, it) }
        if (flight == null) {
            flights.remove(who.id)?.let { doors.forget(it.body) }
            return if (threat == null) standStill(who, body, here) else runAway(who, body, here, threat)
        }
        flights[who.id] = flight
        flight.isHunted = threat != null
        stands.remove(who.id)
        val house = flight.house
        // Somebody may have opened it to the monster.
        if (flight.isInside && threat != null) doors.shutAfter(house, world)
        if (flight.isLost || flight.isInside) return true
        if (flight.way == null && house.isBehindDoor(here)) {
            flight.isInside = true
            doors.shutAfter(house, world)
            doors.forget(body)
            return true
        }
        // With a monster behind it, it does not stop before the door.
        if (house.isPastDoor(here) || (threat != null && house.isNearDoor(here))) flight.isBeforeDoor = true
        val place = (if (flight.isBeforeDoor) house.behindDoor(world) else house.beforeDoor(world)) ?: return lost(flight)
        if (house.isNearDoor(here)) {
            doors.shutAfter(house, world)
            if (!house.isPastDoor(here)) doors.open(house, world, body)
        }
        val isHurried = inDanger || flight.isBeforeDoor
        val way = flight.way?.takeIf { it.place == place && it.hurried == isHurried } ?: Way(place, isHurried).also { flight.way = it }
        when (way.look(body, LOOK_TICKS)) {
            Arrival.ON_THE_WAY -> Unit
            Arrival.STUCK -> return lost(flight)
            Arrival.THERE -> if (flight.isBeforeDoor) {
                flight.isInside = true
                doors.forget(body)
            } else {
                flight.isBeforeDoor = true
            }
        }
        return true
    }

    /** It cannot get in, and stays where it is. */
    private fun lost(flight: Flight): Boolean {
        flight.isLost = true
        doors.forget(flight.body)
        return true
    }

    /** Its home, else where it works, else the nearest building with a door. Away from a [foe] before all that, and never one that the foe is nearer to. */
    private fun houseFor(who: Colonist, here: Location, foe: Location?): House? {
        val home = shared.colonies.lifeOf(who).home
        fun away(it: Building) = it.corner.run { (x - here.x) * (x - here.x) + (z - here.z) * (z - here.z) }
        fun isBehindFoe(it: Building) = foe != null && (it.corner.x - here.x) * (foe.x - here.x) + (it.corner.z - here.z) * (foe.z - here.z) > 0
        val order = if (foe != null) compareBy(::isBehindFoe, ::away) else compareBy<Building>({ it.id != home }, { shared.colonies.workerOf(it)?.id != who.id }, ::away)
        return buildingsAround(who)
            .sortedWith(order)
            .filter { it.corner.world == here.world.key.toString() }
            .mapNotNull { building -> homeDesignOf(building)?.let { House(building, it) } }
            .find { it.hasDoor && it.isLoaded(here.world) && it.behindDoor(here.world) != null && (foe == null || it.isBefore(here, foe)) }
    }

    /** Whether somebody at [here] is at its door well before a [foe], or behind it already, and the foe is not inside. */
    private fun House.isBefore(here: Location, foe: Location): Boolean {
        val door = beforeDoor(here.world) ?: return false
        return !isPastDoor(foe) && (isPastDoor(here) || door.distance(here) * SLOWER + LEAD < door.distance(foe))
    }

    /** On and on while it is after it, and not out of the claim. */
    private fun runAway(who: Colonist, body: Body, here: Location, threat: Monsters.Threat): Boolean {
        if (body.walking || shared.plugin.server.currentTick - threat.seen > 2 * LOOK_TICKS) return true
        val claim = colonyOf(who)?.claim ?: return true
        awayFrom(threat.place, here) { x, z -> claim.containsBlock(here.world.key.toString(), x, z) }?.let { body.walkTo(it) }
        return true
    }

    private fun colonyOf(who: Colonist) = shared.colonies.all().find { it.id == who.colony }

    private fun buildingsAround(who: Colonist): List<Building> = colonyOf(who)?.let(shared.colonies::buildingsOf).orEmpty()

    /** Near the Town Hall, else the Builder's Hut, else where it is. */
    private fun standStill(who: Colonist, body: Body, here: Location): Boolean {
        val stand = stands.getOrPut(who.id) {
            if (body.walking) body.walkTo(here)
            Stand(placeToStand(who, here)?.let(::Way))
        }
        if (stand.way?.look(body, LOOK_TICKS) != Arrival.ON_THE_WAY) stand.way = null
        return true
    }

    /** Null: it is near enough, or there is no place. */
    private fun placeToStand(who: Colonist, here: Location): Location? {
        val world = here.world
        val buildings = buildingsAround(who)
        val hall = listOf(Blueprints.TOWN_HALL, Blueprints.BUILDERS_HUT).firstNotNullOfOrNull { type -> buildings.find { it.type == type.name } }
        val design = hall?.design ?: return null
        if (hall.corner.world != world.key.toString() || !world.hasLoaded(hall.site, design)) return null
        if (!hall.site.isBeside(design, here.x, here.z, NEAR)) return null
        val from = BlockPosition(hall.corner.world, here.blockX, here.blockY, here.blockZ)
        return world.placeFor(hall.corner, hall.site, design, from)?.run { Location(here.world, x + 0.5, y.toDouble(), z + 0.5) }
    }

    /** The door is open when it sets off again, and is closed behind it. It stays shut when [next] is done in the same house. */
    private fun leave(who: Colonist, body: Body?, next: Activity?) {
        if (next is Reason) return
        stands.remove(who.id)
        val flight = flights.remove(who.id) ?: return
        doors.forget(flight.body)
        if (next?.isInside == true && flight.house.building.id == shared.colonies.lifeOf(who).home) return
        val here = body?.location ?: return
        if (flight.body === body && flight.house.isLoaded(here.world) && flight.house.holds(here)) doors.open(flight.house, here.world, body)
    }

    // ---- For the owner

    private fun reasonOf(who: Colonist): Reason? {
        val what = shared.people.personOf(who)?.calledAway ?: return null
        return reasons.find { it.what == what }
    }

    override fun info(colony: Colony): List<String> {
        val all = shared.colonies.colonistsOf(colony)
        val now = all.mapNotNull(::reasonOf)
        return reasons.mapNotNull { reason -> now.count { it === reason }.takeIf { it > 0 }?.let { "$it of ${all.size} colonists ${reason.ofAll}" } }
    }

    override fun about(colonist: Colonist): List<String> = listOfNotNull(reasonOf(colonist)?.what?.replaceFirstChar(Char::uppercase))

    override fun close() = doors.close()

    private companion object {
        /** Ticks between two looks of an activity. */
        const val LOOK_TICKS = 20

        const val DOOR_TICKS = 4L

        /** In ticks. */
        const val MINUTE = 1200

        /** In blocks: so near to the Town Hall it stays where it is. */
        const val NEAR = 6.0

        /** In blocks: so much nearer to a door than the monster it has to be. */
        const val LEAD = 2.0

        /** A zombie that is after somebody walks so much faster than a colonist. */
        const val SLOWER = 1.3
    }
}
