package graycolonycraft.building

import graycolonycraft.feature.Features

/** A look that buildings can have. The database holds the [id]: never change one. Players read the [title] and see the [block] beside it. */
class Style(val id: String, val title: String, val block: String)

/** The one place that lists the looks. The first one is for whoever says nothing else, and every type has it. */
object Styles {
    val all = listOf(
        Style(Blueprint.STYLE, "Standard", "oak_planks"), Style("medieval", "Medieval", "dark_oak_log"), Style("nordic", "Nordic", "spruce_log"),
    )

    /**
     * The style of the farms of the first versions, with their smaller ground. It is not in [all]: nobody can order it and no menu shows it.
     * Such a farm goes up to its last level like any other building, and does not count for how many a colony may have. The database holds it.
     */
    const val SMALL = "small"

    private const val LARGE = "large_"

    /**
     * The id for the larger design that a type has got in the same [look], with a ground of its own. Who orders such a building gets this one. Those that
     * stood before keep the id without it, and with it their design, their ground and their next levels. The database holds both.
     */
    fun largeOf(look: String): String = LARGE + look

    fun isLarge(id: String): Boolean = id.startsWith(LARGE)

    /** What a player has picked for a building with the style [id]: one of [all], whatever its size. */
    fun lookOf(id: String): String = id.removePrefix(LARGE)

    /** Those in which a building of this [type] can be ordered. */
    fun of(type: String): List<Style> = all.filter { Blueprints.newest(type, it.id) != null }

    /** Those in which there is any building at all, for the default of a colony. */
    fun offered(): List<Style> = all.filter { style -> Blueprints.all.keys.any { Blueprints.newest(it, style.id) != null } }

    fun titleOf(id: String): String = all.find { it.id == lookOf(id) }?.title ?: id
}

/** Every building there is, and the designs of the first ones. */
object Blueprints {
    private fun door(block: String) = Piece(
        mapOf(
            Cell(0, 0, 0) to Part(block, mapOf("half" to "lower", "hinge" to "left"), Side.AWAY),
            Cell(0, 1, 0) to Part(block, mapOf("half" to "upper", "hinge" to "left"), Side.AWAY),
        ),
        heldBy = BELOW,
    )

    // A stair faces the way it leads up.
    private fun stairs(block: String, up: Side) =
        Piece(Part(block, mapOf("half" to "bottom", "shape" to "straight"), up))

    /** One room behind a porch with a step, so that the player can walk in from the ground. */
    private fun layers(front: String) = listOf(
        listOf(front, "ccccc", "cpppc", "cpppc", "ccccc"),
        // The door is two high; its upper half belongs to the D.
        listOf(".....", "lwDwl", "w...w", "w...w", "lwwwl"),
        listOf(".....", "lw.wl", "g...g", "w.t.w", "lwwwl"),
        listOf("<ppp>", "<ppp>", "<ppp>", "<ppp>", "<ppp>"),
    )

    private val legend = mapOf(
        'c' to Piece(Part("cobblestone")),
        'p' to Piece(Part("spruce_planks")),
        'w' to Piece(Part("oak_planks")),
        'l' to Piece(Part("oak_log", mapOf("axis" to "y"))),
        'g' to Piece(Part("glass")),
        's' to stairs("cobblestone_stairs", up = Side.AWAY),
        '<' to stairs("spruce_stairs", up = Side.RIGHT),
        '>' to stairs("spruce_stairs", up = Side.LEFT),
        'D' to door("oak_door"),
        // It hangs on the back wall and points into the room.
        't' to Piece(Part("wall_torch", facing = Side.TOWARDS), heldBy = Cell(0, 0, 1), item = "torch"),
        // Single, so that it never joins a chest beside it.
        'C' to Piece(Part("chest", mapOf("type" to "single"), Side.TOWARDS)),
        // It is read from the front.
        'L' to Piece(Part("lectern", facing = Side.TOWARDS)),
    )

    /** Nobody can order it any more. Databases hold it: one that is not finished goes on, and is free as it was ordered. */
    val HUT = Blueprint("hut", layers(front = "..s.."), legend)

    /** The same with a chest beside the step. The player puts it down first and fills it with the material. */
    val BUILDERS_HUT = Blueprint("builders_hut", layers(front = ".Cs.."), legend, title = "Builder's Hut", core = 'C')

    /** One high room under a gable roof, with a lectern beside its steps. */
    val TOWN_HALL = Blueprint(
        "town_hall",
        listOf(
            listOf("..Lsss...", "ccccccccc", "cpppppppc", "cpppppppc", "cpppppppc", "cpppppppc", "ccccccccc"),
            listOf(".........", "lwwlDlwwl", "w.......w", "w.......w", "w.......w", "w.......w", "lwwlwlwwl"),
            // The torches hang on the logs beside the door and on the back wall.
            listOf("...t.t...", "lggl.lggl", "w.......w", "g.......g", "g.......g", "w.t...t.w", "lwwlwlwwl"),
            listOf(".........", "lwwlwlwwl", "w.......w", "w.......w", "w.......w", "w.......w", "lwwlwlwwl"),
            gable("<wwwwwww>"),
            gable(".<wwgww>."),
            gable("..<www>.."),
            // The ridge.
            gable("...<p>...", inside = "...<p>..."),
        ),
        legend,
        title = "Town Hall",
        core = 'L',
    )

    /** One layer of the roof. Only its front and its back are filled. */
    private fun gable(end: String, inside: String = end.replace(Regex("[wg]"), ".")) =
        listOf(".........", end, inside, inside, inside, inside, end)

    /** A cabin of upright logs under a steep roof, with its chest beside the step. */
    val LUMBERJACKS_HUT = Blueprint(
        "lumberjacks_hut",
        listOf(
            listOf(".C.s...", "ccccccc", "cpppppc", "cpppppc", "cpppppc", "ccccccc"),
            listOf(".......", "lllDlll", "l.....l", "l.....l", "l.....l", "lllllll"),
            listOf(".......", "lgl.lgl", "l.....l", "g.....g", "l..t..l", "lglllgl"),
            listOf(".......", "<lllll>", "<.....>", "<.....>", "<.....>", "<lllll>"),
            listOf(".......", ".<lgl>.", ".<...>.", ".<...>.", ".<...>.", ".<lgl>."),
            listOf(".......", "..<p>..", "..<p>..", "..<p>..", "..<p>..", "..<p>.."),
        ),
        legend,
        title = "Lumberjack's Hut",
        core = 'C',
    )

    /**
     * The lowest level of each in the standard style, by its name. It is good for the title and the core, which all designs of a type share, but not for the
     * ground: see [newest]. A new one is registered with its [graycolonycraft.feature.Feature].
     */
    val all: Map<String, Blueprint> get() = Features.designs.mapValues { it.value.first() }

    fun of(type: String, level: Int, style: String = Blueprint.STYLE): Blueprint? =
        Features.designs[type]?.find { it.level == level && it.style == style }

    /** What a new building of this [type] looks like in this [look], one of [Styles.all]: the large design where there is one. Null: there is none in it. */
    fun newest(type: String, look: String): Blueprint? = of(type, 1, Styles.largeOf(look)) ?: of(type, 1, look)

    /** The same, or the standard look when it is not there in that one. Null: the type is unknown. */
    fun toOrder(type: String, look: String): Blueprint? = newest(type, look) ?: newest(type, Blueprint.STYLE)
}
