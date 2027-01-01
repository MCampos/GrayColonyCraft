package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.building.placesToReach
import graycolonycraft.colony.BlockPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What every design has to keep to, without a server. A test class for new designs extends it with its [buildings], the levels of each type in each
 * style, and gets all tests that are here. That each design is a box and that nothing in it floats is checked when it is made.
 */
abstract class DesignRules(protected val buildings: List<List<Blueprint>>) {
    protected val levels = buildings.flatten()
    private val pairs = buildings.flatMap { it.zipWithNext() }

    private val storage = setOf("chest", "barrel", "furnace", "smoker", "blast_furnace")
    private val used = storage + setOf(
        "lectern", "crafting_table", "composter", "white_bed", "smoker", "cartography_table", "fletching_table", "loom", "cauldron",
        "oak_shelf", "stonecutter", "smithing_table", "grindstone", "anvil",
    )

    protected fun Blueprint.at(cell: Cell) = parts[cell]?.block
    protected fun Blueprint.count(block: String) = steps.count { it.parts.values.first().block == block }
    protected val Blueprint.label get() = "$title $style $level"
    private val Blueprint.isLarge get() = Styles.isLarge(style)
    protected fun Cell.beside(side: Side) = this + Cell(side.dx, 0, side.dz)
    protected fun Side.back() = Side.entries[(ordinal + 2) % 4]

    @Test
    fun `each has its levels in order, four or five of them, and is there in all three styles`() {
        for (one in buildings) {
            assertTrue(one.size in 4..5, "${one.first().label} has ${one.size} levels")
            assertEquals((1..one.size).toList(), one.map { it.level }, one.first().label)
            assertEquals(1, one.distinctBy { it.name to it.style }.size, one.first().label)
        }
        // The first one of a type is what its item places.
        for ((name, own) in buildings.filter { it.first().style != Styles.SMALL }.groupBy { it.first().run { name to isLarge } }) {
            assertEquals(Styles.all.map { it.id }, own.map { Styles.lookOf(it.first().style) }, "$name")
            assertEquals(1, own.map { it.size }.distinct().size, "$name has not as many levels in every style")
        }
    }

    /** What the start of the plugin asks for, and what placing, homes and the store count on. */
    @Test
    fun `in every style a type has the ground, the core, the beds and at least the stores of the standard one`() {
        // The farm that stood in worlds first has a ground of its own. The large one is what the styles go by.
        val standard = levels.filter { Styles.lookOf(it.style) == Blueprint.STYLE }.associateBy { Triple(it.name, it.level, it.isLarge) }
        for (one in levels.filter { it.style != Styles.SMALL }) {
            val like = standard.getValue(Triple(one.name, one.level, one.isLarge))
            assertEquals(like.title, one.title)
            assertEquals(like.width to like.depth, one.width to one.depth, one.label)
            assertEquals(like.core!!.cell to like.core.parts, one.core!!.cell to one.core.parts, one.label)
            assertEquals(like.count("white_bed"), one.count("white_bed"), one.label)
            for (block in storage) assertTrue(one.count(block) >= like.count(block), "${one.label}: ${one.count(block)} $block")
            if (one.name != "guard_tower") assertTrue(one.height <= like.height + 6, "${one.label} is ${one.height} high")
        }
    }

    @Test
    fun `none has more steps than allowed, and each level is richer than the one before`() {
        // These stand in worlds since before there was a limit, and a Town Hall is large in every style. The large field alone has 121 steps.
        val old = setOf(Blueprints.BUILDERS_HUT, Blueprints.LUMBERJACKS_HUT)
        for (first in levels.filter { it.level == 1 && it !in old && it.name != "town_hall" && (it.name != "farm" || it in FARM_LEVELS) && !it.isLarge }) {
            assertTrue(first.steps.size <= 150, "${first.label} has ${first.steps.size} steps")
        }
        // A large one has a floor of 168 blocks at each level, and a roof as large.
        for (one in levels.filter { it.isLarge }) assertTrue(one.steps.size <= if (one.level == 1) 500 else 1600, "${one.label} has ${one.steps.size} steps")
        for (one in levels.filter { !it.isLarge }) assertTrue(one.steps.size <= if (one.level == 5) 500 else 400, "${one.label} has ${one.steps.size} steps")
        for ((lower, higher) in pairs) assertTrue(higher.steps.size > lower.steps.size, higher.label)
        // What a player does not have so early.
        val late = setOf("bookshelf", "bricks", "stone_bricks", "campfire", "carved_pumpkin", "red_wool", "blue_wool", "blast_furnace", "anvil")
        for (one in levels.filter { it.level <= 2 }) assertTrue(one.steps.none { it.item in late }, one.label)
    }

    @Test
    fun `every level has the ground, the core and the doors of the one before`() {
        fun Blueprint.doors() = steps.filter { it.item.endsWith("_door") }.map { it.cell }.toSet()
        for ((lower, higher) in pairs) {
            assertEquals(null, higher.whyNotOn(lower), higher.label)
            assertEquals(0, higher.core!!.cell.y)
            assertTrue(higher.doors().containsAll(lower.doors()), higher.label)
        }
    }

    /** What an upgrade would tear out with something in it, or not notice, or let fall off. */
    @Test
    fun `an upgrade keeps every store and bed, leaves alone what looks the same, and takes no block away from what hangs on it`() {
        fun hangs(item: String) = item in setOf("torch", "lantern", "ladder", "campfire", "anvil", "spruce_sign", "dark_oak_sign") || item.endsWith("_door") || item.endsWith("_carpet")
        for ((lower, higher) in pairs) {
            for ((cell, part) in lower.parts) {
                val next = higher.parts[cell]
                if (part.block in storage || part.block == "white_bed") assertEquals(part, next, "${higher.label} at $cell")
                // A fence or a pane joins what comes beside it by itself.
                val joins = part.block.endsWith("_fence") || part.block == "glass_pane"
                if (part.block == next?.block && !joins) assertEquals(part, next, "${higher.label} at $cell")
            }
            for (step in lower.steps.filter { hangs(it.item) }) {
                if (higher.at(step.cell) != lower.at(step.cell) || step.against.y < 0) continue
                assertEquals(lower.at(step.against), higher.at(step.against), "${higher.label} under ${step.item} at ${step.cell}")
            }
            val kept = lower.parts.count { (cell, part) -> higher.at(cell) == part.block }
            assertTrue(kept * 2 >= lower.parts.size, "${higher.label} keeps $kept of ${lower.parts.size}")
        }
    }

    @Test
    fun `a chest can be opened`() {
        for (one in levels) for (cell in one.parts.filterValues { it.block == "chest" }.keys) {
            val above = one.at(cell + Cell(0, 1, 0))
            // Over a stair, a slab and another chest it opens too: none of them is whole to the game.
            val isOpen = above == null || above == "wall_torch" || one.isLarge && (above == "chest" || above.endsWith("_stairs") || above.endsWith("_slab"))
            assertTrue(isOpen, "${one.label}: $above over the chest at $cell")
        }
    }

    /** What a body goes through. */
    protected fun Blueprint.isOpen(cell: Cell) = at(cell).let {
        it == null || it == "wall_torch" || it == "ladder" || it.endsWith("_door") || it.endsWith("_fence_gate") || it.endsWith("_carpet")
    }

    protected fun Blueprint.canStand(cell: Cell): Boolean {
        val below = at(cell + BELOW)
        val held = at(cell) == "ladder" || cell.y == 0 || !isOpen(cell + BELOW) && !below!!.endsWith("_fence") && below != "water"
        return isOpen(cell) && isOpen(cell + Cell(0, 1, 0)) && held
    }

    /** Where somebody gets on foot from the ground before the front, but not through [shut]. Up only over a stair or a ladder, without a jump. */
    protected fun Blueprint.reached(shut: Cell? = null): Set<Cell> = reached(setOfNotNull(shut))

    private fun Blueprint.reached(shut: Set<Cell>): Set<Cell> {
        val reached = mutableSetOf(Cell(-1, 0, -1))
        val open = ArrayDeque(reached)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            val next = Side.entries.flatMap { side -> (-1..1).map { Cell(from.x + side.dx, from.y + it, from.z + side.dz) } }.filter {
                when (it.y - from.y) {
                    1 -> at(it + BELOW)?.endsWith("_stairs") == true && isOpen(from + Cell(0, 2, 0))
                    -1 -> isOpen(it + Cell(0, 2, 0))
                    else -> true
                }
            } + listOf(from + Cell(0, 1, 0), from + BELOW).filter { at(it) == "ladder" || at(from) == "ladder" && it.y > from.y }
            for (cell in next) {
                if (cell.x !in -1..width || cell.z !in -1..depth || cell.y < 0 || !canStand(cell) && at(cell + BELOW) != "ladder") continue
                if (cell !in shut && isOpen(cell) && isOpen(cell + Cell(0, 1, 0)) && reached.add(cell)) open += cell
            }
        }
        return reached
    }

    @Test
    fun `a person walks from the ground to every bed, chest and place of work, and into the field`() {
        for (one in levels) {
            val reached = one.reached()
            for ((cell, part) in one.parts.filterValues { it.block in used }) {
                // The furnace over a chimney and the head of a bed are reached from beside them too.
                val from = if (part.states["part"] == "head") cell + Cell(0, 0, -1) else cell
                // Of two chests, one on the other, the upper one is reached from where the lower one is.
                val feet = if (one.at(from + BELOW) == "chest") from + BELOW else from
                assertTrue(Side.entries.any { feet.beside(it) in reached }, "${one.label}: nobody gets to the ${part.block} at $cell")
            }
            for (earth in one.parts.filterValues { it.block == "dirt" }.keys.map { it + Cell(0, 1, 0) }) {
                assertTrue(earth in reached, "${one.label} at $earth")
            }
        }
    }

    private fun isWhole(block: String?) =
        block != null && (block in WHOLE || block.endsWith("_planks") || block.endsWith("_log") || block.endsWith("_wool"))

    @Test
    fun `a fence and a pane join their neighbours, and these join them`() {
        for (one in levels) for ((cell, part) in one.parts) {
            val pane = part.block == "glass_pane"
            if (!pane && !part.block.endsWith("_fence")) {
                assertTrue(part.sides.isEmpty(), "${one.label} at $cell")
                continue
            }
            for (side in Side.entries) {
                val beside = one.parts[cell.beside(side)]
                val block = beside?.block.orEmpty()
                // The flag of the oldest Town Hall is drawn without it.
                if (block == "red_wool" && one.style == Blueprint.STYLE) continue
                val like = if (pane) block == "glass_pane" else block.endsWith("_fence") || block.endsWith("_fence_gate")
                val highSide = block.endsWith("_stairs") && beside!!.facing == side.back()
                assertEquals(like || highSide || block == "glass" || isWhole(block), side in part.sides, "${one.label} at $cell to $side: $block")
            }
        }
        // In the front of the field, with the gate on its right and earth behind it.
        assertEquals(setOf(Side.LEFT, Side.RIGHT, Side.AWAY), FARM_LEVELS[1].parts[Cell(8, 0, 0)]!!.sides)
    }

    /** The game makes a corner of a stair by its neighbours, by this rule. */
    private fun Blueprint.isStraight(cell: Cell): Boolean {
        val stair = parts.getValue(cell)
        val facing = stair.facing!!
        fun beside(side: Side) = parts[cell.beside(side)]?.takeIf { it.block.endsWith("_stairs") && it.states["half"] == stair.states["half"] }
        fun turns(side: Side, end: (Side) -> Side): Boolean {
            val other = beside(side)?.facing?.takeIf { it.ordinal % 2 != facing.ordinal % 2 } ?: return false
            return beside(end(other))?.facing != facing
        }
        return !turns(facing) { it.back() } && !turns(facing.back()) { it }
    }

    @Test
    fun `every stair is as straight as it is drawn`() {
        for (one in levels) for ((cell, part) in one.parts) {
            if (part.block.endsWith("_stairs")) assertTrue(one.isStraight(cell), "${one.label} at $cell")
        }
    }

    private val directions = Side.entries.map { Cell(it.dx, 0, it.dz) } + listOf(Cell(0, 1, 0), BELOW)

    /** Slabs and stairs are taken for whole. Light may get past them in the game, so there is rather more of it. */
    private fun Blueprint.isShut(cell: Cell) = at(cell).let { it != null && (isWhole(it) || it.endsWith("_slab") || it.endsWith("_stairs")) }

    private fun Blueprint.isNear(cell: Cell) = cell.x in -1..width && cell.z in -1..depth && cell.y in 0..height

    @Test
    fun `who is behind the door is inside, so that people can hide there`() {
        for (one in levels) {
            // With two side by side both are shut.
            val doors = one.steps.filter { it.item.endsWith("_door") }.map { it.cell }.let { all -> all.filter { it.y == all.minOf(Cell::y) } }
            val door = doors.firstOrNull()
            if (one.name == "status_board") continue
            // The mine is open all round, a warehouse at first, and the standard one with every level.
            if (one.name == "mine" || one.name == "warehouse" && (one.level == 1 || one.style == Blueprint.STYLE)) continue
            assertTrue(door != null, "${one.label} has no door")
            val behind = door!! + Cell(0, 0, 1)
            assertTrue(behind in one.reached() && behind !in one.reached(if (one.isLarge) doors.toSet() else setOf(door)), one.label)
            // Its platform is open, but nobody gets up there from outside.
            if (one.name == "guard_tower") continue
            val outside = mutableSetOf(Cell(-1, 0, -1))
            val open = ArrayDeque(outside)
            while (open.isNotEmpty()) {
                val from = open.removeFirst()
                for (cell in directions.map { from + it }) {
                    val closed = one.at(cell).orEmpty().let { it.endsWith("_door") || it.startsWith("glass") }
                    if (one.isNear(cell) && !one.isShut(cell) && !closed && outside.add(cell)) open += cell
                }
            }
            assertTrue(behind !in outside, one.label)
        }
    }

    /** How light it is at night in each cell that any light gets to. */
    protected fun Blueprint.light(): Map<Cell, Int> {
        val light = mutableMapOf<Cell, Int>()
        for ((cell, part) in parts) SHINES[part.block]?.let { light[cell] = it }
        val open = ArrayDeque(light.keys)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            val next = light.getValue(from) - 1
            for (cell in directions.map { from + it }) {
                if (!isNear(cell) || isShut(cell) || next <= (light[cell] ?: 0)) continue
                light[cell] = next
                open += cell
            }
        }
        return light
    }

    /** A monster needs a whole block below it, two free cells, and no light at all from a block. */
    @Test
    fun `under every roof there is light, so that no monster appears`() {
        for (one in levels) {
            val light = one.light()
            for (cell in one.cells.filter { it.y > 0 && one.isOpen(it) && one.isOpen(it + Cell(0, 1, 0)) }) {
                val floor = one.parts[cell + BELOW] ?: continue
                val holds = isWhole(floor.block) || floor.states["type"] == "top" || floor.states["half"] == "top"
                val covered = (cell.y + 1 until one.height).any { Cell(cell.x, it, cell.z) in one.parts }
                if (holds && covered) assertTrue(cell in light, "${one.label}: it is dark at $cell")
            }
        }
    }

    /**
     * The builder stands beside the building. What is too high for its arm it places from the nearest place below, by its own rule in
     * [placesToReach], and has done so since the first Town Hall. So the height is free, but nothing may be far from the side.
     */
    @Test
    fun `the builder stands at most 6 blocks aside of every step, and what is beyond its arm is only what is high or in the middle`() {
        val site = Site(BlockPosition("w", 0, 64, 0), Look.SOUTH)
        fun Blueprint.beyondTheArm() = steps.map { it.cell }.filter { cell ->
            val block = site.at(cell)
            val place = site.placesToReach(block, this).first()
            val aside = (block.x - place.x) * (block.x - place.x) + (block.z - place.z) * (block.z - place.z)
            // 8 in the middle of a large building, 6 in that of the large field, 5 everywhere else.
            val most = if (isLarge) 8 else if (name == "farm" && this !in FARM_LEVELS) 6 else 5
            assertTrue(aside <= most * most, "$label at $cell")
            val up = block.y + 0.5 - (place.y + 1.62)
            aside + up * up > 4.5 * 4.5
        }
        for (one in levels) for (cell in one.beyondTheArm()) {
            val inside = minOf(cell.x, one.width - 1 - cell.x, cell.z, one.depth - 1 - cell.z)
            assertTrue(cell.y >= 4 || inside >= 3, "${one.label} at $cell")
        }
    }

    private companion object {
        /** Beside planks, logs and wool. */
        val WHOLE = setOf(
            "cobblestone", "stone_bricks", "bricks", "dirt", "hay_block", "barrel", "furnace", "smoker", "crafting_table", "bookshelf",
            "cartography_table", "fletching_table", "loom", "blast_furnace", "smithing_table", "andesite",
        )
        val SHINES = mapOf("wall_torch" to 14, "lantern" to 15, "campfire" to 15)
    }
}
