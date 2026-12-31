package graycolonycraft.colony

import graycolonycraft.building.Blueprint
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/** A block in a world. [world] is the world's key, such as `minecraft:overworld`. */
data class BlockPosition(val world: String, val x: Int, val y: Int, val z: Int)

/** [createdAt] is stored in whole milliseconds. */
data class Colony(
    val id: UUID,
    val owner: UUID,
    val name: String,
    val centre: BlockPosition,
    val level: Int,
    val createdAt: Instant,
    /** The id of the [graycolonycraft.building.Style] in which its owner is offered new buildings. Ask [ColonyService.styleOf]: this may be older. */
    val style: String = Blueprint.STYLE,
) {
    val claim: Claim
        get() = Claim(centre.world, centre.x shr 4, centre.z shr 4)
}

/** The square of [SIDE] x [SIDE] chunks around the centre chunk, from the bottom of the world to its top. */
data class Claim(val world: String, val chunkX: Int, val chunkZ: Int) {
    fun containsBlock(world: String, x: Int, z: Int): Boolean =
        world == this.world && abs((x shr 4) - chunkX) <= RADIUS && abs((z shr 4) - chunkZ) <= RADIUS

    fun overlaps(other: Claim): Boolean =
        world == other.world && abs(chunkX - other.chunkX) < SIDE && abs(chunkZ - other.chunkZ) < SIDE

    companion object {
        const val RADIUS = 5
        const val SIDE = 2 * RADIUS + 1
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
