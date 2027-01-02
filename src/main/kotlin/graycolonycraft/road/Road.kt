package graycolonycraft.road

import java.time.Instant
import java.util.UUID

/** One block of the map, and its height. Which world it is in is said by the [Road]. */
data class Spot(val x: Int, val y: Int, val z: Int) {
    val flat: Flat get() = Flat(x, z)
}

/** A place on the map. */
data class Flat(val x: Int, val z: Int)

/** What a road is made of, the plainest first: a later one is better. The database holds the [id]s: never rename one. [stairs] and [slab] are for slopes; null: a step of a whole block. */
enum class RoadKind(val id: String, val title: String, val block: String, val stairs: String? = null, val slab: String? = null, more: Set<String> = emptySet()) {
    PATH("path", "Dirt path", "dirt_path"),
    GRAVEL("gravel", "Gravel", "gravel"),
    COBBLESTONE(
        "cobblestone", "Cobblestone", "cobblestone", "cobblestone_stairs", "cobblestone_slab",
        setOf("mossy_cobblestone", "mossy_cobblestone_stairs", "mossy_cobblestone_slab"),
    ),
    STONE_BRICKS(
        "stone_bricks", "Stone bricks", "stone_bricks", "stone_brick_stairs", "stone_brick_slab",
        setOf("mossy_stone_bricks", "mossy_stone_brick_stairs", "mossy_stone_brick_slab", "cracked_stone_bricks"),
    );

    /** Every block that is a road of this kind. */
    val forms: Set<String> = setOfNotNull(block, stairs, slab) + more

    companion object {
        fun of(id: String?): RoadKind? = entries.find { it.id == id }
    }
}

/** The database holds these names: never rename one. In all of them but [FINISHED] a builder has something to do there. */
enum class RoadState { LAYING, FINISHED, MENDING, TAKING_UP }

/** What a [RoadPoint] is for. The database holds the [id]s: never rename one. */
enum class RoadPart(val id: String) {
    /** From here to the next point the road lies on the ground. */
    WAY("way"),

    /** From here to the next point it is a bridge. */
    BRIDGE("bridge"),

    /** A torch of the road is here. This is no point of its course. */
    TORCH("torch");

    companion object {
        fun of(id: String): RoadPart? = entries.find { it.id == id }
    }
}

/** A point of a road as it is stored: of its course the block in the middle of the road that people walk on. */
data class RoadPoint(val at: Spot, val part: RoadPart)

/**
 * A road of a colony, as it is stored. How far it has come is not in here: only the world knows that. The [points] have the start, each bend, each change of the
 * slope, each end of a bridge, and the end, in this order; between two of them it goes straight, level or one block up or down with each step. So its place stays the
 * same whatever happens to the ground. The torches come last.
 */
data class Road(
    val id: UUID,
    val colony: UUID,
    val world: String,
    val kind: RoadKind,
    /** What lies there from before, while a better kind is laid over it. Null: nothing. */
    val builtKind: RoadKind?,
    /** 1, 3 or 5. */
    val width: Int,
    val state: RoadState,
    val points: List<RoadPoint>,
    /** In whole milliseconds. */
    val createdAt: Instant,
    /** When its owner has ordered what the builder does there, or did last, in whole microseconds: as for a building. */
    val orderedAt: Instant = createdAt,
) {
    /** Where its blocks are. */
    val shape: RoadShape by lazy(LazyThreadSafetyMode.NONE) { RoadShape(points, width) }

    val isUnfinished: Boolean get() = state != RoadState.FINISHED

    companion object {
        val WIDTHS = listOf(1, 3, 5)
        const val USUAL_WIDTH = 3
    }
}
