package graycolonycraft.postbox

import graycolonycraft.building.Building
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.PostOrder
import org.bukkit.Material

/** What the names in the orders mean. The game takes long to find that out. Null: this version has no such item. */
private val known = HashMap<String, Material?>()

/** Null: this version of the game does not know it, so nobody can bring it. Server thread only. */
internal val PostOrder.type: Material?
    get() {
        if (item !in known) known[item] = Material.matchMaterial(item)?.takeIf { it.isItem }
        return known[item]
    }

/** How many of each kind are still to come into [box], what was ordered first in front. */
internal fun ColonyService.orderedIn(box: Building): Map<Material, Int> {
    val all = LinkedHashMap<Material, Int>()
    for (order in ordersIn(box)) order.type?.let { all.merge(it, order.left, Int::plus) }
    return all
}

/** [count] of [type] have come into [box]. They are off the orders in this moment, the oldest first. */
internal fun ColonyService.hasBrought(box: Building, type: Material, count: Int) {
    var left = count
    for (order in ordersIn(box).filter { it.type == type }) {
        val some = minOf(left, order.left)
        if (some > 0) brought(box, order, some)
        left -= some
    }
}
