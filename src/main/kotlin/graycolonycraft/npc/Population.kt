package graycolonycraft.npc

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Job
import graycolonycraft.building.Person
import graycolonycraft.building.Site
import graycolonycraft.building.Trip
import graycolonycraft.building.canStandAt
import graycolonycraft.building.harmBeside
import graycolonycraft.building.hurts
import graycolonycraft.building.isBeside
import graycolonycraft.building.isInLava
import graycolonycraft.building.jobsOf
import graycolonycraft.building.putSafely
import graycolonycraft.building.safePlace
import graycolonycraft.building.wayOut
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Day
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.time.Instant
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/**
 * The colonists of all colonies as they are seen. It looks at them every [LOOK_TICKS]: who is missing gets a body, who is free walks about
 * near the centre, and who stands in the place of a building that goes up is sent away. It never loads a chunk. [newBody] makes the body of
 * a colonist, with the name above its head, at a place, or null when there can be none now. Here it is seen to what a colonist does when: one of
 * the [activities] goes before its work, and its work before its free time. Server thread only.
 */
class Population internal constructor(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    private val activities: () -> List<Activity> = { emptyList() },
    private val newBody: (Colonist, String, Location) -> Body?,
) {
    /** All numbers are looks. */
    private inner class Resident(val colonist: Colonist) {
        /** What it wants to do instead of work, and what it does: that begins when whoever works with it has let go. */
        var wanted: Activity? = null
        var activity: Activity? = null

        var job = Job.NONE

        /** What its body has above its head. */
        var shown = Job.NONE
        val name = colonist.name
        val person = Person { place ->
            shown = job
            newBody(colonist, job.above + name, place)
        }

        /** How long it has had no body in the world, and how many bodies were made since it was last seen. */
        var missing = 0
        var tries = 0

        /** Where it walks to, for how long, and how many walks in a row ended elsewhere. */
        var goal: BlockPosition? = null
        var walked = 0
        var misses = 0
        var pause = 0

        /** How many walks in a row have ended elsewhere, whatever that says about where it is. */
        var astray = 0

        /** Where it spends its free time, if not near the centre: where it is or goes there, for how many more looks it is seen at work, and its tool. */
        var haunt: Haunt? = null
        var spot: Spot? = null
        var acts = 0
        var isClose = false
        var showsTool = false

        /**
         * A walk to somewhere near says nothing when it ends a bit early. But after a miss a place far away was looked for: when the goal is near all the same,
         * there is none, and then such a walk counts too. At a building the goals are often near, so there it takes more of them.
         */
        val isNearAll get() = astray > 0 && (spot == null || astray >= MISSES)

        /** Where it was when the first of these [misses] set off. */
        var missesFrom: Location? = null

        /** The way back from far away. */
        var back: Trip? = null

        var inTheWay = 0
        var leftAlone = 0

        /** Where it gets out of what hurts it, and for how many looks at that it has been hurt. */
        var refuge: Location? = null
        var hurtFor = 0

        fun forgetWalk(pause: Int) {
            goal = null
            walked = 0
            misses = 0
            astray = 0
            back = null
            leaveSpot()
            this.pause = pause
        }

        fun leaveSpot() {
            person.body?.let { haunt?.leaves(it) }
            spot = null
            acts = 0
            isClose = false
        }

        /** From [haunt] to something else. Whoever works with it already has given it what it holds now. */
        fun leaveHaunt() {
            if (haunt == null) return
            leaveSpot()
            haunt = null
            if (showsTool && !person.atWork) {
                person.body?.hold(null)
                person.body?.lookAhead()
            }
            showsTool = false
        }
    }

    private class Place(val site: Site, val blueprint: Blueprint) {
        fun holds(x: Double, z: Double) = !site.isBeside(blueprint, x, z, HALF_WIDTH)
    }

    /** The colony as it is at one look. */
    private inner class Surroundings(val world: World, private val centre: BlockPosition, val colony: Colony) {
        private val buildings = colonies.buildingsOf(colony)
            .mapNotNull { building -> building.design?.let { building.state to Place(building.site, it) } }
        /** Where the builder is at work, or will be: who has nothing to do there makes room. */
        private val goingUp = buildings.filter { it.first != BuildingState.FINISHED }.map { it.second }
        private val players = world.players.filterNot { it.hasMetadata("NPC") }.map { it.location }

        val isWatched = isWatched(centre.x + 0.5, centre.z + 0.5)

        fun isWatched(x: Double, z: Double) = players.any { max(abs(it.x - x), abs(it.z - z)) <= SEEN_FROM }

        fun isInTheWay(here: Location) = goingUp.any { it.holds(here.x, here.z) }

        val area = Area(centre.x - RADIUS..centre.x + RADIUS, centre.y, centre.z - RADIUS..centre.z + RADIUS)

        /**
         * Somewhere near the centre, or in another [area], outside of every building and if possible not beside what hurts. Null when a few tries find none. The centre is
         * where somebody stood: that may have been in the air, and the ground may be gone. So when nothing is about as high, the surface will do.
         */
        fun freePlace(area: Area = this.area): BlockPosition? {
            val asHigh = { _: Int, _: Int -> (0..UNEVEN).asSequence().flatMap { sequenceOf(area.y + it, area.y - it) } }
            return freePlace(area, asHigh) { world.harmBeside(it) == null } ?: freePlace(area, asHigh)
                ?: freePlace(area, { x, z -> sequenceOf(world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1) })
        }

        /** The same for a walk that is to show whether somebody gets away from [from]: if possible far enough from there to say so. */
        fun freePlace(area: Area, from: Location?): BlockPosition? {
            val first = freePlace(area) ?: return null
            if (from == null || from.world != world) return first
            return generateSequence(first) { freePlace(area) }.take(FAR_TRIES).find { from.isFarFrom(it) } ?: first
        }

        private fun freePlace(area: Area, heights: (Int, Int) -> Sequence<Int>, isGood: (BlockPosition) -> Boolean = { true }): BlockPosition? {
            repeat(PLACE_TRIES) {
                val x = area.xs.random()
                val z = area.zs.random()
                if (!world.isChunkLoaded(x shr 4, z shr 4) || buildings.any { it.second.holds(x + 0.5, z + 0.5) }) return@repeat
                heights(x, z).map { BlockPosition(centre.world, x, it, z) }.find { world.canStandAt(it) && isGood(it) }?.let { return it }
            }
            return null
        }
    }

    /** See [graycolonycraft.feature.Running.onDuty]. */
    internal var onDuty: (Colonist) -> Boolean = { false }

    /** Where who has nothing to do goes: the first that knows something for him. When none does, he strolls near the centre. */
    internal val pastimes = mutableListOf<Pastime>()

    /** By the id of the colonist. */
    private val residents = HashMap<UUID, Resident>()

    /** Bodies of dead ones that are still to be removed. */
    private val dead = mutableListOf<Body?>()
    private var told = false
    private var toldOfActivity = false
    private val day = Day({ activities() }) { activity, cause ->
        val what = "That a colonist ${activity.what} has failed. It works meanwhile and tries it again; further errors are not logged"
        if (!toldOfActivity) plugin.logger.log(Level.SEVERE, what, cause)
        toldOfActivity = true
    }

    fun start() {
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable { residents.values.toList().forEach { guarded(it) { getOut(it) } } }, HURT_TICKS, HURT_TICKS)
    }

    /** Who builds at [site]. Null when no colony is there. */
    fun builderFor(site: Site): Person? =
        site.corner.run { colonies.at(world, x, z) }?.let { withJob(it, Job.BUILDER) }

    /** Who does [job] in [colony], or null. */
    fun withJob(colony: Colony, job: Job): Person? = residentsOf(colony).find { it.job == job }?.person

    /** Who works in [building], or null. */
    fun workerOf(building: Building): Person? = colonies.workerOf(building)?.let(::personOf)

    /** [who] as it is seen. Null: it is in no colony. */
    fun personOf(who: Colonist): Person? =
        colonies.all().find { it.id == who.colony }?.let(::residentsOf)?.find { it.colonist.id == who.id }?.person

    /** Who is seen as [person], or null. */
    internal fun colonistOf(person: Person): Colonist? = residents.values.find { it.person === person }?.colonist

    /** A body for somebody who is no colonist, with [name] above its head. Nothing here knows of it afterwards: who asks looks after it and removes it. */
    internal fun guest(id: UUID, name: String, place: Location): Body? =
        // Only for the call. It is in no list and is never stored.
        newBody(Colonist(id, id, name, Instant.EPOCH), name, place)

    /** Whose body [being] is, or null. */
    fun whoIs(being: Entity): Colonist? =
        if (being !is Player) null else residents.values.find { it.person.body?.isSeenAs(being) == true }?.colonist

    /** [who] has died. Its body goes, and what it did ends; whoever works with it must have let go. */
    fun forget(who: Colonist) {
        val resident = residents.remove(who.id) ?: return
        val body = resident.person.body
        guarded(resident) { resident.activity?.let { day.tried(it, who, Unit) { it.end(who, body) } } }
        guarded(resident) {
            body?.let(dead::add)
            resident.person.vanish()
            dead -= body
        }
    }

    /** Whose body could not be removed at the death. */
    private fun removeTheDead() {
        dead.removeAll { body ->
            try {
                body?.remove()
                true
            } catch (_: Exception) {
                false
            } catch (_: LinkageError) {
                false
            }
        }
    }

    /** Nobody is left in any world. For the end of the plugin. */
    fun close() {
        removeTheDead()
        residents.values.forEach { guarded(it) { it.person.vanish() } }
        residents.clear()
    }

    private fun residentsOf(colony: Colony): List<Resident> = colonies.jobsOf(colony).map { (colonist, job) ->
        residents.getOrPut(colonist.id) { Resident(colonist) }.also { it.job = job }
    }

    private fun look() {
        removeTheDead()
        colonies.all().forEach(::look)
    }

    /**
     * Whoever stands in or on something that hurts leaves it at once, whatever it does. Whoever moves it otherwise waits while it walks, and then sends
     * it on its way again. In lava, or when it does not get out, it is put there. The way out may lead over what hurts, so it leads only to the
     * nearest place where somebody can stand; from there an ordinary way leads to where nothing beside it hurts.
     */
    private fun getOut(resident: Resident) {
        val body = resident.person.body
        val here = body?.location
        if (here == null || !here.hurts()) {
            if (resident.refuge != null && here?.harmBeside() != null) here.safePlace()?.let(body::walkTo)
            resident.refuge = null
            resident.hurtFor = 0
            return
        }
        if (resident.hurtFor == 0) body.getUp()
        // A search is not for each look, when there is no such place.
        if (resident.hurtFor % OUT_LOOKS == 0 && resident.refuge?.hurts() != false) resident.refuge = here.wayOut()
        resident.hurtFor++
        val refuge = resident.refuge ?: return
        if (!here.isInLava() && resident.hurtFor <= OUT_LOOKS) return body.leaveTo(refuge)
        // Beside what hurts is still better than in it.
        if (!body.putSafely(refuge, orNear = true)) body.putAt(refuge)
    }

    private fun look(colony: Colony) {
        val world = plugin.server.worlds.find { it.key.toString() == colony.centre.world }
        val around = world?.let { Surroundings(it, colony.centre, colony) }
        residentsOf(colony).forEach {
            // Citizens would bring it back with the world. By then there may be a new one.
            guarded(it) {
                if (around == null) {
                    it.person.vanish()
                } else if (see(it, colony, around.world)) {
                    look(it, around)
                }
            }
        }
    }

    /** Whether [who] gets away from danger, or out of what hurts it. As it was at the last look. */
    internal fun flees(who: Colonist): Boolean = residents[who.id]?.run { (wanted?.priority ?: 0) >= Activity.FLEE || refuge != null } == true

    /**
     * What [resident] does from now on. Whoever works with it hears that it is called away, and nothing else happens before he has let go. False:
     * somebody has its attention, and everything stays as it is. Only danger goes before that.
     */
    private fun see(resident: Resident, colony: Colony, world: World): Boolean {
        val wanted = day.activityOf(resident.colonist, colony, world, onDuty(resident.colonist))
        if (resident.person.isHeld) {
            if ((wanted?.priority ?: 0) < Activity.FLEE) return false
            resident.person.goOn()
        }
        resident.wanted = wanted
        resident.person.calledAway = resident.wanted?.what
        resident.person.body?.flees((resident.wanted?.priority ?: 0) >= Activity.FLEE)
        val last = resident.activity ?: return true
        if (last === resident.wanted) return true
        resident.activity = null
        day.tried(last, resident.colonist, Unit) { last.end(resident.colonist, bodyIn(resident, world), resident.wanted) }
        return true
    }

    private fun bodyIn(resident: Resident, world: World): Body? = resident.person.body?.takeIf { it.location?.world == world }

    /** Lets the activity go on, if there is one and the work has let go. True: it moves the body itself. */
    private fun isBusy(resident: Resident, world: World): Boolean {
        if (resident.person.atWork) return false
        val activity = resident.wanted ?: return false
        resident.activity = activity
        return day.tried(activity, resident.colonist, false) { activity.look(resident.colonist, bodyIn(resident, world), world) }
    }

    private fun look(resident: Resident, around: Surroundings) {
        // Also while it works: who moves it sends it on its way again.
        if (resident.job != resident.shown) {
            resident.shown = resident.job
            resident.person.body?.rename(resident.job.above + resident.name)
        }
        val body = bodyIn(resident, around.world)
        body?.resize(if (resident.job == Job.CHILD) CHILD_SIZE else 1.0)
        if (resident.wanted != null) resident.leaveHaunt()
        if (resident.leftAlone == 0 && isBusy(resident, around.world)) {
            resident.forgetWalk(0)
            // Nobody is seen doing it. As soon as there is a body, it goes on with that.
            if (body == null) bringBack(resident, around) else resident.missing = 0
            return
        }
        if (!resident.person.isFree()) {
            resident.leaveHaunt()
            return resident.forgetWalk(0)
        }
        if (resident.leftAlone > 0) {
            resident.leftAlone--
            return
        }
        val here = body?.location
        if (here == null) return bringBack(resident, around)
        resident.missing = 0
        resident.tries = 0
        if (around.isInTheWay(here)) return sendAway(resident, body, around)
        resident.inTheWay = 0
        val isNear = around.isWatched(here.x, here.z)
        if (!isNear && !around.isWatched) return
        // Who is on his way or stands a while is not asked about before he wants to go on.
        val haunt = resident.haunt?.takeIf { resident.goal != null || resident.pause > 0 }
            ?: pastimes.firstNotNullOfOrNull { it.hauntOf(resident.colonist, around.colony, around.world) }
        if (haunt !== resident.haunt) {
            resident.leaveHaunt()
            // Who is there already stands a while first: often there is work again in a moment.
            resident.forgetWalk(if (haunt == null || haunt.area.isFar(here)) 0 else STAY.random())
            resident.haunt = haunt
        }
        // Who goes elsewhere than near the centre stays where he is while nobody is near him.
        if (haunt == null || isNear) walkAbout(resident, body, here, around)
    }

    private fun areaOf(resident: Resident, around: Surroundings) = resident.haunt?.area ?: around.area

    private fun bringBack(resident: Resident, around: Surroundings) {
        if (!around.isWatched) return
        // A new body needs some ticks to appear, and one that was unloaded comes back by itself.
        val patience = if (resident.person.body == null && resident.tries == 0) 1 else 2 shl resident.tries.coerceAtMost(5)
        if (++resident.missing < patience) return
        // The new one comes at the next look, see [Person.appear].
        if (resident.person.body != null) return resident.person.vanish()
        val place = around.freePlace()
        if (place == null) {
            resident.missing = patience - NO_PLACE_LOOKS
            return
        }
        resident.missing = 0
        resident.tries++
        resident.forgetWalk(pause())
        resident.person.appear(place.middle(around.world))
    }

    /** The job waits as long as somebody stands there. */
    private fun sendAway(resident: Resident, body: Body, around: Surroundings) {
        resident.forgetWalk(0)
        when (resident.inTheWay++) {
            AWAY_LOOKS -> around.freePlace(areaOf(resident, around))?.let { put(body, it.middle(around.world)) }
            GONE_LOOKS -> {
                resident.inTheWay = 0
                resident.person.vanish()
            }
            // Also again: a walk can end a bit too early, at the edge of the building.
            else -> if (resident.inTheWay == 1 || !body.walking) around.freePlace(areaOf(resident, around))?.let { body.walkTo(it.middle(around.world)) }
        }
    }

    private fun walkAbout(resident: Resident, body: Body, here: Location, around: Surroundings) {
        val area = areaOf(resident, around)
        if (area.isFar(here)) return comeBack(resident, body, here, around)
        resident.back = null
        if (body.walking && ++resident.walked < WALK_LOOKS) return
        resident.walked = 0
        resident.goal?.let {
            if (stepsUp(resident, body, here)) return
            resident.goal = null
            val there = max(abs(here.x - it.x - 0.5), abs(here.z - it.z - 0.5)) < 2 && abs(here.y - it.y) < 2
            // Who has got away from where it was is not shut in, and tries another place.
            val from = resident.missesFrom
            if (there || from == null || from.world != here.world || from.distance(here) > SHUT_IN) resident.misses = 0
            else if (from.isFarFrom(it) || resident.isNearAll) resident.misses++
            resident.astray = if (there) 0 else resident.astray + 1
            resident.pause = if (resident.haunt == null) pause() else STAY.random()
            if (there) arrives(resident, body) else resident.leaveSpot()
        }
        if (resident.pause > 0) {
            resident.pause--
            return amuses(resident, body)
        }
        resident.leaveSpot()
        val spot = if (resident.misses >= MISSES) null else resident.haunt?.next(body, around.world, inOpen = resident.astray >= ASTRAY)
        val place = spot?.place?.run { BlockPosition(world.key.toString(), blockX, blockY, blockZ) }
            ?: around.freePlace(area, resident.missesFrom?.takeIf { resident.astray > 0 })
        if (place == null) {
            resident.pause = NO_PLACE_LOOKS
        } else if (resident.misses >= MISSES) {
            // In a pit or behind a wall: so many places in a row, and it gets to none of them and nowhere else either.
            resident.forgetWalk(pause())
            put(body, place.middle(around.world))
        } else {
            resident.goal = place
            resident.spot = spot
            resident.haunt?.takeUnless { resident.showsTool }?.let { haunt ->
                body.hold(haunt.toolOf(resident.colonist))
                resident.showsTool = true
            }
            if (resident.misses == 0) resident.missesFrom = here
            body.walkTo(place.middle(around.world), slowly = true)
        }
    }

    /** A stroll ends up to a block early. Who wants to stand at a [Spot] makes one more step. True: now. */
    private fun stepsUp(resident: Resident, body: Body, here: Location): Boolean {
        val place = resident.spot?.place ?: return false
        if (resident.isClose || body.walking || here.world != place.world || here.distance(place) !in STEP) return false
        resident.isClose = true
        body.walkTo(place)
        return true
    }

    private fun arrives(resident: Resident, body: Body) {
        val sight = resident.spot?.sight ?: return
        body.lookAt(sight)
        if (resident.spot?.act != null && Random.nextBoolean()) resident.acts = ACTS.random()
    }

    /** What it does at its [Spot] while it stands there. It makes room for who works there. */
    private fun amuses(resident: Resident, body: Body) {
        val spot = resident.spot ?: return
        if (resident.haunt?.isNeeded(spot, body) == true) {
            resident.pause = 0
            return
        }
        val sight = spot.sight ?: return
        if (resident.acts == 0 || body.walking) return
        resident.acts--
        body.workAt(sight)
        if (resident.acts % 2 == 0) spot.act?.seen?.invoke(sight)
    }

    /** However far it is, on foot if there is a way. */
    private fun comeBack(resident: Resident, body: Body, here: Location, around: Surroundings) {
        resident.goal = null
        if (resident.pause > 0) {
            resident.pause--
            return
        }
        val back = resident.back ?: around.freePlace(areaOf(resident, around))?.let { Trip(it.middle(around.world)) }?.also { resident.back = it }
        if (back == null) {
            resident.pause = NO_PLACE_LOOKS
        } else if (!back.goesOn(body, here, LOOK_TICKS.toInt())) {
            resident.forgetWalk(pause())
            put(body, back.goal)
        }
    }

    private fun put(body: Body, place: Location) {
        val here = body.location ?: return
        if (body.putSafely(place)) body.hasFailedToWalk(here, place)
    }

    private fun pause() = Random.nextInt(PAUSE.first, PAUSE.last + 1)

    private fun BlockPosition.middle(world: World) = Location(world, x + 0.5, y.toDouble(), z + 0.5)

    /** Whatever goes wrong with one, the others and the server go on. */
    private fun guarded(resident: Resident, work: () -> Unit) {
        try {
            work()
        } catch (e: Exception) {
            failed(resident, e)
        } catch (e: LinkageError) {
            // Another version of Citizens than the one this was compiled against.
            failed(resident, e)
        }
    }

    private fun failed(resident: Resident, cause: Throwable) {
        resident.leftAlone = ERROR_LOOKS
        if (!told) plugin.logger.log(Level.WARNING, "A colonist cannot be shown. It is tried again; further errors are not logged", cause)
        told = true
        try {
            resident.person.vanish()
        } catch (e: Exception) {
            cause.addSuppressed(e)
        } catch (e: LinkageError) {
            cause.addSuppressed(e)
        }
    }

    private companion object {
        const val LOOK_TICKS = 20L

        /** Between two looks at who is hurt by the ground, and after how many of them it is put out of it. The game hurts every 10 ticks. */
        const val HURT_TICKS = 5L
        const val OUT_LOOKS = 4

        /** How far from the centre they walk, and how much higher or lower, in blocks. The claim reaches 80 at least. */
        const val RADIUS = 8
        const val UNEVEN = 4

        /** While no player is so near, along x and z, nobody walks and nobody appears. */
        const val SEEN_FROM = 64.0
        const val HALF_WIDTH = 0.3
        const val PLACE_TRIES = 24
        const val CHILD_SIZE = 0.6

        // From here on in looks, so in seconds.
        val PAUSE = 10..30

        /** The same at a [Haunt]: the walks there are shorter, and longer stays make up for that. */
        val STAY = 15..36
        const val WALK_LOOKS = 60
        const val NO_PLACE_LOOKS = 10
        const val ERROR_LOOKS = 60

        /** In the way of a building: then it is put outside, and then taken away. */
        const val AWAY_LOOKS = 5
        const val GONE_LOOKS = 8

        /** So many walks in a row may end elsewhere. */
        const val MISSES = 5

        /** In blocks: who gets so far from a place is not shut in there. */
        const val SHUT_IN = 4.0

        /** So many blocks before its goal a walk may end although nothing is in the way. */
        const val EARLY = 3.0
        const val FAR_TRIES = 4

        /** Whether who walks from here to [place] gets farther than [SHUT_IN], also when the walk ends a bit early. */
        fun Location.isFarFrom(place: BlockPosition) = hypot(x - place.x - 0.5, z - place.z - 0.5) > SHUT_IN + EARLY

        /** After so many walks that have ended elsewhere it stays in the open, until one has not. */
        const val ASTRAY = 2

        /** In looks: so long it is seen at work. */
        val ACTS = 3..8

        /** In blocks: so far from its [Spot] one step is enough. */
        val STEP = 0.4..1.9
    }
}
