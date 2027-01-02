package graycolonycraft.feature

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.Job
import graycolonycraft.building.Store
import graycolonycraft.building.at
import graycolonycraft.building.jobsOf
import graycolonycraft.building.some
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.runnerOf
import org.bukkit.Location
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Item
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.ItemStack
import java.util.UUID
import java.util.logging.Level

/** Colonists pick up what belongs to nobody when they walk by, as a player does. */
internal object PickUpFeature : Feature {
    override fun start(shared: Shared): Running = PickUp(shared)
}

/**
 * What a colonist picks up is in [Hands] of its own, apart from those that it works with, so that it never comes in the way of the work: plain
 * items, and in the place of the tool one stack that has a name, an enchantment or wear. It goes into the store as soon as the colonist reaches
 * it, and who has nothing to do brings it there. An item is on the ground, here, or in a store, and changes over in one go. After a stop it is
 * there again, and after a crash as [Hands] says. Server thread only.
 */
internal class PickUp(private val shared: Shared) : Running, Activity, Listener {
    private class Pocket(val world: World, val hands: Hands, var worked: Int) {
        val isEmpty get() = hands.isEmpty && hands.tool == null

        /** On its way to [chest] with it, [inside] that building or, when that is null, beside it. */
        var way: Way? = null
        var inside: Building? = null
        var chest: BlockPosition? = null

        /** It has not got rid of it, and does not set off again before this tick. */
        var waitsUntil = 0
    }

    private val plugin = shared.plugin
    private val server = plugin.server

    /** By the id of the colonist. */
    private val pockets = HashMap<UUID, Pocket>()
    private val copies = ToolCopies(plugin)
    private var failed = false

    override val activities = listOf(this)
    override val what = "brings things from the ground to the store"
    override val priority = Activity.EAT / 2

    init {
        server.pluginManager.registerEvents(this, plugin)
        server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    private fun look() {
        val toSave = mutableSetOf<World>()
        val all = shared.colonies.all().filter { worldOf(it) != null }.flatMap { colony -> shared.colonies.jobsOf(colony).map { colony to it } }
        for ((colony, one) in all) if (one.first.id !in pockets) pockets[one.first.id] = read(worldOf(colony)!!, one.first, toSave)
        // Saved without it before any of it can get into a chest: after a crash it would be there twice.
        toSave.forEach { it.save() }
        for ((colony, one) in all) {
            try {
                look(one.first, one.second, colony, pockets.getValue(one.first.id))
            } catch (e: Exception) {
                fails(e)
            } catch (e: LinkageError) {
                // Another version of Citizens than the one this was compiled against.
                fails(e)
            }
        }
        keepTools()
    }

    override fun keepTools() = copies.keep(
        pockets.map { (who, pocket) -> ToolCopies.Copy(pocket.hands, pocket.world) { pocket.hands.keepTool(pocket.world, keyOf(who)) } },
    )

    private fun fails(cause: Throwable) {
        if (!failed) plugin.logger.log(Level.SEVERE, "A colonist cannot pick up what lies there. Further errors are not logged", cause)
        failed = true
    }

    private fun look(who: Colonist, job: Job, colony: Colony, pocket: Pocket) {
        val person = shared.people.personOf(who) ?: return
        if (person.atWork) pocket.worked = server.currentTick
        val body = person.body ?: return
        val here = body.location?.takeIf { it.world == pocket.world } ?: return
        if (shared.colonies.runnerOf(colony, server) == null) return
        // Also when it walks: a worker may stand at its chest for a shorter time than there is between two looks.
        if (!pocket.isEmpty && pocket.way == null) {
            placeFor(who, colony, pocket)?.takeIf { isAt(here, it.chest) }?.let { give(pocket, it) }
        }
        if (body.walking && job != Job.CHILD) pickUp(who, colony, body, here, pocket)
    }

    // ---- From the ground

    private fun pickUp(who: Colonist, colony: Colony, body: Body, here: Location, pocket: Pocket) {
        val world = pocket.world
        val items = world.getNearbyEntities(here.clone().add(0.0, HALF_HEIGHT, 0.0), REACH, REACH_UP, REACH) {
            it is Item && it.pickupDelay <= 0 && LooseThings.isNobodys(it) &&
                colony.claim.containsBlock(colony.centre.world, it.location.blockX, it.location.blockZ)
        }
        if (items.isEmpty() || !mayPickUp(who, colony, world)) return
        val store = storeOf(who, colony, world) ?: return
        for (item in items) {
            item as Item
            val stack = item.itemStack
            val isPlain = LooseThings.isPlain(stack)
            val fits = if (isPlain) store.hasRoom(stack.type) && hasRoom(pocket.hands, stack) else store.hasRoom() && pocket.hands.tool == null
            if (!fits) continue
            // The game shows it flying to a player, with its sound.
            body.being?.playPickupItemAnimation(item) ?: world.playSound(item.location, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1f)
            item.remove()
            if (isPlain) pocket.hands.add(stack.type, stack.amount, item.location.block.at(), inOneGo = true) else pocket.hands.tool = stack.clone()
        }
    }

    /** Not on duty, and not when something sends it inside, to bed or away from danger, also while it still ends a step of its work. */
    private fun mayPickUp(who: Colonist, colony: Colony, world: World) = !shared.people.onDuty(who) &&
        shared.running.flatMap { it.activities }.none { (it.isInside || it.priority > Activity.EAT) && it.wants(who, colony, world) }

    private fun hasRoom(hands: Hands, stack: ItemStack): Boolean {
        val after = hands.contents + (stack.type to hands.count(stack.type) + stack.amount)
        return after.entries.sumOf { (type, count) -> (count + type.maxStackSize - 1) / type.maxStackSize } <= SLOTS
    }

    // ---- Into the store

    /** That of the building where [who] works, else that of the colony. Null: none that can be used now. */
    private fun storeOf(who: Colonist, colony: Colony, world: World): Store? {
        val place = shared.colonies.lifeOf(who).workplace?.let { id -> shared.colonies.buildingsOf(colony).find { it.id == id && it.isInUse } }
        return (if (place != null) shared.stores.of(world, place) else shared.stores.ofColony(world, colony))?.takeIf { it.whyNot == null }
    }

    private fun hasRoom(store: Store, pocket: Pocket) =
        pocket.hands.contents.keys.any(store::hasRoom) || (pocket.hands.tool != null && store.hasRoom())

    /** The container that comes first of those with room for any of it. */
    private fun placeFor(who: Colonist, colony: Colony, pocket: Pocket): Store? =
        storeOf(who, colony, pocket.world)?.into?.find { hasRoom(it, pocket) }

    /** Whether somebody whose feet are at [here] reaches [chest]. */
    private fun isAt(here: Location, chest: BlockPosition) =
        here.clone().add(0.0, EYES, 0.0).distance(middle(here.world, chest).add(0.0, 0.5, 0.0)) <= ARM

    /** What does not fit stays with it. False: nothing has fitted. */
    private fun give(pocket: Pocket, place: Store): Boolean {
        val hands = pocket.hands
        fun left() = hands.contents.values.sum() + if (hands.tool == null) 0 else 1
        val before = left()
        hands.contents.keys.toList().forEach { hands.putInto(place, it) }
        hands.tool?.let { if (place.putTool(it)) hands.tool = null }
        return left() < before
    }

    /** Who works has other things to do, and comes to its store anyway. */
    override fun wants(who: Colonist, colony: Colony, world: World): Boolean {
        val pocket = pockets[who.id]?.takeIf { !it.isEmpty && it.world == world } ?: return false
        val now = server.currentTick
        if (now < pocket.waitsUntil || (pocket.way == null && now - pocket.worked < IDLE_TICKS)) return false
        if (shared.colonies.runnerOf(colony, server) == null || shared.people.personOf(who)?.body?.location?.world != world) return false
        return placeFor(who, colony, pocket) != null
    }

    override fun look(who: Colonist, body: Body?, world: World): Boolean {
        val pocket = pockets[who.id] ?: return false
        val here = body?.location ?: return false
        val place = shared.colonies.all().find { it.id == who.colony }?.let { placeFor(who, it, pocket) } ?: return false
        val chest = place.chest
        if (pocket.way == null || pocket.chest != chest) {
            pocket.way = wayTo(pocket, place, here, body)
            pocket.chest = chest
        }
        // Without a place to stand it does it from where it is, as every worker.
        val arrival = pocket.way?.look(body, ACTIVITY_TICKS) ?: Arrival.THERE
        if (arrival == Arrival.ON_THE_WAY) return true
        pocket.way = null
        if (arrival == Arrival.STUCK) pocket.inside?.let {
            // At the next look it sets off to a place outside.
            shared.entrances.hasFailed(it)
            return true
        }
        if (arrival == Arrival.THERE) body.workAt(middle(world, chest).add(0.0, 0.5, 0.0))
        if (arrival == Arrival.STUCK || !give(pocket, place)) pocket.waitsUntil = server.currentTick + PATIENCE
        return true
    }

    override fun end(who: Colonist, body: Body?) {
        pockets[who.id]?.way = null
    }

    private fun wayTo(pocket: Pocket, place: Store, here: Location, body: Body): Way? {
        val from = BlockPosition(place.chest.world, here.blockX, here.blockY, here.blockZ)
        val stand = shared.entrances.standFor(here.world, place.chest, place.building, from, body)
        pocket.inside = place.building.takeIf { stand?.isInside == true }
        return stand?.let { Way(middle(here.world, it.place), mayBePut = !it.isInside) }
    }

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    override fun about(colonist: Colonist): List<String> {
        val hands = pockets[colonist.id]?.takeUnless { it.isEmpty }?.hands ?: return emptyList()
        return listOf("Has picked up: ${some(hands.contents.values.sum() + (hands.tool?.amount ?: 0), "item")}")
    }

    /** Its special stack is no tool to work with. */
    override fun carriedBy(who: Colonist): Carried? {
        val hands = pockets[who.id]?.hands ?: return null
        val special = hands.tool ?: return Carried(hands)
        return Carried(hands.contents + (special.type to hands.count(special.type) + special.amount))
    }

    // ---- Over a stop, and at a death

    private fun worldOf(colony: Colony) = server.worlds.find { it.key.toString() == colony.centre.world }

    /** The world has it: never change it. The colonist's own id is for what [LeftBehind] has of a dead one. */
    private fun keyOf(who: UUID) = UUID.nameUUIDFromBytes("picked up $who".toByteArray())

    private fun read(world: World, who: Colonist, toSave: MutableSet<World>): Pocket {
        val hands = try {
            Hands.takeFrom(world, keyOf(who.id), keepsTool = true)?.also { toSave += world }
        } catch (e: RuntimeException) {
            toSave += world
            plugin.logger.log(Level.WARNING, "What the colonist ${who.name} had picked up cannot be read, and is lost", e)
            null
        }
        val all = (hands ?: Hands()).apply { brought = { type, count -> shared.stores.brought(who.colony, type, count) } }
        all.isCarriedFor(world, keyOf(who.id))
        return Pocket(world, all, server.currentTick)
    }

    /** What is not plain drops here: the hands of a dead one have room for one tool, and that is the one it worked with. */
    override fun lost(who: Colonist): Hands? {
        val colony = shared.colonies.all().find { it.id == who.colony } ?: return null
        // It may die before the first look after a start: saved without it, as there.
        val toSave = mutableSetOf<World>()
        val pocket = pockets.remove(who.id) ?: read(worldOf(colony) ?: return null, who, toSave)
        toSave.forEach { it.save() }
        Hands.removeFrom(pocket.world, keyOf(who.id))
        pocket.hands.tool?.let { special ->
            pocket.hands.tool = null
            val place = shared.people.personOf(who)?.body?.location ?: middle(pocket.world, colony.centre)
            // Out of the data and on the ground in one saving.
            if (LeftBehind.dropOrLeave(plugin, place, keyOf(who.id), Hands().apply { tool = special })) pocket.world.save()
        }
        return pocket.hands
    }

    /** The event comes before the world is saved. When the world is back, [look] reads it there. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: WorldUnloadEvent) = layDown { it.world == event.world }

    override fun close() = layDown { true }

    private fun layDown(some: (Pocket) -> Boolean) {
        val ending = pockets.filterValues(some)
        pockets -= ending.keys
        for ((who, pocket) in ending) pocket.hands.saveTo(pocket.world, keyOf(who))
    }

    private companion object {
        // In ticks.
        const val LOOK_TICKS = 4L
        const val ACTIVITY_TICKS = 20

        /** As long as a worker stays where it is between two steps, see [graycolonycraft.building.Person]. */
        const val IDLE_TICKS = 200
        const val PATIENCE = 20 * 300

        /** As many slots as one row of a player. */
        const val SLOTS = 9

        // In blocks. A player picks up what is a block beside its body, and half a block above or below.
        const val HALF_HEIGHT = 0.9
        const val REACH = 1.3
        const val REACH_UP = 1.4

        /** How far a player reaches, from the eyes. */
        const val EYES = 1.62
        const val ARM = 4.5
    }
}
