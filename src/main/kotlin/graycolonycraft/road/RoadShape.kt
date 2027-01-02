package graycolonycraft.road

import graycolonycraft.building.Look

/** How one row of a road lies. */
internal sealed interface Lie {
    data object Flat : Lie

    /** One block above the row before or after it: it goes up [towards]. */
    data class Up(val towards: Look) : Lie

    /** One row that is above both of its neighbours. */
    data object Top : Lie
}

/**
 * What lies side by side: across the road where it goes straight, and the whole square at a bend. [from] and [to] are the numbers of the blocks of the middle line in it.
 * [along] is the way that the road goes here; null: a bend. [left] and [right] are right beside it, for a fence or a torch.
 */
internal class Row(val from: Int, val to: Int, val cells: List<Flat>, val along: Look?, val left: Flat?, val right: Flat?)

internal fun Flat.towards(look: Look, far: Int = 1) = Flat(x + look.dx * far, z + look.dz * far)

internal fun lookFrom(from: Flat, to: Flat): Look = Look.entries.first { from.towards(it) == to }

/** [line] goes from block to block, along x or z. Never null for what [middleLine] gives. */
internal fun rowsOf(line: List<Flat>, width: Int): List<Row> {
    val half = width / 2
    fun lookAt(i: Int) = if (line.size < 2) Look.SOUTH else if (i < line.lastIndex) lookFrom(line[i], line[i + 1]) else lookFrom(line[i - 1], line[i])
    val bends = (1 until line.lastIndex).filter { lookAt(it - 1) != lookAt(it) }
    val rows = mutableListOf<Row>()
    var i = 0
    while (i < line.size) {
        // Where two bends are close together the first one has the blocks between them.
        val bend = bends.find { i in it - half..it + half }
        if (bend == null) {
            val look = lookAt(i)
            val side = look.turnedTo(graycolonycraft.building.Side.RIGHT)
            rows += Row(i, i, (-half..half).map { line[i].towards(side, it) }, look, line[i].towards(side, -half - 1), line[i].towards(side, half + 1))
            i++
        } else {
            val middle = line[bend]
            val to = minOf(bend + half, line.lastIndex)
            rows += Row(i, to, (-half..half).flatMap { dx -> (-half..half).map { dz -> Flat(middle.x + dx, middle.z + dz) } }, null, null, null)
            i = to + 1
        }
    }
    return rows
}

/** The blocks from the first of [points] to the last. Between two that are not in one line it goes along the longer side first. Null: it would turn back on itself. */
internal fun middleLine(points: List<Flat>): List<Flat>? {
    val line = mutableListOf(points.first())
    fun goTo(x: Int, z: Int) {
        while (line.last().x != x) line += line.last().let { it.copy(x = it.x + Integer.signum(x - it.x)) }
        while (line.last().z != z) line += line.last().let { it.copy(z = it.z + Integer.signum(z - it.z)) }
    }
    for (point in points.drop(1)) {
        val here = line.last()
        if (Math.abs(point.x - here.x) >= Math.abs(point.z - here.z)) goTo(point.x, here.z) else goTo(here.x, point.z)
        goTo(point.x, point.z)
    }
    return line.takeIf { all -> all.indices.drop(2).none { all[it] == all[it - 2] } }
}

/** One row of a road with its height. */
internal class LaidRow(val row: Row, val y: Int, val isBridge: Boolean, val lie: Lie)

/** Where the blocks of a road are, whatever it is made of. */
class RoadShape internal constructor(points: List<RoadPoint>, val width: Int) {
    private val middle: List<Spot>

    /** Of each block of the middle line whether it is on a bridge. */
    private val bridges: List<Boolean>
    internal val rows: List<LaidRow>
    val torches: List<Spot> = points.filter { it.part == RoadPart.TORCH }.map { it.at }

    init {
        val way = points.filter { it.part != RoadPart.TORCH }
        val line = mutableListOf<Spot>()
        val over = mutableListOf<Boolean>()
        way.forEachIndexed { i, point ->
            val next = way.getOrNull(i + 1)
            val steps = if (next == null) 1 else maxOf(Math.abs(next.at.x - point.at.x), Math.abs(next.at.z - point.at.z))
            repeat(steps) { n ->
                fun between(a: Int, b: Int) = a + Integer.signum(b - a) * n
                line += if (next == null) point.at else Spot(
                    between(point.at.x, next.at.x), if (next.at.y == point.at.y) point.at.y else between(point.at.y, next.at.y), between(point.at.z, next.at.z),
                )
                over += point.part == RoadPart.BRIDGE
            }
        }
        middle = line
        bridges = over
        val flat = rowsOf(line.map { it.flat }, width)
        val heights = flat.map { line[it.from].y }
        rows = flat.mapIndexed { i, row -> LaidRow(row, heights[i], over[row.from], lieOf(flat, heights, i)) }
    }

    /** In blocks along the middle. */
    val length: Int get() = middle.size
    val start: Spot get() = middle.first()
    val end: Spot get() = middle.last()
    val bridgeLength: Int get() = bridges.count { it }

    /** The block that people walk on, by its place on the map, with the number of its row. */
    internal val surface: Map<Flat, Pair<Spot, Int>> by lazy(LazyThreadSafetyMode.NONE) {
        val all = LinkedHashMap<Flat, Pair<Spot, Int>>()
        rows.forEachIndexed { i, one -> one.row.cells.forEach { all.putIfAbsent(it, Spot(it.x, one.y, it.z) to i) } }
        all
    }

    /** Whether the road, its bridge or one of its torches has a block at [at]. */
    internal fun hasBlockAt(at: Spot): Boolean = surface[at.flat]?.first == at || at in torches || at in bridgeSides

    /** Of a place where it has a block: whether that is a part of a bridge. */
    internal fun isBridgeAt(at: Spot): Boolean = surface[at.flat]?.let { (spot, row) -> spot == at && rows[row].isBridge } == true || at in bridgeSides

    private val bridgeSides: Set<Spot> by lazy(LazyThreadSafetyMode.NONE) {
        rows.filter { it.isBridge }.flatMapTo(HashSet()) { one ->
            listOfNotNull(one.row.left, one.row.right).filter { it !in surface }.flatMap { listOf(Spot(it.x, one.y, it.z), Spot(it.x, one.y + 1, it.z)) }
        }
    }

    internal companion object {
        fun lieOf(rows: List<Row>, heights: List<Int>, i: Int): Lie {
            val along = rows[i].along ?: return Lie.Flat
            val isUp = i > 0 && heights[i - 1] < heights[i]
            val isDown = i < rows.lastIndex && heights[i + 1] < heights[i]
            return if (isUp && isDown) Lie.Top else if (isUp) Lie.Up(along) else if (isDown) Lie.Up(along.turnedTo(graycolonycraft.building.Side.TOWARDS)) else Lie.Flat
        }
    }
}
