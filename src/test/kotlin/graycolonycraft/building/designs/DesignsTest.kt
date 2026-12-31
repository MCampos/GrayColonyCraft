package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.colony.BlockPosition
import graycolonycraft.farm.fieldOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val later = listOf(COURIERS_HUT_LEVELS, FISHERS_HUT_LEVELS, COOKHOUSE_LEVELS, GUARD_TOWER_LEVELS, STATUS_BOARD_LEVELS).flatten()

/** The first twelve buildings: all [DesignRules], and what is special to each. */
class DesignsTest : DesignRules(Designs.all.values + (STYLED_LEVELS + later).groupBy { it.name to it.style }.values + listOf(FARM_LEVELS)) {
    @Test
    fun `there are levels of each of the seven buildings, and those that stand in worlds are the first ones`() {
        assertEquals(
            listOf("builders_hut", "town_hall", "lumberjacks_hut", "warehouse", "residence", "farm", "mine"), Designs.all.keys.toList(),
        )
        for ((name, all) in Designs.all) {
            assertEquals(setOf(name to Blueprint.STYLE), all.map { it.name to it.style }.toSet())
        }
        for (old in listOf(Blueprints.BUILDERS_HUT, Blueprints.TOWN_HALL, Blueprints.LUMBERJACKS_HUT)) {
            assertSame(old, Designs.all[old.name]!!.first())
        }
    }

    @Test
    fun `these types are there, and each starts with its own block`() {
        val styles = listOf("standard", "medieval", "nordic")
        assertEquals(Designs.all.keys.flatMap { name -> styles.drop(1).map { name to it } }.toSet(), STYLED_LEVELS.map { it.name to it.style }.toSet())
        assertEquals(setOf("farm" to Styles.SMALL), FARM_LEVELS.map { it.name to it.style }.toSet())
        assertEquals(37, buildings.size)
        assertEquals(FARM_LEVELS.map { it.core!!.cell }, LARGE_FARM_LEVELS.take(4).map { it.core!!.cell })
        assertEquals(
            listOf("couriers_hut" to "chest", "fishers_hut" to "barrel", "cookhouse" to "furnace", "guard_tower" to "chest", "status_board" to "oak_shelf"),
            later.map { it.name to it.core!!.item }.distinct(),
        )
    }

    /** It stays at level 4, also when the large one gets a fifth. */
    @Test
    fun `the small farm has four levels`() = assertEquals(4, FARM_LEVELS.size)

    /** A list that ends at 4 would pass every other test here. */
    @Test
    fun `each of the twelve types has a fifth level in every style`() {
        val types = Designs.all.keys + later.map { it.name }
        assertEquals(12, types.size)
        val fifth = levels.filter { it.level == 5 }
        assertEquals(types.flatMap { type -> Styles.all.map { type to it.id } }.toSet(), fifth.map { it.name to it.style }.toSet())
        assertEquals(36, fifth.size)
    }

    @Test
    fun `each has the beds, chests and water that its work needs`() {
        assertEquals(listOf(4, 8, 12, 16, 20), WAREHOUSE_LEVELS.map { it.count("chest") })
        // One bed for each level.
        for (homes in buildings.filter { it.first().name == "residence" }) {
            assertEquals(listOf(1, 2, 3, 4, 5), homes.map { it.count("white_bed") }, homes.first().label)
        }
        assertTrue(levels.none { it.name != "residence" && it.count("white_bed") > 0 })
        val stores = mapOf(
            "mine" to mapOf("barrel" to listOf(1, 2, 3, 4, 5)),
            "cookhouse" to mapOf("barrel" to listOf(1, 2, 2, 3, 4), "furnace" to listOf(1, 1, 2, 2, 3)),
            "farm" to mapOf("barrel" to listOf(1, 2, 3, 3, 4)),
            "couriers_hut" to mapOf("chest" to listOf(1, 2, 3, 4, 5)),
            "fishers_hut" to mapOf("barrel" to listOf(1, 2, 2, 3, 4)),
            "guard_tower" to mapOf("chest" to listOf(1, 1, 2, 2, 3)),
            "warehouse" to mapOf("chest" to listOf(4, 8, 12, 16, 20)),
        )
        for (own in buildings.filter { it.first() !in FARM_LEVELS }) for ((block, counts) in stores[own.first().name].orEmpty()) {
            assertEquals(counts, own.map { it.count(block) }, "${own.first().label}: $block")
        }
        assertEquals(listOf(1, 2, 2, 2), FARM_LEVELS.map { it.count("barrel") })
        val farms = levels.filter { it.name == "farm" }
        fun Blueprint.field() = parts.filterValues { it.block == "dirt" }.keys
        for (farm in farms) {
            val field = farm.field()
            val water = farm.parts.filterValues { it.block == "water" }.keys.single()
            val small = farm in FARM_LEVELS
            assertEquals(if (!small) 80 else if (farm.level == 1) 33 else 47, field.size)
            assertEquals(field.size, fieldOf(farm).size)
            assertEquals((if (small) FARM_LEVELS else LARGE_FARM_LEVELS)[farm.level - 1].field(), field, farm.label)
            // As far as water reaches in the game.
            assertTrue(field.all { it.y == 0 && maxOf(Math.abs(it.x - water.x), Math.abs(it.z - water.z)) <= 4 }, farm.label)
            val before = farm.steps.takeWhile { it.item != "water_bucket" }.flatMap { it.parts.keys }
            assertTrue(Side.entries.all { water.beside(it) in before }, farm.label)
            // The crops. An upgrade could not put anything where one grows.
            for (one in farms.filter { it in FARM_LEVELS == small }) assertTrue(field.none { it + Cell(0, 1, 0) in one.parts }, "${one.label} on ${farm.label}")
        }
    }

    /** The step takes the place of a post and not of a plant. From its lower half nobody may get over the fence beside it. */
    @Test
    fun `the large field has a fence all round, and only one way in, over a step and through the gate`() {
        for (farm in levels.filter { it.name == "farm" && it !in FARM_LEVELS }) {
            val field = farm.parts.filterValues { it.block == "dirt" || it.block == "water" }.keys
            val round = field.flatMap { cell -> Side.entries.map { cell.beside(it) } }.filter { it !in field }.toSet()
            val step = round.single { farm.at(it)?.endsWith("_fence") != true }
            assertEquals("cobblestone_stairs" to Side.AWAY, farm.at(step) to farm.parts[step]!!.facing, farm.label)
            val gate = step + Cell(0, 1, 0)
            assertTrue(farm.at(gate)!!.endsWith("_fence_gate"), farm.label)
            assertTrue(listOf(Side.LEFT, Side.RIGHT).all { farm.at(gate.beside(it))?.endsWith("_fence") == true }, farm.label)
            assertTrue(farm.reached(shut = gate).none { it + BELOW in field }, farm.label)
        }
    }

    /**
     * In the first versions a Residence had 2, 4, 6 and 8 beds. One that stands is complete all the same, and all its beds stay whole: where one is too many,
     * the plan has furniture that a bed counts for, from there on the same at every level, or a bed at last.
     */
    @Test
    fun `a Residence with the beds of before is complete at its level, and no upgrade needs a place that such a bed has`() {
        val first = listOf(Cell(1, 1, 4), Cell(5, 1, 4))
        val second = first + listOf(Cell(2, 1, 4), Cell(4, 1, 4))
        val third = second + listOf(Cell(1, 4, 4), Cell(5, 4, 4))
        val former = listOf(first, second, third, third + listOf(Cell(2, 4, 4), Cell(4, 4, 4)))
        for ((i, beds) in former.withIndex()) for (foot in beds) {
            val both = listOf(foot, foot + Cell(0, 0, 1))
            for (design in RESIDENCE_LEVELS.drop(i)) {
                val parts = both.map { design.parts[it]!! }
                val asBed = parts.map { it.block to it.states["part"] } == listOf("white_bed" to "foot", "white_bed" to "head")
                assertTrue(asBed || parts.all { it.block != "white_bed" && "white_bed" in it.alsoFine }, "${design.label} at $foot")
            }
            // Another piece of furniture would take the place of the bed, and give the wrong thing back for it.
            for ((lower, higher) in RESIDENCE_LEVELS.drop(i).zipWithNext()) for (cell in both) {
                assertTrue(higher.at(cell) == "white_bed" || higher.parts[cell] == lower.parts[cell], "${higher.label} at $cell")
            }
        }
        // Nowhere else a bed counts for something.
        val places = former.last().flatMap { listOf(it, it + Cell(0, 0, 1)) }
        for (one in levels) for ((cell, part) in one.parts) {
            if ("white_bed" in part.alsoFine) assertTrue(one in RESIDENCE_LEVELS && cell in places, "${one.label} at $cell")
        }
    }

    /** What is written on them stays, and nobody has to learn a new place for it. */
    @Test
    fun `an upgrade of the board leaves every sign where it is, and somebody can stand before each`() {
        for (boards in buildings.filter { it.first().name == "status_board" }) {
            assertEquals(listOf(6, 6, 9, 12, 12), boards.map { frontSignsOf(it).size })
            assertEquals(listOf(0, 10, 15, 20, 25), boards.map { backSignsOf(it).size })
            for ((lower, higher) in boards.zipWithNext()) {
                assertEquals(frontSignsOf(lower), frontSignsOf(higher).take(frontSignsOf(lower).size))
                assertEquals(backSignsOf(lower), backSignsOf(higher).take(backSignsOf(lower).size))
                for (sign in frontSignsOf(lower) + backSignsOf(lower)) for (cell in listOf(sign, sign.copy(z = 1))) {
                    assertEquals(lower.parts[cell], higher.parts[cell], "${higher.label} at $cell")
                }
            }
            // From left to right for who reads them, and first the row at the height of the eyes and the one above it.
            assertEquals(listOf(Cell(2, 2, 0), Cell(3, 2, 0), Cell(4, 2, 0), Cell(2, 1, 0)), frontSignsOf(boards.last()).take(4))
            assertEquals(listOf(Cell(5, 2, 2), Cell(4, 2, 2)), backSignsOf(boards.last()).take(2))
        }
    }

    @Test
    fun `the tower grows with each level, and a guard gets onto its platform`() {
        for (tower in later.filter { it.name == "guard_tower" }) {
            val floor = 1 + 3 * tower.level
            val places = tower.reached().filter { it.y >= floor && tower.canStand(it) }
            assertTrue(places.size >= 8, "${tower.label}: ${places.size} places")
            assertEquals(setOf(floor), places.map { it.y }.toSet(), tower.label)
        }
    }

    @Test
    fun `the shaft of the mine is open, fenced all round, and has a ladder behind the gate`() {
        for (mine in levels.filter { it.name == "mine" }) {
            assertTrue(MINE_SHAFT.all { mine.at(it) == if (it == MINE_LADDER) "ladder" else null }, mine.label)
            val around = MINE_SHAFT.flatMap { cell -> Side.entries.map { cell + Cell(it.dx, 1, it.dz) } }.filter { it + BELOW !in MINE_SHAFT }
            val gates = around.filter { mine.at(it)?.endsWith("_fence") != true }
            assertEquals(listOf(MINE_LADDER + Cell(0, 1, -1)), gates, mine.label)
            assertEquals(mapOf("open" to "false"), mine.parts[gates.single()]!!.states)
            // Round the fence on both sides, and through the gate.
            val ways = (2..4).flatMap { listOf(Cell(1, 1, it), Cell(7, 1, it)) } + gates
            assertTrue(mine.reached().containsAll(ways), mine.label)
            // The ladder is there before anybody digs, and goes on below.
            assertEquals(MINE_LADDER + Cell(0, 0, -1), mine.steps.single { it.cell == MINE_LADDER }.against)
        }
    }

    // ---- States. What is drawn otherwise than the game has it never stands right.

    // ---- Safe inside

    /** What the crafters work at. The game joins a fence to a whole block only, and an anvil without a block below it falls. */
    @Test
    fun `the tables and ovens of the crafters have their letters`() {
        val row = levels("shop", "Shop", 'X', listOf("....... ccccccc X......", "....... mfOfYfQ .......")).single()
        val site = Site(BlockPosition("w", 0, 64, 0), Look.SOUTH)
        fun Blueprint.said(x: Int) = site.blockString(parts.getValue(Cell(x, 1, 1)))
        assertEquals("minecraft:stonecutter[facing=north]", row.said(0))
        assertEquals("minecraft:blast_furnace[facing=north]", row.said(2))
        assertEquals("minecraft:smithing_table", row.said(4))
        assertEquals("minecraft:grindstone[face=floor,facing=north]", row.said(6))
        assertEquals(listOf(setOf(Side.RIGHT), setOf(Side.LEFT, Side.RIGHT), setOf(Side.LEFT)), listOf(1, 3, 5).map { row.parts.getValue(Cell(it, 1, 1)).sides })
        val anvil = levels("shop", "Shop", 'X', listOf("Xc", ".Z")).single()
        val step = anvil.steps.single { it.item == "anvil" }
        assertEquals(Cell(1, 0, 0), step.against)
        // A used one is as good as a new one.
        assertEquals(setOf("chipped_anvil", "damaged_anvil"), step.parts.values.single().alsoFine)
    }
}
