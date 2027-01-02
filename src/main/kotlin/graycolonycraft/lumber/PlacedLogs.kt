package graycolonycraft.lumber

import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.persistence.PersistentDataType

/**
 * Remembers where somebody has put a log down, or something that grows on trees too, in the data of its chunk, so that it is never taken for a
 * part of a tree. The chunk is saved together with it. It knows nothing of what is from before, moved by a piston, or comes without an event.
 */
internal object PlacedLogs : Listener {
    /** What falls with the log or the leaf that holds it. */
    val hanging = setOf(
        Material.VINE, Material.PALE_HANGING_MOSS, Material.PALE_MOSS_CARPET, Material.SNOW, Material.LEAF_LITTER, Material.BROWN_MUSHROOM,
        Material.RED_MUSHROOM, Material.SHELF_MUSHROOM,
    )

    /** They cover the ground of whole woods. Only those that somebody has put down are flowers of his. */
    val petals = setOf(Material.PINK_PETALS, Material.WILDFLOWERS)
    private val kept = Tag.LOGS.values + hanging + petals + Material.BEE_NEST

    /** What was put down in this tick. The event of a block that is replaced meanwhile may still run, and says nothing of the new one. */
    private val fresh = HashMap<Block, Int>()

    /** The world has it: never change it, nor the numbers in it. */
    private val key = NamespacedKey("graycolonycraft", "placed_logs")

    private fun numberOf(block: Block) = (block.x and 15) or ((block.z and 15) shl 4) or (block.y shl 8)

    private fun of(chunk: Chunk): IntArray = chunk.persistentDataContainer.get(key, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0)

    operator fun contains(block: Block): Boolean = numberOf(block) in of(block.chunk)

    private fun change(block: Block, placed: Boolean) {
        val before = of(block.chunk)
        val number = numberOf(block)
        if ((number in before) == placed) return
        val now = if (placed) before + number else before.filter { it != number }.toIntArray()
        val data = block.chunk.persistentDataContainer
        if (now.isEmpty()) data.remove(key) else data.set(key, PersistentDataType.INTEGER_ARRAY, now)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        if (event.blockPlaced.type !in kept) return
        fresh.values.removeIf { it != Bukkit.getCurrentTick() }
        fresh[event.blockPlaced] = Bukkit.getCurrentTick()
        change(event.blockPlaced, true)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        val block = event.block
        if (TreeKind.of(block.type) != null) {
            if (block.world.isLoadedAround(block.x, block.z, JUDGED)) Grove(block).rememberBreak()
            GrownTrees.onBreak(block)
        }
        if (event.block.type in kept && fresh[event.block] != Bukkit.getCurrentTick()) change(event.block, false)
    }
}
