package graycolonycraft.worlddata

import graycolonycraft.colony.ColonyService
import graycolonycraft.postbox.ordersFit
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.plugin.Plugin

private const val SECOND = 20L

/**
 * This [world] is on the disk with all its chunks, so what was brought to the boxes in it is stored now. Throws when it cannot be: then the world must not
 * say that it has [ENDED], so that the next start asks the chunks of the boxes.
 */
internal fun ColonyService.isOnDisk(world: World) =
    check(hasStoredBrought(Bukkit.getCurrentTick()) { it.corner.world == world.key.toString() }) { "What was brought to the Postboxes is not stored" }

/** Begins a [Journal] for each world, after what a crash has left there is put in order. [autosave] is how many ticks lie between two saves. */
internal class Journals(private val plugin: Plugin, private val colonies: ColonyService?, private val autosave: () -> Int) : Listener {
    fun start() {
        plugin.server.worlds.forEach(::begin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::saveWhatIsFull), SECOND, SECOND)
    }

    private fun saveWhatIsFull() {
        // Its unloading was called off behind our back.
        plugin.server.worlds.filter { Journal.of(it)?.goesOn() == true }.forEach { it.save(true) }
        for (world in plugin.server.worlds) Journal.of(world)?.takeIf { it.isFull }?.let {
            world.save()
            it.wasSavedWhole()
        }
        val there = plugin.server.worlds.map { it.key.toString() }.toSet()
        colonies?.storeBrought(plugin.server.currentTick, autosave() * 2 + WRITTEN_AFTER) { it.corner.world in there }
    }

    private fun begin(world: World) {
        if (colonies == null) return
        val crash = AfterCrash.guarded(plugin, world, colonies.all().map { it.claim }.filter { it.world == world.key.toString() })
        if (crash.wasNeeded) colonies.ordersFit(world, crash::goneFrom)
        // As soon as the world is ready.
        plugin.server.scheduler.runTask(plugin, Runnable { world.save() })
        // A chunk is saved that long after its last save, and some may have to wait for others.
        Journal.begin(world, autosave() * 2)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: WorldLoadEvent) = begin(event.world)

    /** It is saved right after this, for the last time. Without that the disk has what a crash leaves. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: WorldUnloadEvent) {
        Journal.of(event.world)?.isEnding = true
    }

    /** The copy of the data is made after this, see [WorldCopies]. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: WorldSaveEvent) {
        val journal = Journal.of(event.world) ?: return
        // All of it is saved within this, and comes here again for that.
        if (journal.isEnding) journal.end { it.save(true); colonies?.isOnDisk(it) } else journal.save()
    }
}
