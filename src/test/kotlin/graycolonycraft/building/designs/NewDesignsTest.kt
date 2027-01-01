package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import graycolonycraft.building.Styles
import graycolonycraft.feature.Features
import graycolonycraft.hutsign.signPlaces
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import kotlin.math.abs

private val new = listOf(CRUSHER_LEVELS, COMPOSTER_LEVELS, SCHOOL_LEVELS).flatten()

/** Crusher, Composter and School: all [DesignRules], the places for those who work and learn there, and that nobody can order them yet. */
class NewDesignsTest : DesignRules(new.groupBy { it.name to it.style }.values.toList()) {
    private fun of(name: String) = new.filter { it.name == name }

    private fun Blueprint.cellsOf(block: String) = parts.filterValues { it.block == block }.keys

    private fun Blueprint.door() = steps.filter { it.item.endsWith("_door") }.minBy { it.cell.y }.cell

    @Test
    fun `these three are there with five levels in three styles, and each starts with its own block`() {
        assertEquals(listOf("crusher" to "barrel", "composter" to "barrel", "school" to "chest"), new.map { it.name to it.core!!.item }.distinct())
        assertEquals(listOf("Crusher", "Composter", "School"), new.map { it.title }.distinct())
        assertEquals(9, buildings.size)
        assertTrue(buildings.all { it.size == 5 })
    }

    @Test
    fun `their containers grow with the level, and none has an oven, a bed or water`() {
        val counts = mapOf("crusher" to listOf(1, 2, 3, 4, 5), "composter" to listOf(1, 2, 3, 4, 5), "school" to listOf(1, 1, 2, 2, 3))
        for (one in new) {
            assertEquals(counts.getValue(one.name)[one.level - 1], one.count("chest") + one.count("barrel"), one.label)
            for (block in listOf("furnace", "smoker", "blast_furnace", "white_bed", "water", "campfire")) assertEquals(0, one.count(block), "${one.label}: $block")
        }
    }

    @Test
    fun `the grindstone of the Crusher is in the tower, at the same place at every level, with room beside it`() {
        for (one in of("crusher")) {
            assertEquals(setOf(CRUSHER_GRINDSTONE), one.cellsOf("grindstone"), one.label)
            assertEquals(of("crusher").first().parts[CRUSHER_GRINDSTONE], one.parts[CRUSHER_GRINDSTONE], one.label)
            assertTrue(Side.entries.any { CRUSHER_PLACE.beside(it) == CRUSHER_GRINDSTONE })
            assertTrue(one.canStand(CRUSHER_PLACE) && CRUSHER_PLACE in one.reached() && CRUSHER_PLACE !in one.reached(shut = one.door()), one.label)
            // It is not the hut of the stonemason.
            assertEquals(0, one.count("stonecutter"), one.label)
        }
    }

    @Test
    fun `there is a composter for each level, and each has a place of its own beside it`() {
        assertEquals(5, COMPOSTER_PLACES.toSet().size)
        assertEquals(COMPOSTER_BINS.size, COMPOSTER_PLACES.size)
        for (one in of("composter")) {
            assertEquals(COMPOSTER_BINS.take(one.level).toSet(), one.cellsOf("composter"), one.label)
            val reached = one.reached()
            for ((bin, place) in COMPOSTER_BINS.zip(COMPOSTER_PLACES).take(one.level)) {
                assertTrue(Side.entries.any { bin.beside(it) == place }, "$bin and $place")
                assertTrue(one.canStand(place) && place in reached, "${one.label}: $place")
                // What goes into it comes from above.
                assertTrue(bin + Cell(0, 1, 0) !in one.parts || one.at(bin + Cell(0, 1, 0)) == "wall_torch", "${one.label} over $bin")
            }
        }
    }

    @Test
    fun `the School has a teacher at the lectern, and two pupils more with each level, each with a chair, a desk and a place`() {
        assertEquals(10, SCHOOL_SEATS.map { it.chair }.toSet().size)
        assertEquals(10, SCHOOL_SEATS.map { it.place }.toSet().size)
        for (one in of("school")) {
            val reached = one.reached()
            fun isPlace(cell: Cell) = one.canStand(cell) && cell in reached && cell !in one.reached(shut = one.door())
            assertEquals(setOf(SCHOOL_LECTERN), one.cellsOf("lectern"), one.label)
            // It is read from the side of the teacher.
            assertEquals(SCHOOL_TEACHER, SCHOOL_LECTERN.beside(one.parts.getValue(SCHOOL_LECTERN).facing!!), one.label)
            assertTrue(isPlace(SCHOOL_TEACHER), one.label)
            val seats = schoolSeats(one.level)
            assertEquals(2 * one.level, seats.size)
            assertTrue(SCHOOL_TEACHER !in seats.map { it.place })
            for (seat in seats) {
                val chair = one.parts.getValue(seat.chair)
                assertTrue(chair.block.endsWith("_stairs") && chair.states["half"] == "bottom" && chair.facing == Side.RIGHT, "${one.label}: $chair")
                assertTrue(one.at(seat.chair.beside(Side.LEFT))!!.endsWith("_slab"), "${one.label}: no desk at ${seat.chair}")
                assertTrue(Side.entries.any { seat.chair.beside(it) == seat.place } && isPlace(seat.place), "${one.label}: ${seat.place}")
            }
            // A stair of the roof may be there, which looks another way.
            for (later in SCHOOL_SEATS - seats.toSet()) assertTrue(one.parts[later.chair]?.facing != Side.RIGHT, "${one.label}: ${later.chair}")
            assertEquals(one.level >= 3, one.count("bookshelf") > 0, one.label)
            assertTrue(one.count("glass_pane") >= 5, one.label)
        }
    }

    /** A feature knows them by their cells, so they may not go away in between. */
    @Test
    fun `what is worked at stays where it is at every later level`() {
        val kinds = setOf("grindstone", "composter", "lectern")
        for (levels in buildings) for ((lower, higher) in levels.zipWithNext()) {
            for ((cell, part) in lower.parts.filterValues { it.block in kinds }) assertEquals(part, higher.parts[cell], "${higher.label} at $cell")
        }
    }

    /** Only the first days: no lamps of iron nuggets, no wool, nothing of much iron. */
    @Test
    fun `level 1 needs nothing that a young colony cannot make by hand`() {
        val allowed = Regex("cobblestone.*|.*_(planks|log|stairs|slab|fence|door)|glass|glass_pane|torch|chest|barrel|crafting_table|grindstone|composter|lectern")
        for (one in new.filter { it.level == 1 }) assertEquals(emptyList<String>(), one.steps.map { it.item }.distinct().filterNot(allowed::matches), one.label)
    }

    @Test
    fun `nothing falls, nothing is rare, and the game has every block`() {
        MockBukkit.mock()
        try {
            for (one in new) for (part in one.parts.values.distinct()) {
                val type = Material.matchMaterial(part.block)
                assertTrue(type != null && type.isBlock && !type.hasGravity(), "${one.label}: ${part.block}")
            }
        } finally {
            MockBukkit.unmock()
        }
        val rare = Regex(".*(diamond|emerald|gold|netherite|copper|quartz|deepslate|prismarine|nether|end_|purpur|obsidian|amethyst|bell|iron|anvil).*")
        assertEquals(emptyList<String>(), new.flatMap { it.steps }.map { it.item }.distinct().filter(rare::matches))
    }

    /** What is under a roof is dark at night also where the ground is the floor. Animals come on grass only, and there is none in them. */
    @Test
    fun `the ground below a roof is lit too, and there is no earth for animals`() {
        for (one in new) {
            val lamps = one.parts.filterValues { it.block == "lantern" || it.block == "wall_torch" }.keys
            for (cell in one.cells.filter { it.y == 0 && one.isOpen(it) && one.isOpen(it + Cell(0, 1, 0)) }) {
                if ((1 until one.height).none { Cell(cell.x, it, cell.z) in one.parts }) continue
                // Around a corner it is a little further, so less than a lamp reaches.
                assertTrue(lamps.any { abs(it.x - cell.x) + abs(it.y - cell.y) + abs(it.z - cell.z) <= 10 }, "${one.label}: it is dark at $cell")
            }
            assertTrue(one.parts.values.none { it.block == "dirt" || it.block == "grass_block" }, one.label)
        }
    }

    @Test
    fun `there is room for the sign of the hut near the door`() {
        for (one in new) {
            val places = one.signPlaces()
            assertTrue(places.size >= 4, "${one.label}: ${places.size} places")
            val (door, sign) = one.door() to places.first().cell
            assertTrue(abs(door.x - sign.x) + abs(door.z - sign.z) <= 4, "${one.label}: $sign")
        }
    }

    /** All lists, menus, recipes and orders go by [Features] and [Blueprints]. Goes away when the features of these buildings come. */
    @Test
    fun `no player can see or order them yet`() {
        MockBukkit.mock()
        try {
            val recipes = Features.standard.flatMap { it.recipes() }.map { it.design.name }
            assertTrue(recipes.size > 15)
            for (name in new.map { it.name }.distinct()) {
                assertTrue(name !in Features.designs && name !in Features.workplaces && name !in Blueprints.all && name !in Designs.all, name)
                assertTrue(Features.standard.none { feature -> feature.designs.any { it.name == name } || name in feature.most }, name)
                assertTrue(name !in recipes, name)
                assertEquals(emptyList<String>(), Styles.of(name).map { it.id })
                assertTrue(Styles.all.none { Blueprints.newest(name, it.id) != null }, name)
            }
        } finally {
            MockBukkit.unmock()
        }
    }

    /** What the start of the plugin asks of designs, so that the features can take these as they are. */
    @Test
    fun `a feature can take them as they are`() {
        for ((lower, higher) in buildings.flatMap { it.zipWithNext() }) assertEquals(null, higher.whyNotOn(lower), higher.label)
        for ((name, all) in new.groupBy { it.name }) for (one in all) {
            assertTrue(one.hasGroundOf(all.first()), one.label)
            assertTrue(Cell(0, 1, 0) + one.core!!.cell !in one.parts || one.core.item == "barrel", "$name: something over the chest")
            assertTrue(one.core.cell + BELOW !in one.parts)
        }
    }
}
