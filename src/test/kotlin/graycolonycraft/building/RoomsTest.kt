package graycolonycraft.building

import graycolonycraft.feature.Features
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.max

/** Every design, at every level and in every style, has a place to stand at each thing that somebody uses there, or is named here. */
class RoomsTest {
    private val used = setOf("chest", "barrel", "furnace", "smoker", "blast_furnace", "crafting_table", "stonecutter", "smithing_table", "anvil", "chipped_anvil", "damaged_anvil", "grindstone")
    private val all = Features.designs.values.flatten()

    private fun Blueprint.used() = parts.filterValues { it.block in used }.keys
    private fun Blueprint.isOutside(cell: Cell) = cell.x !in 0 until width || cell.z !in 0 until depth
    private val Blueprint.label get() = "$name $style $level"

    /** Only a ladder leads up there, and nobody climbs: who uses these does it from outside. By the type, what stands upstairs at some level. */
    private val upstairs = mapOf(
        "builders_hut" to setOf("furnace", "barrel"),
        "lumberjacks_hut" to setOf("furnace", "barrel"),
        "warehouse" to setOf("chest"),
        "residence" to setOf("furnace", "crafting_table"),
        "farm" to setOf("furnace"),
        "guard_tower" to setOf("chest"),
        "fishers_hut" to setOf("barrel"),
        "cookhouse" to setOf("barrel"),
        "couriers_hut" to setOf("chest"),
        "sawmill" to setOf("chest"),
        "stonemasons_hut" to setOf("chest"),
        "smeltery" to setOf("chest", "barrel"),
        "blacksmiths_hut" to setOf("chest"),
        "shepherds_hut" to setOf("barrel"),
    )

    /** Downstairs, behind other furniture. Nobody works at these. */
    private val hidden = setOf("builders_hut medieval 4", "builders_hut medieval 5", "farm medieval 4", "farm medieval 5").map { "$it furnace" }.toSet()

    @Test
    fun `at everything that is used there is a place to stand, but for what is upstairs`() {
        val without = all.flatMap { design ->
            design.used().filter { Rooms.of(design).placesAt(it).isEmpty() }.map { design to it }
        }
        val (above, below) = without.partition { (design, cell) -> cell.y > (Rooms.of(design).door?.y ?: 0) + 2 }
        assertEquals(upstairs, above.groupBy({ it.first.name }, { it.first.parts.getValue(it.second).block }).mapValues { it.value.toSet() })
        assertEquals(hidden, below.map { (design, cell) -> "${design.label} ${design.parts.getValue(cell).block}" }.toSet())
    }

    @Test
    fun `who works at something in a house is in the house, and never in the doorway`() {
        for (design in all) {
            val rooms = Rooms.of(design)
            for (block in design.used()) for (place in rooms.placesAt(block)) {
                assertFalse(place == rooms.door, "${design.label}: $place")
                assertTrue(max(abs(place.x - block.x), abs(place.z - block.z)) in 1..2, "${design.label}: $place for $block")
                assertTrue(place.hasSightOf(block) { cell -> design.parts[cell]?.block.let { it != null && (it.endsWith("_planks") || it.endsWith("_log") || it == "cobblestone" || it == "glass_pane") } }, "${design.label}: $place for $block")
            }
            // What is in the room behind the door is not done through the wall.
            for (block in design.used().filter { it.z > 0 }) {
                val best = rooms.placesAt(block).firstOrNull() ?: continue
                assertFalse(design.isOutside(best), "${design.label}: $block from $best")
            }
        }
    }

    @Test
    fun `behind every door is a room`() {
        for (design in all) assertEquals(Rooms.of(design).door != null, Rooms.of(design).behindDoor.isNotEmpty(), design.label)
    }

    @Test
    fun `nothing whole is between who looks and what he looks at`() {
        val wall = { cell: Cell -> cell.x == 1 }
        assertFalse(Cell(0, 0, 0).hasSightOf(Cell(2, 0, 0), wall))
        assertTrue(Cell(2, 0, 2).hasSightOf(Cell(2, 0, 0), wall))
        // The block itself may be whole.
        assertTrue(Cell(0, 0, 0).hasSightOf(Cell(1, 0, 0)) { it == Cell(1, 0, 0) })
    }
}
