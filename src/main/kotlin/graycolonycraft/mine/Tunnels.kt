package graycolonycraft.mine

import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Side
import graycolonycraft.building.describe
import graycolonycraft.building.hangsOn
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.loosened
import graycolonycraft.building.place
import graycolonycraft.building.singleOf
import graycolonycraft.building.withArticle
import graycolonycraft.colony.Claim
import graycolonycraft.lumber.isLoadedAround
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.persistence.PersistentDataType
import kotlin.math.abs

private val faces = listOf(BlockFace.UP, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.DOWN)

/** Cells of tunnels that a miner has opened. What stands there now is not of nature any more. */
internal object Dug : Marks("mine_dug")

/** Where a miner has taken something out of a wall or a ceiling, and has not closed it yet. */
internal object Holes : Marks("mine_holes")

/** Fences, slabs and torches that miners have put into their tunnels. As soon as somebody else puts one there it is his. */
internal object Supports : OwnBlocks("mine_supports", { it == Material.WALL_TORCH || it.name.endsWith("_FENCE") || it.name.endsWith("_SLAB") })

/** Blocks from the first to the last along each axis. */
internal class Box(private val xs: IntRange, private val ys: IntRange, private val zs: IntRange) {
    /** So many blocks are between the two. Below 0: they overlap. */
    fun gap(other: Box): Int = maxOf(gap(xs, other.xs), gap(ys, other.ys), gap(zs, other.zs))

    private fun gap(one: IntRange, two: IntRange) = maxOf(two.first - one.last, one.first - two.last) - 1

    companion object {
        fun of(blocks: List<Block>) =
            Box(blocks.minOf { it.x }..blocks.maxOf { it.x }, blocks.minOf { it.y }..blocks.maxOf { it.y }, blocks.minOf { it.z }..blocks.maxOf { it.z })
    }
}

/**
 * One of the four tunnels out of the room whose lowest layer is [depth], to one [side] of the [shaft]. A place in it is said by the slice, 1 to
 * [LONGEST], how far it is from the middle to the right, -1 to 1, and the height above its floor, 0 to 2. How long it is and why it ended is in the
 * data of the chunk of the ladder, all else in the chunk where it is. Server thread only.
 */
internal class Tunnel(val shaft: Shaft, val depth: Int, val side: Side) {
    private val across = Side.entries[(side.ordinal + 1) % 4]
    val key = "$depth ${side.ordinal}"

    /** As in "north". */
    val way: String get() = shaft.site.look.turnedTo(side).name.lowercase()

    fun at(a: Int, b: Int, h: Int): Block =
        shaft.at(Cell(Shaft.MIDDLE + side.dx * (a + 1) + across.dx * b, h - depth, Shaft.MIDDLE + side.dz * (a + 1) + across.dz * b))

    /** The slice of [block], how far it is from the middle, and its height, also outside. */
    private fun placeOf(block: Block): Triple<Int, Int, Int> {
        val middle = at(-1, 0, 0)
        val (ahead, right) = listOf(side, across).map { shaft.site.look.turnedTo(it) }.map { (block.x - middle.x) * it.dx + (block.z - middle.z) * it.dz }
        return Triple(ahead - 1, right, block.y - middle.y)
    }

    /** The slice that [block] is in, however long this tunnel is now. Null: none. */
    fun sliceOf(block: Block): Int? = placeOf(block).let { (a, b, h) -> a.takeIf { a in 1..LONGEST && b in -1..1 && h in 0..2 } }

    /** The first slice leaves the two columns that hold the ladder and the torch of the room. */
    private fun stays(a: Int, b: Int) = a == 1 && (side == Side.TOWARDS && b == 0 || side == Side.AWAY && across.dx * b == 1)

    private fun slice(a: Int): List<Triple<Int, Int, Int>> = (2 downTo 0).flatMap { h -> (-1..1).map { Triple(a, it, h) } }

    /** What is dug out in the slice [a], from the top down. */
    fun cells(a: Int): List<Block> = slice(a).filterNot { (_, b) -> stays(a, b) }.map { (_, b, h) -> at(a, b, h) }

    fun ceiling(a: Int): List<Block> = (-1..1).map { at(a, it, 3) }

    /** What touches the slice [a] from all sides but the one behind it. */
    private fun walls(a: Int): List<Block> = (0..2).flatMap { listOf(at(a, -2, it), at(a, 2, it)) } + (-1..1).map { at(a, it, -1) } + ceiling(a) +
        slice(a).filter { (_, b) -> stays(a, b) }.map { (_, b, h) -> at(a, b, h) } + slice(a + 1).map { (_, b, h) -> at(a + 1, b, h) }

    /** From the ladder over the middle of the room to the last slice, block by block; behind the ladder around the column that holds it. */
    val path: List<Block> by lazy {
        val around = if (side == Side.TOWARDS) listOf(at(0, 1, 0), at(1, 1, 0), at(2, 1, 0)) else listOf(at(0, 0, 0), at(1, 0, 0))
        val start = listOf(shaft.ladder(depth), at(-1, 0, 0)) + if (side == Side.TOWARDS) listOf(at(-1, 1, 0)) else emptyList()
        start + around + (2..LONGEST).map { at(it, 0, 0) }
    }

    /** Where in the [path] somebody stands in the slice [a], 0: in the room. */
    fun stepOf(a: Int): Int = if (side != Side.TOWARDS) a + 2 else if (a < 2) a + 3 else a + 4

    // ---- What is remembered

    private val data get() = shaft.ladder(0).chunk.persistentDataContainer
    private val name get() = shaft.ladder(0).let { NamespacedKey("graycolonycraft", "tunnel_${it.x}_${it.y}_${it.z}_${depth}_${side.ordinal}") }

    /** So many slices are dug out. [endedAt] is the level of the mine at which it ended, 0: it has not. [isShut]: its end needs nothing more. */
    data class Told(val length: Int = 0, val endedAt: Int = 0, val isShut: Boolean = false, val why: String = "") {
        val isFinished: Boolean get() = length >= LONGEST

        /** It has ended before its full length, for a mine of this [level]. */
        fun hasEnded(level: Int) = !isFinished && endedAt >= level

        /** Nothing more is dug in a mine of this [level]. */
        fun isOver(level: Int) = isFinished || hasEnded(level)

        /** When it is over: its end needs nothing more either. */
        val isClosed: Boolean get() = isFinished || isShut
    }

    var told: Told
        get() = data.get(name, PersistentDataType.STRING)?.split(";", limit = 4)?.takeIf { it.size == 4 }
            ?.let { (length, level, shut, why) -> Told(length.toInt(), level.toInt(), shut == "1", why) } ?: Told()
        set(it) = data.set(name, PersistentDataType.STRING, "${it.length};${it.endedAt};${if (it.isShut) 1 else 0};${it.why}")

    /** With the slice at which it works. Null: nothing is dug yet. */
    val box: Box?
        get() = told.length.let { length -> if (length == 0 && cells(1).none { it in Dug }) null else Box.of(listOf(at(1, -1, 0), at(minOf(length + 1, LONGEST), 1, 2))) }

    /**
     * The chunks out there are saved at another moment than the one of the ladder. After a crash rock may be back where it was dug out: then it begins
     * again there.
     */
    fun checkLength() {
        val now = told
        val back = (1..now.length).find { a -> cells(a).any { shaft.isRock(it) && it !in Dug } } ?: return
        told = Told(back - 1)
    }

    // ---- Whether it goes on

    /** Whether all is loaded that is looked at for the slice [a], and on the way there. */
    fun isLoaded(a: Int): Boolean = ((0..a step 8) + a).all { far -> at(far, 0, 0).let { it.world.isLoadedAround(it.x, it.z, AROUND + 4) } } && shaft.knowsOthers()

    /** Why the slice [a] is not dug at all, whatever its own blocks are. Looks far around: once for each slice. */
    fun whyNotAt(a: Int, claim: Claim, buildings: List<Building>): String? {
        val world = shaft.world
        // So far ore is taken around it, and cobblestone put there.
        val columns = (a - ORE..a + ORE).flatMap { far -> (-1 - ORE..1 + ORE).map { at(far, it, HIGHEST) } }
        if (columns.any { !claim.containsBlock(world.key.toString(), it.x, it.z) }) return "the land of the colony ends there"
        val touched = Box.of(columns + at(a, 0, -ORE))
        columns.find { !shaft.isBelow(it) && groundOver(it) - it.y < GROUND }?.let { return "less than $GROUND blocks of ground are left above it at ${it.x}, ${it.z}" }
        for (building in buildings) {
            if (building.corner == shaft.site.corner || building.corner.world != world.key.toString()) continue
            val design = building.design ?: return "there is a building nearby that this version of the plugin does not know"
            val ends = listOf(Cell(0, 0, 0), Cell(design.width - 1, design.height - 1, design.depth - 1)).map { building.site.at(it) }
            val box = Box.of(ends.map { world.getBlockAt(it.x, it.y, it.z) })
            if (box.gap(touched) < GROUND) return "the ${design.title} is less than $GROUND blocks away"
        }
        shaft.otherMineNear(touched, alsoShafts = true)?.let { return it }
        val near = (0..4).flatMap { far -> (-4..4).flatMap { b -> (-3..5).map { at(a + far, b, it) } } }
        near.find { it.type == Material.LAVA }?.let { return "${it.describe()} would set the wood on fire" }
        return shaft.signOfPlayers(at(a, 0, 0), AROUND, GROUND, HIGHEST + GROUND)?.let { "${it.describe()} is nearby and may belong to somebody" }
    }

    /** The top of the ground there, without what grows, what is built and what somebody has filled in. */
    private fun groundOver(column: Block): Int {
        val top = column.world.getHighestBlockYAt(column.x, column.z, HeightMap.OCEAN_FLOOR)
        return (top downTo column.y).find { y -> column.world.getBlockAt(column.x, y, column.z).let { shaft.isRock(it) && it !in PlacedGround } } ?: column.y
    }

    /** What is open beside the slice [a], or in it, and the miner has not opened it. */
    fun hole(a: Int): Block? {
        val roof = ceiling(a).toSet()
        return (walls(a) + cells(a)).filterNot(::isOpened).firstNotNullOfOrNull { block ->
            // Sand above is changed for cobblestone before anything goes under it.
            if (block in roof) block.takeUnless(Shaft::isWall) else Shaft.holeAt(block)?.takeUnless(::isOpened)
        }
    }

    /** The miner has opened it, and it is dry. A support may stand there. */
    private fun isOpened(block: Block) = !block.holdsLiquid() && !Shaft.isWall(block) && (block in Dug || block in Holes || shaft.isRoom(block))

    /** Water or lava in it. */
    fun flood(): Block? = (1..minOf(told.length + 1, LONGEST)).firstNotNullOfOrNull { a -> cells(a).find { it in Dug && it.holdsLiquid() } }

    /** What is still to be dug in the slice [a]. */
    fun rest(a: Int): Block? = cells(a).find { !isOpened(it) }

    /**
     * Why the miner must not take [block] away, whatever it is there for. This is the one place that decides it for tunnels: ask it at each look and
     * right before the event. With [isClosedAtOnce] cobblestone comes there in the same tick, so that nothing falls.
     */
    fun whyNotOpen(block: Block, claim: Claim, isClosedAtOnce: Boolean = false): String? {
        if (!block.world.isLoadedAround(block.x, block.z, 2)) return "the land there is not loaded"
        if (!claim.containsBlock(block.world.key.toString(), block.x, block.z)) return "the land of the colony ends there"
        val hasFallenIn = block in Dug && block.type.hasGravity()
        if (!shaft.isRock(block) || block in PlacedGround || block in Dug && !hasFallenIn) return "${block.describe()} is in the way and may belong to somebody"
        for (face in faces) {
            val next = block.getRelative(face)
            if (isOpened(next)) continue
            if (!Shaft.isWall(next)) return next.open()
            if (face == BlockFace.UP && next.type.hasGravity() && !isClosedAtOnce) return "${next.describe()} would fall"
        }
        block.loosened { false }.firstOrNull()?.let { return "${it.describe()} would come loose" }
        return block.hangsOn()?.let { "${withArticle(singleOf(it.type.key.key))} hangs on ${block.describe()}" }
    }

    /** The next ore that hangs together with the walls of the slice [a], at most [ORE] blocks behind them, and may go. */
    fun ore(a: Int, claim: Claim): Block? = (walls(a) + holes().flatMap { hole -> faces.map(hole::getRelative) }).distinct().find { block ->
        block.type.name.endsWith("_ORE") && isBeside(block, a - ORE..a + ORE) && !shaft.isPlanned(block) && whyNotOpen(block, claim) == null
    }

    private fun isBeside(block: Block, slices: IntRange) = placeOf(block).let { (a, b, h) -> a in slices && abs(b) <= 1 + ORE && h in -ORE..HIGHEST }

    /** Opened in its walls and not closed yet, the farthest first. */
    fun holes(): List<Block> {
        val chunks = (0..LONGEST + ORE step 8).flatMap { a -> listOf(-1 - ORE, 1 + ORE).map { at(a, it, 0) } }.map { (it.x shr 4) to (it.z shr 4) }.distinct()
        return chunks.filter { (x, z) -> shaft.world.isChunkLoaded(x, z) }.flatMap { (x, z) -> Holes.all(shaft.world.getChunkAt(x, z)) }
            .filter { isBeside(it, 1 - ORE..LONGEST + ORE) }.sortedByDescending { placeOf(it).let { (_, b, h) -> abs(b) + abs(h - 1) } }
    }

    /**
     * The miner has opened something that is not closed or finished yet: a hole in the walls, or cells of the slice after the last finished one.
     * Then it comes back before anything else, whatever it lacks and also when the tunnel has ended.
     */
    fun isOpen(): Boolean = openCells().isNotEmpty() || holes().isNotEmpty()

    fun openCells(): List<Block> = if (told.isFinished) emptyList() else cells(told.length + 1).filter { it in Dug && it.isReplaceable }

    /** From which slice [hole] is reached. */
    fun sliceBeside(hole: Block): Int = placeOf(hole).first.coerceIn(1, minOf(told.length + 1, LONGEST))

    // ---- Its supports

    /** One piece of a support. [b] is on which side it is, 0: in the middle. */
    inner class Piece(val block: Block, val a: Int, val b: Int, val item: String) {
        /** To the wall beside it. */
        val wall: Side get() = if (b == 1) across else Side.entries[(across.ordinal + 2) % 4]
        val behind: Block get() = at(a, 2 * b, 1)
    }

    /** The support at the end of every fourth slice, two posts and a beam, and a torch on the wall before it. */
    private fun support(number: Int): List<Piece> {
        val a = number * EVERY
        val torch = listOf(1, -1).map { Piece(at(a - 1, it, 1), a - 1, it, TORCH) }
        return listOf(-1, 1).flatMap { b -> (0..1).map { h -> Piece(at(a, b, h), a, b, FENCE) } } + listOf(-1, 1, 0).map { Piece(at(a, it, 2), a, it, SLAB) } +
            (torch.find { !it.block.isEmpty } ?: torch.find { Shaft.isWall(it.behind) } ?: torch.first())
    }

    /** What is missing in the supports of what is dug: not there yet, or gone. */
    fun lacking(): List<Piece> = (1..told.length / EVERY).flatMap(::support)
        .filter { it.block.isEmpty && it.block in Dug && (it.item != TORCH || Shaft.isWall(it.behind)) }

    companion object {
        const val LONGEST = 24

        /** A support comes after so many slices, and is made of this. */
        const val EVERY = 4
        const val FENCE = "oak_fence"
        const val SLAB = "oak_slab"
        const val TORCH = "torch"
        val SUPPORT = mapOf(FENCE to 4, SLAB to 3, TORCH to 1)

        /** So far behind the walls ore is taken. */
        private const val ORE = 3

        /** The highest place that is ever touched, above the floor of the tunnel. */
        private const val HIGHEST = 2 + ORE

        /** So much ground stays above that, and so far away buildings and signs of players are. */
        private const val GROUND = 10

        /** That from the sides of the tunnel. */
        private const val AROUND = 12
    }
}

/** As in "there is a hole at 1, 2, 3". */
internal fun Block.open(): String = "there is ${if (isEmpty) "a hole at ${place()}" else describe()}"

/** Looks from [from] to this place. */
internal fun Location.lookingFrom(from: Location): Location = apply {
    val way = toVector().subtract(from.toVector()).setY(0)
    if (way.lengthSquared() > 0.0001) direction = way
}
