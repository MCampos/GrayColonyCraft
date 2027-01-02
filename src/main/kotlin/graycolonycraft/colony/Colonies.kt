package graycolonycraft.colony

import java.util.UUID
import kotlin.math.abs

/** Why a colony cannot be founded; each holds the colony that is in the way. */
sealed interface Refusal {
    val existing: Colony

    data class OwnerHasColony(override val existing: Colony) : Refusal
    data class NameTaken(override val existing: Colony) : Refusal

    /**
     * The land of the new colony would be only [distance] blocks from that of the nearest one. [blocks] to the [way], as in "north", it has room, also
     * from all others.
     */
    data class TooClose(override val existing: Colony, val distance: Int, val blocks: Int, val way: String) : Refusal
}

/** A set of colonies in memory and the rules between them. Not safe for use by several threads. */
class Colonies(initial: Collection<Colony>) {
    private val all = initial.toMutableList()

    fun all(): List<Colony> = all.toList()

    fun add(colony: Colony) {
        all += colony
    }

    /** Puts [colony] in the place of the one with the same id. */
    fun replace(colony: Colony) = all.replaceAll { if (it.id == colony.id) colony else it }

    fun ownedBy(owner: UUID): Colony? = all.find { it.owner == owner }

    /** The colony whose claim holds the block, at any height. */
    fun at(world: String, x: Int, z: Int): Colony? = all.find { it.claim.containsBlock(world, x, z) }

    /** What forbids [new] beside these colonies, or null. */
    fun refusalFor(new: Colony): Refusal? {
        ownedBy(new.owner)?.let { return Refusal.OwnerHasColony(it) }
        nameRefusalFor(new)?.let { return it }
        return tooClose(new)
    }

    private fun tooClose(new: Colony): Refusal.TooClose? {
        val others = all.filter { it.centre.world == new.centre.world }
        val land = new.claim
        val (nearest, distance) = others.map { it to it.claim.distanceTo(land.square) }.minByOrNull { it.second } ?: return null
        if (distance >= Claim.APART) return null
        // Land is made of whole chunks, so it has room from the edge of a chunk on.
        fun chunksTo(x: Int, z: Int) = generateSequence(1) { it + 1 }.first { far ->
            val there = land.copy(chunkX = land.chunkX + far * x, chunkZ = land.chunkZ + far * z).square
            others.all { it.claim.distanceTo(there) >= Claim.APART }
        }
        val (way, blocks) = listOf(
            "east" to 16 * chunksTo(1, 0) - (new.centre.x and 15), "west" to 16 * chunksTo(-1, 0) - 15 + (new.centre.x and 15),
            "south" to 16 * chunksTo(0, 1) - (new.centre.z and 15), "north" to 16 * chunksTo(0, -1) - 15 + (new.centre.z and 15),
        ).minBy { it.second }
        return Refusal.TooClose(nearest, distance, blocks, way)
    }

    /** The colony with this [id] as it is now. */
    fun find(id: UUID): Colony? = all.find { it.id == id }

    /** Whose land is in the way when that of [colony] gets the size of [level], or null. */
    fun inTheWay(colony: Colony, level: Int): Colony? = colony.claimAt(level).let { land -> all.find { it.id != colony.id && it.claim.overlaps(land) } }

    /** The level whose size the land of [colony] can have when its Town Hall is at level [hall]: the highest one with room, and never less than it has. */
    fun levelFor(colony: Colony, hall: Int): Int =
        (hall.coerceIn(Claim.LEVELS) downTo colony.level + 1).firstOrNull { inTheWay(colony, it) == null } ?: colony.level

    /**
     * [colony] with all the land that it can have: the square as its Town Hall at level [hall] allows, and around that what its [towers] win. That is no more than
     * [Claim.BEYOND] chunks beyond the square, nothing of the land of others, and nothing behind that: all of it hangs together. It never has less than before.
     */
    fun grown(colony: Colony, hall: Int, towers: Collection<TowerLand>): Colony {
        val larger = colony.copy(level = levelFor(colony, hall))
        val land = larger.claim
        val others = all.filter { it.id != colony.id && it.centre.world == colony.centre.world }.map { it.claim }
        val most = land.radius + Claim.BEYOND
        val free = towers.flatMapTo(HashSet()) { it.chunks }.apply {
            removeIf { abs(it.x - land.chunkX) > most || abs(it.z - land.chunkZ) > most || land.containsChunk(it.x, it.z) || others.any { other -> other.containsChunk(it.x, it.z) } }
        }
        val won = mutableListOf<LandChunk>()
        var edge = free.filter { chunk -> chunk.beside.any { land.containsChunk(it.x, it.z) } }
        while (edge.isNotEmpty()) {
            won += edge
            free -= edge.toSet()
            edge = edge.flatMap { it.beside }.distinct().filter { it in free }
        }
        return larger.copy(won = larger.won + won)
    }

    /** Another one than [colony] that has its name, in whatever capitals, or null. */
    fun nameRefusalFor(colony: Colony): Refusal.NameTaken? =
        all.find { it.id != colony.id && it.name.equals(colony.name, ignoreCase = true) }?.let(Refusal::NameTaken)
}
