package graycolonycraft.building

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Features

/** A direction as seen by the player who stands in front of the building and looks at it. In clockwise order. */
enum class Side(val dx: Int, val dz: Int) { AWAY(0, 1), RIGHT(1, 0), TOWARDS(0, -1), LEFT(-1, 0) }

/** A place inside a building: [x] from the left, [y] from the floor, [z] from the front. Also used as a distance. */
data class Cell(val x: Int, val y: Int, val z: Int) {
    operator fun plus(other: Cell) = Cell(x + other.x, y + other.y, z + other.z)
}

val BELOW = Cell(0, -1, 0)

/**
 * One block: [block] and [states] as in the game's own block strings. [facing] turns with the building, and so do the [sides] to which a fence
 * or a pane is joined. A block of a type in [alsoFine] counts as this one where it stands already: earth on which grass has grown, for one.
 */
data class Part(
    val block: String,
    val states: Map<String, String> = emptyMap(),
    val facing: Side? = null,
    val sides: Set<Side> = emptySet(),
    val alsoFine: Set<String> = emptySet(),
    /** Not empty: it comes only where one of these is, and whatever else is there counts as this one. */
    val insteadOf: Set<String> = emptySet(),
)

/**
 * What goes up in one step: usually one block, for a door both halves. [parts] are keyed by their distance from the
 * piece's own cell, which comes first. [heldBy] is the distance to the block without which the piece falls off.
 * [item] is what a player would hold to place it.
 */
class Piece(val parts: Map<Cell, Part>, val heldBy: Cell? = null, val item: String = parts.values.first().block) {
    constructor(part: Part, heldBy: Cell? = null, item: String = part.block) :
        this(mapOf(Cell(0, 0, 0) to part), heldBy, item)
}

/** The blocks of something that is no design but is made for its place, as a part of a road is: the [cells] that belong to it, out of a box, and its [steps] in their order. */
class OwnPlan(val cells: List<Cell>, val steps: List<Step>, val width: Int, val height: Int, val depth: Int)

/**
 * A design, without any type of the server. [layers] go from the floor up, their rows from front to back, their
 * characters from left to right. A dot stays empty; every other character is a key of [legend].
 *
 * The database and the items in the world hold the [name]: never change it. Players read the [title].
 * [core] is the character of the block that the player puts down to start the building. What pays for the rest is said in
 * [Builds]. One without a core comes from an old database and is free.
 *
 * Each [level] of a building is a design of its own, with the same name, title, ground and core.
 */
class Blueprint(
    val name: String,
    layers: List<List<String>>,
    legend: Map<Char, Piece>,
    val title: String = name,
    core: Char? = null,
    val level: Int = 1,
    /** The id of one of the [Styles]. The database holds it, as the [name]. */
    val style: String = STYLE,
    /**
     * It is no more than its [core], so it is there as soon as that is put down, and its owner can break it. What lies in it is his alone: whoever goes through the
     * chests of a colony leaves it out, see [commonBuildingsOf]. It is not repaired, has no other level and does not move.
     */
    val isOwnersBox: Boolean = false,
    private val own: OwnPlan? = null,
) {
    constructor(name: String, own: OwnPlan, title: String) : this(name, emptyList(), emptyMap(), title, own = own)

    val width = own?.width ?: layers.first().first().length
    val height = own?.height ?: layers.size
    val depth = own?.depth ?: layers.first().size

    /** It is laid on the land and not in a box: who builds it stands on it too. */
    val isOnLand: Boolean get() = own != null

    /** The whole box, empty cells too; of what [isOnLand] only what belongs to it. */
    val cells: List<Cell> = own?.cells ?:
        (0 until height).flatMap { y -> (0 until depth).flatMap { z -> (0 until width).map { x -> Cell(x, y, z) } } }

    /** What lies right beside the box: a ring at each height, corners too, and the layer on top. Not the ground. */
    val surroundings: List<Cell> =
        (0..height).flatMap { y -> (-1..depth).flatMap { z -> (-1..width).map { x -> Cell(x, y, z) } } }.filter {
            val beside = it.x !in 0 until width || it.z !in 0 until depth
            if (it.y == height) !beside else beside
        }

    /** What all levels and all styles of a building have alike, because its place, its order and its core go by it. */
    fun hasGroundOf(other: Blueprint): Boolean =
        width == other.width && depth == other.depth && hasCoreOf(other)

    fun hasCoreOf(other: Blueprint): Boolean = core?.cell == other.core?.cell && core?.parts == other.core?.parts

    /** Why a building of the design [lower] cannot go up to this one, or null when it can: it keeps its ground, its core and what holds things. */
    fun whyNotOn(lower: Blueprint): String? {
        if (name != lower.name || style != lower.style || level != lower.level + 1) return "it does not come after the ${lower.name} of level ${lower.level}"
        if (width != lower.width || depth != lower.depth) return "it is $width x $depth and not ${lower.width} x ${lower.depth}"
        if (!hasCoreOf(lower)) return "it has another core"
        return lower.parts.entries.find { (cell, part) -> KEPT.matches(part.block) && parts[cell]?.block != part.block }
            ?.let { (cell, part) -> "the ${part.block} at $cell is gone" }
    }

    /** In the order of the build plan. */
    val steps: List<Step>

    /** Every block of the plan. The cells that are not in here stay empty. */
    val parts: Map<Cell, Part>

    /** The step that the player does. */
    val core: Step?

    init {
        if (own != null) {
            steps = own.steps
            parts = steps.flatMap { it.parts.entries }.associate { it.key to it.value }
            this.core = null
        } else {
            require(layers.all { rows -> rows.size == depth && rows.all { it.length == width } }) { "$name is not a box" }
            val pieces = cells.filter { layers[it.y][it.z][it.x] != '.' }.associateWith { cell ->
                val key = layers[cell.y][cell.z][cell.x]
                requireNotNull(legend[key]) { "$name uses '$key', which its legend does not have" }
            }
            val filled = pieces.flatMap { (cell, piece) -> piece.parts.keys.map { cell + it } }
            require(filled.size == filled.toSet().size) { "$name has two blocks in one place" }
            require(cells.containsAll(filled)) { "$name has a block outside its box" }
            steps = planSteps(name, pieces)
            parts = steps.flatMap { it.parts.entries }.associate { it.key to it.value }
            this.core = core?.let { key -> steps.single { layers[it.cell.y][it.cell.z][it.cell.x] == key } }
            require(!isOwnersBox || steps.singleOrNull() != null && steps.single() === this.core) { "$name is more than a box" }
        }
    }

    companion object {
        /** The [style] of whoever says nothing else. */
        const val STYLE = "standard"

        /** Something may be in it, or somebody. */
        private val KEPT = Regex("chest|barrel|furnace|blast_furnace|smoker|.*_bed")
    }
}

/** What lies in it belongs to its owner alone, see [Blueprint.isOwnersBox]. */
internal val Building.isOwnersBox: Boolean get() = Features.designs[type]?.first()?.isOwnersBox == true

/** The buildings of [colony] whose things are for all who live there, without what is its owner's alone. Ask here before you look into the chests of all. */
internal fun ColonyService.commonBuildingsOf(colony: Colony): List<Building> = buildingsOf(colony).filterNot { it.isOwnersBox }
