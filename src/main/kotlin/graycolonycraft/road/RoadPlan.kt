package graycolonycraft.road

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.OwnPlan
import graycolonycraft.building.Part
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.colony.BlockPosition

/** People walk here, so nothing may be in so many blocks above a road. */
internal const val HEADROOM = 3

private val WOODS = listOf("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak", "bamboo", "crimson", "warped")
private val PLANKS = Part("oak_planks", alsoFine = WOODS.mapTo(HashSet()) { "${it}_planks" } - "oak_planks")
private val FENCES = WOODS.mapTo(HashSet()) { "${it}_fence" } - "oak_fence"
internal val TORCH = Part("torch")

/** A road block of any kind: the item of a path is the earth that it was made of, and of every other one it is the block itself. */
internal val ANY_SURFACE = Part("dirt_path", alsoFine = (RoadKind.entries - RoadKind.PATH).flatMapTo(HashSet()) { it.forms })

/** What bridges are made of. */
internal val ANY_BRIDGE = Part("oak_planks", alsoFine = PLANKS.alsoFine + FENCES + "oak_fence")

/** Earth comes where a road was. What somebody has put there since stays, and so does a hole. */
private val EARTH = Part("dirt", insteadOf = ANY_SURFACE.alsoFine + ANY_SURFACE.block)

/** Of a road that nobody has made: there are some in villages. */
private val OLD_PATH = Part("dirt_path")

/** All that a [RoadPlan] goes by besides the road itself. When it is not equal any more, the plan is made anew. */
internal data class Around(
    /** The other roads of the colony that stay, each by what it is made of. */
    val roads: List<Road>,
    /** The ground of its buildings: where they are, a road is not. */
    val buildings: List<Ground>,
) {
    data class Ground(val world: String, val xs: IntRange, val zs: IntRange) {
        fun has(at: Flat) = at.x in xs && at.z in zs
    }
}

/**
 * A short part of a road that a builder lays as one job, so that only the land near it has to be loaded and he can reach all of it. [steps] are what he puts there,
 * and [old] what may lie there from before and comes back to him. The ground of [surface] is made ready first; [shaped] is what is made out of that ground itself.
 */
internal class Stretch(
    val site: Site,
    val blueprint: Blueprint,
    val old: Blueprint,
    /** What people walk on, on land: under it everything is solid. */
    val surface: List<Spot>,
    /** Where there has to be room. */
    val room: List<Spot>,
    val shaped: List<Spot>,
) {
    val shapedSet: Set<Spot> = shaped.toHashSet()

    /** How much there is to do here, for what the owner reads about it. */
    val size: Int get() = maxOf(1, blueprint.steps.size + shaped.size)

    fun cellOf(at: Spot) = site.corner.let { Cell(at.x - it.x, at.y - it.y, it.z - at.z) }
}

/** What a [road] is made of, in the order in which it is laid. With [RoadState.TAKING_UP] it says what is there instead, and see [takenUp]. */
internal class RoadPlan(val road: Road, val around: Around) {
    private val shape = road.shape
    private val built = around.buildings.filter { it.world == road.world }
    private val others = around.roads.filter { it.world == road.world }
    private val torchesOfOthers = others.flatMap { it.shape.torches }.toHashSet()

    private fun isFree(at: Spot) = built.none { it.has(at.flat) }

    /** Whether the block at [at] belongs to another road: a better one, or an older one of the same kind. When this one goes, every other one keeps its own. */
    private fun isOthers(at: Spot): Boolean = others.any { other ->
        other.shape.surface[at.flat]?.first == at && (road.state == RoadState.TAKING_UP || other.kind > road.kind || other.kind == road.kind && other.createdAt < road.createdAt)
    }

    private fun lay(at: Spot) = others.any { it.shape.surface[at.flat]?.first == at }

    private class Draft {
        val steps = LinkedHashMap<Spot, Part>()
        val old = LinkedHashMap<Spot, Part>()
        val surface = mutableListOf<Spot>()
        val room = mutableListOf<Spot>()
        val shaped = mutableListOf<Spot>()
    }

    val stretches: List<Stretch>

    init {
        val mine = shape.surface.values.groupBy({ it.second }, { it.first })
        val torches = shape.torches.groupBy { torch ->
            shape.rows.indices.minBy { i -> shape.rows[i].row.cells.minOf { Math.abs(it.x - torch.x) + Math.abs(it.z - torch.z) } }
        }
        val all = mutableListOf<Draft>()
        var length = LONG
        shape.rows.forEachIndexed { i, one ->
            if (length >= LONG) {
                all += Draft()
                length = 0
            }
            length += one.row.to - one.row.from + 1
            draw(all.last(), one, mine[i].orEmpty())
            torches[i].orEmpty().filter { isFree(it) && it.flat !in shape.surface && (1..HEADROOM).none { down -> lay(it.copy(y = it.y - down)) } }.forEach { put(all.last(), it, TORCH) }
        }
        // A bridge goes from its far end, so that the builder always has the rest of it behind him.
        stretches = all.mapNotNull(::finish).let { if (road.state == RoadState.TAKING_UP) it.reversed() else it }
    }

    private fun put(draft: Draft, at: Spot, part: Part) {
        if (road.state == RoadState.TAKING_UP) draft.old[at] = part else draft.steps[at] = part
    }

    private fun draw(draft: Draft, one: LaidRow, cells: List<Spot>) {
        for (at in cells) {
            if (!isFree(at) || isOthers(at)) continue
            draft.room += ((if (one.isBridge) 0 else 1)..HEADROOM).map { at.copy(y = at.y + it) }
            if (one.isBridge) {
                put(draft, at, PLANKS)
                continue
            }
            draft.surface += at
            // A repair takes nothing away, and a path that lies there already is as good as a new one.
            if (road.state == RoadState.TAKING_UP || road.state == RoadState.LAYING && road.kind != RoadKind.PATH) draft.old[at] = if (road.state == RoadState.TAKING_UP || road.builtKind != null || lay(at)) ANY_SURFACE else OLD_PATH
            // Of another road, whose torch would stand on this one or over it.
            if (road.state == RoadState.LAYING) for (up in 1..HEADROOM) at.copy(y = at.y + up).let { if (it in torchesOfOthers) draft.old[it] = TORCH }
            if (road.state == RoadState.TAKING_UP) draft.steps[at] = EARTH
            else if (road.kind == RoadKind.PATH) draft.shaped += at
            else draft.steps[at] = surfaceOf(one.lie)
        }
        if (!one.isBridge) return
        val along = one.row.along!!
        for (side in listOfNotNull(one.row.left, one.row.right)) {
            val at = Spot(side.x, one.y, side.z)
            if (side in shape.surface || !isFree(at) || lay(at)) continue
            draft.room += (0..HEADROOM).map { at.copy(y = at.y + it) }
            put(draft, at, PLANKS)
            val turned = setOf(along, along.turnedTo(Side.TOWARDS)).map { look -> Side.entries.first { Look.NORTH.turnedTo(it) == look } }.toSet()
            put(draft, at.copy(y = at.y + 1), Part("oak_fence", sides = turned, alsoFine = FENCES))
        }
    }

    private fun surfaceOf(lie: Lie): Part {
        val kind = road.kind
        val better = RoadKind.entries.filter { it > kind }.flatMapTo(HashSet()) { it.forms }
        // A road was mossy or cracked once it is old enough for somebody to like it so.
        fun like(block: String) = better + kind.forms.filter { it != block && it.removePrefix("mossy_").removePrefix("cracked_") == block }
        val (stairs, slab) = kind.stairs to kind.slab
        return when {
            lie is Lie.Up && stairs != null -> Part(stairs, mapOf("half" to "bottom"), facing = Side.entries.first { Look.NORTH.turnedTo(it) == lie.towards }, alsoFine = like(stairs))
            lie == Lie.Top && slab != null -> Part(slab, mapOf("type" to "bottom"), alsoFine = like(slab))
            else -> Part(kind.block, alsoFine = like(kind.block))
        }
    }

    private fun finish(draft: Draft): Stretch? {
        val cells = (draft.steps.keys + draft.old.keys + draft.surface + draft.room).ifEmpty { return null }
        val corner = Spot(cells.minOf { it.x }, cells.minOf { it.y }, cells.maxOf { it.z })
        val site = Site(BlockPosition(road.world, corner.x, corner.y, corner.z), Look.NORTH)
        fun cell(at: Spot) = Cell(at.x - corner.x, at.y - corner.y, corner.z - at.z)
        val size = Cell(cells.maxOf { it.x } - corner.x + 1, cells.maxOf { it.y } - corner.y + 1, corner.z - cells.minOf { it.z } + 1)
        fun blueprint(parts: Map<Spot, Part>) = parts.map { (at, part) ->
            val item = if (part === ANY_SURFACE || part === OLD_PATH) "dirt" else part.block
            Step(mapOf(cell(at) to part), item, cell(at) + BELOW)
        }.let { Blueprint(TYPE, OwnPlan(cells.map(::cell), it, size.x, size.y, size.z), "Road") }
        return Stretch(site, blueprint(draft.steps), blueprint(draft.old), draft.surface, draft.room, draft.shaped)
    }

    companion object {
        /** The type of what a builder is given to do. No building has it, and it is never stored. */
        const val TYPE = "road"

        /** Blocks of the middle line in one stretch. */
        private const val LONG = 8
    }
}
