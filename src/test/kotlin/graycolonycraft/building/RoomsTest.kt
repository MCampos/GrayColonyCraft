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

    /** Downstairs, behind other furniture. Nobody works at these. */
    private val hidden = setOf("builders_hut medieval 4", "builders_hut medieval 5", "farm medieval 4", "farm medieval 5").map { "$it furnace" }.toSet()

    @Test
    fun `at everything that is used there is a place to stand`() {
        val without = all.flatMap { design -> design.used().filter { Rooms.of(design).placesAt(it).isEmpty() }.map { "${design.label} ${design.parts.getValue(it).block}" } }
        assertEquals(hidden, without.toSet())
    }

    @Test
    fun `every floor with something to use is reached by ladders, up and down, and each step of them is there`() {
        for (design in all) {
            val rooms = Rooms.of(design)
            for (floor in design.used().mapNotNull { rooms.placesAt(it).firstOrNull() }.mapNotNull(rooms::floorOf).toSet() - 0) for ((from, to) in listOf(0 to floor, floor to 0)) {
                var at = from
                var hops = 0
                while (at != to) {
                    val hop = rooms.hop(at, to) ?: throw AssertionError("${design.label}: no way from $at to $to")
                    assertEquals(at, hop.from.floor)
                    assertTrue(hop.from.cell in rooms.floors[at] && hop.to.cell in rooms.floors[hop.to.floor], design.label)
                    for (end in listOf(hop.from.cell, hop.to.cell)) assertEquals(1, abs(end.x - hop.ladder.bottom.x) + abs(end.z - hop.ladder.bottom.z), design.label)
                    for (y in minOf(hop.from.cell.y, hop.to.cell.y) until maxOf(hop.from.cell.y, hop.to.cell.y)) {
                        assertEquals("ladder", design.parts[hop.ladder.bottom.copy(y = y)]?.block, design.label)
                    }
                    at = hop.to.floor
                    assertTrue(++hops < 5, design.label)
                }
            }
        }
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
