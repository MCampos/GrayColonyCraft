package graycolonycraft.road

import graycolonycraft.building.Look
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A land out of numbers. */
internal class TestLand(
    private val water: (Int, Int) -> Boolean = { _, _ -> false },
    private val road: (Int, Int) -> Boolean = { _, _ -> false },
    private val refused: (Int, Int) -> String? = { _, _ -> null },
    private val not: (Spot) -> String? = { null },
    private val height: (Int, Int) -> Int = { _, _ -> 64 },
) : Land {
    override fun groundAt(at: Flat, near: Int) = Ground(height(at.x, at.z), water(at.x, at.z), road(at.x, at.z), refused(at.x, at.z))
    override fun whyNot(at: Spot, ground: Ground, isBridge: Boolean) = not(at)
    override fun takesTorch(at: Spot) = height(at.x, at.z) == at.y - 1 && !water(at.x, at.z)
}

/** The way that a road takes over the land, without a server. */
class CourseTest {
    private fun points(vararg all: Pair<Int, Int>) = all.map { (x, z) -> Spot(x, 64, z) }

    private fun fits(points: List<Spot>, width: Int = 3, land: Land = TestLand()): RoadShape =
        RoadShape(assertInstanceOf(Course.Fits::class.java, courseOf(points, width, land).also { if (it is Course.Not) println("${it.reason} ${it.at}") }).points, width)

    private fun not(points: List<Spot>, width: Int = 3, land: Land = TestLand()): Course.Not = assertInstanceOf(Course.Not::class.java, courseOf(points, width, land))

    @Test
    fun `a straight road on flat ground is level, as wide as ordered, and stored as two points`() {
        val points = points(0 to 0, 20 to 0)
        val road = fits(points)
        assertEquals(21, road.length)
        assertEquals(63, road.surface.size)
        assertEquals(setOf(64), road.surface.values.map { it.first.y }.toSet())
        assertEquals((-1..1).toSet(), road.surface.keys.map { it.z }.toSet())
        assertTrue(road.rows.all { it.lie == Lie.Flat })
        val stored = (courseOf(points, 3, TestLand()) as Course.Fits).points.filter { it.part != RoadPart.TORCH }
        assertEquals(points, stored.map { it.at })
    }

    @Test
    fun `two points that are not in one line get a corner, the longer side first`() {
        val road = fits(points(0 to 0, 10 to -6))
        assertEquals(17, road.length)
        assertTrue(Flat(10, 0) in road.surface && Flat(11, 1) in road.surface)
        assertTrue(Flat(0, -6) !in road.surface)
        // The corner is whole, and nothing of it is there twice.
        assertEquals(road.surface.size, road.surface.values.map { it.first }.toSet().size)
        assertEquals(1, road.rows.count { it.row.along == null })
    }

    @Test
    fun `each width is as wide as it says, also at bends that are close together`() {
        for (width in Road.WIDTHS) {
            val road = fits(points(0 to 0, 10 to 0, 10 to 2, 20 to 2), width)
            assertEquals(23, road.length)
            assertEquals(width, road.surface.keys.count { it.x == 3 })
            assertEquals(setOf(64), road.surface.values.map { it.first.y }.toSet())
        }
    }

    @Test
    fun `up and down a hill it goes one block at a time, with the stairs on the higher row`() {
        val land = TestLand { x, _ -> 64 + minOf(maxOf(0, x - 5), maxOf(0, 15 - x), 4) }
        val road = fits(points(0 to 0, 20 to 0), land = land)
        road.rows.zipWithNext().forEach { (a, b) -> assertTrue(Math.abs(a.y - b.y) <= 1) }
        assertEquals(68, road.rows.maxOf { it.y })
        for ((a, b) in road.rows.zipWithNext()) {
            if (b.y > a.y) assertEquals(Lie.Up(Look.EAST), b.lie)
            if (b.y < a.y) assertEquals(Lie.Up(Look.WEST), a.lie)
        }
    }

    @Test
    fun `a single row above its neighbours is no stairs`() {
        // Two blocks of moving for each of its three blocks would cost more than going over it.
        val rows = rowsOf(middleLine(listOf(Flat(0, 0), Flat(4, 0)))!!, 3)
        assertEquals(Lie.Top, RoadShape.lieOf(rows, listOf(64, 64, 65, 64, 64), 2))
    }

    @Test
    fun `it digs and fills two blocks at most, and says where it is too steep`() {
        val road = fits(points(0 to 0, 20 to 0), land = TestLand { x, _ -> if (x < 10) 64 else 67 })
        road.surface.values.forEach { (at, _) -> assertTrue(Math.abs(at.y - if (at.x < 10) 64 else 67) <= 2) }
        val not = not(points(0 to 0, 20 to 0), land = TestLand { x, _ -> if (x < 10) 64 else 72 })
        assertEquals("It is too steep for a road here.", not.reason)
        assertEquals(10, not.at!!.x)
    }

    @Test
    fun `over water it is a level bridge above the water, with land at both ends`() {
        val land = TestLand(water = { x, _ -> x in 8..14 }) { x, _ -> if (x in 8..14) 62 else 64 }
        val road = fits(points(0 to 0, 25 to 0), land = land)
        assertEquals((8..14).toList(), road.rows.filter { it.isBridge }.map { it.row.cells[0].x })
        assertEquals(1, road.rows.filter { it.isBridge }.map { it.y }.toSet().size)
        assertTrue(road.rows.first { it.isBridge }.y in 63..64)
        assertTrue(road.rows.filter { it.isBridge }.all { it.lie == Lie.Flat })
        assertEquals(7, road.bridgeLength)
    }

    @Test
    fun `a bridge has 24 blocks at most, no bend, and ends on land`() {
        fun lake(to: Int) = TestLand(water = { x, _ -> x in 8..to })
        assertEquals(24, fits(points(0 to 0, 60 to 0), land = lake(31)).bridgeLength)
        assertEquals("The bridge would be 25 blocks long. The most is 24.", not(points(0 to 0, 60 to 0), land = lake(32)).reason)
        assertEquals("A bridge has to be straight. Put the bend on land.", not(points(0 to 0, 12 to 0, 12 to 9, 0 to 9), land = lake(31)).reason)
        assertEquals("A road has to begin and end on land, not in water.", not(points(0 to 0, 12 to 0), land = lake(31)).reason)
    }

    @Test
    fun `torches stand beside it about every 8 blocks, by turns, and never on it`() {
        val road = fits(points(0 to 0, 40 to 0, 40 to 30))
        assertTrue(road.torches.size in 8..10, "${road.torches.size}")
        assertTrue(road.torches.none { it.flat in road.surface })
        assertTrue(road.torches.any { it.z == -2 } && road.torches.any { it.z == 2 })
        // No room on one side: then on the other one.
        val edge = TestLand { _, z -> if (z == -2) 60 else 64 }
        assertEquals(setOf(2), fits(points(0 to 0, 40 to 0), land = edge).torches.map { it.z }.toSet())
    }

    @Test
    fun `it is as high as another road that it crosses, and has its slope before that`() {
        val land = TestLand(road = { x, _ -> x in 10..12 }) { x, _ -> if (x in 10..12) 65 else 64 }
        val road = fits(points(0 to 0, 20 to 0), land = land)
        assertEquals(setOf(65), road.rows.filter { it.row.from in 10..12 }.map { it.y }.toSet())
        assertEquals(Lie.Flat, road.rows[10].lie)
        assertEquals(Lie.Up(Look.EAST), road.rows[9].lie)
    }

    @Test
    fun `what may not be touched is named with its place`() {
        val land = TestLand(refused = { x, z -> if (x == 7 && z == 1) "The Farm is in the way." else null })
        val not = not(points(0 to 0, 20 to 0), land = land)
        assertEquals("The Farm is in the way." to Flat(7, 1), not.reason to not.at)
        assertEquals("No.", not(points(0 to 0, 20 to 0), land = TestLand(not = { "No.".takeIf { _ -> it.x == 9 } })).reason)
    }

    @Test
    fun `it goes one block higher where nothing may be dug`() {
        val land = TestLand(not = { if (it.y <= 64 && it.x in 9..11) "Water would run in." else null })
        assertEquals(setOf(65), fits(points(0 to 0, 20 to 0), land = land).rows.filter { it.row.from in 9..11 }.map { it.y }.toSet())
    }

    @Test
    fun `the limits for length and points`() {
        assertEquals(200, fits(points(0 to 0, 199 to 0)).length)
        assertEquals("This road is 201 blocks long. The most is 200.", not(points(0 to 0, 200 to 0)).reason)
        val many = (0..19).map { Spot(it * 5, 64, 0) }
        fits(many)
        assertEquals("A road can have 20 points at most.", not(many + Spot(100, 64, 0)).reason)
        assertEquals("Click where the road ends.", not(points(0 to 0)).reason)
        assertEquals("The road turns back on itself. Undo the last point.", not(points(0 to 0, 10 to 0, 5 to 0)).reason)
    }

    @Test
    fun `what is stored gives the same road again, over hills, bends and a bridge`() {
        val land = TestLand(water = { x, z -> x in 20..26 && z < 10 }) { x, z -> if (x in 20..26 && z < 10) 62 else 64 + (x / 6 + z / 5) % 3 }
        for (width in Road.WIDTHS) {
            val found = courseOf(points(0 to 0, 40 to 0, 40 to 30, 5 to 30), width, land)
            val course = assertInstanceOf(Course.Fits::class.java, found.also { if (it is Course.Not) println("${it.reason} ${it.at}") })
            val road = RoadShape(course.points, width)
            assertEquals(106, road.length)
            road.rows.zipWithNext().forEach { (a, b) -> assertTrue(Math.abs(a.y - b.y) <= 1) }
            assertEquals(7, road.bridgeLength)
            // Each block between two points is where the line goes.
            road.rows.zipWithNext().filter { (a, b) -> a.y != b.y }.forEach { (a, b) -> assertTrue((if (a.y > b.y) a else b).lie is Lie.Up || (if (a.y > b.y) a else b).lie == Lie.Top) }
        }
    }
}
