package graycolonycraft.worlddata

import graycolonycraft.colony.ColonyService
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.plugin.Plugin

private const val SECOND = 20L

/** Begins a [Journal] for each world, after what a crash has left there is put in order. [autosave] is how many ticks lie between two saves. */
internal class Journals(private val plugin: Plugin, private val colonies: ColonyService?, private val autosave: () -> Int) : Listener {
    fun start() {
        plugin.server.worlds.forEach(::begin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::saveWhatIsFull), SECOND, SECOND)
    }

    private fun saveWhatIsFull() {
        for (world in plugin.server.worlds) Journal.of(world)?.takeIf { it.isFull }?.let {
            world.save()
            it.wasSavedWhole()
        }
    }

    private fun begin(world: World) {
        val claims = colonies?.all().orEmpty().map { it.claim }.filter { it.world == world.key.toString() }
        if (colonies != null && AfterCrash.guarded(plugin, world, claims)) {
            // As soon as the world is ready.
            plugin.server.scheduler.runTask(plugin, Runnable { world.save() })
        }
        // A chunk is saved that long after its last save, and some may have to wait for others.
        if (colonies != null) Journal.begin(world, autosave() * 2)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: WorldLoadEvent) = begin(event.world)

    /** The copy of the data is made after this, see [WorldCopies]. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: WorldSaveEvent) {
        Journal.of(event.world)?.save()
    }
}
