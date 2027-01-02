package graycolonycraft.warehouse

import graycolonycraft.building.Stock
import org.bukkit.inventory.ItemStack

/** The slot [index] of a container, and a copy of what lay there [before]. */
internal class Slot(val stock: Stock, val index: Int, val before: ItemStack?)

/** How many there are of each thing, by one of it with its name, its enchantments and all else. */
private fun countsOf(stacks: List<ItemStack?>): Map<ItemStack, Int> = stacks.filterNotNull().groupingBy { it.asOne() }.fold(0) { sum, stack -> sum + stack.amount }

/**
 * What these [chests] hold, in order: stacks of the same are joined, equal things lie together, and each [Group] begins in a chest of its own for as long as there
 * are enough of them. Nothing has changed before [write]. Make it and write it in the same tick.
 */
internal class Sorting(chests: List<List<Stock>>) {
    private val most = chests.flatten().minOfOrNull { it.mostInSlot } ?: 0
    private val slots: List<List<Slot>> = chests.map { halves -> halves.flatMap { stock -> stock.slots().mapIndexed { i, stack -> Slot(stock, i, stack?.clone()) } } }
    private val before = countsOf(slots.flatten().map { it.before })
    private val after: Map<Slot, ItemStack?> = arranged()

    private fun mostOf(stack: ItemStack) = minOf(most, stack.maxStackSize)

    /** A stack larger than the game allows stays where it is: the game would cut it off wherever it is put. */
    private fun stays(slot: Slot) = slot.before != null && slot.before.amount > mostOf(slot.before)

    private fun arranged(): Map<Slot, ItemStack?> {
        val (fixed, open) = slots.flatten().partition(::stays)
        val stacks = countsOf(open.map { it.before }).entries
            // Of one type what is plain comes first. Else they stay in the order in which they lay.
            .sortedWith(compareBy({ Group.of(it.key.type) }, { it.key.type }, { it.key.hasItemMeta() }))
            .flatMap { (one, count) -> (count downTo 1 step mostOf(one)).map { one.asQuantity(minOf(it, mostOf(one))) } }
        val after = HashMap<Slot, ItemStack?>()
        fixed.forEach { after[it] = it.before }
        val free = slots.map { chest -> chest.filterNot(::stays) }
        var spare = free.sumOf { it.size } - stacks.size
        var chest = 0
        var used = 0
        var last: Group? = null
        for (stack in stacks) {
            val group = Group.of(stack.type)
            // The rest of a chest stays empty for the last group only if there are slots to spare.
            val rest = (free.getOrNull(chest)?.size ?: 0) - used
            if (last != null && group != last && used > 0 && rest <= spare) {
                spare -= rest
                chest++
                used = 0
            }
            last = group
            while (used >= free[chest].size) {
                chest++
                used = 0
            }
            after[free[chest][used++]] = stack
        }
        return after
    }

    private val changed: List<Slot> = slots.flatten().filter { it.before != after[it] }

    /** Whether everything is still there, in the same number and as it was. */
    val isRight: Boolean get() = countsOf(after.values.toList()) == before

    /** So many slots more are empty. */
    val won: Int get() = slots.flatten().count { it.before != null } - after.values.count { it != null }

    /** The places of the containers in which something is another thing afterwards. */
    val touched get() = changed.map { it.stock.chest }.distinct()

    /** False, and everything is as it was before: the chests did not hold in the end what they held before. */
    fun write(): Boolean {
        if (!isRight) return false
        try {
            changed.forEach { it.stock.set(it.index, after[it]) }
            if (countsOf(slots.flatMap { chest -> chest.map { it.stock }.distinct() }.flatMap { it.slots() }) == before) return true
        } catch (e: Exception) {
            putBack()
            throw e
        }
        putBack()
        return false
    }

    /** One container that is gone does not keep the others from it. */
    private fun putBack() = changed.forEach { runCatching { it.stock.set(it.index, it.before) } }
}
