package graycolonycraft.guard

import graycolonycraft.colony.Colony
import graycolonycraft.feature.Shared
import graycolonycraft.home.House
import graycolonycraft.home.homeDesignOf
import graycolonycraft.life.isFoe
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import java.util.UUID

/**
 * Which foe one guard goes for. It must be within the [Area] that he looks after and in the claim, under the sky and not in a cave, and it must be able to
 * come to him or be there already; so nobody jumps into a pit after it. What he does not see counts only at the door of a building. Server thread only.
 */
internal class Lookout(private val shared: Shared) {
    private class GivenUp(val place: Location, val tick: Int)
    private class HasWay(val yes: Boolean, val tick: Int)

    /** Within [range] blocks of [centre]. With [alsoBelow] foes in a cave count too, for who is in one himself. */
    class Area(val centre: Location, val range: Double, val alsoBelow: Boolean = false)

    /** At the last look. Null: there is none. */
    var foe: Mob? = null
        private set

    /** Its health when it was last hurt, or first seen, and when that was. */
    private var health = 0.0
    private var since = 0
    private val givenUp = HashMap<UUID, GivenUp>()
    private val ways = HashMap<UUID, HasWay>()
    private val now get() = shared.plugin.server.currentTick

    /** Once a second. [being] is the guard; [shoots]: it has a bow and arrows. */
    fun look(area: Area, colony: Colony, being: LivingEntity, shoots: Boolean) {
        val world = being.world
        givenUp.keys.removeIf { world.getEntity(it) == null }
        ways.values.removeIf { now - it.tick >= WAY_TICKS }
        foe?.let { if (it.health < health) since = now; health = it.health }
        foe?.takeIf { now - since >= PATIENCE }?.let {
            givenUp[it.uniqueId] = GivenUp(it.location, now)
            foe = null
        }
        val here = being.location
        val doors = doorsOf(colony, here)
        fun isAtDoor(mob: Mob) = doors.any { it.distance(mob.location) <= AT_DOOR }
        val next = world.getNearbyEntities(area.centre, area.range, HEIGHT, area.range) { it is Mob && isFoe(it) && mayBe(it, colony, area, here) }
            .map { it as Mob }.sortedWith(compareBy({ !isAtDoor(it) }, { it != foe }, { it.location.distanceSquared(here) }))
            .find { counts(it, being, shoots, isAtDoor(it)) }
        if (next != null && next != foe) {
            health = next.health
            since = now
        }
        foe = next
    }

    /** [who] has hurt the guard: it counts, also when it was given up. */
    fun isHitBy(who: Entity) {
        givenUp.remove(who.uniqueId)
    }

    fun forget() {
        foe = null
    }

    private fun mayBe(mob: Mob, colony: Colony, area: Area, being: Location): Boolean {
        val at = mob.location
        if (at.toVector().setY(0).distance(area.centre.toVector().setY(0)) > area.range) return false
        return isInClaim(mob, colony) && !isBeyondGap(mob, colony, being) && (area.alsoBelow || at.block.lightFromSky > 0)
    }

    /** Land can have gaps, and nobody goes after a foe through one. Who only cuts a corner does. */
    private fun isBeyondGap(mob: Mob, colony: Colony, from: Location) = mob.location.let { colony.claim.outsideBetween(from.blockX, from.blockZ, it.blockX, it.blockZ) > CORNER }

    fun isInClaim(mob: Mob, colony: Colony): Boolean = mob.location.let { colony.claim.containsBlock(it.world.key.toString(), it.blockX, it.blockZ) }

    private fun counts(mob: Mob, being: LivingEntity, shoots: Boolean, isAtDoor: Boolean): Boolean {
        // Also one that is near: it may be behind a fence.
        val last = givenUp[mob.uniqueId]
        if (last != null && (now - last.tick < FORGIVE || last.place.world == mob.world && last.place.distance(mob.location) < MOVED)) return false
        val sees = being.hasLineOfSight(mob)
        val away = being.location.distance(mob.location)
        if (sees && away <= NEAR) return true
        if (!sees && !isAtDoor) return false
        return (sees && shoots && away <= SHOT) || ways.getOrPut(mob.uniqueId) { HasWay(canCome(mob, being.location, away), now) }.yes
    }

    /** The game looks for a way only as far as the mob follows somebody. Of one that is farther off, a good part of the way is enough. */
    private fun canCome(mob: Mob, to: Location, away: Double): Boolean {
        val way = mob.pathfinder.findPath(to) ?: return false
        if (way.canReachFinalPoint()) return true
        return away > FAR && way.finalPoint?.let { it.distance(to) < away - PART } == true
    }

    /** Those of the buildings that are loaded. */
    private fun doorsOf(colony: Colony, here: Location): List<Location> = shared.colonies.buildingsOf(colony)
        .filter { it.corner.world == here.world.key.toString() }.mapNotNull { building -> homeDesignOf(building)?.let { House(building, it) } }
        .filter { it.hasDoor && it.isLoaded(here.world) }.mapNotNull { it.beforeDoor(here.world) }

    private companion object {
        // In ticks. So long it goes after one that it does not hurt, and so long it leaves that one alone at least.
        const val PATIENCE = 600
        const val FORGIVE = 1200
        const val WAY_TICKS = 60

        // In blocks.
        const val HEIGHT = 40.0
        const val AT_DOOR = 3.0
        const val NEAR = 3.0
        const val SHOT = 16.0
        const val FAR = 14.0
        const val PART = 6.0
        const val CORNER = 8
        const val MOVED = 8.0
    }
}
