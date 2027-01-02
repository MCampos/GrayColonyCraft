package graycolonycraft.border

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A straight piece of a border: its lowest corner in the world, and how far it reaches from there. */
internal data class Bar(val x: Double, val y: Double, val z: Double, val dx: Float, val dy: Float, val dz: Float)

/**
 * One side of a chunk, with nothing of the same land behind it: the row of blocks at the edge, from [first] on. It runs along x or z; [outside] is where in its block
 * the edge lies, 0 or 1. It [goesOn] when the edge of the next chunk is its straight continuation.
 */
private class Edge(val first: BlockPosition, val alongX: Boolean, val outside: Int, val goesOn: Boolean) {
    fun x(i: Int) = if (alongX) first.x + i else first.x
    fun z(i: Int) = if (alongX) first.z else first.z + i
}

/**
 * The bars of the border of [claim] that are within [REACH] blocks of [from], the nearest first: a line on the ground, up and down with it, and a
 * post at each corner, also at those that point inwards. In whole chunks, so that a bar stays the same while the player walks. What is not loaded has none, and nothing is
 * loaded for it. [centre] is that of the colony. Server thread only.
 */
internal fun World.border(claim: Claim, centre: BlockPosition, from: Location): List<Pair<Double, Bar>> {
    val top = highest(centre)
    val reach = REACH.toInt() + 1
    // Only the chunks near him are looked at, however large the land is.
    val near = ((from.blockX - reach shr 4)..(from.blockX + reach shr 4)).flatMap { x -> ((from.blockZ - reach shr 4)..(from.blockZ + reach shr 4)).map { z -> x to z } }
        .filter { (x, z) -> claim.containsChunk(x, z) }
    val line = near.flatMap { (x, z) -> claim.edgesOf(x, z, centre) }.flatMap { edge ->
        val away = from.farFrom(edge.x(0), edge.z(0), edge.x(15), edge.z(15))
        if (away > REACH) emptyList() else part(edge, top).map { away to it }
    }
    val posts = near.flatMap { (chunkX, chunkZ) ->
        listOf(-1, 1).flatMap { atX -> listOf(-1, 1).filter { atZ -> claim.hasCornerAt(chunkX, chunkZ, atX, atZ) }.map { atX to it } }.mapNotNull { (atX, atZ) ->
            val (x, z) = (chunkX shl 4) + (if (atX > 0) 15 else 0) to (chunkZ shl 4) + if (atZ > 0) 15 else 0
            val away = from.farFrom(x, z, x, z)
            if (away > REACH) return@mapNotNull null
            val y = ground(x, z, top) ?: return@mapNotNull null
            away to Bar(x + (if (atX > 0) 1.0 - POST else 0.0), y, z + if (atZ > 0) 1.0 - POST else 0.0, POST.toFloat(), HEIGHT, POST.toFloat())
        }
    }
    return (posts + line).sortedBy { it.first }
}

/** Whether the border turns at this corner of the chunk [x], [z] of the land, and the post for it stands there: inside the turn or, where it points inwards, opposite of the gap. */
private fun Claim.hasCornerAt(x: Int, z: Int, atX: Int, atZ: Int): Boolean {
    val (one, other) = containsChunk(x + atX, z) to containsChunk(x, z + atZ)
    return !one && !other || one && other && !containsChunk(x + atX, z + atZ)
}

private fun Claim.edgesOf(x: Int, z: Int, centre: BlockPosition): List<Edge> {
    fun isEdge(x: Int, z: Int, dx: Int, dz: Int) = containsChunk(x, z) && !containsChunk(x + dx, z + dz)
    fun edge(dx: Int, dz: Int): Edge? {
        if (!isEdge(x, z, dx, dz)) return null
        val first = centre.copy(x = (x shl 4) + if (dx > 0) 15 else 0, z = (z shl 4) + if (dz > 0) 15 else 0)
        val alongX = dz != 0
        return Edge(first, alongX, if (dx + dz > 0) 1 else 0, if (alongX) isEdge(x + 1, z, dx, dz) else isEdge(x, z + 1, dx, dz))
    }
    return listOfNotNull(edge(0, -1), edge(0, 1), edge(-1, 0), edge(1, 0))
}

/** The line at one side of a chunk. */
private fun World.part(edge: Edge, top: Int): List<Bar> {
    // One more than the chunk has, for the step to the next one.
    val heights = (0..16).map { i -> if (i == 16 && !edge.goesOn) null else ground(edge.x(i), edge.z(i), top) }
    val bars = mutableListOf<Bar>()
    val across = edge.outside * (1.0 - THICK)
    fun bar(along: Double, y: Double, length: Double, high: Double) {
        val thick = THICK.toFloat()
        bars += if (edge.alongX) {
            Bar(edge.first.x + along, y, edge.first.z + across, length.toFloat(), high.toFloat(), thick)
        } else {
            Bar(edge.first.x + across, y, edge.first.z + along, thick, high.toFloat(), length.toFloat())
        }
    }
    var i = 0
    while (i < 16) {
        val y = heights[i]
        val until = (i + 1..16).first { it == 16 || heights[it] != y }
        if (y != null) {
            bar(i.toDouble(), y, (until - i).toDouble(), THICK)
            // Upright, before the higher block.
            heights[until]?.takeIf { it != y }?.let { next ->
                bar(until - (if (next > y) THICK else 0.0), min(y, next), THICK, abs(next - y) + THICK)
            }
        }
        i = until
    }
    return bars
}

/** The Nether has a roof: there the line is looked for from a bit above the centre of the colony down. */
private fun World.highest(centre: BlockPosition): Int = if (environment == World.Environment.NETHER) centre.y + 8 else maxHeight - 1

/** Just above the ground or the water. Trees are no ground. Null: not loaded. */
private fun World.ground(x: Int, z: Int, top: Int): Double? {
    if (!isChunkLoaded(x shr 4, z shr 4)) return null
    var y = min(top, getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES))
    while (y > minHeight && !getBlockAt(x, y, z).isGround()) y--
    return y + 1 + ABOVE
}

private fun Block.isGround() = isLiquid || type.isSolid && !Tag.LOGS.isTagged(type) && !Tag.LEAVES.isTagged(type)

/** How far it is over the ground to the nearest place of a row of blocks. */
private fun Location.farFrom(x1: Int, z1: Int, x2: Int, z2: Int): Double =
    hypot(max(0.0, max(x1 - x, x - x2 - 1)), max(0.0, max(z1 - z, z - z2 - 1)))

internal const val REACH = 48.0
private const val THICK = 0.15
private const val POST = 0.3
private const val HEIGHT = 16f

/** So that it does not flicker with the block below. */
private const val ABOVE = 0.02
