package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.World
import org.bukkit.plugin.Plugin
import java.util.UUID

/**
 * Keeps chunks loaded. The server knows one ticket for each plugin and chunk, so everybody in this plugin shares one of these, and the last
 * one gives the ticket back. Nothing of it lasts over a stop. Server thread only.
 */
class ChunkHolds(private val plugin: Plugin) {
    private val holds = HashMap<Triple<UUID, Int, Int>, Int>()

    /**
     * For [TICKS] ticks. Citizens holds the chunk of its goal too, but only one tick later, and would load it again if it were gone by then.
     * The chunk of [place] must be loaded: then this loads nothing.
     */
    fun hold(place: Location) {
        val world = place.world
        val x = place.blockX shr 4
        val z = place.blockZ shr 4
        take(world, x, z)
        plugin.server.scheduler.runTaskLater(plugin, Runnable { giveBack(world, x, z) }, TICKS)
    }

    /** Until [giveBack], once for each call of this. Loads the chunk when it is not. */
    fun take(world: World, x: Int, z: Int) {
        val key = Triple(world.uid, x, z)
        // First the ticket: when the chunk cannot be loaded, nobody has taken it.
        if (key !in holds) world.addPluginChunkTicket(x, z, plugin)
        holds.merge(key, 1, Int::plus)
    }

    fun giveBack(world: World, x: Int, z: Int) {
        val key = Triple(world.uid, x, z)
        if (holds.merge(key, -1, Int::plus) != 0) return
        holds.remove(key)
        world.removePluginChunkTicket(x, z, plugin)
    }

    private companion object {
        const val TICKS = 2L
    }
}
