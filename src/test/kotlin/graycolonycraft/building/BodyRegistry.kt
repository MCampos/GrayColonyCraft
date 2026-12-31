package graycolonycraft.building

import org.bukkit.Bukkit
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * What Citizens minds about bodies, for the fakes: one for each colonist, and the next one not before Citizens has noticed that the last one is
 * gone. It looks once in each tick, before or after the plugin. The real one writes an error to the log then.
 */
internal class BodyRegistry {
    private val there = HashSet<Any>()
    private val gone = HashMap<Any, Int>()
    private val errors = mutableListOf<String>()

    fun add(id: Any) {
        val now = Bukkit.getCurrentTick()
        if (!there.add(id)) refuse("a second body for $id in tick $now")
        gone[id]?.let { if (now - it < 2) refuse("a body for $id in tick $now, the last one went in $it") }
    }

    fun remove(id: Any) {
        if (there.remove(id)) gone[id] = Bukkit.getCurrentTick()
    }

    /** The plugin catches what a body throws, so each test asks in the end. */
    fun assertNoError() = assertEquals(emptyList<String>(), errors)

    private fun refuse(why: String): Nothing {
        errors += why
        error(why)
    }
}
