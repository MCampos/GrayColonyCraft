package graycolonycraft.hutsign

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Part
import graycolonycraft.building.Side
import java.util.IdentityHashMap
import kotlin.math.abs

/** Where a sign can hang outside a building: in [cell], which may lie beside its box, on the block behind it. The side it [faces] is the front. */
internal data class SignPlace(val cell: Cell, val faces: Side) {
    val wall: Cell get() = Cell(cell.x - faces.dx, cell.y, cell.z - faces.dz)

    /** Whoever reads it looks from here. */
    val before: Cell get() = Cell(cell.x + faces.dx, cell.y, cell.z + faces.dz)
}

/** Known for each design once it was asked for. */
private val known = IdentityHashMap<Blueprint, List<SignPlace>>()

/**
 * The places for a sign at a building of this design, the best one first: beside the door on the same wall, then the nearest others. All are on outer
 * walls, a player can stand below them, and none is right before a door or a gate. It knows nothing of the world around.
 */
internal fun Blueprint.signPlaces(): List<SignPlace> = known.getOrPut(this) { SignPlaces(this).all() }

/** The wood of its door or gate. */
internal fun Blueprint.signBlock(): String {
    val wood = parts.values.map { it.block }.firstNotNullOfOrNull { block -> WAYS.find { block.endsWith(it) }?.let { block.removeSuffix(it) } }
    return if (wood == null || wood == "iron") "oak_wall_sign" else "${wood}_wall_sign"
}

private val WAYS = listOf("_door", "_fence_gate")

private fun Part.isWay() = WAYS.any { block.endsWith(it) }

private class SignPlaces(private val design: Blueprint) {
    private val parts = design.parts
    private val reached = reach()

    /** The lower halves of the doors, or the gates of a building without any. */
    private val ways: List<Cell> = parts.filter { (_, part) -> part.isWay() && part.states["half"] != "upper" }.toList()
        .let { all -> all.filter { (_, part) -> part.block.endsWith("_door") }.ifEmpty { all } }.map { it.first }

    /** The door that somebody comes to from outside, and the side of it where he stands. */
    private val entrance: Pair<Cell, Side?> = ways.sortedBy { it.z }.firstNotNullOfOrNull { way -> Side.entries.find { way.beside(it) in reached }?.let { way to it } }
        ?: ((ways.firstOrNull() ?: design.core?.cell ?: Cell(design.width / 2, 0, 0)) to null)

    fun all(): List<SignPlace> {
        val (door, side) = entrance
        val kept = parts.filterValues { it.isWay() }.keys.flatMap { way -> Side.entries.flatMap { side -> (-1..2).map { way.beside(side) + Cell(0, it, 0) } } }.toSet()
        fun isBeside(place: SignPlace) = place.faces == side && (if (side.dx == 0) place.wall.z == door.z else place.wall.x == door.x)
        return reached.asSequence().flatMap { feet -> (0..2).map { feet + Cell(0, it, 0) } }.distinct().filter { it !in kept && it !in parts }
            .flatMap { cell -> Side.entries.map { SignPlace(cell, it) } }
            .filter { place -> parts[place.wall]?.let { isFull(it.block) } == true && parts[place.before]?.let { isFull(it.block) } != true }
            .sortedWith(
                compareBy({ !isBeside(it) }, { abs(it.wall.x - door.x) + abs(it.wall.z - door.z) }, { abs(it.cell.y - door.y - 1) }, { it.cell.y }, { it.cell.z }, { it.cell.x }, { it.faces }),
            ).toList()
    }

    /** Where somebody can stand who comes from outside and opens no door and no gate. The ground around is level here. */
    private fun reach(): Set<Cell> {
        val open = ArrayDeque<Cell>()
        val all = HashSet<Cell>()
        fun add(cell: Cell) {
            if (canStand(cell) && all.add(cell)) open += cell
        }
        for (x in -1..design.width) for (z in -1..design.depth) if (!isIn(x, z)) add(Cell(x, 0, z))
        while (open.isNotEmpty()) {
            val here = open.removeFirst()
            for (side in Side.entries) for (step in -1..1) add(here.beside(side) + Cell(0, step, 0))
        }
        return all
    }

    private fun isIn(x: Int, z: Int) = x in 0 until design.width && z in 0 until design.depth

    private fun canStand(feet: Cell): Boolean {
        if (feet.x !in -1..design.width || feet.z !in -1..design.depth || feet.y < 0) return false
        if (!isOpen(feet) || !isOpen(feet + Cell(0, 1, 0))) return false
        val below = parts[feet + Cell(0, -1, 0)] ?: return feet.y == 0
        return !isOpen(feet + Cell(0, -1, 0)) && NARROW.none { below.block.endsWith(it) }
    }

    private fun isOpen(cell: Cell) = parts[cell]?.let { part -> THIN.any { part.block.endsWith(it) } } != false

    private fun Cell.beside(side: Side) = this + Cell(side.dx, 0, side.dz)

    private fun isFull(block: String) = design.isOwnersBox || block in FULL || block.endsWith("_planks") || block.endsWith("_log")

    private companion object {
        val FULL = setOf("cobblestone", "stone_bricks", "bricks", "stone")
        val THIN = listOf("_carpet", "torch", "_sign")

        /** Nobody stands on these. */
        val NARROW = listOf("_fence", "_fence_gate", "_door", "_pane", "lantern", "campfire")
    }
}
