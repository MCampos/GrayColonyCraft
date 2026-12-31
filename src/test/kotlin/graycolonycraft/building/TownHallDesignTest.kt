package graycolonycraft.building

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The design of the Town Hall, without a server. */
class TownHallDesignTest {
    private val hall = Blueprints.TOWN_HALL

    private fun at(x: Int, y: Int, z: Int) = hall.parts[Cell(x, y, z)]?.block

    @Test
    fun `it is larger than the hut, within its limits, and costs what was counted by hand`() {
        assertEquals(listOf(9, 7, 8), listOf(hall.width, hall.depth, hall.height))
        assertEquals(223, hall.steps.size)
        assertEquals(224, hall.parts.size)
        val cost = hall.steps.filter { it !== hall.core }.groupingBy { it.item }.eachCount()
        val counted = mapOf(
            "cobblestone_stairs" to 3, "cobblestone" to 26, "spruce_planks" to 34, "oak_log" to 24, "oak_planks" to 72,
            "oak_door" to 1, "glass" to 10, "torch" to 4, "spruce_stairs" to 48,
        )
        assertEquals(counted, cost)
        assertEquals("lectern", hall.core!!.item)
    }

    @Test
    fun `each step touches a block that stands, and what needs a holder has it`() {
        val placed = mutableSetOf<Cell>()
        for (step in hall.steps) {
            assertTrue(step.against.y < 0 || step.against in placed, "${step.cell} has nothing to hold on to")
            val holder = when (step.item) {
                "torch" -> Cell(0, 0, 1)
                "oak_door" -> BELOW
                else -> null
            }
            if (holder != null) assertEquals(step.cell + holder, step.against, "${step.item} at ${step.cell}")
            placed += step.parts.keys
        }
        // The torches hang on whole blocks, and point away from them.
        val torches = hall.parts.filterValues { it.block == "wall_torch" }
        assertEquals(4, torches.size)
        for ((cell, torch) in torches) {
            assertEquals(Side.TOWARDS, torch.facing)
            assertTrue(at(cell.x, cell.y, cell.z + 1) in listOf("oak_log", "oak_planks"))
        }
    }

    /** With feet and head in free cells, one step up or down at a time, through the door, from the ground before the front. */
    @Test
    fun `a player walks from the ground into every part of the room, and stands before the lectern`() {
        fun free(cell: Cell) = at(cell.x, cell.y, cell.z).let { it == null || it == "oak_door" || it == "wall_torch" }
        fun stands(cell: Cell) = free(cell) && free(cell + Cell(0, 1, 0)) && (cell.y == 0 || !free(cell + BELOW))
        val reached = mutableSetOf(Cell(4, 0, -1))
        val open = ArrayDeque(reached)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            for (side in Side.entries) for (up in -1..1) {
                val next = Cell(from.x + side.dx, from.y + up, from.z + side.dz)
                if (next.x !in -1..9 || next.z !in -1..7 || !stands(next)) continue
                // Room for the head when it goes up or down.
                if (up == 1 && !free(from + Cell(0, 2, 0)) || up == -1 && !free(next + Cell(0, 2, 0))) continue
                if (reached.add(next)) open += next
            }
        }
        for (x in 1..7) for (z in 2..5) assertTrue(Cell(x, 1, z) in reached, "$x, $z")
        val lectern = hall.core!!.cell
        assertEquals(0 to 0, lectern.y to lectern.z)
        assertEquals(Side.TOWARDS, hall.parts[lectern]!!.facing)
        assertTrue(lectern + Cell(0, 0, -1) in reached)
        assertNull(at(lectern.x, 1, 0))
        assertNull(at(lectern.x, 2, 0))
    }

    @Test
    fun `nothing but the door leads in, and the roof is closed`() {
        for (y in 1..3) for (x in 0..8) for (z in 1..6) {
            if (x in 1..7 && z in 2..5) continue
            assertTrue(at(x, y, z) != null, "a hole in the wall at $x, $y, $z")
        }
        for (x in 0..8) for (z in 1..6) assertTrue((4..7).any { at(x, it, z) != null }, "a hole in the roof over $x, $z")
    }
}
