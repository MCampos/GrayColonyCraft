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

/** One side of a claim: the row of blocks at the edge, from [first] on. It runs along x or z; [outside] is where in its block the edge lies, 0 or 1. */
private class Edge(val first: BlockPosition, val alongX: Boolean, val outside: Int) {
    fun x(i: Int) = if (alongX) first.x + i else first.x
    fun z(i: Int) = if (alongX) first.z else first.z + i
}

/**
 * The bars of the border of [claim] that are within [REACH] blocks of [from], the nearest first: a line on the ground, up and down with it, and a
 * post at each corner. In whole chunks, so that a bar stays the same while the player walks. What is not loaded has none, and nothing is
 * loaded for it. [centre] is that of the colony. Server thread only.
 */
internal fun World.border(claim: Claim, centre: BlockPosition, from: Location): List<Pair<Double, Bar>> {
    val length = claim.blocks
    val west = claim.square.xs.first
    val north = claim.square.zs.first
    val east = claim.square.xs.last
    val south = claim.square.zs.last
    val top = highest(centre)
    val edges = listOf(
        Edge(centre.copy(x = west, z = north), true, 0), Edge(centre.copy(x = west, z = south), true, 1),
        Edge(centre.copy(x = west, z = north), false, 0), Edge(centre.copy(x = east, z = north), false, 1),
    )
    val line = edges.flatMap { edge ->
        // Only the chunks near him are looked at, however long the edge is.
        val here = (if (edge.alongX) from.x - west else from.z - north).toInt()
        val first = max(0, (here - REACH.toInt() - 16) shr 4 shl 4)
        (first..min(length - 1, here + REACH.toInt() + 16) step 16).flatMap { start ->
            val away = from.farFrom(edge.x(start), edge.z(start), edge.x(start + 15), edge.z(start + 15))
            if (away > REACH) emptyList() else part(edge, start, length, top).map { away to it }
        }
    }
    val posts = listOf(west to 0, east to 1).flatMap { (x, atX) ->
        listOf(north to 0, south to 1).mapNotNull { (z, atZ) ->
            val away = from.farFrom(x, z, x, z)
            if (away > REACH) return@mapNotNull null
            val y = ground(x, z, top) ?: return@mapNotNull null
            away to Bar(x + atX * (1.0 - POST), y, z + atZ * (1.0 - POST), POST.toFloat(), HEIGHT, POST.toFloat())
        }
    }
    return (posts + line).sortedBy { it.first }
}

/** The line in one chunk. */
private fun World.part(edge: Edge, start: Int, length: Int, top: Int): List<Bar> {
    // One more than the chunk has, for the step to the next one.
    val heights = (start..start + 16).map { i -> if (i == length) null else ground(edge.x(i), edge.z(i), top) }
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
            bar((start + i).toDouble(), y, (until - i).toDouble(), THICK)
            // Upright, before the higher block.
            heights[until]?.takeIf { it != y }?.let { next ->
                bar(start + until - (if (next > y) THICK else 0.0), min(y, next), THICK, abs(next - y) + THICK)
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
