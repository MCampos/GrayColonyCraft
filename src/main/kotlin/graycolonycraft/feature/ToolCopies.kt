package graycolonycraft.feature

import graycolonycraft.building.Hands
import org.bukkit.World
import org.bukkit.plugin.Plugin
import java.util.logging.Level

private const val AGAIN_TICKS = 20

/**
 * Keeps the copies of the tools that the workers have in their hands in the data of their worlds, see [Hands.keepTool]. What cannot be written or
 * saved is tried again each second and holds up nobody else. Server thread only.
 */
internal class ToolCopies(private val plugin: Plugin) {
    /** [write] calls [Hands.keepTool]. */
    class Copy(val hands: Hands, val world: World, val write: () -> Boolean)

    /** They are left alone until that tick. */
    private val failed = HashMap<Hands, Int>()
    private var isTold = false

    /** One save is enough for a tick: call it behind everything that moves a tool, in the same tick. */
    fun keep(all: List<Copy>) {
        failed.values.removeAll { it <= plugin.server.currentTick }
        val moved = all.filter { it.hands.toolChanged && it.hands !in failed && attempt(listOf(it), it.write) == true }
        for ((world, some) in moved.groupBy { it.world }) {
            attempt(some) {
                world.save()
                some.forEach { it.hands.toolIsSaved() }
            }
        }
    }

    private fun <T> attempt(some: List<Copy>, what: () -> T): T? = try {
        what()
    } catch (e: Exception) {
        some.forEach { failed[it.hands] = plugin.server.currentTick + AGAIN_TICKS }
        if (!isTold) plugin.logger.log(Level.SEVERE, "A tool of a worker is not saved. After a crash it may be gone or there twice. It is tried again; further errors are not logged", e)
        isTold = true
        null
    }
}
