package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.world.WorldMock
import kotlin.math.abs
import kotlin.math.sqrt

/** Where the builder stands. The hut's box is x = -2 to 2, z = 2 to 6, floor at y = 70, when looked at to the south. */
class StandingTest {
    private val hut = Blueprints.HUT
    private val site = Site.inFrontOf(BlockPosition("w", 0, 70, 0), Look.SOUTH, hut)

    @AfterEach
    fun stop() {
        if (MockBukkit.isMocked()) MockBukkit.unmock()
    }

    /** No server: on flat ground every place level with the floor is free, so the first of them is taken. */
    @ParameterizedTest
    @EnumSource
    fun `for every step there is a place on flat ground beside the box and within reach`(look: Look) {
        val site = Site.inFrontOf(BlockPosition("w", 100, 70, -21), look, hut)
        val box = hut.cells.map { site.at(it) }.toSet()
        assertEquals(74, hut.steps.size)
        for (step in hut.steps) {
            val block = site.at(step.cell)
            val place = site.placesToReach(block, hut).first { it.y == 70 }
            val name = "$block from $place"
            assertFalse(place in box || place.copy(y = 71) in box, name)
            assertTrue(site.isBeside(hut, place.x + 0.5, place.z + 0.5, 0.3), name)
            val (x, y, z) = listOf(place.x - block.x, place.y + 1.62 - block.y - 0.5, place.z - block.z).map { it.toDouble() }
            assertTrue(sqrt(x * x + y * y + z * z) <= 4.5, name)
            // The wall next to it, not one across the hut.
            assertTrue(maxOf(abs(x), abs(z)) <= 3, name)
        }
    }

    @ParameterizedTest
    @EnumSource
    fun `no place is further out than the job keeps loaded`(look: Look) {
        val site = Site.inFrontOf(BlockPosition("w", 100, 70, -21), look, hut)
        val places = site.placesAround(hut)
        val corners = listOf(site.at(Cell(-2, 0, -2)), site.at(Cell(6, 0, 6)))
        assertEquals(corners.minOf { it.x } to corners.maxOf { it.x }, places.minOf { it.x } to places.maxOf { it.x })
        assertEquals(corners.minOf { it.z } to corners.maxOf { it.z }, places.minOf { it.z } to places.maxOf { it.z })
        // 9 x 9 columns without the 5 x 5 of the hut, at five heights.
        assertEquals((81 - 25) * 5, places.size)
    }

    @Test
    fun `of two equally near places the one nearer to the builder is taken`() {
        val world = plain()
        val middle = BlockPosition("w", 0, 70, 4)
        assertEquals(3, world.placeFor(middle, site, hut, BlockPosition("w", 4, 70, 4))?.x)
        assertEquals(-3, world.placeFor(middle, site, hut, BlockPosition("w", -4, 70, 4))?.x)
    }

    @ParameterizedTest
    @ValueSource(strings = ["STONE", "OAK_FENCE", "WATER", "LAVA", "FIRE", "GLASS"])
    fun `a place with something in it is not taken, at the feet nor at the head`(type: Material) {
        val block = BlockPosition("w", -2, 70, 4)
        for (y in 70..71) {
            val world = plain()
            assertEquals(BlockPosition("w", -3, 70, 4), world.placeFor(block, site, hut, null))
            world.getBlockAt(-3, y, 4).type = type
            val place = world.placeFor(block, site, hut, null)!!
            assertFalse(place.x == -3 && place.z == 4 && place.y == 70, "$type at $y")
            MockBukkit.unmock()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["AIR", "WATER", "OAK_FENCE", "STONE_PRESSURE_PLATE", "STONE_SLAB"])
    fun `a place without a whole block below is not taken`(ground: Material) {
        val world = plain()
        world.getBlockAt(-3, 69, 4).type = ground
        val place = world.placeFor(BlockPosition("w", -2, 70, 4), site, hut, null)!!
        assertFalse(place == BlockPosition("w", -3, 70, 4), "$place on $ground")
    }

    @ParameterizedTest
    @ValueSource(strings = ["DIRT_PATH", "FARMLAND", "GRASS_BLOCK"])
    fun `a path, a field and grass carry`(ground: Material) {
        val world = plain()
        world.getBlockAt(-3, 69, 4).type = ground
        world.getBlockAt(-3, 70, 4).type = Material.SHORT_GRASS
        assertEquals(BlockPosition("w", -3, 70, 4), world.placeFor(BlockPosition("w", -2, 70, 4), site, hut, null))
    }

    @Test
    fun `a step up or down beside the site is used`() {
        val world = plain()
        world.getBlockAt(-3, 70, 4).type = Material.STONE
        val block = BlockPosition("w", -2, 70, 4)
        assertEquals(BlockPosition("w", -3, 71, 4), world.placeFor(block, site, hut, null))
        world.getBlockAt(-3, 70, 4).type = Material.AIR
        world.getBlockAt(-3, 69, 4).type = Material.AIR
        world.getBlockAt(-3, 68, 4).type = Material.STONE
        assertEquals(BlockPosition("w", -3, 69, 4), world.placeFor(block, site, hut, null))
    }

    @Test
    fun `without any free place there is none`() {
        val world = plain()
        for (x in -4..4) for (z in 0..8) for (y in 68..74) world.getBlockAt(x, y, z).type = Material.WATER
        assertNull(world.placeFor(BlockPosition("w", 0, 70, 2), site, hut, null))
    }

    @Test
    fun `a free place out of reach is not taken`() {
        val world = plain()
        for (x in -4..2) for (z in 0..8) for (y in 68..74) world.getBlockAt(x, y, z).type = Material.WATER
        // The nearest free place is x = 3: five blocks from the one wall, right beside the other.
        assertNull(world.placeFor(BlockPosition("w", -2, 70, 4), site, hut, null))
        assertEquals(BlockPosition("w", 3, 70, 4), world.placeFor(BlockPosition("w", 2, 70, 4), site, hut, null))
    }

    @ParameterizedTest
    @ValueSource(ints = [70, 71])
    fun `who fills a hollow beside the site does not stand in it`(y: Int) {
        val world = plain()
        val hollow = BlockPosition("w", -3, y, 4)
        val place = world.placeFor(hollow, site, hut, BlockPosition("w", -3, 70, 4))!!
        assertFalse(place.x == -3 && place.z == 4, "$place")
    }

    @Test
    fun `for a block that nobody reaches the nearest place is taken`() {
        val world = plain()
        // Eight blocks up no arm is long enough. Six blocks up one is, but only from higher ground, which is not there.
        for (y in listOf(78, 76)) assertEquals(BlockPosition("w", -3, 70, 4), world.placeFor(BlockPosition("w", -2, y, 4), site, hut, null))
        world.getBlockAt(-4, 70, 4).type = Material.STONE
        assertEquals(BlockPosition("w", -4, 71, 4), world.placeFor(BlockPosition("w", -2, 76, 4), site, hut, null))
    }

    @Test
    fun `the builder appears beside the site, away from its first place`() {
        val world = plain()
        val first = BlockPosition("w", 0, 70, 1)
        val start = world.placeToAppear(first, site, hut)
        assertTrue(site.isBeside(hut, start.x + 0.5, start.z + 0.5, 0.3))
        assertEquals(8, start.z)
        assertEquals(4, abs(start.x))
        assertEquals(70, start.y)
    }

    @Test
    fun `a body that sticks into the box is not beside it`() {
        assertTrue(site.isBeside(hut, -2.31, 4.5, 0.3))
        assertFalse(site.isBeside(hut, -2.2, 4.5, 0.3))
        assertFalse(site.isBeside(hut, 0.5, 4.5, 0.3))
        assertTrue(site.isBeside(hut, 0.5, 7.31, 0.3))
        assertFalse(site.isBeside(hut, 0.5, 7.2, 0.3))
    }

    /** A dirt path is a little lower than a block: who stands on it is in the way of what comes in its place. */
    @Test
    fun `at a road nobody stands on the block that is laid or taken, but beside it on the road`() {
        val world = plain()
        val cells = (0..2).flatMap { x -> (0..7).map { z -> Cell(x, 0, z) } }
        val road = Blueprint("road", OwnPlan(cells, emptyList(), 3, 1, 8), "Road")
        val site = Site(BlockPosition("w", -1, 69, 0), Look.SOUTH)
        val blocks = cells.map(site::at)
        for (block in blocks) world.getBlockAt(block.x, block.y, block.z).type = Material.DIRT_PATH
        for (block in blocks) {
            val place = world.placeFor(block, site, road, block.copy(y = 70))!!
            assertEquals(70, place.y)
            assertEquals(1, abs(place.x - block.x) + abs(place.z - block.z), "$block from $place")
        }
    }

    private fun plain(): WorldMock {
        val world = MockBukkit.mock().addSimpleWorld("w")
        for (x in -6..6) for (z in -2..10) {
            for (y in 60..75) world.getBlockAt(x, y, z).type = if (y < 70) Material.STONE else Material.AIR
        }
        return world
    }
}
