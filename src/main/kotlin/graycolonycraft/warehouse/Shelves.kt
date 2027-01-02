package graycolonycraft.warehouse

import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Stock
import graycolonycraft.building.blockAt
import graycolonycraft.building.plain
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.BlockFace
import org.bukkit.block.data.type.Chest
import org.bukkit.inventory.ItemStack

/** These containers of one building in their order, each double chest as one: first the half whose slots the game shows on top. */
internal fun World.asChests(containers: List<Stock>): List<List<Stock>> {
    val halves = containers.mapNotNull { stock -> (blockAt(stock.chest).blockData as? Chest)?.takeIf { it.type != Chest.Type.SINGLE }?.let { stock.chest to (stock to it) } }.toMap()
    val seen = HashSet<Stock>()
    return containers.mapNotNull { stock ->
        if (!seen.add(stock)) return@mapNotNull null
        val data = halves[stock.chest]?.second ?: return@mapNotNull listOf(stock)
        val side = data.facing.turned(if (data.type == Chest.Type.LEFT) Side.RIGHT else Side.LEFT)
        val (other, its) = halves[stock.chest.run { copy(x = x + side.modX, z = z + side.modZ) }] ?: return@mapNotNull listOf(stock)
        // Two halves that do not belong together are two chests.
        if (its.type == data.type || its.facing != data.facing || !seen.add(other)) return@mapNotNull listOf(stock)
        if (data.type == Chest.Type.RIGHT) listOf(stock, other) else listOf(other, stock)
    }
}

private fun BlockFace.turned(side: Side): BlockFace = BlockFace.valueOf(Look.valueOf(name).turnedTo(side).name)

/** What a courier puts into one container: so many [goods], and with [takesTool] its tool. */
internal class Stop(val chest: Stock, val goods: Map<Material, Int>, val takesTool: Boolean)

/** One chest, or both halves of a double one, as it is now and as it will be. */
private class Shelf(val halves: List<Stock>, wanted: Map<Material, ItemStack>) {
    /** How many slots of each half are empty. */
    val empty = IntArray(halves.size)

    /** For each half how many more of something find room on the stacks that are there. */
    val onStacks = List(halves.size) { HashMap<Material, Int>() }
    private val types = HashSet<Material>()
    private val slots = IntArray(Group.entries.size)
    val free: Int get() = empty.sum()

    init {
        halves.forEachIndexed { half, stock ->
            for (stack in stock.slots()) {
                if (stack == null) {
                    empty[half]++
                    continue
                }
                holds(stack.type)
                val room = stack.maxStackSize - stack.amount
                if (room > 0 && wanted[stack.type]?.isSimilar(stack) == true) onStacks[half].merge(stack.type, room, Int::plus)
            }
        }
    }

    fun has(type: Material) = type in types

    fun slotsOf(group: Group) = slots[group.ordinal]

    private fun holds(type: Material) {
        types += type
        slots[Group.of(type).ordinal]++
    }

    /** One more stack of [type] goes into an empty slot. In which half? */
    fun fill(type: Material): Int = empty.indexOfFirst { it > 0 }.also {
        empty[it]--
        holds(type)
    }
}

/**
 * Where these [goods] and perhaps a [tool] go in the Warehouse that has these [containers]: onto stacks of the same that are not full, then into a chest that
 * has the same, then into the one with the most of the same [Group], then into the emptiest one. Nothing that lies there is moved. What is missing in the
 * answer has no room. It reads each slot once, however much there is to put away, and changes nothing.
 */
internal fun World.stopsFor(containers: List<Stock>, goods: Map<Material, Int>, tool: ItemStack?): List<Stop> {
    val wanted = goods.keys.associateWith { plain(it.key.key) }
    val shelves = asChests(containers).map { Shelf(it, wanted) }
    val stops = LinkedHashMap<Stock, LinkedHashMap<Material, Int>>()
    var toolAt: Stock? = null
    fun put(stock: Stock, type: Material, count: Int) = stops.getOrPut(stock) { LinkedHashMap() }.merge(type, count, Int::plus)

    /** The chest with an empty slot that is the best one for [type]. */
    fun placeFor(type: Material): Shelf? {
        val open = shelves.filter { it.free > 0 }
        val group = Group.of(type)
        return open.find { it.has(type) } ?: open.filter { it.slotsOf(group) > 0 }.maxByOrNull { it.slotsOf(group) } ?: open.maxByOrNull { it.free }
    }

    val left = LinkedHashMap(goods)
    for (type in goods.keys) for (shelf in shelves) shelf.onStacks.forEachIndexed { half, room ->
        val some = minOf(left.getValue(type), room[type] ?: 0)
        if (some == 0) return@forEachIndexed
        put(shelf.halves[half], type, some)
        left[type] = left.getValue(type) - some
    }
    for (type in goods.keys) while (left.getValue(type) > 0) {
        val shelf = placeFor(type) ?: break
        val some = minOf(left.getValue(type), type.maxStackSize)
        put(shelf.halves[shelf.fill(type)], type, some)
        left[type] = left.getValue(type) - some
    }
    if (tool != null) placeFor(tool.type)?.let { shelf -> toolAt = shelf.halves[shelf.fill(tool.type)] }
    // In the order in which the containers stand, one floor after the other, and not to and fro.
    return shelves.flatMap { it.halves }.filter { it in stops || it === toolAt }.sortedBy { it.chest.y }.map { Stop(it, stops[it].orEmpty(), it === toolAt) }
}
