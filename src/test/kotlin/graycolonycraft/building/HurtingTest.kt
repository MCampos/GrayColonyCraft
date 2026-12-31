package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.data.Lightable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.world.WorldMock

/** A plain of grass; the feet are at 70. */
class HurtingTest {
    private lateinit var world: WorldMock

    @BeforeEach
    fun start() {
        MockBukkit.mock()
        world = WorldMock(Material.GRASS_BLOCK, 69)
        for (x in -1..1) for (z in -1..1) world.loadChunk(x, z)
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun put(x: Int, y: Int, z: Int, type: Material) {
        world.getBlockAt(x, y, z).type = type
    }

    private fun at(x: Double, z: Double, y: Double = 70.0) = Location(world, x, y, z)
    private fun body(at: Location) = object : Body {
        override val location = at
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) = Unit
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private fun place(x: Int, z: Int, y: Int = 70) = BlockPosition(world.key.toString(), x, y, z)

    @ParameterizedTest
    @ValueSource(strings = ["FIRE", "SOUL_FIRE", "CAMPFIRE", "SOUL_CAMPFIRE", "LAVA", "LAVA_CAULDRON", "CACTUS", "SWEET_BERRY_BUSH", "WITHER_ROSE", "POWDER_SNOW"])
    fun `it hurts who touches it, with the feet, the head or a shoulder`(what: String) {
        put(3, 70, 3, Material.valueOf(what))
        assertTrue(at(3.5, 3.5).hurts())
        assertTrue(at(3.5, 3.5, 69.0).hurts())
        assertTrue(at(4.2, 3.5).hurts())
        assertFalse(at(4.5, 3.5).hurts())
        assertFalse(at(3.5, 3.5, 71.0).hurts())
    }

    @Test
    fun `magma hurts only who stands on it, and a campfire only while it is lit`() {
        put(3, 69, 3, Material.MAGMA_BLOCK)
        assertTrue(at(3.5, 3.5).hurts())
        assertFalse(at(4.1, 3.5).hurts())
        // It jumps, or a carpet is between.
        assertFalse(at(3.5, 3.5, 70.0625).hurts())
        // The miner on his ladder digs it away.
        put(3, 70, 3, Material.LADDER)
        assertFalse(at(3.5, 3.5).hurts())
        put(5, 70, 5, Material.CAMPFIRE)
        val fire = world.getBlockAt(5, 70, 5)
        fire.blockData = (fire.blockData as Lightable).apply { isLit = false }
        assertFalse(at(5.5, 5.5).hurts())
        assertNull(world.harmBeside(place(5, 5)))
    }

    @Test
    fun `nobody chooses magma to stand on`() {
        assertTrue(world.canStandAt(place(3, 3)))
        put(3, 69, 3, Material.MAGMA_BLOCK)
        assertFalse(world.canStandAt(place(3, 3)))
    }

    @Test
    fun `the straight way counts from its beginning to its end`() {
        assertFalse(at(0.5, 0.5).hurtsUpTo(at(1.5, 1.4)))
        put(1, 69, 0, Material.MAGMA_BLOCK)
        assertFalse(at(0.5, 0.5).hurtsUpTo(at(0.5, 1.5)))
        assertTrue(at(0.5, 0.5).hurtsUpTo(at(2.4, 0.5)))
        assertTrue(at(0.5, 0.5).hurtsUpTo(at(1.5, 0.5)))
        assertTrue(at(1.5, 0.5).hurtsUpTo(at(0.5, 0.5)))
    }

    @Test
    fun `straight out of what hurts leads neither through lava nor into something else`() {
        put(0, 69, 0, Material.MAGMA_BLOCK)
        assertTrue(at(0.5, 0.5).leadsOutTo(at(2.4, 0.5)))
        put(2, 70, 0, Material.FIRE)
        assertFalse(at(0.5, 0.5).leadsOutTo(at(2.4, 0.5)))
        put(2, 70, 0, Material.AIR)
        put(1, 69, 0, Material.MAGMA_BLOCK)
        assertTrue(at(0.5, 0.5).leadsOutTo(at(2.4, 0.5)))
        put(1, 70, 0, Material.LAVA)
        assertFalse(at(0.5, 0.5).leadsOutTo(at(2.4, 0.5)))
        assertTrue(at(0.5, 0.5).leadsOutTo(at(0.5, 2.4)))
    }

    @Test
    fun `beside is each of the blocks around, but a wither rose only where it is itself`() {
        put(3, 69, 3, Material.MAGMA_BLOCK)
        assertEquals(world.getBlockAt(3, 69, 3), world.harmBeside(place(4, 4)))
        assertNull(world.harmBeside(place(5, 3)))
        put(-3, 70, -3, Material.WITHER_ROSE)
        // In the place itself it does, at the feet and at the head.
        assertEquals(world.getBlockAt(-3, 70, -3), world.harmBeside(place(-3, -3)))
        assertFalse(body(at(9.5, 9.5)).putSafely(at(-2.5, -2.5)))
        assertTrue(body(at(9.5, 9.5)).putSafely(at(-1.5, -2.5)))
        assertNotEquals(at(-2.5, -2.5), at(-2.5, -2.5).orSafePlace())
        assertNull(world.harmBeside(place(-4, -3)))
    }

    @Test
    fun `the refuge is the nearest place with nothing beside it that hurts, on the same floor first`() {
        for (x in -1..1) for (z in -1..1) put(x, 69, z, Material.MAGMA_BLOCK)
        val refuge = at(1.2, 0.5).safePlace()!!
        assertEquals(2.5, at(1.2, 0.5).wayOut()!!.x)
        assertEquals(3.5 to 70.0, refuge.x to refuge.y)
        assertNull(world.harmBeside(place(refuge.blockX, refuge.blockZ)))
    }

    @Test
    fun `in a narrow place a refuge may be beside it, but nobody is put there`() {
        for (x in -7..7) for (z in -7..7) for (y in 66..74) put(x, y, z, Material.STONE)
        for (x in 0..1) for (y in 70..71) put(x, y, 0, Material.AIR)
        put(0, 69, 0, Material.MAGMA_BLOCK)
        assertEquals(1.5, at(0.5, 0.5).wayOut()!!.x)
        assertNull(at(0.5, 0.5).safePlace())
        put(1, 69, 0, Material.MAGMA_BLOCK)
        assertNull(at(0.5, 0.5).wayOut())
    }

    @Test
    fun `nothing of it loads a chunk`() {
        val far = 31.9
        put(32, 70, 0, Material.LAVA)
        assertFalse(world.isChunkLoaded(2, 0))
        assertFalse(at(far, 0.5).hurts())
        assertNull(world.harmBeside(place(31, 0)))
        assertNotNull(at(far, 0.5).wayOut())
        assertFalse(world.isChunkLoaded(2, 0))
    }
}
