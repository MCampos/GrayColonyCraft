package graycolonycraft.growth

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Person
import graycolonycraft.building.canStandAt
import graycolonycraft.building.harmBeside
import graycolonycraft.building.isBeside
import graycolonycraft.building.placesAround
import graycolonycraft.building.putSafely
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import graycolonycraft.feature.Shared
import graycolonycraft.food.worldOf
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.util.Vector
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.max

/** The finished Town Hall of [colony], also while it is upgraded or mended. */
internal fun Shared.townHallOf(colony: Colony): Building? =
    colonies.buildingsOf(colony).find { it.type == Blueprints.TOWN_HALL.name && it.isInUse }

/** Where the lectern of this Town Hall is. */
internal fun Building.lectern(): BlockPosition? = design?.core?.let { site.at(it.cell) }

/**
 * The travellers as they are seen: while one [waits] for a colony, somebody stands near the lectern of its Town Hall, and a right click of the
 * owner is an [answer]. Nobody here is a colonist, and nothing is stored. It looks every [LOOK_TICKS] whether each body is still wanted and where
 * it should be. It never loads a chunk: with its chunk the body goes, and with it comes another one. Server thread only.
 */
internal class Visitors(
    private val shared: Shared,
    private val waits: (Colony) -> Boolean,
    private val answer: (Player, Colony) -> Unit,
) : Listener {
    private inner class Visitor {
        /** The same for the whole visit, so that a new body looks like the last one. */
        private val id = UUID.randomUUID()
        val person = Person { place -> shared.people.guest(id, NAME, place) }
        var spot: BlockPosition? = null

        /** For how many looks the body has not been in the world, how many were lost that way in a row, and for how many looks nothing is tried after an error. */
        var missing = 0
        var lost = 0
        var leftAlone = 0
    }

    /** By the id of the colony. */
    private val visitors = HashMap<UUID, Visitor>()

    /** Bodies that could not be removed. It is tried again, and until then no other one comes for that colony. */
    private val leftOver = mutableListOf<Pair<UUID, Body>>()
    private var told = false

    private val looks = shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)

    init {
        shared.plugin.server.pluginManager.registerEvents(this, shared.plugin)
    }

    private fun look() {
        removeLeftOver()
        val colonies = shared.colonies.all()
        (visitors.keys - colonies.map { it.id }.toSet()).forEach(::leave)
        colonies.forEach(::look)
    }

    /** Whether somebody stands there now, or will as soon as somebody is near enough to see it. */
    fun look(colony: Colony): Boolean {
        if (!waits(colony)) {
            leave(colony.id)
            return false
        }
        val visitor = visitors.getOrPut(colony.id) { Visitor() }
        if (visitor.leftAlone > 0) {
            visitor.leftAlone--
            return false
        }
        return try {
            stand(colony, visitor)
        } catch (e: Exception) {
            failed(colony, visitor, e)
        } catch (e: LinkageError) {
            // Another version of Citizens than the one this was compiled against.
            failed(colony, visitor, e)
        }
    }

    private fun stand(colony: Colony, visitor: Visitor): Boolean {
        val hall = shared.townHallOf(colony)
        val lectern = hall?.lectern()
        val world = shared.worldOf(colony)
        if (hall == null || lectern == null || world == null) {
            vanish(colony.id, visitor)
            return false
        }
        if (!world.isLoaded(lectern)) {
            vanish(colony.id, visitor)
            return true
        }
        val buildings = shared.colonies.buildingsOf(colony)
        val spot = visitor.spot?.takeIf { world.isGood(it, buildings) } ?: world.spotAt(hall, lectern, buildings)
        val isNew = spot != visitor.spot
        visitor.spot = spot
        if (spot == null) {
            vanish(colony.id, visitor)
            return false
        }
        val place = Location(world, spot.x + 0.5, spot.y.toDouble(), spot.z + 0.5)
        // With the back to the wall.
        place.direction = Vector(-hall.look.dx, 0, -hall.look.dz)
        val body = visitor.person.body ?: return leftOver.none { it.first == colony.id } && visitor.person.appear(place)
        val here = body.location
        when {
            // Something has killed or removed it. A new one needs some ticks until it is there.
            here == null -> if (++visitor.missing >= MISSING_LOOKS shl visitor.lost.coerceAtMost(4)) {
                visitor.lost++
                vanish(colony.id, visitor)
            }
            here.world != world -> vanish(colony.id, visitor)
            else -> {
                visitor.missing = 0
                visitor.lost = 0
                // A new place can be right beside the old one.
                if (isNew || max(abs(here.x - place.x), abs(here.z - place.z)) > AWAY || abs(here.y - place.y) > AWAY) body.putSafely(place)
            }
        }
        return true
    }

    private fun World.isLoaded(place: BlockPosition) = isChunkLoaded(place.x shr 4, place.z shr 4)

    /** Whether somebody can stand at [place], where nothing hurts and no building is or will be. */
    private fun World.isGood(place: BlockPosition, buildings: List<Building>) = isLoaded(place) && canStandAt(place) && harmBeside(place) == null &&
        buildings.all { building -> building.design?.let { building.site.isBeside(it, place.x + 0.5, place.z + 0.5, HALF_WIDTH) } != false }

    /** The best place near [lectern], but not where somebody stands who reads it. Null: there is none. */
    private fun World.spotAt(hall: Building, lectern: BlockPosition, buildings: List<Building>): BlockPosition? {
        val design = hall.design ?: return null
        val look = hall.look
        val middle = hall.site.middle(design)
        fun away(place: BlockPosition, from: BlockPosition) = (place.x - from.x) * (place.x - from.x) + (place.z - from.z) * (place.z - from.z)
        fun inFront(place: BlockPosition) = (lectern.x - place.x) * look.dx + (lectern.z - place.z) * look.dz
        fun aside(place: BlockPosition) = abs((place.x - lectern.x) * look.dz) + abs((place.z - lectern.z) * look.dx)
        return hall.site.placesAround(design)
            .filter { away(it, lectern) in NEAREST..FARTHEST && (inFront(it) <= 0 || aside(it) > 0) }
            // Of equally near ones the one beside it, and then the one that is not at the door.
            .sortedWith(compareBy({ away(it, lectern) + FLOOR * (it.y - lectern.y) * (it.y - lectern.y) }, ::inFront, { -away(it, middle) }))
            // Not down in a cellar, where nobody would find it.
            .find { isGood(it, buildings) && (it.y >= lectern.y || getHighestBlockYAt(it.x, it.z, HeightMap.MOTION_BLOCKING_NO_LEAVES) < it.y) }
    }

    /** The visit of whoever waits for this [colony] is over. */
    fun leave(colony: UUID) {
        visitors.remove(colony)?.let { vanish(colony, it) }
    }

    private fun vanish(colony: UUID, visitor: Visitor) {
        visitor.missing = 0
        val body = visitor.person.body ?: return
        try {
            visitor.person.vanish()
        } catch (e: Exception) {
            keep(colony, body, e)
        } catch (e: LinkageError) {
            keep(colony, body, e)
        }
    }

    private fun keep(colony: UUID, body: Body, cause: Throwable) {
        leftOver += colony to body
        tell(cause)
    }

    private fun removeLeftOver() {
        leftOver.removeAll { (_, body) ->
            try {
                body.remove()
                true
            } catch (_: Exception) {
                false
            } catch (_: LinkageError) {
                false
            }
        }
    }

    private fun failed(colony: Colony, visitor: Visitor, cause: Throwable): Boolean {
        tell(cause)
        visitor.leftAlone = ERROR_LOOKS
        vanish(colony.id, visitor)
        return false
    }

    private fun tell(cause: Throwable) {
        if (!told) shared.plugin.logger.log(Level.WARNING, "A traveler cannot be shown or removed. It is tried again; further errors are not logged", cause)
        told = true
    }

    /** Before everybody else: whatever is in the hand, it is not used on the traveller. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun on(event: PlayerInteractEntityEvent) {
        val id = visitors.entries.find { it.value.person.body?.isSeenAs(event.rightClicked) == true }?.key ?: return
        event.isCancelled = true
        // The game sends one for each hand.
        if (event.hand != EquipmentSlot.HAND) return
        val colony = shared.colonies.all().find { it.id == id } ?: return
        val player = event.player
        if (shared.colonies.friends.may(player.uniqueId, Right.MANAGE, colony)) answer(player, colony)
        else player.refuse("The traveler is waiting for an answer from the owner of ${colony.name}.")
    }

    /** Nobody is left in any world. For the end of the plugin. */
    fun close() {
        looks.cancel()
        HandlerList.unregisterAll(this)
        visitors.keys.toList().forEach(::leave)
        removeLeftOver()
    }

    private companion object {
        const val NAME = "Traveler"
        const val LOOK_TICKS = 20L
        const val HALF_WIDTH = 0.3

        /** How far from the lectern, squared, and how much a block up or down counts. */
        const val NEAREST = 4
        const val FARTHEST = 36
        const val FLOOR = 8

        /** From here on it was moved, in blocks. */
        const val AWAY = 1.0

        // In looks, so in seconds.
        const val MISSING_LOOKS = 3
        const val ERROR_LOOKS = 60
    }
}
