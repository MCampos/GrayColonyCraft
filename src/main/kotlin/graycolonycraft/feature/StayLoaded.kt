package graycolonycraft.feature

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.colony.Colony
import graycolonycraft.colony.runnersOf
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Level
import kotlin.math.abs

/** A colony works on for a while after its owner has walked away. */
internal object StayLoaded : Feature {
    override fun start(shared: Shared): Running = Stays(shared)
}

private data class Spot(val x: Int, val z: Int) {
    fun around(far: Int): List<Spot> = (-far..far).flatMap { dx -> (-far..far).map { dz -> Spot(x + dx, z + dz) } }
}

/**
 * Holds the chunks of the buildings of a colony, with one around each, from the moment its owner is there until he was away for [lasts] ticks,
 * leaves the server, or the colony, its world or the plugin is gone. This is the one place that loads chunks. Server thread only.
 */
internal class Stays(private val shared: Shared, private val lasts: Int = LASTS) : Running {
    /** Since the owner of a colony was there. [seen] is when he was last, in ticks of the server. */
    private class Stay(val world: World, var seen: Int) {
        val held = HashSet<Spot>()

        /** What each building needs: its chunks and one around each. The nearest to the Town Hall comes first. */
        var buildings: List<Pair<Building, Set<Spot>>> = emptyList()

        /** Those that there is no room for. */
        var leftOut: List<Building> = emptyList()

        /** Those that have been made, with the land around them. */
        val made = HashSet<Spot>()

        /** The buildings whose land it is being found out for, and those whose land has not all been made. */
        val asked = HashSet<Set<Spot>>()
    }

    /** By the id of the colony. */
    private val stays = HashMap<UUID, Stay>()
    private val server = shared.plugin.server
    private var looks = 0
    private val task = server.scheduler.runTaskTimer(shared.plugin, Runnable(::guardedLook), LOOK_TICKS, LOOK_TICKS)

    private fun guardedLook() {
        try {
            look()
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** After an error nothing stays loaded: without this feature the colonies only pause sooner. */
    private fun fail(e: Throwable) {
        // Several chunks may fail at once.
        if (task.isCancelled) return
        shared.plugin.logger.log(Level.SEVERE, "The colonies cannot be kept working while their owners are away. They pause as soon as nobody is near", e)
        close()
    }

    private fun look() {
        looks++
        val colonies = shared.colonies.all()
        (stays.keys - colonies.map { it.id }.toSet()).forEach(::end)
        colonies.forEach(::look)
    }

    private fun look(colony: Colony) {
        val there = shared.colonies.runnersOf(colony, server)
        val world = server.worlds.find { it.key.toString() == colony.centre.world }
        if (there.isEmpty() || world == null) return end(colony.id)
        // The world was unloaded and is there again.
        if (stays[colony.id]?.let { it.world !== world } == true) end(colony.id)
        val buildings = nearestFirst(shared.colonies.buildingsOf(colony)).map { it to chunksOf(it) }
        val now = server.currentTick
        if (buildings.any { (_, chunks) -> chunks.any { isThere(there, world, it) } }) stays.getOrPut(colony.id) { Stay(world, now) }.seen = now
        val stay = stays[colony.id] ?: return
        if (now - stay.seen >= lasts) {
            end(colony.id)
            shared.running.forEach { it.letGo(colony) }
            val message = "Nobody has been at ${colony.name} for a while, so it pauses now. It goes on where it was as soon as you are back."
            return there.forEach { it.sendMessage(text(message, NamedTextColor.YELLOW)) }
        }
        stay.buildings = buildings.map { (building, chunks) -> building to chunks.flatMap { it.around(1) }.toSet() }
        // Land may have been made since.
        if (looks % LOOKS_FOR_LAND == 0) stay.asked.clear()
        hold(colony.id, stay)
    }

    /** The server has this chunk loaded because of the owner or an officer: one of [those]. What is only held here does not count: a player is sent what is near him. */
    private fun isThere(those: List<Player>, world: World, chunk: Spot) = world.getPlayersSeeingChunk(chunk.x, chunk.z).any { seen -> those.any { it.uniqueId == seen.uniqueId } }

    private fun nearestFirst(buildings: List<Building>): List<Building> {
        val hall = buildings.find { it.type == Blueprints.TOWN_HALL.name }?.corner ?: return buildings
        return buildings.sortedBy { maxOf(abs(it.corner.x - hall.x), abs(it.corner.z - hall.z)) }
    }

    private fun chunksOf(building: Building): List<Spot> {
        val design = building.design ?: return emptyList()
        val corners = listOf(building.corner, building.site.at(Cell(design.width - 1, 0, design.depth - 1)))
        val zs = (corners.minOf { it.z } shr 4)..(corners.maxOf { it.z } shr 4)
        return ((corners.minOf { it.x } shr 4)..(corners.maxOf { it.x } shr 4)).flatMap { x -> zs.map { z -> Spot(x, z) } }
    }

    /**
     * A building is held as a whole or not at all: a worker needs all of its hut. One whose land is not known to be made is asked for, and takes
     * no room of the next one until then.
     */
    private fun hold(colony: UUID, stay: Stay) {
        val wanted = HashSet<Spot>()
        val unknown = mutableListOf<Set<Spot>>()
        val leftOut = mutableListOf<Building>()
        for ((building, land) in stay.buildings) {
            if ((wanted + land).size > MOST) leftOut += building
            else if (stay.made.containsAll(land)) wanted += land else unknown += land
        }
        stay.leftOut = leftOut
        (stay.held - wanted).forEach { giveBack(stay, it) }
        for (spot in wanted - stay.held) {
            shared.holds.take(stay.world, spot.x, spot.z)
            stay.held += spot
        }
        for (building in unknown) if (stay.asked.add(building)) ask(colony, stay, building)
    }

    override fun info(colony: Colony): List<String> {
        val left = stays[colony.id]?.leftOut.orEmpty().ifEmpty { return emptyList() }
        return listOf("While you are away these pause, because they are too far from the others: ${left.joinToString { "the ${shared.builds.title(it)}" }}")
    }

    /**
     * Finds out whether all land of a [building] has been made already. A chunk that works needs two more on each side, and the server would
     * make them. They are read beside the server thread, and the answer comes on it, maybe some ticks later.
     */
    private fun ask(colony: UUID, stay: Stay, building: Set<Spot>) {
        val land = building.flatMap { it.around(2) }.distinct().map { stay.world.getChunkAtAsync(it.x, it.z, false) }
        CompletableFuture.allOf(*land.toTypedArray()).thenRun {
            // It may be over by now.
            if (stays[colony] !== stay || land.any { it.join() == null }) return@thenRun
            stay.made += building
            hold(colony, stay)
        }.exceptionally { e ->
            server.scheduler.runTask(shared.plugin, Runnable { fail(e) })
            null
        }
    }

    private fun giveBack(stay: Stay, spot: Spot) {
        if (stay.held.remove(spot)) shared.holds.giveBack(stay.world, spot.x, spot.z)
    }

    private fun end(colony: UUID) {
        val stay = stays.remove(colony) ?: return
        stay.held.toList().forEach { giveBack(stay, it) }
    }

    override fun close() {
        task.cancel()
        stays.keys.toList().forEach(::end)
    }

    private companion object {
        /** 20 minutes. */
        const val LASTS = 20 * 60 * 20
        const val LOOK_TICKS = 20L

        /** Once a minute. */
        const val LOOKS_FOR_LAND = 60

        /**
         * So many chunks at most for one colony. A colony of nine buildings needs about 50. The claim has 121 to 729, and a player has 441 around him at
         * the usual distance.
         */
        const val MOST = 80
    }
}
