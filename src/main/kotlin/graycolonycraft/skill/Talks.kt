package graycolonycraft.skill

import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Person
import graycolonycraft.building.hurts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import graycolonycraft.feature.Shared
import org.bukkit.Location
import org.bukkit.Tag
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import java.util.UUID
import java.util.logging.Level

/**
 * A right click on a colonist opens its page, and it stands still and looks at the player while that is open, for [LONGEST] ticks at most. It asks
 * every [LOOK_TICKS] whether a page of that colonist is still what the player sees: so it does not matter how that ended, by closing it, by leaving
 * the server, by a death or by another menu. Nobody is held who is in danger. Server thread only.
 */
internal class Talks(private val shared: Shared, private val pages: ShowsPeople) : Listener {
    private class Talk(val player: Player, val colony: Colony, val who: Colonist, val until: Int)

    /** [perch] is where it hangs on a ladder: there it would sink. */
    private class Held(val person: Person) {
        var perch: Location? = null
    }

    private val server = shared.plugin.server

    /** By the id of the player. */
    private val talks = LinkedHashMap<UUID, Talk>()

    /** By the id of the colonist. */
    private val held = HashMap<UUID, Held>()

    private var failed = false
    private val looks = server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
    }

    /** Before everybody else: whatever is in the hand, it is not used on a colonist. Only a building block is, see [graycolonycraft.placing.Placing]. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun on(event: PlayerInteractEntityEvent) {
        val who = shared.people.whoIs(event.rightClicked) ?: return
        val player = event.player
        if (listOf(player.inventory.itemInMainHand, player.inventory.itemInOffHand).any { BuildingItem.blueprintOf(it) != null }) return
        event.isCancelled = true
        // The game sends one event for each hand.
        if (event.hand != EquipmentSlot.HAND) return
        val colony = shared.colonies.all().find { it.id == who.colony } ?: return
        if (!shared.colonies.friends.may(player.uniqueId, Right.MANAGE, colony)) return player.refuse("${who.name} belongs to the colony \"${colony.name}\". Only its owner and officers can see more.")
        begin(player, colony, who)
    }

    /** Shows the page of [who] to [player], and holds [who] while it is open. */
    fun begin(player: Player, colony: Colony, who: Colonist) {
        pages.show(player, colony, who)
        talks[player.uniqueId] = Talk(player, colony, who, server.currentTick + LONGEST)
        look()
    }

    private fun look() {
        if (talks.isEmpty() && held.isEmpty()) return
        talks.values.removeIf { server.currentTick >= it.until || !goesOn(it) }
        val open = talks.values.groupBy { it.who.id }
        for (id in held.keys + open.keys) {
            try {
                look(id, open[id]?.first())
            } catch (e: Exception) {
                fails(id, e)
            } catch (e: LinkageError) {
                // Another version of Citizens than the one this was compiled against.
                fails(id, e)
            }
        }
    }

    private fun goesOn(talk: Talk): Boolean {
        val player = talk.player
        // Who has left and come back is another object.
        if (server.getPlayer(player.uniqueId) !== player || player.isDead) return false
        val top: Inventory? = player.openInventory.topInventory
        if ((top?.holder as? PageMenu)?.about != talk.who.id) return false
        val place = shared.people.personOf(talk.who)?.body?.location
        return place == null || place.world == player.world
    }

    /** [talk] is the first one with this colonist, if there is any. */
    private fun look(id: UUID, talk: Talk?) {
        val person = talk?.let { shared.people.personOf(it.who) }
        val here = person?.let { placeToStand(talk, it) }
        if (here == null) {
            held.remove(id)?.person?.goOn()
            return
        }
        val now = held[id]?.takeIf { it.person === person } ?: Held(person).also { held[id] = it }
        person.attend(talk.player.eyeLocation)
        if (!isOnLadder(here)) return
        val perch = now.perch?.takeIf { it.world == here.world && it.distance(here) < 1 } ?: here.clone().also { now.perch = it }
        if (perch.y - here.y > SINKS) person.body?.putAt(perch)
    }

    /** Where it is, if it can stand still there. Null: it is not in the world, falls, swims, was just hurt or is in danger. */
    private fun placeToStand(talk: Talk, person: Person): Location? {
        val body = person.body ?: return null
        val here = body.location ?: return null
        val isHurt = here.hurts() || body.being?.let { it.noDamageTicks > 0 || it.fireTicks > 0 } == true
        if (isHurt || !body.onGround && !isOnLadder(here)) return null
        if (shared.people.flees(talk.who) || shared.alarm.isOn(talk.colony) || shared.running.any { it.isAlert(talk.who) }) return null
        return here
    }

    private fun isOnLadder(here: Location) = Tag.CLIMBABLE.isTagged(here.block.type)

    /** It goes on at once: the page is not worth that somebody stands there for ever. */
    private fun fails(id: UUID, cause: Throwable) {
        talks.values.removeIf { it.who.id == id }
        if (!failed) shared.plugin.logger.log(Level.SEVERE, "A colonist cannot stand still for its page. Further errors are not logged", cause)
        failed = true
        try {
            held.remove(id)?.person?.goOn()
        } catch (e: Exception) {
            cause.addSuppressed(e)
        } catch (e: LinkageError) {
            cause.addSuppressed(e)
        }
    }

    /** For the end of the plugin: nobody goes anywhere any more. */
    fun close() {
        looks.cancel()
        HandlerList.unregisterAll(this)
        talks.clear()
        held.clear()
    }

    internal companion object {
        const val LOOK_TICKS = 2L

        /** A minute. */
        const val LONGEST = 1200

        /** In blocks. */
        private const val SINKS = 0.1
    }
}
