package graycolonycraft.building

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.data.Openable
import org.bukkit.block.data.Powerable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock

/** Ways over a plain. The feet are at y = 70. */
class OverlandTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = WorldMock(Material.GRASS_BLOCK, 69)
        for (x in -2..6) for (z in -3..3) world.loadChunk(x, z)
        server.scheduler.performOneTick()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun place(x: Int, z: Int) = Location(world, x + 0.5, 70.0, z + 0.5)

    private fun fill(xs: IntRange, ys: IntRange, zs: IntRange, type: Material) {
        for (x in xs) for (y in ys) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    private fun way(to: Location = place(60, 0)): List<Location>? {
        val search = Overland.search(place(0, 0), to, emptySet())
        while (search.goesOn()) {
            assertEquals(Overland.LOOKS_IN_A_TICK, Overland.looked)
            server.scheduler.performOneTick()
        }
        return search.way
    }

    @Test
    fun `over open ground it leads straight on`() {
        val way = way()!!
        assertTrue(way.size <= 62, "${way.size}")
        assertTrue(way.last().distance(place(60, 0)) <= 12)
        assertTrue(way.zipWithNext().all { (a, b) -> a.distance(b) < 1.5 })
    }

    @Test
    fun `around a lake it goes by land, and over a bridge when there is one`() {
        fill(20..40, 69..69, -40..30, Material.WATER)
        assertTrue(way()!!.any { it.z > 30 })
        fill(20..40, 69..69, 5..5, Material.OAK_PLANKS)
        val way = way()!!
        assertTrue(way.none { it.z > 30 } && way.none { it.block.type == Material.WATER })
    }

    @Test
    fun `an open gate is a way, a closed one that a hand opens too, and one of iron or with power is not`() {
        fill(30..30, 70..73, -48..63, Material.STONE)
        fill(30..30, 71..71, 3..3, Material.AIR)
        val gate = world.getBlockAt(30, 70, 3)
        fun isThrough() = way()!!.any { it.blockX == 30 && it.blockZ == 3 }
        gate.type = Material.IRON_DOOR
        assertTrue(way()!!.all { it.x < 30 })
        gate.type = Material.OAK_FENCE_GATE
        assertTrue(isThrough())
        gate.blockData = (gate.blockData as Openable).apply { isOpen = true }
        assertTrue(isThrough())
        gate.blockData = (gate.blockData as Powerable).apply { isPowered = true }
        assertTrue(isThrough())
        gate.blockData = (gate.blockData as Openable).apply { isOpen = false }
        assertTrue(way()!!.all { it.x < 30 })
    }

    @Test
    fun `who stands right before a wall goes through the gate and not through the wall`() {
        fill(1..1, 70..71, -48..63, Material.STONE)
        world.getBlockAt(1, 71, 4).type = Material.AIR
        world.getBlockAt(1, 70, 4).type = Material.OAK_FENCE_GATE
        val way = way()!!
        assertTrue(way.first().blockX == 0 && way.any { it.blockX == 1 && it.blockZ == 4 }, "${way.take(8)}")
    }

    @Test
    fun `it goes around a field when that is not far`() {
        fill(20..28, 69..69, -4..4, Material.FARMLAND)
        assertTrue(way()!!.none { it.clone().subtract(0.0, 1.0, 0.0).block.type == Material.FARMLAND })
    }

    @Test
    fun `no chunk is loaded`() {
        val before = world.loadedChunks.size
        assertNotNull(way(place(400, 0)))
        assertEquals(before, world.loadedChunks.size)
    }

    @Test
    fun `a chunk that is unloaded while it looks stays so`() {
        // All the way around it is a long search.
        fill(30..30, 70..74, -48..30, Material.STONE)
        val search = Overland.search(place(0, 0), place(60, 0), emptySet())
        assertTrue(search.goesOn())
        for (x in -2..6) for (z in -3..3) if (x != 0 || z != 0) world.unloadChunk(x, z)
        val before = world.loadedChunks.size
        assertTrue(before < 63)
        do server.scheduler.performOneTick() while (search.goesOn())
        assertEquals(before, world.loadedChunks.size)
    }

    @Test
    fun `what was not found is not looked for again for a while`() {
        // Shut in.
        fill(-9..9, 70..74, -9..-9, Material.STONE)
        fill(-9..9, 70..74, 9..9, Material.STONE)
        fill(-9..-9, 70..74, -9..9, Material.STONE)
        fill(9..9, 70..74, -9..9, Material.STONE)
        fun isLookedFor(): Boolean {
            server.scheduler.performOneTick()
            return Overland.search(place(0, 0), place(60, 0), emptySet()).goesOn()
        }
        assertTrue(isLookedFor())
        assertNull(way())
        server.scheduler.performTicks(500)
        assertFalse(isLookedFor())
        server.scheduler.performTicks(100)
        assertTrue(isLookedFor())
    }

    /** All of them set off in the same tick. */
    @Test
    fun `many who set off in the same tick share what may be looked at in one, and all set off soon`() {
        class Walker(z: Int) : Body {
            val at = place(0, z)
            var walks = 0
            override val location get() = at.clone()
            override val walking get() = walks > 0
            override fun walkTo(place: Location, slowly: Boolean) {
                walks++
            }
            override fun putAt(place: Location) = error("nobody is stuck")
            override fun workAt(block: Location) = Unit
            override fun rename(name: String) = Unit
            override fun remove() = Unit
        }
        val walkers = List(15) { Walker(it * 2 - 15) }
        val trips = walkers.map { Trip(place(60, 0)) }
        // Around this it is a long search.
        fill(30..30, 70..74, -48..30, Material.STONE)
        var ticks = 0
        while (walkers.any { it.walks == 0 }) {
            server.scheduler.performOneTick()
            trips.zip(walkers).forEach { (trip, body) -> assertTrue(trip.goesOn(body, body.at, 1)) }
            assertTrue(Overland.looked <= Overland.LOOKS_IN_A_TICK)
            assertTrue(++ticks < 15 * 6000 / Overland.LOOKS_IN_A_TICK)
        }
        assertTrue(ticks > 15, "$ticks")
    }
}
