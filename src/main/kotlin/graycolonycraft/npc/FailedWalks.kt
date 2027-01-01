package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.plugin.Plugin

/**
 * Who was put somewhere because it did not get there on foot, and how often: for the log, in one line every [PAUSE] ticks at most. The name has the job
 * in it, as it is above the head. Server thread only.
 */
internal class FailedWalks(private val plugin: Plugin) {
    private class Count(var times: Int, var way: String)

    private val counts = LinkedHashMap<String, Count>()

    /** In which tick the last line was written. */
    private var written: Int? = null
    private var isPlanned = false

    fun add(name: String, from: Location, to: Location) {
        val count = counts.getOrPut(name) { Count(0, "") }
        count.times++
        count.way = "${from.words()} to ${to.words()}"
        val wait = written?.let { it + PAUSE - plugin.server.currentTick } ?: 0
        if (wait <= 0) return write()
        if (isPlanned) return
        isPlanned = true
        plugin.server.scheduler.runTaskLater(plugin, Runnable(::write), wait.toLong())
    }

    private fun write() {
        isPlanned = false
        if (counts.isEmpty()) return
        written = plugin.server.currentTick
        val all = counts.entries.joinToString("; ") { (name, count) -> "$name ${count.times} times, last from ${count.way}" }
        counts.clear()
        plugin.logger.info("Put there because they did not get there on foot: $all")
    }

    private fun Location.words() = "$blockX, $blockY, $blockZ"

    private companion object {
        /** 10 minutes. */
        const val PAUSE = 20 * 600
    }
}
