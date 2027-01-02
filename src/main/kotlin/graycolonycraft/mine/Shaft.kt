package graycolonycraft.mine

import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.blockAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.designs.MINE_LADDER
import graycolonycraft.building.designs.MINE_SHAFT
import graycolonycraft.colony.BlockPosition
import graycolonycraft.lumber.PlacedLogs
import graycolonycraft.lumber.isLoadedAround
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.type.Leaves
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector
import kotlin.math.abs

/** What the miner digs away. Whatever else is in the shaft stays: somebody may have put it there. */
private val rock: Set<Material> = setOf(
    Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.DEEPSLATE, Material.TUFF, Material.CALCITE,
    Material.DRIPSTONE_BLOCK, Material.GRAVEL, Material.CLAY, Material.SAND, Material.RED_SAND, Material.SANDSTONE, Material.RED_SANDSTONE,
    Material.DIRT, Material.GRASS_BLOCK, Material.COARSE_DIRT, Material.PODZOL, Material.MYCELIUM, Material.ROOTED_DIRT, Material.MUD,
    Material.MOSS_BLOCK, Material.INFESTED_STONE, Material.INFESTED_DEEPSLATE,
    Material.COAL_ORE, Material.IRON_ORE, Material.COPPER_ORE, Material.GOLD_ORE, Material.REDSTONE_ORE, Material.LAPIS_ORE,
    Material.EMERALD_ORE, Material.DIAMOND_ORE, Material.DEEPSLATE_COAL_ORE, Material.DEEPSLATE_IRON_ORE, Material.DEEPSLATE_COPPER_ORE,
    Material.DEEPSLATE_GOLD_ORE, Material.DEEPSLATE_REDSTONE_ORE, Material.DEEPSLATE_LAPIS_ORE, Material.DEEPSLATE_EMERALD_ORE,
    Material.DEEPSLATE_DIAMOND_ORE,
)

/** What else is found below the ground without anybody having been there. */
private val wild: Set<Material> = rock + setOf(
    Material.AIR, Material.CAVE_AIR, Material.WATER, Material.LAVA, Material.BUBBLE_COLUMN, Material.SEAGRASS, Material.TALL_SEAGRASS,
    Material.KELP, Material.KELP_PLANT, Material.OBSIDIAN, Material.MAGMA_BLOCK, Material.BEDROCK, Material.SMOOTH_BASALT,
    Material.GLOW_LICHEN, Material.POINTED_DRIPSTONE, Material.VINE, Material.CAVE_VINES, Material.CAVE_VINES_PLANT, Material.HANGING_ROOTS,
    Material.SPORE_BLOSSOM, Material.MOSS_CARPET, Material.AZALEA, Material.FLOWERING_AZALEA, Material.BIG_DRIPLEAF,
    Material.BIG_DRIPLEAF_STEM, Material.SMALL_DRIPLEAF, Material.SHORT_GRASS, Material.TALL_GRASS, Material.SNOW, Material.BROWN_MUSHROOM,
    Material.RED_MUSHROOM, Material.SCULK, Material.SCULK_VEIN,
)

/** Geodes and sulfur caves are made of these, and players build with them too: they count as wild only when nothing else near them is a player's. */
private val doubtful: Set<Material> = setOf(
    Material.AMETHYST_BLOCK, Material.BUDDING_AMETHYST, Material.SMALL_AMETHYST_BUD, Material.MEDIUM_AMETHYST_BUD, Material.LARGE_AMETHYST_BUD,
    Material.AMETHYST_CLUSTER, Material.SULFUR, Material.POTENT_SULFUR, Material.SULFUR_SPIKE, Material.CINNABAR,
)

/**
 * What the game's generator puts on the land and into its waters, or what grows there by itself: near the ground the shaft comes close to it. What a
 * player can craft is not among it, nor cactus, sugar cane, bamboo and cocoa: that may be a farm from before the plugin was there. All of it counts
 * only where nobody is known to have planted it, see [Planted]; and so do the kinds in [PlacedLogs.hanging].
 */
private val growing: Set<Material> = Tag.SMALL_FLOWERS.values - setOf(Material.TORCHFLOWER, Material.GOLDEN_DANDELION, Material.WITHER_ROSE) +
    Tag.CORAL_BLOCKS.values + Tag.CORALS.values + Tag.WALL_CORALS.values + setOf(
        Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.PINK_PETALS, Material.WILDFLOWERS, Material.CACTUS_FLOWER,
        Material.BUSH, Material.FIREFLY_BUSH, Material.SWEET_BERRY_BUSH, Material.DEAD_BUSH, Material.RED_SHRUB, Material.FERN, Material.LARGE_FERN,
        Material.SHORT_DRY_GRASS, Material.TALL_DRY_GRASS, Material.PUMPKIN, Material.LILY_PAD,
        Material.SEA_PICKLE, Material.BROWN_MUSHROOM_BLOCK, Material.RED_MUSHROOM_BLOCK, Material.MUSHROOM_STEM,
        Material.MANGROVE_ROOTS, Material.MANGROVE_PROPAGULE, Material.PALE_MOSS_BLOCK, Material.BEE_NEST, Material.ICE, Material.POWDER_SNOW,
    )

/** What comes back by itself everywhere, and grown leaves: in the place of the shaft and its walls cobblestone may take the place of these. */
private val weeds: Set<Material> = setOf(
    Material.LEAF_LITTER, Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN, Material.SHORT_DRY_GRASS,
    Material.TALL_DRY_GRASS, Material.DEAD_BUSH, Material.KELP, Material.KELP_PLANT, Material.SEAGRASS, Material.TALL_SEAGRASS,
)

/** What [Planted] remembers when somebody puts it down, and with the logs what it remembers when a piston moves it. */
private val planted = growing + weeds + PlacedLogs.hanging + doubtful
private val moving = planted + Tag.OVERWORLD_NATURAL_LOGS.values

private val touching = (-1..1).flatMap { x -> (-1..1).flatMap { y -> (-1..1).map { z -> Triple(x, y, z) } } } - Triple(0, 0, 0)

/** So far around a [doubtful] block nothing may be a player's. */
private const val NEAR_DOUBTFUL = 10

/** Some trees that touch each other. */
private const val MOST_LOGS = 400

/** Whether [block] can be there without anybody having been there. The logs of trees that were found so far are in [trees]. */
private fun isWild(block: Block, trees: MutableSet<Block>): Boolean {
    val type = block.type
    return when {
        Tag.OVERWORLD_NATURAL_LOGS.isTagged(type) -> isOfTree(block, trees)
        type == Material.AMETHYST_BLOCK -> !isPlaced(block) && isOfGeode(block)
        type in planted -> !isPlaced(block)
        else -> type in wild || isGrownLeaf(block)
    }
}

/** In a geode amethyst lies between what it grows on, which nobody can carry away, and calcite that nobody has put there. */
private fun isOfGeode(block: Block): Boolean = (-2..2).any { x -> (-2..2).any { y -> (-2..2).any { z ->
    block.world.isChunkLoaded((block.x + x) shr 4, (block.z + z) shr 4) && block.getRelative(x, y, z).let { it.type == Material.CALCITE && it !in PlacedGround || it.type == Material.BUDDING_AMETHYST }
} } }

private fun isPlaced(block: Block) = block in Planted || block in PlacedLogs

/** Leaves that a player puts somewhere stay for ever, and the game marks them so. */
private fun isGrownLeaf(block: Block) = (block.blockData as? Leaves)?.isPersistent == false

/**
 * Whether [log] and all logs of its kind that hang together with it are a tree: with leaves that have grown, and nobody has put one of them there.
 * What cannot be looked at to its end is none.
 */
private fun isOfTree(log: Block, trees: MutableSet<Block>): Boolean {
    if (log in trees) return true
    var hasLeaves = false
    val logs = linkedSetOf(log)
    val next = ArrayDeque(logs)
    while (next.isNotEmpty()) {
        val from = next.removeLast()
        if (isPlaced(from) || logs.size > MOST_LOGS) return false
        for ((x, y, z) in touching) {
            val block = from.getRelative(x, y, z)
            // It may reach further out than what is known to be loaded.
            if (!block.world.isChunkLoaded(block.x shr 4, block.z shr 4)) return false
            if (isGrownLeaf(block)) hasLeaves = true
            if (block.type == log.type && logs.add(block)) next += block
        }
    }
    if (hasLeaves) trees += logs
    return hasLeaves
}

/**
 * The shaft below the mine at [site]. Depth 1 is the layer below its floor. Three layers are dug out, and of every fourth one only the way of the
 * ladder: so nobody can fall further than to the next floor. Everything is read from the world, but for what [opened], [ladders], [torches] and
 * the marks of its own cobblestone say; they are in the data of the chunks. It never leaves the box of the mine; its [tunnels] do. [mines] are all
 * mines of all colonies, this one too. Server thread only.
 */
internal class Shaft(val world: World, val site: Site, private val mines: () -> List<Building> = { emptyList() }) {
    private val floor = site.corner.y
    private val columns = cells(0).map { it.x to it.z }.toSet()
    private val walled = (cells(0) + walls(0)).map { it.x to it.z }.toSet()

    /** The deepest layer in which something was dug. */
    var opened: Int by Number(0)

    /** The deepest layers that had a ladder, and a torch. The first one costs nothing; so nobody can take it again and again. */
    var ladders: Int by Number(1)
    var torches: Int by Number(2)

    fun at(cell: Cell): Block = world.blockAt(site.at(cell))

    /** The nine blocks of the shaft at [depth], the ladder first. */
    fun layer(depth: Int): List<Block> = listOf(ladder(depth)) + rest(depth)
    fun rest(depth: Int): List<Block> = cells(depth) - ladder(depth)
    fun ladder(depth: Int): Block = at(LADDER.copy(y = -depth))

    /** The wall behind the ladder. */
    fun holder(depth: Int): Block = at(LADDER.copy(y = -depth, z = LADDER.z - 1))
    fun torch(depth: Int): Block = at(Cell(LAST, -depth, LAST))

    /** What touches the layer from the sides. */
    fun walls(depth: Int): List<Block> = (FIRST..LAST).flatMap {
        listOf(Cell(it, -depth, FIRST - 1), Cell(it, -depth, LAST + 1), Cell(FIRST - 1, -depth, it), Cell(LAST + 1, -depth, it))
    }.map(::at)

    /** What of [walls] nobody has opened for a tunnel. */
    fun wholeWalls(depth: Int): List<Block> = walls(depth).filterNot { it in Dug }

    private fun cells(depth: Int): List<Block> = (FIRST..LAST).flatMap { z -> (FIRST..LAST).map { x -> at(Cell(x, -depth, z)) } }

    /** How deep it may get in a mine of this [level]: always to the layer above a floor, and never near the bottom of the world. */
    fun limit(level: Int): Int {
        val most = minOf(DEPTHS[level.coerceIn(1, DEPTHS.size) - 1], floor - world.minHeight - ABOVE_BOTTOM)
        return (most downTo 0).find { it % PERIOD == PERIOD - 1 } ?: 0
    }

    /** Water or lava in what is dug out. */
    fun flood(): Block? = (1..opened).firstNotNullOfOrNull { depth -> layer(depth).find { it.holdsLiquid() } }

    /** Whether somebody at [place] is in the shaft, below the floor of the mine, or in a tunnel. This is the one place that says who is in the mine. */
    fun holds(place: Location): Boolean = place.world == world &&
        (place.blockX to place.blockZ in columns && place.y < floor + 0.9 && place.y > floor - opened - 2 || tunnelAt(place) != null)

    // ---- Its tunnels

    /** The depths of the rooms from which tunnels go in a mine of this [level], as far as the shaft is dug. */
    fun rooms(level: Int = DEPTHS.size + 1): List<Int> {
        val opened = opened
        val all = (1..minOf(level, DEPTHS.size)).map(::limit).distinct()
        // The highest level has one more between the last two.
        val more = if (level <= DEPTHS.size || all.size < 2) null else (all[all.size - 2] + all.last()) / 2 / PERIOD * PERIOD + PERIOD - 1
        val sorted = (all + listOfNotNull(more)).filter { it in 1..opened }.sorted()
        return sorted.fold(emptyList()) { rooms, depth -> if (rooms.isEmpty() || depth - rooms.last() >= ROOMS_APART) rooms + depth else rooms }
    }

    fun tunnels(level: Int = DEPTHS.size + 1): List<Tunnel> = rooms(level).flatMap { depth -> Side.entries.map { Tunnel(this, depth, it) } }

    /** The tunnel that [place] is in, not the shaft. */
    fun tunnelAt(place: Location): Tunnel? {
        if (place.world != world || place.y >= floor || place.blockX to place.blockZ in columns) return null
        val block = place.clone().add(0.0, 0.1, 0.0).block
        return rooms().filter { floor - block.y in it - 2..it }.flatMap { depth -> Side.entries.map { Tunnel(this, depth, it) } }
            .find { tunnel -> tunnel.sliceOf(block)?.let { it <= tunnel.told.length + 1 } == true }
    }

    /** Dug out and no floor. */
    fun isRoom(block: Block): Boolean = block.x to block.z in columns && floor - block.y in 1..opened && !isFloor(floor - block.y)

    /** In the shaft or its walls, however deep. */
    fun isBelow(block: Block): Boolean = block.y < floor && block.x to block.z in walled

    /** It belongs to the shaft with its walls, or will be dug for a tunnel. */
    fun isPlanned(block: Block): Boolean = isBelow(block) || tunnels().any { it.sliceOf(block) != null }

    // ---- Other mines

    private fun others(): List<Shaft> = mines().filter { it.corner.world == site.corner.world && it.corner != site.corner }.map { Shaft(world, it.site, mines) }

    /** All that this shaft may take one day. */
    private val reach: Box get() = Box.of(cells(0) + cells(limit(DEPTHS.size)))

    /** The others whose tunnels could come near. What they have dug is in the chunk of their ladder. */
    private fun around(): List<Shaft> = others().filter { it.reach.gap(reach) <= 2 * (Tunnel.LONGEST + APART) }

    fun knowsOthers(): Boolean = around().all { world.isLoadedAround(it.ladder(0).x, it.ladder(0).z, 4) }

    /** What of another mine is less than [APART] blocks away from [place]. Only when it [knowsOthers]. */
    fun otherMineNear(place: Box, alsoShafts: Boolean = false): String? = when {
        alsoShafts && others().any { it.reach.gap(place) < APART } -> "the shaft of another mine is too close"
        around().any { other -> other.tunnels().any { tunnel -> tunnel.box?.let { it.gap(place) < APART } == true } } -> "a tunnel of another mine is too close"
        else -> null
    }

    fun layerNearTunnel(depth: Int): String? = otherMineNear(Box.of(layer(depth)))

    /** What a miner has put there, in this mine or another one: it is no sign of a player. */
    private fun isOfAMiner(block: Block): Boolean =
        isOwn(block) || block in Supports || isFixture(block) && others().any { it.isBelow(block) }

    /** On the ladder at [depth], with the eyes on it. */
    fun onLadder(depth: Double): Location = middle(site.at(LADDER)).apply { y = floor - depth }

    /** Before the gate. */
    val rim: BlockPosition = site.at(RIM)
    fun onRim(): Location = middle(rim)

    /** The gate, and the way through it: from before it to over the first ladder. */
    val gate: Block = at(Cell(RIM.x, RIM.y, RIM.z + 1))
    val doorstep: List<Block> = listOf(at(RIM), gate, at(Cell(RIM.x, RIM.y, RIM.z + 2)))

    /** Whether [place] is on the way from there through the gate, or over the ladder, where nobody can stay. */
    fun isOnDoorstep(place: Location): Boolean {
        if (place.world != world || holds(place) || abs(place.y - rim.y) > 0.9) return false
        val (x, z) = gate.x - rim.x to gate.z - rim.z
        val (right, back) = place.x - rim.x - 0.5 to place.z - rim.z - 0.5
        return right * x + back * z in 0.1..2.5 && abs(right * z) + abs(back * x) < 0.4
    }

    private fun middle(place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5).apply {
        val back = site.look.turnedTo(Side.TOWARDS)
        direction = Vector(back.dx, 0, back.dz)
    }

    // ---- What a block is

    fun isRock(block: Block): Boolean = block.type in rock || isOwn(block)

    /**
     * Something of a player's, or of an old building, near [hole] below the floor of the mine: then the hole may be a room. A tunnel without any
     * such thing looks like a cave. Everything [around] must be loaded.
     */
    fun signOfPlayers(hole: Block, around: Int = AROUND, down: Int = UP_AND_DOWN, up: Int = UP_AND_DOWN): Block? {
        val trees = HashSet<Block>()
        val unsure = ArrayList<Block>()
        signIn(hole.x - around..hole.x + around, hole.y - down..hole.y + up, hole.z - around..hole.z + around, trees, unsure)?.let { return it }
        if (unsure.isEmpty()) return null
        // The room that they belong to may reach further than what was looked at.
        fun wide(of: (Block) -> Int) = unsure.minOf(of) - NEAR_DOUBTFUL..unsure.maxOf(of) + NEAR_DOUBTFUL
        val (xs, zs) = wide { it.x } to wide { it.z }
        fun chunks(of: IntRange) = (of.first shr 4)..(of.last shr 4)
        if (chunks(xs).any { x -> chunks(zs).any { z -> !world.isChunkLoaded(x, z) } }) return unsure.first()
        return signIn(xs, wide { it.y }, zs, trees, ArrayList())
    }

    /** The first sign of a player there, below the floor of the mine. What is [doubtful] and no sign by itself goes into [unsure]. */
    private fun signIn(xs: IntRange, ys: IntRange, zs: IntRange, trees: MutableSet<Block>, unsure: MutableList<Block>): Block? {
        val top = minOf(ys.last, floor - 1)
        val bottom = maxOf(ys.first, world.minHeight)
        for (x in xs) for (z in zs) {
            // What is dug out was looked at before, and below it only its own cobblestone is no sign.
            val from = if (x to z in walled) minOf(top, floor - opened - 1) else top
            for (y in bottom..from) world.getBlockAt(x, y, z).let {
                if (!isWild(it, trees) && !isOfAMiner(it)) return it
                if (it.type in doubtful) unsure += it
            }
        }
        return null
    }

    /**
     * Whether cobblestone may take the place of [block], when nothing around it is a sign of a player. Flowers, bushes, pumpkins and the like stay,
     * also where they have grown: somebody may have planted them before the plugin knew of it.
     */
    fun mayGiveWay(block: Block): Boolean = when {
        block.type in weeds -> isWild(block, HashSet())
        block.type in growing -> false
        else -> block.isReplaceable || isGrownLeaf(block)
    }

    // ---- Its own cobblestone

    private fun isOwn(block: Block) = block.type == Material.COBBLESTONE && block in OwnStones

    /** One of three numbers in the chunk of the ladder, which is saved together with the shaft. */
    private inner class Number(private val index: Int) {
        private val data get() = ladder(0).chunk.persistentDataContainer
        private val key = site.at(LADDER).let { NamespacedKey("graycolonycraft", "shaft_${it.x}_${it.y}_${it.z}") }
        private fun all() = data.get(key, PersistentDataType.INTEGER_ARRAY)?.takeIf { it.size == 3 }?.copyOf() ?: IntArray(3)

        operator fun getValue(shaft: Any?, property: Any?): Int = all()[index]
        operator fun setValue(shaft: Any?, property: Any?, value: Int) =
            data.set(key, PersistentDataType.INTEGER_ARRAY, all().also { it[index] = value })
    }

    companion object {
        // In the design of the mine, at every level.
        private val FIRST = MINE_SHAFT.minOf { it.x }
        private val LAST = MINE_SHAFT.maxOf { it.x }
        private val LADDER = MINE_LADDER
        private val RIM = Cell(4, 1, 1)
        val MIDDLE = (FIRST + LAST) / 2

        /** So much rock stays between two mines, and so many layers are between two rooms with tunnels. */
        private const val APART = 5
        private const val ROOMS_APART = 8

        /** Every fourth layer is a floor. */
        const val PERIOD = 4

        /** By the level of the mine. At the highest one only the bottom of the world ends it. */
        private val DEPTHS = listOf(23, 47, 79, 511)

        /** Bedrock reaches 5 blocks up. */
        private const val ABOVE_BOTTOM = 6

        /** So far around a hole [signOfPlayers] looks. */
        const val AROUND = 10
        private const val UP_AND_DOWN = 6

        fun isFloor(depth: Int) = depth % PERIOD == 0

        /** A whole block that keeps water, and people, where they are. */
        fun isWall(block: Block) = block.type.isOccluding && !block.holdsLiquid()

        /** Null: [block] is tight and stays where it is. Otherwise the place to close first: its own, or the one right under the sand that would fall. */
        fun holeAt(block: Block): Block? {
            var under = block
            while (isWall(under) && under.type.hasGravity() && under.y > under.world.minHeight) under = under.getRelative(0, -1, 0)
            return under.takeUnless(::isWall)
        }

        /** What may hang in a room. */
        fun isFixture(block: Block) = block.type == Material.WALL_TORCH || block.type == Material.TORCH || Tag.CLIMBABLE.isTagged(block.type)
    }
}

/** Places in the data of the chunks, under a [name] that worlds hold: never change one. */
internal abstract class Marks(name: String) {
    private val key = NamespacedKey("graycolonycraft", name)

    private fun numberOf(block: Block) = (block.x and 15) or ((block.z and 15) shl 4) or (block.y shl 8)

    private fun at(block: Block) = block.chunk.persistentDataContainer.get(key, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0)

    operator fun contains(block: Block): Boolean = numberOf(block) in at(block)

    fun all(chunk: Chunk): List<Block> = (chunk.persistentDataContainer.get(key, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0))
        .map { chunk.getBlock(it and 15, it shr 8, it shr 4 and 15) }

    fun add(block: Block) {
        if (block !in this) store(block, at(block) + numberOf(block))
    }

    fun remove(block: Block) {
        if (block in this) store(block, at(block).filter { it != numberOf(block) }.toIntArray())
    }

    private fun store(block: Block, now: IntArray) {
        val data = block.chunk.persistentDataContainer
        if (now.isEmpty()) data.remove(key) else data.set(key, PersistentDataType.INTEGER_ARRAY, now)
    }
}

/** Where somebody has put down something of the kinds that grow by themselves, also when a piston has moved it. It knows nothing of what is from before. */
internal object Planted : Marks("mine_planted"), Listener {
    /** What was put down in this tick. The event of a block that is replaced meanwhile may still run, and says nothing of the new one. */
    private val fresh = HashMap<Block, Int>()

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        if (event.blockPlaced.type !in planted) return
        fresh.values.removeIf { it != Bukkit.getCurrentTick() }
        fresh[event.blockPlaced] = Bukkit.getCurrentTick()
        add(event.blockPlaced)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        if (event.block.type in moving && fresh[event.block] != Bukkit.getCurrentTick()) remove(event.block)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = moved(event.blocks, event.direction)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = moved(event.blocks, event.direction)

    /** On both sides along [way], so that it does not matter which of them the event means. A mark where nothing such stands says nothing. */
    private fun moved(blocks: List<Block>, way: BlockFace) = blocks.filter { it.type in moving && isPlaced(it) }.forEach { block ->
        listOf(block.getRelative(way), block.getRelative(way.oppositeFace)).forEach(::add)
    }
}

/** Where miners have put cobblestone. Only that they may take away again. */
internal object OwnStones : OwnBlocks("mine_cobblestone", { it == Material.COBBLESTONE })

/**
 * Where miners have put blocks of the kinds that [isKind] says, in the data of the chunks. As soon as such a block comes to be there in any other
 * way that the game tells of, by a player, a piston or water and lava, the place is not theirs any more.
 */
internal abstract class OwnBlocks(name: String, private val isKind: (Material) -> Boolean) : Marks(name), Listener {
    /** The miner's own block is added after its event. Other kinds of blocks are not looked at: that would load the chunk for each of them. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) = changed(event.blockPlaced)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) = changed(event.block)

    /** Water and lava. The block is not there yet. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockFormEvent) {
        if (isKind(event.newState.type)) remove(event.block)
    }

    private fun changed(block: Block) {
        if (isKind(block.type)) remove(block)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = moved(event.blocks, event.direction)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = moved(event.blocks, event.direction)

    /** Both sides along [way], so that it does not matter which of them the event means. */
    private fun moved(blocks: List<Block>, way: BlockFace) = blocks.filter { isKind(it.type) }.forEach { block ->
        listOf(block, block.getRelative(way), block.getRelative(way.oppositeFace)).forEach(::remove)
    }
}
