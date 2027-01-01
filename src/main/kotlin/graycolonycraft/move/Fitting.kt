package graycolonycraft.move

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.blockAt
import graycolonycraft.building.isOf
import org.bukkit.Chunk
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/** One container of a building. Of a double chest only its own half: the other one may be a player's. */
internal class Held(val block: Block, val inventory: Inventory) {
    val stacks: List<ItemStack> get() = inventory.contents.filterNotNull().filterNot { it.isEmpty }
}

private val CHESTS = setOf("chest", "barrel")

/**
 * The containers that [design] has at the place of [building] and that stand there, its core first: chests and barrels, and [alsoOvens] what burns something. Never
 * one that a player has put beside them. The place must be loaded.
 */
internal fun World.heldBy(building: Building, design: Blueprint, alsoOvens: Boolean = false): List<Held> =
    design.parts.entries.sortedBy { (cell, _) -> cell != design.core?.cell }.mapNotNull { (cell, part) ->
        val block = blockAt(building.site.at(cell))
        val state = block.getState(false)
        val inventory = when {
            // Another kind than in the design is somebody's own.
            !block.isOf(part) -> null
            part.block in CHESTS -> if (state is Chest) state.blockInventory else (state as? Barrel)?.inventory
            alsoOvens -> (state as? Container)?.inventory
            else -> null
        }
        inventory?.let { Held(block, it) }
    }

/** So many items of a stack got a place in the slot [slot] of a container. [chest] is its number in the list. */
internal class Placed(val chest: Int, val slot: Int, val count: Int)

/** Every stack goes over as it is, with its name, its enchantments and all else. This only works out where to: nothing changes before [write]. */
internal class Fitting(private val into: List<Held>) {
    private val slots: List<Array<ItemStack?>> = into.map { it.copies() }

    /** Where [stack] has its place now. What is missing in the sum has no room. */
    fun add(stack: ItemStack): List<Placed> {
        var left = stack.amount
        val placed = mutableListOf<Placed>()
        for ((chest, all) in slots.withIndex()) {
            for ((slot, there) in all.withIndex()) {
                if (left == 0) return placed
                if (there == null || there.amount >= there.maxStackSize || !there.isSimilar(stack)) continue
                val more = minOf(left, there.maxStackSize - there.amount)
                there.amount += more
                left -= more
                placed += Placed(chest, slot, more)
            }
        }
        if (left == 0) return placed
        for ((chest, all) in slots.withIndex()) {
            val free = all.indexOfFirst { it == null }
            if (free < 0) continue
            all[free] = stack.clone().apply { amount = left }
            return placed + Placed(chest, free, left)
        }
        return placed
    }

    fun countAt(chest: Int, slot: Int): Int = slots[chest][slot]?.amount ?: 0

    fun write() = into.forEachIndexed { i, held -> held.write(slots[i]) }
}

private fun Held.copies(): Array<ItemStack?> = inventory.contents.map { it?.takeUnless(ItemStack::isEmpty)?.clone() }.toTypedArray()

/** Only the slots that are another thing now. */
private fun Held.write(now: Array<ItemStack?>) = now.forEachIndexed { slot, stack ->
    val before = inventory.getItem(slot)?.takeUnless(ItemStack::isEmpty)
    if (before != stack) inventory.setItem(slot, stack)
}

private val Held.chunk: Chunk get() = block.chunk

private fun Chunk.place() = x to z

private fun List<Held>.chunks(): List<Chunk> = map { it.chunk }.distinctBy { it.place() }

/** How many of the stacks in [from] would find no room in [into]. */
internal fun stacksWithoutRoom(from: List<Held>, into: List<Held>): Int =
    Fitting(into).let { plan -> from.flatMap { it.stacks }.count { stack -> plan.add(stack).sumOf { it.count } < stack.amount } }

/** Of the stack of [before] items in the slot [slot] of [from] a part goes [to] one place. */
private class Way(val from: Held, val slot: Int, val before: Int, val to: Placed)

/**
 * Carries over all that fits, in one tick, and answers how many items that were. Nobody has one of the containers open any more, before anything is taken. What
 * has no room stays where it is. [whose] is the id of the row of the old place, for [Carried] and [Copies].
 *
 * The old and the new containers lie in several chunks, and nobody knows in which order the server writes those. So at first everything is at both places, and [save]
 * is called with true: it comes back when all of it is on the disk. Only then the old containers are emptied, and [save] is called with false, which need not wait.
 * Whenever the server ends, each thing is on the disk, and after the next start [takeBackCopies] sees which are there twice. When a [save] that
 * waits throws, everything is as it was before, and this throws too.
 */
internal fun carryOver(from: List<Held>, into: List<Held>, whose: UUID, save: (waits: Boolean) -> Unit): Int {
    if (from.all { it.stacks.isEmpty() }) return 0
    for (held in from + into) {
        // Who looks into a double chest looks into both halves at once.
        val whole = (held.block.getState(false) as? Chest)?.inventory
        (held.inventory.viewers + whole?.viewers.orEmpty()).distinct().forEach { it.closeInventory() }
    }
    val plan = Fitting(into)
    val ways = mutableListOf<Way>()
    val rests = from.map { held ->
        val rest = held.copies()
        for ((slot, stack) in rest.withIndex()) {
            if (stack == null) continue
            val before = stack.amount
            val placed = plan.add(stack)
            placed.mapTo(ways) { Way(held, slot, before, it) }
            val left = before - placed.sumOf { it.count }
            if (left == 0) rest[slot] = null else stack.amount = left
        }
        rest
    }
    if (ways.isEmpty()) return 0
    val number = 1 + (from + into).chunks().maxOf { Copies.lastIn(it, whose) }
    val arriving = ways.groupBy { into[it.to.chest].chunk.place() }
    val targets = into.chunks().filter { it.place() in arriving }

    val before = into.map { it.copies() }
    val known = targets.map { Copies.of(it, whose) }
    // What is known of the last time is written over. By then the old containers have to be empty on the disk too, or nobody would see that it is there twice.
    if (known.any { it.isNotEmpty() }) save(true)
    plan.write()
    for (chunk in targets) {
        val here = arriving.getValue(chunk.place())
        Carried.add(chunk, whose, here.sumOf { it.to.count })
        Copies.write(chunk, whose, here.map { way ->
            val to = Spot(into[way.to.chest].block, way.to.slot)
            Copy(number, Spot(way.from.block, way.slot), way.before, way.to.count, to, plan.countAt(way.to.chest, way.to.slot))
        })
    }
    try {
        save(true)
    } catch (e: Exception) {
        into.forEachIndexed { i, held -> held.write(before[i]) }
        targets.forEachIndexed { i, chunk ->
            Carried.add(chunk, whose, -arriving.getValue(chunk.place()).sumOf { it.to.count })
            Copies.write(chunk, whose, known[i])
        }
        throw e
    }
    from.forEachIndexed { i, held -> held.write(rests[i]) }
    for (all in ways.groupBy { it.from.chunk.place() }.values) {
        val chunk = all.first().from.chunk
        Carried.add(chunk, whose, -all.sumOf { it.to.count })
        Copies.setEmptied(chunk, whose, number)
    }
    save(false)
    return ways.sumOf { it.to.count }
}

/**
 * After a start: the server may have ended when the copies were at the new place, and the old containers were not empty yet on the disk. Takes away what is still in
 * [from] and for sure in [into] too: the same thing in the same count as it was carried, at both places. What somebody has changed since is not touched. The
 * answer is how many items were taken away. Null: there was nothing to look at. It counts only when it is saved, so save it before anything else is carried.
 */
internal fun takeBackCopies(from: List<Held>, into: List<Held>, whose: UUID): Int? {
    val old = from.associateBy { it.block.place() }
    val new = into.associateBy { it.block.place() }
    val open = into.chunks().flatMap { Copies.of(it, whose) }.groupBy { it.from }.mapNotNull { (spot, copies) ->
        val held = old[spot.place] ?: return@mapNotNull null
        val left = copies.filter { it.number > Copies.emptied(held.chunk, whose) }
        if (left.isEmpty()) null else Triple(held, spot.slot, left)
    }
    if (open.isEmpty()) return null
    var count = 0
    for ((held, slot, copies) in open) {
        val stack = held.inventory.contents.getOrNull(slot)?.takeUnless(ItemStack::isEmpty) ?: continue
        val sure = copies.filter { copy ->
            val there = new[copy.to.place]?.inventory?.contents?.getOrNull(copy.to.slot)
            stack.amount == copy.before && there != null && there.amount == copy.countThere && there.isSimilar(stack)
        }.sumOf { it.count }
        if (sure == 0) continue
        held.inventory.setItem(slot, if (sure >= stack.amount) null else stack.clone().apply { amount -= sure })
        Carried.add(held.chunk, whose, -sure)
        count += sure
    }
    for (all in open.groupBy { (held) -> held.chunk.place() }.values) {
        Copies.setEmptied(all.first().first.chunk, whose, all.maxOf { (_, _, copies) -> copies.maxOf { it.number } })
    }
    return count
}

/**
 * How many items a move has brought into a chunk, or less than 0 how many it has taken out. It is in the data of the chunk, and so on the disk together with its
 * chests. All chunks together are 0. When the server breaks off while it writes them, some have both the chests and this as they were before: then it is another
 * number after the next start, and by that one knows how many items are there twice, or not at all.
 */
internal object Carried {
    private fun keyOf(whose: UUID) = NamespacedKey("graycolonycraft", "carried_$whose")

    fun add(chunk: Chunk, whose: UUID, count: Int) {
        if (count == 0) return
        val data = chunk.persistentDataContainer
        data.set(keyOf(whose), PersistentDataType.INTEGER, count + (data.get(keyOf(whose), PersistentDataType.INTEGER) ?: 0))
    }

    /** More than 0: so many are there twice. Less than 0: so many are gone. All [chunks] of both places must be loaded. */
    fun sum(chunks: Collection<Chunk>, whose: UUID): Int = chunks.sumOf { it.persistentDataContainer.get(keyOf(whose), PersistentDataType.INTEGER) ?: 0 }

    fun forget(chunks: Collection<Chunk>, whose: UUID) = chunks.forEach {
        it.persistentDataContainer.remove(keyOf(whose))
        Copies.forget(it, whose)
    }
}

private fun Block.place() = Triple(x, y, z)

/** A slot of the container at [x], [y], [z]. */
internal data class Spot(val x: Int, val y: Int, val z: Int, val slot: Int) {
    constructor(block: Block, slot: Int) : this(block.x, block.y, block.z, slot)

    val place get() = Triple(x, y, z)
}

/** [count] items of the [before] that were in the slot [from] are at [to] as well, which makes [countThere] there. [number] counts the times that something was carried. */
internal class Copy(val number: Int, val from: Spot, val before: Int, val count: Int, val to: Spot, val countThere: Int)

/**
 * Which stacks of the new place are copies. That is in the data of their chunk, and how often the old containers were emptied is in the data of theirs, so on the
 * disk each is as old as the containers that it tells of. A copy with a higher number than the old chunk has is there twice: that one was not emptied yet.
 */
internal object Copies {
    private const val NUMBERS = 12

    private fun copiesOf(whose: UUID) = NamespacedKey("graycolonycraft", "copies_$whose")

    private fun emptiedOf(whose: UUID) = NamespacedKey("graycolonycraft", "emptied_$whose")

    fun of(chunk: Chunk, whose: UUID): List<Copy> =
        chunk.persistentDataContainer.get(copiesOf(whose), PersistentDataType.INTEGER_ARRAY)?.toList().orEmpty().chunked(NUMBERS).filter { it.size == NUMBERS }
            .map { Copy(it[0], Spot(it[1], it[2], it[3], it[4]), it[5], it[6], Spot(it[7], it[8], it[9], it[10]), it[11]) }

    fun write(chunk: Chunk, whose: UUID, copies: List<Copy>) {
        val data = chunk.persistentDataContainer
        if (copies.isEmpty()) return data.remove(copiesOf(whose))
        val numbers = copies.flatMap { it.run { listOf(number, from.x, from.y, from.z, from.slot, before, count, to.x, to.y, to.z, to.slot, countThere) } }
        data.set(copiesOf(whose), PersistentDataType.INTEGER_ARRAY, numbers.toIntArray())
    }

    /** The number of the last time that containers in [chunk] were emptied. 0: never. */
    fun emptied(chunk: Chunk, whose: UUID): Int = chunk.persistentDataContainer.get(emptiedOf(whose), PersistentDataType.INTEGER) ?: 0

    fun setEmptied(chunk: Chunk, whose: UUID, number: Int) = chunk.persistentDataContainer.set(emptiedOf(whose), PersistentDataType.INTEGER, number)

    fun lastIn(chunk: Chunk, whose: UUID): Int = maxOf(emptied(chunk, whose), of(chunk, whose).maxOfOrNull { it.number } ?: 0)

    fun forget(chunk: Chunk, whose: UUID) {
        chunk.persistentDataContainer.remove(copiesOf(whose))
        chunk.persistentDataContainer.remove(emptiedOf(whose))
    }
}
