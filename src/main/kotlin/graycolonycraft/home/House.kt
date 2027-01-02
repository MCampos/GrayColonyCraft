package graycolonycraft.home

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.isBeside
import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Door
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Pose
import kotlin.math.abs
import kotlin.math.max

/** Where a bed belongs. Whether one stands there only the world knows. */
internal data class BedPlace(val foot: BlockPosition, val head: BlockPosition)

/** The beds of [design], each as the cells of its foot and its head, the lowest first. */
internal fun bedsOf(design: Blueprint): List<Pair<Cell, Cell>> = design.parts.entries
    .filter { (_, part) -> part.block.endsWith("_bed") && part.states["part"] == "foot" }
    .map { (foot, part) -> foot to foot + part.facing.step() }
    .sortedBy { it.first.y }

private fun Side?.step(times: Int = 1) = Cell((this?.dx ?: 0) * times, 0, (this?.dz ?: 0) * times)

/** A home as its [design] says it stands. A player may have changed it since, so every place is looked at before it is used. Server thread only. */
internal class House(val building: Building, val design: Blueprint) {
    private val site = building.site

    val beds: List<BedPlace> = bedsOf(design).map { (foot, head) -> BedPlace(site.at(foot), site.at(head)) }

    private val door = design.parts.entries.filter { (_, part) -> part.block.endsWith("_door") && part.states["half"] == "lower" }.minByOrNull { it.key.y }
    private val doorBlock = door?.let { site.at(it.key) }

    val hasDoor: Boolean get() = door != null

    /** Every place in here is inside the box or beside it, so nothing here loads a chunk while this is true. */
    fun isLoaded(world: World) = world.hasLoaded(site, design)

    fun holds(place: Location) = !site.isBeside(design, place.x, place.z, 0.0)

    /** Inside for sure: the box can hold a porch or steps before the door. */
    fun isBehindDoor(place: Location): Boolean = depth(place).let { it != null && it > 0.5 }

    /** Also right behind the door, in its block: when it is shut nobody comes to that place from outside. */
    fun isPastDoor(place: Location): Boolean = depth(place).let { it != null && it > -0.1 }

    /** Null: not in the box. */
    private fun depth(place: Location): Double? = if (holds(place)) fromDoor(place) else null

    /** How far behind the middle of the door's block [place] is; less than 0 is outside. */
    private fun fromDoor(place: Location): Double? {
        val (cell, part) = door ?: return null
        val at = site.at(cell)
        val next = site.at(cell + part.facing.step())
        return (place.x - at.x - 0.5) * (next.x - at.x) + (place.z - at.z - 0.5) * (next.z - at.z)
    }

    fun isNearDoor(place: Location): Boolean =
        doorBlock != null && max(abs(place.x - doorBlock.x - 0.5), abs(place.z - doorBlock.z - 0.5)) < NEAR && abs(place.y - doorBlock.y) < NEAR

    // ---- Places to stand

    fun beforeDoor(world: World): Location? = door?.let { (cell, part) -> standing(world, site.at(cell + part.facing.step(-1))) }

    fun behindDoor(world: World): Location? = door?.let { (cell, part) -> standing(world, site.at(cell + part.facing.step())) }

    /** Only a ladder leads up there. */
    fun isUpstairs(bed: BedPlace) = doorBlock != null && bed.foot.y > doorBlock.y

    /** Beside [bed] and inside; when nothing is free there, behind the door. */
    fun beside(world: World, bed: BedPlace): Location? = listOf(bed.foot, bed.head)
        .flatMap { listOf(it.copy(x = it.x - 1), it.copy(x = it.x + 1), it.copy(z = it.z - 1), it.copy(z = it.z + 1)) }
        .filter { it != doorBlock && !site.isBeside(design, it.x + 0.5, it.z + 0.5, 0.0) }
        .firstNotNullOfOrNull { place -> middle(world, place).takeIf { canStand(world, place) } }
        ?: behindDoor(world)

    /** At [place] or one lower, or null. */
    private fun standing(world: World, place: BlockPosition): Location? =
        listOf(place, place.copy(y = place.y - 1)).find { canStand(world, it) }?.let { middle(world, it) }

    private fun canStand(world: World, place: BlockPosition): Boolean {
        if (place.y - 1 < world.minHeight || place.y + 1 >= world.maxHeight) return false
        // Other than for a builder a carpet, a torch or a stair is fine.
        return world.blockAt(place.copy(y = place.y - 1)).type.isSolid &&
            listOf(place, place.copy(y = place.y + 1)).map(world::blockAt).all { !it.type.isSolid && !it.holdsLiquid() && !Tag.FIRE.isTagged(it.type) }
    }

    // ---- Beds

    fun whereToLie(world: World, bed: BedPlace) = middle(world, bed.head)

    /** Whether the bed is there and no player or villager lies in it. */
    fun isFree(world: World, bed: BedPlace) = halves(world, bed).size == 2 && !isUsed(world, bed)

    private fun halves(world: World, bed: BedPlace) = listOf(bed.foot, bed.head).map(world::blockAt).filter { it.blockData is Bed }

    /** Colonists do not count: each has a bed of its own. */
    private fun isUsed(world: World, bed: BedPlace): Boolean {
        val head = middle(world, bed.head)
        return world.getNearbyEntities(head, 1.0, 1.5, 1.0).any {
            it is LivingEntity && it.pose == Pose.SLEEPING && !it.hasMetadata("NPC") && max(abs(it.location.x - head.x), abs(it.location.z - head.z)) < 0.6
        }
    }

    /**
     * The game marks a bed as occupied while somebody lies in it, and refuses it to everybody else. After a crash the mark can be left, and
     * nobody could use the bed any more. So it goes when nobody lies there.
     */
    fun clearMark(world: World, bed: BedPlace) {
        val marked = halves(world, bed).filter { (it.blockData as Bed).isOccupied }
        if (marked.isEmpty() || isUsed(world, bed)) return
        marked.forEach { block -> block.setBlockData((block.blockData as Bed).apply { isOccupied = false }, false) }
    }

    // ---- The door

    /** Opens or closes the door that belongs here. False when there was nothing to do; one of iron, or that redstone moves, is not for them. */
    fun turnDoor(world: World, open: Boolean): Boolean {
        val lower = doorBlock ?: return false
        val halves = listOf(lower, lower.copy(y = lower.y + 1)).map(world::blockAt)
        if (halves.any { !Tag.WOODEN_DOORS.isTagged(it.type) || (it.blockData as Door).run { isOpen == open || isPowered } }) return false
        halves.forEach { block -> block.setBlockData((block.blockData as Door).apply { isOpen = open }, false) }
        world.playSound(middle(world, lower), if (open) Sound.BLOCK_WOODEN_DOOR_OPEN else Sound.BLOCK_WOODEN_DOOR_CLOSE, 1f, 1f)
        return true
    }

    /** Whether anybody at all stands where the shut door is, on the outer side of its block. Who has just come in and stands behind it does not. */
    fun isDoorwayUsed(world: World): Boolean {
        val at = middle(world, doorBlock ?: return false)
        return world.getNearbyEntities(at, 1.0, 2.0, 1.0).any { it is LivingEntity && max(abs(it.location.x - at.x), abs(it.location.z - at.z)) < DOORWAY && fromDoor(it.location)!! < CLEAR }
    }

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    private companion object {
        /** In blocks: who is so near to the door on the way in or out needs it open. */
        const val NEAR = 3.0

        /** Half a block and half a body, from the middle of the door. */
        const val DOORWAY = 0.8
        const val CLEAR = 0.3
    }
}
