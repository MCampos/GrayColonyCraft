package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Side
import graycolonycraft.building.Styles

// What all designs in this package are drawn with.

/** What a style builds with. Everything that is not in here is the same in all of them. */
private class Materials(
    /** Of the frame, and of whole walls. */
    val log: String,
    /** Between the logs of a frame. */
    val filling: String,
    val floor: String,
    /** The wood of roofs, stairs, slabs, fences and tables. */
    val trim: String,
    val door: String,
    val chimney: String,
    /** The colour of carpets and flags. */
    val dye: String,
)

private val standard = Materials("oak_log", "oak_planks", "spruce_planks", "spruce", "oak_door", "bricks", "red")

private val materials = mapOf(
    Blueprint.STYLE to standard,
    Styles.SMALL to standard,
    MEDIEVAL to Materials("dark_oak_log", "birch_planks", "spruce_planks", "dark_oak", "dark_oak_door", "bricks", "red"),
    NORDIC to Materials("spruce_log", "spruce_planks", "oak_planks", "spruce", "spruce_door", "cobblestone", "blue"),
)

private fun single(block: String, states: Map<String, String> = emptyMap(), facing: Side? = null) = Piece(Part(block, states, facing))

private fun stairs(block: String, up: Side, half: String = "bottom") = single(block, mapOf("half" to half, "shape" to "straight"), up)

private fun slab(block: String, half: String) = single(block, mapOf("type" to half))

private val chest = single("chest", mapOf("type" to "single"), Side.TOWARDS)

/** Of two that are one. The left half is on the left for who looks the way the chest does, so its other half is to the right of it. */
private fun half(type: String, facing: Side) = single("chest", mapOf("type" to type), facing)

private val barrel = single("barrel", mapOf("facing" to "up"))
private val furnace = single("furnace", facing = Side.TOWARDS)

private fun door(block: String, hinge: String = "left") = Piece(
    mapOf(
        Cell(0, 0, 0) to Part(block, mapOf("half" to "lower", "hinge" to hinge), Side.AWAY),
        Cell(0, 1, 0) to Part(block, mapOf("half" to "upper", "hinge" to hinge), Side.AWAY),
    ),
    heldBy = BELOW,
)

/** Its foot is in the cell of the letter, its head behind it. That cell stays a dot in the drawing. */
private val bed = Piece(
    mapOf(
        Cell(0, 0, 0) to Part("white_bed", mapOf("part" to "foot"), Side.AWAY),
        Cell(0, 0, 1) to Part("white_bed", mapOf("part" to "head"), Side.AWAY),
    ),
)

private const val PANE = "glass_pane"

/**
 * The same letters mean the same in every design here, and in the first level of the three oldest buildings: the same block, or the same part of
 * a house in the wood of its style.
 */
private fun lettersOf(its: Materials) = mapOf(
    'c' to single("cobblestone"),
    '#' to single("stone_bricks"),
    '9' to single("andesite"),
    'k' to single(its.chimney),
    'p' to single(its.floor),
    'w' to single(its.filling),
    'P' to single("${its.trim}_planks"),
    // Logs: upright, from left to right, from front to back.
    'l' to single(its.log, mapOf("axis" to "y")),
    '-' to single(its.log, mapOf("axis" to "x")),
    '/' to single(its.log, mapOf("axis" to "z")),
    'g' to single("glass"),
    '|' to single(PANE),
    // Grass grows over it, and the farmer hoes it.
    'd' to Piece(Part("dirt", alsoFine = setOf("grass_block", "farmland"))),
    'y' to single("hay_block", mapOf("axis" to "y")),
    'R' to single("${its.dye}_wool"),
    'e' to single("oak_leaves", mapOf("persistent" to "true")),
    // Roofs. A stair faces the way it leads up.
    's' to stairs("cobblestone_stairs", up = Side.AWAY),
    'q' to stairs("cobblestone_stairs", up = Side.TOWARDS),
    '<' to stairs("${its.trim}_stairs", up = Side.RIGHT),
    '>' to stairs("${its.trim}_stairs", up = Side.LEFT),
    '^' to stairs("${its.trim}_stairs", up = Side.AWAY),
    'v' to stairs("${its.trim}_stairs", up = Side.TOWARDS),
    'S' to slab("${its.trim}_slab", "bottom"),
    'z' to slab("${its.trim}_slab", "top"),
    '_' to slab("cobblestone_slab", "bottom"),
    '=' to slab("cobblestone_slab", "top"),
    // Upside down, under what juts out.
    '(' to stairs("${its.trim}_stairs", up = Side.RIGHT, half = "top"),
    ')' to stairs("${its.trim}_stairs", up = Side.LEFT, half = "top"),
    '{' to stairs("${its.trim}_stairs", up = Side.AWAY, half = "top"),
    '}' to stairs("${its.trim}_stairs", up = Side.TOWARDS, half = "top"),
    // Ways. One ladder hangs on the block behind it, the other on the block before it.
    'D' to door(its.door),
    // To the right of the other one.
    '!' to door(its.door, hinge = "right"),
    'G' to single("${its.trim}_fence_gate", mapOf("open" to "false"), Side.AWAY),
    'f' to single("${its.trim}_fence"),
    'h' to Piece(Part("ladder", facing = Side.TOWARDS), heldBy = Cell(0, 0, 1)),
    'H' to Piece(Part("ladder", facing = Side.AWAY), heldBy = Cell(0, 0, -1)),
    // Light. The torches hang as the ladders do. The campfire is for the smoke of a chimney.
    't' to Piece(Part("wall_torch", facing = Side.TOWARDS), heldBy = Cell(0, 0, 1), item = "torch"),
    'T' to Piece(Part("wall_torch", facing = Side.AWAY), heldBy = Cell(0, 0, -1), item = "torch"),
    'n' to Piece(Part("lantern", mapOf("hanging" to "true")), heldBy = Cell(0, 1, 0)),
    'N' to Piece(Part("lantern", mapOf("hanging" to "false")), heldBy = BELOW),
    'K' to Piece(Part("campfire", mapOf("lit" to "true"), Side.AWAY), heldBy = BELOW),
    // Furniture. C, B, F and L start a building; the same block elsewhere in it has another letter.
    'C' to chest,
    'X' to chest,
    // Double ones along a wall, the nearer half and the one behind it: they look to the right, or to the left.
    '4' to half("right", Side.RIGHT),
    '5' to half("left", Side.RIGHT),
    '6' to half("left", Side.LEFT),
    '7' to half("right", Side.LEFT),
    'B' to barrel,
    'a' to barrel,
    'F' to furnace,
    'i' to furnace,
    'L' to single("lectern", facing = Side.TOWARDS),
    // That of a teacher, who reads it from the left.
    '8' to single("lectern", facing = Side.LEFT),
    'b' to bed,
    'x' to single("crafting_table"),
    'u' to single("bookshelf"),
    'o' to single("composter"),
    'j' to single("carved_pumpkin", facing = Side.TOWARDS),
    'r' to Piece(Part("${its.dye}_carpet"), heldBy = BELOW),
    'I' to single("smoker", facing = Side.TOWARDS),
    'U' to single("cauldron"),
    'A' to single("cartography_table"),
    'J' to single("fletching_table"),
    'M' to single("loom", facing = Side.TOWARDS),
    // Of the crafters. The anvil is seen with its long side; a used one counts as this one.
    'm' to single("stonecutter", facing = Side.TOWARDS),
    'O' to single("blast_furnace", facing = Side.TOWARDS),
    'Y' to single("smithing_table"),
    'Q' to single("grindstone", mapOf("face" to "floor"), Side.TOWARDS),
    'Z' to Piece(Part("anvil", facing = Side.RIGHT, alsoFine = setOf("chipped_anvil", "damaged_anvil")), heldBy = BELOW),
    // The Status Board: the shelf that starts it, and signs that hang as the torches do.
    'E' to single("oak_shelf", facing = Side.TOWARDS),
    'W' to Piece(Part("${its.trim}_wall_sign", facing = Side.TOWARDS), heldBy = Cell(0, 0, 1), item = "${its.trim}_sign"),
    'V' to Piece(Part("${its.trim}_wall_sign", facing = Side.AWAY), heldBy = Cell(0, 0, -1), item = "${its.trim}_sign"),
    // A carpet, a chair and a table where a Residence had one of its beds in the first versions. Such a bed stays where it stands.
    '1' to Piece(Part("${its.dye}_carpet", alsoFine = setOf("white_bed")), heldBy = BELOW),
    '2' to Piece(Part("${its.trim}_stairs", mapOf("half" to "bottom", "shape" to "straight"), Side.TOWARDS, alsoFine = setOf("white_bed"))),
    '3' to Piece(Part("${its.trim}_slab", mapOf("type" to "top"), alsoFine = setOf("white_bed"))),
    // It needs a block on each of its four sides.
    '~' to Piece(Part("water"), item = "water_bucket"),
)

/** A fence and a pane join these on every side, and all planks and logs. */
private val joined = setOf(
    "cobblestone", "stone_bricks", "bricks", "glass", "dirt", "hay_block", "barrel", "furnace", "crafting_table", "bookshelf", "smoker",
    "cartography_table", "fletching_table", "loom", "blast_furnace", "smithing_table", "andesite",
)

/** The first of 16 characters for a fence with its sides, and of 16 for a pane, from the area that Unicode leaves free. */
private const val FENCES = '\uE000'
private const val PANES = '\uE010'

private fun withSides(block: String, first: Char) = (0 until 16).associate { bits ->
    first + bits to Piece(Part(block, sides = Side.entries.filter { bits shr it.ordinal and 1 == 1 }.toSet()))
}

private class Legend(private val style: String) {
    private val its = materials.getValue(style)
    private val letters = lettersOf(its)
    val all = letters + withSides("${its.trim}_fence", FENCES) + withSides(PANE, PANES)

    /** Whether a fence or a pane, which [key] says, joins on its [side] what [beside] stands for. */
    private fun joins(key: Char, side: Side, beside: Char?): Boolean {
        val part = letters[beside]?.parts?.values?.first() ?: return false
        val block = part.block
        return when {
            block in joined || block.endsWith("_planks") || block.endsWith("_log") -> true
            // Only the high side of a stair is whole.
            block.endsWith("_stairs") -> part.facing!!.ordinal == (side.ordinal + 2) % 4
            // The flag of the standard Town Hall was drawn without it, and stays as it stands in worlds.
            block.endsWith("_wool") -> style != Blueprint.STYLE
            key == '|' -> block == PANE
            else -> block.endsWith("_fence") || block.endsWith("_fence_gate")
        }
    }

    /** [layers] with each fence and each pane as the character that has the right sides. */
    fun join(layers: List<List<String>>): List<List<String>> = layers.map { rows ->
        rows.mapIndexed { z, row ->
            row.mapIndexed { x, key ->
                val first = when (key) {
                    'f' -> FENCES
                    '|' -> PANES
                    else -> return@mapIndexed key
                }
                first + Side.entries.filter { joins(key, it, rows.getOrNull(z + it.dz)?.getOrNull(x + it.dx)) }.sumOf { 1 shl it.ordinal }
            }.joinToString("")
        }
    }
}

private val legends = materials.keys.associateWith(::Legend)

/**
 * The levels of a building from [first] on. Each has its layers from the floor up, one line for each: the rows from front to back, with a space
 * between them.
 */
internal fun levels(
    name: String, title: String, core: Char, vararg levels: List<String>, first: Int = 1, style: String = Blueprint.STYLE,
): List<Blueprint> {
    val legend = legends.getValue(Styles.lookOf(style))
    return levels.mapIndexed { i, layers -> Blueprint(name, legend.join(layers.map { it.split(' ') }), legend.all, title, core, first + i, style) }
}

/** The levels after [level1], which was there before this package and stands in worlds. */
internal fun levelsAfter(level1: Blueprint, core: Char, vararg levels: List<String>): List<Blueprint> =
    listOf(level1) + levels(level1.name, level1.title, core, *levels, first = 2)
