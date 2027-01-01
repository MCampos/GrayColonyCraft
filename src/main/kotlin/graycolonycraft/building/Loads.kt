package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.ToolCopies
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.time.Instant
import java.util.UUID
import java.util.logging.Level

/** As many slots as a player's inventory has. */
private const val SLOTS = 36

private fun slots(load: Map<Material, Int>) = load.entries.sumOf { (type, count) -> (count + type.maxStackSize - 1) / type.maxStackSize }

/** Whether one more [type] fits, as into a player's inventory. */
internal fun Hands.hasRoom(type: Material) = roomFor(type) > 0

/** How many more of [type] fit. */
private fun Hands.roomFor(type: Material) = (SLOTS - slots(contents - type)) * type.maxStackSize - count(type)

/** What is in the hands beyond the [wanted]. */
internal fun Hands.beyond(wanted: List<String>): List<Material> {
    val needed = wanted.groupingBy { plain(it).type }.eachCount()
    return contents.filter { (type, count) -> count > (needed[type] ?: 0) }.keys.toList()
}

/**
 * Where a builder goes who has to have one of [item], the first of the [wanted]: to a chest of [store] with room for what is not wanted, when [first]
 * or when he has no hand free for [item]; else to one that has [item]. Null: he has it already, or nobody does.
 */
internal fun Hands.placeFor(store: Store, item: String, wanted: List<String>, first: Boolean): Store? {
    val type = plain(item).type
    val isFull = !hasRoom(type)
    if (first || isFull) beyond(wanted).let { over -> store.into.find { over.any(it::hasRoom) } }?.let { return it }
    if (count(type) > 0) return null
    // All of it is for later. Some goes back, see [exchange].
    if (isFull) store.into.find { it.hasRoom() }?.let { return it }
    return store.placeWith(item)
}

/**
 * At the one container that [store] is: what is not [wanted] goes in, if somebody may put something there, then as much of it comes along as is there
 * and [SLOTS] hold, the first first. For the very first a slot stays free when it is not there. All of it in one go.
 */
internal fun Hands.exchange(store: Store, wanted: List<String>) {
    val plan = LinkedHashMap<Material, Int>()
    val there = HashMap<String, Int>()
    val most = if (wanted.firstOrNull()?.let { count(plain(it).type) + store.count(it) == 0 } == true) SLOTS - 1 else SLOTS
    for (item in wanted) {
        val type = plain(item).type
        val next = (plan[type] ?: 0) + 1
        if (next > count(type) + there.getOrPut(item) { store.count(item) }) continue
        if (slots(plan + (type to next)) > most) break
        plan[type] = next
    }
    contents.keys.toList().forEach { putInto(store, it, count(it) - (plan[it] ?: 0)) }
    for ((type, count) in plan) {
        // What did not go back takes its room.
        val more = minOf(count - count(type), roomFor(type), store.count(type.key.key))
        if (more > 0) takeOutOf(store, type.key.key, more)
    }
}

/**
 * What the builders of all colonies carry. An item is in a chest, in the hands or a block, and changes over in one go. At a stop, and when its
 * world is unloaded, it goes into the data of the world and is there again at the next start; after a crash it is lost. When nothing is
 * built any more, the builder brings back what is left. Server thread only.
 */
internal class Loads(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    private val stores: Stores,
    private val newBuilder: (World, Site, Blueprint) -> Builder,
    /** Whether something is still being built there. */
    private val isBuilding: (Colony) -> Boolean,
    private val tell: (Colony, String) -> Unit,
) : Listener {
    private inner class Load(val colony: Colony) {
        val hands = Hands().apply { brought = { type, count -> stores.brought(colony.id, type, count) } }

        /** What the world has of it is in the [hands]. */
        var read = false

        /** Who brings it back just now. */
        var way: Builder? = null
        var waiting: String? = null
        var told: String? = null

        fun stop() {
            val last = way ?: return
            way = null
            letGo(plugin, last::release)
        }
    }

    private val copies = ToolCopies(plugin)

    /** By the id of the colony. The hands stay the same ones: a builder may have them. */
    private val all = HashMap<UUID, Load>()

    /** Where the material came from when the first Builder's Hut was cancelled. */
    private val left = HashMap<UUID, Building>()

    fun start() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    /** What the builder of [colony] carries. [world] is the one that the colony is in. */
    fun of(world: World, colony: Colony): Hands {
        val load = all.getOrPut(colony.id) { Load(colony) }
        // Saved without it before any of it can get into a chest or a block: after a crash it would be there twice.
        if (read(world, load)) world.save()
        return load.hands
    }

    /** True: something was there, and is no more. */
    private fun read(world: World, load: Load): Boolean {
        if (load.read) return false
        load.read = true
        return try {
            val found = Hands.takeFrom(world, load.colony.id, keepsTool = true)?.let { load.hands.addAll(it) } != null
            val data = world.persistentDataContainer
            val key = leftKey(load.colony)
            val old = data.get(key, PersistentDataType.STRING) ?: return found
            data.remove(key)
            val (id, level, x, y, z, look, type, style) = old.split(' ', limit = 8)
            val corner = BlockPosition(world.key.toString(), x.toInt(), y.toInt(), z.toInt())
            left[load.colony.id] = Building(
                UUID.fromString(id), load.colony.id, type, level.toInt(), corner, Look.valueOf(look), BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH, style,
            )
            true
        } catch (e: RuntimeException) {
            plugin.logger.log(Level.WARNING, "What the builder of the colony ${load.colony.id} had in its hands cannot be read, and is lost", e)
            true
        }
    }

    /** [building], the first Builder's Hut of [colony], is given up. Its chest stays, and what came out of it goes back there. */
    fun leave(colony: Colony, building: Building) {
        left[colony.id] = building
    }

    /** The tools of all builders are in the data of their worlds too, see [ToolCopies]. Call it in the tick in which one has come or gone. */
    fun keepTools() = copies.keep(
        all.values.filter { it.read }.mapNotNull { load ->
            worldOf(load.colony)?.let { ToolCopies.Copy(load.hands, it) { load.hands.keepTool(it, load.colony.id) } }
        },
    )

    /** The builder of [colony] is dead. What it carried; the next one begins with empty hands. */
    fun lost(colony: Colony): Hands? {
        val world = worldOf(colony) ?: return null
        val hands = of(world, colony)
        all.getValue(colony.id).stop()
        return Hands().apply { addAll(hands) }
    }

    /** What happens to the load of [colony] while nothing is built. Null: there is none. */
    fun stateOf(colony: Colony): String? {
        val load = all[colony.id]?.takeIf { !it.hands.isBare && !isBuilding(colony) } ?: return null
        val items = some(load.hands.contents.values.sum() + if (load.hands.tool == null) 0 else 1, "item")
        return load.waiting?.let { "the builder waits: $it. Still to bring back: $items" } ?: "the builder brings back $items"
    }

    private fun look() {
        colonies.all().forEach(::look)
        keepTools()
    }

    private fun look(colony: Colony) {
        val world = worldOf(colony) ?: return
        val hands = of(world, colony)
        val load = all.getValue(colony.id)
        if (hands.isBare || isBuilding(colony)) {
            load.stop()
            load.waiting = null
            if (hands.isBare) load.told = null
        } else {
            try {
                bringBack(world, load)
            } catch (e: Exception) {
                if (load.waiting != ERROR) plugin.logger.log(Level.SEVERE, "The builder of the colony ${colony.id} cannot bring back what is left", e)
                waits(load, ERROR)
            }
        }
    }

    private fun bringBack(world: World, load: Load) {
        val colony = load.colony
        if (plugin.server.getPlayer(colony.owner) == null) return waits(load, "you are not on the server")
        val store = stores.ofColony(world, colony) ?: left[colony.id]?.let { stores.of(world, it) }?.takeIf { it.whyNot == null }
            ?: return waits(load, "there is no Builder's Hut to bring things to", told = true)
        val design = store.building.design!!
        if (!world.hasLoaded(store.building.site, design)) return waits(load, "${store.name} is not loaded, because nobody is near")
        store.whyNot?.let { return waits(load, it, told = true) }
        // The next look sees to what is left then.
        val place = store.into.find { load.hands.contents.keys.any(it::hasRoom) || load.hands.tool != null && it.hasRoom() }
            ?: return waits(load, "${store.name} is full", told = !store.isEmptied)
        load.waiting = null
        if (load.way != null) return
        val builder = newBuilder(world, place.building.site, place.building.design!!)
        if (builder.isHeld) return
        builder.calledAway?.let { return waits(load, "the builder $it") }
        load.way = builder
        builder.goToChest(place.chest, place.building) { there ->
            if (load.way === builder) {
                if (there && place.whyNot == null) {
                    load.hands.exchange(place, emptyList())
                    if (load.hands.tool?.let(place::putTool) == true) load.hands.tool = null
                    keepTools()
                }
                if (there) load.stop() else waits(load, "there is no way to ${store.name}", told = true)
            }
        }
    }

    private fun waits(load: Load, reason: String, told: Boolean = false) {
        load.stop()
        load.waiting = reason
        val what = withoutNumbers(reason)
        if (!told || load.told == what) return
        load.told = what
        tell(load.colony, "The builder still has things to bring back, and waits: $reason. Work goes on by itself as soon as possible.")
    }

    /** Worlds have it: never change it. */
    private fun leftKey(colony: Colony) = NamespacedKey("graycolonycraft", "left_${colony.id}")

    private operator fun <T> List<T>.component6() = this[5]

    private operator fun <T> List<T>.component7() = this[6]

    private operator fun <T> List<T>.component8() = this[7]

    private fun worldOf(colony: Colony) = plugin.server.worlds.find { it.key.toString() == colony.centre.world }

    /** The event comes before the world is saved. When the world is back, [of] reads it there. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: WorldUnloadEvent) = layDown { worldOf(it) == event.world }

    /** For the end of the plugin. */
    fun close() = layDown { true }

    private fun layDown(some: (Colony) -> Boolean) = all.values.filter { some(it.colony) }.forEach { load ->
        load.stop()
        worldOf(load.colony)?.let { world ->
            read(world, load)
            // The database has it no more. Without the place the next start would not know where to bring it.
            left[load.colony.id]?.takeIf { !load.hands.isBare }?.run {
                val text = "$id $level ${corner.x} ${corner.y} ${corner.z} $look $type $style"
                world.persistentDataContainer.set(leftKey(load.colony), PersistentDataType.STRING, text)
            }
            load.hands.saveTo(world, load.colony.id)
            load.read = false
        }
    }

    private companion object {
        const val LOOK_TICKS = 20L
        const val ERROR = "there was an error, please tell an administrator"
    }
}
