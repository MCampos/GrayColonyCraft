package graycolonycraft.postbox

import graycolonycraft.building.Building
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.PostOrder
import graycolonycraft.worlddata.NAMESPACE
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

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

/**
 * In the data of the chunk of a box: what is still to come of its orders, each as "id=number". The chunk is saved together with what lies in the box, so after
 * a crash the two fit. Chunks have it: never change it.
 */
private fun keyOf(box: Building) = NamespacedKey(NAMESPACE, "orders_${box.id}")

/** [count] of [type] have come into [box], which is in this [world], in this tick. They are off the orders in this moment, the oldest first. */
internal fun ColonyService.hasBrought(world: World, box: Building, type: Material, count: Int) {
    var left = count
    for (order in ordersIn(box).filter { it.type == type }) {
        val some = minOf(left, order.left)
        if (some > 0) brought(box, order, some, Bukkit.getCurrentTick())
        left -= some
    }
    note(world, box)
}

private fun ColonyService.note(world: World, box: Building) {
    val text = leftIn(box).entries.joinToString(" ") { (id, left) -> "$id=$left" }
    dataOf(world, box).set(keyOf(box), PersistentDataType.STRING, text)
}

private fun dataOf(world: World, box: Building) = world.getChunkAt(box.corner.x shr 4, box.corner.z shr 4).persistentDataContainer

/** The [box] is gone, and is not in the storage any more. */
internal fun forgetOrders(world: World, box: Building) = dataOf(world, box).remove(keyOf(box))

/**
 * After a crash, when the chests of [world] are in order again: what is still to come fits to what the boxes have got on the disk. [gone] says what was taken
 * out at a place for that.
 */
internal fun ColonyService.ordersFit(world: World, gone: (BlockPosition) -> Map<Material, Int>) {
    for (box in all().flatMap(::buildingsOf)) {
        if (box.type != POSTBOX || box.corner.world != world.key.toString() || leftIn(box).isEmpty()) continue
        val taken = gone(box.corner)
        isAsItWas(box, read(dataOf(world, box).get(keyOf(box), PersistentDataType.STRING).orEmpty()), taken.mapKeys { it.key.key.toString() }, Bukkit.getCurrentTick())
        if (taken.isNotEmpty()) note(world, box)
    }
}

private fun read(text: String): Map<UUID, Int> = text.split(' ').mapNotNull { one ->
    val (id, left) = one.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
    try {
        UUID.fromString(id) to left.toInt()
    } catch (_: IllegalArgumentException) {
        null
    }
}.toMap()
