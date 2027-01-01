package graycolonycraft.courier

import graycolonycraft.building.Building
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** One way of a courier: so many [items] and perhaps a [tool] out of the containers of [from] into those of [to]. */
internal class Errand(from: Building, to: Building, val items: MutableMap<Material, Int>, var tool: ItemStack? = null) {
    var from: Building = from
        private set
    var to: Building = to
        private set

    /** One of the two may be [now] at another place. */
    fun hasMoved(now: Building) {
        if (from.id == now.id) from = now
        if (to.id == now.id) to = now
    }

    /** It has taken what there was, and brings it. */
    var isLoaded = false

    /** It only puts away what it still has in its hands, and nobody has asked for that. */
    var isLeftover = false

    /** What has come to [to], and how many. */
    private val counts = HashMap<Material, Int>()
    val arrived: Set<Material> get() = counts.keys

    /** [count] more of [type] have come. The answer is how many stacks that has begun: one that goes into two chests is still one. */
    fun hasCome(type: Material, count: Int): Int {
        val before = counts[type] ?: 0
        counts[type] = before + count
        fun stacks(some: Int) = (some + type.maxStackSize - 1) / type.maxStackSize
        return stacks(before + count) - stacks(before)
    }
}

/** [to] lacks [count] of [type]. */
internal class Lack(val to: Building, val type: Material, val count: Int)
