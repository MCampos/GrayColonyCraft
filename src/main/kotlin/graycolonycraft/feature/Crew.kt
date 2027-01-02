package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.letGo
import graycolonycraft.building.posts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.tell
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.ItemStack
import java.util.UUID

/**
 * The workers of all buildings of one [type] that are in use, one for each post; [newWorker] makes one. What they have in their hands goes into the data of the
 * world when the plugin stops or the world is unloaded, and is there again at the next start. Server thread only.
 */
internal class Crew(private val shared: Shared, private val type: String, private val newWorker: (Workshop) -> Labourer) : Running, Listener {
    /** Its things are kept under the id of its post, [whose]. */
    private class Work(val building: Building, val whose: UUID, val hands: Hands, val worker: Labourer)

    /** By the id of the post. */
    private val all = LinkedHashMap<UUID, Work>()
    private val posts = Posts(shared.colonies)
    private val plugin = shared.plugin
    private val copies = ToolCopies(plugin)
    private var looks = 0

    init {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS.toLong(), LOOK_TICKS.toLong())
    }

    override fun stateOf(building: Building): String? {
        if (building.type != type) return null
        val there = all.values.filter { it.building.id == building.id }
        val workers = shared.colonies.workersOf(building)
        if (building.posts < 2 || workers.isEmpty()) return there.firstOrNull()?.worker?.state ?: NOT_YET
        val states = there.mapNotNull { work -> posts.workerAt(work.whose, work.building)?.let { withName(it, work.worker.state) } }
        val free = when (val count = building.posts - workers.size) {
            in Int.MIN_VALUE..0 -> null
            1 -> "one post is free"
            else -> "$count posts are free"
        }
        return (states + listOfNotNull(free)).joinToString("; ").ifEmpty { NOT_YET }
    }

    /** As in "Ada patrols", of "the guard patrols": where several work the owner reads who does what. */
    private fun withName(who: Colonist, state: String): String {
        val subject = "the ${Features.workplaces[type]?.job?.title?.lowercase()} "
        return if (state.startsWith(subject)) "${who.name} ${state.removePrefix(subject)}" else "${who.name}: $state"
    }

    override fun keepsTool(building: Building, tool: ItemStack): Boolean =
        all.values.any { it.building.id == building.id && it.worker.usesTool(tool) }

    override fun workOf(who: Colonist): WorkNow? = all.values.find { posts.workerAt(it.whose, it.building)?.id == who.id }?.worker?.report

    override fun carriedBy(who: Colonist): Carried? = all.values.find { posts.workerAt(it.whose, it.building)?.id == who.id }?.let { Carried(it.hands) }

    internal fun look() {
        val toSave = mutableSetOf<World>()
        val now = shared.colonies.all().flatMap { colony ->
            shared.colonies.buildingsOf(colony).filter { it.type == type && it.isInUse }.flatMap { building ->
                val world = worldOf(building)
                world?.let { posts.give(it, building) }.orEmpty().forEach { whose -> all[whose]?.let { letGo(plugin, it.worker::release) } }
                Posts.idsOf(building).mapNotNull { whose -> all[whose] ?: world?.let { begin(it, colony, building, whose, toSave) } }
            }
        }
        // Whose building is not there any more is free.
        if (all.size > now.size) layDown { it !in now }
        if (looks++ % LOOKS_FOR_LEFT == 0) LeftBehind.drop(shared)
        // What was read is out of the data of the world. It is saved so before any of it can get into a chest: after a crash it would be there twice.
        toSave.forEach { it.save() }
        now.forEach { it.worker.look() }
        keepTools()
    }

    /**
     * What each worker has as a tool is in the data of the world too: after a crash it has it again. Behind all looks, so that one save is enough
     * for a tick, and what came out of a chest or went into one is in that save as well.
     */
    override fun keepTools() = copies.keep(
        all.values.mapNotNull { work ->
            worldOf(work.building)?.let { ToolCopies.Copy(work.hands, it) { LeftBehind.keepTool(it, work.whose, placeOf(work.building), work.hands) } }
        },
    )

    /** Where its things drop when it is gone. */
    private fun placeOf(building: Building) = shared.builds.coreOf(building) ?: building.corner

    private fun begin(world: World, colony: Colony, building: Building, whose: UUID, toSave: MutableSet<World>): Work {
        val hands = LeftBehind.takeUp(plugin, world, whose, keepsTool = true)?.also { toSave += world } ?: Hands()
        hands.isCarriedFor(world, whose) { LeftBehind.keepPlace(world, whose, placeOf(building), hands) }
        shared.atWork += whose
        lateinit var place: Workshop
        val personOf = { posts.workerAt(whose, building)?.let(shared.people::personOf) }
        place = Workshop(plugin, shared.colonies, shared.stores, colony, building, hands, personOf, { posts.workerAt(whose, building) }, shared.entrances) { reason ->
            plugin.logger.info("The ${place.title} of the colony ${colony.id} waits. The owner was told: $reason")
            val message = "The ${place.title} waits: $reason. Work goes on by itself as soon as possible."
            shared.colonies.tell(colony, plugin.server, text(message, NamedTextColor.YELLOW))
        }
        return Work(building, whose, hands, newWorker(place)).also { all[whose] = it }
    }

    private fun worldOf(building: Building) = plugin.server.worlds.find { it.key.toString() == building.corner.world }

    /** The event comes before the world is saved. When the world is back, [begin] reads it there. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: WorldUnloadEvent) = layDown { worldOf(it.building) == event.world }

    override fun lost(who: Colonist): Hands? {
        val work = all.values.find { posts.workerAt(it.whose, it.building)?.id == who.id } ?: return null
        letGo(plugin, work.worker::release)
        return Hands().apply { addAll(work.hands) }
    }

    override fun handsOver(who: Colonist) {
        all.values.find { posts.workerAt(it.whose, it.building)?.id == who.id }?.let { letGo(plugin, it.worker::handOver) }
    }

    /** Who works there begins anew at the new place, with what it has in its hands. */
    override fun hasMoved(before: Building, now: Building) {
        layDown { it.building.id == now.id }
        all.values.filter { it.building.colony == now.colony }.forEach { letGo(plugin, it.worker::release) }
    }

    override fun close() = layDown { true }

    private fun layDown(some: (Work) -> Boolean) {
        val ending = all.values.filter(some)
        ending.forEach { work ->
            letGo(plugin, work.worker::release)
            shared.atWork -= work.whose
            val world = worldOf(work.building) ?: return@forEach
            if (work.hands.isEmpty && work.hands.tool == null) {
                // What is written may be older.
                work.hands.saveTo(world, work.whose)
                LeftBehind.keepPlace(world, work.whose, placeOf(work.building), work.hands)
            } else {
                LeftBehind.leave(world, work.whose, placeOf(work.building), work.hands)
            }
        }
        all.values.removeAll(ending.toSet())
    }

    private companion object {
        const val NOT_YET = "nobody works here yet"

        /** Once a second. */
        const val LOOKS_FOR_LEFT = 20 / LOOK_TICKS
    }
}
