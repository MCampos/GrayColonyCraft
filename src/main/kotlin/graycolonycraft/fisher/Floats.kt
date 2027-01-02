package graycolonycraft.fisher

import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.entity.FishHook
import org.bukkit.entity.LivingEntity
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.util.Vector
import java.util.UUID

/** Throws a float of somebody, so that it comes down at a place. Null: there can be none now. */
internal typealias Throw = (LivingEntity, Location) -> FishHook?

/**
 * The floats of the fishers of all huts, one for each, only to be seen: the client draws the line from the rod to it. It never catches anything and hooks
 * nobody. A float is there only as long as its fisher [holds] it: whatever ends the work of that one, its float is gone at the next [look]. The game
 * never saves a float, so a crash leaves none behind either. Server thread only.
 */
internal class Floats(private val server: Server, private val throws: Throw = ::ofTheGame) : Listener {
    private class Line(val float: FishHook?, val owner: Int, val since: Int) {
        var heldAt = since
    }

    /** By the hut. One that has missed the water stays in here without being seen, so that nobody casts again and again. */
    private val lines = HashMap<UUID, Line>()

    /** Whether a player is near enough to [place] to see it. */
    fun isWatched(place: Location): Boolean =
        place.world.players.any { !it.hasMetadata("NPC") && it.location.distanceSquared(place) <= SEEN_FROM * SEEN_FROM }

    /** Casts for the fisher of [hut], in the place of the line before. False: no float flies. */
    fun cast(hut: UUID, owner: LivingEntity, to: Location): Boolean {
        pullIn(hut)
        val float = throws(owner, to)?.takeIf { it.isValid }
        lines[hut] = Line(float, owner.entityId, server.currentTick)
        return float != null
    }

    /** To be asked at each look of the fisher of [hut], who is [owner] now. False: it has no line out. */
    fun holds(hut: UUID, owner: LivingEntity): Boolean {
        val line = lines[hut]?.takeIf { it.owner == owner.entityId } ?: return false
        line.heldAt = server.currentTick
        // On the bank, on a lily pad or in a boat.
        if (line.float != null && line.heldAt - line.since > FLIGHT && line.float.state != FishHook.HookState.BOBBING) line.float.remove()
        return true
    }

    /** Something bites. False: nobody sees that. */
    fun dips(hut: UUID): Boolean {
        val float = lines[hut]?.float?.takeIf { it.isValid } ?: return false
        float.velocity = Vector(0.0, -DIP, 0.0)
        return true
    }

    fun pullIn(hut: UUID) {
        lines.remove(hut)?.float?.remove()
    }

    /** To be called every tick or two. */
    fun look() {
        if (lines.isEmpty()) return
        val now = server.currentTick
        lines.filterValues { now - it.heldAt > HELD }.keys.forEach(::pullIn)
    }

    fun close() = lines.keys.toList().forEach(::pullIn)

    /** It flies through whoever is in its way: a swimmer, an animal, an item. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: ProjectileHitEvent) {
        val float = event.entity as? FishHook ?: return
        if (event.hitEntity != null && lines.values.any { it.float?.uniqueId == float.uniqueId }) event.isCancelled = true
    }

    companion object {
        /** In blocks. */
        const val SEEN_FROM = 48.0

        /** So many ticks a fisher may be silent: a look of it comes every second one. */
        private const val HELD = 2

        /** In this many ticks it comes down, and after so many it has to be in the water. */
        private const val FALL = 14
        private const val FLIGHT = 40

        /** In blocks a tick, downwards. */
        private const val DIP = 0.25

        private fun ofTheGame(owner: LivingEntity, to: Location): FishHook? = owner.launchProjectile(FishHook::class.java, null) {
            // Otherwise something would bite, and the game would tell all plugins that a player has a fish at his hook.
            it.waitTime = Int.MAX_VALUE
            it.isPersistent = false
            it.velocity = arc(it.location.toVector(), to.toVector())
        }

        /** How fast a float has to leave [from] to be at [to] after [FALL] ticks. In each the game adds 0.03 downwards, and leaves 0.92 of it afterwards. */
        fun arc(from: Vector, to: Vector): Vector {
            var far = 0.0
            var deep = 0.0
            var left = 1.0
            var fall = 0.0
            repeat(FALL) {
                far += left
                left *= 0.92
                fall += 0.03
                deep += fall
                fall *= 0.92
            }
            return to.clone().subtract(from).add(Vector(0.0, deep, 0.0)).multiply(1 / far)
        }
    }
}
