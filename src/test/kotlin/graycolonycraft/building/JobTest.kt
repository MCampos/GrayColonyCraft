package graycolonycraft.building

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JobTest {
    /** The game shows 16 characters above a head, and a name has up to 8 of them. */
    @Test
    fun `the later trades have a name that fits above a head`() {
        val trades = listOf(Job.SAWYER, Job.STONEMASON, Job.SMELTER, Job.BLACKSMITH, Job.GRINDER, Job.GARDENER, Job.HERDER, Job.TEACHER)
        assertEquals(listOf("Sawyer ", "Mason ", "Smelter ", "Smith ", "Grinder ", "Garden ", "Herder ", "Teacher "), trades.map { it.above })
        assertTrue(trades.all { it.above.length <= 8 })
        // The database will hold them.
        assertEquals(listOf("sawyer", "stonemason", "smelter", "blacksmith", "grinder", "gardener", "herder", "teacher"), trades.map { it.id })
    }
}
