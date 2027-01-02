package graycolonycraft.road

/** What the ground is like at one place of the map. [y] is the top block of the ground, or of the water when it [isWater]. */
internal class Ground(
    val y: Int,
    val isWater: Boolean = false,
    /** Another road is here, and this one has to be just as high. */
    val isRoad: Boolean = false,
    /** Why no road can be here, however high. */
    val refusal: String? = null,
)

/** The land as [courseOf] sees it. It changes nothing. */
internal interface Land {
    /** Looks for the ground from the height [near] on, up or down. Null: there is none that a road can follow. */
    fun groundAt(at: Flat, near: Int): Ground?

    /** Why people cannot walk on a block at [at], for what would have to be dug or filled there, or null. */
    fun whyNot(at: Spot, ground: Ground, isBridge: Boolean): String?

    /** Whether a torch can be put at [at], on the block below it. */
    fun takesTorch(at: Spot): Boolean
}

internal sealed interface Course {
    class Fits(val points: List<RoadPoint>) : Course

    /** [reason] is a whole sentence for the player. [at] is where; null: it is about the road as a whole. */
    class Not(val reason: String, val at: Flat? = null) : Course
}

/** So much the ground is dug away or filled at most. */
internal const val MOST_MOVED = 2

/** So many blocks from one torch to the next. */
private const val TORCH_EVERY = 8

internal object RoadLimits {
    const val LENGTH = 200
    const val POINTS = 20
    const val ROADS = 30
    const val BRIDGE = 24
}

/**
 * The course of a road of this [width] over the [points] that a player has clicked. It follows the ground, with as little digging and filling as it can, and goes up
 * or down by one block at most with each step. Each row is as high from side to side, and so are a bend, a bridge, and a place where it crosses another road.
 */
internal fun courseOf(points: List<Spot>, width: Int, land: Land): Course {
    if (points.size < 2 || points.all { it.flat == points[0].flat }) return Course.Not("Click where the road ends.")
    if (points.size > RoadLimits.POINTS) return Course.Not("A road can have ${RoadLimits.POINTS} points at most.")
    val line = middleLine(points.map { it.flat }) ?: return Course.Not("The road turns back on itself. Undo the last point.")
    if (line.size > RoadLimits.LENGTH) return Course.Not("This road is ${line.size} blocks long. The most is ${RoadLimits.LENGTH}.")
    val rows = rowsOf(line, width)
    val grounds = ArrayList<List<Ground>>()
    var near = points[0].y
    for (row in rows) {
        val all = row.cells.map { at -> land.groundAt(at, near) ?: return Course.Not("There is no ground for a road here.", at) }
        all.indices.find { all[it].refusal != null }?.let { return Course.Not(all[it].refusal!!, row.cells[it]) }
        grounds += all
        near = all[all.size / 2].y
    }
    val bridges = grounds.map { all -> all.any { it.isWater } }
    whyNoBridge(rows, bridges)?.let { return it }
    val heights = when (val found = Heights(rows, grounds, bridges, land).find()) {
        is Heights.Found -> found.all
        is Heights.Lost -> return found.why
    }
    crossesItself(rows, heights)?.let { return it }
    val torches = torches(rows, heights, bridges, land)
    return Course.Fits(pointsOf(line, rows, heights, bridges) + torches.map { RoadPoint(it, RoadPart.TORCH) })
}

private fun whyNoBridge(rows: List<Row>, bridges: List<Boolean>): Course.Not? {
    var i = 0
    while (i < rows.size) {
        if (!bridges[i]) {
            i++
            continue
        }
        val last = (i..rows.lastIndex).takeWhile { bridges[it] }.last()
        val at = rows[i].cells[rows[i].cells.size / 2]
        if (i == 0 || last == rows.lastIndex) return Course.Not("A road has to begin and end on land, not in water.", at)
        (i..last).find { rows[it].along == null }?.let { return Course.Not("A bridge has to be straight. Put the bend on land.", rows[it].cells.first()) }
        val length = last - i + 1
        if (length > RoadLimits.BRIDGE) return Course.Not("The bridge would be $length blocks long. The most is ${RoadLimits.BRIDGE}.", at)
        i = last + 1
    }
    return null
}

/** Finds how high each row is: of all ways that fit the one that moves the least ground. */
private class Heights(private val rows: List<Row>, private val grounds: List<List<Ground>>, private val bridges: List<Boolean>, private val land: Land) {
    sealed interface Answer
    class Found(val all: List<Int>) : Answer
    class Lost(val why: Course.Not) : Answer

    /** The best way to have a row at one height: what it costs, and how high the row before it is then. */
    private class Best(val cost: Int, val before: Int)

    private class Possible(val heights: Map<Int, Int>, val why: Course.Not?)

    fun find(): Answer {
        val best = ArrayList<Map<Int, Best>>()
        for (i in rows.indices) {
            val possible = possible(i)
            val now = HashMap<Int, Best>()
            for ((y, cost) in possible.heights) {
                if (i == 0) {
                    now[y] = Best(cost, y)
                    continue
                }
                best[i - 1].filterKeys { mayFollow(i, it, y) }.minByOrNull { (from, before) -> before.cost + 2 * Math.abs(from - y) }
                    ?.let { (from, before) -> now[y] = Best(before.cost + 2 * Math.abs(from - y) + cost, from) }
            }
            if (now.isEmpty()) return Lost(possible.why ?: Course.Not("It is too steep for a road here.", rows[i].cells[rows[i].cells.size / 2]))
            best += now
        }
        var y = best.last().minBy { it.value.cost }.key
        val all = IntArray(rows.size)
        for (i in rows.indices.reversed()) {
            all[i] = y
            y = best[i].getValue(y).before
        }
        return Found(all.toList())
    }

    /** What each height costs at which row [i] can be. */
    private fun possible(i: Int): Possible {
        val (row, all) = rows[i] to grounds[i]
        val isBridge = bridges[i]
        val fixed = all.filter { it.isRoad }.map { it.y }.distinct()
        if (fixed.size > 1 || fixed.isNotEmpty() && isBridge) return Possible(emptyMap(), Course.Not("The other road is not level here. Cross it somewhere else.", row.cells[0]))
        val water = all.filter { it.isWater }.maxOfOrNull { it.y }
        val lowest = water?.plus(1) ?: (all.maxOf { it.y } - MOST_MOVED)
        val highest = water?.plus(2) ?: (all.minOf { it.y } + MOST_MOVED)
        val range = fixed.singleOrNull()?.let { it..it } ?: lowest..highest
        var why: Course.Not? = null
        val heights = LinkedHashMap<Int, Int>()
        val sides = if (isBridge) listOfNotNull(row.left, row.right) else emptyList()
        // What is nearest to the ground first: its reason is the one that says the most.
        for (y in range.sortedBy { y -> all.sumOf { Math.abs(it.y - y) } }) {
            if (all.any { !it.isWater && it.y - y > MOST_MOVED || !isBridge && y - it.y > MOST_MOVED }) continue
            val reason = row.cells.withIndex().firstNotNullOfOrNull { (n, at) -> land.whyNot(Spot(at.x, y, at.z), all[n], isBridge)?.let { Course.Not(it, at) } }
                ?: sides.firstNotNullOfOrNull { at -> land.whyNot(Spot(at.x, y, at.z), all[0], isBridge = true)?.let { Course.Not(it, at) } }
            if (reason != null) {
                if (why == null) why = reason
                continue
            }
            heights[y] = if (isBridge) y - lowest else all.sumOf { (it.y - y) * (it.y - y) } * 2
        }
        return Possible(heights, why)
    }

    /** Whether row [i] can be at [y] when the one before it is at [before]. What is higher has the stairs, so it is a plain row on land. */
    private fun mayFollow(i: Int, before: Int, y: Int): Boolean {
        if (before == y) return true
        if (Math.abs(before - y) > 1) return false
        val higher = if (y > before) i else i - 1
        return rows[higher].along != null && !bridges[higher] && grounds[higher].none { it.isRoad }
    }
}

private fun crossesItself(rows: List<Row>, heights: List<Int>): Course.Not? {
    val known = HashMap<Flat, Int>()
    rows.forEachIndexed { i, row ->
        for (at in row.cells) if (known.putIfAbsent(at, heights[i]).let { it != null && it != heights[i] }) return Course.Not("The road meets itself here, higher or lower.", at)
    }
    return null
}

/** By turns on the left and on the right, where there is room, and on the fence of a bridge. */
private fun torches(rows: List<Row>, heights: List<Int>, bridges: List<Boolean>, land: Land): List<Spot> {
    val own = rows.flatMapTo(HashSet()) { it.cells }
    val all = mutableListOf<Spot>()
    var next = 0
    var isLeft = true
    for ((i, row) in rows.withIndex()) {
        if (row.along == null || row.from < next) continue
        val sides = if (isLeft) listOf(row.left!!, row.right!!) else listOf(row.right!!, row.left!!)
        val at = sides.filter { it !in own }.map { Spot(it.x, heights[i] + if (bridges[i]) 2 else 1, it.z) }.find { bridges[i] || land.takesTorch(it) } ?: continue
        all += at
        isLeft = at.flat != row.left
        next = row.from + TORCH_EVERY
    }
    return all
}

/** Only what is needed to find all of it again. */
private fun pointsOf(line: List<Flat>, rows: List<Row>, heights: List<Int>, bridges: List<Boolean>): List<RoadPoint> {
    val all = rows.flatMapIndexed { i, row -> (row.from..row.to).map { RoadPoint(Spot(line[it].x, heights[i], line[it].z), if (bridges[i]) RoadPart.BRIDGE else RoadPart.WAY) } }
    fun stepFrom(i: Int) = all[i + 1].at.let { Triple(it.x - all[i].at.x, it.y - all[i].at.y, it.z - all[i].at.z) }
    return all.filterIndexed { i, point -> i == 0 || i == all.lastIndex || point.part != all[i - 1].part || stepFrom(i) != stepFrom(i - 1) }
}
