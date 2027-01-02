package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.HeightMap
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.LivingEntity
import org.bukkit.util.BoundingBox
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

// Where a builder can stand. A place is the block its feet are in.

/** How far a player reaches, from the eyes to the middle of the block. */
private const val REACH = 4.5
private const val EYES = 1.62

/** The ground beside the site may be this much higher or lower than the floor. */
private const val UNEVEN = 2

/** How far it is from [BlockPosition] to [to] over the ground, squared. */
private fun BlockPosition.away(to: BlockPosition) = (x - to.x) * (x - to.x) + (z - to.z) * (z - to.z)

/** Whether somebody whose feet are at [x], [z] and whose body is [half] a width to each side is wholly outside the box. */
internal fun Site.isBeside(blueprint: Blueprint, x: Double, z: Double, half: Double): Boolean {
    val (xs, zs) = sides(blueprint)
    return x + half <= xs.first || x - half >= xs.last + 1 || z + half <= zs.first || z - half >= zs.last + 1
}

/** The places around the box, at most [EDGE] away from it: as far as the job makes sure that everything is loaded. */
internal fun Site.placesAround(blueprint: Blueprint): List<BlockPosition> {
    val (xs, zs) = sides(blueprint)
    val floor = at(Cell(0, 0, 0))
    // On a road he stands on what he has laid already, or there would be no way over water.
    if (blueprint.isOnLand) return (xs.first - EDGE..xs.last + EDGE).flatMap { x ->
        (zs.first - EDGE..zs.last + EDGE).flatMap { z -> (-UNEVEN..blueprint.height).map { floor.copy(x = x, y = floor.y + it, z = z) } }
    }
    return (xs.first - EDGE..xs.last + EDGE).flatMap { x ->
        (zs.first - EDGE..zs.last + EDGE).filter { z -> x !in xs || z !in zs }.flatMap { z ->
            (-UNEVEN..UNEVEN).map { floor.copy(x = x, y = floor.y + it, z = z) }
        }
    }
}

/**
 * Those of [placesAround] from which [block] can be reached, the nearest first, and level with the floor before others. When nobody
 * reaches it from the level of the floor, as the middle of a large building or its roof, the other places follow in the same order.
 */
internal fun Site.placesToReach(block: BlockPosition, blueprint: Blueprint): List<BlockPosition> {
    val floor = at(Cell(0, 0, 0)).y
    val (near, far) = placesAround(blueprint).sortedWith(compareBy({ it.away(block) }, { abs(it.y - floor) })).partition {
        val up = block.y + 0.5 - (it.y + EYES)
        it.away(block) + up * up <= REACH * REACH
    }
    return if (near.any { it.y == floor } && !blueprint.isOnLand) near else near + far
}

/** Whether [block] would come to the feet or the head of who stands here. */
private fun BlockPosition.isBuriedBy(block: BlockPosition) = x == block.x && z == block.z && block.y - y in 0..1

/** Whether who stands here has [block] under the feet. It would fall with it, and on a dirt path, which is a little lower, it is in the way of what comes instead. */
private fun BlockPosition.isOn(block: BlockPosition) = x == block.x && z == block.z && y == block.y + 1

/** The best free place for [block], but not in [block] itself; of several equally good ones the nearest to [from]. Null when there is none. */
internal fun World.placeFor(block: BlockPosition, site: Site, blueprint: Blueprint, from: BlockPosition?): BlockPosition? {
    // The builder also fills hollows beside the site.
    val places = site.placesToReach(block, blueprint).filterNot { it.isBuriedBy(block) || blueprint.isOnLand && it.isOn(block) }
    val best = places.find(::canStandAt) ?: return null
    if (from == null) return best
    return places.filter { it.y == best.y && it.away(block) == best.away(block) && canStandAt(it) }.minBy { it.away(from) }
}

/** Where a new builder appears: beside the site, so far from [place] that it is seen walking there. */
internal fun World.placeToAppear(place: BlockPosition, site: Site, blueprint: Blueprint): BlockPosition =
    site.placesAround(blueprint).filter { it.y == place.y && canStandAt(it) }.sortedByDescending { it.away(place) }
        .run { find { harmBeside(it) == null } ?: firstOrNull() } ?: place

/**
 * The nearest place around the box where the whole of [animal] has room: on firm ground under the open sky, so in nobody's house, with nobody
 * else there and none of it in the box. Not one of [taken]. Null: there is none.
 */
internal fun World.placeOutside(animal: LivingEntity, site: Site, blueprint: Blueprint, taken: Collection<BlockPosition>): BlockPosition? {
    val here = animal.location
    fun away(place: BlockPosition): Double {
        val (x, y, z) = listOf(place.x + 0.5 - here.x, place.y - here.y, place.z + 0.5 - here.z)
        return x * x + y * y + z * z
    }
    return site.placesAround(blueprint)
        .filter { it !in taken && site.isBeside(blueprint, it.x + 0.5, it.z + 0.5, animal.width / 2) }
        .sortedBy(::away).find { canStandAt(it) && hasRoomFor(animal, it) }
}

/** As [placeOutside], but one of [places], for an animal that belongs there. */
internal fun World.placeInside(animal: LivingEntity, places: List<BlockPosition>, taken: Collection<BlockPosition>): BlockPosition? {
    val here = animal.location
    return places.filter { it !in taken && canStandAt(it) }
        .sortedBy { (it.x + 0.5 - here.x) * (it.x + 0.5 - here.x) + (it.z + 0.5 - here.z) * (it.z + 0.5 - here.z) }.find { hasRoomFor(animal, it) }
}

private fun World.hasRoomFor(animal: LivingEntity, place: BlockPosition): Boolean {
    val half = animal.width / 2
    val body = BoundingBox(place.x + 0.5 - half, place.y.toDouble(), place.z + 0.5 - half, place.x + 0.5 + half, place.y + animal.height, place.z + 0.5 + half)
    fun cells(from: Double, to: Double) = floor(from).toInt()..floor(to).toInt()
    val columns = cells(body.minX, body.maxX).flatMap { x -> cells(body.minZ, body.maxZ).map { z -> x to z } }
    // A large one reaches further than the job has looked.
    return columns.all { (x, z) -> isChunkLoaded(x shr 4, z shr 4) } &&
        isHarmless(place, animal) &&
        getHighestBlockYAt(place.x, place.z, HeightMap.MOTION_BLOCKING_NO_LEAVES) < place.y &&
        columns.all { (x, z) -> cells(body.minY, body.maxY).all { y -> getBlockAt(x, y, z).run { isFree() && !Tag.FIRE.isTagged(type) } } } &&
        livingAt(body).none { it != animal }
}

/** Whether nothing at [place] or right beside it hurts [animal], from the ground to over its head. */
private fun World.isHarmless(place: BlockPosition, animal: LivingEntity): Boolean {
    val wide = ceil(animal.width / 2).toInt()
    return (-wide..wide).all { x ->
        (-1..ceil(animal.height).toInt()).all { y ->
            (-wide..wide).all { z -> getBlockAt(place.x + x, place.y + y, place.z + z).run { type !in harmful && !Tag.FIRE.isTagged(type) } }
        }
    }
}

/** Whether [animal] can walk along [points] on firm ground and past nothing that hurts it. */
internal fun World.isSafe(points: List<BlockPosition>, animal: LivingEntity) = points.all { canStandAt(it) && isHarmless(it, animal) }

private val harmful = setOf(
    Material.LAVA, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
    Material.POWDER_SNOW, Material.POINTED_DRIPSTONE,
)

/** Whether it hurts an animal that is in it, on it or beside it. */
internal fun Block.harmsAnimals() = type in harmful || Tag.FIRE.isTagged(type)

// Whole blocks, but not magma, which hurts. The other two are a sixteenth lower and are common where people live.
private fun Material.carries() = (isOccluding && this != Material.MAGMA_BLOCK) || this == Material.DIRT_PATH || this == Material.FARMLAND

internal fun World.canStandAt(place: BlockPosition): Boolean {
    if (place.y - 1 < minHeight || place.y + 1 >= maxHeight) return false
    return blockAt(place.copy(y = place.y - 1)).type.carries() &&
        listOf(place, place.copy(y = place.y + 1)).map(::blockAt).all { it.isFree() && !Tag.FIRE.isTagged(it.type) }
}

private fun Site.sides(blueprint: Blueprint): Pair<IntRange, IntRange> {
    val one = at(Cell(0, 0, 0))
    val other = at(Cell(blueprint.width - 1, 0, blueprint.depth - 1))
    return minOf(one.x, other.x)..maxOf(one.x, other.x) to minOf(one.z, other.z)..maxOf(one.z, other.z)
}
