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

/** Every stack goes over as it is, with its name, its enchantments and all else. This only works out where to: nothing changes before [write]. */
internal class Fitting(private val into: List<Held>) {
    private val slots: List<Array<ItemStack?>> = into.map { held -> held.inventory.contents.map { it?.takeUnless(ItemStack::isEmpty)?.clone() }.toTypedArray() }

    /** So many of [stack] have no room, and the rest has its place now. */
    fun add(stack: ItemStack): Int {
        var left = stack.amount
        for (there in slots.asSequence().flatMap { it.asSequence() }.filterNotNull()) {
            if (left == 0) return 0
            if (there.amount >= there.maxStackSize || !there.isSimilar(stack)) continue
            val more = minOf(left, there.maxStackSize - there.amount)
            there.amount += more
            left -= more
        }
        if (left == 0) return 0
        for (chest in slots) {
            val free = chest.indexOfFirst { it == null }
            if (free < 0) continue
            chest[free] = stack.clone().apply { amount = left }
            return 0
        }
        return left
    }

    fun write() = into.forEachIndexed { i, held -> held.write(slots[i]) }
}

/** Only the slots that are another thing now. */
private fun Held.write(now: Array<ItemStack?>) = now.forEachIndexed { slot, stack ->
    val before = inventory.getItem(slot)?.takeUnless(ItemStack::isEmpty)
    if (before != stack) inventory.setItem(slot, stack)
}

/** How many of the stacks in [from] would find no room in [into]. */
internal fun stacksWithoutRoom(from: List<Held>, into: List<Held>): Int = Fitting(into).let { plan -> from.flatMap { it.stacks }.count { plan.add(it) > 0 } }

/**
 * Carries over all that fits, in one tick, and answers how many items that were. Nobody has one of the containers open any more, before anything is taken. What
 * has no room stays where it is. [whose] is the id of the row of the old place, for [Carried].
 */
internal fun carryOver(from: List<Held>, into: List<Held>, whose: UUID): Int {
    if (from.all { it.stacks.isEmpty() }) return 0
    for (held in from + into) {
        // Who looks into a double chest looks into both halves at once.
        val whole = (held.block.getState(false) as? Chest)?.inventory
        (held.inventory.viewers + whole?.viewers.orEmpty()).distinct().forEach { it.closeInventory() }
    }
    val plan = Fitting(into)
    var count = 0
    val changes = from.map { held ->
        val rest = held.inventory.contents.map { stack ->
            if (stack == null || stack.isEmpty) return@map null
            val left = plan.add(stack)
            count += stack.amount - left
            if (left == 0) null else stack.clone().apply { amount = left }
        }.toTypedArray()
        held to rest
    }
    if (count == 0) return 0
    val before = (from + into).map { it.block.chunk to it.items }
    plan.write()
    changes.forEach { (held, rest) -> held.write(rest) }
    (from + into).forEachIndexed { i, held -> before[i].let { (chunk, items) -> Carried.add(chunk, whose, held.items - items) } }
    return count
}

private val Held.items: Int get() = stacks.sumOf { it.amount }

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

    fun forget(chunks: Collection<Chunk>, whose: UUID) = chunks.forEach { it.persistentDataContainer.remove(keyOf(whose)) }
}
