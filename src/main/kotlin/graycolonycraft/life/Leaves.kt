package graycolonycraft.life

import graycolonycraft.colony.Colonist
import org.bukkit.entity.Animals
import org.bukkit.entity.Entity
import java.util.UUID

/** Who may hurt an animal that is no foe: see [Restraint]. Nobody without asking for each strike, and nothing else than that one. Server thread only. */
internal class Leaves(private val now: () -> Int) {
    private class Leave(val who: UUID, val animal: UUID, val tick: Int)

    private val all = mutableListOf<Leave>()

    /** [who] may strike this [animal] with what it has in its hand, in this tick. Ask right before the strike, and only for one that is his to kill. */
    fun give(who: Colonist, animal: Animals) {
        all.removeIf { it.tick != now() }
        all += Leave(who.id, animal.uniqueId, now())
    }

    fun has(who: Colonist, being: Entity): Boolean = all.any { it.who == who.id && it.animal == being.uniqueId && it.tick == now() }
}
