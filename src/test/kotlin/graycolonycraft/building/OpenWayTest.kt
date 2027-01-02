package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock

/** A building around 0, 0 on a plain. The feet are at y = 70. */
class OpenWayTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = WorldMock(Material.GRASS_BLOCK, 69)
        for (x in -3..5) for (z in -3..3) world.loadChunk(x, z)
        server.scheduler.performOneTick()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun place(x: Int, z: Int, y: Int = 70) = BlockPosition(world.key.toString(), x, y, z)

    private fun fill(xs: IntRange, ys: IntRange, zs: IntRange, type: Material) {
        for (x in xs) for (y in ys) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    private var looks = 0

    private fun firstOf(vararg places: BlockPosition): BlockPosition? {
        val open = OpenWay(world, places.toList(), place(0, 0), near = 6)
        looks = 0
        while (open.goesOn()) {
            looks += Overland.looked
            assertEquals(Overland.LOOKS_IN_A_TICK, Overland.looked)
            server.scheduler.performOneTick()
        }
        return open.place
    }

    /** As a bank by the water has it: the feet two blocks below the grass, and grass above the head. */
    private fun hollow(x: Int, z: Int) = place(x, z, 68).also { fill(x..x, 68..69, z..z, Material.AIR); fill(x..x, 70..70, z..z, Material.GRASS_BLOCK) }

    @Test
    fun `over open ground the first place is the one`() = assertEquals(place(30, 0), firstOf(place(30, 0), place(28, 0)))

    @Test
    fun `a closed hollow is left out, and the next place is taken`() {
        val hollow = hollow(30, 0)
        assertEquals(place(32, 0), firstOf(hollow, place(32, 0)))
        assertNull(firstOf(hollow))
        assertEquals(0, looks, "it is known in the same tick")
    }

    @Test
    fun `a gap among leaves is closed in, also right beside the building`() {
        for (x in listOf(5, 30)) {
            fill(x - 1..x + 1, 70..72, -1..1, Material.OAK_LEAVES)
            fill(x..x, 70..71, 0..0, Material.AIR)
            assertNull(firstOf(place(x, 0)))
            // One side is opened.
            fill(x + 1..x + 1, 70..71, 0..0, Material.AIR)
            assertEquals(place(x, 0), firstOf(place(x, 0)))
        }
    }

    @Test
    fun `steps of one block are a way, a step of two blocks is none`() {
        fill(25..40, 70..70, -5..5, Material.STONE)
        assertEquals(place(30, 0, 71), firstOf(place(30, 0, 71)))
        fill(25..40, 71..71, -5..5, Material.STONE)
        assertNull(firstOf(place(30, 0, 72)))
        // A pit that is so deep is none either.
        fill(20..20, 68..69, 0..0, Material.AIR)
        assertNull(firstOf(place(20, 0, 68)))
    }

    @Test
    fun `there is no way through water, but around it and over a bridge`() {
        fill(20..22, 69..69, -48..63, Material.WATER)
        assertNull(firstOf(place(30, 0)))
        fill(20..22, 69..69, 7..7, Material.OAK_PLANKS)
        assertEquals(place(30, 0), firstOf(place(30, 0)))
    }

    @Test
    fun `a shut gate is a way, a fence is none`() {
        fill(20..20, 70..70, -48..63, Material.OAK_FENCE)
        assertNull(firstOf(place(30, 0)))
        fill(20..20, 70..70, 3..3, Material.OAK_FENCE_GATE)
        assertEquals(place(30, 0), firstOf(place(30, 0)))
    }

    @Test
    fun `no chunk is loaded, and it ends`() {
        val before = world.loadedChunks.size
        assertNull(firstOf(place(400, 0)))
        fill(20..22, 69..69, -48..63, Material.WATER)
        assertNull(firstOf(place(60, 0), place(61, 0), place(62, 0)))
        assertTrue(looks <= 6300, "$looks")
        assertEquals(before, world.loadedChunks.size)
    }
}
