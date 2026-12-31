package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Lightable
import kotlin.math.ceil
import kotlin.math.floor

// What hurts a colonist, and where nothing does. Nothing here loads a chunk: what is not loaded hurts nobody.

private val hurtsInside = setOf(
    Material.LAVA, Material.LAVA_CAULDRON, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW,
)

/** Whether it hurts who touches it. Magma is not in here: it hurts only who stands on it. */
private fun Block.hurtsInside(): Boolean = type in hurtsInside || Tag.FIRE.isTagged(type) || (Tag.CAMPFIRES.isTagged(type) && (blockData as? Lightable)?.isLit == true)

private fun World.loadedAt(x: Double, y: Double, z: Double): Block? {
    val (blockX, blockZ) = floor(x).toInt() to floor(z).toInt()
    return if (isChunkLoaded(blockX shr 4, blockZ shr 4)) getBlockAt(blockX, floor(y).toInt(), blockZ) else null
}

/** Whether something hurts who stands with the middle of the feet here. Magma does nothing to who is on a ladder, and the miner digs it away from there. */
internal fun Location.hurts(): Boolean {
    if (world.loadedAt(x, y - SOLE, z)?.type == Material.MAGMA_BLOCK && world.loadedAt(x, y, z)?.type?.let(Tag.CLIMBABLE::isTagged) != true) return true
    return touches { it.hurtsInside() }
}

private fun Location.touches(isIt: (Block) -> Boolean): Boolean = listOf(x - HALF, x + HALF).any { toX ->
    listOf(z - HALF, z + HALF).any { toZ -> (floor(y).toInt()..floor(y + TALL).toInt()).any { world.loadedAt(toX, it.toDouble(), toZ)?.let(isIt) == true } }
}

internal fun Location.isInLava(): Boolean = listOf(y, y + 1).any { world.loadedAt(x, it, z)?.type == Material.LAVA }

/** Whether something hurts who goes straight from here to [place], here and there too. */
internal fun Location.hurtsUpTo(place: Location): Boolean = straightTo(place).any { it.hurts() }

/** Whether who stands in what hurts gets out of it straight on to [place]: not through lava, and into nothing that hurts once it is out. */
internal fun Location.leadsOutTo(place: Location): Boolean {
    val way = straightTo(place)
    return way.none { here -> here.touches { it.type == Material.LAVA } } && way.dropWhile { it.hurts() }.none { it.hurts() }
}

private fun Location.straightTo(place: Location): List<Location> {
    val way = place.toVector().subtract(toVector())
    val steps = ceil(way.length() / STEP).toInt().coerceAtLeast(1)
    return (0..steps).map { clone().add(way.clone().multiply(it.toDouble() / steps)) }
}

/**
 * Something that hurts, right beside [place] or in it. Null: there is nothing. A wither rose beside it does not count, because it neither spreads nor reaches
 * out, and the pathfinder never leads past one: with it nobody would get to a place beside one.
 */
internal fun World.harmBeside(place: BlockPosition): Block? {
    for (y in -1..1) for (x in -1..1) for (z in -1..1) {
        val block = loadedAt(place.x + x + 0.5, place.y + y + 0.5, place.z + z + 0.5) ?: continue
        if (block.type == Material.MAGMA_BLOCK || (block.hurtsInside() && (block.type != Material.WITHER_ROSE || (x == 0 && z == 0 && y >= 0)))) return block
    }
    return null
}

/** The nearest place around here where somebody can stand and nothing beside it hurts, on the same floor before others. Null: there is none near. */
internal fun Location.safePlace(): Location? = placesAround().find { world.harmBeside(it) == null }?.let(::middleOf)

/** The nearest place around here where somebody can stand, for nobody can in what hurts. Something beside it may hurt. Null: there is none near. */
internal fun Location.wayOut(): Location? = placesAround().firstOrNull()?.let(::middleOf)

/** As the other [harmBeside], for who stands here. */
internal fun Location.harmBeside(): Block? = world.harmBeside(BlockPosition(world.key.toString(), blockX, blockY, blockZ))

/** Where a colonist may be put or appear that is to be here: here, when nothing beside it hurts, otherwise the nearest place where that is so. */
internal fun Location.orSafePlace(): Location? = if (harmBeside() == null) this else safePlace()

/**
 * The way to put a colonist somewhere that it does not get to on foot. False, and nothing happens, when something right beside [place] hurts; with
 * [orNear] it is put to the nearest place where nothing does, if there is one. Only the steps on a ladder go through [Body.putAt] itself, and who is
 * put out of what hurts already. For a new body see [Person.appear].
 */
internal fun Body.putSafely(place: Location, orNear: Boolean = false): Boolean {
    val free = if (orNear) place.orSafePlace() else place.takeIf { it.harmBeside() == null }
    putAt(free ?: return false)
    return true
}

private fun Location.placesAround(): Sequence<BlockPosition> = around.asSequence()
    .map { (x, y, z) -> BlockPosition(world.key.toString(), blockX + x, blockY + y, blockZ + z) }
    .filter { world.isChunkLoaded(it.x shr 4, it.z shr 4) && world.canStandAt(it) }

private fun Location.middleOf(place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5, yaw, pitch)

/** In blocks, and how much further away a block up or down counts. */
private const val RANGE = 6
private const val UP = 3
private const val FLOOR = 8

private val around: List<Triple<Int, Int, Int>> = (-UP..UP).flatMap { y -> (-RANGE..RANGE).flatMap { x -> (-RANGE..RANGE).map { z -> Triple(x, y, z) } } }
    .sortedBy { (x, y, z) -> x * x + z * z + FLOOR * y * y }

/** Of a body: half its width, its height, and how deep below the feet the ground is looked for. A carpet is thicker. */
private const val HALF = 0.3
private const val TALL = 1.8
private const val SOLE = 0.05
private const val STEP = 0.25
