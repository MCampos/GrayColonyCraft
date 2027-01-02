package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.repair.isGap
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import java.util.IdentityHashMap
import java.util.UUID
import java.util.logging.Level

/** Whether a player who has never used the switch sees the outlines of unfinished buildings, see [Settings.OUTLINE]. The tests of other things turn it off. */
internal var outlinesAtFirst = true

internal fun ColonyService.seesOutlines(player: UUID): Boolean = settingOf(player, Settings.OUTLINE)?.let { it != 0 } ?: outlinesAtFirst

/**
 * What is still missing of the unfinished buildings of a colony, as its owner saw it when he chose the place: each block of the outline goes when the right one is
 * there. Of an upgrade or a repair only what comes new is shown, and nothing where a block only has to go. Nobody else sees it, and it is never saved.
 *
 * It follows the blocks that are placed, whoever does it. For all else it goes through the cells of the near buildings every [AGAIN] ticks, a few in each tick.
 * It loads no chunk. Server thread only.
 */
internal class Ghosts(private val plugin: Plugin, private val colonies: ColonyService) : Listener {
    private val server = plugin.server

    /** One block that is shown. */
    private class Ghost(val at: BlockPosition, val part: Part, val look: Look, val display: BlockDisplay)

    /** What one [player] sees. */
    private class Sight(val player: Player, val world: World) {
        /** The nearest first, as they were when this was last asked for. */
        var buildings: List<Building> = emptyList()

        /** By the key of their block, as all that follows. */
        val ghosts = HashMap<Long, Ghost>()

        /** Where something was placed since the last tick. */
        val touched = HashSet<Long>()

        /** On its way through the cells. Each step is the work of one tick. */
        var pass: Iterator<Unit>? = null
        var since = 0
    }

    private val sights = HashMap<UUID, Sight>()

    /** The cells of each design that can be seen from outside of it or of one of its rooms, the lowest first. */
    private val visible = IdentityHashMap<Blueprint, List<Pair<Cell, Part>>>()
    private val task = server.scheduler.runTaskTimer(plugin, Runnable(::tick), 1, 1)

    init {
        server.pluginManager.registerEvents(this, plugin)
    }

    private fun tick() {
        try {
            if (server.currentTick % LOOK_TICKS == 0) server.onlinePlayers.forEach(::look)
            for (sight in sights.values) {
                if (sight.touched.isNotEmpty()) followUp(sight)
                val pass = sight.pass ?: continue
                // At its end it may have begun another one.
                if (pass.hasNext()) pass.next() else if (sight.pass === pass) sight.pass = null
            }
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "The outlines of unfinished buildings are gone until the next start", e)
            close()
        }
    }

    /** At once, and not only with the next look: [player] has just ordered something. */
    fun look(player: Player) {
        if (task.isCancelled) return
        val old = sights[player.uniqueId]?.takeIf { it.player === player && it.world === player.world }
        if (old == null) forget(player.uniqueId)
        val near = nearOf(player, old?.buildings.orEmpty())
        if (near.isEmpty()) return forget(player.uniqueId)
        val sight = old ?: Sight(player, player.world).also { sights[player.uniqueId] = it }
        // Another one is the nearest now: that alone can wait, or who walks between two large ones would change all of it each second.
        val isOld = server.currentTick - sight.since >= AGAIN
        if (near.toSet() == sight.buildings.toSet() && !isOld) return
        sight.buildings = near
        begin(sight)
    }

    private fun begin(sight: Sight) {
        sight.since = server.currentTick
        sight.pass = passThrough(sight)
    }

    private fun nearOf(player: Player, before: List<Building>): List<Building> {
        val mine = colonies.all().filter { colonies.friends.may(player.uniqueId, Right.BUILD, it) }
        if (mine.isEmpty() || !colonies.seesOutlines(player.uniqueId)) return emptyList()
        val world = player.world
        val key = world.key.toString()
        return mine.flatMap(colonies::buildingsOf).filter { it.state == BuildingState.UNDER_CONSTRUCTION || it.state == BuildingState.UNDER_REPAIR }.mapNotNull { building ->
            val design = building.blueprint?.takeIf { building.corner.world == key } ?: return@mapNotNull null
            val away = building.awayFrom(player, design)
            // Who stands right at the edge does not see it come and go.
            val far = if (before.any { it.id == building.id }) FAR + EDGE else FAR
            if (away <= far * far && world.hasLoaded(building.site, design)) building to away else null
        }.sortedBy { it.second }.map { it.first }
    }

    /** From [player] to the box of the [design], squared. */
    private fun Building.awayFrom(player: Player, design: Blueprint): Double {
        val end = site.at(Cell(design.width - 1, design.height - 1, design.depth - 1))
        val at = player.location
        fun away(here: Double, one: Int, other: Int) = maxOf(minOf(one, other) - here, here - maxOf(one, other) - 1, 0.0)
        val (x, y, z) = Triple(away(at.x, corner.x, end.x), away(at.y, corner.y, end.y), away(at.z, corner.z, end.z))
        return x * x + y * y + z * z
    }

    /** Shows what is missing and takes away what is not any more. Between two steps the world may change. */
    private fun passThrough(sight: Sight): Iterator<Unit> = iterator {
        val world = sight.world
        val open = HashSet<Long>()
        var isFull = false
        var looked = 0
        var made = 0
        buildings@ for (building in sight.buildings) {
            val design = building.blueprint ?: continue
            val site = building.site
            val isRepair = building.state == BuildingState.UNDER_REPAIR
            for ((cell, part) in visible.getOrPut(design) { design.visibleParts() }) {
                if (looked == CELLS || made == NEW) {
                    looked = 0
                    made = 0
                    yield(Unit)
                    // The next look finds out what is there now.
                    if (!world.hasLoaded(site, design)) return@iterator
                }
                looked++
                if (open.size == MOST) break@buildings
                val at = site.at(cell)
                if (!world.blockAt(at).lacks(part, isRepair)) continue
                val key = Block.getBlockKey(at.x, at.y, at.z)
                open += key
                val old = sight.ghosts[key]
                if (old != null && old.part === part && old.look == site.look && old.display.isValid) continue
                old?.display?.remove()
                // Those of another building are still there, and go below.
                if (old == null && sight.ghosts.size >= MOST) {
                    isFull = true
                    continue
                }
                made++
                sight.ghosts[key] = Ghost(at, part, site.look, world.show(plugin, sight.player, at, site.blockString(part)))
            }
        }
        sight.ghosts.entries.removeIf { (key, ghost) -> (key !in open).also { if (it) ghost.display.remove() } }
        if (isFull) begin(sight)
    }

    /** Whether [part] is missing here and can be seen. Inside a whole block nobody would see it, so it comes when that is gone. */
    private fun Block.lacks(part: Part, isRepair: Boolean): Boolean = !isOf(part) && if (isRepair) isGap() else !type.isOccluding

    private fun Blueprint.visibleParts(): List<Pair<Cell, Part>> {
        val whole = HashMap<String, Boolean>()
        fun hides(cell: Cell): Boolean = cell.y < 0 || parts[cell]?.block?.let { name -> whole.getOrPut(name) { Material.matchMaterial(name)?.isOccluding == true } } == true
        // The game draws no water like that.
        return parts.entries.filter { (cell, part) -> part.block != "water" && !AROUND.all { hides(cell + it) } }.map { it.key to it.value }
    }

    // ---- What is placed

    /** What the builder places comes here too. It may still be taken back, so it is looked at in the next tick. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        if (sights.isEmpty()) return
        val blocks = if (event is BlockMultiPlaceEvent) event.replacedBlockStates.map { it.block } else listOf(event.blockPlaced)
        for (sight in sights.values) {
            if (sight.world !== event.block.world) continue
            blocks.mapTo(sight.touched) { Block.getBlockKey(it.x, it.y, it.z) }
        }
    }

    private fun followUp(sight: Sight) {
        for (key in sight.touched) {
            val ghost = sight.ghosts[key] ?: continue
            if (!sight.world.isChunkLoaded(ghost.at.x shr 4, ghost.at.z shr 4)) continue
            val block = sight.world.blockAt(ghost.at)
            if (!block.isOf(ghost.part) && !block.type.isOccluding) continue
            ghost.display.remove()
            sight.ghosts.remove(key)
        }
        sight.touched.clear()
    }

    // ---- The end

    @EventHandler
    fun on(event: PlayerQuitEvent) = forget(event.player.uniqueId)

    private fun forget(player: UUID) {
        sights.remove(player)?.ghosts?.values?.forEach { it.display.remove() }
    }

    fun close() {
        task.cancel()
        HandlerList.unregisterAll(this)
        sights.keys.toList().forEach(::forget)
    }

    internal companion object {
        /** So far away from a player at most, in blocks, and so much further before it goes. */
        const val FAR = 64.0
        const val EDGE = 8.0

        /** So many blocks at once for one player: each is an entity. */
        const val MOST = 1500

        /** In ticks: how often it is looked which buildings are near, and after how many the cells are gone through again. */
        const val LOOK_TICKS = 20
        const val AGAIN = 200

        /** In one tick for one player: so many cells are looked at, or so many blocks come new. */
        const val CELLS = 200
        const val NEW = 50
        private val AROUND = listOf(Cell(0, 1, 0), Cell(0, -1, 0), Cell(1, 0, 0), Cell(-1, 0, 0), Cell(0, 0, 1), Cell(0, 0, -1))
    }
}
