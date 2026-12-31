package graycolonycraft.feature

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockState
import org.bukkit.block.TileState
import org.bukkit.entity.Chicken
import org.bukkit.entity.Item
import org.bukkit.entity.Mob
import org.bukkit.entity.Tameable
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.block.LeavesDecayEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityDropItemEvent
import org.bukkit.event.entity.ItemMergeEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * Knows which items on the ground belong to nobody. Only what it has seen coming counts: what falls out of leaves that decay, eggs, what a
 * creature drops when it dies, and what blocks drop. What a player had a hand in is his for a minute. All others are somebody's: thrown, lost by
 * dying, out of a chest, from another plugin or from before. The mark is in the item, and saved with it.
 */
internal object LooseThings : Listener {
    /** The world has it: never change it, nor what is in it: the age in ticks from which the item counts. */
    private val key = NamespacedKey("graycolonycraft", "loose")
    private const val LEFT_LYING = 20 * 60

    /** The chance with which a creature drops what it was given or has picked up. What it came with has a small one. */
    private const val SURE = 1f

    /** In blocks. */
    private const val NEAR = 1.0

    /** A block that goes in this tick, and from which age on its items count. */
    private class Going(val type: Material, val age: Int)

    /** One stack of the creature that has just died. Without an [age] it is somebody's. */
    private class Left(val place: Location, val stack: ItemStack, val age: Int?)

    /** Their items appear in the same tick. */
    private val going = HashMap<Block, Going>()
    private val left = ArrayDeque<Left>()
    private var tick = 0

    private fun ageOf(item: Item): Int? = item.persistentDataContainer.get(key, PersistentDataType.INTEGER)

    private fun mark(item: Item, age: Int) = item.persistentDataContainer.set(key, PersistentDataType.INTEGER, age)

    /** Whether anybody may have [item], also one with a name, an enchantment or wear. */
    fun isNobodys(item: Item): Boolean {
        val age = ageOf(item) ?: return false
        return item.isValid && item.ticksLived >= age && item.owner == null
    }

    /** The same, and it is nothing but plain items. */
    fun isLoose(item: Item): Boolean = isNobodys(item) && isPlain(item.itemStack)

    fun isPlain(stack: ItemStack): Boolean = ItemStack.of(stack.type).isSimilar(stack)

    /** Or has data of its own. The game keeps none for a bed any more, but it is a thing that somebody has put there. */
    private fun mayHoldSomething(block: BlockState) = block is TileState || Tag.BEDS.isTagged(block.type)

    private fun forgetLastTick() {
        if (tick == Bukkit.getCurrentTick()) return
        going.clear()
        left.clear()
        tick = Bukkit.getCurrentTick()
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: LeavesDecayEvent) {
        forgetLastTick()
        going[event.block] = Going(event.block.type, 0)
    }

    /** It loses its hold, or what it grows on. That may be because of a player. What has something in it is somebody's. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockDestroyEvent) {
        if (!event.willDrop() || mayHoldSomething(event.block.getState(false))) return
        forgetLastTick()
        going[event.block] = Going(event.block.type, LEFT_LYING)
    }

    /** Not the things that a player has given it, or that it has picked up. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityDeathEvent) {
        forgetLastTick()
        left.clear()
        val dead = event.entity as? Mob ?: return
        if (dead is InventoryHolder || (dead is Tameable && dead.isTamed)) return
        val age = if (dead.killer?.hasMetadata("NPC") == false) LEFT_LYING else 0
        val worn = dead.equipment
        val kept = EquipmentSlot.entries.filter { !worn.getItem(it).isEmpty && worn.getDropChance(it) >= SURE }.map(worn::getItem)
        event.drops.filterNot { it.isEmpty }.mapTo(left) { drop ->
            val isSomebodys = drop.type == Material.LEAD || kept.any(drop::isSimilar)
            Left(dead.location, drop.clone(), if (isSomebodys) null else age)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityDropItemEvent) {
        if (event.entity is Chicken && Tag.ITEMS_EGGS.isTagged(event.itemDrop.itemStack.type)) mark(event.itemDrop, 0)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: ItemSpawnEvent) {
        if (tick != Bukkit.getCurrentTick()) return
        if (event.entity.thrower != null) return left.clear()
        // The game lets the items fall right after the event and only then takes the block away. So nothing else can come here while it still stands.
        val block = event.location.block
        going[block]?.takeIf { it.type == block.type }?.let {
            left.clear()
            return mark(event.entity, it.age)
        }
        // The things of a dead creature come right after its event, one after the other. When another one comes in between, the rest is somebody's.
        val next = left.removeFirstOrNull() ?: return
        val isIt = next.stack == event.entity.itemStack && next.place.world == event.location.world && next.place.distance(event.location) < NEAR
        if (!isIt) return left.clear()
        next.age?.let { mark(event.entity, it) }
    }

    /** A block that has something in it may drop that too. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockDropItemEvent) {
        if (!mayHoldSomething(event.blockState)) event.items.forEach { mark(it, LEFT_LYING) }
    }

    /** What belongs to nobody never becomes one with what is somebody's. */
    @EventHandler(ignoreCancelled = true)
    fun on(event: ItemMergeEvent) {
        if (ageOf(event.entity) != ageOf(event.target)) event.isCancelled = true
    }
}
