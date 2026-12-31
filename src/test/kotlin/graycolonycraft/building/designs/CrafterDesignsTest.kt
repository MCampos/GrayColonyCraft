package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val crafters = listOf(SAWMILL_LEVELS, STONEMASONS_HUT_LEVELS, SMELTERY_LEVELS, BLACKSMITHS_HUT_LEVELS).flatten()

/** The buildings of the four crafters: all [DesignRules], and what their work needs. */
class CrafterDesignsTest : DesignRules(crafters.groupBy { it.name to it.style }.values.toList()) {
    @Test
    fun `these four are there with five levels in three styles, and each starts with its own block`() {
        assertEquals(
            listOf("sawmill" to "chest", "stonemasons_hut" to "barrel", "smeltery" to "furnace", "blacksmiths_hut" to "barrel"),
            crafters.map { it.name to it.core!!.item }.distinct(),
        )
        assertEquals(listOf("Sawmill", "Stonemason's Hut", "Smeltery", "Blacksmith's Hut"), crafters.map { it.title }.distinct())
        assertEquals(12, buildings.size)
        assertTrue(buildings.all { it.size == 5 })
    }

    @Test
    fun `each level has a container more, and only the Smeltery has ovens, one more with each level`() {
        for (one in crafters) {
            assertEquals(one.level, one.count("chest") + one.count("barrel"), one.label)
            val smelts = one.name == "smeltery"
            // A blast furnace smelts no glass, stone or charcoal: two of the other kind stay.
            assertEquals(if (smelts) minOf(one.level, 2) else 0, one.count("furnace"), one.label)
            assertEquals(if (smelts) maxOf(one.level - 2, 0) else 0, one.count("blast_furnace"), one.label)
            assertEquals(0, one.count("smoker") + one.count("white_bed") + one.count("water"), one.label)
        }
    }

    /** Something may lie in it, and the smelter knows it by its place. */
    @Test
    fun `an oven of the Smeltery stays where it is, and of its kind, at every later level`() {
        val kinds = setOf("furnace", "blast_furnace")
        for (levels in buildings.filter { it.first().name == "smeltery" }) for (one in levels) for (later in levels.drop(one.level)) {
            for ((cell, oven) in one.parts.filterValues { it.block in kinds }) assertEquals(oven, later.parts[cell], "${later.label} at $cell, from level ${one.level}")
        }
    }

    /** Where the crafter works stays where it is, and is indoors: whoever stands there got through the door. */
    @Test
    fun `the table of the trade is in the house, at the same place at every level`() {
        val tables = mapOf("sawmill" to "crafting_table", "stonemasons_hut" to "stonecutter", "blacksmiths_hut" to "smithing_table")
        for (levels in buildings.filter { it.first().name in tables }) {
            val first = levels.first()
            val table = first.parts.filterValues { it.block == tables[first.name] }.keys.single()
            for (one in levels) {
                assertEquals(first.parts[table], one.parts[table], one.label)
                val before = table + Cell(1, 0, 0)
                assertTrue(before in one.reached() && before !in one.reached(shut = one.door()), one.label)
            }
        }
    }

    private fun Blueprint.door() = steps.filter { it.item.endsWith("_door") }.minBy { it.cell.y }.cell

    /** Only the first days: no lamps of iron nuggets, no wool, nothing of much iron. */
    @Test
    fun `level 1 needs nothing that a young colony cannot make by hand`() {
        val allowed = Regex(
            "cobblestone.*|.*_(planks|log|stairs|slab|fence|door)|glass|glass_pane|torch|chest|barrel|furnace|crafting_table|stonecutter|smithing_table|grindstone",
        )
        for (one in crafters.filter { it.level == 1 }) assertEquals(emptyList<String>(), one.steps.map { it.item }.distinct().filterNot(allowed::matches), one.label)
    }

    /** Where somebody gets who jumps as well, over what lies about, and climbs down everywhere. A fence is too high. */
    private fun Blueprint.jumpedTo(): Set<Cell> {
        fun room(cell: Cell) = isOpen(cell) && isOpen(cell + Cell(0, 1, 0))
        val places = mutableSetOf(Cell(-1, 0, -1))
        val open = ArrayDeque(places)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            val beside = Side.entries.map { from.beside(it) }
            val up = beside.map { it + Cell(0, 1, 0) }.filter { isOpen(from + Cell(0, 2, 0)) && !isOpen(it + BELOW) && at(it + BELOW)?.endsWith("_fence") != true }
            val ladder = listOf(from + Cell(0, 1, 0)).filter { at(from) == "ladder" }
            for (cell in beside + up + ladder + (from + BELOW)) {
                if (cell.x in -1..width && cell.z in -1..depth && cell.y >= 0 && room(cell) && places.add(cell)) open += cell
            }
        }
        return places
    }

    /** Who steps into one is burnt. The fire in the forge has the hood of the chimney over it, and nobody gets up to those on the chimneys. */
    @Test
    fun `nobody gets into a campfire, not even with a jump`() {
        for (one in crafters) {
            val places = one.jumpedTo()
            assertTrue(places.any { it.y == 1 }, one.label)
            for (fire in one.parts.filterValues { it.block == "campfire" }.keys) {
                val hood = !one.isOpen(fire + Cell(0, 1, 0))
                val near = Side.entries.map { fire.beside(it) }.flatMap { listOf(it, it + BELOW) }.filter { it in places }
                assertTrue(hood || near.isEmpty(), "${one.label}: into the fire at $fire from $near")
            }
        }
    }
}
