package graycolonycraft.building

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkUnloadEvent
import org.bukkit.event.world.WorldUnloadEvent
import java.util.UUID

/** The [items] of the steps that were still to do at [building] in the tick [at], as in [Builds.missingItems]. [waited]: the builder was at another one. */
internal class StillMissing(val building: Building, val world: World, val items: List<String>, val givenUp: Int, val at: Int, val waited: Boolean) {
    /** How many of each item, in the order in which they are needed. */
    val byItem: Map<String, Int> = items.groupingBy { it }.eachCount()
    val byType: Map<Material, Int> by lazy(LazyThreadSafetyMode.NONE) {
        byItem.entries.groupBy({ plain(it.key).type }, { it.value }).mapValues { (_, counts) -> counts.sum() }
    }
}

/**
 * Goes over the steps of the unfinished buildings, so that not everybody who asks does. In one tick all get the same answer. What the builder is at is
 * looked at anew in each tick. At a building that waits for him only the owner or somebody else changes something: that answer may be [KEEPS] ticks
 * old, and [tick] renews one of them at a time, before it is too old for whoever asks. An answer is for one state of the building, as it is stored.
 * It is for who plans what is brought and made. Who takes something out of the Builder's Hut has the building that the builder is at counted at that
 * moment. Server thread only.
 */
internal class MissingCounts(
    private val server: Server,
    private val colonies: ColonyService,
    private val jobs: Map<UUID, BuildJob>,
    private val inTurn: (Colony) -> List<Building>,
    /** Whether a building waits for a builder who is at another one. The list is that of its colony. */
    private val waits: (Building, List<Building>) -> Boolean,
    /** What comes after this part of something longer. */
    private val later: (Building) -> List<String> = { emptyList() },
) : Listener {
    /** By the id of the building. */
    private val known = HashMap<UUID, StillMissing>()
    private val toRenew = ArrayDeque<Building>()
    private var nextRound = 0

    /** The place of [building] must be loaded. [turn] is that of its colony now, and with [takes] somebody takes things on this word. */
    fun of(world: World, building: Building, turn: List<Building>, takes: Boolean): StillMissing {
        val now = server.currentTick
        val last = known[building.id]?.takeIf { it.building == building && it.world === world && it.givenUp == givenUpAt(building).size }
        val waits = waits(building, turn)
        // The turn may have changed since, in this tick too. One that was counted while the builder was there has got steps since.
        if (last != null && waits == last.waited && if (waits) now - last.at < KEEPS else last.at == now && !takes) return last
        // One that is not ordered like that is only thought of, as on the page of the upgrades.
        return anew(world, building, waits).also { if (building in turn) known[building.id] = it }
    }

    /** The builder is about to change something at [building]. When it waits again, what was known before that does not count, also if nobody has asked since. */
    fun worksAt(building: Building) {
        known.remove(building.id)
    }

    /** As it is at this moment. */
    fun anew(world: World, building: Building, waits: Boolean = false): StillMissing {
        val givenUp = givenUpAt(building)
        val items = building.blueprint?.let { world.missingItems(building.site, it, building.state == BuildingState.UNDER_REPAIR, givenUp) + later(building) }.orEmpty()
        return StillMissing(building, world, items, givenUp.size, server.currentTick, waits)
    }

    private fun givenUpAt(building: Building): Set<Step> =
        if (building.state == BuildingState.UNDER_REPAIR) jobs[building.id]?.givenUp.orEmpty() else emptySet()

    /** Once in each tick: goes over one building that waits. */
    fun tick() {
        val now = server.currentTick
        if (toRenew.isEmpty() && now >= nextRound) {
            nextRound = now + ROUND
            val turns = colonies.all().map(inTurn)
            known.keys.retainAll(turns.flatten().map { it.id }.toSet())
            turns.forEach { turn -> toRenew += turn.filter { waits(it, turn) } }
        }
        val building = toRenew.removeFirstOrNull() ?: return
        val world = server.worlds.find { it.key.toString() == building.corner.world } ?: return
        val turn = colonies.all().find { it.id == building.colony }?.let(inTurn).orEmpty()
        if (waits(building, turn) && building.blueprint?.let { world.hasLoaded(building.site, it) } == true) known[building.id] = anew(world, building, waits = true)
    }

    /** Nobody knows what comes back. So there is no answer either when the place is loaded again. */
    @EventHandler
    fun on(event: ChunkUnloadEvent) {
        known.values.removeIf { it.world === event.world && it.building.isIn(event.chunk.x, event.chunk.z) }
    }

    @EventHandler
    fun on(event: WorldUnloadEvent) {
        known.values.removeIf { it.world === event.world }
    }

    private fun Building.isIn(chunkX: Int, chunkZ: Int): Boolean {
        val design = blueprint ?: return false
        val one = site.at(Cell(0, 0, 0))
        val two = site.at(Cell(design.width - 1, 0, design.depth - 1))
        return chunkX in (minOf(one.x, two.x) shr 4)..(maxOf(one.x, two.x) shr 4) && chunkZ in (minOf(one.z, two.z) shr 4)..(maxOf(one.z, two.z) shr 4)
    }

    companion object {
        /** In ticks: 5 seconds. */
        const val KEEPS = 100

        /** From one round of [tick] to the next. Less than [KEEPS], with room for some buildings one after the other. */
        const val ROUND = 80
    }
}
