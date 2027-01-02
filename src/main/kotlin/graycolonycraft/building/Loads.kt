package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.runnerOf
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
 * What the builders of all colonies carry, each of them by himself. An item is in a chest, in the hands or a block, and changes over in one go. At a stop,
 * and when its world is unloaded, it goes into the data of the world and is there again at the next start; after a crash it is lost. When a builder has
 * nothing to build any more, he brings back what is left.
 *
 * A load belongs to a Builder's Hut for as long as that stands, whoever works there. In the data of the world it has a key that never changes: for the first
 * hut that is the id of the colony, as from the time when there was only one, and for each other one the id of the hut. Which hut has which key is written
 * there too as soon as that is not plain. Nobody can work with the load of a hut that is gone: it goes into the chests of another one, or to the builder
 * without a hut when there is none. Server thread only.
 */
internal class Loads(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    private val stores: Stores,
    private val newBuilder: (World, Site, Blueprint, BuildPost) -> Builder,
    private val orders: () -> Orders,
    private val tell: (Colony, String) -> Unit,
) : Listener {
    private inner class Load(val colony: Colony, val key: UUID) {
        val hands = Hands().apply { brought = { type, count -> stores.brought(colony.id, type, count) } }

        /** What the world has of it is in the [hands]. */
        var read = false

        /** Who brings it back just now. */
        var way: Builder? = null

        /** That builder, as the owner reads it. */
        var who = "The builder"
        var waiting: String? = null
        var told: String? = null

        fun stop() {
            val last = way ?: return
            way = null
            letGo(plugin, last::release)
        }
    }

    private val copies = ToolCopies(plugin)

    /** By their keys. The hands stay the same ones: a builder may have them. */
    private val all = HashMap<UUID, Load>()

    /** By the id of the colony: the keys of its huts, also of those that are gone while something is left of their loads. */
    private val keys = HashMap<UUID, LinkedHashMap<UUID, UUID>>()

    /** Where the material came from when the first Builder's Hut was cancelled. */
    private val left = HashMap<UUID, Building>()

    fun start() {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    /** What the builder of [post] carries. [world] is the one that the colony is in. */
    fun of(world: World, post: BuildPost): Hands = loadOf(world, post).hands

    private fun loadOf(world: World, post: BuildPost): Load = loadAt(world, post.colony, keyOf(world, post))

    private fun loadAt(world: World, colony: Colony, key: UUID): Load {
        val load = all.getOrPut(key) { Load(colony, key) }
        // Saved without it before any of it can get into a chest or a block: after a crash it would be there twice.
        if (read(world, load)) world.save()
        return load
    }

    /** What all builders of [colony] carry, also what is left of a hut that is gone: that belongs to no post. */
    fun of(world: World, colony: Colony): List<Pair<UUID?, Hands>> {
        val posts = orders().manned(colony).associate { keyOf(world, it) to it.id }
        return loadsOf(world, colony).map { posts[it.key] to it.hands }
    }

    private fun loadsOf(world: World, colony: Colony): List<Load> {
        val mine = orders().postsOf(colony).map { keyOf(world, it) }
        // The one of the colony also when no hut has it: a builder without a hut may have left something in it.
        return (mine + colony.id + keysOf(world, colony).values).distinct().map { loadAt(world, colony, it) }
    }

    private fun keyOf(world: World, post: BuildPost): UUID {
        val colony = post.colony
        val hut = post.hut?.id ?: return colony.id
        val known = keysOf(world, colony)
        known[hut]?.let { return it }
        // The only hut goes on with what the builder had before there was one.
        val posts = orders().postsOf(colony)
        if (posts.size == 1 && known.values.all { it == colony.id }) known.clear()
        // The oldest one, when nothing is written: it was alone once.
        if (known.isEmpty()) known[posts.first().id] = colony.id
        return known.getOrPut(hut) { hut }.also { writeKeys(world, colony) }
    }

    private fun keysOf(world: World, colony: Colony): LinkedHashMap<UUID, UUID> = keys.getOrPut(colony.id) {
        val found = LinkedHashMap<UUID, UUID>()
        try {
            world.persistentDataContainer.get(keysKey(colony), PersistentDataType.STRING)?.split(' ')?.map { it.split('=') }
                ?.forEach { (hut, key) -> found[UUID.fromString(hut)] = UUID.fromString(key) }
        } catch (e: RuntimeException) {
            plugin.logger.log(Level.WARNING, "Which Builder's Hut of the colony ${colony.id} has which load cannot be read", e)
        }
        found
    }

    /** Not while there is nothing but the one hut that has the key of the colony: that needs no word. */
    private fun writeKeys(world: World, colony: Colony) {
        val known = keys.getValue(colony.id)
        val data = world.persistentDataContainer
        if (known.values.all { it == colony.id }) data.remove(keysKey(colony))
        else data.set(keysKey(colony), PersistentDataType.STRING, known.entries.joinToString(" ") { "${it.key}=${it.value}" })
    }

    /** True: something was there, and is no more. */
    private fun read(world: World, load: Load): Boolean {
        if (load.read) return false
        load.read = true
        return try {
            val found = Hands.takeFrom(world, load.key, keepsTool = true)?.let { load.hands.addAll(it) } != null
            if (load.key != load.colony.id) return found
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
        } finally {
            load.hands.isCarriedFor(world, load.key)
        }
    }

    /** [building], the first Builder's Hut of [colony], is given up. Its chest stays, and what came out of it goes back there. */
    fun leave(colony: Colony, building: Building) {
        left[colony.id] = building
    }

    /** The tools of all builders are in the data of their worlds too, see [ToolCopies]. Call it in the tick in which one has come or gone. */
    fun keepTools() = copies.keep(
        all.values.filter { it.read }.mapNotNull { load ->
            worldOf(load.colony)?.let { ToolCopies.Copy(load.hands, it) { load.hands.keepTool(it, load.key) } }
        },
    )

    /** The builder of [post] is dead. What it carried; the next one begins with empty hands. */
    fun lost(post: BuildPost): Hands? {
        val world = worldOf(post.colony) ?: return null
        val load = loadOf(world, post)
        load.stop()
        return Hands().apply { addAll(load.hands) }
    }

    /** Somebody else works at [post] in a moment. What is in the hands stays for him. */
    fun handsOver(post: BuildPost) {
        worldOf(post.colony)?.let { loadOf(it, post).stop() }
    }

    /** What happens to the load of [post] while nothing is built there. Null: there is none. */
    fun stateOf(post: BuildPost): String? {
        val world = worldOf(post.colony) ?: return null
        val load = all[keyOf(world, post)]?.takeIf { !it.hands.isBare && orders().heldBy(post) == null } ?: return null
        val items = some(load.hands.contents.values.sum() + if (load.hands.tool == null) 0 else 1, "item")
        return load.waiting?.let { "the builder waits: $it. Still to bring back: $items" } ?: "the builder brings back $items"
    }

    private fun look() {
        colonies.all().forEach(::look)
        keepTools()
    }

    private fun look(colony: Colony) {
        val world = worldOf(colony) ?: return
        val posts = orders().manned(colony)
        val mine = posts.associateBy { loadOf(world, it) }
        for (load in loadsOf(world, colony).filter { it !in mine }) layAside(world, colony, load, mine.keys.first())
        for ((load, post) in mine) look(world, load, post)
    }

    private fun look(world: World, load: Load, post: BuildPost) {
        if (load.hands.isBare || orders().heldBy(post) != null) {
            load.stop()
            load.waiting = null
            if (load.hands.isBare) load.told = null
        } else {
            try {
                bringBack(world, load, post)
            } catch (e: Exception) {
                if (load.waiting != ERROR) plugin.logger.log(Level.SEVERE, "The builder of the colony ${load.colony.id} cannot bring back what is left", e)
                waits(load, ERROR)
            }
        }
    }

    /**
     * Nobody works with [load] any more: its hut is gone, or has nobody while others build. What fits goes into the chests of its hut, or else of the colony.
     * Without any, the builder without a hut has it from now on, in [next]. What is left stays as it is, and is there again at the next look.
     */
    private fun layAside(world: World, colony: Colony, load: Load, next: Load) {
        load.stop()
        val huts = orders().postsOf(colony).mapNotNull { it.hut }
        val known = keysOf(world, colony)
        val own = known.entries.find { it.value == load.key }?.key
        if (!load.hands.isBare) {
            if (huts.isEmpty()) next.hands.addAll(load.hands)
            val chests = (huts.filter { it.id == own }.ifEmpty { huts }).mapNotNull { stores.ownOf(world, it) }.filter { it.whyNot == null }.flatMap { it.into }
            for (chest in chests) {
                load.hands.exchange(chest, emptyList())
                if (load.hands.tool?.let(chest::putTool) == true) load.hands.tool = null
            }
        }
        if (own == null || !load.hands.isBare || huts.any { it.id == own }) return
        // All is out of it. Written before the key is forgotten, or the tool would be found there again.
        keepTools()
        Hands.removeFrom(world, load.key)
        all.remove(load.key)
        known.remove(own)
        writeKeys(world, colony)
    }

    private fun bringBack(world: World, load: Load, post: BuildPost) {
        val colony = load.colony
        load.who = post.worker?.name?.takeIf { orders().postsOf(colony).size > 1 } ?: "The builder"
        if (colonies.runnerOf(colony, plugin.server) == null) return waits(load, "you are not on the server")
        val store = post.hut?.let { stores.of(world, it) } ?: stores.ofColony(world, colony) ?: left[colony.id]?.let { stores.of(world, it) }?.takeIf { it.whyNot == null }
            ?: return waits(load, "there is no Builder's Hut to bring things to", told = true)
        val design = store.building.design!!
        if (!world.hasLoaded(store.building.site, design)) return waits(load, "${store.name} is not loaded, because nobody is near")
        store.whyNot?.let { return waits(load, it, told = true) }
        // The next look sees to what is left then.
        val place = store.into.find { load.hands.contents.keys.any(it::hasRoom) || load.hands.tool != null && it.hasRoom() }
            ?: return waits(load, "${store.name} is full", told = !store.isEmptied)
        load.waiting = null
        if (load.way != null) return
        val builder = newBuilder(world, place.building.site, place.building.design!!, post)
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
        tell(load.colony, "${load.who} still has things to bring back, and waits: $reason. Work goes on by itself as soon as possible.")
    }

    /** Worlds have it: never change it. */
    private fun leftKey(colony: Colony) = NamespacedKey("graycolonycraft", "left_${colony.id}")

    /** Worlds have this one too. */
    private fun keysKey(colony: Colony) = NamespacedKey("graycolonycraft", "builders_${colony.id}")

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
            left[load.colony.id]?.takeIf { !load.hands.isBare && load.key == load.colony.id }?.run {
                val text = "$id $level ${corner.x} ${corner.y} ${corner.z} $look $type $style"
                world.persistentDataContainer.set(leftKey(load.colony), PersistentDataType.STRING, text)
            }
            load.hands.saveTo(world, load.key)
            load.read = false
        }
    }.also { _ -> keys.keys.removeAll { id -> colonies.all().find { it.id == id }?.let(some) != false } }

    private companion object {
        const val LOOK_TICKS = 20L
        const val ERROR = "there was an error, please tell an administrator"
    }
}
