package graycolonycraft.colony

import graycolonycraft.building.Blueprint
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/** A block in a world. [world] is the world's key, such as `minecraft:overworld`. */
data class BlockPosition(val world: String, val x: Int, val y: Int, val z: Int)

/** [createdAt] is stored in whole milliseconds. */
data class Colony(
    val id: UUID,
    val owner: UUID,
    val name: String,
    val centre: BlockPosition,
    /**
     * How large its land is: the highest level of its Town Hall that was finished and for which there was room, see [Claim.radiusAt]. It never goes
     * down. The level of the Town Hall itself is [ColonyService.hallLevelOf].
     */
    val level: Int,
    val createdAt: Instant,
    /** The id of the [graycolonycraft.building.Style] in which its owner is offered new buildings. Ask [ColonyService.styleOf]: this may be older. */
    val style: String = Blueprint.STYLE,
    /** What its Guard Towers have added around the square. It stays when a tower goes, and when the square has grown over it. */
    val won: WonLand = WonLand.NONE,
) {
    val claim: Claim = claimAt(level)

    /** Its land when the square has the size of this [level]. */
    fun claimAt(level: Int) = Claim(centre.world, centre.x shr 4, centre.z shr 4, Claim.radiusAt(level), won)
}

/** All blocks with x in [xs] and z in [zs]. */
internal data class Square(val xs: IntRange, val zs: IntRange) {
    /**
     * How many blocks lie between the edges, 0 when they touch or overlap. Along x and along z, and the larger number counts, so also from corner to
     * corner: who goes that far in one direction is there. Two that are far enough apart by this can both grow to the last size.
     */
    fun distanceTo(other: Square): Int = maxOf(between(xs, other.xs), between(zs, other.zs), 0)

    private fun between(one: IntRange, other: IntRange) = max(other.first - one.last, one.first - other.last) - 1
}

/** A chunk of a world that is known from elsewhere. */
data class LandChunk(val x: Int, val z: Int) {
    internal val beside: List<LandChunk> get() = listOf(LandChunk(x + 1, z), LandChunk(x - 1, z), LandChunk(x, z + 1), LandChunk(x, z - 1))
}

/** A set of chunks that does not change. Whether one is in it is asked for many blocks in every tick, so that makes no object and looks at a few numbers only. */
class WonLand(chunks: Collection<LandChunk>) {
    val chunks: Set<LandChunk> = chunks.toSet()
    private val sorted = LongArray(this.chunks.size).also { keys -> this.chunks.forEachIndexed { i, it -> keys[i] = keyOf(it.x, it.z) } }.apply { sort() }

    // Nearly everything that is asked for lies outside of these. Without any chunk nothing lies within them.
    private val west = chunks.minOfOrNull { it.x } ?: 1
    private val east = chunks.maxOfOrNull { it.x } ?: 0
    private val north = chunks.minOfOrNull { it.z } ?: 1
    private val south = chunks.maxOfOrNull { it.z } ?: 0

    fun contains(x: Int, z: Int): Boolean = x in west..east && z in north..south && sorted.binarySearch(keyOf(x, z)) >= 0

    operator fun plus(more: Collection<LandChunk>) = if (chunks.containsAll(more)) this else WonLand(chunks + more)

    override fun equals(other: Any?) = other is WonLand && sorted.contentEquals(other.sorted)
    override fun hashCode() = sorted.contentHashCode()
    override fun toString() = "WonLand($chunks)"

    companion object {
        val NONE = WonLand(emptyList())

        private fun keyOf(x: Int, z: Int) = (x.toLong() shl 32) or (z.toLong() and 0xffffffffL)
    }
}

/** The chunks with x in [xs] and z in [zs]: what one tower adds to the land when nothing is in the way. */
data class TowerLand(val xs: IntRange, val zs: IntRange) {
    internal val chunks: List<LandChunk> get() = xs.flatMap { x -> zs.map { z -> LandChunk(x, z) } }

    companion object {
        /** So many chunks it reaches from those of the tower, at the levels 1 to 5. */
        private val REACHES = listOf(1, 1, 2, 2, 3)

        /** That of a tower at [level] whose walls stand on the blocks with x in [xs] and z in [zs]. */
        fun around(xs: IntRange, zs: IntRange, level: Int): TowerLand {
            val reach = REACHES[level.coerceIn(1, REACHES.size) - 1]
            fun chunks(blocks: IntRange) = (blocks.first shr 4) - reach..(blocks.last shr 4) + reach
            return TowerLand(chunks(xs), chunks(zs))
        }
    }
}

/**
 * The land of a colony, from the bottom of the world to its top: the square of [side] x [side] chunks around the centre chunk, and what was [won] around it. So it
 * can have gaps, and corners that point inwards: that two places are in it says nothing about those between them.
 */
data class Claim(val world: String, val chunkX: Int, val chunkZ: Int, val radius: Int = radiusAt(1), val won: WonLand = WonLand.NONE) {
    val side: Int get() = 2 * radius + 1

    /** The length of an edge of the square in blocks. */
    val blocks: Int get() = 16 * side

    internal val square: Square get() = Square(blocksOf(chunkX), blocksOf(chunkZ))

    private fun blocksOf(chunk: Int) = (chunk - radius shl 4)..(chunk + radius shl 4) + 15

    private fun isInSquare(x: Int, z: Int) = abs(x - chunkX) <= radius && abs(z - chunkZ) <= radius

    /** What was won and is not in the square. */
    val outer: List<LandChunk> get() = won.chunks.filter { !isInSquare(it.x, it.z) }

    /** All of it, each chunk once. */
    fun chunks(): List<LandChunk> =
        (chunkX - radius..chunkX + radius).flatMap { x -> (chunkZ - radius..chunkZ + radius).map { z -> LandChunk(x, z) } } + outer

    fun containsChunk(x: Int, z: Int): Boolean = isInSquare(x, z) || won.contains(x, z)

    fun containsBlock(world: String, x: Int, z: Int): Boolean = containsChunk(x shr 4, z shr 4) && world == this.world

    /** Whether every block with x in [xs] and z in [zs] is in it. */
    fun containsAll(world: String, xs: IntRange, zs: IntRange): Boolean =
        world == this.world && ((xs.first shr 4)..(xs.last shr 4)).all { x -> ((zs.first shr 4)..(zs.last shr 4)).all { z -> containsChunk(x, z) } }

    fun overlaps(other: Claim): Boolean = world == other.world && (
        max(abs(chunkX - other.chunkX), abs(chunkZ - other.chunkZ)) <= radius + other.radius ||
            won.chunks.any { other.containsChunk(it.x, it.z) } || other.won.chunks.any { containsChunk(it.x, it.z) }
        )

    /** As [Square.distanceTo], from the nearest part of it. */
    internal fun distanceTo(square: Square): Int = minOf(
        this.square.distanceTo(square),
        outer.minOfOrNull { Square((it.x shl 4)..(it.x shl 4) + 15, (it.z shl 4)..(it.z shl 4) + 15).distanceTo(square) } ?: Int.MAX_VALUE,
    )

    /** How many blocks of the straight line between two places of it, [x], [z] and [toX], [toZ], lie outside. */
    internal fun outsideBetween(x: Int, z: Int, toX: Int, toZ: Int): Int {
        // Two places in a square have only the square between them.
        if (won === WonLand.NONE || isInSquare(x shr 4, z shr 4) && isInSquare(toX shr 4, toZ shr 4)) return 0
        val steps = max(abs(toX - x), abs(toZ - z))
        return (1..steps).count { i ->
            val (atX, atZ) = x + (toX - x).toLong() * i / steps to z + (toZ - z).toLong() * i / steps
            !containsChunk(atX.toInt() shr 4, atZ.toInt() shr 4)
        }
    }

    companion object {
        /** So many chunks it reaches from the centre chunk, at the levels 1 to 5. */
        private val RADII = listOf(5, 6, 7, 8, 10)

        /** The levels that land can have. */
        val LEVELS = 1..RADII.size

        /** A new colony needs so many blocks between its land and that of every other one. */
        const val APART = 200

        /** So many chunks beyond the square towers can win at most. */
        const val BEYOND = 3

        fun radiusAt(level: Int): Int = RADII[level.coerceIn(LEVELS) - 1]
    }
}

object ColonyName {
    const val RULE = "A colony name has 3 to 32 characters: letters A to Z, digits, spaces, - and _."

    // Plain ASCII, so that "the same name in other capitals" means the same here and in SQLite (NOCASE).
    private val allowed = Regex("[A-Za-z0-9 _-]{3,32}")

    /** The name to store: [typed] without outer or repeated spaces. Null when it breaks the [RULE]. */
    fun parse(typed: String): String? = typed.trim(' ').replace(Regex(" +"), " ").takeIf(allowed::matches)

    /** The name of a new colony of [player], with a number when it [isTaken]. The name of a player can have characters that are not allowed here. */
    fun ofPlayer(player: String, isTaken: (String) -> Boolean): String {
        val plain = player.replace(Regex("[^A-Za-z0-9 _-]"), "").take(16).trim()
        val name = if (plain.isEmpty()) "Colony" else "Colony of $plain"
        return generateSequence(2) { it + 1 }.map { "$name $it" }.let { sequenceOf(name) + it }.first { !isTaken(it) }
    }
}
