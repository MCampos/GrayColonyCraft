package graycolonycraft.building

import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockState
import org.bukkit.entity.Enderman
import org.bukkit.entity.FallingBlock
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.persistence.PersistentDataType

/** What hills are made of. Players build with it too, see [PlacedGround] and [Surveyor]. */
internal val hillBlocks: Set<Material> = Tag.SUBSTRATE_OVERWORLD.values +
    listOf(
        Tag.COAL_ORES, Tag.COPPER_ORES, Tag.IRON_ORES, Tag.GOLD_ORES, Tag.LAPIS_ORES, Tag.REDSTONE_ORES, Tag.DIAMOND_ORES, Tag.EMERALD_ORES,
    ).flatMap { it.values } + setOf(
    Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.DEEPSLATE, Material.TUFF, Material.CALCITE, Material.GRAVEL,
    Material.CLAY, Material.SAND, Material.RED_SAND, Material.SANDSTONE, Material.RED_SANDSTONE, Material.SNOW_BLOCK, Material.DRIPSTONE_BLOCK,
    Material.TERRACOTTA, Material.WHITE_TERRACOTTA, Material.ORANGE_TERRACOTTA, Material.YELLOW_TERRACOTTA, Material.BROWN_TERRACOTTA,
    Material.RED_TERRACOTTA, Material.LIGHT_GRAY_TERRACOTTA,
)

/** What grows by itself on the ground or on trees. No saplings and no crops: those are planted. */
internal val wildPlants: Set<Material> = Tag.SMALL_FLOWERS.values + setOf(
    Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN, Material.BUSH, Material.DEAD_BUSH, Material.FIREFLY_BUSH,
    Material.SHORT_DRY_GRASS, Material.TALL_DRY_GRASS, Material.SWEET_BERRY_BUSH, Material.PINK_PETALS, Material.WILDFLOWERS, Material.LEAF_LITTER,
    Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.BROWN_MUSHROOM, Material.RED_MUSHROOM, Material.VINE,
    Material.MOSS_CARPET, Material.PALE_MOSS_CARPET, Material.PALE_HANGING_MOSS, Material.SNOW, Material.SEAGRASS, Material.TALL_SEAGRASS,
    Material.KELP, Material.KELP_PLANT, Material.LILY_PAD,
)

/**
 * Tells [changed] of every place where a block comes in: put down by a player, fallen, pushed by a piston or brought by an enderman. What was
 * confirmed there is not what is there now, also when it looks the same. [loaded] is told of a world that comes later than the plugin.
 */
internal class GroundWatch(private val loaded: (World) -> Unit, private val changed: (Block) -> Unit) : Listener {
    @EventHandler
    fun on(event: WorldSaveEvent) = Groundwork.watched(event.world)

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: WorldLoadEvent) = loaded(event.world)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) =
        if (event is BlockMultiPlaceEvent) event.replacedBlockStates.forEach { changed(it.block) } else changed(event.blockPlaced)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) {
        // A sheep that eats grass brings nothing.
        if ((event.entity is FallingBlock || event.entity is Enderman) && !event.to.isAir) changed(event.block)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = event.blocks.forEach { changed(it.getRelative(event.direction)) }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = event.blocks.forEach { changed(it.getRelative(event.direction)) }
}

/**
 * Remembers where somebody has put down a block that nature has too, or one that others can replace, in the data of its chunk, so that no hill
 * is taken for what a player has built. The chunk is saved together with it. Sand that falls, what a piston moves and what an enderman carries
 * take their mark along. What is from before this version has none.
 *
 * It also remembers where something [came] to a place of a confirmed list. After a crash that list can be older than the chunk, but this is not.
 */
internal object PlacedGround : Listener {
    /** The worlds have all of them: never change them, nor the numbers in the first two. */
    private val key = NamespacedKey("graycolonycraft", "placed_ground")
    private val since = NamespacedKey("graycolonycraft", "ground_since")
    private val falls = NamespacedKey("graycolonycraft", "placed_falls")

    private fun numberOf(block: Block) = (block.x and 15) or ((block.z and 15) shl 4) or (block.y shl 8)

    private fun of(chunk: Chunk, which: NamespacedKey = key): IntArray = chunk.persistentDataContainer.get(which, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0)

    /** Water may have washed away what was there. Then the mark says nothing any more. */
    operator fun contains(block: Block): Boolean = !block.isEmpty && !block.isLiquid && isMarked(block)

    private fun isMarked(block: Block) = numberOf(block) in of(block.chunk)

    /** For many questions in one go: the answer for the blocks of [chunk] as it is now. */
    fun inChunk(chunk: Chunk): (Block) -> Boolean = of(chunk).toHashSet().let { marked -> { block -> numberOf(block) in marked } }

    private fun mark(block: Block, which: NamespacedKey = key) {
        val before = of(block.chunk, which)
        val number = numberOf(block)
        if (number !in before) block.chunk.persistentDataContainer.set(which, PersistentDataType.INTEGER_ARRAY, before + number)
    }

    /** [block] is nobody's any more. */
    fun forget(block: Block) = forget(block, key)

    private fun forget(block: Block, which: NamespacedKey) {
        val before = of(block.chunk, which)
        val number = numberOf(block)
        if (number !in before) return
        val now = before.filter { it != number }.toIntArray()
        val data = block.chunk.persistentDataContainer
        if (now.isEmpty()) data.remove(which) else data.set(which, PersistentDataType.INTEGER_ARRAY, now)
    }

    /** What is at [block] now is not what was confirmed there. It stays so until the next [confirm], also when it is broken. */
    fun came(block: Block) = mark(block, since)

    fun cameSince(block: Block): Boolean = numberOf(block) in of(block.chunk, since)

    /** What is at [block] now is known. */
    fun confirm(block: Block) = forget(block, since)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        val blocks = if (event is BlockMultiPlaceEvent) event.replacedBlockStates.map(BlockState::getBlock) else listOf(event.blockPlaced)
        blocks.forEach { if (it.type in hillBlocks || it.type in wildPlants || it.isReplaceable) mark(it) }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) = forget(event.block)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = moved(event.blocks, event.direction)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = moved(event.blocks, event.direction)

    /** All marks go before the first one comes: one block moves to where the next one was. */
    private fun moved(blocks: List<Block>, way: BlockFace) {
        val (marked, others) = blocks.partition(::isMarked)
        marked.forEach(::forget)
        others.forEach { forget(it.getRelative(way)) }
        marked.forEach { mark(it.getRelative(way)) }
    }

    /** It begins to fall, or it lands. An enderman takes a block, or puts it down. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) {
        val carrier = event.entity.takeIf { it is FallingBlock || it is Enderman }?.persistentDataContainer ?: return
        if (event.to.isAir) {
            if (!isMarked(event.block)) return carrier.remove(falls)
            carrier.set(falls, PersistentDataType.BYTE, 1)
            forget(event.block)
        } else if (carrier.has(falls)) {
            carrier.remove(falls)
            mark(event.block)
        }
    }
}
