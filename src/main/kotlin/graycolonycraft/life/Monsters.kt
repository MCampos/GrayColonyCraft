package graycolonycraft.life

import graycolonycraft.building.canStandAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.runnerOf
import graycolonycraft.feature.Day
import graycolonycraft.feature.Shared
import graycolonycraft.home.House
import graycolonycraft.home.homeDesignOf
import graycolonycraft.mine.MineFeature
import graycolonycraft.mine.Shaft
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Somewhere on the other side of [danger], where [mayBe] says yes to its x and z. Null when a few tries find nothing. */
internal fun awayFrom(danger: Location, here: Location, mayBe: (Int, Int) -> Boolean = { _, _ -> true }): Location? {
    val world = here.world
    val away = here.toVector().subtract(danger.toVector()).setY(0)
    repeat(RUN_TRIES) {
        // Who stands in it runs anywhere.
        val angle = if (away.length() < 0.5) Random.nextDouble(2 * Math.PI) else atan2(away.z, away.x) + Random.nextDouble(-1.0, 1.0)
        val distance = Random.nextDouble(RUN_BLOCKS / 2, RUN_BLOCKS)
        val x = (here.x + cos(angle) * distance).roundToInt()
        val z = (here.z + sin(angle) * distance).roundToInt()
        if (!world.isChunkLoaded(x shr 4, z shr 4) || !mayBe(x, z)) return@repeat
        listOf(0, 1, -1, 2, -2, 3).map { BlockPosition(world.key.toString(), x, here.blockY + it, z) }.find(world::canStandAt)
            ?.let { return Location(world, x + 0.5, it.y.toDouble(), z + 0.5) }
    }
    return null
}

private const val RUN_BLOCKS = 10.0
private const val RUN_TRIES = 16

/**
 * Which colonist has a foe near that could come to it. It looks twice a second. [doorOf] says before which door the shelter of a colonist begins;
 * null: it has none now. Server thread only.
 */
internal class Monsters(private val shared: Shared, private val doorOf: (Colonist, World) -> Location?) {
    /** The foe was at [place] at the last look that found it, in the tick [seen]. */
    class Threat(val place: Location, val seen: Int)

    /** How many looks a foe was near somebody and has not moved from [place]. */
    private class Stay(val place: Location) {
        var looks = 0
        var last = 0

        /** By the door, or by the id of the being that has none. */
        val ways = HashMap<Any, Answer>()
    }

    /** Whether there [isWay] to the place [to]. */
    private class Answer(val to: Location, val isWay: Boolean)

    private val server = shared.plugin.server

    /** By the id of the colonist, and of the foe. */
    private val threats = HashMap<UUID, Threat>()
    private val stays = HashMap<UUID, Stay>()
    private var failed = false

    init {
        server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    /** Null: there was none for [CALM_TICKS]. */
    fun near(who: Colonist): Threat? = threats[who.id]?.takeIf { server.currentTick - it.seen < CALM_TICKS }

    private fun look() {
        threats.values.removeIf { server.currentTick - it.seen >= CALM_TICKS }
        stays.keys.removeIf { server.getEntity(it) == null }
        for (colony in shared.colonies.all()) {
            if (shared.colonies.runnerOf(colony, server) == null) continue
            for (who in shared.colonies.colonistsOf(colony)) {
                try {
                    look(who, colony)
                } catch (e: Exception) {
                    fails(e)
                } catch (e: LinkageError) {
                    // Another version of Citizens than the one this was compiled against.
                    fails(e)
                }
            }
        }
    }

    private fun fails(cause: Throwable) {
        if (!failed) shared.plugin.logger.log(Level.SEVERE, "The monsters near a colonist cannot be looked for. Further errors are not logged", cause)
        failed = true
    }

    private fun look(who: Colonist, colony: Colony) {
        val being = shared.people.personOf(who)?.body?.being ?: return
        if (shared.people.onDuty(who)) return
        val here = being.location
        val door = doorOf(who, here.world) ?: bedroomOf(who, colony, here)?.takeIf { it.isLoaded(here.world) }?.beforeDoor(here.world)
        val foe = here.world.getNearbyEntities(here, NEAR, NEAR, NEAR) { it is Mob && isFoe(it) && it.location.distance(here) <= NEAR }
            .sortedBy { it.location.distanceSquared(here) }.find { couldCome(it as Mob, being, door, door != null && isAtDoor(it, door, colony)) } ?: return
        if (!isAtTheWayOut(who, colony, here, foe.location)) threats[who.id] = Threat(foe.location, server.currentTick)
    }

    /**
     * It sees [being] or goes for it, or [isAtDoor] of its shelter. Not in a boat. When it has long stood still although somebody was near, it counts only if there is a way
     * to the [door] or the colonist: it may wait there, or be in a cage. The way is looked for once for each door or colonist without one, and again after it or he has moved.
     */
    private fun couldCome(foe: Mob, being: LivingEntity, door: Location?, isAtDoor: Boolean): Boolean {
        if (foe.vehicle.let { it != null && it !is LivingEntity }) return false
        if (!isAtDoor && foe.target != being && !foe.hasLineOfSight(being)) return false
        val here = foe.location
        val stay = stays[foe.uniqueId]?.takeIf { it.place.world == here.world && it.place.distance(here) < MOVED } ?: Stay(here).also { stays[foe.uniqueId] = it }
        if (stay.last != server.currentTick) stay.looks++
        stay.last = server.currentTick
        if (stay.looks <= STUCK_LOOKS) return true
        val to = door ?: being.location
        val key = door ?: being.uniqueId
        val known = stay.ways[key]?.takeIf { it.to.distance(to) < MOVED }
            ?: Answer(to, here.distance(to) < THERE || foe.pathfinder.findPath(to)?.canReachFinalPoint() == true).also { stay.ways[key] = it }
        return known.isWay
    }

    /** Nobody comes out to a [foe] that waits near the [door], or is after somebody else of the [colony], also when it does not see him. */
    private fun isAtDoor(foe: Mob, door: Location, colony: Colony): Boolean {
        val at = foe.location
        if (at.distance(door) < AT_DOOR && abs(at.y - door.y) < FLOOR) return true
        val target = foe.target ?: return false
        return shared.colonies.colonistsOf(colony).any { shared.people.personOf(it)?.body?.being == target }
    }

    /** Whether [who] sleeps behind the shut door of its home, and it is still night: then no monster wakes it. At dawn it stays inside from one. */
    fun sleepsOn(who: Colonist, colony: Colony, world: World): Boolean =
        Day.isNight(world) && shared.people.personOf(who)?.body?.location?.let { bedroomOf(who, colony, it) } != null

    private fun bedroomOf(who: Colonist, colony: Colony, here: Location): House? {
        if (shared.people.personOf(who)?.calledAway != "sleeps") return null
        val home = shared.colonies.lifeOf(who).home
        return shared.colonies.buildingsOf(colony).find { it.id == home }?.let { house -> homeDesignOf(house)?.let { House(house, it) } }?.takeIf { it.isBehindDoor(here) }
    }

    /** A miner in his mine stays there when the [foe] is nearer to its rim than he is, and is not in the mine itself. */
    private fun isAtTheWayOut(who: Colonist, colony: Colony, here: Location, foe: Location): Boolean {
        val workplace = shared.colonies.lifeOf(who).workplace
        val mine = shared.colonies.buildingsOf(colony).find { it.id == workplace && it.type == MineFeature.TYPE } ?: return false
        val shaft = Shaft(here.world, mine.site)
        return shaft.holds(here) && !shaft.holds(foe) && shaft.onRim().let { it.distance(foe) < it.distance(here) }
    }

    private companion object {
        // In ticks.
        const val LOOK_TICKS = 10L
        const val CALM_TICKS = 200

        /** Half a minute. */
        const val STUCK_LOOKS = 60

        // In blocks.
        const val NEAR = 12.0
        const val MOVED = 3.0
        const val THERE = 1.5
        const val AT_DOOR = 6.0

        /** What is deeper or higher is in a cave or on a roof. */
        const val FLOOR = 3.0
    }
}
