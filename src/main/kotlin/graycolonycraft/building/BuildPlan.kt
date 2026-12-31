package graycolonycraft.building

/**
 * One step of a build. [against] is a block that is there already, or the ground, and touches the new one. For what would fall
 * off without it, it is the block that holds it.
 */
class Step(val parts: Map<Cell, Part>, val item: String, val against: Cell) {
    val cell: Cell get() = parts.keys.first()
}

// Below first: that is how a player usually places a block.
private val neighbours = listOf(BELOW) + Side.entries.map { Cell(it.dx, 0, it.dz) } + Cell(0, 1, 0)

/**
 * The order in which [pieces] go up: always the lowest one that touches the ground or an earlier block, and whose
 * holder stands; then front to back, then left to right. Water comes last in its layer, so that it finds its banks.
 */
internal fun planSteps(name: String, pieces: Map<Cell, Piece>): List<Step> {
    val waiting = pieces.entries
        .sortedWith(compareBy({ it.key.y }, { it.value.parts.values.first().block == "water" }, { it.key.z }, { it.key.x })).toMutableList()
    val placed = mutableSetOf<Cell>()
    val steps = mutableListOf<Step>()

    fun stands(cell: Cell) = cell.y < 0 || cell in placed
    fun touching(cell: Cell, piece: Piece): Cell? =
        (piece.heldBy?.let(::listOf) ?: neighbours).map { cell + it }.find(::stands)

    while (waiting.isNotEmpty()) {
        val next = waiting.find { (cell, piece) -> touching(cell, piece) != null }
        requireNotNull(next) { "$name has blocks that nothing holds: ${waiting.map { it.key }}" }
        waiting -= next
        val (cell, piece) = next
        val against = touching(cell, piece)!!
        val parts = piece.parts.mapKeys { cell + it.key }
        steps += Step(parts, piece.item, against)
        placed += parts.keys
    }
    return steps
}
