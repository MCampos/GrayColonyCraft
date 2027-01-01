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
) {
    val claim: Claim
        get() = claimAt(level)

    /** Its land when it has the size of this [level]. */
    fun claimAt(level: Int) = Claim(centre.world, centre.x shr 4, centre.z shr 4, Claim.radiusAt(level))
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

/** The square of [side] x [side] chunks around the centre chunk, from the bottom of the world to its top. */
data class Claim(val world: String, val chunkX: Int, val chunkZ: Int, val radius: Int = radiusAt(1)) {
    val side: Int get() = 2 * radius + 1

    /** The length of an edge in blocks. */
    val blocks: Int get() = 16 * side

    internal val square: Square get() = Square(blocksOf(chunkX), blocksOf(chunkZ))

    private fun blocksOf(chunk: Int) = (chunk - radius shl 4)..(chunk + radius shl 4) + 15

    fun containsBlock(world: String, x: Int, z: Int): Boolean =
        world == this.world && abs((x shr 4) - chunkX) <= radius && abs((z shr 4) - chunkZ) <= radius

    fun overlaps(other: Claim): Boolean =
        world == other.world && max(abs(chunkX - other.chunkX), abs(chunkZ - other.chunkZ)) <= radius + other.radius

    companion object {
        /** So many chunks it reaches from the centre chunk, at the levels 1 to 5. */
        private val RADII = listOf(5, 6, 7, 8, 10)

        /** The levels that land can have. */
        val LEVELS = 1..RADII.size

        /** A new colony needs so many blocks between its land and that of every other one. */
        const val APART = 200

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
